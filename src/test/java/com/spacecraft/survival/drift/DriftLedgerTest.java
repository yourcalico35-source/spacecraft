package com.spacecraft.survival.drift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.jetpack.JetpackMotion;
import java.util.Random;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Livre de l'élan en apesanteur (P5_DESIGN §15, R2) : seul un gain de vitesse sans cause compte ; dérive, freinage, jetpack et vitesses
 * envoyées par le serveur s'expliquent exactement, dans l'ordre où le client les applique.
 */
class DriftLedgerTest {
	/** Poussée sans repère de vaisseau, comme {@code DriftGuard} : vitesse maximale dans le sens où elle s'exerce. */
	private static final DriftLedger.Thrust JETPACK = (from, to) -> {
		Vec3 delta = to.subtract(from);
		return delta.length() < 1.0E-9 || to.dot(delta) / delta.length() <= SuitSettings.jetpackMaxSpeed + 0.05;
	};

	private static DriftLedger at(Vec3 velocity) {
		DriftLedger ledger = new DriftLedger();
		ledger.follow(velocity);
		return ledger;
	}

	/** Pèse et accepte : le gain inexpliqué. */
	private static double sample(DriftLedger ledger, Vec3 move, DriftLedger.@Nullable Thrust thrust) {
		return sample(ledger, move, thrust, 0.0);
	}

	private static double sample(DriftLedger ledger, Vec3 move, DriftLedger.@Nullable Thrust thrust, double cap) {
		double left = ledger.weigh(move, Vec3.ZERO, thrust, cap);
		ledger.accept(move);
		return left;
	}

	@Test
	void driftingBrakingAndHittingCostNothing() {
		DriftLedger ledger = at(new Vec3(5.0, -2.0, 0.3));
		for (int i = 0; i < 1000; i++) {
			assertEquals(0.0, sample(ledger, new Vec3(5.0, -2.0, 0.3), null), "une dérive rapide se garde sans fin");
		}
		assertEquals(0.0, sample(ledger, new Vec3(5.0, 0.0, 0.3), null), "arrêt sur un sol, glissade le long");
		assertEquals(0.0, sample(ledger, new Vec3(1.0, 0.0, 0.0), null), "freinage");
		assertEquals(0.0, sample(ledger, Vec3.ZERO, null), "arrêt");
		assertTrue(sample(ledger, new Vec3(0.3, 0.0, 0.0), null) > 0.29, "repartir demande une cause");
	}

	@Test
	void speedOutOfNothingIsUnexplained() {
		DriftLedger ledger = at(new Vec3(1.0, 0.0, 0.0));
		assertEquals(0.05, ledger.weigh(new Vec3(1.05, 0.0, 0.0), Vec3.ZERO, null, 0.0), 1.0E-3, "accélérer");
		assertEquals(0.5, ledger.weigh(new Vec3(-0.5, 0.0, 0.0), Vec3.ZERO, null, 0.0), 1.0E-3, "faire demi-tour");
		assertEquals(0.2, ledger.weigh(new Vec3(0.9, 0.2, 0.0), Vec3.ZERO, null, 0.0), 1.0E-3, "tourner");
	}

