package com.spacecraft.projectile;

import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.RelativeSweep;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.AbstractThrownPotion;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEgg;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Passerelle des projectiles vanilla contre les blocs des vaisseaux (docs/PROJECTILES_DESIGN.md §3). Les points d'appel du lancer
 * de rayon des projectiles (mixins C24, C25 et C29) passent leur résultat du monde ici ; l'impact le plus proche, monde ou vaisseau,
 * l'emporte.
 *
 * <p>Pendant le tick des entités, un vaisseau est à sa pose P (instantané) ; la physique l'amènera à Q en fin de tick
 * ({@link PosePrediction}, serveur seulement ; client, ou vaisseau endormi, garé, ancré ou gelé : Q = P). Le segment monde
 * {@code [from, to]} est balayé contre {@code [P, Q]} ({@link RelativeSweep}, formes de collision) ; l'impact est rendu à la pose P
 * ({@link ShipBlockHitResult}) : la recherche d'entités vanilla, qui s'arrête à l'impact, suit le chemin relatif dans le repère de
 * l'instantané et ne voit jamais l'équipage derrière la coque.
 *
 * <p>Départ dans un bloc de vaisseau : impact immédiat (une erreur de prédiction arrête le projectile, jamais ne le fait traverser),
 * sauf au premier balayage en vol du projectile et dans le seul vaisseau où son tireur était assis au lancer
 * ({@link ShipLaunch#launchSeated}) : l'œil d'un pilote peut être dans le bloc du siège. Celui d'un occupant debout n'est jamais
 * dans un bloc (contre-revue, mineur 1) ; un tireur non attaché dont l'œil est dans une paroi (vaisseau qui passe sur lui, pose
 * annoncée en retard) tire dans la paroi. Côté client, la marque n'existe pas : le premier
 * balayage saute la case de départ de tout vaisseau (affichage seulement, le serveur décide des impacts).
 *
 * <p>Tampons ({@link Swept}) : tick du premier balayage en vol et du dernier ; la poussée des coques ({@code ShipPusher}) laisse un
 * projectile balayé à ce tick ou au précédent ({@link #sweptInFlight}), pousse les autres (projectiles d'autres mods qui ne passent
 * pas par la passerelle).
 *
 * <p>Coût : sans vaisseau, une lecture ; sans vaisseau à portée du segment (très grands vaisseaux compris), une requête d'index
 * sans allocation ; ces sorties rapides ne touchent ni aux compteurs du niveau ni à l'horloge ({@link #fastExits}) ; sinon les
 * vaisseaux proches seulement. Compteurs par niveau et par tick ({@link #cost}).
 */
public final class ShipProjectiles {
	/** Formes de collision, départ intérieur compté (projectile déjà en vol). */
	private static final RelativeSweep.Clipper COLLIDERS = (storage, start, end) -> ShipRaycast.clipLocalColliders(storage, start, end, false);
	/** Formes de collision, départ intérieur ignoré (premier tick). */
	private static final RelativeSweep.Clipper COLLIDERS_SKIP = (storage, start, end) -> ShipRaycast.clipLocalColliders(storage, start, end, true);
	private static final ThreadLocal<List<ShipEntity>> NEAR = ThreadLocal.withInitial(ArrayList::new);
	/** Élargissement du segment pour le test des boîtes (segment parallèle à un axe : boîte d'épaisseur nulle). */
	private static final double SEGMENT_MARGIN = 1.0e-7;
	/** Enfoncement de la case monde rendue dans le voxel touché. */
	private static final double INTO_BLOCK = 1.0e-3;
	/** Compteurs des niveaux serveur (fil du serveur seulement). */
	private static final Map<ServerLevel, Counters> COUNTERS = new WeakHashMap<>();
	/** Sorties par le chemin rapide ({@link #fastExits}). */
	private static long fastExits;
	/** Tampon jamais posé ({@link Swept}). */
	public static final long NEVER = Long.MIN_VALUE;

	private ShipProjectiles() {
	}

	/**
	 * Interface « duck » ajoutée à {@link Projectile} par mixin (C26) : tick du premier balayage en vol et du dernier balayage
	 * ({@link #NEVER} : jamais).
	 */
	public interface Swept {
		long spacecraft$firstSweep();

		void spacecraft$setFirstSweep(long tick);

		long spacecraft$lastSweep();

		void spacecraft$setLastSweep(long tick);
	}

	/**
	 * Coût des projectiles d'un niveau pendant un tick : appels sortis du chemin rapide (vaisseau à portée), balayages, temps total
	 * (ns) de ces appels et des passes de fin de tick (flèches plantées, arrivées des perles), dont le temps de ces passes
	 * ({@code passNanos}). Les sorties rapides n'y sont pas : {@link #fastExits}.
	 */
	public record Cost(long tick, int calls, int sweeps, long nanos, long passNanos) {
		public static final Cost NONE = new Cost(-1L, 0, 0, 0L, 0L);
	}

	/**
	 * Mouvement d'un vaisseau pendant le tick : P, Q prédite et boîte balayée, calculés une fois par vaisseau et par tick (à P et
	 * vitesses inchangées), pour tous les projectiles du tick.
	 */
	private record Motion(ShipTransform p, Vector3d velocity, Vector3d angularVelocity, ShipTransform q, AABB swept) {
		boolean matches(ShipTransform pose, Vector3dc v, Vector3dc w) {
			return p == pose && velocity.equals(v.x(), v.y(), v.z()) && angularVelocity.equals(w.x(), w.y(), w.z());
		}
	}

	private static final class Counters {
		final Map<ShipEntity, Motion> motions = new IdentityHashMap<>();
		long tick = Long.MIN_VALUE;
		int calls;
		int sweeps;
		long nanos;
		long passNanos;

		void roll(long now) {
			if (tick != now) {
				tick = now;
				calls = 0;
				sweeps = 0;
				nanos = 0L;
				passNanos = 0L;
				motions.clear();
			}
		}
	}

	/** Le projectile passe-t-il par la passerelle ? Projectiles vanilla (et d'autres mods), hors missiles du mod (balayage propre). */
	public static boolean handles(@Nullable Entity source) {
		return source instanceof Projectile && !(source instanceof MissileEntity);
	}

	/**
	 * Projectile en vol que la passerelle a balayé à ce tick ou au précédent : ni flèche plantée, ni bouchon de pêche (posé, il bute
	 * sur les coques par les collisions des entités). La poussée des coques ({@code ShipPusher}) le laisse : poussé hors de la coque
	 * avant que son point ne l'atteigne, il ne la toucherait jamais (vaisseau qui s'éloigne moins vite que lui). Un projectile qui
	 * ne passe pas par la passerelle (autre mod, lancer de rayon propre) reste poussé.
	 */
	public static boolean sweptInFlight(Entity entity) {
		if (!handles(entity) || entity instanceof FishingHook) {
			return false;
		}
		if (entity instanceof AbstractArrow arrow && ((AbstractArrowAccessor) arrow).spacecraft$isInGround()) {
			return false;
		}
		long last = ((Swept) entity).spacecraft$lastSweep();
		return last != NEVER && entity.level().getGameTime() - last <= 1L;
	}

	/**
	 * Impact le plus proche du lancer {@code context} du projectile {@code source}, monde ({@code world}, résultat vanilla) ou
	 * vaisseau ({@link ShipBlockHitResult}), vaisseaux en mouvement pendant le tick (serveur).
	 */
	public static BlockHitResult clip(Level level, ClipContext context, @Nullable Entity source, BlockHitResult world) {
		return clip(level, context, source, world, true);
	}

	/**
	 * Comme {@link #clip(Level, ClipContext, Entity, BlockHitResult)}, vaisseaux à leur pose courante : ligne de vue instantanée
	 * (touche en marge des flèches, souffle du feu d'artifice), départ intérieur toujours compté.
	 */
	public static BlockHitResult clipStatic(Level level, ClipContext context, @Nullable Entity source, BlockHitResult world) {
		return clip(level, context, source, world, false);
	}

	private static BlockHitResult clip(Level level, ClipContext context, @Nullable Entity source, BlockHitResult world, boolean moving) {
		if (!handles(source)) {
			return world;
		}
		boolean firstSweep = stamp((Projectile) source, level.getGameTime(), moving);
		// Chemin rapide (revue, M2) : ni compteurs du niveau, ni horloge.
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return fastExit(world);
		}
		Vec3 from = context.getFrom();
		Vec3 to = context.getTo();
		double length = from.distanceTo(to);
		if (length < 1.0e-9) {
			return fastExit(world);
		}
		boolean predict = moving && !level.isClientSide();
		double reach = predict ? reach() : 0.0;
		AABB segment = new AABB(from, to).inflate(SEGMENT_MARGIN);
		// Un très grand vaisseau qui tourne balaie plus que la portée (revue, M3) : il passe toujours au balayage.
		if (!manager.anyIntersecting(reach > 0.0 ? segment.inflate(reach) : segment) && (!predict || manager.largeCount() == 0)) {
			return fastExit(world);
		}
		Counters counters = level instanceof ServerLevel server ? counters(server) : null;
		long start = counters != null ? System.nanoTime() : 0L;
		try {
			return clipShips(level, (Projectile) source, from, to, length, segment, reach, predict, firstSweep, world, manager, counters);
		} finally {
			if (counters != null) {
				counters.nanos += System.nanoTime() - start;
			}
		}
	}

	/**
	 * Pose les tampons du projectile ({@link Swept}) ; vrai pendant son premier tick de balayage en vol ({@code moving}), tous les
	 * appels de ce tick compris.
	 */
	private static boolean stamp(Projectile projectile, long now, boolean moving) {
		Swept swept = (Swept) projectile;
		swept.spacecraft$setLastSweep(now);
		if (!moving) {
			return false;
		}
		long first = swept.spacecraft$firstSweep();
		if (first == NEVER) {
			swept.spacecraft$setFirstSweep(now);
			return true;
		}
		return first == now;
	}

	private static BlockHitResult clipShips(Level level, Projectile source, Vec3 from, Vec3 to, double length, AABB segment, double reach,
		boolean predict, boolean firstSweep, BlockHitResult world, ShipManager manager, @Nullable Counters counters) {
		if (counters != null) {
			counters.calls++;
		}
		List<ShipEntity> near = NEAR.get();
		near.clear();
		Iterable<ShipEntity> candidates = manager.collectNear(segment.minX - reach, segment.minZ - reach, segment.maxX + reach, segment.maxZ + reach,
			near) ? near : manager.ships();
		// Départ intérieur ignoré au premier balayage, dans le seul vaisseau où le tireur était assis au lancer (serveur, contre-revue
		// mineur 1 : l'œil d'un occupant debout n'est jamais dans un bloc) ; tout vaisseau côté client.
		boolean client = level.isClientSide();
		UUID occupied = firstSweep && !client && ShipLaunch.launchSeated(source) ? ShipLaunch.launchShip(source) : null;
		// Impact du monde : fraction du segment (raté : la fin, t = 1).
		double bestT = world.getLocation().distanceTo(from) / length;
		ShipBlockHitResult best = null;
		try {
			for (ShipEntity ship : candidates) {
				if (ship.isRemoved() || ship.isUnreadable()) {
					continue;
				}
				ShipTransform p = ship.getTransform();
				ShipTransform q = p;
				AABB swept;
				if (predict && moves(ship)) {
					Motion motion = motion(ship, p, counters);
					q = motion.q();
					swept = motion.swept();
				} else {
					swept = ship.getWorldBounds();
				}
				if (!swept.intersects(segment)) {
					continue;
				}
				if (counters != null) {
					counters.sweeps++;
				}
				boolean skipStart = firstSweep && (client || ship.getUUID().equals(occupied));
				ShipRaycast.LocalHit hit = RelativeSweep.sweep(ship.getStorage(), p, q, from, to, skipStart ? COLLIDERS_SKIP : COLLIDERS);
				if (hit != null && hit.t() < bestT) {
					bestT = hit.t();
					best = result(ship, p, q, from, to, hit);
				}
			}
		} finally {
			near.clear();
		}
		return best != null ? best : world;
	}

	private static BlockHitResult fastExit(BlockHitResult world) {
		fastExits++;
		return world;
	}

	/** Sorties par le chemin rapide depuis le démarrage, tous niveaux et côtés confondus (approché : compteur sans verrou). */
	public static long fastExits() {
		return fastExits;
	}

	/**
	 * Mixin C26c (tête de {@code Projectile#onHitBlock}, serveur) : un œuf ou une potion lancée qui touche un vaisseau part du point
	 * d'impact à la pose de fin de tick ({@link #settledLocation}) ; ses poussins ou son nuage naissent à sa position, que la coque
	 * ne vient pas recouvrir à la fin du tick (revue, M6). La fiole d'expérience, qui fait naître ses orbes au point du résultat, passe
	 * par le mixin C30.
	 */
	public static void settleSpawner(Projectile projectile, ShipBlockHitResult hit) {
		if (projectile.level() instanceof ServerLevel && (projectile instanceof ThrownEgg || projectile instanceof AbstractThrownPotion)) {
			Vec3 settled = settledLocation(hit);
			projectile.setPos(settled.x, settled.y, settled.z);
		}
	}

	/**
	 * Point d'impact à la pose de fin de tick du vaisseau touché (serveur ; la pose de l'impact si le vaisseau ne bouge pas, ou côté
	 * client) : là où la face touchée sera après la physique.
	 */
	public static Vec3 settledLocation(ShipBlockHitResult hit) {
		ShipEntity ship = hit.ship();
		if (ship.level().isClientSide() || ship.isRemoved() || !moves(ship)) {
			return hit.getLocation();
		}
		ShipTransform q = PosePrediction.predict(hit.pose(), ship.getVelocity(), ship.getAngularVelocity(), PosePrediction.TICK);
		return q.toWorld(hit.localLocation());
	}

	/**
	 * Portée d'un vaisseau pendant un tick aux vitesses maximales (comme {@code CarrySweep.movers}) : un vaisseau dont la boîte est
	 * plus loin du segment ne peut pas le croiser.
	 */
	private static double reach() {
		double linear = PosePrediction.TICK * ShipSettings.maxLinearSpeed;
		double turn = Math.min(PosePrediction.TICK * ShipSettings.maxAngularSpeed, 1.0);
		return linear + turn * ShipManager.LARGE_RADIUS;
	}

	/** Le vaisseau bouge-t-il pendant ce tick (sinon Q = P) ? */
	private static boolean moves(ShipEntity ship) {
		return !ship.isAsleep() && !ship.isParked() && !ship.isAnchored() && !ship.isFrozen();
	}

	/** Mouvement du vaisseau pendant le tick (gardé par tick et par niveau serveur). */
	private static Motion motion(ShipEntity ship, ShipTransform p, @Nullable Counters counters) {
		Vector3dc velocity = ship.getVelocity();
		Vector3dc angularVelocity = ship.getAngularVelocity();
		Motion motion = counters == null ? null : counters.motions.get(ship);
		if (motion != null && motion.matches(p, velocity, angularVelocity)) {
			return motion;
		}
		ShipTransform q = PosePrediction.predict(p, velocity, angularVelocity, PosePrediction.TICK);
		motion = new Motion(p, new Vector3d(velocity), new Vector3d(angularVelocity), q, sweptBounds(ship, p, q));
		if (counters != null) {
			counters.motions.put(ship, motion);
		}
		return motion;
	}

	/** Boîte monde couverte par le vaisseau entre P et Q : boîte de P étirée de la translation, élargie de l'arc de rotation. */
	private static AABB sweptBounds(ShipEntity ship, ShipTransform p, ShipTransform q) {
		AABB bounds = ship.getWorldBounds();
		if (q == p) {
			return bounds;
		}
		Vec3 shift = new Vec3(q.position().x() - p.position().x(), q.position().y() - p.position().y(), q.position().z() - p.position().z());
		double arc = ship.getAngularVelocity().length() * PosePrediction.TICK * ship.getBoundingRadius();
		return bounds.expandTowards(shift).inflate(arc);
	}

	/** Résultat vanilla de l'impact {@code hit} (repère local) : point, face et case à la pose de l'instantané {@code p}. */
	private static ShipBlockHitResult result(ShipEntity ship, ShipTransform p, ShipTransform q, Vec3 from, Vec3 to, ShipRaycast.LocalHit hit) {
		Vec3 localLocation = hit.location();
		Vec3 location = p.toWorld(localLocation);
		Vec3 localNormal = hit.face().getUnitVec3();
		Vec3 worldNormal = p.toWorldDir(localNormal);
		Direction direction = Direction.getApproximateNearest(worldNormal.x, worldNormal.y, worldNormal.z);
		BlockPos pos = BlockPos.containing(hit.inside() ? location : location.subtract(worldNormal.scale(INTO_BLOCK)));
		Vec3 relative = q.toLocal(to).subtract(p.toLocal(from));
		Vec3 localDirection = relative.lengthSqr() > 1.0e-12 ? relative.normalize() : localNormal.reverse();
		return new ShipBlockHitResult(location, direction, pos, hit.inside(), ship, p, hit.pos(), hit.face(), localLocation, localDirection, hit.t());
	}

	// --- Coût ----------------------------------------------------------------------------------

	private static Counters counters(ServerLevel level) {
		Counters counters = COUNTERS.computeIfAbsent(level, l -> new Counters());
		counters.roll(level.getGameTime());
		return counters;
	}

	/** Ajoute au tick courant le temps d'une passe liée aux projectiles du niveau (flèches plantées, arrivées des perles). */
	static void addNanos(ServerLevel level, long nanos) {
		Counters counters = counters(level);
		counters.nanos += nanos;
		counters.passNanos += nanos;
	}

	/** Coût du tick courant (ou du dernier tick où un projectile a été traité) du niveau. */
	public static Cost cost(ServerLevel level) {
		Counters counters = COUNTERS.get(level);
		return counters == null ? Cost.NONE : new Cost(counters.tick, counters.calls, counters.sweeps, counters.nanos, counters.passNanos);
	}
}
