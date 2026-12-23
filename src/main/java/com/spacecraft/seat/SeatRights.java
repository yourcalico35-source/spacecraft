package com.spacecraft.seat;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.control.PilotInput;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Postes réservés à l'équipage (décision du joueur du 2026-12-05, docs/OWNERSHIP.md §2.6) : comme dans Space Engineers, seuls
 * l'équipage et les opérateurs prennent les commandes d'un poste — poste de pilotage ou siège de pilotage, à bord d'un vaisseau
 * comme sur une grille du monde : s'y asseoir, y rester, piloter, se servir de sa barre d'outils et de sa gâchette.
 * <ul>
 *   <li><b>À bord</b> : {@link ShipOwnership#mayPilot} (propriétaire du vaisseau, son équipe ou son groupe, opérateurs) ;</li>
 *   <li><b>grille du monde</b> : le propriétaire du poste est son poseur ({@link ContainerOwnership#owner}), et la règle celle de
 *       l'accès aux blocs ({@link AccessRules#mayAccess} : poseur, son équipe ou son groupe, opérateurs). Un poste sans poseur (posé
 *       avant la propriété, par commande, ou par un automate sans propriétaire) est public.</li>
 * </ul>
 * <b>Siège passager</b> ({@link ControlSeat#commands} faux) : ouvert à tous, à bord comme sur une grille du monde. Il ne donne ni
 * commandes, ni barre d'outils, ni gâchette : s'y asseoir ne permet rien de plus que se tenir debout à bord, ce que tout joueur peut
 * déjà faire. Son occupant n'est donc jamais levé d'ici.
 *
 * <p>Rien ne change quand la protection est inactive (solo par défaut) ni pour un poste sans propriétaire. Un refus est annoncé par le
 * message de protection habituel et le joueur ne s'assoit pas. Un occupant qui perd ce droit (il quitte l'équipe ou le groupe, le
 * vaisseau change de propriétaire, il était assis avant cette règle, monté de force par un transit, une fusion ou {@code /ride})
 * se lève au tick suivant ({@link #dismountStrangers}, {@link #dismountStranger}) : même descente que la touche Maj (sortie sûre
 * calculée par la monture, comme quand le poste est cassé), donc ni dégât ni objet perdu, avec un message. À bord, s'il n'y a pas
 * de place pour lui dans les bornes du vaisseau ({@link ShipEntity#hasExitAboard} : la descente le mettrait sur le toit ou à côté
 * de la coque, dans le vide en vol), il reste assis, sans aucune commande, avec un rappel ; il se lève de lui-même par Maj.
 * Vérifié par le serveur seul ; thread du serveur.
 */
public final class SeatRights {
	/** Message à l'occupant levé de son poste (argument : nom du propriétaire). */
	public static final String STAND_UP_MESSAGE = "message.spacecraft.seat.crew_only";
	/** Rappel à l'occupant sans droit gardé assis faute de place à bord (argument : nom du propriétaire). */
	public static final String STAY_MESSAGE = "message.spacecraft.seat.crew_only_stay";
	/** Intervalle du rappel (ticks) : le message de la barre d'action reste affiché sans être envoyé à chaque tick. */
	public static final int STAY_NOTICE_TICKS = 40;
	/** Dernier rappel envoyé à chaque occupant gardé assis (tick de jeu). */
	private static final Map<ServerPlayer, Long> STAY_NOTICES = new WeakHashMap<>();

	private SeatRights() {
	}

	/** Le joueur peut-il occuper le siège {@code seat} (case principale) de la grille {@code context} et s'en servir ? */
	public static boolean mayOccupy(Player player, GridContext context, BlockPos seat) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ship.seats().isPassengerSeat(seat) || ShipOwnership.mayPilot(player, ship);
		}
		return mayOccupyWorld(player, context.level(), seat);
	}

	/** Siège occupé {@code session} : le joueur peut-il y rester et s'en servir ? */
	public static boolean mayOccupy(Player player, SeatSession session) {
		return mayOccupy(player, session.context(), session.seat());
	}

	/**
	 * {@link #mayOccupy}, avec le refus de protection habituel dans la barre d'action : « Ce vaisseau appartient à X… » à bord,
	 * « Ce bloc appartient à X… » sur une grille du monde.
	 */
	public static boolean checkOccupy(Player player, GridContext context, BlockPos seat) {
		if (mayOccupy(player, context, seat)) {
			return true;
		}
		player.sendOverlayMessage(deniedMessage(context, seat));
		return false;
	}

	/** Message de refus du poste {@code seat} de la grille {@code context}. */
	public static Component deniedMessage(GridContext context, BlockPos seat) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ShipOwnership.deniedMessage(ship);
		}
		return AccessRules.deniedMessage(context.level().getServer(), worldOwner(context.level(), seat), false);
	}

	/** Le joueur peut-il occuper le siège du monde {@code seat} (monture d'un siège de la grille du monde) ? */
	public static boolean mayOccupyWorld(Player player, Level level, BlockPos seat) {
		return ControlSeat.isPassengerSeat(level.getBlockState(seat)) || AccessRules.mayAccess(player, worldOwner(level, seat));
	}

	/** Propriétaire d'un poste de la grille du monde : son poseur ; null (public) sans poseur ni block entity. */
	private static @Nullable BlockOwner worldOwner(Level level, BlockPos seat) {
		BlockEntity blockEntity = level.getBlockEntity(seat);
		return blockEntity == null ? null : ContainerOwnership.owner(blockEntity);
	}

	/**
	 * Pré-tick serveur du vaisseau, avant toute commande de ce tick : chaque occupant vivant qui n'a plus le droit de piloter
	 * ({@link ShipOwnership#mayPilot}) se lève, si sa descente le laisse à bord ({@link ShipEntity#hasExitAboard}). Sinon il reste
	 * assis, sans aucune commande (s'il est aux commandes, son entrée est remise à zéro à chaque tick, file et gâchette comprises ;
	 * barre et gâchette lui sont refusées ailleurs), avec un rappel toutes les {@value #STAY_NOTICE_TICKS} ticks ; il se lève dès
	 * qu'une place se libère à bord, ou de lui-même par Maj. Renvoie le nombre d'occupants levés. Rien à faire (et rien de lu
	 * au-delà) sans occupant, sans propriétaire ou protection inactive. Pilote distant (REMOTE_CONTROL_DESIGN, lot 2) : il ne se lève
	 * pas ; sans droit (ou drone sans propriétaire, protection active : Q3), sa session finit avant toute commande de ce tick.
	 */
	public static int dismountStrangers(ShipEntity ship) {
		if (ship.seats().remoteId() != -1) {
			RemoteSessions.endIfRightsLost(ship);
		}
		if (ship.seats().isEmpty() || ship.owner() == null) {
			return 0;
		}
		MinecraftServer server = ship.level().getServer();
		if (server == null || !ShipOwnership.protectionActive(server)) {
			return 0;
		}
		long gameTime = ship.level().getGameTime();
		int count = 0;
		// Liste immuable : lever un occupant la remplace, sans toucher celle qu'on parcourt.
		for (Entity passenger : ship.getPassengers()) {
			if (!(passenger instanceof ServerPlayer player) || !player.isAlive() || ShipOwnership.mayPilot(player, ship)) {
				continue;
			}
			BlockPos seat = ship.seats().seatOf(player.getId());
			if (seat != null && ship.seats().isPassengerSeat(seat)) {
				// Siège passager : ouvert à tous.
				continue;
			}
			if (ship.hasExitAboard(player)) {
				STAY_NOTICES.remove(player);
				standUp(player, ShipOwnership.ownerLabel(ship));
				count++;
				continue;
			}
			if (ship.seats().controllerId() == player.getId()) {
				ship.control().setInput(PilotInput.ZERO, gameTime);
			}
			Long last = STAY_NOTICES.get(player);
			if (last == null || gameTime - last >= STAY_NOTICE_TICKS || gameTime < last) {
				STAY_NOTICES.put(player, gameTime);
				player.sendOverlayMessage(Component.translatable(STAY_MESSAGE, ShipOwnership.ownerLabel(ship)));
			}
		}
		return count;
	}

	/**
	 * Tick serveur de la monture d'un siège du monde : son occupant vivant se lève s'il n'a plus le droit d'occuper le poste ; vrai
	 * s'il s'est levé.
	 */
	public static boolean dismountStranger(WorldSeatEntity mount, ServerLevel level) {
		if (!(mount.getFirstPassenger() instanceof ServerPlayer player) || !player.isAlive()) {
			return false;
		}
		if (mayOccupyWorld(player, level, mount.seatPos())) {
			return false;
		}
		BlockOwner owner = worldOwner(level, mount.seatPos());
		standUp(player, AccessRules.ownerLabel(level.getServer(), owner));
		return true;
	}

	/**
	 * Lève le joueur de son poste comme la touche Maj ({@code stopRiding} : la monture calcule la sortie sûre du poste ; à bord, il
	 * reste debout dans le vaisseau) et lui dit pourquoi.
	 */
	private static void standUp(ServerPlayer player, Component owner) {
		player.stopRiding();
		player.sendOverlayMessage(Component.translatable(STAND_UP_MESSAGE, owner));
	}
}