	@Test
	void everyHonestJetpackStepIsExplained() {
		Random random = new Random(50);
		JetpackMotion.Settings settings = SuitSettings.jetpack();
		DriftLedger ledger = new DriftLedger();
		// Élan hérité d'un vaisseau, puis commandes au hasard, amortisseurs ou non, regard qui tourne, chocs contre des murs.
		Vec3 velocity = new Vec3(4.0, 1.0, -2.0);
		ledger.follow(velocity);
		for (int i = 0; i < 20_000; i++) {
			JetpackMotion.Command command = new JetpackMotion.Command(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1,
				random.nextInt(4) != 0);
			JetpackMotion.Result result = JetpackMotion.step(velocity, Vec3.ZERO, command, random.nextFloat() * 360.0F, settings);
			Vec3 move = result.velocity();
			int wall = random.nextInt(40);
			if (wall < 3) {
				move = new Vec3(wall == 0 ? 0.0 : move.x, wall == 1 ? 0.0 : move.y, wall == 2 ? 0.0 : move.z);
			}
			assertEquals(0.0, ledger.weigh(move, Vec3.ZERO, JETPACK, 0.0), "pas " + i + " de " + velocity + " à " + move);
			ledger.accept(move);
			velocity = move;
			if (random.nextInt(200) == 0) {
				velocity = new Vec3(random.nextGaussian() * 3.0, random.nextGaussian() * 3.0, random.nextGaussian() * 3.0);
				ledger.follow(velocity);
			}
		}
	}

	@Test
	void observedThrustNeverExceedsWhatAnHonestClientAnnounces() {
		Random random = new Random(51);
		JetpackMotion.Settings settings = SuitSettings.jetpack();
		DriftLedger ledger = new DriftLedger();
		Vec3 velocity = Vec3.ZERO;
		ledger.follow(velocity);
		for (int i = 0; i < 5000; i++) {
			JetpackMotion.Command command = new JetpackMotion.Command(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1,
				random.nextBoolean());
			JetpackMotion.Result result = JetpackMotion.step(velocity, Vec3.ZERO, command, random.nextFloat() * 360.0F, settings);
			ledger.weigh(result.velocity(), Vec3.ZERO, JETPACK, 0.0);
			double observed = ledger.change(result.velocity(), Vec3.ZERO) / SuitSettings.jetpackAcceleration;
			assertTrue(observed <= result.throttle() + 1.0E-4, "observé " + observed + ", annoncé " + result.throttle());
			ledger.accept(result.velocity());
			velocity = result.velocity();
		}
	}

	@Test
	void thrustStopsAtItsTopSpeed() {
		DriftLedger ledger = at(new Vec3(1.0, 0.0, 0.0));
		assertTrue(ledger.weigh(new Vec3(1.1, 0.0, 0.0), Vec3.ZERO, JETPACK, 0.0) > 0.09, "au-delà de la vitesse maximale");
		assertEquals(0.0, ledger.weigh(new Vec3(1.0, 0.12, 0.0), Vec3.ZERO, JETPACK, 0.0), "un autre axe pousse encore");
		assertTrue(at(Vec3.ZERO).weigh(new Vec3(0.9, 0.0, 0.0), Vec3.ZERO, JETPACK, 0.0) > 0.6, "bien plus que la poussée en un tick");
	}

	@Test
	void sentVelocitiesApplyInOrderWheneverTheyArrive() {
		DriftLedger ledger = at(new Vec3(0.5, 0.0, 0.0));
		ledger.velocitySent(new Vec3(0.9, 0.0, 0.0), 10);
		ledger.impulseSent(new Vec3(0.0, 0.8, 0.0), 10);
		ledger.velocitySent(new Vec3(0.0, 0.0, 2.0), 11);
		// Paquets partis avant l'arrivée des poussées.
		assertEquals(0.0, sample(ledger, new Vec3(0.5, 0.0, 0.0), null));
		assertEquals(0.0, sample(ledger, new Vec3(0.9, 0.0, 0.0), null), "recul");
		assertEquals(0.0, sample(ledger, new Vec3(0.9, 0.8, 0.0), null), "explosion ajoutée à la vitesse du client");
		assertEquals(0.0, sample(ledger, new Vec3(0.0, 0.0, 2.0), null), "vitesse posée");
		assertTrue(sample(ledger, new Vec3(0.0, 0.9, 2.0), null) > 0.8, "rien d'autre n'était en route");
	}

