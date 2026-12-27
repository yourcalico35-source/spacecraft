package com.spacecraft.combat;

import com.spacecraft.content.block.Constructible;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ExplosionDamageCalculator;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Explosion d'un missile (P9_DESIGN §8.4) : rayon {@code r} = {@code blastRadius}, {@code blockDamage} points d'intégrité au
 * centre, décroissance linéaire {@code max(0, 1 − d/r)} (d : distance du centre au centre de la case).
 * <ul>
 *   <li><b>Vaisseaux</b> recoupés par la sphère (hors construction du tireur, règles de {@link WeaponRules}) : chaque bloc
 *       constructible de la sphère, case locale par case locale ; les destructions déclenchent la scission P8 ; les blocs
 *       volatils qui cèdent explosent ({@link WeaponBlasts}, une chaîne par missile).</li>
 *   <li><b>Blocs constructibles du monde</b> (grilles statiques), lus sans chargement de chunk.</li>
 *   <li><b>Blocs vanilla</b> du monde et des vaisseaux (règle de jeu {@code spacecraft:weapon_block_damage}, protections du monde
 *       bloc par bloc) : mêmes points, cumulés selon leur dureté ({@link VanillaBlockDamage}) ; un bloc épuisé est détruit et
 *       lâche son butin.</li>
 *   <li><b>Entités vivantes</b> : {@code entityDamage} au centre, même décroissance (distance à leur boîte), type de dégâts
 *       {@code spacecraft:missile}.</li>
 *   <li><b>Effet vanilla</b> : {@code level.explode} de rayon {@value #VISUAL_RADIUS} pour les particules, le son et le recul,
 *       sans dégâts aux entités (déjà faits) ; il ne casse lui-même le terrain qu'avec {@link WeaponSettings#damageTerrain}
 *       (interaction {@code TNT}, en plus des dégâts par dureté), jamais nos blocs constructibles (déjà comptés) ni un bloc que
 *       les protections du monde refusent à l'agent du tireur.</li>
 * </ul>
 * Pendant l'effet vanilla, {@link #inProgress()} est vrai : le crochet des explosions vanilla sur les vaisseaux (C5) ne compte
 * pas une seconde fois cette explosion.
 */
public final class WeaponExplosions {
	/** Rayon de l'explosion vanilla d'effet (particules, son, recul). */
	public static final float VISUAL_RADIUS = 2.0F;
	private static final ThreadLocal<Boolean> IN_PROGRESS = ThreadLocal.withInitial(() -> false);
	/** Centres des dernières explosions de missile (tests : plusieurs tests explosent en même temps). */
	private static final ArrayDeque<Vec3> RECENT = new ArrayDeque<>();
	private static final int RECENT_MAX = 16;

	private WeaponExplosions() {
	}

	/** Centre de la plus récente explosion de missile à moins de {@code range} de {@code near} (tests), ou null. */
	public static @Nullable Vec3 recentCenterNear(Vec3 near, double range) {
		Vec3 best = null;
		for (Vec3 center : RECENT) {
			if (center.distanceTo(near) <= range) {
				best = center;
			}
		}
		return best;
	}

	/** Vrai pendant l'explosion vanilla d'effet d'un missile (crochet C5). */
	public static boolean inProgress() {
		return IN_PROGRESS.get();
	}

	/** Points d'intégrité à la distance {@code distance} du centre. */
	public static float points(double distance, double radius, double atCenter) {
		if (!(radius > 0.0) || distance >= radius) {
			return 0.0F;
		}
		return (float) (Math.max(0.0, 1.0 - distance / radius) * atCenter);
	}

	public static void explode(ServerLevel level, @Nullable Entity source, Vec3 center, BlockDefinitions.WeaponDefinition definition, Shooter shooter) {
		double radius = definition.blastRadius();
		if (RECENT.size() >= RECENT_MAX) {
			RECENT.removeFirst();
		}
		RECENT.addLast(center);
		WeaponBlasts.Chain chain = new WeaponBlasts.Chain(shooter);
		boolean vanilla = VanillaBlockDamage.enabled(level);
		if (WeaponSettings.damageShips) {
			for (ShipEntity ship : List.copyOf(ShipManager.get(level).ships())) {
				if (!ship.isRemoved() && !ship.isUnreadable() && ship.getWorldBounds().intersects(new AABB(center, center).inflate(radius))
					&& WeaponRules.mayDamageShip(level, shooter, ship)) {
					damageShip(level, shooter, ship, center, radius, definition.blockDamage(), vanilla, chain);
				}
			}
		}
		damageWorld(level, shooter, center, radius, definition.blockDamage(), WeaponSettings.damageShips,
			vanilla && WeaponRules.accountable(level, shooter), chain);
		DamageSource damage = level.damageSources().source(ModDamageTypes.MISSILE, source, shooter.attacker(level));
		for (LivingEntity entity : level.getEntitiesOfClass(LivingEntity.class, new AABB(center, center).inflate(radius))) {
			double distance = Math.sqrt(entity.getBoundingBox().distanceToSqr(center));
			float amount = points(distance, radius, definition.entityDamage());
			if (amount > 0.0F && WeaponRules.mayHurt(level, shooter, entity)) {
				entity.hurtServer(level, damage, amount);
			}
		}
		// Audit 4.B10 : le terrain ne saute qu'au nom d'un tireur tenu de répondre de ses actes, comme tous les autres dégâts.
		boolean terrain = WeaponSettings.damageTerrain && WeaponRules.accountable(level, shooter);
		IN_PROGRESS.set(true);
		try {
			ModExplosions.explode(level, source, damage, new EffectCalculator(level, shooter, terrain), center, VISUAL_RADIUS,
				terrain ? Level.ExplosionInteraction.TNT : Level.ExplosionInteraction.NONE);
		} finally {
			IN_PROGRESS.set(false);
		}
	}

	/**
	 * Blocs du vaisseau dans la sphère (repère local, pose courante) : constructibles par leur intégrité (volatils dans la chaîne
	 * de l'explosion), vanilla par leur dureté si {@code vanilla} ({@link VanillaBlockDamage}).
	 */
	private static void damageShip(ServerLevel level, Shooter shooter, ShipEntity ship, Vec3 center, double radius, double atCenter, boolean vanilla,
		WeaponBlasts.Chain chain) {
		GridContext context = ship.gridContext();
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (context == null || bounds == null) {
			return;
		}
		ShipTransform pose = ship.getTransform();
		Vec3 local = pose.toLocal(center);
		ShipBlockGetter getter = new ShipBlockGetter(storage);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		int x0 = Math.max(bounds.minX(), Mth.floor(local.x - radius));
		int y0 = Math.max(bounds.minY(), Mth.floor(local.y - radius));
		int z0 = Math.max(bounds.minZ(), Mth.floor(local.z - radius));
		int x1 = Math.min(bounds.maxX(), Mth.floor(local.x + radius));
		int y1 = Math.min(bounds.maxY(), Mth.floor(local.y + radius));
		int z1 = Math.min(bounds.maxZ(), Mth.floor(local.z + radius));
		List<BlockPos> targets = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					BlockState state = storage.getBlockState(x, y, z);
					if (state.isAir() || !(Constructible.is(state) || vanilla && !VanillaBlockDamage.immune(state, getter, cursor.set(x, y, z)))) {
						continue;
					}
					float amount = points(local.distanceTo(new Vec3(x + 0.5, y + 0.5, z + 0.5)), radius, atCenter);
					if (amount > 0.0F) {
						targets.add(new BlockPos(x, y, z));
						amounts.add(amount);
					}
				}
			}
		}
		// Porte de 2 blocs : touchée une fois, par sa case la plus proche (P7_DESIGN §9.6).
		MultiCellBlock.mergeByOwner(targets, amounts, storage::getBlockState);
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			if (!shooter.mayBreakAt(level, ShipProtection.worldPos(ship, pos))) {
				continue;
			}
			BlockState state = storage.getBlockState(pos);
			boolean grid = Constructible.is(state);
			if (!grid && (!vanilla || state.isAir())) {
				continue;
			}
			// Un bouclier encaisse d'abord (docs/SHIELD_FIELD_DESIGN.md).
			float points = ShieldGuard.blast(ship, null, local, amounts.get(i));
			if (points <= 0.0F) {
				continue;
			}
			if (grid) {
				WeaponBlasts.damage(level, context, pos, points, ConstructionSettings.destroySalvageRatio, shooter, chain);
			} else {
				VanillaBlockDamage.damageShip(level, ship, pos, state, points, shooter);
			}
		}
	}

	/**
	 * Blocs du monde dans la sphère, chunks déjà chargés seulement : constructibles si {@code grids} (règles des blocs de grille,
	 * volatils dans la chaîne de l'explosion), vanilla si {@code vanilla} (règle de jeu et tireur responsable déjà vérifiés ;
	 * protections du monde bloc par bloc).
	 */
	private static void damageWorld(ServerLevel level, Shooter shooter, Vec3 center, double radius, double atCenter, boolean grids, boolean vanilla,
		WeaponBlasts.Chain chain) {
		if (!grids && !vanilla) {
			return;
		}
		StaticGridManager manager = StaticGridManager.get(level);
		int x0 = Mth.floor(center.x - radius);
		int y0 = Math.max(level.getMinY(), Mth.floor(center.y - radius));
		int z0 = Mth.floor(center.z - radius);
		int x1 = Mth.floor(center.x + radius);
		int y1 = Math.min(level.getMaxY(), Mth.floor(center.y + radius));
		int z1 = Mth.floor(center.z + radius);
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		List<BlockPos> targets = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
				if (chunk == null) {
					continue;
				}
				for (int y = y0; y <= y1; y++) {
					cursor.set(x, y, z);
					BlockState state = chunk.getBlockState(cursor);
					if (state.isAir() || !(Constructible.is(state) ? grids : vanilla && !VanillaBlockDamage.immune(state, level, cursor))) {
						continue;
					}
					float amount = points(center.distanceTo(Vec3.atCenterOf(cursor)), radius, atCenter);
					if (amount > 0.0F) {
						targets.add(cursor.immutable());
						amounts.add(amount);
					}
				}
			}
		}
		MultiCellBlock.mergeByOwner(targets, amounts, level::getBlockState);
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			BlockState state = level.getBlockState(pos);
			if (Constructible.is(state)) {
				if (grids && WeaponRules.mayDamageWorldBlock(level, shooter, pos, manager.gridAt(pos))) {
					WeaponBlasts.damage(level, manager.contextAt(pos), pos, amounts.get(i), ConstructionSettings.destroySalvageRatio, shooter, chain);
				}
			} else if (vanilla && !state.isAir() && shooter.mayBreakAt(level, pos)) {
				VanillaBlockDamage.damageWorld(level, pos, state, amounts.get(i), shooter);
			}
		}
	}

	/**
	 * Calcul de l'explosion vanilla d'effet : aucun dégât aux entités ; nos blocs constructibles et les blocs protégés pour
	 * l'agent du tireur ne sautent pas (le terrain ne saute qu'avec {@link WeaponSettings#damageTerrain}, et seulement pour un tireur
	 * tenu de répondre de ses actes, {@code terrain} : audit 4.B10).
	 */
	private static final class EffectCalculator extends ExplosionDamageCalculator {
		private final ServerLevel level;
		private final Shooter shooter;
		private final boolean terrain;

		EffectCalculator(ServerLevel level, Shooter shooter, boolean terrain) {
			this.level = level;
			this.shooter = shooter;
			this.terrain = terrain;
		}

		@Override
		public boolean shouldDamageEntity(Explosion explosion, Entity entity) {
			return false;
		}

		/** Le souffle repousse sans blesser ; armes coupées pendant le vol du missile, pas un joueur hors de l'équipage du tireur. */
		@Override
		public float getKnockbackMultiplier(Entity entity) {
			return entity instanceof Player player && WeaponRules.sparesPlayer(level, shooter, player) ? 0.0F : super.getKnockbackMultiplier(entity);
		}

		@Override
		public boolean shouldBlockExplode(Explosion explosion, BlockGetter getter, BlockPos pos, BlockState state, float power) {
			return terrain && !Constructible.is(state) && shooter.mayBreakAt(level, pos);
		}
	}
}
