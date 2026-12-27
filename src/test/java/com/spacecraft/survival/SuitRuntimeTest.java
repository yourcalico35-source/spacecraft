package com.spacecraft.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Comptabilité exacte de la combinaison (P5_DESIGN §5) : respiration, jetpack, recharges bornées, bascules par
 * séquence et limites de débit, instantané quantifié et règles de synchronisation.
 */
class SuitRuntimeTest {
	@Test
	void breathingEmptiesAFullTankInTenMinutes() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		for (int tick = 0; tick < 6000; tick++) {
			runtime.drawOxygen(SuitSettings.breathPerTick);
		}
		assertEquals(50.0, runtime.oxygen(), 1.0e-6, "la moitié après 5 min");
		for (int tick = 0; tick < 7000; tick++) {
			runtime.drawOxygen(SuitSettings.breathPerTick);
		}
		assertEquals(0.0, runtime.oxygen(), 0.0, "jamais sous 0");
	}

	@Test
	void jetpackBurnsHydrogenAndEnergyByThrottle() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		for (int tick = 0; tick < 100; tick++) {
			runtime.burnJetpack(1.0);
		}
		assertEquals(100.0 - 4.0, runtime.hydrogen(), 1.0e-9, "0,04 L par tick à pleine poussée");
		assertEquals(1.0 - 100.0 / 12_000.0, runtime.energy(), 1.0e-12);
		runtime.burnJetpack(5.0);
		assertEquals(100.0 - 4.0 - 3 * 0.04, runtime.hydrogen(), 1.0e-9, "poussée bornée à 3");
		// Maintien en 1 g (0,667) : environ 3 min 07 sur un plein.
		double hoverTicks = SuitSettings.hydrogenCapacity / (0.08 / 0.12 * SuitSettings.jetpackHydrogenPerTick);
		assertEquals(3750.0, hoverTicks, 1.0e-6);
	}

	/** Audit de la 0.3.0, fiche 50 : la poussée observée au-delà de la poussée annoncée est payée, jamais celle d'un client honnête. */
	@Test
	void observedThrustIsPaidOnlyBeyondTheTolerance() {
		SuitRuntime honest = new SuitRuntime(SuitState.full());
		for (int tick = 0; tick < 1000; tick++) {
			// Trois paquets groupés puis deux ticks vides : l'annonce est payée à chaque tick du serveur.
			for (int i = 0; tick % 3 == 0 && i < 3; i++) {
				honest.oweThrust(0.97);
			}
			honest.burnJetpack(1.0);
			honest.settleThrust(1.0);
		}
		assertEquals(100.0 - 40.0, honest.hydrogen(), 1.0e-9, "client honnête : rien de plus que son annonce");

		SuitRuntime silent = new SuitRuntime(SuitState.full());
		for (int tick = 0; tick < 1000; tick++) {
			silent.oweThrust(1.0);
			silent.settleThrust(0.0);
		}
		assertEquals(100.0 - 40.0, silent.hydrogen(), SuitSettings.driftThrustTolerance * SuitSettings.jetpackHydrogenPerTick + 1.0e-9,
			"poussée tue : payée quand même");
	}

	@Test
	void thrustOnAnEmptyTankIsOwedUntilTheNextRefill() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		runtime.setHydrogen(0.0);
		for (int tick = 0; tick < 100; tick++) {
			runtime.oweThrust(1.0);
			runtime.settleThrust(0.0);
		}
		assertEquals(SuitSettings.driftThrustDebt, runtime.thrustOwed(), 1.0e-9, "dette bornée");
		runtime.setHydrogen(10.0);
		runtime.settleThrust(0.0);
		assertEquals(10.0 - SuitSettings.driftThrustDebt * SuitSettings.jetpackHydrogenPerTick, runtime.hydrogen(), 1.0e-9);
		assertEquals(0.0, runtime.thrustOwed(), 1.0e-9);
	}

	@Test
	void chargesAreBoundedAndReportWhatWasAccepted() {
		SuitRuntime runtime = new SuitRuntime(new SuitState(0.9F, 95.0F, 40.0F, (byte) 0, (byte) 0, 0));
		assertEquals(0.1, runtime.chargeEnergy(0.5), 1.0e-6);
		assertEquals(5.0, runtime.chargeOxygen(20.0), 1.0e-6);
		assertEquals(20.0, runtime.chargeHydrogen(20.0), 1.0e-6);
		assertEquals(0.0, runtime.chargeOxygen(-3.0), 0.0, "une recharge négative n'enlève rien");
		assertEquals(1.0, runtime.energy(), 1.0e-6);
		assertTrue(runtime.tryConsumeEnergy(0.25));
		assertFalse(runtime.tryConsumeEnergy(0.9), "pas d'énergie partielle pour un outil");
		assertEquals(0.75, runtime.energy(), 1.0e-6);
	}

	@Test
	void flipsApplyOncePerSequenceAndAreRateLimited() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		assertEquals(SuitState.HELMET_CLOSED, runtime.applyFlips(1, SuitState.HELMET_CLOSED, 100));
		assertTrue(runtime.has(SuitState.HELMET_CLOSED));
		assertEquals(0, runtime.applyFlips(1, SuitState.HELMET_CLOSED, 100), "réémission : sans effet");
		assertTrue(runtime.has(SuitState.HELMET_CLOSED));
		assertEquals(0, runtime.applyFlips(0, SuitState.JETPACK_ON, 100), "séquence ancienne ignorée");
		assertEquals(1, runtime.lastSeq());
		for (int seq = 2; seq <= 10; seq++) {
			runtime.applyFlips(seq, SuitState.JETPACK_ON, 101);
		}
		// 10 bascules dans la fenêtre : la onzième est acquittée sans effet.
		boolean jetpack = runtime.has(SuitState.JETPACK_ON);
		assertEquals(0, runtime.applyFlips(11, SuitState.JETPACK_ON, 102));
		assertEquals(jetpack, runtime.has(SuitState.JETPACK_ON));
		assertEquals(11, runtime.lastSeq(), "acquittée malgré tout : le client se recale");
		assertEquals(SuitState.JETPACK_ON, runtime.applyFlips(12, SuitState.JETPACK_ON, 125), "nouvelle seconde");
	}

	@Test
	void toggleSoundsAreRateLimited() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		for (int i = 0; i < SuitRuntime.MAX_TOGGLE_SOUNDS_PER_SECOND; i++) {
			assertTrue(runtime.allowToggleSound(200 + i), "son " + i + " permis");
		}
		assertFalse(runtime.allowToggleSound(205), "au-delà du plafond dans la même seconde");
		assertTrue(runtime.allowToggleSound(220), "nouvelle seconde");
	}

	@Test
	void packetsArePerTickLimited() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		for (int i = 0; i < SuitRuntime.MAX_PACKETS_PER_TICK; i++) {
			assertTrue(runtime.acceptPacket(7));
		}
		assertFalse(runtime.acceptPacket(7));
		assertTrue(runtime.acceptPacket(8));
	}

	@Test
	void snapshotIsQuantizedAndCarriesTheAcknowledgedSequence() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		runtime.drawOxygen(0.0123);
		runtime.burnJetpack(1.0);
		runtime.applyFlips(4, SuitState.DAMPENERS_ON, 0);
		SuitState snapshot = runtime.snapshot();
		assertEquals(100.0F, snapshot.oxygen(), "0,1 L près");
		assertEquals(100.0F, snapshot.hydrogen(), "0,04 L arrondi à 0,1 L");
		assertEquals(1.0F, snapshot.energy(), "1/1000 près");
		assertEquals(4, snapshot.ackSeq());
		assertFalse(snapshot.has(SuitState.DAMPENERS_ON));
	}

	@Test
	void syncIsRateLimitedExceptOnStateChangesAndThresholds() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		runtime.synced(runtime.snapshot(), 0);
		runtime.drawOxygen(1.0);
		assertFalse(runtime.syncDue(runtime.snapshot(), 5), "jauge seule : au plus tous les 10 ticks");
		assertTrue(runtime.syncDue(runtime.snapshot(), 10));
		runtime.synced(runtime.snapshot(), 10);
		runtime.set(SuitState.HELMET_CLOSED, true);
		assertTrue(runtime.syncDue(runtime.snapshot(), 11), "bascule : tout de suite");
		runtime.synced(runtime.snapshot(), 11);
		runtime.setOxygen(25.05);
		runtime.synced(runtime.snapshot(), 12);
		runtime.setOxygen(24.9);
		assertTrue(runtime.syncDue(runtime.snapshot(), 13), "franchissement de 25 % : tout de suite");
		runtime.synced(runtime.snapshot(), 13);
		assertFalse(runtime.syncDue(runtime.snapshot(), 30), "instantané identique : rien à écrire");
	}

	@Test
	void announcedThrottleExpires() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		runtime.announceThrottle(9.0F, 50);
		assertEquals(3.0F, runtime.announcedThrottle(50), "bornée à 3");
		assertEquals(3.0F, runtime.announcedThrottle(55));
		assertEquals(0.0F, runtime.announcedThrottle(56), "valable 5 ticks");
	}

	@Test
	void starvedWhenJetpackOnWithoutFuel() {
		SuitRuntime runtime = new SuitRuntime(SuitState.full());
		runtime.set(SuitState.JETPACK_ON, true);
		assertFalse(runtime.jetpackStarved());
		runtime.setHydrogen(0.0);
		assertTrue(runtime.jetpackStarved());
		runtime.set(SuitState.JETPACK_ON, false);
		assertFalse(runtime.jetpackStarved());
	}
}