	@Test
	void severalCausesInOneClientTick() {
		DriftLedger ledger = at(new Vec3(0.2, 0.0, 0.0));
		ledger.velocitySent(new Vec3(-0.6, 0.0, 0.0), 10);
		ledger.impulseSent(new Vec3(-0.5, 0.5, 0.0), 10);
		ledger.impulseSent(new Vec3(0.0, 0.5, 0.0), 10);
		assertEquals(0.0, sample(ledger, new Vec3(-1.1, 1.0, 0.0), null));
	}

	@Test
	void anImpulseServesOnceTheClientHasIt() {
		DriftLedger ledger = at(Vec3.ZERO);
		ledger.impulseSent(new Vec3(0.8, 0.0, 0.0), 10);
		assertTrue(ledger.needsMark());
		ledger.mark(1);
		assertFalse(ledger.needsMark());
		ledger.heard(1);
		assertEquals(0.0, sample(ledger, new Vec3(0.8, 0.0, 0.0), null));
		assertTrue(sample(ledger, new Vec3(1.6, 0.0, 0.0), null) > 0.7, "la même explosion ne pousse pas deux fois");
	}

	@Test
	void anImpulseRecognisedTooEarlyServesAgain() {
		DriftLedger ledger = at(Vec3.ZERO);
		ledger.impulseSent(new Vec3(0.8, 0.0, 0.0), 10);
		ledger.mark(1);
		assertEquals(0.0, sample(ledger, new Vec3(0.8, 0.0, 0.0), null), "un contact qui ressemble à l'explosion encore en route");
		assertEquals(0.0, sample(ledger, new Vec3(1.6, 0.0, 0.0), null), "puis l'explosion");
		assertTrue(ledger.weigh(new Vec3(2.4, 0.0, 0.0), Vec3.ZERO, null, 0.0) > 0.7, "pas une troisième fois");
	}

	@Test
	void causesStayUntilTheClientHasThem() {
		DriftLedger ledger = at(Vec3.ZERO);
		ledger.velocitySent(new Vec3(1.0, 0.0, 0.0), 10);
		ledger.mark(1);
		ledger.velocitySent(new Vec3(0.0, 2.0, 0.0), 11);
		ledger.mark(2);
		for (int i = 0; i < 200; i++) {
			assertEquals(0.0, sample(ledger, Vec3.ZERO, null), "client lent");
		}
		ledger.heard(1);
		for (int i = 0; i < DriftLedger.HEARD_SAMPLES - 1; i++) {
			sample(ledger, Vec3.ZERO, null);
		}
		assertEquals(0.0, ledger.weigh(new Vec3(1.0, 0.0, 0.0), Vec3.ZERO, null, 0.0), "encore admise");
		sample(ledger, Vec3.ZERO, null);
		assertTrue(ledger.weigh(new Vec3(1.0, 0.0, 0.0), Vec3.ZERO, null, 0.0) > 0.9, "le client l'a eue sans la montrer : oubliée");
		assertEquals(0.0, ledger.weigh(new Vec3(0.0, 2.0, 0.0), Vec3.ZERO, null, 0.0), "la suivante attend encore sa réponse");
	}

	@Test
	void aConfirmedTeleportSettlesEverythingSentBefore() {
		DriftLedger ledger = at(new Vec3(1.0, 0.0, 0.0));
		ledger.velocitySent(new Vec3(3.0, 0.0, 0.0), 10);
		ledger.teleportSent(7, Vec3.ZERO, false, false, false, false, 10);
		ledger.velocitySent(new Vec3(0.4, 0.0, 0.0), 11);
		assertFalse(ledger.teleportConfirmed(6));
		assertEquals(new Vec3(1.0, 0.0, 0.0), ledger.velocity(), "une autre téléportation ne confirme rien");
		assertFalse(ledger.teleportConfirmed(7), "elle a posé la vitesse");
		assertEquals(Vec3.ZERO, ledger.velocity(), "arrêté par la téléportation");
		assertTrue(ledger.isEcho(Vec3.ZERO), "le paquet de confirmation n'est pas un déplacement");
		assertFalse(ledger.isEcho(Vec3.ZERO), "une seule fois");
		assertEquals(0.0, sample(ledger, new Vec3(0.4, 0.0, 0.0), null), "poussée envoyée après");
		assertTrue(ledger.weigh(new Vec3(3.0, 0.0, 0.0), Vec3.ZERO, null, 0.0) > 2.0, "poussée d'avant : effacée");
	}

