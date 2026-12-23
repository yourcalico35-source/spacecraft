package com.spacecraft.network;

import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.wheel.WheelService;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Réception côté serveur des payloads de vaisseau envoyés par les clients (thread serveur). Rien de ce qui vient du
 * client n'est cru sur parole : vaisseau existant, joueur à portée du bloc, bloc présent, droits d'interaction, pilote
 * réel du vaisseau, valeurs bornées. La position locale des joueurs attachés est reçue par {@code ServerShipAttachments}.
 */
public final class ShipServerHandlers {
	private ShipServerHandlers() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(PilotInputPayload.TYPE, (payload, context) -> onPilotInput(context.player(), payload));
		ServerPlayNetworking.registerGlobalReceiver(ShipInteractPayload.TYPE, (payload, context) -> onInteract(context.player(), payload));
	}

	/**
	 * Entrée de pilotage : seulement du joueur vivant assis aux commandes de ce vaisseau (bornée par le vaisseau), ou qui le commande
	 * à distance ({@link RemoteSessions#isPilotOf}, REMOTE_CONTROL_DESIGN, lot 2), et qui a le droit de le piloter ({@link ShipOwnership#mayPilot} : équipage ou opérateur ; un occupant qui vient de le perdre est levé au
	 * tick suivant). Pendant la vue d'une caméra liée (lot 6B), elle vaut zéro, drapeaux et tir retirés. Numérotée (P8, lot E : client
	 * qui prédit son vaisseau), elle est mise en file et appliquée au pré-tick,
	 * drapeaux compris ; sinon tout de suite, comme avant P8, avec au plus une entrée à fronts (bascules) par tick serveur et par
	 * vaisseau : les fronts des suivantes du même tick sont ignorés (audit de sécurité du 2026-12-05, 1.B1).
	 */
	public static void onPilotInput(ServerPlayer player, PilotInputPayload payload) {
		ShipEntity ship = findShip(player, payload.shipId());
		if (ship == null || !player.isAlive() || !ShipOwnership.mayPilot(player, ship)) {
			return;
		}
		// Pilote assis aux commandes, ou pilote distant de ce drone (REMOTE_CONTROL_DESIGN, lot 2). Un joueur en session ne
		// commande que son drone : son corps assis à un autre poste ne pilote pas ce vaisseau-là.
		boolean remote = RemoteSessions.isPilotOf(player, ship);
		boolean seated = player.getVehicle() == ship && ship.seats().controllerId() == player.getId() && !RemoteSessions.hasSession(player);
		if (!remote && !seated) {
			return;
		}
		if (remote) {
			// Le corps ne bouge pas pendant la session : sans ceci, l'éjection pour inactivité de vanilla le déconnecterait.
			player.resetLastActionTime();
		}
		if (CameraViews.isLinked(player)) {
			// Vue d'une caméra liée (complément D13 §1) : le pilote lâche les commandes, tir compris ; le vaisseau tient avec ses
			// amortisseurs ou continue sous pilote automatique. Le vaisseau piloté est hors de la vue du client.
			player.resetLastActionTime();
			ship.applyPilotInput(PilotInput.ZERO, false);
			if (payload.seq() > 0) {
				// Revue du lot 6B, M-c : numéro accusé quand même (entrée nulle mise en file), sinon le client, à la sortie de la vue,
				// rejouerait toutes ses entrées non accusées.
				ship.applyPilotInput(PilotInput.ZERO, 0, payload.seq(), player);
			}
			ship.control().setFire(false, player.level().getGameTime());
			return;
		}
		if (payload.seq() > 0) {
			ship.applyPilotInput(payload.input(), payload.flags(), payload.seq(), player);
			return;
		}
		int flags = payload.flags();
		if ((flags & PilotInputPayload.EDGE_FLAGS) != 0 && !ship.control().acceptUnnumberedEdges(player.level().getServer().getTickCount())) {
			flags &= ~PilotInputPayload.EDGE_FLAGS;
		}
		boolean toggleDampeners = (flags & PilotInputPayload.FLAG_TOGGLE_DAMPENERS) != 0;
		boolean toggleLock = (flags & PilotInputPayload.FLAG_TOGGLE_LOCK) != 0;
		boolean toggleHandbrake = (flags & PilotInputPayload.FLAG_TOGGLE_HANDBRAKE) != 0;
		// Groupe amarré avec un vaisseau possédé qu'il ne peut pas piloter (audit du 2026-12-05, 2.C1) : ni poussée, ni amortisseurs,
		// ni gâchette (le pré-tick du vaisseau remet aussi l'entrée à zéro) ; frein à main et verrouillage gardés.
		boolean barred = DockingService.barredFromCommand(ship);
		if (barred) {
			// Lutte d'un vaisseau saisi par patin (P8_DESIGN §5.6) : lue par son arrachement, jamais appliquée au vol.
			ship.control().noteStruggle(payload.input().sanitized(), player.level().getGameTime());
		}
		ship.applyPilotInput(barred ? PilotInput.ZERO : payload.input(), !barred && toggleDampeners);
		ship.control().setFire(!barred && payload.fireHeld(), player.level().getGameTime());
		if (barred && (!payload.input().isZero() || toggleDampeners || payload.fireHeld())) {
			DockingService.noticeBarred(player, ship, player.level().getGameTime());
		}
		if (toggleHandbrake) {
			WheelService.toggleHandbrake(ship);
		}
		if (toggleLock && player.level() instanceof ServerLevel level) {
			// Touche de verrouillage (P8, lot B) : traitée en phase d'amarrage (droits du pilote vérifiés à ce moment). Partagée avec
			// le frein à main (WHEELS_DESIGN, lot R3) : « rien à verrouiller » devient l'état du frein à main.
			DockingService.get(level).requestLockKey(ship, player, toggleHandbrake);
		} else if (toggleHandbrake) {
			player.sendOverlayMessage(WheelService.handbrakeMessage(ship));
		}
	}

	/** Action sur un bloc de vaisseau (utiliser, poser, casser) : validée et exécutée par {@link ShipInteractionService}. */
	static void onInteract(ServerPlayer player, ShipInteractPayload payload) {
		ShipInteractionService.handle(player, payload);
	}

	private static @Nullable ShipEntity findShip(ServerPlayer player, int shipId) {
		ShipEntity ship = ShipManager.get(player.level()).byId(shipId);
		return ship == null || ship.isRemoved() ? null : ship;
	}
}
