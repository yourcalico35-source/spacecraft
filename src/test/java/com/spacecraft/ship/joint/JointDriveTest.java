package com.spacecraft.ship.joint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Commande d'une articulation (P9_DESIGN §5.5, étapes 1 à 4) : vitesse commandée, accélération bornée, limites (arrêt
 * à la butée, jamais de saut si la valeur est déjà hors limites), poursuite d'une cible sans dépassement, calage statique,
 * verrouillage.
 */
class JointDriveTest {
	private static final double DT = 0.05;
	private static final double INF = Double.POSITIVE_INFINITY;

	private static JointDrive.Command velocity(double rate, double lower, double upper) {
		return new JointDrive.Command(JointDrive.Mode.VELOCITY, rate, 0.0, lower, upper, Math.PI);
	}

	@Test
	void constantVelocityWithoutInertiaIsExact() {
		double value = 0.0;
		double rate = 0.0;
		for (int tick = 0; tick < 40; tick++) {
			JointDrive.Step step = JointDrive.step(value, rate, velocity(Math.PI / 2.0, -INF, INF), INF, 0.0, 1.0e7, false, DT);
			value = step.value();
			rate = step.rate();
		}
		assertEquals(Math.PI, value, 1.0e-12, "π/2 rad/s pendant 2 s");
		assertEquals(Math.PI / 2.0, rate, 0.0);
	}

	@Test
	void velocityIsBoundedByMaxRateAndAcceleration() {
		JointDrive.Command fast = new JointDrive.Command(JointDrive.Mode.VELOCITY, 50.0, 0.0, -INF, INF, 2.0);
		JointDrive.Step step = JointDrive.step(0.0, 0.0, fast, 4.0, 0.0, 1.0, false, DT);
		assertEquals(0.2, step.rate(), 1.0e-12, "α·dt = 0,2");
		double rate = 0.0;
		double value = 0.0;
		for (int tick = 0; tick < 40; tick++) {
			JointDrive.Step s = JointDrive.step(value, rate, fast, 4.0, 0.0, 1.0, false, DT);
			rate = s.rate();
			value = s.value();
		}
		assertEquals(2.0, rate, 1.0e-12, "plafonnée à la vitesse maximale");
	}

	@Test
	void limitsStopAtTheStopAndNeverJump() {
		JointDrive.Command command = velocity(1.0, -0.5, 0.5);
		double value = 0.48;
		JointDrive.Step step = JointDrive.step(value, 1.0, command, INF, 0.0, 1.0, false, DT);
		assertEquals(0.5, step.value(), 0.0, "butée");
		assertEquals(0.0, step.rate(), 0.0);
		assertTrue(step.atLimit());
		// Déjà hors limites (limite abaissée) : pas de saut vers la limite, seulement un retour possible.
		JointDrive.Step outside = JointDrive.step(1.2, 0.0, command, INF, 0.0, 1.0, false, DT);
		assertEquals(1.2, outside.value(), 0.0, "aucun saut");
		JointDrive.Step back = JointDrive.step(1.2, 0.0, velocity(-1.0, -0.5, 0.5), INF, 0.0, 1.0, false, DT);
		assertEquals(1.15, back.value(), 1.0e-12, "retour vers les limites");
	}