	@Test
	void aTeleportThatKeepsTheMomentum() {
		DriftLedger ledger = at(new Vec3(2.0, 0.0, -1.0));
		ledger.teleportSent(1, Vec3.ZERO, true, true, true, false, 10);
		assertTrue(ledger.teleportConfirmed(1), "elle a laissé la sienne au client");
		assertTrue(ledger.isEcho(Vec3.ZERO));
		assertEquals(0.0, sample(ledger, new Vec3(2.0, 0.0, -1.0), null), "perle : l'élan reste");
		ledger.teleportSent(2, Vec3.ZERO, true, true, true, true, 11);
		ledger.teleportConfirmed(2);
		assertNull(ledger.velocity(), "vitesse tournée par un portail : inconnue");
		assertEquals(0.0, sample(ledger, new Vec3(0.0, 0.0, 2.2), null));
		assertTrue(ledger.weigh(new Vec3(0.0, 0.0, 3.0), Vec3.ZERO, null, 0.0) > 0.7, "puis connue");
	}

	@Test
	void aboveTheCapASpeedIsKeptNotRaised() {
		DriftLedger ledger = at(new Vec3(4.0, 0.0, 0.0));
		assertEquals(0.0, sample(ledger, new Vec3(0.0, -4.0, 0.0), null, 3.5), "virage à vitesse égale");
		assertTrue(ledger.weigh(new Vec3(0.0, -4.2, 0.0), Vec3.ZERO, null, 3.5) > 0.1, "accélérer au-delà du plafond");
		assertEquals(0.0, at(new Vec3(2.0, 0.0, 0.0)).weigh(new Vec3(0.0, 3.4, 0.0), Vec3.ZERO, null, 3.5), "en dessous, libre");
	}

	@Test
	void theReserveIsSmallAndComesBackSlowly() {
		DriftLedger ledger = at(Vec3.ZERO);
		Vec3 move = new Vec3(0.3, 0.0, 0.0);
		assertTrue(ledger.tolerate(0.3, move, true, 0));
		assertFalse(ledger.tolerate(0.3, move, true, 0), "réserve de 0,5");
		assertTrue(ledger.tolerate(0.2, move, true, 0));
		assertFalse(ledger.tolerate(0.1, move, true, 20), "une seconde ne suffit pas");
		assertTrue(ledger.tolerate(0.45, move, true, SuitSettings.driftUnexplainedRefillTicks), "pleine après une minute");
	}

	@Test
	void theReserveStopsAtTheSpeedOfAThrownPlayer() {
		DriftLedger ledger = at(Vec3.ZERO);
		double speed = 0.0;
		long now = 0;
		// Un client modifié qui la vide dès qu'elle est pleine, pendant une heure.
		for (int i = 0; i < 60; i++, now += SuitSettings.driftUnexplainedRefillTicks) {
			Vec3 move = new Vec3(speed + 0.4, 0.0, 0.0);
			double left = ledger.weigh(move, Vec3.ZERO, null, 0.0);
			if (ledger.tolerate(left, move, true, now)) {
				ledger.accept(move);
				speed = move.x;
			}
		}
		assertTrue(speed > 6.0 && speed <= SuitSettings.driftUnknownSpeed + 1.0E-3, "vitesse au bout d'une heure : " + speed);
	}

