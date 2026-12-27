package com.spacecraft.grid.construction;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ModExplosions;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TerrainClaims;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Cratères des crashs dans le terrain (COLLISION_DAMAGE.md §7). Les dégâts du vaisseau ne changent pas : le terrain ne prend
 * rien à son énergie, ses dégâts sont calculés à part à partir de la même énergie de choc.
 * <ul>
 *   <li><b>Quand</b> : choc contre un bloc du monde qui n'est pas un bloc du mod (terrain, blocs vanilla), par face touchée,
 *       points de contact distants de moins de {@link ConstructionSettings#craterClusterRadius} regroupés ; rien sous
 *       {@link ConstructionSettings#craterMinEnergy}, ni dans un fluide (comme une TNT, l'eau ou la lave arrêtent
 *       l'explosion : un choc au fond de l'eau ne creuse rien), ni avec la règle de jeu {@link #TERRAIN_DAMAGE} fausse.
 *       Pas de faux choc : repos, poussée, chevauchement à la naissance ne sont jamais des chocs (§2.1).</li>
 *   <li><b>Quoi</b> : une explosion vanilla de type TNT (objets lâchés selon la règle {@code tnt_explosion_drop_decay}) de
 *       puissance {@code P = craterPowerScale × (∛(E / 1 MJ) − 1)}, nulle au seuil, bornée à
 *       {@link ConstructionSettings#craterMaxPower}, centrée
 *       au barycentre des points de contact enfoncé de {@link ConstructionSettings#craterDepth} dans le terrain. Son
 *       calculateur n'abîme aucune entité et ne repousse rien (les occupants ont déjà leurs blessures), épargne les blocs du
 *       mod (leur intégrité reste aux dégâts de choc) et les blocs protégés ; la résistance vanilla s'applique (obsidienne,
 *       bedrock intacts). Le crochet des explosions sur les vaisseaux (C5) l'ignore ({@link #inProgress()}).</li>
 *   <li><b>Au nom de qui</b> : le vaisseau qui s'écrase ({@link Shooter#ofShip}), celui qui conduit son groupe amarré : sans
 *       propriétaire ni pilote sur un serveur multijoueur, rien ({@link WeaponRules#accountable}). D1 ({@link TerrainClaims},
 *       2026-12-05) : zones revendiquées comprises par défaut (protections vanilla de l'agent seules : bordure, point d'apparition,
 *       mode aventure) ; protections du monde bloc par bloc ({@link Shooter#mayBreakAt}) avec la règle
 *       {@code spacecraft:claims_protect_terrain}, celles de son éperonneur aussi s'il subit les suites d'un éperonnage (audit
 *       4.H3).</li>
 *   <li><b>Coût</b> : file de cratères exécutés dans le budget par tick des dégâts de choc (après les propagations), coût
 *       {@code 64 + 16·P²} blocs, au plus {@link ConstructionSettings#craterMaxPerTick} par tick ; le reste attend.</li>
 *   <li><b>Objets lâchés</b> : regroupés en piles pleines, au plus {@link ConstructionSettings#craterMaxItems} entités par
 *       cratère (vanilla les regroupe par 16).</li>
 * </ul>
 * Thread du serveur.
 */
public final class CollisionCraters {
	/** Règle de jeu : les crashs creusent le terrain (vrai par défaut). Identifiant {@code spacecraft:collision_terrain_damage}. */
	public static final GameRule<Boolean> TERRAIN_DAMAGE = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("collision_terrain_damage"));

	private static final ThreadLocal<Boolean> IN_PROGRESS = ThreadLocal.withInitial(() -> false);
	private static final List<Crater> QUEUE = new LinkedList<>();
	private static int executedThisTick;
	/** Mesures du dernier cratère (tests) : durée (ns), entités objets lâchées puis gardées. */
	private static long lastNanos;
	private static long maxNanos;
	private static int lastItemsSpawned;
	private static int lastItemsKept;
	private static long created;

	private CollisionCraters() {
	}

	/**
	 * Cratère à creuser : niveau, centre (enfoncé dans le terrain), puissance, vaisseau responsable (celui qui conduit le groupe) et
	 * éperonneurs dont il subit les suites (identités légères, l'origine d'abord ; {@link Shooter#restrictedBy}, audit 4.H3), ou null.
	 */
	public record Crater(ServerLevel level, Vec3 center, float power, ShipEntity responsible, @Nullable List<Shooter.Identity> blame) {
	}

	/** Point de choc contre le terrain : point monde, normale (du terrain vers le vaisseau), énergie (J), face touchée (0..5). */
	public record Hit(Vec3 point, Vec3 normal, double energy, int face) {
	}

	/** Charge la règle de jeu (enregistrée au chargement de la classe) et branche la file sur le cycle du serveur. */
	public static void register() {
		ServerTickEvents.START_SERVER_TICK.register(server -> executedThisTick = 0);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> QUEUE.clear());
		ServerLevelEvents.UNLOAD.register((server, level) -> QUEUE.removeIf(crater -> crater.level() == level));
	}

	/** Vrai pendant l'explosion d'un cratère (le crochet des explosions sur les vaisseaux l'ignore). */
	public static boolean inProgress() {
		return IN_PROGRESS.get();
	}

	/** La règle de jeu permet-elle de creuser dans ce niveau ? */
	public static boolean enabled(ServerLevel level) {
		return level.getGameRules().get(TERRAIN_DAMAGE);
	}

	/**
	 * Puissance d'explosion d'un choc d'énergie {@code energy} (J) : {@code craterPowerScale × (∛(E / 1 MJ) − 1)}, 0 sous
	 * {@link ConstructionSettings#craterMinEnergy}. Le « − 1 » rend les petits chocs presque inoffensifs (un petit vaisseau à
	 * 20 m/s : 0,5) sans toucher aux gros (petit vaisseau à 100 m/s : 3,9, une TNT ; grand : 10).
	 */
	public static float power(double energy) {
		if (!(energy >= ConstructionSettings.craterMinEnergy) || !(energy > 0.0)) {
			return 0.0F;
		}
		double power = ConstructionSettings.craterPowerScale * (Math.cbrt(energy / 1.0e6) - 1.0);
		return (float) Math.min(power, ConstructionSettings.craterMaxPower);
	}

	/** Coût d'un cratère de puissance {@code power} dans le budget par tick (blocs). */
	public static int cost(float power) {
		return (int) Math.ceil(64.0 + 16.0 * power * power);
	}

	/**
	 * Met en file les cratères des chocs {@code hits} du vaisseau {@code responsible} contre le terrain ({@code blame} : ses
	 * éperonneurs s'il subit les suites d'un éperonnage, ou null) : par face, points proches regroupés (au plus 4 groupes), barycentre
	 * pondéré par l'énergie.
	 */
	public static void queue(ServerLevel level, ShipEntity responsible, @Nullable List<Shooter.Identity> blame, List<Hit> hits) {
		if (hits.isEmpty() || !enabled(level)) {
			return;
		}
		List<Hit> sorted = new ArrayList<>(hits);
		sorted.sort(Comparator.comparingDouble(Hit::energy).reversed());
		List<double[]> clusters = new ArrayList<>();
		for (Hit hit : sorted) {
			double[] target = null;
			for (double[] cluster : clusters) {
				if ((int) cluster[8] == hit.face() && distanceSquared(cluster, hit.point()) <= ConstructionSettings.craterClusterRadius
					* ConstructionSettings.craterClusterRadius) {
					target = cluster;
					break;
				}
			}
			if (target == null) {
				if (clusters.size() < 4) {
					target = new double[9];
					target[8] = hit.face();
					clusters.add(target);
				} else {
					target = nearest(clusters, hit.point());
				}
			}
			// Somme de l'énergie, barycentre (x, y, z) et normale pondérés par l'énergie.
			target[0] += hit.energy();
			target[1] += hit.energy() * hit.point().x;
			target[2] += hit.energy() * hit.point().y;
			target[3] += hit.energy() * hit.point().z;
			target[4] += hit.energy() * hit.normal().x;
			target[5] += hit.energy() * hit.normal().y;
			target[6] += hit.energy() * hit.normal().z;
		}
		for (double[] cluster : clusters) {
			float power = power(cluster[0]);
			if (power <= 0.0F) {
				continue;
			}
			Vec3 point = new Vec3(cluster[1], cluster[2], cluster[3]).scale(1.0 / cluster[0]);
			Vec3 normal = new Vec3(cluster[4], cluster[5], cluster[6]);
			normal = normal.lengthSqr() > 1.0e-12 ? normal.normalize() : new Vec3(0.0, 1.0, 0.0);
			// Choc dans un fluide (fond de l'eau, lave) : comme pour une TNT, le fluide arrête l'explosion.
			if (!level.getFluidState(BlockPos.containing(point.add(normal.scale(0.5)))).isEmpty()) {
				continue;
			}
			QUEUE.add(new Crater(level, point.subtract(normal.scale(ConstructionSettings.craterDepth)), power, responsible, blame));
		}
	}

	private static double distanceSquared(double[] cluster, Vec3 point) {
		double x = cluster[1] / cluster[0] - point.x;
		double y = cluster[2] / cluster[0] - point.y;
		double z = cluster[3] / cluster[0] - point.z;
		return x * x + y * y + z * z;
	}

	private static double[] nearest(List<double[]> clusters, Vec3 point) {
		double[] best = clusters.getFirst();
		for (double[] cluster : clusters) {
			if (distanceSquared(cluster, point) < distanceSquared(best, point)) {
				best = cluster;
			}
		}
		return best;
	}

	/** Cratères en file pour ce niveau, dans le budget {@code budget} (blocs) ; renvoie le coût consommé. */
	public static int run(ServerLevel level, int budget) {
		int used = 0;
		Iterator<Crater> iterator = QUEUE.iterator();
		while (iterator.hasNext() && budget - used > 0 && executedThisTick < ConstructionSettings.craterMaxPerTick) {
			Crater crater = iterator.next();
			if (crater.level() != level) {
				continue;
			}
			iterator.remove();
			used += cost(crater.power());
			executedThisTick++;
			ShipEntity ship = crater.responsible();
			Shooter shooter = GridDamage.shooterOf(level, ship);
			explode(level, crater.center(), crater.power(), crater.blame() == null ? shooter : shooter.restrictedBy(crater.blame()));
		}
		return used;
	}

	/** Cratères en attente (tous niveaux, tests). */
	public static int pending() {
		return QUEUE.size();
	}

	/**
	 * Creuse tout de suite un cratère de puissance {@code power} centré en {@code center}, au nom de {@code shooter} (règle de
	 * jeu, responsable tenu de répondre de ses actes, D1 : protections bloc par bloc seulement avec la règle
	 * {@code spacecraft:claims_protect_terrain}). Vrai si l'explosion a eu lieu.
	 */
	public static boolean explode(ServerLevel level, Vec3 center, float power, Shooter shooter) {
		if (!(power > 0.0F) || !enabled(level) || !WeaponRules.accountable(level, shooter)) {
			return false;
		}
		long start = System.nanoTime();
		IN_PROGRESS.set(true);
		try {
			Calculator calculator = new Calculator(level, shooter, TerrainClaims.claimsProtect(level));
			ModExplosions.explode(level, null, null, calculator, center, power, Level.ExplosionInteraction.TNT);
		} finally {
			IN_PROGRESS.set(false);
		}
		boundItems(level, center, power);
		lastNanos = System.nanoTime() - start;
		maxNanos = Math.max(maxNanos, lastNanos);
		created++;
		return true;
	}

	/**
	 * Objets que l'explosion vient de lâcher (entités qui n'ont pas encore vécu un tick, autour du centre) : regroupés en piles
	 * pleines, puis au plus {@link ConstructionSettings#craterMaxItems} entités gardées (les plus grosses piles).
	 */
	private static void boundItems(ServerLevel level, Vec3 center, float power) {
		double reach = 2.0 * power + 2.0;
		List<ItemEntity> fresh = freshItems(level, new AABB(center, center).inflate(reach));
		lastItemsSpawned = fresh.size();
		lastItemsKept = merge(fresh, ConstructionSettings.craterMaxItems);
	}

	/**
	 * Objets apparus dans le tick (entités qui n'ont pas encore vécu un tick) dans {@code box} : regroupés en piles pleines, puis au plus
	 * {@code maxKept} entités gardées (les plus grosses piles ; {@link Integer#MAX_VALUE} : rien n'est supprimé). Renvoie le nombre
	 * d'entités gardées.
	 */
	public static int mergeFreshItems(ServerLevel level, AABB box, int maxKept) {
		return merge(freshItems(level, box), maxKept);
	}

	private static List<ItemEntity> freshItems(ServerLevel level, AABB box) {
		List<ItemEntity> fresh = new ArrayList<>();
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
			if (item.tickCount == 0 && item.isAlive()) {
				fresh.add(item);
			}
		}
		return fresh;
	}

	private static int merge(List<ItemEntity> fresh, int maxKept) {
		List<ItemEntity> kept = new ArrayList<>();
		for (ItemEntity item : fresh) {
			ItemStack stack = item.getItem();
			for (ItemEntity other : kept) {
				ItemStack target = other.getItem();
				if (ItemStack.isSameItemSameComponents(target, stack) && target.getCount() < target.getMaxStackSize()) {
					int moved = Math.min(target.getMaxStackSize() - target.getCount(), stack.getCount());
					other.setItem(target.copyWithCount(target.getCount() + moved));
					stack.shrink(moved);
					if (stack.isEmpty()) {
						break;
					}
				}
			}
			if (stack.isEmpty()) {
				item.discard();
			} else {
				item.setItem(stack);
				kept.add(item);
			}
		}
		int max = Math.max(0, maxKept);
		if (kept.size() > max) {
			kept.sort(Comparator.comparingInt((ItemEntity item) -> item.getItem().getCount()).reversed());
			for (int i = max; i < kept.size(); i++) {
				kept.get(i).discard();
			}
			return max;
		}
		return kept.size();
	}

	/** Durée du dernier cratère (ns, tests). */
	public static long lastNanos() {
		return lastNanos;
	}

	/** Durée du cratère le plus lent depuis {@link #resetMaxNanos} (ns, tests). */
	public static long maxNanos() {
		return maxNanos;
	}

	public static void resetMaxNanos() {
		maxNanos = 0L;
	}

	/** Entités objets lâchées par le dernier cratère, avant regroupement et borne (tests). */
	public static int lastItemsSpawned() {
		return lastItemsSpawned;
	}

	/** Entités objets gardées après le dernier cratère (tests). */
	public static int lastItemsKept() {
		return lastItemsKept;
	}

	/** Cratères creusés depuis le démarrage (tests). */
	public static long created() {
		return created;
	}

	/**
	 * Calcul d'un cratère : aucune entité blessée ni repoussée, blocs du mod épargnés (dégâts de choc), terrain abîmé selon D1
	 * ({@link TerrainClaims#mayDamage} : protections vanilla de l'agent, protections du monde complètes pour le responsable avec la
	 * règle {@code spacecraft:claims_protect_terrain}, lue une fois par cratère) ; résistance vanilla des blocs et des fluides.
	 */
	private static final class Calculator extends ExplosionDamageCalculator {
		private final ServerLevel level;
		private final Shooter shooter;
		private final boolean claims;

		Calculator(ServerLevel level, Shooter shooter, boolean claims) {
			this.level = level;
			this.shooter = shooter;
			this.claims = claims;
		}

		@Override
		public boolean shouldBlockExplode(Explosion explosion, BlockGetter getter, BlockPos pos, BlockState state, float power) {
			return !Constructible.is(state) && TerrainClaims.mayDamage(level, shooter, pos, claims);
		}

		@Override
		public boolean shouldDamageEntity(Explosion explosion, Entity entity) {
			return false;
		}

		@Override
		public float getKnockbackMultiplier(Entity entity) {
			return 0.0F;
		}
	}
}
