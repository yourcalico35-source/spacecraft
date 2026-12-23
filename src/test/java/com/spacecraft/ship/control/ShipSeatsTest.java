package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/** Occupation des postes : poste quitté retenu le temps de la sortie seulement (fuite de la revue P2b/P2c), tick d'arrivée ; sièges passagers. */
class ShipSeatsTest {
	private static final BlockPos SEAT = new BlockPos(1, 2, 3);
	private static final BlockPos OTHER = new BlockPos(4, 2, 3);
	private static final BlockPos PASSENGER = new BlockPos(1, 2, 7);
	private static final BlockPos SECOND_PASSENGER = new BlockPos(4, 2, 7);

	private static ShipSeats seats() {
		ShipSeats seats = new ShipSeats();
		seats.addCockpit(SEAT);
		seats.addCockpit(OTHER);
		return seats;
	}

	@Test
	void serverRemembersTheSeatOnlyUntilItIsRead() {
		ShipSeats seats = seats();
		seats.assign(7, SEAT, 100L);
		assertEquals(SEAT, seats.release(7, true));
		assertEquals(SEAT, seats.takeLastSeat(7), "position de sortie calculée avec le poste quitté");
		assertNull(seats.takeLastSeat(7), "lu une seule fois");
	}

	@Test
	void unreadExitSeatsAreForgotten() {
		ShipSeats seats = seats();
		seats.assign(7, SEAT, 100L);
		seats.assign(8, OTHER, 100L);
		// Passagers retirés sans calcul de sortie (morts, changés de dimension) : rien n'est lu.
		seats.release(7, true);
		seats.release(8, true);
		seats.forgetLastSeats();
		assertNull(seats.takeLastSeat(7));
		assertNull(seats.takeLastSeat(8));
	}

	@Test
	void aSeatChangeDoesNotRememberTheOldSeat() {
		ShipSeats seats = seats();
		seats.replaceOccupation(new int[] {7}, new long[] {SEAT.asLong()});
		assertEquals(SEAT, seats.release(7, false));
		assertNull(seats.takeLastSeat(7), "changement de siège, sans descente : rien à retenir");
		assertTrue(seats.isEmpty());
	}

	@Test
	void seatedSinceFollowsTheCurrentSeat() {
		ShipSeats seats = seats();
		assertEquals(Long.MIN_VALUE, seats.seatedSince(7));
		seats.assign(7, SEAT, 100L);
		assertEquals(100L, seats.seatedSince(7));
		seats.release(7, false);
		seats.assign(7, OTHER, 140L);
		assertEquals(140L, seats.seatedSince(7), "changement de poste : nouveau départ du délai");
		seats.release(7, true);
		assertEquals(Long.MIN_VALUE, seats.seatedSince(7));
	}

	// --- Sièges passagers ------------------------------------------------------------------------

	private static ShipSeats withPassengerSeats() {
		ShipSeats seats = seats();
		seats.addPassengerSeat(PASSENGER);
		seats.addPassengerSeat(SECOND_PASSENGER);
		return seats;
	}

	@Test
	void aPassengerNeverTakesTheControls() {
		ShipSeats seats = withPassengerSeats();
		seats.assign(7, PASSENGER, 100L);
		assertEquals(-1, seats.controllerId(), "seul à bord, premier assis : toujours pas aux commandes");
		seats.assign(8, SEAT, 110L);
		seats.assign(9, SECOND_PASSENGER, 120L);
		assertEquals(8, seats.controllerId(), "le pilote commande, assis entre deux passagers");
		assertEquals(PASSENGER, seats.seatOf(7));
		assertEquals(SECOND_PASSENGER, seats.seatOf(9));
		seats.release(8, true);
		assertEquals(-1, seats.controllerId(), "pilote parti : les passagers ne prennent pas sa place");
		assertEquals(2, seats.occupantIds().length, "les passagers restent assis");
	}

	@Test
	void aPassengerWhoMovesToACockpitTakesTheControls() {
		ShipSeats seats = withPassengerSeats();
		seats.assign(7, PASSENGER, 100L);
		seats.release(7, false);
		seats.assign(7, SEAT, 140L);
		assertEquals(7, seats.controllerId());
		seats.release(7, false);
		seats.assign(7, PASSENGER, 180L);
		assertEquals(-1, seats.controllerId(), "de retour au siège passager : plus de commandes");
	}

	@Test
	void passengersOccupyTheShipWithoutCommandingIt() {
		ShipSeats seats = withPassengerSeats();
		assertFalse(seats.isOccupied());
		seats.assign(7, PASSENGER, 100L);
		assertTrue(seats.isOccupied(), "vaisseau occupé");
		assertFalse(seats.hasCommander(), "sans commandant");
		assertEquals(-1, seats.commanderId());
		seats.setRemote(20, OTHER);
		assertEquals(20, seats.commanderId(), "commandé à distance, passager à bord");
	}

	@Test
	void passengerSeatsAreNotControls() {
		ShipSeats seats = new ShipSeats();
		seats.addPassengerSeat(PASSENGER);
		assertFalse(seats.hasControls(), "sièges passagers seuls : vaisseau non pilotable");
		assertEquals(0, seats.cockpitCount());
		assertNull(seats.firstCockpit());
		assertNull(seats.firstFreeCockpit());
		assertFalse(seats.isCockpit(PASSENGER));
		assertTrue(seats.isPassengerSeat(PASSENGER));
		assertTrue(seats.isSeat(PASSENGER));
		assertEquals(PASSENGER, seats.firstFreePassengerSeat());
		seats.assign(7, PASSENGER, 100L);
		assertFalse(seats.isFree(PASSENGER), "un seul occupant");
		assertNull(seats.firstFreePassengerSeat());
	}

	@Test
	void aSeatReplacedInPlaceChangesItsKind() {
		ShipSeats seats = withPassengerSeats();
		seats.addPassengerSeat(SEAT);
		assertFalse(seats.isCockpit(SEAT));
		assertTrue(seats.isPassengerSeat(SEAT));
		seats.addCockpit(SEAT);
		assertTrue(seats.isCockpit(SEAT));
		assertFalse(seats.isPassengerSeat(SEAT));
	}

	@Test
	void theClientTableKeepsThePassengersApart() {
		// Client : les types de sièges viennent des blocs, l'occupation du serveur.
		ShipSeats seats = withPassengerSeats();
		seats.replaceOccupation(new int[] {7, 8}, new long[] {PASSENGER.asLong(), SEAT.asLong()});
		assertEquals(8, seats.controllerId());
		assertEquals(PASSENGER, seats.seatOf(7));
	}

	@Test
	void nobodyPilotsFromASeatOfUnknownKind() {
		// Client : la table d'occupation peut arriver avant les blocs du vaisseau.
		ShipSeats seats = new ShipSeats();
		seats.replaceOccupation(new int[] {7, 8}, new long[] {PASSENGER.asLong(), SEAT.asLong()});
		assertEquals(-1, seats.controllerId());
		seats.addPassengerSeat(PASSENGER);
		assertEquals(-1, seats.controllerId());
		seats.addCockpit(SEAT);
		assertEquals(8, seats.controllerId());
	}
}
