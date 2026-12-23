package com.spacecraft.client.suit;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.jetpack.JetpackMotion;
import java.util.ArrayDeque;
import java.util.Deque;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.entity.event.v1.EntityElytraEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Combinaison du joueur local, côté client (P5_DESIGN §9) : instantané reçu du serveur (attachement synchronisé),
 * bascules prédites, poussée calculée pendant le déplacement, amortisseurs relatifs à un vaisseau.
 *
 * <p>Prédiction des bascules : on envoie des <em>intentions</em> (bits à basculer, numérotées), jamais un état désiré.
 * L'état affiché vaut les bascules de l'instantané, auxquelles on applique celles qui ne sont pas encore acquittées
 * ({@code seq > ackSeq}). Une fermeture automatique du casque par le serveur n'est donc jamais annulée par un état client
 * périmé. Sans acquittement au bout de {@link #RESEND_TICKS} ticks, l'intention est réémise (le serveur ignore une
 * séquence déjà appliquée).
 */
public final class ClientSuit {
	/** Réémission d'une bascule non acquittée. */
	private static final int RESEND_TICKS = 40;
	/** Vitesse au-delà de laquelle un vaisseau quitté en jetpack devient le repère des amortisseurs (blocs/tick, 1 m/s). */
	private static final double RELATIVE_DAMPENER_MIN_SPEED = 0.05;
	/** Au-delà de cette distance du vaisseau de référence, les amortisseurs redeviennent absolus. */
	private static final double RELATIVE_DAMPENER_RANGE = 128.0;

	private record Flip(int seq, int mask, long sentTick) {
	}

	private static final Deque<Flip> PENDING = new ArrayDeque<>();
	private static int seq;
	/** Poussée et engagement calculés au dernier déplacement du joueur local (consommation annoncée, HUD, son). */
	private static float throttle;
	private static boolean engaged;
	/** Vaisseau dont la vitesse sert de référence aux amortisseurs, ou −1. */
	private static int referenceShipId = -1;

	private ClientSuit() {
	}