	@Test
	void leavingAShipGivesAMarginOnce() {
		DriftLedger ledger = new DriftLedger();
		ledger.start(new Vec3(5.0, 0.0, 0.0), 1.0);
		assertEquals(0.0, ledger.weigh(new Vec3(5.0, 0.0, 0.0), Vec3.ZERO, null, 0.0), "élan du vaisseau");
		assertTrue(ledger.tolerate(0.9, new Vec3(5.9, 0.0, 0.0), true, 100), "écart entre les deux côtés");
		assertTrue(ledger.tolerate(0.5, new Vec3(5.9, 0.0, 0.0), true, 100), "puis la réserve");
		assertFalse(ledger.tolerate(0.2, new Vec3(5.2, 0.0, 0.0), true, 100));
		ledger.start(new Vec3(5.0, 0.0, 0.0), 1.0);
		assertFalse(ledger.tolerate(0.5, new Vec3(5.5, 0.0, 0.0), false, 100), "trop de déplacements : la marge n'y peut rien");
		for (int i = 0; i < DriftLedger.MARGIN_SAMPLES; i++) {
			sample(ledger, new Vec3(5.0, 0.0, 0.0), null);
		}
		assertFalse(ledger.tolerate(0.5, new Vec3(5.5, 0.0, 0.0), true, 100), "marge périmée");
	}

	@Test
	void aMarginStaysAroundTheSpeedThatOpenedIt() {
		DriftLedger ledger = at(Vec3.ZERO);
		Vec3 ship = new Vec3(0.5, 0.0, 0.0);
		double speed = 0.0;
		// Refusé à bord du même vaisseau autant de fois qu'il veut.
		for (int i = 0; i < 100; i++) {
			ledger.beside(ship, 1.0);
			Vec3 move = new Vec3(speed + 0.25, 0.0, 0.0);
			if (ledger.tolerate(ledger.weigh(move, Vec3.ZERO, null, 0.0), move, true, 0)) {
				ledger.accept(move);
				speed = move.x;
			}
		}
		assertTrue(speed >= 1.5 && speed <= 0.5 + 1.0 + SuitSettings.driftUnexplainedSpeed + 1.0E-3, "vitesse atteinte : " + speed);
		// Deux vitesses connues du serveur : le vaisseau quitté, et celui où l'attache est refusée.
		ledger = new DriftLedger();
		ledger.start(new Vec3(0.0, 2.0, 0.0), 1.0);
		ledger.beside(new Vec3(3.0, 0.0, 0.0), 1.0);
		ledger.weigh(new Vec3(3.4, 0.0, 0.0), Vec3.ZERO, null, 0.0);
		assertTrue(ledger.tolerate(0.4, new Vec3(3.4, 0.0, 0.0), true, 0), "autour du second");
		assertTrue(ledger.tolerate(0.6, new Vec3(0.0, 2.6, 0.0), true, 0), "autour du premier");
	}

	@Test
	void roundingNeverBuildsUp() {
		DriftLedger ledger = at(new Vec3(1.0, 0.0, 0.0));
		double speed = 1.0;
		for (int i = 0; i < 20_000; i++) {
			Vec3 move = new Vec3(speed + 2.0E-4, 0.0, 0.0);
			if (ledger.weigh(move, Vec3.ZERO, null, 0.0) == 0.0) {
				ledger.accept(move);
				speed = move.x;
			}
		}
		assertTrue(speed < 1.001, "un arrondi gagné à chaque déplacement : " + speed);
		ledger = at(new Vec3(3.0, 0.0, 0.0));
		speed = 3.0;
		for (int i = 0; i < 20_000; i++) {
			Vec3 move = i % 2 == 0 ? new Vec3(0.0, speed + 2.0E-4, 0.0) : new Vec3(speed + 2.0E-4, 0.0, 0.0);
			if (ledger.weigh(move, Vec3.ZERO, null, 1.2) == 0.0) {
				ledger.accept(move);
				speed = move.length();
			}
		}
		assertTrue(speed < 3.001, "de même sous un plafond : " + speed);
	}

