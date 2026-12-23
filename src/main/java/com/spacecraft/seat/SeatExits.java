package com.spacecraft.seat;

import com.spacecraft.logic.RateLimits;
import com.spacecraft.ship.ShipEntity;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Descente d'un poste par la touche Maj (rapport du joueur du 2026-12-21 : « coincé dans les blocs de ton vaisseau, tu
 * suffoques ») : un joueur assis à un poste, à bord d'un vaisseau ({@link ShipEntity}) comme sur une grille du monde
 * ({@link WorldSeatEntity}), ne se lève que s'il a une place de sortie libre ({@link ShipEntity#hasFreeExit},
 * {@link WorldSeats#hasFreeExit}). Sinon il reste assis, avec un message : il peut encore piloter, dégager les abords du poste ou
 * attendre, au lieu de finir dans un bloc du monde, dans la coque d'un autre vaisseau ou dans les cases pleines de son poste.
 *
 * <p>Seule la touche Maj passe par ici ({@code PlayerMixin}, C2c : {@code Player#rideTick}). Une descente forcée par le jeu
 * ({@code stopRiding} : poste détruit, grille assemblée, déconnexion, droits perdus sur un siège du monde) n'est jamais refusée :
 * la monture y garde son repli. Les autres montures (bateau, cheval…) ne sont pas concernées. Thread du serveur.
 *
 * <p>Limite : un joueur qui ne peut pas dégager les abords du poste (construction protégée d'un autre, mode aventure) reste
 * assis tant qu'ils sont pris ; avant cette règle, il finissait dans le bloc.
 */
public final class SeatExits {
	/** Message à l'occupant gardé assis faute de place de sortie libre. */
	public static final String NO_EXIT_MESSAGE = "message.spacecraft.seat.no_exit";
	/**
	 * Durée (ticks) d'un refus : tant que Maj reste tenue, la recherche d'une place (cases autour du poste, balayages contre le
	 * monde et les autres vaisseaux) ne tourne pas à chaque tick, et le message n'est renvoyé qu'à ce rythme.
	 */
	public static final int RETRY_TICKS = 5;
	/**
	 * Tick serveur du dernier refus de chaque joueur gardé assis, par entité joueur (comme {@code WorldSeats#DISMOUNTS}) : le tick
	 * est lu sur l'horloge de son serveur, qui repart de zéro avec un autre monde ; une entité partie s'en va avec elle.
	 */
	private static final Map<ServerPlayer, Long> REFUSALS = new WeakHashMap<>();

	private SeatExits() {
	}

	/**
	 * Le joueur {@code player}, qui tient Maj, peut-il se lever de sa monture ? Vrai pour toute monture qui n'est pas un poste du
	 * mod. Assis à un poste : vrai s'il a une place de sortie libre ; sinon faux, avec le message {@link #NO_EXIT_MESSAGE} en
	 * surimpression. Un refus vaut {@value #RETRY_TICKS} ticks sans nouvelle recherche ; un tick noté dans le futur (horloge d'un
	 * autre monde) ne vaut rien.
	 */
	public static boolean mayStandUp(ServerPlayer player) {
		Entity mount = player.getVehicle();
		if (!(mount instanceof ShipEntity) && !(mount instanceof WorldSeatEntity)) {
			return true;
		}
		long now = RateLimits.now(player);
		Long refused = REFUSALS.get(player);
		if (refused != null && refused <= now && now - refused < RETRY_TICKS) {
			return false;
		}
		boolean free = mount instanceof ShipEntity ship ? ship.hasFreeExit(player) : WorldSeats.hasFreeExit((WorldSeatEntity) mount, player);
		if (free) {
			REFUSALS.remove(player);
			return true;
		}
		REFUSALS.put(player, now);
		player.sendOverlayMessage(Component.translatable(NO_EXIT_MESSAGE));
		return false;
	}
}
