package com.spacecraft.client.ship;

import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.wheel.WheelCast;
import com.spacecraft.ship.wheel.WheelDrive;
import com.spacecraft.ship.wheel.WheelGeometry;
import com.spacecraft.ship.wheel.WheelSet;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.world.level.Level;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Roues des vaisseaux côté client (WHEELS_DESIGN, lot R3) : roues reçues ({@link ShipWheelsPayload}, une version par vaisseau),
 * braquage global et frein à main lus dans les poses (v3), et état visuel de chaque roue, avancé une fois par tick client après les
 * poses ({@link #tick}) puis interpolé à l'image par le rendu ({@code WheelPartRenderer}).
 *
 * <ul>
 *   <li><b>Vaisseau prédit</b> (pilote local) : le visuel est celui du jeu de roues prédit ({@link ClientShipPrediction#predictedWheels}) :
 *       compression, braquage et mode du dernier tick prédit.</li>
 *   <li><b>Autres vaisseaux</b> : braquage global lu dans les poses à la tête de lecture de l'interpolation, angles de chaque roue par
 *       {@link WheelDrive#apply} (le calcul du serveur), compression par {@link WheelCast#compressions} sur le monde client à la pose du
 *       tick (rayons relancés au plus tous les {@value #IDLE_CAST_TICKS} ticks si rien ne bouge).</li>
 *   <li><b>Roulement</b> intégré depuis la vitesse du point de la coque au-dessus de la roue, {@code (v + ω×r)·d / r} ({@code d} : sens
 *       de roulement de la roue braquée, signe de l'axe du modèle) ; nul au frein à main (roue qui l'accepte) et au frein ; roue en
 *       l'air : rotation qui s'amortit.</li>
 * </ul>
 * Thread du client.
 */
public final class ClientWheels {
	/** Rayons relancés au plus tous ces ticks pour un vaisseau immobile au même braquage. */
	static final int IDLE_CAST_TICKS = 10;
	/** Amortissement par tick de la rotation d'une roue en l'air. */
	private static final double AIR_SPIN_DECAY = 0.96;
	private static final double TWO_PI = Math.PI * 2.0;

	/** Roues reçues d'un vaisseau et leur état visuel. */
	public static final class Wheels {
		public final int version;
		/** Blocs de suspension du vaisseau (ordre du serveur). */
		public final List<ShipWheelsPayload.Wheel> wheels;
		/** Spécifications des roues physiques (jeu du corps d'un vaisseau seul), ordre du serveur. */
		public final List<WheelSet.Spec> specs;
		/** Indice dans {@link #wheels} de la roue de chaque spécification. */
		public final int[] specWheel;
		/** Indice de spécification de chaque bloc de {@link #wheels}, ou −1 (roue non physique : dessinée au repos). */
		public final int[] wheelSpec;
		/** Roues hors service ({@link ShipWheelsPayload#outOfService}). */
		public final int outOfService;
		/** Union des volumes balayés (repère du vaisseau), ou null sans roue physique. */
		public final double @Nullable [] bounds;
		private final @Nullable WheelSet visual;
		private final CollisionBody body = new CollisionBody();
		private final RigidBodyState pose = new RigidBodyState();
		private final double[] compression;
		private final double[] previousCompression;
		private final double[] roll;
		private final double[] previousRoll;
		private final double[] steer;
		private final double[] previousSteer;
		private final double[] rollRate;
		private final boolean[] touching;
		/** Modèle de roue dessiné en miroir : sa marche avant le fait tourner en sens négatif (chevrons orientés vers l'avant). */
		private final boolean[] mirrored;
		private long castTick = Long.MIN_VALUE;
		private @Nullable ShipTransform castPose;
		private double castSteer = Double.NaN;
		/** Tick client du dernier avancement (rendu : fraction d'image entre la valeur précédente et la courante). */
		private boolean advanced;

		Wheels(ShipWheelsPayload payload) {
			version = payload.version();
			wheels = payload.wheels();
			specs = payload.specs();
			specWheel = payload.specWheelIndices();
			wheelSpec = new int[wheels.size()];
			java.util.Arrays.fill(wheelSpec, -1);
			for (int i = 0; i < specWheel.length; i++) {
				wheelSpec[specWheel[i]] = i;
			}
			outOfService = payload.outOfService();
			bounds = payload.localBounds();
			visual = specs.isEmpty() ? null : new WheelSet(specs);
			body.setWheels(visual);
			int n = specs.size();
			compression = new double[n];
			previousCompression = new double[n];
			roll = new double[n];
			previousRoll = new double[n];
			steer = new double[n];
			previousSteer = new double[n];
			rollRate = new double[n];
			touching = new boolean[n];
			mirrored = new boolean[n];
		}

		/**
		 * Reprend l'état visuel des roues d'un jeu remplacé, bloc par bloc (réglage changé, roue arrêtée ou réparée) : sans cela toutes
		 * les roues du véhicule seraient dessinées un instant à pleine détente, dans le sol, et leur roulement sauterait. Une roue
		 * nouvelle part de zéro.
		 */
		void carryOver(Wheels old) {
			if (!old.advanced) {
				return;
			}
			for (int i = 0; i < specWheel.length; i++) {
				for (int k = 0; k < old.specWheel.length; k++) {
					if (wheels.get(specWheel[i]).pos().equals(old.wheels.get(old.specWheel[k]).pos())) {
						compression[i] = old.compression[k];
						previousCompression[i] = old.previousCompression[k];
						roll[i] = old.roll[k];
						previousRoll[i] = old.previousRoll[k];
						steer[i] = old.steer[k];
						previousSteer[i] = old.previousSteer[k];
						rollRate[i] = old.rollRate[k];
						touching[i] = old.touching[k];
						mirrored[i] = old.mirrored[k];
						break;
					}
				}
			}
			advanced = true;
		}

		/** Compression interpolée de la roue de spécification {@code i} (blocs). */
		public double compression(int i, float partialTick) {
			return previousCompression[i] + (compression[i] - previousCompression[i]) * partialTick;
		}

		/** Angle de roulement interpolé (rad, autour de l'axe du modèle de roue). */
		public double roll(int i, float partialTick) {
			return previousRoll[i] + (roll[i] - previousRoll[i]) * partialTick;
		}

		/** Angle de braquage interpolé (rad, positif vers {@code f0 × up}, sens physique de {@link WheelSet#steerAngle}). */
		public double steer(int i, float partialTick) {
			return previousSteer[i] + (steer[i] - previousSteer[i]) * partialTick;
		}

		/** La roue touchait le sol au dernier tick. */
		public boolean touching(int i) {
			return touching[i];
		}

		/**
		 * Le modèle de la roue de spécification {@code i} est à dessiner en miroir (autour de son plan médian, moyeu toujours dehors) :
		 * en marche avant, il tournerait en sens négatif autour de son axe de montage, et les chevrons de la bande de roulement, orientés
		 * pour une rotation positive, montreraient l'arrière. Les roues d'un côté du véhicule le sont, celles de l'autre non.
		 */
		public boolean mirrored(int i) {
			return mirrored[i];
		}

		public boolean advanced() {
			return advanced;
		}
	}

	/** Braquage global et frein à main des poses récentes d'un vaisseau (v3), datés par le tick serveur. */
	private static final class PoseHistory {
		private static final int CAPACITY = 32;
		final long[] ticks = new long[CAPACITY];
		final double[] steers = new double[CAPACITY];
		final boolean[] handbrakes = new boolean[CAPACITY];
		int count;
		int head;

		void add(long tick, double steer, boolean handbrake) {
			if (count > 0 && tick <= ticks[(head + count - 1) % CAPACITY]) {
				return;
			}
			int index = (head + count) % CAPACITY;
			if (count == CAPACITY) {
				head = (head + 1) % CAPACITY;
				index = (head + count - 1) % CAPACITY;
			} else {
				count++;
			}
			ticks[index] = tick;
			steers[index] = steer;
			handbrakes[index] = handbrake;
		}

		/** Braquage interpolé au tick {@code at} (fractionnaire), et frein à main de la pose qui le précède. */
		double steerAt(double at) {
			if (count == 0) {
				return 0.0;
			}
			for (int k = count - 1; k >= 0; k--) {
				int index = (head + k) % CAPACITY;
				if (ticks[index] <= at) {
					if (k == count - 1) {
						return steers[index];
					}
					int next = (head + k + 1) % CAPACITY;
					double span = ticks[next] - ticks[index];
					double t = span > 0 ? Math.clamp((at - ticks[index]) / span, 0.0, 1.0) : 0.0;
					return steers[index] + (steers[next] - steers[index]) * t;
				}
			}
			return steers[head];
		}

		boolean handbrakeAt(double at) {
			if (count == 0) {
				return false;
			}
			for (int k = count - 1; k >= 0; k--) {
				int index = (head + k) % CAPACITY;
				if (ticks[index] <= at) {
					return handbrakes[index];
				}
			}
			return handbrakes[head];
		}
	}

	private static final Int2ObjectMap<Wheels> SHIPS = new Int2ObjectOpenHashMap<>();
	private static final Int2ObjectMap<PoseHistory> POSES = new Int2ObjectOpenHashMap<>();
	/** Mesure du coût client (tests) : temps cumulé de {@link #tick} et nombre de ticks mesurés. */
	private static long tickNanos;
	private static int tickCount;

	private ClientWheels() {
	}

	/** Réception des roues (par le simulateur de latence des tests, comme les poses), nettoyage, avance après les poses. */
	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipWheelsPayload.TYPE, (payload, context) ->
			ClientLatencySimulator.incoming(() -> accept(payload)));
		ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				SHIPS.remove(ship.getId());
				POSES.remove(ship.getId());
			}
		});
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientWheels::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
		// Après ClientShipState#advanceAll (inscrit avant) : poses du tick et prédiction déjà avancées.
		ClientTickEvents.START_LEVEL_TICK.register(ClientWheels::tick);
	}

	private static void clear() {
		SHIPS.clear();
		POSES.clear();
	}

	/** Roues reçues : une liste vide retire les roues du vaisseau ; un paquet invalide est ignoré (les roues déjà reçues restent). */
	public static void accept(ShipWheelsPayload payload) {
		if (!payload.valid()) {
			return;
		}
		if (payload.wheels().isEmpty()) {
			SHIPS.remove(payload.shipId());
			return;
		}
		Wheels wheels = new Wheels(payload);
		Wheels old = SHIPS.put(payload.shipId(), wheels);
		if (old != null) {
			wheels.carryOver(old);
		}
	}

	/** Pose reçue d'un vaisseau : braquage global et frein à main (v3), pour le rendu de ses roues. */
	public static void onPose(ShipEntity ship, ShipPosePayload payload) {
		if ((payload.wheelFlags() & (ShipPosePayload.HAS_STEER | ShipPosePayload.HANDBRAKE)) == 0 && !POSES.containsKey(ship.getId())) {
			return;
		}
		POSES.computeIfAbsent(ship.getId(), id -> new PoseHistory()).add(payload.tick(), payload.steer(), payload.handbrake());
	}

	/** Roues reçues du vaisseau, ou null. */
	public static @Nullable Wheels of(int shipId) {
		return SHIPS.get(shipId);
	}

	/** Le vaisseau a des roues (au moins un bloc de suspension reçu). */
	public static boolean hasWheels(int shipId) {
		return SHIPS.containsKey(shipId);
	}

	/** Frein à main du vaisseau lu dans sa dernière pose (v3). */
	public static boolean handbrake(int shipId) {
		PoseHistory history = POSES.get(shipId);
		return history != null && history.count > 0 && history.handbrakes[(history.head + history.count - 1) % PoseHistory.CAPACITY];
	}

	// --- Avance d'un tick ------------------------------------------------------------------------------------

	/** Tick client : état visuel des roues de chaque vaisseau du niveau ({@code START_LEVEL_TICK}, après les poses). */
	public static void tick(Level level) {
		if (SHIPS.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		LevelCollisionWorld world = null;
		for (Int2ObjectMap.Entry<Wheels> entry : SHIPS.int2ObjectEntrySet()) {
			if (!(level.getEntity(entry.getIntKey()) instanceof ShipEntity ship) || !(ship.getClientExtension() instanceof ClientShipState state)
				|| entry.getValue().visual == null) {
				continue;
			}
			if (world == null) {
				world = new LevelCollisionWorld(level);
			}
			advance(ship, state, entry.getValue(), world, level.getGameTime());
		}
		tickNanos += System.nanoTime() - start;
		tickCount++;
	}

	/**
	 * Repère des commandes du vaisseau pour le braquage affiché : celui de la commande à distance de la session pour le drone que le
	 * joueur local commande à distance (REMOTE_CONTROL_DESIGN, revue du lot 2 : le serveur ne transmet pas le pilote distant, et
	 * {@link ShipController#controlOrientation} prendrait le premier poste), sinon celui du serveur.
	 */
	private static ShapeOrientation controlOrientation(ShipEntity ship) {
		if (ClientRemoteView.hasSession() && ship.getId() == ClientRemoteView.droneId()) {
			return RemoteControlBlock.frame(ship.getBlockState(ClientRemoteView.remotePos()));
		}
		return ShipController.controlOrientation(ship);
	}

	private static void advance(ShipEntity ship, ClientShipState state, Wheels wheels, LevelCollisionWorld world, long gameTime) {
		WheelSet visual = wheels.visual;
		int n = wheels.specs.size();
		System.arraycopy(wheels.compression, 0, wheels.previousCompression, 0, n);
		System.arraycopy(wheels.steer, 0, wheels.previousSteer, 0, n);
		System.arraycopy(wheels.roll, 0, wheels.previousRoll, 0, n);
		ShipTransform pose = state.currentTransform();
		WheelSet predicted = ClientShipPrediction.predictedWheels(ship.getId(), wheels.version);
		WheelSet source;
		boolean handbrake;
		if (predicted != null && predicted.size() == n) {
			// Vaisseau prédit : compression, braquage et mode du dernier tick prédit.
			source = predicted;
			handbrake = ClientShipPrediction.predictedHandbrake(ship.getId());
			for (int i = 0; i < n; i++) {
				wheels.compression[i] = predicted.compression(i);
				wheels.steer[i] = predicted.steerAngle(i);
				wheels.touching[i] = predicted.touching(i);
			}
			wheels.castPose = null;
		} else {
			source = visual;
			PoseHistory history = POSES.get(ship.getId());
			double at = state.playbackTick();
			double steer = history == null || Double.isNaN(at) ? 0.0 : history.steerAt(at);
			handbrake = history != null && !Double.isNaN(at) && history.handbrakeAt(at);
			Quaterniond seat = SeatFrame.rotation(controlOrientation(ship), new Quaterniond());
			Vector3d forward = seat.transform(new Vector3d(0.0, 0.0, -1.0));
			Vector3d up = seat.transform(new Vector3d(0.0, 1.0, 0.0));
			WheelDrive.apply(visual, new WheelDrive.Controls(0.0, 0.0, 0.0, steer, false, true, handbrake, 1.0, forward.x, forward.y, forward.z,
				up.x, up.y, up.z, ship.getVelocity().length()), pose.centerOfMass());
			for (int i = 0; i < n; i++) {
				wheels.steer[i] = visual.steerAngle(i);
			}
			boolean idle = wheels.castPose != null && wheels.castPose.position().equals(pose.position())
				&& wheels.castPose.rotation().equals(pose.rotation()) && steer == wheels.castSteer && gameTime - wheels.castTick < IDLE_CAST_TICKS
				&& gameTime >= wheels.castTick;
			if (!idle) {
				wheels.body.setStorage(ship.getStorage());
				wheels.pose.position.set(pose.position());
				wheels.pose.rotation.set(pose.rotation());
				wheels.body.setPose(wheels.pose, pose.centerOfMass());
				WheelCast.compressions(wheels.body, world, wheels.compression, wheels.touching);
				wheels.castPose = pose;
				wheels.castSteer = steer;
				wheels.castTick = gameTime;
			}
		}
		integrateRoll(ship, pose, wheels, source, handbrake);
		wheels.advanced = true;
	}

	/** Roulement de chaque roue sur le tick écoulé, depuis la vitesse du point de coque au-dessus d'elle. */
	private static void integrateRoll(ShipEntity ship, ShipTransform pose, Wheels wheels, WheelSet source, boolean handbrake) {
		Vector3dc center = pose.centerOfMass();
		Quaterniond inverse = new Quaterniond(pose.rotation()).conjugate();
		Vector3d v = inverse.transform(new Vector3d(ship.getVelocity()));
		Vector3d w = inverse.transform(new Vector3d(ship.getAngularVelocity()));
		double[] top = new double[3];
		double[] f = new double[3];
		double[] f0 = new double[3];
		double[] unoriented = new double[3];
		Vector3d lever = new Vector3d();
		for (int i = 0; i < wheels.specs.size(); i++) {
			WheelSet.Spec spec = wheels.specs.get(i);
			source.orientedRolling(i, f0);
			WheelGeometry.rollingDirection(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), unoriented);
			// Signe de l'axe du modèle : le modèle tourne autour de l'axe de montage braqué ; d = (axe braqué) × haut = σ·f.
			double sigma = f0[0] * unoriented[0] + f0[1] * unoriented[1] + f0[2] * unoriented[2] >= 0.0 ? 1.0 : -1.0;
			wheels.mirrored[i] = sigma < 0.0;
			double rate;
			WheelDrive.Mode mode = source.mode(i);
			boolean braked = mode == WheelDrive.Mode.BRAKE || handbrake && spec.handbrakeAllowed();
			if (!wheels.touching[i]) {
				rate = wheels.rollRate[i] * AIR_SPIN_DECAY;
			} else if (braked) {
				rate = 0.0;
			} else {
				WheelGeometry.topCenter(spec, top);
				lever.set(top[0] - center.x(), top[1] - center.y(), top[2] - center.z());
				Vector3d point = new Vector3d(w).cross(lever).add(v);
				source.rollingDirection(i, f);
				rate = sigma * (point.x * f[0] + point.y * f[1] + point.z * f[2]) / spec.radius();
			}
			wheels.rollRate[i] = rate;
			double next = wheels.roll[i] + rate * ShipPhysics.TICK_SECONDS;
			if (Math.abs(next) > TWO_PI) {
				// Recentré avec la valeur précédente : l'interpolation de l'image reste continue.
				double turns = Math.floor(next / TWO_PI) * TWO_PI;
				next -= turns;
				wheels.previousRoll[i] -= turns;
			}
			wheels.roll[i] = next;
		}
	}

	// --- Mesures ---------------------------------------------------------------------------------------------

	/** Temps moyen de {@link #tick} (ns) depuis la dernière remise à zéro. */
	public static double meanTickNanos() {
		return tickCount == 0 ? 0.0 : (double) tickNanos / tickCount;
	}

	public static void resetStats() {
		tickNanos = 0;
		tickCount = 0;
	}
}
