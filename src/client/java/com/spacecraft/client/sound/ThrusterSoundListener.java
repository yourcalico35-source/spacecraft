package com.spacecraft.client.sound;

import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientDocking;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.thrust.sound.ThrusterSoundLaws;
import com.spacecraft.ship.thrust.sound.ThrusterSoundTuning;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * L'auditeur des sons de propulseurs (THRUSTER_SOUNDS_DESIGN §4.2, §4.3, §4.5), mis à jour une fois par tick du niveau :
 * <ul>
 *   <li>position {@code L} : le pivot de la caméra orbitale si l'écoute y est placée ({@link OrbitCamera#listensAtTarget}, mixin M17),
 *       sinon la caméra de la dernière image, comme vanilla. À bord (assis ou attaché), ce point est relevé à chaque image
 *       ({@link #frame}, fin de l'extraction) dans le repère du vaisseau porteur, à la pose de cette caméra ; au tick, il est reporté
 *       en monde par la pose de mi-tick, celle des barycentres (§4.2). Sinon {@code L} (caméra de l'image précédente, poses
 *       {@code n−2..n−1}) et {@code B} (mi-tick, poses {@code n−1..n}) seraient pris à deux instants, et l'écart {@code B − L} d'un
 *       pilote rapide porterait jusqu'à 1,5 tick de déplacement. À bord, deux allocations : la pose de la caméra à chaque image
 *       ({@code renderTransform(partial)}), la pose de mi-tick à chaque tick ;</li>
 *   <li>air {@code a_L} : {@code airBlend} de la densité à l'œil du joueur (le signal du HUD ; à l'œil du drone pendant une vue
 *       déportée), lissé sur
 *       {@value ThrusterSoundTuning#AIR_TAU} s ; adopté sans lissage à la première mise à jour ;</li>
 *   <li>appartenance : racines ({@link ClientDocking#frameOf}, ou le vaisseau lui-même hors groupe) du vaisseau où le joueur est assis
 *       et de celui auquel il est attaché (pendant une vue déportée, du drone seul : la caméra est à son bord) ; une racine quittée reste « d'appartenance » {@value ThrusterSoundTuning#OWN_HOLD_TICKS}
 *       ticks, pour ne pas battre au bord des limites d'attache.</li>
 * </ul>
 */
final class ThrusterSoundListener {
	/** Racines retenues au plus (assis et attaché, plus celles qu'on vient de quitter) ; au-delà, la plus ancienne est remplacée. */
	private static final int MAX_ROOTS = 4;

	private double x;
	private double y;
	private double z;
	/** Vaisseau porteur à la dernière image (−1 : aucun), et le point d'écoute dans son repère, à la pose de la caméra de cette image. */
	private int frameShip = -1;
	private double frameX;
	private double frameY;
	private double frameZ;
	private final Vector3d scratch = new Vector3d();
	/** Air à l'auditeur, lissé ; négatif : inconnu (première mise à jour à venir). */
	private double air = -1.0;
	private final int[] roots = new int[MAX_ROOTS];
	private final long[] seen = new long[MAX_ROOTS];
	private int count;

	/**
	 * Fin de l'extraction d'une image ({@code LevelRenderEvents.END_EXTRACTION}) : caméra à jour, poses de rendu de cette image. Le point
	 * d'écoute est relevé dans le repère du vaisseau porteur, à la pose qu'a utilisée la caméra (même fraction de tick que
	 * {@code Camera#update}). Sans vaisseau porteur : rien à relever.
	 */
	void frame(LevelExtractionContext context) {
		LocalPlayer player = Minecraft.getInstance().player;
		ShipEntity ride = player == null ? null : ride(player);
		Camera camera = context.camera();
		if (ride == null || ride.level() != context.level() || !(ride.getClientExtension() instanceof ClientShipState state)
			|| !camera.isInitialized()) {
			frameShip = -1;
			return;
		}
		double wx;
		double wy;
		double wz;
		if (OrbitCamera.listensAtTarget()) {
			wx = OrbitCamera.pivotX();
			wy = OrbitCamera.pivotY();
			wz = OrbitCamera.pivotZ();
		} else {
			Vec3 position = camera.position();
			wx = position.x;
			wy = position.y;
			wz = position.z;
		}
		state.renderTransform(camera.getCameraEntityPartialTicks(context.deltaTracker())).worldToLocal(wx, wy, wz, scratch);
		frameShip = ride.getId();
		frameX = scratch.x;
		frameY = scratch.y;
		frameZ = scratch.z;
	}

	/** Mise à jour du tick {@code tick} (compteur croissant du mixeur). */
	void update(Minecraft minecraft, ClientLevel level, long tick) {
		LocalPlayer player = minecraft.player;
		ShipEntity ride = player == null ? null : ride(player);
		if (ride != null && ride.getId() == frameShip && ride.getClientExtension() instanceof ClientShipState state) {
			// À bord : le point relevé à la dernière image, porté par la pose de mi-tick (celle des barycentres).
			state.renderTransform(0.5F).localToWorld(frameX, frameY, frameZ, scratch);
			x = scratch.x;
			y = scratch.y;
			z = scratch.z;
		} else if (OrbitCamera.listensAtTarget()) {
			x = OrbitCamera.pivotX();
			y = OrbitCamera.pivotY();
			z = OrbitCamera.pivotZ();
		} else {
			Camera camera = minecraft.gameRenderer.mainCamera();
			if (camera.isInitialized()) {
				Vec3 position = camera.position();
				x = position.x;
				y = position.y;
				z = position.z;
			} else if (player != null) {
				x = player.getX();
				y = player.getEyeY();
				z = player.getZ();
			}
		}
		// Vue déportée (revue du lot 4) : l'air à l'œil du drone (le point d'écoute), pas au corps.
		double airY = player != null && !ClientRemoteView.isViewing() ? player.getEyeY() : y;
		double target = ThrusterSoundLaws.airBlend(AtmosphereModel.density(level, airY));
		air = air < 0.0 ? target : ThrusterSoundLaws.smooth(air, target, ThrusterSoundTuning.AIR_TAU, ShipPhysics.TICK_SECONDS);
		if (ClientRemoteView.isViewing()) {
			// Vue déportée : la caméra est à bord du drone, son vaisseau propre ; le porteur du corps s'entend de dehors.
			ShipEntity drone = ClientRemoteView.drone();
			if (drone != null) {
				mark(root(drone.getId()), tick);
			}
		} else if (player != null) {
			ShipEntity seated = seated(player);
			if (seated != null) {
				mark(root(seated.getId()), tick);
			}
			ShipEntity attached = ClientAttachment.shipOf(player);
			if (attached != null) {
				mark(root(attached.getId()), tick);
			}
		}
		for (int i = count - 1; i >= 0; i--) {
			if (tick - seen[i] > ThrusterSoundTuning.OWN_HOLD_TICKS) {
				count--;
				roots[i] = roots[count];
				seen[i] = seen[count];
			}
		}
	}

	/** Oublie tout (connexion, déconnexion, changement de niveau) : la prochaine mise à jour adopte l'air sans lissage. */
	void reset() {
		count = 0;
		air = -1.0;
		frameShip = -1;
	}

	double x() {
		return x;
	}

	double y() {
		return y;
	}

	double z() {
		return z;
	}

	/** Air {@code a_L} lissé, dans [0, 1] (1 avant la première mise à jour). */
	double air() {
		return air < 0.0 ? 1.0 : air;
	}

	/** Le vaisseau est d'appartenance : sa racine est celle du vaisseau où le joueur est assis ou attaché (ou l'était il y a peu). */
	boolean isOwn(ShipEntity ship) {
		int root = root(ship.getId());
		for (int i = 0; i < count; i++) {
			if (roots[i] == root) {
				return true;
			}
		}
		return false;
	}

	/** Vaisseau où le joueur est assis à un poste, ou null. */
	private static @Nullable ShipEntity seated(LocalPlayer player) {
		return player.getVehicle() instanceof ShipEntity seated && seated.seats().seatOf(player.getId()) != null ? seated : null;
	}

	/**
	 * Vaisseau qui porte la caméra : le drone pendant une vue déportée (revue du lot 4), sinon celui où le joueur est assis, sinon
	 * celui auquel il est attaché, ou null.
	 */
	private static @Nullable ShipEntity ride(LocalPlayer player) {
		if (ClientRemoteView.isViewing()) {
			return ClientRemoteView.drone();
		}
		ShipEntity seated = seated(player);
		return seated != null ? seated : ClientAttachment.shipOf(player);
	}

	/** Racine d'un vaisseau : le repère de son groupe amarré, ou lui-même hors groupe. */
	private static int root(int shipId) {
		int frame = ClientDocking.frameOf(shipId);
		return frame >= 0 ? frame : shipId;
	}

	private void mark(int root, long tick) {
		for (int i = 0; i < count; i++) {
			if (roots[i] == root) {
				seen[i] = tick;
				return;
			}
		}
		int slot = count;
		if (count == MAX_ROOTS) {
			slot = 0;
			for (int i = 1; i < count; i++) {
				if (seen[i] < seen[slot]) {
					slot = i;
				}
			}
		} else {
			count++;
		}
		roots[slot] = root;
		seen[slot] = tick;
	}
}
