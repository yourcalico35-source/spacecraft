package com.spacecraft.combat;

import com.spacecraft.content.block.Constructible;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.registry.SESound;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.SpatialColumns;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Balles de gatling d'un niveau (P9_DESIGN §8.3), <b>sans entités</b> : tableaux de positions, vitesses (m/s, monde), durées de
 * vie et tireurs, au plus {@link WeaponSettings#maxBullets} par niveau (un tir au-delà est refusé, sans consommer de
 * munition). Pas de gravité : ligne droite. Durée de vie : portée du tir à la vitesse de sortie (gatling : 400 m, 20 ticks ;
 * tourelle : sa portée réglée, 16 à 1 000 m), le dernier pas raccourci à la fraction restante (une tourelle réglée à 250 m
 * ne touche rien au-delà de 250 m).
 *
 * <p>Pas ({@link #step}), en fin de tick du niveau, après la physique des vaisseaux et avant les nouveaux tirs : chaque balle va
 * de {@code p} à {@code p + v·dt} ; on garde le premier impact :
 * <ul>
 *   <li><b>monde</b> : traversée des cases sans chargement ({@link WorldClip}) ; un chunk absent retire la balle ;</li>
 *   <li><b>vaisseaux</b> : balayage relatif ({@link RelativeSweep}, poses du tick précédent et du tick courant) contre chaque
 *       vaisseau dont la boîte balayée recoupe le segment, sauf ceux de la construction du tireur (traversés) ;</li>
 *   <li><b>entités vivantes</b> que le tireur peut blesser ({@link WeaponRules#mayHurt}) sur la partie du segment avant le
 *       premier bloc ; les autres (équipage, joueurs sans PvP) sont traversées.</li>
 * </ul>
 * Impact sur un bloc constructible (vaisseau ou grille statique) : {@code ConstructionService.damage} si
 * {@link WeaponRules} le permet, explosion d'un bloc volatil qui cède ({@link WeaponBlasts}) ; une destruction déclenche la
 * scission P8 (phase de topologie du même tick). Impact sur un bloc vanilla (monde ou vaisseau) : dégâts cumulés selon sa
 * dureté ({@link VanillaBlockDamage}), fissures, destruction à épuisement. Impact sur une entité : type de dégâts
 * {@code spacecraft:bullet}, attaquant = agent du tireur. Effets : particules serveur à l'impact.
 */
public final class BulletSystem {
	/** Clé des armes sans propriétaire ({@link #ownerKey}). */
	public static final UUID NO_OWNER = new UUID(0L, 0L);
	private static final double TICK = 0.05;
	private static final int INITIAL = 64;
	/** Reste de vie négligeable (arrondis de {@code portée / vitesse · 20}) : la balle s'éteint. */
	private static final double LIFE_EPSILON = 1.0e-6;
	/** Une balle ou un missile touche une entité à cette distance de sa boîte (blocs). */
	static final double HIT_MARGIN = 0.1;

	private double[] px = new double[INITIAL];
	private double[] py = new double[INITIAL];
	private double[] pz = new double[INITIAL];
	private double[] vx = new double[INITIAL];
	private double[] vy = new double[INITIAL];
	private double[] vz = new double[INITIAL];
	/** Vie restante (ticks, fractionnaire : le dernier pas d'une balle qui s'éteint en cours de tick est raccourci). */
	private double[] life = new double[INITIAL];
	private BlockDefinitions.WeaponDefinition[] definitions = new BlockDefinitions.WeaponDefinition[INITIAL];
	private Shooter[] shooters = new Shooter[INITIAL];
	/**
	 * Balles en vol par propriétaire de l'arme ({@link #ownerKey}) : part du plafond par propriétaire en multijoueur
	 * ({@code WeaponService#hasCapacity}, audit de sécurité du 2026-12-05, 5.B2).
	 */
	private final Object2IntOpenHashMap<UUID> byOwner = new Object2IntOpenHashMap<>();
	private int size;
	/** Mesures : durée du dernier pas (ns), balles au début de ce pas, impacts depuis la création. */
	private long lastStepNanos;
	private int lastStepCount;
	private long hits;

	public int size() {
		return size;
	}

	public long lastStepNanos() {
		return lastStepNanos;
	}

	public int lastStepCount() {
		return lastStepCount;
	}

	public long hits() {
		return hits;
	}

	/** Place pour une balle de plus ? */
	public boolean hasCapacity() {
		return size < Math.max(0, WeaponSettings.maxBullets);
	}

	/**
	 * Ajoute une balle en {@code position} (monde) à {@code velocity} (m/s), qui parcourt la portée de sa définition ; faux si le
	 * plafond est atteint.
	 */
	public boolean add(Vec3 position, Vec3 velocity, BlockDefinitions.WeaponDefinition definition, Shooter shooter) {
		return add(position, velocity, definition, shooter, definition.range());
	}

	/**
	 * Ajoute une balle qui parcourt au plus {@code range} m à la vitesse de sortie de sa définition (tourelle : sa portée réglée),
	 * puis s'éteint ; faux si le plafond est atteint.
	 */
	public boolean add(Vec3 position, Vec3 velocity, BlockDefinitions.WeaponDefinition definition, Shooter shooter, double range) {
		if (!hasCapacity()) {
			return false;
		}
		if (size == px.length) {
			grow();
		}
		px[size] = position.x;
		py[size] = position.y;
		pz[size] = position.z;
		vx[size] = velocity.x;
		vy[size] = velocity.y;
		vz[size] = velocity.z;
		life[size] = definition.bulletLife(range);
		definitions[size] = definition;
		shooters[size] = shooter;
		size++;
		byOwner.addTo(ownerKey(shooter), 1);
		return true;
	}

	public void clear() {
		Arrays.fill(definitions, 0, size, null);
		Arrays.fill(shooters, 0, size, null);
		size = 0;
		byOwner.clear();
	}

	/** Clé de propriétaire d'un tireur : son propriétaire, ou {@link #NO_OWNER} pour une arme sans propriétaire. */
	public static UUID ownerKey(@Nullable Shooter shooter) {
		UUID owner = shooter == null ? null : shooter.owner();
		return owner == null ? NO_OWNER : owner;
	}

	/** Balles en vol tirées par les armes de ce propriétaire ({@link #ownerKey}). */
	public int countOf(UUID ownerKey) {
		return byOwner.getInt(ownerKey);
	}

	/** Propriétaires qui ont au moins une balle en vol (vue). */
	public Set<UUID> owners() {
		return byOwner.keySet();
	}

	/** Position de la balle {@code i} (tests). */
	public Vec3 position(int i) {
		return new Vec3(px[i], py[i], pz[i]);
	}

	/** Vitesse (m/s) de la balle {@code i} (tests). */
	public Vec3 velocity(int i) {
		return new Vec3(vx[i], vy[i], vz[i]);
	}

	private void grow() {
		int capacity = px.length * 2;
		px = Arrays.copyOf(px, capacity);
		py = Arrays.copyOf(py, capacity);
		pz = Arrays.copyOf(pz, capacity);
		vx = Arrays.copyOf(vx, capacity);
		vy = Arrays.copyOf(vy, capacity);
		vz = Arrays.copyOf(vz, capacity);
		life = Arrays.copyOf(life, capacity);
		definitions = Arrays.copyOf(definitions, capacity);
		shooters = Arrays.copyOf(shooters, capacity);
	}

	private void remove(int i) {
		UUID owner = ownerKey(shooters[i]);
		if (byOwner.addTo(owner, -1) <= 1) {
			byOwner.removeInt(owner);
		}
		int last = --size;
		if (i != last) {
			px[i] = px[last];
			py[i] = py[last];
			pz[i] = pz[last];
			vx[i] = vx[last];
			vy[i] = vy[last];
			vz[i] = vz[last];
			life[i] = life[last];
			definitions[i] = definitions[last];
			shooters[i] = shooters[last];
		}
		definitions[last] = null;
		shooters[last] = null;
	}

	/** Vaisseau du niveau pour ce pas : poses du tick précédent et courant, boîte monde balayée entre les deux. */
	record ShipSweep(ShipEntity ship, ShipTransform previous, ShipTransform current, AABB bounds) {
		static @Nullable ShipSweep of(ShipEntity ship, long tick) {
			BoundingBox local = ship.getStorage().bounds();
			if (ship.isRemoved() || ship.isUnreadable() || local == null) {
				return null;
			}
			ShipTransform current = ship.getTransform();
			ShipTransform previous = ship.poseHistory().at(tick - 1);
			if (previous == null) {
				previous = current;
			}
			AABB before = previous.toWorldAabb(local.minX(), local.minY(), local.minZ(), local.maxX() + 1, local.maxY() + 1, local.maxZ() + 1);
			return new ShipSweep(ship, previous, current, before.minmax(ship.getWorldBounds()));
		}
	}

	/** Vaisseaux du niveau pour un pas de projectiles (tick {@code tick}). */
	static List<ShipSweep> shipSweeps(ServerLevel level, long tick) {
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return List.of();
		}
		List<ShipSweep> sweeps = new ArrayList<>(manager.size());
		for (ShipEntity ship : manager.ships()) {
			ShipSweep sweep = ShipSweep.of(ship, tick);
			if (sweep != null) {
				sweeps.add(sweep);
			}
		}
		return sweeps.size() >= Sweeps.INDEX_MIN ? new Sweeps(sweeps) : sweeps;
	}

	/**
	 * Balayages des vaisseaux d'un pas, avec un index spatial de leurs boîtes ({@link SpatialColumns}, audit de sécurité du 2026-12-05,
	 * 5.H1) : chaque segment ne teste plus que les vaisseaux de ses colonnes, dans l'ordre de la liste (le premier impact à égalité
	 * reste le même). Construit à la première requête du pas.
	 */
	static final class Sweeps extends AbstractList<ShipSweep> implements RandomAccess {
		/** En dessous de ce nombre de vaisseaux, le parcours de la liste coûte moins que l'index. */
		static final int INDEX_MIN = 16;
		private final List<ShipSweep> sweeps;
		private @Nullable SpatialColumns index;
		private final IntArrayList candidates = new IntArrayList();

		Sweeps(List<ShipSweep> sweeps) {
			this.sweeps = sweeps;
		}

		@Override
		public ShipSweep get(int i) {
			return sweeps.get(i);
		}

		@Override
		public int size() {
			return sweeps.size();
		}

		/** Indices (croissants) des balayages dont la boîte peut recouper le segment, ou null : segment trop long, tout parcourir. */
		@Nullable IntArrayList candidates(AABB segment) {
			if (index == null) {
				index = new SpatialColumns();
				for (int i = 0; i < sweeps.size(); i++) {
					AABB bounds = sweeps.get(i).bounds();
					index.put(i, bounds.minX, bounds.minZ, bounds.maxX, bounds.maxZ);
				}
			}
			return index.query(segment.minX, segment.minZ, segment.maxX, segment.maxZ, candidates) ? candidates : null;
		}
	}

	/** Un pas de toutes les balles du niveau (tick {@code tick}). */
	public void step(ServerLevel level, long tick) {
		if (size == 0) {
			lastStepNanos = 0L;
			lastStepCount = 0;
			return;
		}
		long start = System.nanoTime();
		lastStepCount = size;
		List<ShipSweep> ships = shipSweeps(level, tick);
		EntityIndex entities = EntityIndex.build(level);
		int i = 0;
		while (i < size) {
			Vec3 from = new Vec3(px[i], py[i], pz[i]);
			Vec3 to = new Vec3(px[i] + vx[i] * TICK, py[i] + vy[i] * TICK, pz[i] + vz[i] * TICK);
			// Dernier pas d'une balle qui s'éteint en cours de tick : seule la fraction de vie restante du segment compte.
			Impact impact = trace(level, ships, entities, from, to, shooters[i], Math.min(1.0, life[i]));
			if (impact.removed()) {
				if (impact.kind() != Impact.Kind.NONE) {
					apply(level, impact, definitions[i], shooters[i], new Vec3(vx[i], vy[i], vz[i]));
				}
				remove(i);
				continue;
			}
			px[i] = to.x;
			py[i] = to.y;
			pz[i] = to.z;
			life[i] -= 1.0;
			if (life[i] <= LIFE_EPSILON) {
				remove(i);
				continue;
			}
			i++;
		}
		lastStepNanos = System.nanoTime() - start;
	}

	/** Premier impact d'un segment de projectile (monde, vaisseaux, entités), ou rien. */
	record Impact(Kind kind, boolean removed, Vec3 point, @Nullable BlockPos pos, @Nullable BlockState state, @Nullable ShipEntity ship,
		@Nullable Entity entity) {
		enum Kind {
			NONE, WORLD, SHIP, ENTITY
		}

		static final Impact FLY = new Impact(Kind.NONE, false, Vec3.ZERO, null, null, null, null);
		static final Impact LOST = new Impact(Kind.NONE, true, Vec3.ZERO, null, null, null, null);
	}

	/**
	 * Premier impact le long de {@code [from, to]} (monde) pendant ce tick : bloc du monde, bloc de vaisseau (balayage relatif)
	 * ou entité vivante blessable. Commun aux balles (entités lues dans l'index du pas) et aux missiles ({@code entities} nul :
	 * requête d'entités du niveau).
	 */
	static Impact trace(ServerLevel level, List<ShipSweep> ships, @Nullable EntityIndex entities, Vec3 from, Vec3 to, Shooter shooter) {
		return trace(level, ships, entities, from, to, shooter, 1.0);
	}

	/**
	 * Comme {@link #trace(ServerLevel, List, EntityIndex, Vec3, Vec3, Shooter)}, impacts limités à la fraction {@code limit} du
	 * segment (dernier pas d'une balle qui s'éteint : le balayage relatif des vaisseaux garde la durée du tick entier).
	 */
	static Impact trace(ServerLevel level, List<ShipSweep> ships, @Nullable EntityIndex entities, Vec3 from, Vec3 to, Shooter shooter,
		double limit) {
		double length = from.distanceTo(to);
		if (!(length > 1.0e-9) || !(limit > 0.0)) {
			return Impact.FLY;
		}
		WorldClip.Result world = WorldClip.clip(level, from, to);
		double best = Math.min(1.0, limit);
		Impact impact = Impact.FLY;
		if (world.hit() != null && world.hit().getLocation().distanceTo(from) / length <= best) {
			BlockHitResult hit = world.hit();
			best = hit.getLocation().distanceTo(from) / length;
			impact = new Impact(Impact.Kind.WORLD, true, hit.getLocation(), hit.getBlockPos(), world.state(), null, null);
		}
		if (!ships.isEmpty()) {
			AABB segment = new AABB(from, to);
			// Index des boîtes (audit 5.H1) : candidats du segment dans l'ordre de la liste ; sinon toute la liste, comme avant.
			IntArrayList candidates = ships instanceof Sweeps sweeps ? sweeps.candidates(segment) : null;
			int count = candidates != null ? candidates.size() : ships.size();
			for (int k = 0; k < count; k++) {
				ShipSweep sweep = ships.get(candidates != null ? candidates.getInt(k) : k);
				if (!sweep.bounds().intersects(segment) || shooter.excludes(sweep.ship())) {
					continue;
				}
				ShipRaycast.LocalHit hit = RelativeSweep.sweep(sweep.ship().getStorage(), sweep.previous(), sweep.current(), from, to);
				if (hit != null && hit.t() < best) {
					best = hit.t();
					impact = new Impact(Impact.Kind.SHIP, true, RelativeSweep.worldPoint(from, to, hit.t()), hit.pos(),
						sweep.ship().getStorage().getBlockState(hit.pos()), sweep.ship(), null);
				}
			}
		}
		Vec3 end = RelativeSweep.worldPoint(from, to, best);
		AABB area = new AABB(from, end).inflate(0.3);
		EntityHit hit = new EntityHit(best);
		if (entities != null) {
			entities.forEachNear(area, entity -> hit.consider(level, shooter, entity, from, to, length));
		} else {
			for (Entity entity : level.getEntities((Entity) null, area, entity -> entity instanceof LivingEntity)) {
				hit.consider(level, shooter, entity, from, to, length);
			}
		}
		if (hit.entity != null) {
			return new Impact(Impact.Kind.ENTITY, true, hit.point, null, null, null, hit.entity);
		}
		if (impact.kind() == Impact.Kind.NONE && world.unloaded()) {
			return Impact.LOST;
		}
		return impact;
	}

	/** Entité la plus proche le long du segment, avant le premier bloc. */
	private static final class EntityHit {
		double t;
		@Nullable Entity entity;
		@Nullable Vec3 point;

		EntityHit(double limit) {
			this.t = limit;
		}

		void consider(ServerLevel level, Shooter shooter, Entity candidate, Vec3 from, Vec3 to, double length) {
			if (candidate == entity || !WeaponRules.mayHurt(level, shooter, candidate)) {
				return;
			}
			AABB box = candidate.getBoundingBox().inflate(HIT_MARGIN);
			Vec3 at = box.contains(from) ? from : box.clip(from, to).orElse(null);
			if (at == null) {
				return;
			}
			double candidateT = at.distanceTo(from) / length;
			if (candidateT < t) {
				t = candidateT;
				entity = candidate;
				point = at;
			}
		}
	}

	/** Effet d'une balle à l'impact. */
	private void apply(ServerLevel level, Impact impact, BlockDefinitions.WeaponDefinition definition, Shooter shooter, Vec3 velocity) {
		hits++;
		Vec3 at = impact.point();
		switch (impact.kind()) {
			case WORLD -> {
				BlockPos pos = impact.pos();
				BlockState state = impact.state();
				float points = (float) definition.blockDamage();
				if (pos != null && state != null && Constructible.is(state)) {
					StaticGridManager manager = StaticGridManager.get(level);
					StaticGrid grid = manager.gridAt(pos);
					if (WeaponRules.mayDamageWorldBlock(level, shooter, pos, grid)) {
						WeaponBlasts.damage(level, manager.contextAt(pos), pos, points, ConstructionSettings.destroySalvageRatio, shooter, null);
					}
				} else if (pos != null && state != null && !VanillaBlockDamage.immune(state, level, pos)
					&& WeaponRules.mayDamageVanillaWorldBlock(level, shooter, pos)) {
					VanillaBlockDamage.damageWorld(level, pos, state, points, shooter);
				}
				impactEffects(level, at, state, velocity);
			}
			case SHIP -> {
				ShipEntity ship = impact.ship();
				BlockPos local = impact.pos();
				BlockState state = impact.state();
				float points = (float) definition.blockDamage();
				// Arrêtée par un bouclier (docs/SHIELD_FIELD_DESIGN.md) : ni dégâts, ni éclats de coque.
				boolean stopped = false;
				if (ship != null && local != null && state != null) {
					GridContext context = ship.gridContext();
					if (Constructible.is(state)) {
						if (context != null && WeaponRules.mayDamageShipBlock(level, shooter, ship, local)) {
							float left = ShieldGuard.shot(ship, local, points, shooter);
							stopped = left <= 0.0F;
							if (!stopped) {
								WeaponBlasts.damage(level, context, local, left, ConstructionSettings.destroySalvageRatio, shooter, null);
							}
						}
					} else if (!VanillaBlockDamage.immune(state, new ShipBlockGetter(ship.getStorage()), local)
						&& WeaponRules.mayDamageVanillaShipBlock(level, shooter, ship, local)) {
						float left = ShieldGuard.shot(ship, local, points, shooter);
						stopped = left <= 0.0F;
						if (!stopped) {
							VanillaBlockDamage.damageShip(level, ship, local, state, left, shooter);
						}
					}
				}
				if (!stopped) {
					impactEffects(level, at, state, velocity);
				}
			}
			case ENTITY -> {
				Entity entity = impact.entity();
				if (entity != null) {
					DamageSource source = level.damageSources().source(ModDamageTypes.BULLET, null, shooter.attacker(level));
					entity.hurtServer(level, source, definition.entityDamage());
				}
			}
			case NONE -> {
			}
		}
	}

	/** Éclats du bloc touché et étincelles, renvoyés vers le tireur ; un choc mat une fois sur trois. */
	static void impactEffects(ServerLevel level, Vec3 at, @Nullable BlockState state, Vec3 velocity) {
		Vec3 back = velocity.normalize().scale(-0.08);
		Vec3 p = at.add(back);
		if (state != null && !state.isAir()) {
			level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state), p.x, p.y, p.z, 4, 0.05, 0.05, 0.05, 0.15);
		}
		level.sendParticles(ParticleTypes.CRIT, p.x, p.y, p.z, 3, 0.03, 0.03, 0.03, 0.25);
		if (level.getRandom().nextInt(3) == 0) {
			SESound.BULLET_IMPACT.play(level, null, p, SoundSource.BLOCKS, SESound.BULLET_IMPACT.volume(), 0.92F + level.getRandom().nextFloat() * 0.16F);
		}
	}
}
