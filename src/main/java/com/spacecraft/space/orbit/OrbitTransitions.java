package com.spacecraft.space.orbit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.dock.ClusterMass;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SliceMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Transitions des vaisseaux d'un niveau à un autre (P6B_DESIGN §3.3, P6C_DESIGN §C), thread serveur : une seule machinerie
 * pour la Terre (rentrée dans l'Overworld par une face, montée au-dessus du point correspondant) et pour les passages entre
 * tranches de l'espace, qui consomme les {@link TransitPlan} d'{@link OrbitMapping}. Un suivi par UUID de vaisseau, créé à
 * l'approche seulement : {@code NONE → APPROACH → attente (WAITING, OBSTRUCTED, TOO_LARGE, OUTSIDE_BORDER) → passage → délai}.
 * <ol>
 *   <li><b>Approche</b> (fin du tick du vaisseau, {@link #onShipTicked}) : à moins de {@code max(64, v × 3 s)} blocs du seuil
 *       (ou de la Terre) en s'en rapprochant, v étant la vitesse d'approche (verticale pour les seuils), ou déjà au-delà, un
 *       ticket de chargement est posé à la destination prévue ({@link OrbitPreload}) : le point de passage est extrapolé à la
 *       vitesse courante, au plus 3 s plus loin, pour que les chunks d'arrivée soient prêts au passage (pause minimale).</li>
 *   <li><b>Au-delà du seuil</b>, tous les {@link OrbitSettings#arrivalRetryTicks} ticks : trop grand, bordure du monde,
 *       chunks de destination complets, puis {@link ArrivalFinder}. En attendant, le vaisseau continue son vol (au travers
 *       de la Terre, qui n'a pas de blocs). Le point d'entrée dans la Terre est noté au premier déclenchement : il ne dérive
 *       pas pendant l'attente.</li>
 *   <li><b>Prêt</b> : la demande entre dans la file, vidée au {@code END_SERVER_TICK} du même tick ({@link ShipTransfer},
 *       rotation de repère du plan).</li>
 * </ol>
 * Le point de transit est le centre de masse du vaisseau, ou celui du groupe amarré dont il est le membre-repère
 * ({@link #transitPosition}) ; la boîte est celle de ses blocs (de tous les membres d'un groupe). Un vaisseau ancré ou
 * endormi au-delà du seuil passe aussi ; un vaisseau illisible jamais. Les joueurs seuls suivent les mêmes règles
 * ({@link PlayerTransit}).
 */
public final class OrbitTransitions {
	/** Suivis par UUID de vaisseau (le même pour la copie recréée dans la destination). */
	private static final Map<UUID, Tracker> TRACKERS = new HashMap<>();
	/** Passages prêts, exécutés en fin de tick serveur. */
	private static final List<Request> QUEUE = new ArrayList<>();
	/** Copies périmées (garde anti-duplication) à retirer en fin de tick. */
	private static final List<ShipEntity> STALE = new ArrayList<>();
	/** Un suivi qui n'est plus mis à jour depuis ce délai est oublié (vaisseau déchargé, retiré). */
	private static final int TRACKER_EXPIRY_TICKS = 200;
	/** Genres dont la destination manquante a déjà été signalée au journal. */
	private static final Set<TransitPlan.Kind> MISSING_WARNED = EnumSet.noneOf(TransitPlan.Kind.class);

	/** Suivi d'un vaisseau près d'un seuil (ou de la Terre). */
	static final class Tracker {
		final OrbitPreload preload = new OrbitPreload();
		OrbitState state = OrbitState.NONE;
		/** Genre du passage suivi (HUD) ; null avant la première approche. */
		TransitPlan.@Nullable Kind kind;
		/** Point d'entrée dans la Terre, noté au premier déclenchement ; oublié dès que la boîte quitte la Terre. */
		EarthMapping.@Nullable SurfacePoint entry;
		long nextAttempt = Long.MIN_VALUE;
		long waitingSince = Long.MIN_VALUE;
		long lastMessage = Long.MIN_VALUE;
		long cooldownUntil = Long.MIN_VALUE;
		long releasePreloadAt = Long.MIN_VALUE;
		long lastSeen;
		boolean queued;
		/** Essais successifs refusés pour obstruction : le délai entre deux essais double à chaque fois (plafonné). */
		int obstructedStreak;
	}

	/**
	 * Objet qui passe : point de transit, boîte monde et vitesse (m/s, monde).
	 *
	 * @param point    centre de masse (du groupe amarré, le cas échéant) ou pieds d'un joueur
	 * @param box      boîte monde des blocs (de tous les membres), ou du joueur
	 * @param velocity vitesse (m/s)
	 */
	record Subject(Vec3 point, AABB box, Vec3 velocity) {
		/** Même objet déplacé de {@code delta} (point de passage prévu pour le préchargement). */
		Subject moved(Vec3 delta) {
			return new Subject(point.add(delta), box.move(delta), velocity);
		}
	}

	private record Request(ShipEntity ship, ServerLevel dest, ShipTransform pose, TransitPlan plan) {
	}

	private OrbitTransitions() {
	}

	public static void initialize() {
		OrbitPreload.initialize();
		TransitSaves.initialize();
		ServerTickEvents.END_SERVER_TICK.register(OrbitTransitions::endServerTick);
		ServerPlayerEvents.LEAVE.register(player -> PlayerTransit.forget(player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			TRACKERS.clear();
			QUEUE.clear();
			STALE.clear();
			MISSING_WARNED.clear();
			PlayerTransit.clear();
		});
	}

	/** État de transit du vaisseau (HUD du pilote, tests, commandes). */
	public static OrbitState state(ShipEntity ship) {
		Tracker tracker = TRACKERS.get(ship.getUUID());
		return tracker == null ? OrbitState.NONE : tracker.state;
	}

	/**
	 * Genre du passage que le vaisseau approche ou attend (HUD : « Orbite » ou « Tranche »,
	 * {@code PilotStatusPayload#transitKind}), ou null hors approche.
	 */
	public static TransitPlan.@Nullable Kind transitKind(ShipEntity ship) {
		Tracker tracker = TRACKERS.get(ship.getUUID());
		return tracker == null || tracker.state == OrbitState.NONE ? null : tracker.kind;
	}

	/** Point d'entrée dans la Terre noté pour ce vaisseau (tests, commandes), ou null. */
	public static EarthMapping.@Nullable SurfacePoint entryPoint(ShipEntity ship) {
		Tracker tracker = TRACKERS.get(ship.getUUID());
		return tracker == null ? null : tracker.entry;
	}

	/** Ticket de préchargement du vaisseau (tests), ou null. */
	public static @Nullable OrbitPreload preload(ShipEntity ship) {
		Tracker tracker = TRACKERS.get(ship.getUUID());
		return tracker == null ? null : tracker.preload;
	}

	/** Vrai pendant le délai qui suit un passage (pas de second passage). */
	public static boolean inCooldown(ShipEntity ship) {
		Tracker tracker = TRACKERS.get(ship.getUUID());
		return tracker != null && ship.level().getGameTime() < tracker.cooldownUntil;
	}

	/** Copie périmée détectée au chargement : retirée en fin de tick serveur (hors des rappels de chargement d'entité). */
	public static void discardLater(ShipEntity ship) {
		STALE.add(ship);
	}

	// --- Niveaux et situations (communs aux vaisseaux et aux joueurs seuls) ---------------------------------------------

	/**
	 * Situation d'un objet dans son niveau : montée dans l'Overworld, Terre ou tranche voisine dans l'espace ; null ailleurs
	 * (Nether, End hors surcharge de test).
	 *
	 * @param entryFace face d'entrée dans la Terre déjà notée, ou null
	 */
	static OrbitMapping.@Nullable Approach approach(ServerLevel level, Subject subject, @Nullable EarthFace entryFace) {
		if (level.dimension() == Level.OVERWORLD) {
			return OrbitMapping.fromOverworld(subject.point(), subject.velocity());
		}
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty()) {
			return null;
		}
		return OrbitMapping.fromSlice(slice.getAsInt(), SpaceSliceLevels.range(), EarthLayouts.current(level.getServer()), subject.point(),
			subject.box(), subject.velocity(), entryFace);
	}

	/** Le niveau peut avoir des passages (Overworld ou tranche) : garde bon marché avant tout calcul. */
	static boolean hasTransits(ServerLevel level) {
		return level.dimension() == Level.OVERWORLD || SpaceSliceLevels.isSlice(level.dimension());
	}

	/**
	 * Niveau d'arrivée d'un passage depuis {@code from} pour le point de transit {@code point} : l'Overworld (ou la dimension
	 * qui le joue en test, {@link TestHooks#orbitDestination()}) pour une rentrée, la tranche 0 pour une montée, la tranche
	 * voisine entre tranches, boucle verticale comprise, ou celle du saut direct d'une entité restée loin dans l'ancien vide
	 * ({@link SliceMapping#destination}) ; null s'il n'est pas chargé (pack de données retiré, tranche absente ou sans voisine).
	 */
	static @Nullable ServerLevel destination(ServerLevel from, TransitPlan.Kind kind, Vec3 point) {
		MinecraftServer server = from.getServer();
		ServerLevel dest = switch (kind) {
			case ORBIT_DOWN -> {
				ResourceKey<Level> forced = TestHooks.orbitDestination();
				yield server.getLevel(forced != null ? forced : Level.OVERWORLD);
			}
			case ORBIT_UP -> SpaceSliceLevels.level(server, 0);
			case SLICE_UP, SLICE_DOWN -> {
				OptionalInt slice = SpaceSliceLevels.indexOf(from);
				SliceMapping.Direction direction = OrbitMapping.direction(kind);
				SpaceSlices.Range range = SpaceSliceLevels.range();
				yield slice.isEmpty() || direction == null || range == null || !range.hasNeighbours(slice.getAsInt()) ? null
					: SpaceSliceLevels.level(server, SliceMapping.destination(slice.getAsInt(), direction, point.y, range));
			}
		};
		if (dest == null && MISSING_WARNED.add(kind)) {
			SpaceCraft.LOGGER.warn("Niveau d'arrivée absent pour un passage {} depuis {} (pack de données retiré, tranche absente ?) : aucun passage",
				kind, from.dimension().identifier());
		}
		return dest;
	}

	/**
	 * Plan du passage {@code kind} de l'objet {@code subject} vers {@code dest}.
	 *
	 * @param entry           point d'entrée dans la Terre déjà noté (rentrée), ou null : celui du point de transit
	 * @param rotatesWithFrame la boîte de l'objet tourne avec le repère (vaisseau) ou reste droite (joueur) : écart de la
	 *                        montée mesuré depuis la bonne boîte
	 */
	static TransitPlan plan(ServerLevel from, TransitPlan.Kind kind, Subject subject, EarthMapping.@Nullable SurfacePoint entry, ServerLevel dest,
		boolean rotatesWithFrame) {
		return switch (kind) {
			case ORBIT_DOWN -> {
				EarthLayout layout = EarthLayouts.current(from.getServer());
				EarthMapping.SurfacePoint point = entry != null ? entry : EarthMapping.entryPoint(layout, subject.point());
				double penetration = EarthMapping.penetration(layout, point.face(), new Vec3(subject.box().minX, subject.box().minY, subject.box().minZ),
					new Vec3(subject.box().maxX, subject.box().maxY, subject.box().maxZ));
				yield OrbitMapping.toOverworld(layout, point, Math.max(0.0, penetration), dest.dimension());
			}
			case ORBIT_UP -> {
				TransitPlan up = OrbitMapping.toSpace(EarthLayouts.current(from.getServer()), subject.point(), dest.dimension());
				AABB relative = rotatesWithFrame ? up.rotatedRelative(subject.box(), subject.point()) : subject.box().move(subject.point().reverse());
				yield up.withClearance(relative);
			}
			case SLICE_UP, SLICE_DOWN -> {
				SliceMapping.Direction direction = OrbitMapping.direction(kind);
				yield OrbitMapping.slice(direction, sliceSteps(from, direction, subject.point()), subject.point(), dest.dimension());
			}
		};
	}

	/**
	 * Pas du passage de tranche depuis {@code from} au point de transit {@code point} ({@link SliceMapping#steps} : ±1, ou
	 * saut direct depuis l'ancien vide) ; un pas si la tranche n'a pas de voisine (le niveau d'arrivée manque alors).
	 */
	static int sliceSteps(ServerLevel from, SliceMapping.Direction direction, Vec3 point) {
		OptionalInt slice = SpaceSliceLevels.indexOf(from);
		SpaceSlices.Range range = SpaceSliceLevels.range();
		return slice.isEmpty() || range == null || !range.hasNeighbours(slice.getAsInt()) ? direction.step()
			: SliceMapping.steps(slice.getAsInt(), direction, point.y, range);
	}

	/** Point de passage prévu : le point de transit extrapolé à la vitesse courante jusqu'au seuil, au plus 3 s. */
	static Subject predicted(Subject subject, OrbitMapping.Approach approach) {
		double travel = approach.travelSeconds();
		return travel <= 0.0 ? subject : subject.moved(subject.velocity().scale(travel));
	}

	// --- Fin du tick d'un vaisseau ----------------------------------------------------------------

	/** Fin du tick serveur d'un vaisseau : approche, préchargement, attente et mise en file. Garde bon marché. */
	public static void onShipTicked(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level) || ship.isUnreadable() || ship.isRemoved() || !hasTransits(level)) {
			return;
		}
		ShipCluster cluster = ship.dock().cluster();
		if (cluster != null && (!cluster.isDynamic() || cluster.frame() != ship)) {
			// Groupe amarré (P8, lot B) : seul le membre-repère d'un groupe dynamique décide pour le groupe ; un groupe statique
			// (ancré, relié au monde) ou retenu ne passe jamais.
			return;
		}
		long now = level.getGameTime();
		Tracker tracker = TRACKERS.get(ship.getUUID());
		if (tracker == null && farFromTransits(level, ship)) {
			return;
		}
		Subject subject = subject(ship);
		OrbitMapping.Approach approach = approach(level, subject, frozenFace(tracker));
		boolean approaching = approach != null && approach.approaching();
		if (tracker == null) {
			if (!approaching) {
				return;
			}
			tracker = new Tracker();
			TRACKERS.put(ship.getUUID(), tracker);
		}
		tracker.lastSeen = now;
		if (now < tracker.cooldownUntil) {
			releasePreloadIfDue(tracker, now);
			return;
		}
		releasePreloadIfDue(tracker, now);
		if (!approaching) {
			if (now < tracker.releasePreloadAt) {
				// Passé récemment et reparti loin de tout seuil : le préchargement reste jusqu'à son terme
				// (OrbitSettings#preloadReleaseTicks après le passage), puis le suivi est oublié.
				tracker.state = OrbitState.NONE;
				return;
			}
			forget(ship.getUUID());
			return;
		}
		follow(tracker, approach, level, subject);
		if (tracker.queued) {
			return;
		}
		// Point de passage : celui du vaisseau au-delà du seuil, sinon prévu au seuil (même point pour le niveau et le plan).
		Subject target = approach.past() ? subject : predicted(subject, approach);
		ServerLevel dest = destination(level, approach.kind(), target.point());
		if (dest == null) {
			return;
		}
		if (tooLarge(ship)) {
			// Ses chunks de destination ne pourraient pas tous être chargés : refus annoncé dès l'approche, sans préchargement.
			tracker.preload.release();
			tracker.state = OrbitState.TOO_LARGE;
			if (approach.past()) {
				if (tracker.waitingSince == Long.MIN_VALUE) {
					tracker.waitingSince = now;
				}
				notifyWaiting(ship, tracker, now);
			}
			return;
		}

		// Préchargement : destination prévue, le vaisseau ayant parcouru au plus 3 s vers le seuil.
		TransitPlan planned = plan(level, approach.kind(), target, tracker.entry, dest, true);
		Vec3 frameArrival = planned.map(target.point(), predictedFrame(ship, subject, approach));
		tracker.preload.update(dest, ChunkPos.containing(BlockPos.containing(frameArrival)), preloadRadius(ship, planned), now);
		if (!approach.past()) {
			tracker.state = OrbitState.APPROACH;
			tracker.waitingSince = Long.MIN_VALUE;
			return;
		}
		if (tracker.waitingSince == Long.MIN_VALUE) {
			tracker.waitingSince = now;
		}
		if (now < tracker.nextAttempt) {
			return;
		}
		tracker.nextAttempt = now + OrbitSettings.arrivalRetryTicks;
		ShipTransform pose = framePose(ship, subject, planned);
		ArrivalFinder.Result result = evaluate(ship, planned, dest, pose, tracker);
		if (result != null && result.outcome() == ArrivalFinder.Outcome.FOUND) {
			tracker.obstructedStreak = 0;
			tracker.queued = true;
			QUEUE.add(new Request(ship, dest, result.pose(), planned));
			return;
		}
		if (result != null && result.outcome() == ArrivalFinder.Outcome.OBSTRUCTED) {
			// Destination encombrée : chaque recherche coûte (jusqu'à des milliers de boîtes) ; on espace les essais.
			tracker.nextAttempt = now + obstructedRetryDelay(++tracker.obstructedStreak);
		} else {
			tracker.obstructedStreak = 0;
		}
		notifyWaiting(ship, tracker, now);
	}

	/**
	 * Vaisseau seul loin de tout passage, d'après son centre de masse et son rayon englobant (borne prudente de la distance
	 * d'anticipation : {@code 64 + |v| × 3 s}) : aucun calcul de boîte ni de situation à ce tick. Faux pour un groupe amarré
	 * (son centre de masse n'est pas celui du membre-repère). Avec la boucle verticale, toute tranche d'une pile d'au moins
	 * deux tranches a une voisine de chaque côté : ses deux seuils comptent ; seule une tranche sans voisine (pile d'une
	 * tranche, tranche hors de la plage contiguë) n'en a aucun.
	 */
	static boolean farFromTransits(ServerLevel level, ShipEntity ship) {
		if (ship.dock().cluster() != null) {
			return false;
		}
		double margin = ship.getBoundingRadius() + OrbitSettings.preloadMinBlocks + ship.getVelocity().length() * OrbitSettings.preloadLeadSeconds;
		Vec3 position = ship.position();
		if (level.dimension() == Level.OVERWORLD) {
			return position.y < OrbitSettings.toSpaceY() - margin;
		}
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (slice.isEmpty()) {
			return true;
		}
		int index = slice.getAsInt();
		SpaceSlices.Range range = SpaceSliceLevels.range();
		boolean sliceTransits = range != null && range.hasNeighbours(index);
		boolean nearUpper = position.y >= SpaceSlices.THRESHOLD - margin;
		boolean nearLower = position.y <= -(SpaceSlices.THRESHOLD - margin);
		if (sliceTransits && (nearUpper || nearLower)) {
			return false;
		}
		return index != 0 || EarthMapping.distanceToSurface(EarthLayouts.current(level.getServer()), position) > margin;
	}

	/**
	 * Met le suivi à jour pour la situation courante : un autre genre de passage repart de zéro ; le point d'entrée dans la
	 * Terre est noté au premier déclenchement et oublié dès que la boîte quitte la Terre.
	 */
	private static void follow(Tracker tracker, OrbitMapping.Approach approach, ServerLevel level, Subject subject) {
		if (tracker.kind != approach.kind()) {
			tracker.kind = approach.kind();
			tracker.entry = null;
			tracker.waitingSince = Long.MIN_VALUE;
			tracker.nextAttempt = Long.MIN_VALUE;
			tracker.obstructedStreak = 0;
		}
		if (approach.kind() != TransitPlan.Kind.ORBIT_DOWN || !approach.past()) {
			tracker.entry = null;
		} else if (tracker.entry == null) {
			tracker.entry = EarthMapping.entryPoint(EarthLayouts.current(level.getServer()), subject.point());
		}
	}

	private static @Nullable EarthFace frozenFace(@Nullable Tracker tracker) {
		return tracker == null || tracker.entry == null ? null : tracker.entry.face();
	}

	/** Position du membre-repère au point de passage prévu (même décalage que le point de transit). */
	private static Vec3 predictedFrame(ShipEntity ship, Subject subject, OrbitMapping.Approach approach) {
		double travel = approach.travelSeconds();
		return travel <= 0.0 ? ship.position() : ship.position().add(subject.velocity().scale(travel));
	}

	/** Pose prévue du membre-repère : déplacement rigide du plan appliqué à sa pose courante. */
	private static ShipTransform framePose(ShipEntity ship, Subject subject, TransitPlan plan) {
		ShipTransform current = ship.getTransform();
		Vec3 position = plan.map(subject.point(), ship.position());
		return new ShipTransform(new Vector3d(position.x, position.y, position.z), plan.rotate(current.rotation()), current.centerOfMass());
	}

	/**
	 * Délai avant le prochain essai après {@code streak} refus pour obstruction : {@link OrbitSettings#arrivalRetryTicks}
	 * doublé à chaque refus, plafonné à {@link OrbitSettings#maxObstructedRetryTicks}.
	 */
	static int obstructedRetryDelay(int streak) {
		long delay = (long) OrbitSettings.arrivalRetryTicks << Math.min(Math.max(streak - 1, 0), 16);
		return (int) Math.min(delay, Math.max(OrbitSettings.arrivalRetryTicks, OrbitSettings.maxObstructedRetryTicks));
	}

	/** Vaisseau trop grand : le ticket plafonné ne couvrirait pas ses chunks de destination (P6B_DESIGN §3.3). */
	static boolean tooLarge(ShipEntity ship) {
		return ShipChunkTicket.requiredRadius(boundingRadius(ship), 0.0) > Math.max(ShipChunkTicket.MIN_LOAD_RADIUS, ShipSettings.maxTicketRadius);
	}

	/**
	 * Rayon (chunks) du préchargement : le vaisseau et les décalages d'{@link ArrivalFinder} (anneaux ; plus le pas vers
	 * l'intérieur quand il est horizontal, montée par une face latérale), plafonné.
	 */
	static int preloadRadius(ShipEntity ship, TransitPlan plan) {
		double margin = plan.search().inwardIsVertical() ? ArrivalFinder.MAX_HORIZONTAL_OFFSET : ArrivalFinder.MAX_INWARD;
		int radius = ShipChunkTicket.loadRadius(boundingRadius(ship) + margin, 0.0) + 1;
		return Math.min(radius, Math.max(ShipChunkTicket.MIN_LOAD_RADIUS, ShipSettings.maxTicketRadius) + 1);
	}

	/** Groupe dynamique dont {@code ship} est le membre-repère, ou null (vaisseau seul). */
	private static @Nullable ShipCluster dynamicGroup(ShipEntity ship) {
		ShipCluster cluster = ship.dock().cluster();
		return cluster != null && cluster.isDynamic() && cluster.frame() == ship && cluster.size() > 1 ? cluster : null;
	}

	/** Point qui décide du passage : centre de masse du groupe amarré (P8_DESIGN §5.8), sinon du vaisseau (monde). */
	public static Vec3 transitPosition(ShipEntity ship) {
		ShipCluster cluster = dynamicGroup(ship);
		if (cluster == null) {
			return ship.position();
		}
		ClusterMass.Composite composite = cluster.composite();
		ShipTransform pose = ship.getTransform();
		Vector3d center = ClusterMass.centerWorld(pose.position(), pose.rotation(), ship.getCenterOfMass(), composite.centerOfMass(), new Vector3d());
		return new Vec3(center.x, center.y, center.z);
	}

	/** Objet qui passe : point de transit, boîte monde des blocs (de tous les membres), vitesse du membre-repère. */
	static Subject subject(ShipEntity ship) {
		Vec3 point = transitPosition(ship);
		AABB bounds = localBounds(ship);
		AABB box = bounds == null ? new AABB(point, point) : ship.getTransform().toWorldAabb(bounds);
		return new Subject(point, box, AttachFrames.toVec3(ship.getVelocity()));
	}

	/**
	 * Rayon englobant autour du centre de masse du membre-repère : celui du vaisseau, ou du groupe amarré (coins des blocs
	 * de chaque membre ramenés dans le repère du membre-repère).
	 */
	static double boundingRadius(ShipEntity ship) {
		ShipCluster cluster = dynamicGroup(ship);
		if (cluster == null) {
			return ship.getBoundingRadius();
		}
		double radius = 0.0;
		Vector3d corner = new Vector3d();
		for (ShipEntity member : cluster.members()) {
			var bounds = member.getStorage().bounds();
			if (bounds == null) {
				continue;
			}
			LocalTransform transform = cluster.transformOf(member);
			for (int i = 0; i < 8; i++) {
				transform.apply((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
					(i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1, corner);
				radius = Math.max(radius, corner.distance(ship.getCenterOfMass()));
			}
		}
		return radius;
	}

	/**
	 * Boîtes locales des blocs solides, repère du membre-repère : celles du vaisseau, ou de tous les membres du groupe
	 * ramenées par {@code T_i} (AABB conservatrices si le lien n'est pas axial).
	 */
	private static List<AABB> solidBoxes(ShipEntity ship) {
		ShipCluster cluster = dynamicGroup(ship);
		if (cluster == null) {
			return ArrivalFinder.solidBoxes(ship.getStorage());
		}
		List<AABB> boxes = new ArrayList<>();
		for (ShipEntity member : cluster.members()) {
			LocalTransform transform = cluster.transformOf(member);
			for (AABB box : ArrivalFinder.solidBoxes(member.getStorage())) {
				boxes.add(member == ship ? box : transformed(transform, box));
			}
		}
		return boxes;
	}

	/** AABB englobant l'image d'une boîte par une transformation (exacte pour une rotation axiale). */
	private static AABB transformed(LocalTransform transform, AABB box) {
		double minX = Double.MAX_VALUE;
		double minY = Double.MAX_VALUE;
		double minZ = Double.MAX_VALUE;
		double maxX = -Double.MAX_VALUE;
		double maxY = -Double.MAX_VALUE;
		double maxZ = -Double.MAX_VALUE;
		Vector3d corner = new Vector3d();
		for (int i = 0; i < 8; i++) {
			transform.apply((i & 1) == 0 ? box.minX : box.maxX, (i & 2) == 0 ? box.minY : box.maxY, (i & 4) == 0 ? box.minZ : box.maxZ, corner);
			minX = Math.min(minX, corner.x);
			minY = Math.min(minY, corner.y);
			minZ = Math.min(minZ, corner.z);
			maxX = Math.max(maxX, corner.x);
			maxY = Math.max(maxY, corner.y);
			maxZ = Math.max(maxZ, corner.z);
		}
		return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/** Passage effectif : le groupe amarré dont {@code ship} est le repère, ou le vaisseau seul. */
	private static @Nullable ShipEntity transferShipOrGroup(ShipEntity ship, ServerLevel dest, Vec3 position, TransitPlan plan) {
		ShipCluster cluster = dynamicGroup(ship);
		return cluster != null ? ShipTransfer.transferCluster(cluster.members(), dest, position, plan.rotation(), plan.message())
			: ShipTransfer.transfer(ship, dest, position, plan.rotation(), plan.message());
	}

	/**
	 * Contrôles d'un vaisseau au-delà du seuil, dans l'ordre (chacun a son état HUD) : trop grand, bordure du monde, chunks
	 * prêts, place libre. Renvoie le résultat de la recherche d'arrivée, ou null si un contrôle préalable échoue.
	 */
	private static ArrivalFinder.@Nullable Result evaluate(ShipEntity ship, TransitPlan plan, ServerLevel dest, ShipTransform planned,
		Tracker tracker) {
		double radius = boundingRadius(ship);
		if (tooLarge(ship)) {
			tracker.state = OrbitState.TOO_LARGE;
			return null;
		}
		if (TestHooks.transitHeld(ship.getUUID())) {
			// Destination « pas prête » imposée par un test (point d'entrée figé pendant l'attente).
			tracker.state = OrbitState.WAITING;
			return null;
		}
		Vector3d position = new Vector3d(planned.position());
		if (!dest.getWorldBorder().isWithinBounds(position.x, position.z, radius)) {
			tracker.state = OrbitState.OUTSIDE_BORDER;
			return null;
		}
		AABB bounds = localBounds(ship);
		if (bounds == null) {
			tracker.state = OrbitState.OBSTRUCTED;
			return null;
		}
		AABB world = planned.toWorldAabb(bounds);
		// Puis les vaisseaux de toute la zone préchargée : un grand vaisseau dont le chunk n'est pas encore lu serait invisible.
		ChunkPos preloaded = tracker.preload.chunk();
		if (!LevelOccupancyProbe.chunksReady(dest, world.inflate(16.0))
			|| preloaded != null && !LevelOccupancyProbe.shipsReady(dest, preloaded, tracker.preload.radius())) {
			tracker.state = OrbitState.WAITING;
			return null;
		}
		ArrivalFinder.Result result = ArrivalFinder.find(new LevelOccupancyProbe(dest), solidBoxes(ship), bounds, planned, plan.search());
		tracker.state = switch (result.outcome()) {
			case FOUND -> tracker.state;
			case OBSTRUCTED -> OrbitState.OBSTRUCTED;
			case NOT_READY -> OrbitState.WAITING;
		};
		return result;
	}

	/** Boîte locale des blocs (repère du membre-repère, tous les membres d'un groupe amarré), ou null sans bloc. */
	private static @Nullable AABB localBounds(ShipEntity ship) {
		var b = ship.getStorage().bounds();
		AABB own = b == null ? null : new AABB(b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1);
		ShipCluster cluster = dynamicGroup(ship);
		if (cluster == null) {
			return own;
		}
		AABB union = own;
		for (ShipEntity member : cluster.members()) {
			var mb = member.getStorage().bounds();
			if (member == ship || mb == null) {
				continue;
			}
			AABB box = transformed(cluster.transformOf(member), new AABB(mb.minX(), mb.minY(), mb.minZ(), mb.maxX() + 1, mb.maxY() + 1, mb.maxZ() + 1));
			union = union == null ? box : union.minmax(box);
		}
		return union;
	}

	/** Message au pilote dans la barre d'action, toutes les 5 s, si l'attente dure plus de 2 s. */
	private static void notifyWaiting(ShipEntity ship, Tracker tracker, long now) {
		if (now - tracker.waitingSince < OrbitSettings.waitMessageDelayTicks || now - tracker.lastMessage < OrbitSettings.waitMessageIntervalTicks) {
			return;
		}
		tracker.lastMessage = now;
		String prefix = tracker.kind == null ? "message.spacecraft.orbit." : tracker.kind.messagePrefix();
		String key = prefix + switch (tracker.state) {
			case OBSTRUCTED -> "obstructed";
			case TOO_LARGE -> "too_large";
			case OUTSIDE_BORDER -> "outside_border";
			default -> "loading";
		};
		Component message = Component.translatable(key);
		if (ship.controllingPilot() instanceof ServerPlayer pilot) {
			pilot.sendOverlayMessage(message);
		}
		if (tracker.state != OrbitState.WAITING) {
			SpaceCraft.LOGGER.info("Vaisseau {} en attente de passage {} en {} : {}", ship.getUUID(), tracker.kind, ship.blockPosition().toShortString(),
				tracker.state);
		}
	}

	private static void releasePreloadIfDue(Tracker tracker, long now) {
		if (tracker.releasePreloadAt != Long.MIN_VALUE && now >= tracker.releasePreloadAt) {
			tracker.preload.release();
			tracker.releasePreloadAt = Long.MIN_VALUE;
		}
	}

	private static void forget(UUID uuid) {
		Tracker tracker = TRACKERS.remove(uuid);
		if (tracker != null) {
			tracker.preload.release();
		}
	}

	// --- Fin du tick serveur -------------------------------------------------------------------------

	/** Copies périmées retirées, puis passages prêts exécutés (dans l'ordre : le second voit le premier arrivé), puis joueurs seuls. */
	static void endServerTick(MinecraftServer server) {
		if (!STALE.isEmpty()) {
			for (ShipEntity ship : List.copyOf(STALE)) {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
			STALE.clear();
		}
		if (!QUEUE.isEmpty()) {
			List<Request> requests = List.copyOf(QUEUE);
			QUEUE.clear();
			for (Request request : requests) {
				execute(request);
			}
		}
		if (!TRACKERS.isEmpty() && server.getTickCount() % 20 == 0) {
			sweep(server);
		}
		PlayerTransit.tick(server);
	}

	/**
	 * Revalide (même tick : seul un vaisseau arrivé plus tôt dans la file a pu changer la destination ; le vaisseau doit
	 * toujours être au-delà du seuil, pour le même passage) puis transfère.
	 */
	private static void execute(Request request) {
		ShipEntity ship = request.ship();
		Tracker tracker = TRACKERS.get(ship.getUUID());
		if (tracker != null) {
			tracker.queued = false;
		}
		if (ship.isRemoved() || ship.isUnreadable() || !(ship.level() instanceof ServerLevel source)) {
			return;
		}
		OrbitMapping.Approach approach = approach(source, subject(ship), frozenFace(tracker));
		if (approach == null || !approach.past() || approach.kind() != request.plan().kind()) {
			return;
		}
		AABB bounds = localBounds(ship);
		if (bounds == null) {
			return;
		}
		ArrivalFinder.Result check = ArrivalFinder.find(new LevelOccupancyProbe(request.dest()), solidBoxes(ship), bounds, request.pose(),
			request.plan().search());
		if (check.outcome() != ArrivalFinder.Outcome.FOUND) {
			if (tracker != null) {
				tracker.state = check.outcome() == ArrivalFinder.Outcome.OBSTRUCTED ? OrbitState.OBSTRUCTED : OrbitState.WAITING;
			}
			return;
		}
		ShipTransform pose = check.pose();
		long now = source.getGameTime();
		ShipEntity arrived = transferShipOrGroup(ship, request.dest(), new Vec3(pose.position().x(), pose.position().y(), pose.position().z()),
			request.plan());
		if (tracker != null) {
			if (arrived != null) {
				onArrived(tracker, now);
			} else {
				tracker.nextAttempt = now + OrbitSettings.arrivalRetryTicks;
			}
		}
	}

	/** Suivi après un passage réussi : délai sans nouveau passage, préchargement rendu un peu plus tard. */
	private static void onArrived(Tracker tracker, long now) {
		tracker.state = OrbitState.NONE;
		tracker.entry = null;
		tracker.cooldownUntil = now + OrbitSettings.transitCooldownTicks;
		tracker.releasePreloadAt = now + OrbitSettings.preloadReleaseTicks;
		tracker.waitingSince = Long.MIN_VALUE;
		tracker.nextAttempt = Long.MIN_VALUE;
		tracker.obstructedStreak = 0;
		tracker.lastSeen = now;
	}

	/** Suivis périmés (vaisseau déchargé ou retiré sans repasser par son tick) : tickets rendus, suivi oublié. */
	private static void sweep(MinecraftServer server) {
		long now = server.overworld().getGameTime();
		Iterator<Map.Entry<UUID, Tracker>> iterator = TRACKERS.entrySet().iterator();
		while (iterator.hasNext()) {
			Tracker tracker = iterator.next().getValue();
			releasePreloadIfDue(tracker, now);
			if (now - tracker.lastSeen > TRACKER_EXPIRY_TICKS) {
				tracker.preload.release();
				iterator.remove();
			}
		}
	}

	/**
	 * Commande de débogage ({@code /spacecraft orbit go}) : passage immédiat si la destination est prête (mêmes contrôles qu'en
	 * vol, sans exiger le seuil). Depuis l'Overworld, montée comme au seuil ; depuis la tranche 0, entrée dans la Terre au
	 * point de la face la plus proche (projection du point de transit, sans pénétration) ; depuis une autre tranche, passage
	 * vers la tranche voisine du côté de son y (boucle comprise). Renvoie l'état obtenu ; {@code null} si le vaisseau est passé.
	 */
	public static @Nullable OrbitState forceTransit(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return OrbitState.NONE;
		}
		Subject subject = subject(ship);
		TransitPlan.Kind kind;
		EarthMapping.SurfacePoint entry = null;
		Subject from = subject;
		OptionalInt slice = SpaceSliceLevels.indexOf(level);
		if (level.dimension() == Level.OVERWORLD) {
			kind = TransitPlan.Kind.ORBIT_UP;
			from = subject.moved(new Vec3(0.0, Math.max(0.0, OrbitSettings.toSpaceY() - subject.point().y), 0.0));
		} else if (slice.isPresent() && slice.getAsInt() == 0) {
			kind = TransitPlan.Kind.ORBIT_DOWN;
			entry = EarthMapping.entryPoint(EarthLayouts.current(level.getServer()), subject.point());
		} else if (slice.isPresent()) {
			SpaceSlices.Range range = SpaceSliceLevels.range();
			SliceMapping.Direction direction = range == null ? null : SliceMapping.routeFrom(slice.getAsInt(), subject.point().y, range);
			if (direction == null) {
				return OrbitState.NONE;
			}
			kind = OrbitMapping.kind(direction);
			// Comme au seuil : y local ramené au seuil s'il est en deçà (arrivée à ∓2016, bande morte intacte).
			double threshold = SliceMapping.threshold(direction);
			double y = direction == SliceMapping.Direction.UP ? Math.max(subject.point().y, threshold) : Math.min(subject.point().y, threshold);
			from = subject.moved(new Vec3(0.0, y - subject.point().y, 0.0));
		} else {
			return OrbitState.NONE;
		}
		ServerLevel dest = destination(level, kind, from.point());
		if (dest == null) {
			return OrbitState.NONE;
		}
		Tracker tracker = TRACKERS.computeIfAbsent(ship.getUUID(), uuid -> new Tracker());
		long now = level.getGameTime();
		tracker.lastSeen = now;
		tracker.kind = kind;
		TransitPlan plan = plan(level, kind, from, entry, dest, true);
		Vec3 framePosition = plan.map(from.point(), ship.position().add(from.point().subtract(subject.point())));
		ShipTransform current = ship.getTransform();
		ShipTransform pose = new ShipTransform(new Vector3d(framePosition.x, framePosition.y, framePosition.z), plan.rotate(current.rotation()),
			current.centerOfMass());
		tracker.preload.update(dest, ChunkPos.containing(BlockPos.containing(framePosition)), preloadRadius(ship, plan), now);
		ArrivalFinder.Result result = evaluate(ship, plan, dest, pose, tracker);
		if (result == null || result.outcome() != ArrivalFinder.Outcome.FOUND) {
			return tracker.state;
		}
		ShipTransform found = result.pose();
		ShipEntity arrived = transferShipOrGroup(ship, dest, new Vec3(found.position().x(), found.position().y(), found.position().z()), plan);
		if (arrived == null) {
			return OrbitState.WAITING;
		}
		onArrived(tracker, now);
		return null;
	}

	/**
	 * Plan qu'aurait le vaisseau s'il passait maintenant (commande {@code orbit status}) : passage du côté de sa situation,
	 * point d'entrée noté s'il y en a un ; null s'il n'a aucun passage possible ou si la destination manque.
	 */
	public static @Nullable TransitPlan currentPlan(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return null;
		}
		Tracker tracker = TRACKERS.get(ship.getUUID());
		Subject subject = subject(ship);
		OrbitMapping.Approach approach = approach(level, subject, frozenFace(tracker));
		ServerLevel dest = approach == null ? null : destination(level, approach.kind(), subject.point());
		if (dest == null) {
			return null;
		}
		return plan(level, approach.kind(), subject, tracker == null ? null : tracker.entry, dest, true);
	}

	/** Distance (blocs) au seuil ou à la Terre du passage qui concerne le vaisseau (commande {@code orbit status}), NaN sans passage. */
	public static double distanceToTransit(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return Double.NaN;
		}
		Tracker tracker = TRACKERS.get(ship.getUUID());
		OrbitMapping.Approach approach = approach(level, subject(ship), frozenFace(tracker));
		return approach == null ? Double.NaN : approach.distance();
	}
}
