package com.spacecraft.client.ship;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Siège de commande occupé par le joueur local (client), à bord d'un vaisseau ({@link PilotView}) ou sur une grille du monde
 * (monture {@link WorldSeatEntity}). Sert à la barre d'outils, au terminal ouvert assis et aux HUD : seul le pilotage reste
 * propre aux vaisseaux.
 */
public final class ClientSeat {
	/** Siège occupé : identifiant de la monture (vaisseau ou monture du siège du monde) et position du siège dans sa grille. */
	public record Seat(int vehicleId, BlockPos pos, @Nullable ShipEntity ship) {
	}

	private ClientSeat() {
	}

	/** Siège occupé par le joueur local, ou null. */
	public static @Nullable Seat current() {
		LocalPlayer player = Minecraft.getInstance().player;
		if (player == null) {
			return null;
		}
		ShipEntity ship = PilotView.pilotedShip();
		if (ship != null) {
			BlockPos seat = ship.seats().seatOf(player.getId());
			return seat == null ? null : new Seat(ship.getId(), seat, ship);
		}
		WorldSeatEntity mount = worldSeat();
		return mount == null ? null : new Seat(mount.getId(), mount.seatPos(), null);
	}

	/**
	 * Poste dont le joueur local tient la barre d'outils (REMOTE_CONTROL_DESIGN, lot 4) : pendant une session distante, la commande
	 * à distance du drone (identifiant du drone, position locale de la commande ; vaisseau null tant qu'il n'est pas reçu), même si
	 * le corps est assis ailleurs ; sinon le siège occupé ({@link #current()}, qui reste le siège seul).
	 */
	public static @Nullable Seat commanded() {
		if (ClientRemoteView.hasSession()) {
			return new Seat(ClientRemoteView.droneId(), ClientRemoteView.remotePos(), ClientRemoteView.drone());
		}
		return current();
	}

	/** Le joueur local est assis à un siège (vaisseau ou grille du monde), passager compris. */
	public static boolean isSeated() {
		return PilotView.isPiloting() || worldSeat() != null;
	}

	/**
	 * Le joueur local est assis à un siège qui donne des commandes (barre d'outils, menu de construction, caméras), à bord ou sur une
	 * grille du monde. Faux au siège passager ({@link ControlSeat#commands}).
	 */
	public static boolean isAtControls() {
		Seat seat = current();
		return seat != null && !isPassengerSeat(seat);
	}

	/** Le siège occupé {@code seat} est-il un siège passager ? */
	private static boolean isPassengerSeat(Seat seat) {
		if (seat.ship() != null) {
			return seat.ship().seats().isPassengerSeat(seat.pos());
		}
		ClientLevel level = Minecraft.getInstance().level;
		return level != null && ControlSeat.isPassengerSeat(level.getBlockState(seat.pos()));
	}

	/** Monture du siège de la grille du monde où le joueur local est assis, ou null. */
	public static @Nullable WorldSeatEntity worldSeat() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player != null && player.getVehicle() instanceof WorldSeatEntity mount && !mount.isRemoved() ? mount : null;
	}
}
