package com.spacecraft.survival.look;

import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.SetSuitLookPayload;
import com.spacecraft.network.payload.SuitLookRefusedPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.SuitStation;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Tenue des joueurs côté serveur (docs/SUIT_LOOK_DESIGN.md) : seul endroit qui change une tenue, et seulement à une salle médicale.
 *
 * <p>Le client n'annonce que la tenue voulue ; tout le reste est vérifié ici à chaque demande ({@link #request}). Le menu ouvert ne
 * suffit pas : il reste valide jusqu'à la portée d'interaction (plus que les 3 blocs du soin), sans énergie, et à toute distance par le
 * terminal de la grille ({@code RemoteAccess}). Un refus est annoncé au client, qui abandonne sa retouche et montre de nouveau la tenue
 * en vigueur (celle de l'attachement, qu'il a toujours à jour).
 */
public final class SuitLookService {
	/** Changements par seconde et par joueur ; l'écran en envoie quatre au plus. */
	public static final int CHANGES_PER_SECOND = 10;
	/** Ticks pendant lesquels une poussée du jetpack garde ses flammes : le client l'annonce à chaque tick, au rythme du réseau. */
	private static final int THRUST_MEMORY_TICKS = 3;

	/** Réponse à une demande de changement. */
	public enum Answer {
		ACCEPTED,
		/** Demandes trop rapprochées. */
		TOO_FAST,
		/** Joueur mort ou spectateur. */
		UNABLE,
		/** Pas de menu de salle médicale valide (droit d'accès compris : {@code SEBlockEntity#stillValid}). */
		NO_STATION,
		/** Salle éteinte, endommagée ou sans énergie. */
		OUT_OF_SERVICE,
		/** Plus loin que la portée du soin ({@link SuitStation#RANGE}). */
		TOO_FAR
	}

	private SuitLookService() {
	}

	public static void initialize() {
		LegacySuit.initialize();
		ServerPlayNetworking.registerGlobalReceiver(SetSuitLookPayload.TYPE, (payload, context) -> request(context.player(), payload.look()));
		ServerTickEvents.END_SERVER_TICK.register(SuitLookService::tick);
	}

	/** Demande du client : tenue changée, ou refus renvoyé au joueur. */
	public static Answer request(ServerPlayer player, SuitLook look) {
		Answer answer = RateLimits.tryConsume(player, RateLimits.Channel.SUIT_LOOK, CHANGES_PER_SECOND) ? check(player) : Answer.TOO_FAST;
		if (answer == Answer.ACCEPTED) {
			if (!look.equals(player.getAttached(ModAttachments.SUIT_LOOK))) {
				player.setAttached(ModAttachments.SUIT_LOOK, look);
			}
		} else if (ServerPlayNetworking.canSend(player, SuitLookRefusedPayload.TYPE)) {
			ServerPlayNetworking.send(player, SuitLookRefusedPayload.INSTANCE);
		}
		return answer;
	}

	private static Answer check(ServerPlayer player) {
		if (!player.isAlive() || player.isSpectator()) {
			return Answer.UNABLE;
		}
		if (!(player.containerMenu instanceof MedicalRoomMenu menu) || !(menu.blockEntity() instanceof MedicalRoomBlockEntity room)) {
			return Answer.NO_STATION;
		}
		GridContext context = room.gridContext();
		if (context == null || !menu.stillValid(player)) {
			return Answer.NO_STATION;
		}
		if (!room.isWorking() || !SuitStation.powered(context, room.gridPos())) {
			return Answer.OUT_OF_SERVICE;
		}
		return SuitStation.inRange(player, context, room.gridPos()) ? Answer.ACCEPTED : Answer.TOO_FAR;
	}

	/**
	 * État visible de chaque joueur, envoyé aux autres quand il change : visière, voyants et flammes de sa tenue, et vol au jetpack avec
	 * ou sans tenue. Rien pour un joueur sans tenue qui ne vole pas.
	 */
	private static void tick(MinecraftServer server) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			SuitLook look = player.getAttached(ModAttachments.SUIT_LOOK);
			Byte known = player.getAttached(ModAttachments.SUIT_STATUS);
			boolean dressed = look != null && look.enabled();
			boolean flying = SuitService.jetpackFlying(player);
			if (!dressed && !flying) {
				if (known != null) {
					player.removeAttached(ModAttachments.SUIT_STATUS);
				}
				continue;
			}
			byte status = dressed ? SuitStatus.withFlight(status(player), flying) : SuitStatus.ONLY_FLYING;
			if (known == null || known != status) {
				player.setAttached(ModAttachments.SUIT_STATUS, status);
			}
		}
	}

	private static byte status(ServerPlayer player) {
		SuitRuntime suit = SuitService.existing(player);
		if (suit == null) {
			return SuitStatus.CALM;
		}
		boolean closed = suit.has(SuitState.HELMET_CLOSED);
		return SuitStatus.pack(closed, suit.oxygenFraction(), (suit.status() & SuitState.ASPHYXIA) != 0,
			!closed && (suit.status() & SuitState.BREATHABLE) != 0, SuitService.jetpackEngagedRecently(player, THRUST_MEMORY_TICKS));
	}
}
