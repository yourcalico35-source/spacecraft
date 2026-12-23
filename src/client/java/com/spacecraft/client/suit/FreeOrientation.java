package com.spacecraft.client.suit;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.survival.jetpack.JetpackMotion;
import com.spacecraft.survival.orientation.BodyOrientation;
import com.spacecraft.survival.orientation.FreeFlightRules;
import com.spacecraft.survival.orientation.OrientationController;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Orientation libre du joueur local en jetpack, en apesanteur (P6, point 7), côté client : il est la source de vérité de
 * son orientation 3 axes ; le serveur ne la reçoit que pour la montrer aux autres. Enveloppe de
 * {@link OrientationController} :
 * <ul>
 *   <li>{@link #tick} (fin de tick client, après les touches de la combinaison) : mode (vol libre voulu, sortie immédiate),
 *       puis envoi de l'orientation au serveur ({@link BodyOrientationPayload}) ;</li>
 *   <li>{@link #frame} (à chaque image, depuis le fournisseur de caméra {@code ShipCameraFrame}, mixin M5) : regard imposé
 *       de l'extérieur repris (roulis gardé), roulis A/E et redressement intégrés avec la durée écoulée en ticks, puis
 *       regard vanilla dérivé : visée, portées et paquets de rotation restent justes ;</li>
 *   <li>{@link #turn} (souris, mixin M6) : lacet et tangage dans le repère du corps, sans butée (corps entier).</li>
 * </ul>
 * Le pivot est l'œil vanilla : la caméra garde sa position, seule son orientation change ; le modèle tourne autour de l'œil
 * ({@code BodyRendering}).
 *
 * <p>Repère ({@link #frameShipId}) : le monde hors vaisseau ; à bord (attaché, P3), le repère local du vaisseau
 * ({@code q_local}). La caméra de marche vaut alors pose de rendu ⊗ {@code q_local}, le regard local dérivé est écrit dans
 * {@code attachment.yaw/pitch} (le regard monde en découle, {@code ClientAttachment#applyWorldAngles}), la gravité ressentie
 * est celle du vaisseau et le redressement ramène le haut du corps vers le haut du vaisseau. Changements de repère
 * ({@code ClientAttachment}) : attache {@code q_local = R⁻¹·q}, détachement {@code q = R·q_local} (R : pose courante du
 * vaisseau ; décalage d'une image ≤ ω·50 ms, comme la vie à bord), attache imposée par le serveur (sortie de poste,
 * reconnexion) {@code q_local = fromLook(lacet, tangage, 0)}. Assis à un poste, rien n'est éligible.
 *
 * <p>Changement de niveau : retour au regard vanilla, sauf d'une tranche de l'espace à une autre (P6C_DESIGN §C) : hors
 * vaisseau, l'orientation (roulis compris) est gardée et reprise par la nouvelle instance du joueur ; le serveur, qui a
 * retiré l'orientation diffusée, la reçoit de nouveau au tick suivant.
 */
public final class FreeOrientation {
	/** Écart (degrés) au-delà duquel l'orientation est renvoyée au serveur. */
	private static final double SEND_DEGREES = 0.5;
	/** Renvoi au moins tous les ce nombre de ticks, même sans changement (le serveur l'oublie après 50 ticks sans nouvelle). */
	private static final int RESEND_TICKS = 10;
	/** Écart (degrés) entre le regard et la dernière valeur écrite au-delà duquel il a été imposé de l'extérieur. */
	private static final float EXTERNAL_ROTATION_DEGREES = 1.0E-3F;

	/** Orientation, mode et part de tête du joueur local. */
	private static final OrientationController CONTROLLER = new OrientationController();
	private static @Nullable LocalPlayer tracked;
	/** Repère de l'orientation : −1 pour le monde, sinon le vaisseau auquel le joueur est attaché. */
	private static int frameShipId = -1;
	/** Temps (ticks + fraction) de la dernière image intégrée, NaN avant la première. */
	private static double lastFrameTime = Double.NaN;
	/** Regard écrit à la dernière dérivation, dans le repère (détection d'un regard imposé de l'extérieur). */
	private static boolean written;
	private static float writtenYaw;
	private static float writtenPitch;

	// Envoi au serveur.
	private static boolean sentActive;
	private static int sentFrame = -1;
	private static final Quaterniond SENT_BODY = new Quaterniond();
	private static double sentHeadPitch;
	private static int ticksSinceSend;
	/** Compteur d'envois (tests). */
	public static int packetsSent;
	/** Dernier niveau du client (orientation gardée d'une tranche à l'autre). */
	private static @Nullable ResourceKey<Level> lastLevel;
	/** Changement de tranche en cours : la prochaine instance du joueur reprend l'orientation au lieu du regard vanilla. */
	private static boolean carryAcrossSlices;
	/** Orientations gardées à un changement de tranche (tests). */
	public static int sliceCarries;

	/** Pose du modèle du joueur local : corps (repère {@code frameShipId}) et tangage de tête par rapport au corps. */
	public record Pose(int frameShipId, Quaternionf body, float headPitch) {
	}

	private FreeOrientation() {
	}

	public static void initialize() {
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> {
			lastLevel = null;
			reset(false);
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> {
			lastLevel = null;
			reset(false);
		}));
		// Nouveau niveau (dimension, réapparition) : regard vanilla, sauf d'une tranche à l'autre. Le serveur retire
		// l'orientation diffusée, mais des orientations envoyées avant d'avoir reçu le changement peuvent arriver après : un
		// retour vanilla les suit.
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> onLevelChange(level));
	}

	/**
	 * Le client change de niveau : d'une tranche de l'espace à une autre, hors vaisseau et en orientation libre, l'orientation
	 * est gardée (même repère monde : passage sans rotation) ; sinon retour immédiat au regard vanilla.
	 */
	private static void onLevelChange(ClientLevel level) {
		ResourceKey<Level> previous = lastLevel;
		lastLevel = level.dimension();
		if (previous != null && previous != level.dimension() && CONTROLLER.isActive() && frameShipId == -1
			&& SpaceRules.isSpaceLike(previous) && SpaceRules.isSpaceLike(level.dimension())) {
			carryAcrossSlices = true;
			written = false;
			lastFrameTime = Double.NaN;
			// Le serveur a retiré l'orientation diffusée : renvoi au prochain tick (repère réputé changé).
			sentFrame = Integer.MIN_VALUE;
			sliceCarries++;
			return;
		}
		carryAcrossSlices = false;
		reset(true);
	}

	/**
	 * Retour immédiat au regard vanilla (connexion, changement de niveau, nouvelle instance du joueur). {@code announce} :
	 * si une orientation active avait été envoyée, le serveur reçoit un retour vanilla.
	 */
	public static void reset(boolean announce) {
		if (announce && sentActive && ClientPlayNetworking.canSend(BodyOrientationPayload.TYPE)) {
			ClientPlayNetworking.send(BodyOrientationPayload.inactive());
			packetsSent++;
		}
		CONTROLLER.reset(0.0, 0.0);
		carryAcrossSlices = false;
		tracked = null;
		frameShipId = -1;
		lastFrameTime = Double.NaN;
		written = false;
		sentActive = false;
		sentFrame = -1;
		ticksSinceSend = 0;
	}

	// --- État --------------------------------------------------------------------------------------

	/** Orientation libre ou redressement en cours : caméra et modèle suivent l'orientation 3 axes. */
	public static boolean isActive() {
		return CONTROLLER.isActive();
	}

	/** Vol libre (roulis A/E actifs, poussée dans le repère du corps). */
	public static boolean isFree() {
		return CONTROLLER.isFree();
	}

	public static OrientationController.Mode mode() {
		return CONTROLLER.mode();
	}

	public static int frameShipId() {
		return frameShipId;
	}

	/** Orientation courante (lecture seule), dans le repère {@link #frameShipId}. */
	public static Quaterniondc orientation() {
		return CONTROLLER.orientation();
	}

	/** Lacet, tangage et roulis courants (degrés), dans le repère. */
	public static BodyOrientation.Angles angles() {
		return CONTROLLER.deriveAngles();
	}

	public static double headShare() {
		return CONTROLLER.headShare();
	}

	/**
	 * Base des axes du jetpack dans le repère {@code shipId} (−1 : monde) : celle du corps en vol libre, si l'orientation
	 * est exprimée dans ce repère ; sinon null (base du lacet, comportement vanilla du jetpack).
	 */
	public static JetpackMotion.@Nullable Basis basis(int shipId) {
		if (!CONTROLLER.isFree() || frameShipId != shipId || tracked != Minecraft.getInstance().player) {
			return null;
		}
		return BodyOrientation.basis(CONTROLLER.orientation());
	}

	/** Pose du modèle (troisième personne), ou null hors orientation libre et redressement. */
	public static @Nullable Pose modelPose() {
		if (!CONTROLLER.isActive()) {
			return null;
		}
		Quaterniond body = CONTROLLER.modelBody(new Quaterniond());
		return new Pose(frameShipId, new Quaternionf((float) body.x, (float) body.y, (float) body.z, (float) body.w),
			(float) CONTROLLER.headPitch());
	}

	// --- Tick ----------------------------------------------------------------------------------------

	/** Fin de tick client : mode du tick (vol libre voulu, sortie immédiate), regard dérivé, envoi au serveur. */
	public static void tick(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		if (player != tracked) {
			if (carryAcrossSlices && tracked != null && player != null) {
				// Changement de tranche : nouvelle instance du joueur, même orientation ; le regard est réécrit depuis elle.
				carryAcrossSlices = false;
				written = false;
			} else {
				// Nouvelle instance (réapparition) ou déconnexion : on repart du regard vanilla.
				reset(true);
			}
			tracked = player;
		}
		if (player == null) {
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		int frame = attachment != null ? attachment.shipId : -1;
		if (frame != frameShipId) {
			// Repère changé sans passer par les points d'entrée (ne devrait pas arriver) : retour immédiat au regard vanilla.
			exitNow();
			frameShipId = frame;
		}
		ShipEntity ship = attachment != null ? ClientAttachment.shipOf(player) : null;
		ShipTransform pose = ship != null && ship.getClientExtension() instanceof ClientShipState state && !Double.isNaN(state.playbackTick())
			? state.currentTransform() : null;
		boolean wasActive = CONTROLLER.isActive();
		if (wasActive) {
			syncExternalRotation(player, attachment);
		} else {
			reseedFromLook(player, attachment);
		}
		// Assis à un poste, ou à bord d'un vaisseau inconnu du client (attache en cours de rétablissement) : rien n'est éligible.
		boolean eligible = FreeFlightRules.eligible(player) && (attachment == null || pose != null) && !ClientAttachment.isFrozen();
		boolean usable = ClientSuit.jetpackUsable(player);
		double gravity = FreeFlightRules.feltGravity(player, attachment, ship, pose);
		boolean wantsFree = FreeFlightRules.nextFree(CONTROLLER.isFree(), usable, eligible, gravity);
		CONTROLLER.tick(wantsFree, !eligible);
		if (CONTROLLER.isActive() || wasActive) {
			writeAngles(player, attachment, pose);
		}
		if (!CONTROLLER.isActive()) {
			written = false;
			lastFrameTime = Double.NaN;
		}
		send();
	}

	// --- Image et souris -----------------------------------------------------------------------------

	/**
	 * Une image (caméra, avant le lancer de rayon de visée) : regard imposé de l'extérieur repris, roulis et redressement
	 * intégrés sur la durée écoulée depuis l'image précédente (ticks + fraction, bornée à 2 ticks, nulle en pause),
	 * regard dérivé (à bord, avec la pose de rendu de l'image, celle de la caméra). Idempotente dans une même image (vue
	 * miroir : second appel avec une durée nulle).
	 */
	public static void frame(@Nullable Entity cameraEntity, float partialTicks) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || cameraEntity != player || player != tracked || !CONTROLLER.isActive()) {
			lastFrameTime = Double.NaN;
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		if ((attachment != null ? attachment.shipId : -1) != frameShipId) {
			// Changement de repère en attente du tick.
			return;
		}
		ShipTransform pose = attachment != null ? renderPose(player, partialTicks) : null;
		if (attachment != null && pose == null) {
			return;
		}
		double now = player.tickCount + (double) partialTicks;
		double dt = Double.isNaN(lastFrameTime) || minecraft.isPaused() ? 0.0 : now - lastFrameTime;
		lastFrameTime = now;
		syncExternalRotation(player, attachment);
		int roll = 0;
		if (minecraft.gui.screen() == null && CONTROLLER.isFree()) {
			roll = (ModKeyMappings.ROLL_LEFT.isDown() ? 1 : 0) - (ModKeyMappings.ROLL_RIGHT.isDown() ? 1 : 0);
		}
		CONTROLLER.frame(dt, roll);
		writeAngles(player, attachment, pose);
	}

	/** Orientation de la caméra hors vaisseau (fournisseur « libre » de {@code ShipCameraFrame}), ou null. */
	public static @Nullable Quaternionf worldRotation(@Nullable Entity cameraEntity, Quaternionf dest) {
		if (!CONTROLLER.isActive() || frameShipId != -1 || cameraEntity == null || cameraEntity != tracked) {
			return null;
		}
		Quaterniondc q = CONTROLLER.orientation();
		return dest.set((float) q.x(), (float) q.y(), (float) q.z(), (float) q.w());
	}

	/** Orientation locale {@code q_local} dans le repère du vaisseau {@code shipId} (fournisseur « marche »), ou null. */
	public static @Nullable Quaterniondc localRotation(int shipId) {
		return CONTROLLER.isActive() && shipId >= 0 && frameShipId == shipId && tracked == Minecraft.getInstance().player
			? CONTROLLER.orientation() : null;
	}

	/** Souris (mixin M6) : faux si l'orientation libre est inactive (souris vanilla ou de bord). */
	public static boolean turn(LocalPlayer player, double xo, double yo) {
		if (player != tracked || !CONTROLLER.isActive()) {
			return false;
		}
		ShipAttachment attachment = ShipAttachable.of(player);
		if ((attachment != null ? attachment.shipId : -1) != frameShipId) {
			return false;
		}
		ShipTransform pose = attachment != null ? renderPose(player, 1.0F) : null;
		syncExternalRotation(player, attachment);
		CONTROLLER.turn(xo, yo);
		writeAngles(player, attachment, pose);
		return true;
	}

	// --- Changements de repère (vie à bord) ----------------------------------------------------------

	/**
	 * Le joueur local vient d'être attaché au vaisseau {@code shipId} par le client (orientation de sa pose courante
	 * {@code shipRotation}, R) : l'orientation passe dans le repère du vaisseau, {@code q_local = R⁻¹·q}, sans saut.
	 */
	public static void onAttached(int shipId, Quaterniondc shipRotation) {
		if (CONTROLLER.isActive() && frameShipId == -1) {
			CONTROLLER.reframe(new Quaterniond(shipRotation).conjugate());
		} else if (CONTROLLER.isActive()) {
			exitNow();
		}
		frameShipId = shipId;
		written = false;
	}

	/**
	 * Le joueur local vient d'être détaché du vaisseau {@code shipId} (orientation de la dernière pose connue
	 * {@code shipRotation}, ou null si le vaisseau a disparu) : l'orientation repasse au monde, {@code q = R·q_local} ; sans
	 * pose, le regard monde vanilla courant est repris, roulis gardé.
	 */
	public static void onDetached(int shipId, @Nullable Quaterniondc shipRotation, LocalPlayer player) {
		if (CONTROLLER.isActive() && frameShipId == shipId) {
			if (shipRotation != null) {
				CONTROLLER.reframe(shipRotation);
			} else {
				CONTROLLER.reseed(player.getYRot(), player.getXRot());
			}
		}
		frameShipId = -1;
		written = false;
	}

	/**
	 * Attache imposée par le serveur (sortie de poste, reconnexion, transfert) au vaisseau {@code shipId}, regard local
	 * ({@code yaw}, {@code pitch}) : {@code q_local = fromLook(lacet, tangage, 0)} (le roulis est perdu), mode gardé.
	 */
	public static void onServerAttach(int shipId, float yaw, float pitch) {
		if (CONTROLLER.isActive()) {
			CONTROLLER.orient(yaw, pitch, 0.0);
		} else {
			CONTROLLER.reseed(yaw, pitch);
		}
		frameShipId = shipId;
		written = false;
	}

	private static void exitNow() {
		if (CONTROLLER.isActive()) {
			CONTROLLER.tick(false, true);
		}
		written = false;
		lastFrameTime = Double.NaN;
	}

	// --- Regard dérivé -------------------------------------------------------------------------------

	private static @Nullable ShipTransform renderPose(LocalPlayer player, float partialTicks) {
		ShipEntity ship = ClientAttachment.shipOf(player);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
			return null;
		}
		return state.renderTransform(partialTicks);
	}

	/** Mode vanilla : l'orientation suit le regard (local à bord, monde sinon), sans roulis. */
	private static void reseedFromLook(LocalPlayer player, @Nullable ShipAttachment attachment) {
		if (attachment != null) {
			CONTROLLER.reseed(attachment.yaw, attachment.pitch);
		} else {
			CONTROLLER.reseed(player.getYRot(), player.getXRot());
		}
	}

	/**
	 * Regard modifié par autre chose que nous (téléportation, {@code /tp}, visée de test ; à bord, le regard local) : nouvel
	 * avant, roulis gardé.
	 */
	private static void syncExternalRotation(LocalPlayer player, @Nullable ShipAttachment attachment) {
		float yaw = attachment != null ? attachment.yaw : player.getYRot();
		float pitch = attachment != null ? attachment.pitch : player.getXRot();
		if (written && (Math.abs(yaw - writtenYaw) > EXTERNAL_ROTATION_DEGREES || Math.abs(pitch - writtenPitch) > EXTERNAL_ROTATION_DEGREES)) {
			CONTROLLER.reseed(yaw, pitch);
		}
	}

	/**
	 * Regard dérivé de l'orientation. Hors vaisseau : lacet (continu), tangage, tête et corps vanilla, valeurs précédentes
	 * décalées d'autant, comme {@code Entity#turn} (pas de balayage d'interpolation quand le lacet saute au pôle). À bord :
	 * regard local ({@code attachment.yaw/pitch}), puis regard monde par la pose donnée. Le balancement de la main
	 * ({@code xBob}, {@code yBob}) est figé sur le regard : il amplifierait ce saut.
	 */
	private static void writeAngles(LocalPlayer player, @Nullable ShipAttachment attachment, @Nullable ShipTransform pose) {
		BodyOrientation.Angles angles = CONTROLLER.deriveAngles();
		if (attachment != null) {
			attachment.yaw = AttachFrames.continuousYaw(attachment.yaw, (float) angles.yaw());
			attachment.pitch = Mth.clamp((float) angles.pitch(), -90.0F, 90.0F);
			written = true;
			writtenYaw = attachment.yaw;
			writtenPitch = attachment.pitch;
			if (pose != null) {
				ClientAttachment.applyWorldAngles(player, attachment, pose.rotation());
			}
		} else {
			float oldYaw = player.getYRot();
			float oldPitch = player.getXRot();
			float yaw = AttachFrames.continuousYaw(oldYaw, (float) angles.yaw());
			player.setYRot(yaw);
			player.setXRot((float) angles.pitch());
			float pitch = player.getXRot();
			player.yRotO += yaw - oldYaw;
			player.xRotO = Mth.clamp(player.xRotO + pitch - oldPitch, -90.0F, 90.0F);
			player.yHeadRotO += yaw - player.getYHeadRot();
			player.setYHeadRot(yaw);
			player.yBodyRotO += yaw - player.yBodyRot;
			player.yBodyRot = yaw;
			written = true;
			writtenYaw = player.getYRot();
			writtenPitch = pitch;
		}
		player.xBob = player.getXRot();
		player.xBobO = player.getXRot();
		player.yBob = player.getYRot();
		player.yBobO = player.getYRot();
	}

	// --- Réseau --------------------------------------------------------------------------------------

	/**
	 * Fin de tick : orientation du corps (dans le repère) envoyée si elle a changé de plus d'un demi-degré, si le repère a
	 * changé, ou au bout de 10 ticks ; au retour au regard vanilla, un seul envoi sans {@code ACTIVE}. Au plus un envoi par
	 * tick.
	 */
	private static void send() {
		ticksSinceSend++;
		if (!ClientPlayNetworking.canSend(BodyOrientationPayload.TYPE)) {
			return;
		}
		if (CONTROLLER.isActive()) {
			Quaterniond body = CONTROLLER.modelBody(new Quaterniond());
			double headPitch = CONTROLLER.headPitch();
			boolean due = !sentActive || sentFrame != frameShipId || ticksSinceSend >= RESEND_TICKS
				|| BodyOrientation.angle(SENT_BODY, body) > SEND_DEGREES || Math.abs(headPitch - sentHeadPitch) > SEND_DEGREES;
			if (due) {
				ClientPlayNetworking.send(new BodyOrientationPayload(frameShipId, (float) body.x, (float) body.y, (float) body.z, (float) body.w,
					(float) headPitch, BodyOrientationPayload.ACTIVE));
				SENT_BODY.set(body);
				sentHeadPitch = headPitch;
				sentFrame = frameShipId;
				sentActive = true;
				ticksSinceSend = 0;
				packetsSent++;
			}
		} else if (sentActive) {
			ClientPlayNetworking.send(BodyOrientationPayload.inactive());
			sentActive = false;
			ticksSinceSend = 0;
			packetsSent++;
		}
	}
}