	@Test
	void roundingIsNotAddedToTheReserve() {
		DriftLedger ledger = at(Vec3.ZERO);
		double speed = 0.0;
		// Un peu plus que l'arrondi à chaque déplacement, sur trois axes, vingt fois par seconde pendant une minute.
		for (int i = 0; i < SuitSettings.driftUnexplainedRefillTicks; i++) {
			Vec3 known = ledger.velocity();
			Vec3 move = known.add(2.4E-4, 2.6E-4, 2.4E-4);
			double left = ledger.weigh(move, Vec3.ZERO, null, 0.0);
			if (left <= 0.0 || ledger.tolerate(left, move, true, i)) {
				ledger.accept(move);
				speed = ledger.velocity().length();
			}
		}
		assertTrue(speed <= 2.0 * SuitSettings.driftUnexplainedSpeed + 1.0E-3, "réserve et arrondis : " + speed);
	}

	@Test
	void aSpeedGivenBackAfterEachRefusalDoesNotCreepUp() {
		DriftLedger ledger = at(new Vec3(1.0, 0.0, 0.0));
		double speed = 1.0;
		for (int i = 0; i < 1000; i++) {
			// Refusé, il reçoit sa vitesse d'avant, et la dépasse de l'écart admis autour d'un paquet.
			ledger.velocitySent(ledger.velocity(), i);
			Vec3 move = new Vec3(speed + 0.02, 0.0, 0.0);
			if (ledger.weigh(move, Vec3.ZERO, null, 0.0) == 0.0) {
				ledger.accept(move);
				speed = ledger.velocity().x;
			}
		}
		assertTrue(speed < 1.001, "vitesse atteinte : " + speed);
	}

	@Test
	void aFaintGravityOnlyPullsItsOwnWay() {
		Vec3 pull = new Vec3(0.0, -0.006, 0.0);
		DriftLedger ledger = at(Vec3.ZERO);
		double fall = 0.0;
		for (int i = 0; i < 200; i++) {
			fall -= 0.004;
			assertEquals(0.0, ledger.weigh(new Vec3(0.0, fall, 0.0), pull, null, 0.0), "chute");
			ledger.accept(new Vec3(0.0, fall, 0.0));
		}
		assertTrue(ledger.weigh(new Vec3(0.004, fall, 0.0), pull, null, 0.0) > 3.0E-3, "de côté, sans cause");
		assertTrue(at(Vec3.ZERO).weigh(new Vec3(0.0, 0.004, 0.0), pull, null, 0.0) > 3.0E-3, "vers le haut, sans cause");
	}

	@Test
	void outsideTheCheckASpeedIsFollowedUpToAFall() {
		DriftLedger ledger = at(Vec3.ZERO);
		ledger.follow(new Vec3(0.0, 9.0, 0.0), 4.0);
		assertEquals(4.0, ledger.velocity().length(), 1.0E-9, "échelle");
		ledger.velocitySent(new Vec3(7.0, 0.0, 0.0), 10);
		ledger.follow(new Vec3(7.0, 0.0, 0.0), 4.0);
		assertEquals(7.0, ledger.velocity().length(), 1.0E-9, "poussée du serveur");
		ledger.follow(new Vec3(6.9, 0.0, 0.0), 4.0);
		assertEquals(6.9, ledger.velocity().length(), 1.0E-9, "élan gardé");
		// Une impulsion ne sert pas à chaque déplacement, même sans réponse du client.
		ledger = at(Vec3.ZERO);
		ledger.impulseSent(new Vec3(3.0, 0.0, 0.0), 10);
		for (int i = 1; i <= 20; i++) {
			ledger.follow(new Vec3(3.0 * i, 0.0, 0.0), 4.0);
		}
		assertTrue(ledger.velocity().length() <= 9.0 + 1.0E-9, "impulsion resservie : " + ledger.velocity());
	}
}
