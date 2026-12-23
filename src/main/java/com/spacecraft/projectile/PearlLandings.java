package com.spacecraft.projectile;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.monster.Endermite;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Perle de l'Ender contre les vaisseaux (serveur, docs/PROJECTILES_DESIGN.md §5, faille M-8 du BACKLOG). Mixin C27, en tête de
 * {@code ThrownEnderpearl#onHit} :
 * <ul>
 *   <li>impact sur un bloc de vaisseau ({@link ShipBlockHitResult}) : la perle est retirée, l'arrivée mise en file, repère du
 *       vaisseau ;</li>
 *   <li>impact vanilla (entité, bloc du monde) dont l'arrivée vanilla (boîte du lanceur à {@code oldPosition}) recoupe les bornes
 *       d'un vaisseau : filet de sécurité, même file, repère du monde (lanceur dans une autre dimension compris) ;</li>
 *   <li>sinon : vanilla.</li>
 * </ul>
 * En fin de tick (après la physique, à la pose de fin de tick), une place est cherchée ({@link LandingFinder}) : libre dans le monde
 * et dans tous les vaisseaux, reliée à l'ancre par un passage où tient une boîte de joueur réduite, et reliée à l'extérieur
 * ({@link LandingSpace#isReachable}, revue C1, contre-revue K1) : pour chaque vaisseau dont elle recoupe les bornes, une boîte
 * réduite doit en sortir en ligne droite le long d'un de ses axes et quitter les bornes de tous les vaisseaux qu'elle rencontre sans
 * toucher, avant, un bloc de vaisseau ni un bloc du monde ({@link HullEscape}). Seule exception : dans le vaisseau que le lanceur
 * occupait au lancer (attaché ou assis, {@link ShipLaunch#launchShip}, perle de {@value #ONBOARD_TICKS} ticks au plus), s'il en est
 * de l'équipage ({@link #crewShip}, troisième contre-revue C-1), un couloir de la boîte qu'il occupait alors, libre, à la place
 * trouvée, sans bloc de vaisseau ni du monde ({@link HullEscape#corridorClear}). Le travail d'une arrivée est borné
 * ({@value #CELL_BUDGET} cases, {@link HullEscape.Budget}) : au-delà, refus ; celui d'un tick aussi ({@value #TICK_NANOS} ns par
 * niveau, M-3) : le reste de la file attend le tick suivant. Puis les effets vanilla de la
 * perle : endermite (5 %), téléportation, chute remise à zéro, 5 points de dégâts, son ; le lanceur part avec la vitesse du point
 * du vaisseau ; sur un pont, il y est attaché. Sans place, ou lanceur absent, mort, ou ailleurs sans pouvoir passer de portail : rien,
 * la perle est perdue.
 */
public final class PearlLandings {
	private static final float ENDERMITE_CHANCE = 0.05F;
	private static final float PEARL_DAMAGE = 5.0F;
	/** Côté au plus de la boîte de joueur réduite des passages (I1) : un joueur à plat ventre tient dans 0,6. */
	static final double PASSAGE = 0.6;
	/** Marge de sortie des bornes d'un vaisseau et d'élargissement des recherches. */
	private static final double MARGIN = 1.0e-3;
	/**
	 * Âge au plus (ticks) d'une perle dont l'arrivée peut passer par la place du lanceur à bord (contre-revue, mineur 5) : plus
	 * vieille, elle a pu tourner autour du vaisseau ; elle est jugée comme lancée du dehors.
	 */
	static final int ONBOARD_TICKS = 100;
	/** Budget de cases d'une arrivée (contre-revue, mineur 7) : balayages des passages et des sorties. */
	static final long CELL_BUDGET = 8192L;
	/**
	 * Temps (ns) au plus des arrivées d'un niveau en un tick (troisième contre-revue, M-3) : la file s'arrête dès qu'il est passé, la
	 * suite attend le tick suivant (au moins une arrivée par tick : la file avance toujours).
	 */
	static final long TICK_NANOS = 2_000_000L;
	/** Arrivées en attente au plus par niveau : au-delà, la perle est perdue, sans téléportation. */
	static final int MAX_QUEUE = 1024;

	private static final Map<ServerLevel, List<Pending>> QUEUES = new IdentityHashMap<>();
	/** Perles jugées en fin de tick, temps passé (ns) et cases prises au budget depuis le démarrage, tous niveaux (approché : sans verrou). */
	private static long landings;
	private static long landingNanos;
	private static long landingCells;

	private PearlLandings() {
	}

	/**
	 * Arrivée en attente. Repère du vaisseau {@code ship} (null : repère du monde) : impact, face (null : pas de face), direction
	 * unitaire du chemin relatif, départ du tick ; vaisseau que le lanceur occupait au lancer et centre de sa boîte dans son repère
	 * (null : lancer du dehors, ou perle de plus de {@value #ONBOARD_TICKS} ticks).
	 */
	private record Pending(UUID owner, @Nullable UUID ship, Vec3 hit, @Nullable Direction face, Vec3 direction, Vec3 start, boolean portalCooldown,
		@Nullable UUID occupied, @Nullable Vec3 occupiedFrom) {
	}

	/** Inscription (initialisation du mod). */
	public static void register() {
		ServerTickEvents.END_LEVEL_TICK.register(PearlLandings::endLevelTick);
		ServerLevelEvents.UNLOAD.register((server, level) -> QUEUES.remove(level));
	}

	/**
	 * Mixin C27 (tête de {@code ThrownEnderpearl#onHit}) : vrai si l'impact est pris en charge ici (perle retirée, vanilla annulé).
	 */
	public static boolean intercept(ThrownEnderpearl pearl, HitResult hit) {
		if (!(pearl.level() instanceof ServerLevel level) || pearl.isRemoved()) {
			return false;
		}
		Entity owner = pearl.getOwner();
		UUID occupied = pearl.tickCount <= ONBOARD_TICKS ? ShipLaunch.launchShip(pearl) : null;
		Vec3 occupiedFrom = occupied == null ? null : ShipLaunch.launchPoint(pearl);
		if (hit instanceof ShipBlockHitResult shipHit) {
			if (owner != null) {
				ShipTransform pose = shipHit.pose();
				queue(level, new Pending(owner.getUUID(), shipHit.ship().getUUID(), shipHit.localLocation(), shipHit.isInside() ? null : shipHit.localFace(),
					shipHit.localDirection(), pose.toLocal(pearl.oldPosition()), pearl.isOnPortalCooldown(), occupied, occupiedFrom));
			}
			pearl.discard();
			return true;
		}
		if (owner == null || ShipManager.get(level).size() == 0) {
			return false;
		}
		// Filet de sécurité (revue C1, M4) : arrivée vanilla dans les bornes d'un vaisseau, même pour un lanceur d'une autre dimension.
		Vec3 start = pearl.oldPosition();
		if (!ShipManager.get(level).anyIntersecting(dimensions(owner, Pose.STANDING).makeBoundingBox(start).inflate(MARGIN))) {
			return false;
		}
		Direction face = hit instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK && !block.isInside() ? block.getDirection() : null;
		Vec3 path = hit.getLocation().subtract(start);
		Vec3 direction = path.lengthSqr() > 1.0e-12 ? path.normalize() : Vec3.ZERO;
		queue(level, new Pending(owner.getUUID(), null, hit.getLocation(), face, direction, start, pearl.isOnPortalCooldown(), occupied, occupiedFrom));
		pearl.discard();
		return true;
	}

	private static void queue(ServerLevel level, Pending pending) {
		List<Pending> queue = QUEUES.computeIfAbsent(level, l -> new ArrayList<>());
		if (queue.size() < MAX_QUEUE) {
			queue.add(pending);
		}
	}

	// --- Fin de tick ---------------------------------------------------------------------------

	/**
	 * Coût des arrivées des perles depuis le démarrage, tous niveaux : perles jugées en fin de tick (arrivée trouvée ou non), temps
	 * total passé à les juger (ns) et cases prises à leurs budgets ({@link HullEscape.Budget}). Approché : compteurs sans verrou.
	 */
	public record LandingCost(long landings, long nanos, long cells) {
	}

	/**
	 * Arrivées du lanceur {@code owner} en attente dans la file du niveau (jugées en fin de tick, au plus {@value #TICK_NANOS} ns par
	 * tick).
	 */
	public static int pending(ServerLevel level, Entity owner) {
		List<Pending> queue = QUEUES.get(level);
		if (queue == null) {
			return 0;
		}
		UUID id = owner.getUUID();
		int count = 0;
		for (Pending pending : queue) {
			if (pending.owner().equals(id)) {
				count++;
			}
		}
		return count;
	}

	/** Coût des arrivées des perles depuis le démarrage ({@link LandingCost}). */
	public static LandingCost landingCost() {
		return new LandingCost(landings, landingNanos, landingCells);
	}

	private static void endLevelTick(ServerLevel level) {
		List<Pending> queue = QUEUES.get(level);
		if (queue == null || queue.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		int done = 0;
		try {
			// Dans l'ordre d'arrivée, jusqu'au budget du tick ; parcours par indice : une arrivée ajoutée pendant le parcours attend.
			while (done < queue.size()) {
				Pending pending = queue.get(done++);
				long one = System.nanoTime();
				land(level, pending);
				long end = System.nanoTime();
				landings++;
				landingNanos += end - one;
				if (end - start >= TICK_NANOS) {
					break;
				}
			}
		} finally {
			queue.subList(0, done).clear();
			ShipProjectiles.addNanos(level, System.nanoTime() - start);
		}
	}

	/**
	 * Vaisseau occupé au lancer, si le lanceur en est de l'équipage (troisième contre-revue, C-1) ; sinon null, et la perle est jugée
	 * comme lancée du dehors. Équipage : qui peut piloter le vaisseau ({@link ShipOwnership#mayPilot}), la règle qui ouvre aussi ses
	 * portes à bord ({@code LogicPermissions#mayConfigure}) : le propriétaire, son équipe ou son groupe, les opérateurs ; tout le
	 * monde sur un vaisseau sans propriétaire ou protection inactive (solo). Un joueur attaché ou assis sur le vaisseau d'autrui n'y
	 * a aucun couloir « à bord ».
	 */
	private static @Nullable UUID crewShip(ServerLevel level, Entity owner, Pending pending) {
		UUID occupied = pending.occupied();
		if (occupied == null || pending.occupiedFrom() == null || !(owner instanceof Player player)) {
			return null;
		}
		return level.getEntity(occupied) instanceof ShipEntity ship && !ship.isRemoved() && ShipOwnership.mayPilot(player, ship) ? occupied : null;
	}

	private static void land(ServerLevel level, Pending pending) {
		Entity owner = owner(level, pending.owner());
		if (owner == null || owner.isRemoved() || !owner.isAlive() || owner instanceof LivingEntity living && living.isSleeping()
			|| owner instanceof ServerPlayer player && !player.connection.isAcceptingMessages()
			// Lanceur dans une autre dimension : la règle vanilla du passage de portail (ThrownEnderpearl#isAllowedToTeleportOwner).
			|| owner.level() != level && !owner.canUsePortal(true)) {
			return;
		}
		ShipEntity ship = null;
		ShipTransform pose = null;
		if (pending.ship() != null) {
			if (!(level.getEntity(pending.ship()) instanceof ShipEntity found) || found.isRemoved() || found.isUnreadable()) {
				return;
			}
			ship = found;
			pose = found.getTransform();
		}
		EntityDimensions standing = dimensions(owner, Pose.STANDING);
		EntityDimensions crouching = owner instanceof ServerPlayer ? dimensions(owner, Pose.CROUCHING) : standing;
		LandingFinder.Request request = new LandingFinder.Request(pending.hit(), pending.face(), pending.direction(), pending.start(),
			pose != null ? pose.rotation() : new Quaterniond(), standing.width(), standing.height(), crouching.height());
		HullEscape.Budget budget = new HullEscape.Budget(CELL_BUDGET);
		UUID crewShip = crewShip(level, owner, pending);
		LandingSpace space = new LandingSpace(level, owner, ship, pose, standing.width(), pending.face(), pending.direction(), crewShip,
			crewShip != null ? pending.occupiedFrom() : null, budget);
		LandingFinder.Landing landing;
		try {
			if (ship == null && space.isFree(pending.start(), standing.height(), false) && space.isReachable(pending.start(), standing.height(), false)) {
				// Filet de sécurité : l'arrivée vanilla, si elle est libre et reliée.
				landing = new LandingFinder.Landing(pending.start(), false, false);
			} else {
				landing = LandingFinder.find(request, space);
			}
		} finally {
			landingCells += CELL_BUDGET - budget.left();
		}
		if (landing == null) {
			return;
		}
		boolean deck = ship != null && landing.deck() && owner instanceof ServerPlayer;
		Vec3 feet;
		if (ship == null) {
			feet = landing.feet();
		} else if (deck) {
			feet = AttachFrames.worldPosition(pose, landing.feet(), owner.getEyeHeight());
		} else {
			feet = pose.toWorld(landing.feet());
		}
		teleport(level, owner, pending, feet, landing, ship, pose, deck);
	}

	/** Effets vanilla de la perle ({@code ThrownEnderpearl#onHit}), à l'arrivée trouvée. */
	private static void teleport(ServerLevel level, Entity owner, Pending pending, Vec3 feet, LandingFinder.Landing landing, @Nullable ShipEntity ship,
		@Nullable ShipTransform pose, boolean deck) {
		if (owner instanceof ServerPlayer player) {
			if (level.getRandom().nextFloat() < ENDERMITE_CHANCE && level.isSpawningMonsters() && level.getLevelData().getDifficulty() != Difficulty.PEACEFUL) {
				Endermite endermite = EntityTypes.ENDERMITE.create(level, EntitySpawnReason.TRIGGERED);
				if (endermite != null) {
					endermite.snapTo(owner.getX(), owner.getY(), owner.getZ(), owner.getYRot(), owner.getXRot());
					level.addFreshEntity(endermite);
				}
			}
			if (pending.portalCooldown()) {
				owner.setPortalCooldown();
			}
			ServerPlayer moved = player.teleport(new TeleportTransition(level, feet, Vec3.ZERO, 0.0F, 0.0F,
				Relative.union(Relative.ROTATION, Relative.DELTA), TeleportTransition.DO_NOTHING));
			if (moved != null) {
				if (landing.crouching()) {
					moved.setPose(Pose.CROUCHING);
				}
				moved.resetFallDistance();
				moved.resetCurrentImpulseContext();
				moved.hurtServer(level, level.damageSources().enderPearl(), PEARL_DAMAGE);
				if (ship != null && pose != null) {
					if (deck) {
						Vec3 view = AttachFrames.localView(pose.rotation(), moved.getViewVector(1.0F));
						ServerShipAttachments.serverAttach(moved, ship, landing.feet(), AttachFrames.yawOf(view), AttachFrames.pitchOf(view), Vec3.ZERO, true);
					} else {
						// Le lanceur part avec la coque (vitesse du point), comme s'il s'y était posé.
						moved.setDeltaMovement(AttachFrames.pointVelocityPerTick(ship, pose, moved.getBoundingBox().getCenter()));
						moved.hurtMarked = true;
					}
				}
			}
		} else {
			Vec3 velocity = ship != null && pose != null ? AttachFrames.pointVelocityPerTick(ship, pose, feet) : owner.getDeltaMovement();
			Entity moved = owner.teleport(new TeleportTransition(level, feet, velocity, owner.getYRot(), owner.getXRot(), TeleportTransition.DO_NOTHING));
			if (moved != null) {
				moved.resetFallDistance();
				if (moved instanceof LivingEntity living) {
					living.resetCurrentImpulseContext();
				}
			}
		}
		level.playSound(null, feet.x, feet.y, feet.z, SoundEvents.PLAYER_TELEPORT, SoundSource.PLAYERS);
	}

	private static EntityDimensions dimensions(Entity entity, Pose pose) {
		return entity instanceof LivingEntity living ? living.getDimensions(pose) : entity.getDimensions(pose);
	}

	/** Lanceur {@code id}, dans ce niveau ou dans un autre (perle lancée avant un passage de portail). */
	private static @Nullable Entity owner(ServerLevel level, UUID id) {
		Entity owner = level.getEntity(id);
		if (owner != null) {
			return owner;
		}
		for (ServerLevel other : level.getServer().getAllLevels()) {
			if (other != level && (owner = other.getEntity(id)) != null) {
				return owner;
			}
		}
		return null;
	}

	/**
	 * Tests de place de {@link LandingFinder}, à la pose de fin de tick. Cadre : repère local du vaisseau touché ({@code ship}), ou
	 * monde. Une place est libre dans le monde ({@code noCollision}) et dans chaque vaisseau qu'elle recoupe ; une place de pont est
	 * testée dans la boîte locale du vaisseau touché. Un passage est libre si le segment ne traverse aucun bloc du monde (vanilla) et si
	 * une boîte réduite de côté {@link #side}, partie libre devant la face touchée ({@code face}), le suit sans toucher un bloc de
	 * vaisseau. {@code direction} : chemin de la perle (cadre), pour essayer d'abord la sortie par où elle est venue. {@code occupied} :
	 * vaisseau que le lanceur occupait au lancer s'il en est de l'équipage ({@link #crewShip}, null sinon), {@code occupiedFrom} :
	 * centre de sa boîte dans ce repère. {@code budget} : cases de l'arrivée.
	 */
	private static final class LandingSpace implements LandingFinder.Space {
		private final ServerLevel level;
		private final Entity owner;
		private final @Nullable ShipEntity ship;
		private final @Nullable ShipTransform pose;
		private final double width;
		private final @Nullable Direction face;
		private final Vec3 direction;
		private final @Nullable UUID occupied;
		private final @Nullable Vec3 occupiedFrom;
		private final HullEscape.Budget budget;

		LandingSpace(ServerLevel level, Entity owner, @Nullable ShipEntity ship, @Nullable ShipTransform pose, double width, @Nullable Direction face,
			Vec3 direction, @Nullable UUID occupied, @Nullable Vec3 occupiedFrom, HullEscape.Budget budget) {
			this.level = level;
			this.owner = owner;
			this.ship = ship;
			this.pose = pose;
			this.width = width;
			this.face = face;
			this.direction = direction;
			this.occupied = occupied;
			this.occupiedFrom = occupiedFrom;
			this.budget = budget;
		}

		@Override
		public boolean isFree(Vec3 feet, double height, boolean frameAligned) {
			AABB world;
			if (ship != null && pose != null && frameAligned) {
				AABB local = AttachFrames.box((float) width, (float) height, feet);
				if (!ShipLocalCollider.isFree(ship.getStorage(), local)) {
					return false;
				}
				world = pose.toWorldAabb(local);
				return level.noCollision(owner, world) && shipsFree(world, ship);
			}
			world = worldBox(feet, height);
			return level.noCollision(owner, world) && shipsFree(world, null);
		}

		/** Boîte du monde (alignée sur ses axes) dont les pieds sont l'image de {@code feet}. */
		private AABB worldBox(Vec3 feet, double height) {
			return AttachFrames.box((float) width, (float) height, pose != null ? pose.toWorld(feet) : feet);
		}

		/** Libre dans tous les vaisseaux qu'elle recoupe, sauf {@code except} (déjà testé dans son repère). */
		private boolean shipsFree(AABB world, @Nullable ShipEntity except) {
			for (ShipEntity other : ShipManager.get(level).intersecting(world)) {
				if (other != except && (other.isUnreadable() || !ShipLocalCollider.isFree(other.getStorage(), other.getTransform().toLocalAabb(world)))) {
					return false;
				}
			}
			return true;
		}

		/** Côté de la boîte réduite des passages : {@link #PASSAGE}, ou moins pour un lanceur plus petit. */
		private double side(double height) {
			return Math.min(PASSAGE, Math.min(width, height));
		}

		@Override
		public boolean clearPath(Vec3 from, Vec3 to) {
			Vec3 worldFrom = pose != null ? pose.toWorld(from) : from;
			Vec3 worldTo = pose != null ? pose.toWorld(to) : to;
			if (worldFrom.distanceToSqr(worldTo) < 1.0e-12) {
				return true;
			}
			if (level.clip(new ClipContext(worldFrom, worldTo, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, owner)).getType()
				!= HitResult.Type.MISS) {
				return false;
			}
			double side = side(PASSAGE);
			// La boîte réduite part d'une demi-boîte devant la face touchée (contre-revue, mineur 2) : centrée sur l'ancre, elle
			// recoupait le bloc touché, que le balayage ignore ensuite. Elle doit partir libre.
			Vec3 boxFrom = face != null ? from.add(face.getUnitVec3().scale(side / 2.0)) : from;
			Vec3 worldBoxFrom = pose != null ? pose.toWorld(boxFrom) : boxFrom;
			for (ShipEntity other : ShipManager.get(level).intersecting(new AABB(worldBoxFrom, worldTo).inflate(side))) {
				if (other.isUnreadable()) {
					return false;
				}
				ShipTransform otherPose = other.getTransform();
				Vec3 a = other == ship ? boxFrom : otherPose.toLocal(worldBoxFrom);
				Vec3 b = other == ship ? to : otherPose.toLocal(worldTo);
				AABB start = AABB.ofSize(a, side, side, side);
				// Boîte réduite (revue, I1) : un point passe entre des barreaux ou par une porte entrouverte, le joueur non.
				if (!ShipLocalCollider.isFree(other.getStorage(), start) || !budget.spend(start.minmax(start.move(b.subtract(a))), 3)
					|| !ShipLocalCollider.clearPath(other.getStorage(), start, b.subtract(a))) {
					return false;
				}
			}
			return true;
		}

		@Override
		public boolean isReachable(Vec3 feet, double height, boolean frameAligned) {
			AABB world;
			Vec3 center;
			if (ship != null && pose != null && frameAligned) {
				AABB local = AttachFrames.box((float) width, (float) height, feet);
				world = pose.toWorldAabb(local);
				center = pose.toWorld(local.getCenter());
			} else {
				world = worldBox(feet, height);
				center = world.getCenter();
			}
			double side = side(height);
			for (ShipEntity other : ShipManager.get(level).intersecting(world.inflate(MARGIN))) {
				if (other.isUnreadable() || !connected(other, other.getTransform().toLocal(center), side)) {
					return false;
				}
			}
			return true;
		}

		/**
		 * La boîte réduite de côté {@code side} centrée en {@code center} (repère de {@code other}) est-elle hors de ses bornes, ou
		 * libre et reliée : à la boîte qu'occupait le lanceur au lancer, libre, s'il était dans ce vaisseau (passage de boîte réduite) ;
		 * ou à l'extérieur des bornes de tous les vaisseaux, en ligne droite le long d'un des six axes de {@code other}
		 * ({@link HullEscape}). Critère prudent (revue C1, contre-revue K1) : une soute ouverte seulement en biais est refusée, une
		 * coque fermée, par ses blocs, par ceux d'un autre vaisseau ou par le monde, l'est toujours.
		 */
		private boolean connected(ShipEntity other, Vec3 center, double side) {
			ShipBlockStorage storage = other.getStorage();
			BoundingBox bounds = storage.bounds();
			if (bounds == null) {
				return true;
			}
			AABB extent = new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1.0, bounds.maxY() + 1.0, bounds.maxZ() + 1.0);
			AABB box = AABB.ofSize(center, side, side, side);
			if (!box.intersects(extent)) {
				return true;
			}
			if (!ShipLocalCollider.isFree(storage, box)) {
				return false;
			}
			if (occupiedFrom != null && other.getUUID().equals(occupied)) {
				// Couloir de l'équipage (contre-revue I-a, troisième contre-revue C-1) : il part de la boîte du lanceur au lancer, qui
				// doit être libre (sinon le balayage ignorerait le bloc qu'elle recoupe), et ne traverse aucun bloc, ni de ce vaisseau, ni
				// d'un autre (sous-grille comprise), ni du monde.
				AABB start = AABB.ofSize(occupiedFrom, side, side, side);
				if (ShipLocalCollider.isFree(storage, start) && HullEscape.corridorClear(level, owner, other, start, center.subtract(occupiedFrom), budget)) {
					return true;
				}
			}
			for (Direction exit : exits(other)) {
				if (HullEscape.escapes(level, owner, other, box, exit, budget)) {
					return true;
				}
			}
			return false;
		}

		/**
		 * Les six axes de {@code other}, du plus opposé au chemin de la perle au plus aligné : la sortie la plus probable (par où la
		 * perle est venue) d'abord, pour que le budget serve aux arrivées légitimes.
		 */
		private Direction[] exits(ShipEntity other) {
			Vec3 worldPath = pose != null ? pose.toWorldDir(direction) : direction;
			Vec3 back = other.getTransform().toLocalDir(worldPath).reverse();
			Direction[] exits = Direction.values();
			Arrays.sort(exits, (a, b) -> Double.compare(back.dot(b.getUnitVec3()), back.dot(a.getUnitVec3())));
			return exits;
		}
	}
}
