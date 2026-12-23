package com.spacecraft.client.input;

import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientPilotStatus;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.util.Mth;

/**
 * Commandes de vol du joueur local, envoyées au serveur à chaque tick de pilotage ({@link PilotInputPayload}, numérotées
 * depuis P8 pour la prédiction du vaisseau : {@link ClientShipPrediction}), seulement s'il est le pilote aux commandes (un
 * passager ne commande rien ; le serveur l'ignorerait) ou s'il commande un drone à distance (REMOTE_CONTROL_DESIGN, lot 4 :
 * l'entrée va au drone, même si le corps est assis à un autre poste ; {@link PilotView#commandedShip()}).
 *
 * <p>Clavier : avant/arrière et gauche/droite = déplacement vanilla, monter = saut, descendre = C, roulis = Q/E,
 * amortisseurs = Z (bascule), clic gauche tenu = gâchette d'un équipement de la barre du poste (P9, lot 2 : {@code FLAG_FIRE}),
 * frein à main des roues (WHEELS_DESIGN, lot R3 : {@code FLAG_TOGGLE_HANDBRAKE}) = P avec le verrouillage si le vaisseau a des roues
 * et que la touche dédiée facultative n'est pas liée, sinon cette touche seule.
 * Souris : pendant le pilotage elle ne tourne plus la tête (mixin M6) ; son déplacement,
 * cumulé sur le tick, devient une consigne de tangage et de lacet proportionnelle à sa vitesse, comme dans Space
 * Engineers.
 */
public final class PilotInputCollector {
	/** Rotation de tête « demandée » par la souris en un tick (degrés) qui correspond à la pleine vitesse de rotation. */
	private static final double MOUSE_FULL_RATE_DEGREES = 6.0;
	/** Même échelle que {@code Entity#turn} : un déplacement de souris en degrés de rotation de tête. */
	private static final double TURN_SCALE = 0.15;

	private static double mouseYawDegrees;
	private static double mousePitchDegrees;
	/** Bascules demandées par la barre d'outils du poste (P9, lot 2), ajoutées à la prochaine entrée. */
	private static int queuedToggles;

	private PilotInputCollector() {
	}

	/**
	 * Bascule (amortisseurs ou verrouillage) demandée par un emplacement de la barre d'outils du poste (P9, lot 2) : elle part
	 * avec la prochaine entrée numérotée, comme la touche, et le vaisseau prédit l'applique au même tick que le serveur. Deux
	 * demandes dans un tick s'annulent.
	 */
	public static void queueToggle(int flag) {
		queuedToggles ^= flag & PilotInputPayload.EDGE_FLAGS;
	}

	/** Déplacement de souris intercepté pendant le pilotage (arguments de {@code LocalPlayer#turn}). */
	public static void addMouseTurn(double xo, double yo) {
		mouseYawDegrees += xo * TURN_SCALE;
		mousePitchDegrees += yo * TURN_SCALE;
	}

