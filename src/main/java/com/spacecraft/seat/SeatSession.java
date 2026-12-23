package com.spacecraft.seat;

import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridKey;
import com.spacecraft.remote.RemoteSession;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Siège de commande occupé par un joueur (serveur), à bord d'un vaisseau ou sur une grille du monde : la monture
 * ({@code vehicle} : le vaisseau, ou la {@link WorldSeatEntity} du siège), la position du siège dans sa grille (locale au
 * vaisseau, ou du monde), le contexte de cette grille et la block entity du siège (barre d'outils). Point d'entrée commun de la
 * barre d'outils, du terminal ouvert assis et de l'équipement : le même code sert aux deux cas.
 *
 * <p>{@code remote} : poste commandé à distance (la commande à distance d'un drone, REMOTE_CONTROL_DESIGN, lot 2), le corps du
 * joueur étant ailleurs. Le terminal ouvert depuis un tel poste n'ouvre aucun inventaire (revue du lot 2, B-1).
 */
public record SeatSession(Entity vehicle, BlockPos seat, GridContext context, CockpitBlockEntity cockpit, boolean remote) {
	public SeatSession {
		seat = seat.immutable();
	}

	/** Siège où le corps du joueur est assis. */
	public SeatSession(Entity vehicle, BlockPos seat, GridContext context, CockpitBlockEntity cockpit) {
		this(vehicle, seat, context, cockpit, false);
	}

	/** Vaisseau du siège, ou null pour un siège de la grille du monde. */
	public @Nullable ShipEntity ship() {
		return vehicle instanceof ShipEntity ship ? ship : null;
	}

	public boolean onShip() {
		return vehicle instanceof ShipEntity;
	}

	/** Grille du siège : le vaisseau, ou la grille statique ancrée au siège. */
	public GridKey gridKey() {
		return vehicle instanceof ShipEntity ship ? new GridKey.Ship(ship.getUUID()) : new GridKey.World(context.level().dimension(), seat);
	}

	/**
	 * Siège occupé par le joueur (vivant ou non : l'appelant vérifie), ou null s'il n'est assis à aucun siège valide. Pendant une
	 * session distante (REMOTE_CONTROL_DESIGN, lot 2), c'est la commande à distance du drone ({@code vehicle} : le drone) : la barre
	 * d'outils, la gâchette et le terminal du joueur sont ceux du drone, même si son corps est assis ailleurs.
	 */
	public static @Nullable SeatSession of(ServerPlayer player) {
		SeatSession remote = RemoteSessions.seatSession(player);
		if (remote != null) {
			return remote;
		}
		Entity vehicle = player.getVehicle();
		if (vehicle == null || vehicle.isRemoved()) {
			return null;
		}
		if (vehicle instanceof ShipEntity ship) {
			BlockPos seat = ship.seats().seatOf(player.getId());
			ShipBlockEntityHost host = seat == null ? null : ship.blockEntityHost();
			if (host == null || !(host.get(seat) instanceof CockpitBlockEntity cockpit)) {
				return null;
			}
			return new SeatSession(ship, seat, host.context(), cockpit);
		}
		if (vehicle instanceof WorldSeatEntity mount && player.level() instanceof ServerLevel level) {
			BlockPos seat = mount.seatPos();
			if (!WorldSeats.isSeatValid(level, seat) || !(level.getBlockEntity(seat) instanceof CockpitBlockEntity cockpit)) {
				return null;
			}
			return new SeatSession(mount, seat, StaticGridManager.get(level).contextAt(seat), cockpit);
		}
		return null;
	}

	/**
	 * Monture commandée par le joueur : le drone pendant une session distante (REMOTE_CONTROL_DESIGN, lot 2), sinon sa monture
	 * ({@link ServerPlayer#getVehicle}), ou null.
	 */
	public static @Nullable Entity commandedVehicle(ServerPlayer player) {
		ShipEntity drone = RemoteSessions.droneOf(player);
		return drone != null ? drone : player.getVehicle();
	}

	/**
	 * Le joueur occupe-t-il le siège {@code seat} de sa monture (position locale au vaisseau, ou du monde) ? Pendant une session
	 * distante : la commande à distance du drone, et elle seule.
	 */
	public static boolean isSeatedAt(ServerPlayer player, BlockPos seat) {
		RemoteSession session = RemoteSessions.sessionOf(player);
		if (session != null) {
			return session.remotePos().equals(seat);
		}
		Entity vehicle = player.getVehicle();
		if (vehicle instanceof ShipEntity ship) {
			return ship.seats().occupant(seat) == player.getId();
		}
		return vehicle instanceof WorldSeatEntity mount && mount.seatPos().equals(seat);
	}
}
