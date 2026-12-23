package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.network.payload.PilotInputPayload;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * P8, lot E (critère E1) : file des entrées numérotées du pilote ({@link ShipControlState#offer}, {@link ShipControlState#consume})
 * : ordre, doublons, rattrapage, délai, débit, drapeaux cumulés, accusé par tick, changement de pilote, renvoi du modèle de vol.
 */
class InputQueueTest {
	private static final int PILOT = 42;

	private static PilotInput forward(float amount) {
		return new PilotInput(0, 0, amount, 0, 0, 0);
	}

	@Test
	void consumesInSequenceOrderOnePerTick() {
		ShipControlState control = new ShipControlState();
		long tick = 100;
		assertTrue(control.offer(PILOT, 3, forward(0.3F), 0, tick));
		assertTrue(control.offer(PILOT, 1, forward(0.1F), 0, tick));
		assertTrue(control.offer(PILOT, 2, forward(0.2F), 0, tick));
		assertEquals(3, control.pendingInputs());
		for (int seq = 1; seq <= 3; seq++) {
			tick++;
			ShipControlState.Consumed consumed = control.consume(tick);
			assertNotNull(consumed);
			assertEquals(seq, consumed.seq());
			assertEquals(seq / 10.0F, control.inputAt(tick).forward(), 1e-6F);
			assertEquals(seq, control.ackAt(tick));
			assertEquals(seq - 1 == 0 ? ShipControlState.NO_ACK : seq - 1, control.ackAt(tick - 1), "accusé du tick précédent");
		}
		// File vide : la dernière entrée reste en vigueur, l'accusé ne change pas.
		assertNull(control.consume(tick + 1));
		assertEquals(3, control.ackAt(tick + 1));
		assertEquals(0.3F, control.inputAt(tick + 1).forward(), 1e-6F);
	}

	@Test
	void duplicatesAndConsumedNumbersAreRefused() {
		ShipControlState control = new ShipControlState();
		assertTrue(control.offer(PILOT, 5, forward(1), 0, 10));
		assertFalse(control.offer(PILOT, 5, forward(1), 0, 10), "doublon en file");
		control.consume(11);
		assertFalse(control.offer(PILOT, 5, forward(1), 0, 11), "déjà consommée");
		assertFalse(control.offer(PILOT, 4, forward(1), 0, 11), "plus ancienne que la dernière consommée");
		assertFalse(control.offer(PILOT, 0, forward(1), 0, 11), "non numérotée");
		assertTrue(control.offer(PILOT, 6, forward(1), 0, 11));
	}

	@Test
	void catchUpDropsTheOldestAndKeepsTheirToggles() {
		ShipControlState control = new ShipControlState();
		int toggle = PilotInputPayload.FLAG_TOGGLE_DAMPENERS;
		// 6 en attente (deux ticks de réception : au plus 4 par tick).
		control.offer(PILOT, 1, forward(0.1F), toggle, 10);
		control.offer(PILOT, 2, forward(0.2F), 0, 10);
		control.offer(PILOT, 3, forward(0.3F), 0, 10);
		control.offer(PILOT, 4, forward(0.4F), 0, 10);
		control.offer(PILOT, 5, forward(0.5F), 0, 11);
		control.offer(PILOT, 6, forward(0.6F), 0, 11);
		ShipControlState.Consumed consumed = control.consume(11);
		assertNotNull(consumed);
		assertEquals(2, consumed.dropped(), "au-delà de 4 en attente, les plus anciennes sont jetées");
		assertEquals(3, consumed.seq());
		assertEquals(toggle, consumed.flags(), "la bascule d'une entrée jetée est appliquée");
		assertEquals(3, control.pendingInputs());

		// Deux bascules jetées s'annulent.
		ShipControlState other = new ShipControlState();
		other.offer(PILOT, 1, forward(0), toggle, 10);
		other.offer(PILOT, 2, forward(0), toggle, 10);
		other.offer(PILOT, 3, forward(0), 0, 10);
		other.offer(PILOT, 4, forward(0), 0, 10);
		other.offer(PILOT, 5, forward(0), 0, 11);
		other.offer(PILOT, 6, forward(0), 0, 11);
		assertEquals(0, other.consume(11).flags());
	}

	@Test
	void heldFireFlagIsNotToggledByDroppedInputs() {
		// FLAG_FIRE (P9, lot S) est tenu, pas une bascule : deux entrées jetées qui le portent ne l'annulent pas, et une entrée
		// jetée qui le portait ne le transmet pas à l'entrée en vigueur qui ne le porte plus.
		int fire = PilotInputPayload.FLAG_FIRE;
		int toggle = PilotInputPayload.FLAG_TOGGLE_LOCK;
		ShipControlState held = new ShipControlState();
		held.offer(PILOT, 1, forward(0), fire | toggle, 10);
		held.offer(PILOT, 2, forward(0), fire, 10);
		held.offer(PILOT, 3, forward(0), fire, 10);
		held.offer(PILOT, 4, forward(0), fire, 10);
		held.offer(PILOT, 5, forward(0), fire, 11);
		held.offer(PILOT, 6, forward(0), fire, 11);
		ShipControlState.Consumed consumed = held.consume(11);
		assertEquals(2, consumed.dropped());
		assertEquals(fire | toggle, consumed.flags(), "tir tenu gardé, bascule de l'entrée jetée reportée");

		ShipControlState released = new ShipControlState();
		released.offer(PILOT, 1, forward(0), fire, 10);
		released.offer(PILOT, 2, forward(0), fire, 10);
		released.offer(PILOT, 3, forward(0), 0, 10);
		released.offer(PILOT, 4, forward(0), 0, 10);
		released.offer(PILOT, 5, forward(0), 0, 11);
		released.offer(PILOT, 6, forward(0), 0, 11);
		assertEquals(0, released.consume(11).flags(), "tir relâché à l'entrée en vigueur");

		// Débordement de la file à l'insertion : même règle.
		ShipControlState capped = new ShipControlState();
		long tick = 10;
		for (int seq = 1; seq <= 8; seq++) {
			if (seq % 4 == 1) {
				tick++;
			}
			capped.offer(PILOT, seq, forward(0), fire, tick);
		}
		assertEquals(fire, capped.consume(tick + 1).flags());
	}

	@Test
	void queueIsCappedAtSix() {
		ShipControlState control = new ShipControlState();
		int toggle = PilotInputPayload.FLAG_TOGGLE_DAMPENERS;
		long tick = 10;
		for (int seq = 1; seq <= 8; seq++) {
			if (seq % 4 == 1) {
				tick++;
			}
			control.offer(PILOT, seq, forward(seq / 10.0F), seq == 1 ? toggle : 0, tick);
		}
		assertEquals(ShipControlState.MAX_QUEUED_INPUTS, control.pendingInputs());
		// 1 et 2 jetées à l'insertion (bascule de 1 reportée), puis 3 et 4 par le rattrapage : 5 consommée.
		ShipControlState.Consumed consumed = control.consume(tick + 1);
		assertEquals(5, consumed.seq());
		assertEquals(toggle, consumed.flags());
	}

	@Test
	void atMostFourInputsPerTick() {
		ShipControlState control = new ShipControlState();
		for (int seq = 1; seq <= 4; seq++) {
			assertTrue(control.offer(PILOT, seq, forward(1), 0, 20));
		}
		assertFalse(control.offer(PILOT, 5, forward(1), 0, 20), "cinquième entrée du même tick");
		assertTrue(control.offer(PILOT, 5, forward(1), 0, 21), "tick suivant");
	}

	@Test
	void lastInputTimesOut() {
		ShipControlState control = new ShipControlState();
		control.offer(PILOT, 1, forward(1), 0, 50);
		control.consume(51);
		assertEquals(1.0F, control.inputAt(51 + ShipControlState.INPUT_TIMEOUT_TICKS).forward());
		assertTrue(control.inputAt(52 + ShipControlState.INPUT_TIMEOUT_TICKS).isZero(), "entrée périmée");
		assertEquals(1, control.ackAt(80), "l'accusé reste celui de la dernière entrée consommée");
	}

	@Test
	void anotherPilotStartsAfresh() {
		ShipControlState control = new ShipControlState();
		control.offer(PILOT, 500, forward(1), 0, 10);
		control.consume(11);
		assertFalse(control.offer(PILOT, 1, forward(1), 0, 12));
		assertTrue(control.offer(PILOT + 1, 1, forward(0.5F), 0, 12), "autre pilote : numérotation à lui");
		assertEquals(ShipControlState.NO_ACK, control.ackAt(12));
		assertEquals(1, control.consume(13).seq());
	}

	@Test
	void imposedInputClearsTheQueue() {
		ShipControlState control = new ShipControlState();
		control.offer(PILOT, 1, forward(1), 0, 10);
		control.offer(PILOT, 2, forward(1), 0, 10);
		// Pilote sorti du poste : entrée nulle imposée, les entrées en attente ne doivent pas suivre.
		control.setInput(PilotInput.ZERO, 10);
		assertEquals(0, control.pendingInputs());
		assertNull(control.consume(11));
		assertTrue(control.inputAt(11).isZero());
	}

	@Test
	void numberedPilotExpires() {
		ShipControlState control = new ShipControlState();
		assertEquals(-1, control.numberedPilot(0));
		control.offer(PILOT, 1, forward(1), 0, 100);
		assertEquals(PILOT, control.numberedPilot(100 + ShipControlState.NUMBERED_PILOT_TIMEOUT_TICKS));
		assertEquals(-1, control.numberedPilot(101 + ShipControlState.NUMBERED_PILOT_TIMEOUT_TICKS));
	}

	@Test
	void flightModelResentOnNotableChangeOrInterval() {
		ShipControlState control = new ShipControlState();
		FlightModel model = model(100_000.0, FlightModel.ACTIVE);
		assertTrue(control.shouldSendFlightModel(model, 0), "premier envoi");
		control.flightModelSent(model, 0);
		assertFalse(control.shouldSendFlightModel(model(100_500.0, FlightModel.ACTIVE), 1), "0,5 % de poussée");
		assertTrue(control.shouldSendFlightModel(model(102_000.0, FlightModel.ACTIVE), 1), "2 % de poussée");
		assertTrue(control.shouldSendFlightModel(model(100_000.0, FlightModel.ACTIVE | FlightModel.DAMPENERS), 1), "drapeaux");
		assertFalse(control.shouldSendFlightModel(model, ShipControlState.FLIGHT_MODEL_INTERVAL_TICKS - 1));
		assertTrue(control.shouldSendFlightModel(model, ShipControlState.FLIGHT_MODEL_INTERVAL_TICKS), "au moins tous les 10 ticks");
	}

	private static FlightModel model(double thrust, int flags) {
		double[] maxThrust = {thrust, thrust, thrust, thrust, thrust, thrust};
		return new FlightModel(maxThrust, 1000.0, 5000.0, new Matrix3d().scaling(100.0), new Vector3d(1, 2, 3), ShapeOrientation.NORTH_UP,
			flags);
	}
}
