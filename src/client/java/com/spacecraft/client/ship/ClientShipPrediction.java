package com.spacecraft.client.ship;

import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.network.payload.ShipFlightModelPayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipWheelWarmStartPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.PilotPredictor;
import com.spacecraft.ship.control.PredictedFlight;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.physics.VehicleGravity;
import com.spacecraft.ship.wheel.WheelDrive;
import com.spacecraft.ship.wheel.WheelSet;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Prédiction du vaisseau piloté par le joueur local (P8_DESIGN §8.3, lot E) : source de pose
 * {@link ClientShipState.OverrideSource#PREDICTION}. Le vaisseau répond à l'entrée du pilote dès le tick où elle est
 * collectée, sans attendre l'aller-retour : le modèle de vol commun ({@link PredictedFlight}, contacts avec le monde client
 * compris) avance l'état prédit d'un tick par entrée, et chaque pose du serveur le confirme ou le rebase avec rejeu des
 * entrées non confirmées ({@link PilotPredictor}) ; l'écart de rebasage est lissé (0,1 s), recalé au-delà de 2 blocs ou 15°.
 * Caméra (M5 par {@link ShipCameraFrame}), rendu, visée, joueurs attachés et HUD lisent la pose du vaisseau : ils suivent la
 * pose prédite sans autre code.
 *
 * <p>Coupée (repli sur l'interpolation, fondu de {@value #FADE_TICKS} ticks dans chaque sens) : hors des commandes, groupe
 * amarré, pose sans accusé ou marquée contact avec un autre vaisseau, amarré, gelé, garé ou sous le monde, modèle de vol
 * absent, invalide, inactif ou périmé, trop d'entrées non confirmées, monde client indisponible ; ou par
 * {@code -Dspacecraft.pilotPrediction=false}.
 *
 * <p>Véhicule à roues (WHEELS_DESIGN, lot R3) : le corps prédit porte le jeu de roues reçu ({@link ClientWheels},
 * {@code ShipWheelsPayload}), de la version annoncée par le modèle de vol ({@link FlightModel#wheelVersion}) ; roues non reçues ou
 * d'une autre version : prédiction coupée jusqu'à ce qu'elles arrivent. Frein à main et braquage global sont prédits
 * ({@link PilotPredictor}), le rayon englobant compte les volumes balayés des roues comme celui du serveur.
 *
 * <p>Ordre d'un tick client ({@code START_LEVEL_TICK}) : simulateur de latence des tests, entrée du pilote collectée,
 * numérotée, envoyée et notée ({@link #recordInput}), puis avance des poses ({@link ClientShipState#advanceAll}) qui appelle
 * {@link #advance}. Thread du client.
 */
public final class ClientShipPrediction implements ClientShipState.PoseOverride {
	/** Propriété système : {@code false} coupe la prédiction. */
	public static final String PROPERTY = "spacecraft.pilotPrediction";
	/** Fondu vers ou depuis l'interpolation (ticks client) : 0,2 s. */
	public static final int FADE_TICKS = 4;
	/** Modèle de vol plus vieux que ce nombre de ticks serveur, par rapport à la dernière pose : prédiction coupée. */
	public static final int MODEL_STALE_TICKS = 40;
	/** Drapeaux de pose qui coupent la prédiction (§8.3). */
	private static final int CUT_FLAGS = ShipPosePayload.SHIP_CONTACT | ShipPosePayload.DOCKED | ShipPosePayload.FROZEN
		| ShipPosePayload.PARKED | ShipPosePayload.BELOW_WORLD;

	private static final ClientShipPrediction INSTANCE = new ClientShipPrediction();
	private static boolean enabled = !"false".equalsIgnoreCase(System.getProperty(PROPERTY, "true"));
	private static int nextSeq = 1;

	// --- Session : vaisseau piloté ---------------------------------------------------------------------
	private static int shipId = -1;
	private static final PilotPredictor PREDICTOR = new PilotPredictor();
	private static PredictedFlight flight = new PredictedFlight();
	private static CollisionBody collision = new CollisionBody();
	private static @Nullable ShipFlightModelPayload model;
	/** Jeu de roues du corps prédit (propre à la prédiction : état d'exécution et démarrage à chaud), et sa version. */
	private static @Nullable WheelSet wheels;
	private static int wheelsVersion = Integer.MIN_VALUE;
	/** Démarrages à chaud des roues reçus du serveur, par tick serveur (les plus récents). */
	private static final java.util.TreeMap<Long, ShipWheelWarmStartPayload> WARM_STARTS = new java.util.TreeMap<>();
	private static final int WARM_START_HISTORY = 40;
	/** Rebasages faits avec le démarrage à chaud du serveur (mesure). */
	private static int exactWarmStarts;
	/** Part de la prédiction dans la pose affichée (0 : interpolation, 1 : prédiction). */
	private static double blend;
	/** La pose de ce tick vient de la prédiction (pleine, ou en fondu d'entrée). */
	private static boolean predicting;
	private static @Nullable ShipTransform lastDisplay;
	/** Fondu de sortie : écart entre la dernière pose affichée et l'interpolation, amorti jusqu'à 0. */
	private static boolean fadingOut;
	private static final Vector3d gapPosition = new Vector3d();
	private static final Quaterniond gapRotation = new Quaterniond();
	private static String cutReason = "";

	// --- Mesures (tests, journal) ------------------------------------------------------------------------
	private static long lastUpdateNanos;
	private static long maxUpdateNanos;
	private static long totalUpdateNanos;
	private static int updates;
	private static int cuts;
	private static int resumes;

	private ClientShipPrediction() {
	}

	/** Réception du modèle de vol, source de pose, nettoyage ; à appeler une fois à l'initialisation du client. */
	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipFlightModelPayload.TYPE, (payload, context) ->
			ClientLatencySimulator.incoming(() -> model = payload));
		ClientPlayNetworking.registerGlobalReceiver(ShipWheelWarmStartPayload.TYPE, (payload, context) ->
			ClientLatencySimulator.incoming(() -> onWarmStart(payload)));
		ClientShipState.setPoseOverride(ClientShipState.OverrideSource.PREDICTION, INSTANCE);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> {
			endSession();
			model = null;
			nextSeq = 1;
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> {
			endSession();
			model = null;
		}));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
			endSession();
			model = null;
		});
	}

	// --- Entrées et poses ----------------------------------------------------------------------------

	/** Numéro de la prochaine entrée du pilote (croissant pendant toute la connexion). */
	public static int nextSeq() {
		int seq = nextSeq;
		nextSeq = nextSeq == Integer.MAX_VALUE ? 1 : nextSeq + 1;
		return seq;
	}

	/** Entrée du tick envoyée au serveur pour {@code ship} : notée pour la prédiction (nouvelle session si le vaisseau change). */
	public static void recordInput(ShipEntity ship, int seq, PilotInput input, int flags) {
		if (ship.getId() != shipId) {
			startSession(ship);
		}
		PREDICTOR.record(seq, input, flags);
	}

	/** Pose reçue d'un vaisseau : référence de la prédiction si c'est le vaisseau piloté et qu'elle porte un accusé. */
	public static void onPose(ShipEntity ship, ShipPosePayload payload) {
		if (ship.getId() != shipId || payload.ackSeq() < 0) {
			return;
		}
		Vec3 v = payload.velocity();
		Vec3 w = payload.angularVelocity();
		PREDICTOR.offer(PilotPredictor.Reference.of(payload.tick(), payload.ackSeq(), payload.flags(), payload.pose().position(),
			payload.pose().rotation(), new Vector3d(v.x, v.y, v.z), new Vector3d(w.x, w.y, w.z), payload.pose().centerOfMass())
			.withWheels(payload.handbrake(), payload.steer()));
	}

	/** Démarrage à chaud des roues du serveur pour un tick (vaisseau piloté) : gardé pour le rebasage sur la pose de ce tick. */
	private static void onWarmStart(ShipWheelWarmStartPayload payload) {
		if (payload.shipId() != shipId || !payload.valid()) {
			return;
		}
		WARM_STARTS.put(payload.tick(), payload);
		while (WARM_STARTS.size() > WARM_START_HISTORY) {
			WARM_STARTS.pollFirstEntry();
		}
	}

	private static void startSession(ShipEntity ship) {
		endSession();
		shipId = ship.getId();
		flight = new PredictedFlight();
		collision = new CollisionBody();
		wheels = null;
		wheelsVersion = Integer.MIN_VALUE;
		WARM_STARTS.clear();
	}

	private static void endSession() {
		shipId = -1;
		PREDICTOR.reset();
		blend = 0.0;
		predicting = false;
		lastDisplay = null;
		fadingOut = false;
		cutReason = "";
	}

	// --- Source de pose ----------------------------------------------------------------------------

	@Override
	public ClientShipState.@Nullable OverridePose advance(ShipEntity ship, ClientShipState state) {
		if (ship.getId() != shipId) {
			return null;
		}
		ShipTransform interpolated = state.currentTransform();
		String cut = cutReason(ship, state);
		if (cut == null) {
			long start = System.nanoTime();
			PilotPredictor.Outcome outcome = PREDICTOR.update(stepper(ship, state), ShipSettings.predictionMaxReplayTicks,
				ShipPhysics.TICK_SECONDS, ShipSettings.predictionSmoothingSeconds);
			long elapsed = System.nanoTime() - start;
			lastUpdateNanos = elapsed;
			maxUpdateNanos = Math.max(maxUpdateNanos, elapsed);
			totalUpdateNanos += elapsed;
			updates++;
			if (outcome != PilotPredictor.Outcome.READY) {
				cut = outcome.name();
			}
		} else {
			PREDICTOR.suspend();
		}
		if (cut == null) {
			if (blend <= 0.0) {
				resumes++;
			}
			blend = Math.min(1.0, blend + 1.0 / FADE_TICKS);
			fadingOut = false;
			predicting = true;
			cutReason = "";
			// Centre de masse des états prédits (lot G : recentrés quand une scission ou une fusion le déplace).
			Vector3dc center = predictorCenter(state);
			ShipTransform predicted = new ShipTransform(PREDICTOR.displayPosition(new Vector3d()), PREDICTOR.displayRotation(new Quaterniond()),
				center);
			ShipTransform display = blend >= 1.0 ? predicted : interpolated.interpolate(predicted, blend);
			lastDisplay = display;
			RigidBodyState state0 = PREDICTOR.predicted();
			return new ClientShipState.OverridePose(null, display, new Vector3d(state0.velocity), new Vector3d(state0.angularVelocity));
		}
		predicting = false;
		cutReason = cut;
		if (blend <= 0.0 || lastDisplay == null) {
			blend = 0.0;
			lastDisplay = null;
			if (!isControlling(ship)) {
				// Plus aux commandes et fondu terminé : fin de session.
				endSession();
			}
			return null;
		}
		if (!fadingOut) {
			// Écart à amortir : dernière pose affichée ⊖ interpolation du tick.
			fadingOut = true;
			cuts++;
			gapPosition.set(lastDisplay.position()).sub(interpolated.position());
			gapRotation.set(lastDisplay.rotation()).mul(new Quaterniond(interpolated.rotation()).conjugate()).normalize();
		}
		blend = Math.max(0.0, blend - 1.0 / FADE_TICKS);
		Vector3d position = new Vector3d(gapPosition).mul(blend).add(interpolated.position());
		Quaterniond rotation = new Quaterniond().slerp(gapRotation, blend).mul(interpolated.rotation()).normalize();
		ShipTransform display = new ShipTransform(position, rotation, interpolated.centerOfMass());
		lastDisplay = display;
		if (blend <= 0.0) {
			lastDisplay = null;
		}
		return new ClientShipState.OverridePose(null, display, new Vector3d(ship.getVelocity()), new Vector3d(ship.getAngularVelocity()));
	}

	/** Raison de couper la prédiction ce tick, ou null. */
	private static @Nullable String cutReason(ShipEntity ship, ClientShipState state) {
		if (!enabled) {
			return "désactivée";
		}
		if (!isControlling(ship)) {
			return "hors des commandes";
		}
		if (ship.isUnreadable()) {
			return "vaisseau illisible";
		}
		if (ClientDocking.frameOf(ship.getId()) != -1) {
			return "groupe amarré";
		}
		ShipPosePayload pose = state.latestPose();
		if (pose == null || pose.ackSeq() < 0) {
			return "pose sans accusé";
		}
		if ((pose.flags() & CUT_FLAGS) != 0) {
			return "état de la pose " + Integer.toBinaryString(pose.flags() & CUT_FLAGS);
		}
		if (pose.autopilot()) {
			// Pilote automatique engagé (REMOTE_CONTROL_DESIGN, lot 5) : le serveur ne suit plus les entrées du pilote.
			return "pilote automatique";
		}
		ShipFlightModelPayload received = model;
		if (received == null || received.shipId() != ship.getId() || !received.valid()) {
			return "modèle de vol absent";
		}
		FlightModel flightModel = received.model();
		if (!flightModel.isActive() || flightModel.has(FlightModel.DOCKED) || flightModel.has(FlightModel.COASTING)) {
			return "commandes inactives";
		}
		if (flightModel.has(FlightModel.WHEELED)) {
			// Véhicule à roues (lot R3) : jeu de roues reçu de la version du modèle, sinon on attend qu'il arrive.
			ClientWheels.Wheels shipWheels = ClientWheels.of(ship.getId());
			if (shipWheels == null) {
				return "roues non reçues";
			}
			if (shipWheels.version != flightModel.wheelVersion()) {
				return "version des roues " + shipWheels.version + " ≠ " + flightModel.wheelVersion();
			}
		}
		if (pose.tick() - received.tick() > MODEL_STALE_TICKS) {
			return "modèle de vol périmé";
		}
		return null;
	}

	/** Le joueur local commande ce vaisseau : pilote aux commandes, ou pilote distant (REMOTE_CONTROL_DESIGN, lot 4). */
	private static boolean isControlling(ShipEntity ship) {
		return PilotView.isCommanding() && PilotView.commandedShip() == ship;
	}

	/** Pas du modèle de vol pour ce tick : modèle reçu, gravité du niveau client, contacts avec le monde client. */
	private static PilotPredictor.Stepper stepper(ShipEntity ship, ClientShipState state) {
		FlightModel flightModel = model.model();
		Level level = ship.level();
		collision.setStorage(ship.getStorage());
		collision.setWheels(wheelSet(ship, flightModel));
		PredictedFlight.Contacts contacts = new PredictedFlight.Contacts(collision, () -> new LevelCollisionWorld(level));
		PredictedFlight.GravitySource gravity = VehicleGravity.predicted(level, ship, collision.wheels() != null);
		ShipPhysics.Settings settings = PredictedFlight.settings();
		PredictedFlight stepFlight = flight;
		return new PilotPredictor.Stepper() {
			@Override
			public boolean step(RigidBodyState body, PilotInput input, boolean dampeners) {
				return step(body, input, dampeners, false, 0.0);
			}

			@Override
			public boolean step(RigidBodyState body, PilotInput input, boolean dampeners, boolean handbrake, double steer) {
				// Centre lu à chaque pas : un rebasage sur une pose au nouveau centre de masse le change en cours de mise à jour.
				Vector3dc center = predictorCenter(state);
				double radius = boundingRadius(ship, center, collision.wheels());
				return stepFlight.step(body, flightModel, input, dampeners, handbrake, steer, center, radius, gravity, contacts, settings,
					ShipPhysics.TICK_SECONDS);
			}

			/** Comme {@code WheelService#advanceSteer} : avancé s'il a des roues (ou un braquage qui revient au centre). */
			@Override
			public double advanceSteer(double steer, PilotInput input) {
				if (!flightModel.has(FlightModel.WHEELED) && steer == 0.0) {
					return steer;
				}
				return WheelDrive.steer(steer, input.right(), flightModel.wheelPower() > 0.0, ShipPhysics.TICK_SECONDS);
			}

			@Override
			public void rebased(PilotPredictor.Reference reference) {
				stepFlight.setGearsTouching(flightModel.gearsTouching());
				stepFlight.setWheelsTouching(flightModel.wheelsTouching());
				// Roues : démarrage à chaud du serveur à ce tick, s'il est arrivé pour ce jeu (même version, même nombre de roues).
				WheelSet set = collision.wheels();
				ShipWheelWarmStartPayload warm = WARM_STARTS.get(reference.tick());
				if (set != null && warm != null && warm.version() == wheelsVersion && warm.warmStart().length == set.size() * 5) {
					set.restoreWarmStart(warm.warmStart());
					collision.restorePreviousStep(warm.previousStep());
					exactWarmStarts++;
				}
			}

			/** Démarrage à chaud des roues et durée du dernier sous-pas après l'entrée prédite (null sans roue). */
			@Override
			public @Nullable Object saveState() {
				WheelSet set = collision.wheels();
				return set == null ? null : new WheelWarmStart(set, set.warmStart(), collision.previousStep());
			}

			@Override
			public void restoreState(Object saved) {
				if (saved instanceof WheelWarmStart warm && warm.set() == collision.wheels()) {
					warm.set().restoreWarmStart(warm.lambdas());
					collision.restorePreviousStep(warm.previousStep());
				}
			}
		};
	}

	/** Démarrage à chaud d'un jeu de roues prédit après une entrée (rejeu au rebasage, lot R3). */
	private record WheelWarmStart(WheelSet set, double[] lambdas, double previousStep) {
	}

	/** Centre de masse local des états prédits, sinon celui de la dernière pose reçue. */
	private static Vector3dc predictorCenter(ClientShipState state) {
		Vector3dc center = PREDICTOR.centerOfMass();
		return center != null ? center : state.latestPose().pose().centerOfMass();
	}

	/**
	 * Jeu de roues du corps prédit : celui de la version du modèle (refait quand elle change, null sans roue physique) ; null pour un
	 * vaisseau sans roue.
	 */
	private static @Nullable WheelSet wheelSet(ShipEntity ship, FlightModel flightModel) {
		if (!flightModel.has(FlightModel.WHEELED)) {
			wheels = null;
			wheelsVersion = Integer.MIN_VALUE;
			return null;
		}
		ClientWheels.Wheels received = ClientWheels.of(ship.getId());
		if (received == null) {
			return wheels;
		}
		if (wheelsVersion != received.version) {
			wheelsVersion = received.version;
			WheelSet previous = wheels;
			wheels = received.specs.isEmpty() ? null : new WheelSet(received.specs);
			if (previous != null && wheels != null) {
				// Mêmes roues que l'ancien jeu (même bloc) : état repris, comme le serveur quand il refait le sien.
				wheels.carryOver(previous, wheels.matchByBlock(previous));
			}
		}
		return wheels;
	}

	/**
	 * Comme {@code ShipEntity#getBoundingRadius}, avec le centre de masse de la pose serveur : blocs et volumes balayés des roues
	 * (même union que {@code ShipWheels#localBounds} côté serveur).
	 */
	private static double boundingRadius(ShipEntity ship, Vector3dc center, @Nullable WheelSet wheelSet) {
		BoundingBox bounds = ship.getStorage().bounds();
		if (bounds == null) {
			return 0.0;
		}
		if (wheelSet == null) {
			double dx = Math.max(Math.abs(bounds.minX() - center.x()), Math.abs(bounds.maxX() + 1 - center.x()));
			double dy = Math.max(Math.abs(bounds.minY() - center.y()), Math.abs(bounds.maxY() + 1 - center.y()));
			double dz = Math.max(Math.abs(bounds.minZ() - center.z()), Math.abs(bounds.maxZ() + 1 - center.z()));
			return Math.sqrt(dx * dx + dy * dy + dz * dz);
		}
		double dx = Math.max(Math.abs(Math.min(bounds.minX(), wheelSet.bound(0)) - center.x()),
			Math.abs(Math.max(bounds.maxX() + 1, wheelSet.bound(3)) - center.x()));
		double dy = Math.max(Math.abs(Math.min(bounds.minY(), wheelSet.bound(1)) - center.y()),
			Math.abs(Math.max(bounds.maxY() + 1, wheelSet.bound(4)) - center.y()));
		double dz = Math.max(Math.abs(Math.min(bounds.minZ(), wheelSet.bound(2)) - center.z()),
			Math.abs(Math.max(bounds.maxZ() + 1, wheelSet.bound(5)) - center.z()));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	// --- Lecture (HUD, interactions, tests) ----------------------------------------------------------

	/** Tick serveur estimé de la pose prédite de ce vaisseau (interactions, §8.3), ou {@link Long#MIN_VALUE}. */
	public static long estimatedServerTick(ShipEntity ship) {
		return ship.getId() == shipId && predicting ? PREDICTOR.estimatedServerTick() : Long.MIN_VALUE;
	}

	/** Amortisseurs prédits du vaisseau (bascules non encore confirmées comprises), ou null s'il n'est pas prédit (HUD). */
	public static @Nullable Boolean predictedDampeners(int id) {
		return id == shipId && predicting ? PREDICTOR.dampeners() : null;
	}

	/** Frein à main prédit du vaisseau (bascules non encore confirmées comprises), ou null s'il n'est pas prédit (HUD). */
	public static @Nullable Boolean predictedHandbrakeOrNull(int id) {
		return id == shipId && predicting ? PREDICTOR.handbrake() : null;
	}

	/** Frein à main prédit (faux si le vaisseau n'est pas prédit). */
	public static boolean predictedHandbrake(int id) {
		return id == shipId && predicting && PREDICTOR.handbrake();
	}

	/**
	 * Jeu de roues du vaisseau prédit après le dernier tick prédit (rendu : compression, braquage, mode), s'il est de la version
	 * {@code version} ; null sinon (vaisseau non prédit : rendu par lancer de rayons).
	 */
	public static @Nullable WheelSet predictedWheels(int id, int version) {
		return id == shipId && predicting && wheels != null && wheelsVersion == version && collision.wheels() == wheels ? wheels : null;
	}

	/** Rebasages faits avec le démarrage à chaud des roues reçu du serveur depuis la remise à zéro des mesures. */
	public static int exactWarmStarts() {
		return exactWarmStarts;
	}

	/** Vrai si la pose de ce vaisseau vient de la prédiction ce tick. */
	public static boolean isPredicting(int id) {
		return id == shipId && predicting;
	}

	/**
	 * Commandes des 6 directions de poussée du dernier pas prédit (effets de poussée, THRUSTER_EFFECTS_DESIGN §3.4), écrites dans
	 * {@code dest} : celles de l'entrée la plus récente, nulles si l'état prédit dort. Faux (rien d'écrit) si ce vaisseau n'est pas
	 * prédit ce tick : lire alors la poussée des poses.
	 */
	public static boolean predictedThrottle(int id, double[] dest) {
		if (id != shipId || !predicting) {
			return false;
		}
		if (PREDICTOR.asleep()) {
			java.util.Arrays.fill(dest, 0, 6, 0.0);
		} else {
			flight.throttle(dest);
		}
		return true;
	}

	public static boolean enabled() {
		return enabled;
	}

	/** Active ou coupe la prédiction (tests ; sinon {@code -Dspacecraft.pilotPrediction}). */
	public static void setEnabled(boolean value) {
		enabled = value;
	}

	/** Mesures de la session (tests, journal). */
	public record Stats(int shipId, boolean predicting, double blend, String cutReason, int rebases, int corrections, int snaps,
			int confirmations, int comparisons, int starvedReferences, int skippedReferences, double lastConfirmationError,
			double maxConfirmationError, double meanConfirmationError,
			double maxRebaseError, double maxVisibleCorrection, double offsetDistance, int unacknowledged, int lastReplayed, int cuts,
			int resumes, long lastUpdateNanos, long maxUpdateNanos, double meanUpdateNanos, int recenters) {
	}

	public static Stats stats() {
		return new Stats(shipId, predicting, blend, cutReason, PREDICTOR.rebases(), PREDICTOR.corrections(), PREDICTOR.snaps(),
			PREDICTOR.confirmations(), PREDICTOR.comparisons(), PREDICTOR.starvedReferences(), PREDICTOR.skippedReferences(),
			PREDICTOR.lastConfirmationError(), PREDICTOR.maxConfirmationError(),
			PREDICTOR.meanConfirmationError(), PREDICTOR.maxRebaseError(), PREDICTOR.maxVisibleCorrection(), PREDICTOR.offsetDistance(),
			PREDICTOR.unacknowledged(),
			PREDICTOR.lastReplayed(), cuts, resumes, lastUpdateNanos, maxUpdateNanos, updates == 0 ? 0.0 : (double) totalUpdateNanos / updates,
			PREDICTOR.recenters());
	}

	/** Remet les mesures à zéro (la prédiction continue). */
	public static void resetStats() {
		PREDICTOR.resetMeasures();
		lastUpdateNanos = 0;
		maxUpdateNanos = 0;
		totalUpdateNanos = 0;
		updates = 0;
		cuts = 0;
		resumes = 0;
		exactWarmStarts = 0;
	}
}