	@Test
	void targetIsReachedWithoutOvershoot() {
		JointDrive.Command command = new JointDrive.Command(JointDrive.Mode.TARGET, 1.0, 0.73, -1.0, 1.0, Math.PI);
		double value = 0.0;
		double rate = 0.0;
		double max = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			JointDrive.Step step = JointDrive.step(value, rate, command, 3.0, 0.0, 1.0, false, DT);
			value = step.value();
			rate = step.rate();
			max = Math.max(max, value);
		}
		assertEquals(0.73, value, 0.0, "cible exacte");
		assertEquals(0.0, rate, 0.0);
		assertTrue(max <= 0.73 + 1.0e-9, "aucun dépassement : " + max);
		// Cible hors limites : ramenée à la limite.
		JointDrive.Command beyond = new JointDrive.Command(JointDrive.Mode.TARGET, 1.0, 5.0, -1.0, 1.0, Math.PI);
		value = 0.0;
		rate = 0.0;
		for (int tick = 0; tick < 100; tick++) {
			JointDrive.Step step = JointDrive.step(value, rate, beyond, INF, 0.0, 1.0, false, DT);
			value = step.value();
			rate = step.rate();
		}
		assertEquals(1.0, value, 0.0);
	}

	@Test
	void overloadRefusesLiftingButAllowsLowering() {
		// Charge de 50 (tend à faire diminuer la valeur), effort maximal 10.
		JointDrive.Step lift = JointDrive.step(0.0, 0.0, velocity(1.0, -INF, INF), INF, -50.0, 10.0, false, DT);
		assertEquals(0.0, lift.value(), 0.0, "lever : refusé");
		assertTrue(lift.overloaded());
		JointDrive.Step lower = JointDrive.step(0.0, 0.0, velocity(-1.0, -INF, INF), INF, -50.0, 10.0, false, DT);
		assertEquals(-0.05, lower.value(), 1.0e-12, "descendre : permis");
		assertFalse(lower.overloaded());
		JointDrive.Step light = JointDrive.step(0.0, 0.0, velocity(1.0, -INF, INF), INF, -5.0, 10.0, false, DT);
		assertEquals(0.05, light.value(), 1.0e-12, "charge légère : levée");
	}

	@Test
	void holdKeepsTheValue() {
		JointDrive.Step step = JointDrive.step(0.4, 2.0, velocity(1.0, -INF, INF), INF, 0.0, 1.0, true, DT);
		assertEquals(0.4, step.value(), 0.0);
		assertEquals(0.0, step.rate(), 0.0);
	}

	/** Revue finale (I8) : angle ramené dans ]−π, π] ; cible d'un rotor sans limite par le chemin le plus court. */
	@Test
	void wrapAndShortestGoal() {
		assertEquals(0.0, JointDrive.wrapAngle(4.0 * Math.PI), 1.0e-12);
		assertEquals(Math.PI / 2.0, JointDrive.wrapAngle(4.5 * Math.PI), 1.0e-12);
		assertEquals(-Math.PI / 2.0, JointDrive.wrapAngle(1.5 * Math.PI), 1.0e-12);
		assertEquals(Math.PI, JointDrive.wrapAngle(-Math.PI), 1.0e-12, "−π devient π : intervalle ]−π, π]");
		assertEquals(Math.PI, JointDrive.wrapAngle(Math.PI), 1.0e-12);
		for (double angle = -20.0; angle <= 20.0; angle += 0.37) {
			double wrapped = JointDrive.wrapAngle(angle);
			assertTrue(wrapped > -Math.PI && wrapped <= Math.PI, "dans ]−π, π] : " + wrapped);
			assertEquals(0.0, JointDrive.wrapAngle(wrapped - angle), 1.0e-9, "même position");
		}
		// Deux tours et un peu (4π + 0,3) vers 90° : un quart de tour en avant, pas cinq en arrière.
		double current = 4.0 * Math.PI + 0.3;
		double goal = JointDrive.shortestGoal(current, Math.PI / 2.0);
		assertEquals(4.0 * Math.PI + Math.PI / 2.0, goal, 1.0e-12);
		assertTrue(Math.abs(goal - current) <= Math.PI);
		// Poursuite jusqu'à l'arrêt exact, consigne recalculée à chaque pas comme le fait la base.
		double value = current;
		double rate = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			JointDrive.Command command = new JointDrive.Command(JointDrive.Mode.TARGET, Math.PI, JointDrive.shortestGoal(value, -Math.PI / 2.0), -INF,
				INF, Math.PI);
			JointDrive.Step step = JointDrive.step(value, rate, command, 20.0, 0.0, 1.0e7, false, DT);
			value = step.value();
			rate = step.rate();
		}
		assertEquals(-Math.PI / 2.0, JointDrive.wrapAngle(value), 1.0e-9, "arrêtée sur −90° dans le tour");
		assertEquals(0.0, rate, 0.0);
		assertTrue(Math.abs(value - current) <= Math.PI + 1.0e-9, "au plus un demi-tour parcouru : " + (value - current));
	}
}
