package com.spacecraft.client.remote;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Fournisseur « vue déportée » de {@code ShipCameraFrame} (REMOTE_CONTROL_DESIGN, D6, lot 4, étape 2), le premier : pendant une
 * session distante, la caméra du joueur local regarde depuis la commande à distance du drone.
 * <ul>
 *   <li>Orientation = pose de rendu interpolée du drone ⊗ repère de la commande, lu dans son orientation d'empreinte
 *       ({@link RemoteControlBlock#frame} : avant {@code north()}, haut {@code up()}, roulis compris ; jamais
 *       {@code SeatFrame#orientation}, qui passe par le siège détaché et perd le roulis). Même pose que le maillage du drone : pas
 *       de gigue relative.</li>
 *   <li>Œil = pose · (centre de la case + {@value #EYE_FORWARD} vers l'avant) : juste devant l'écran du bloc, hors de son modèle.</li>
 *   <li>Drone pas encore reçu (chunks et entités en route) : la dernière image est gardée ; sans image (début de session), la vue
 *       reste celle du corps, et le HUD dit « Liaison… ».</li>
 * </ul>
 * Vue de caméra (lot 6, {@link ClientCameraView}) : le cadre de la caméra passe avant celui du drone ; tant qu'elle n'est pas connue
 * du client, la dernière image reste (à défaut, le drone ou le corps).
 * Calcul unique par image (orientation et œil ensemble) ; coût mesuré par image ({@link #stats}, budget : médiane ≤ 15 µs) ;
 * temporaires préalloués, thread de rendu.
 */
public final class RemoteFrame {
	/** Œil devant le centre de la commande (blocs) : 0,05 devant sa face avant. */
	public static final double EYE_FORWARD = 0.55;

	private static final Quaterniond ROTATION = new Quaterniond();
	private static final Quaterniond SEAT = new Quaterniond();
	private static final Vector3d LOCAL = new Vector3d();
	private static final Vector3d WORLD = new Vector3d();
	/** Dernière image calculée (drone momentanément absent : on la garde). */
	private static final Quaternionf lastRotation = new Quaternionf();
	private static @Nullable Vec3 lastEye;

	// --- Mesures ----------------------------------------------------------------------------------------------
	private static final int STAT_FRAMES = 256;
	private static final long[] durations = new long[STAT_FRAMES];
	private static int statCount;
	private static int statIndex;
	private static long statMax;
	/** Temps du fournisseur dans l'image en cours (rotation et œil). */
	private static long frameNanos;
	private static boolean frameUsed;
	/** Image en cours (une par {@code Camera#alignWithEntity}), et celle du dernier calcul avec sa fraction de tick. */
	private static long frame;
	private static long computedFrame = Long.MIN_VALUE;
	private static float computedPartialTicks = Float.NaN;

	private RemoteFrame() {
	}

	/** Le fournisseur prend-il la caméra (session distante ou vue de caméra) ? Garde bon marché. */
	public static boolean isActive() {
		return ClientRemoteView.isViewing();
	}

	/** Dernier œil calculé (monde), ou null : hors session, ou aucune image encore (relevés qui suivent la vue). */
	public static @Nullable Vec3 lastEye() {
		return isActive() ? lastEye : null;
	}

	/** Dernière image oubliée (début et fin de session). */
	static void reset() {
		lastEye = null;
		computedFrame = Long.MIN_VALUE;
	}

	/**
	 * Orientation de la caméra depuis la commande à distance, ou null (hors session, caméra sur une autre entité, aucune image
	 * encore : la vue reste celle du corps).
	 */
	public static @Nullable Quaternionf rotation(@Nullable Entity cameraEntity, float partialTicks, Quaternionf dest) {
		if (!isActive() || cameraEntity == null || cameraEntity != Minecraft.getInstance().player) {
			return null;
		}
		return compute(partialTicks) ? dest.set(lastRotation) : null;
	}

	/** Œil monde de la caméra depuis la commande à distance, ou null (mêmes cas que {@link #rotation}). */
	public static @Nullable Vec3 eyePosition(@Nullable Entity cameraEntity, float partialTicks) {
		if (!isActive() || cameraEntity == null || cameraEntity != Minecraft.getInstance().player) {
			return null;
		}
		return compute(partialTicks) ? lastEye : null;
	}

	/**
	 * Orientation et œil de l'image, calculés une fois par image et par fraction de tick (la caméra lit l'orientation à chaque
	 * {@code setRotation}, deux fois à la troisième personne, puis l'œil) ; faux s'il n'y a encore aucune image.
	 */
	private static boolean compute(float partialTicks) {
		if (computedFrame == frame && computedPartialTicks == partialTicks) {
			return lastEye != null;
		}
		long start = System.nanoTime();
		computedFrame = frame;
		computedPartialTicks = partialTicks;
		// Vue de caméra (lot 6) : son cadre d'abord ; tant qu'elle n'est pas connue (et sans image), celui du drone d'une session.
		if (!ClientCameraView.isActive() || !cameraFrame(partialTicks) && lastEye == null) {
			droneFrame(partialTicks);
		}
		frameNanos += System.nanoTime() - start;
		frameUsed = true;
		return lastEye != null;
	}

	/** Cadre du drone de la session (rien hors session ou drone pas encore reçu : la dernière image reste). */
	private static void droneFrame(float partialTicks) {
		ShipEntity drone = ClientRemoteView.drone();
		ShipTransform pose = drone == null ? null : pose(drone, partialTicks);
		if (pose != null) {
			BlockPos control = ClientRemoteView.remotePos();
			ShapeOrientation orientation = orientation(drone, control);
			ROTATION.set(pose.rotation()).mul(SeatFrame.rotation(orientation, SEAT));
			lastRotation.set((float) ROTATION.x, (float) ROTATION.y, (float) ROTATION.z, (float) ROTATION.w);
			eyeLocal(control, orientation, LOCAL);
			pose.localToWorld(LOCAL, WORLD);
			// Le Vec3 est gardé par la caméra vanilla (setPosition) : une allocation par image, comme le fournisseur du siège.
			lastEye = new Vec3(WORLD.x, WORLD.y, WORLD.z);
		}
	}

	/**
	 * Cadre de la caméra de la vue (lot 6) : à bord, pose de rendu interpolée de son vaisseau ⊗ orientation d'empreinte du bloc
	 * ({@link CameraBlock#frame}) ; dans le monde, l'orientation seule. Œil : {@link CameraBlock#eyeLocal}. Faux si la caméra n'est
	 * pas encore connue du client (vaisseau ou chunk en route) : la dernière image reste.
	 */
	private static boolean cameraFrame(float partialTicks) {
		CameraRef camera = ClientCameraView.camera();
		if (camera == null) {
			return false;
		}
		BlockPos pos = camera.pos();
		ShapeOrientation orientation;
		if (camera instanceof CameraRef.Ship) {
			ShipEntity ship = ClientCameraView.ship();
			ShipTransform pose = ship == null ? null : pose(ship, partialTicks);
			if (pose == null) {
				return false;
			}
			orientation = CameraBlock.frame(ship.getBlockState(pos));
			ROTATION.set(pose.rotation()).mul(SeatFrame.rotation(orientation, SEAT));
			CameraBlock.eyeLocal(pos, orientation, LOCAL);
			pose.localToWorld(LOCAL, WORLD);
		} else {
			ClientLevel level = Minecraft.getInstance().level;
			if (level == null || !level.isLoaded(pos)) {
				return false;
			}
			orientation = CameraBlock.frame(level.getBlockState(pos));
			SeatFrame.rotation(orientation, ROTATION);
			CameraBlock.eyeLocal(pos, orientation, WORLD);
		}
		lastRotation.set((float) ROTATION.x, (float) ROTATION.y, (float) ROTATION.z, (float) ROTATION.w);
		lastEye = new Vec3(WORLD.x, WORLD.y, WORLD.z);
		return true;
	}

	/**
	 * Repère de la commande à distance {@code control} du drone dans le monde, pour la pose donnée : {@code pose.rotation()} ⊗
	 * orientation d'empreinte de la commande (caméra orbitale : repère de la cible REMOTE).
	 */
	public static Quaterniond frame(ShipEntity drone, BlockPos control, ShipTransform pose, Quaterniond dest) {
		return dest.set(pose.rotation()).mul(SeatFrame.rotation(orientation(drone, control), SEAT));
	}

	/** Orientation d'empreinte de la commande {@code control} ({@link ShapeOrientation#NORTH_UP} si le bloc n'en est plus une). */
	public static ShapeOrientation orientation(ShipEntity drone, BlockPos control) {
		return RemoteControlBlock.frame(drone.getBlockState(control));
	}

	/** Œil local de la commande {@code control} d'orientation {@code orientation} : centre de la case, {@value #EYE_FORWARD} devant. */
	public static Vector3d eyeLocal(BlockPos control, ShapeOrientation orientation, Vector3d dest) {
		// Repère du poste : avant −Z ; « en arrière » négatif = en avant.
		return SeatFrame.eyeLocal(control, orientation, 0.0, -EYE_FORWARD, dest);
	}

	/** Pose de rendu interpolée du drone, ou null s'il n'a pas d'état client. */
	private static @Nullable ShipTransform pose(ShipEntity drone, float partialTicks) {
		return drone.getClientExtension() instanceof ClientShipState state ? state.renderTransform(partialTicks) : null;
	}

	// --- Mesures ----------------------------------------------------------------------------------------------

	/**
	 * Début d'une image de caméra ({@code Camera#alignWithEntity}) : le temps du fournisseur dans l'image précédente est noté s'il a
	 * servi. Un booléen sans session.
	 */
	public static void beginFrame() {
		frame++;
		if (!frameUsed) {
			return;
		}
		durations[statIndex] = frameNanos;
		statIndex = (statIndex + 1) % STAT_FRAMES;
		statCount++;
		statMax = Math.max(statMax, frameNanos);
		frameNanos = 0L;
		frameUsed = false;
	}

	/** Durées du fournisseur sur les dernières images (au plus 256) : nombre, médiane, maximum. */
	public record Stats(int frames, long p50Nanos, long maxNanos) {
	}

	public static Stats stats() {
		int n = Math.min(statCount, STAT_FRAMES);
		long[] sorted = Arrays.copyOf(durations, n);
		Arrays.sort(sorted);
		return new Stats(n, n == 0 ? 0L : sorted[n / 2], statMax);
	}

	public static void resetStats() {
		statCount = 0;
		statIndex = 0;
		statMax = 0L;
		frameNanos = 0L;
		frameUsed = false;
	}
}