	public static void initialize() {
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> reset());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientSuit::reset));
		// Jetpack et élytres sont exclusifs (prédiction du démarrage du vol plané).
		EntityElytraEvents.ALLOW.register(entity -> !(entity instanceof LocalPlayer local && jetpackUsable(local)));
	}

	private static void reset() {
		PENDING.clear();
		seq = 0;
		throttle = 0.0F;
		engaged = false;
		referenceShipId = -1;
	}

	// --- État ----------------------------------------------------------------------------------------

	/** Instantané reçu du serveur (combinaison pleine tant qu'il n'est pas arrivé). */
	public static SuitState snapshot(LocalPlayer local) {
		SuitState state = local.getAttached(ModAttachments.SUIT);
		return state != null ? state : SuitState.full();
	}

	/** Bascules affichées : celles de l'instantané, plus les intentions non acquittées. */
	public static byte toggles(LocalPlayer local) {
		SuitState state = snapshot(local);
		PENDING.removeIf(flip -> flip.seq <= state.ackSeq());
		int toggles = state.toggles();
		for (Flip flip : PENDING) {
			toggles ^= flip.mask;
		}
		return (byte) (toggles & SuitState.TOGGLE_MASK);
	}

	public static boolean has(LocalPlayer local, byte toggle) {
		return (toggles(local) & toggle) != 0;
	}

	public static float throttle() {
		return engaged ? throttle : 0.0F;
	}

	public static boolean engaged() {
		return engaged;
	}

	/** Amortisseurs relatifs à un vaisseau en cours. */
	public static boolean relativeDampeners() {
		return referenceShipId != -1;
	}

	// --- Bascules ------------------------------------------------------------------------------------

	/** Nouvelle intention de bascule (touches de la combinaison), envoyée tout de suite. */
	public static void flip(LocalPlayer local, int mask) {
		if ((mask & (SuitState.JETPACK_ON | SuitState.DAMPENERS_ON)) != 0) {
			referenceShipId = -1;
		}
		seq++;
		Flip flip = new Flip(seq, mask & SuitState.TOGGLE_MASK, local.level().getGameTime());
		PENDING.add(flip);
		send(flip.seq, flip.mask);
	}

	/**
	 * Fin de tick : poussée du tick envoyée tant que le jetpack porte le joueur, puis un dernier envoi à 0 ; intentions non
	 * acquittées réémises.
	 */
	public static void sendTick(LocalPlayer local, boolean wasEngaged) {
		long now = local.level().getGameTime();
		toggles(local);
		for (Flip flip : PENDING) {
			if (now - flip.sentTick >= RESEND_TICKS) {
				send(flip.seq, flip.mask);
				PENDING.remove(flip);
				PENDING.addFirst(new Flip(flip.seq, flip.mask, now));
				break;
			}
		}
		if (engaged || wasEngaged) {
			if (ClientPlayNetworking.canSend(SuitControlPayload.TYPE)) {
				ClientPlayNetworking.send(new SuitControlPayload(seq, (byte) 0, SuitControlPayload.encodeThrottle(throttle()),
					engaged ? SuitControlPayload.ENGAGED : 0));
			}
		}
	}

	private static void send(int sequence, int mask) {
		if (ClientPlayNetworking.canSend(SuitControlPayload.TYPE)) {
			ClientPlayNetworking.send(new SuitControlPayload(sequence, (byte) mask, SuitControlPayload.encodeThrottle(throttle()),
				engaged ? SuitControlPayload.ENGAGED : 0));
		}
	}

	// --- Jetpack -------------------------------------------------------------------------------------

	/**
	 * Le jetpack pourrait porter le joueur : allumé (prédit), avec hydrogène et énergie d'après l'instantané, ni vol
	 * créatif, ni spectateur, ni passager, ni endormi, ni dans un fluide (nage vanilla).
	 */
	public static boolean jetpackUsable(LocalPlayer local) {
		SuitState state = snapshot(local);
		return has(local, SuitState.JETPACK_ON) && state.hydrogen() > 0.0F && state.energy() > 0.0F && local.isAlive()
			&& !local.getAbilities().flying && !local.isSpectator() && !local.isPassenger() && !local.isSleeping() && !local.isInWater()
			&& !local.isInLava();
	}

	/**
	 * Le jetpack porte le joueur ce tick : utilisable, et en l'air, montée demandée ou vol libre (au sol, c'est la marche ;
	 * en vol libre, en apesanteur, le contact d'un bloc ne pose pas le joueur).
	 */
	public static boolean jetpackEngaged(LocalPlayer local) {
		return jetpackUsable(local) && (!local.onGround() || upHeld(local) || FreeOrientation.isFree());
	}

	private static boolean upHeld(LocalPlayer local) {
		return Minecraft.getInstance().gui.screen() == null && local.input.keyPresses.jump();
	}

	/**
	 * Commande du tick (touches brutes), avec la référence de vitesse et la base des axes données (base du corps en vol
	 * libre, sinon null : base du lacet) ; aucune entrée avec un écran ouvert, ni en vue déportée (REMOTE_CONTROL_DESIGN, lot 4 :
	 * C fait descendre le drone, pas le corps ; les amortisseurs de la combinaison tiennent toujours).
	 */
	public static JetpackMotion.Command command(LocalPlayer local, Vec3 reference, JetpackMotion.@Nullable Basis basis) {
		boolean dampeners = has(local, SuitState.DAMPENERS_ON);
		if (Minecraft.getInstance().gui.screen() != null || ClientRemoteView.isViewing()) {
			return new JetpackMotion.Command(0, 0, 0, dampeners, reference, basis);
		}
		ClientInput input = local.input;
		Input keys = input.keyPresses;
		int forward = (keys.forward() ? 1 : 0) - (keys.backward() ? 1 : 0);
		int strafe = (keys.left() ? 1 : 0) - (keys.right() ? 1 : 0);
		int vertical = (keys.jump() ? 1 : 0) - (ModKeyMappings.SHIP_DOWN.isDown() ? 1 : 0);
		return new JetpackMotion.Command(forward, strafe, vertical, dampeners, reference, basis);
	}

	/** Poussée du déplacement de ce tick (0 si le jetpack ne portait pas le joueur). */
	public static void recordThrottle(float value, boolean isEngaged) {
		throttle = value;
		engaged = isEngaged;
	}

	// --- Amortisseurs relatifs -----------------------------------------------------------------------

	/** Détachement en jetpack d'un vaisseau qui bouge : ses amortisseurs suivent désormais ce vaisseau. */
	public static void onDetached(LocalPlayer local, int shipId, Vec3 pointVelocity) {
		referenceShipId = jetpackUsable(local) && pointVelocity.length() > RELATIVE_DAMPENER_MIN_SPEED ? shipId : -1;
	}

	/** Attaché ailleurs, posé sur le monde : plus de référence. */
	public static void clearReference() {
		referenceShipId = -1;
	}

	/**
	 * Vitesse de référence des amortisseurs (blocs/tick) : celle du vaisseau quitté en ce point, ou zéro. La référence est
	 * levée si le vaisseau disparaît, s'éloigne de plus de 128 blocs, ou si le joueur touche le sol du monde.
	 */
	public static Vec3 reference(LocalPlayer local) {
		if (referenceShipId == -1) {
			return Vec3.ZERO;
		}
		ShipEntity ship = ShipManager.get(local.level()).byId(referenceShipId);
		if (ship == null || ship.isRemoved() || !(ship.getClientExtension() instanceof ClientShipState state) || ShipAttachable.isAttached(local)
			|| local.onGround() || ship.getWorldBounds().distanceToSqr(local.position()) > RELATIVE_DAMPENER_RANGE * RELATIVE_DAMPENER_RANGE) {
			referenceShipId = -1;
			return Vec3.ZERO;
		}
		ShipTransform pose = state.currentTransform();
		return AttachFrames.pointVelocityPerTick(ship, pose, local.position());
	}
}