	/**
	 * Début du tick du niveau client, avant l'avance des poses des vaisseaux : construit, numérote et envoie la commande si le
	 * joueur est le pilote aux commandes, et la note pour la prédiction (P8, lot E) : le vaisseau prédit y répond dans ce tick.
	 */
	public static void tick(Minecraft minecraft) {
		if (PilotView.pilotedShip() == null) {
			// Plus assis : le prochain poste repartira d'un regard droit devant.
			PassengerLook.clear();
		}
		// Le drone d'une session distante, sinon le vaisseau du poste (lot 4).
		ShipEntity ship = PilotView.commandedShip();
		if (ship == null || !PilotView.isCommanding()) {
			mouseYawDegrees = 0;
			mousePitchDegrees = 0;
			queuedToggles = 0;
			if (ship != null || ClientRemoteView.hasSession()) {
				while (ModKeyMappings.DAMPENERS.consumeClick()) {
					// Passager assis : les amortisseurs du vaisseau ne sont pas les siens, ni ceux de sa combinaison. Drone pas encore
					// reçu : ni ceux de la combinaison du corps.
				}
			}
			while (ModKeyMappings.SHIP_LOCK.consumeClick()) {
				// Hors des commandes : la touche de verrouillage ne fait rien (le serveur l'ignorerait).
			}
			while (ModKeyMappings.HANDBRAKE.consumeClick()) {
				// Hors des commandes : pas de frein à main.
			}
			// Hors d'un poste, la touche revient à la combinaison (SuitInputCollector).
			return;
		}
		boolean toggleDampeners = false;
		while (ModKeyMappings.DAMPENERS.consumeClick()) {
			toggleDampeners = !toggleDampeners;
		}
		// Verrouillage des connecteurs et patins (P8, lot B) : front montant de la touche ; deux appuis dans un tick s'annulent.
		boolean toggleLock = false;
		while (ModKeyMappings.SHIP_LOCK.consumeClick()) {
			toggleLock = !toggleLock;
		}
		// Frein à main des roues (WHEELS_DESIGN, lot R3) : touche dédiée si elle est liée, sinon P avec le verrouillage ; seulement pour
		// un vaisseau à roues (le serveur basculerait sinon un frein à main sans effet).
		boolean toggleHandbrake = false;
		while (ModKeyMappings.HANDBRAKE.consumeClick()) {
			toggleHandbrake = !toggleHandbrake;
		}
		if (ModKeyMappings.HANDBRAKE.isUnbound()) {
			toggleHandbrake = toggleLock;
		}
		toggleHandbrake &= hasWheels(ship);
		// Bascules de la barre d'outils du poste (P9, lot 2), cumulées aux touches.
		toggleDampeners ^= (queuedToggles & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0;
		toggleLock ^= (queuedToggles & PilotInputPayload.FLAG_TOGGLE_LOCK) != 0;
		toggleHandbrake ^= (queuedToggles & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0;
		queuedToggles = 0;
		PilotInput input = minecraft.gui.screen() != null ? PilotInput.ZERO : collect(minecraft.options);
		mouseYawDegrees = 0;
		mousePitchDegrees = 0;
		if (ClientPlayNetworking.canSend(PilotInputPayload.TYPE)) {
			int flags = (toggleDampeners ? PilotInputPayload.FLAG_TOGGLE_DAMPENERS : 0) | (toggleLock ? PilotInputPayload.FLAG_TOGGLE_LOCK : 0)
				| (toggleHandbrake ? PilotInputPayload.FLAG_TOGGLE_HANDBRAKE : 0) | (ClientToolbar.isFiring() ? PilotInputPayload.FLAG_FIRE : 0);
			// Entrée numérotée (P8, lot E) : file du serveur, accusé dans la pose, prédiction du vaisseau dès ce tick.
			int seq = ClientShipPrediction.nextSeq();
			ClientLatencySimulator.outgoing(new PilotInputPayload(ship.getId(), input, flags, seq));
			ClientShipPrediction.recordInput(ship, seq, input, flags);
		}
	}

	/** Le vaisseau (ou le corps de son groupe) a des roues : roues reçues, ou roues comptées par l'état du HUD. */
	static boolean hasWheels(ShipEntity ship) {
		if (ClientWheels.hasWheels(ship.getId())) {
			return true;
		}
		PilotStatusPayload status = ClientPilotStatus.forShip(ship.getId());
		return status != null && status.wheelCount() > 0;
	}

	private static PilotInput collect(Options options) {
		float pitch = (float) Mth.clamp(-mousePitchDegrees / MOUSE_FULL_RATE_DEGREES, -1.0, 1.0);
		float yaw = (float) Mth.clamp(mouseYawDegrees / MOUSE_FULL_RATE_DEGREES, -1.0, 1.0);
		return new PilotInput(
			axis(options.keyRight, options.keyLeft),
			axis(options.keyJump, ModKeyMappings.SHIP_DOWN),
			axis(options.keyUp, options.keyDown),
			pitch,
			yaw,
			axis(ModKeyMappings.ROLL_RIGHT, ModKeyMappings.ROLL_LEFT));
	}

	private static float axis(KeyMapping positive, KeyMapping negative) {
		return (positive.isDown() ? 1.0F : 0.0F) - (negative.isDown() ? 1.0F : 0.0F);
	}
}
