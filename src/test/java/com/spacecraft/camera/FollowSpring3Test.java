package com.spacecraft.camera;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/** Suiveur 3D du pivot (anticipation filtrée et ressort de l'écart, CAMERA_DESIGN décision 2). */
class FollowSpring3Test {
	private static final double FOOT_OMEGA = 10.0;
	private static final double FOOT_LAMBDA = 8.0;
	private static final double VEHICLE_OMEGA = 8.0;
	private static final double VEHICLE_LAMBDA = 20.0;
	private static final double NO_RESET = 1.0e9;

	@Test
	void constantSpeedHasNoLag() {
		FollowSpring3 follow = new FollowSpring3();
		double dt = 1.0 / 60.0;
		double speed = 100.0;
		follow.reset(0.0, 64.0, 0.0);
		double x = 0.0;
		for (int i = 0; i < 120; i++) {
			x += speed * dt;
			follow.step(x, 64.0, 0.0, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
		}
		double lag = Math.abs(follow.position().x() - x);
		assertTrue(lag < 0.01, "retard après 2 s à 100 m/s : " + lag);
		// Départ au repos sur une cible déjà lancée : la vitesse est adoptée après deux ticks, une seule fois.
		assertEquals(1, follow.adoptions, "mouvement adopté une fois");
	}

	@Test
	void recalageSpreadOverOneTickIsAJumpAtAnyFrameRate() {
		// Pose recalée de 3 blocs, étalée sur un tick par l'interpolation de rendu : c'est un saut, pas une vitesse, à 30 comme à
		// 240 images par seconde ; le pivot reste continu et rejoint la cible.
		for (int rate : new int[] {30, 60, 144, 240}) {
			FollowSpring3 follow = new FollowSpring3();
			double dt = 1.0 / rate;
			double speed = 20.0;
			follow.reset(0.0, 0.0, 0.0);
			double t = 0.0;
			for (int i = 0; i < rate; i++) {
				t += dt;
				follow.step(speed * t, 0.0, 0.0, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
			}
			double jumpStart = t;
			int adoptionsBefore = follow.adoptions;
			double previous = follow.position().x();
			double worstStep = 0.0;
			for (int i = 0; i < rate; i++) {
				t += dt;
				double spread = Math.clamp((t - jumpStart) / 0.05, 0.0, 1.0);
				follow.step(speed * t + 3.0 * spread, 0.0, 0.0, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
				worstStep = Math.max(worstStep, Math.abs(follow.position().x() - previous - speed * dt));
				previous = follow.position().x();
			}
			assertEquals(adoptionsBefore, follow.adoptions, rate + " Hz : le recalage n'est pas une vitesse");
			assertTrue(Math.abs(follow.feedForward().x() - speed) < 0.5, rate + " Hz : vitesse anticipée intacte : " + follow.feedForward().x());
			// Pas de l'image au-delà du mouvement : au plus la part du saut que le ressort amortit pendant l'image (ω·dt·3).
			assertTrue(worstStep <= 3.0 * VEHICLE_OMEGA * dt + 1.0e-6, rate + " Hz : pas de " + worstStep);
			double gap = Math.abs(follow.position().x() - (speed * t + 3.0));
			assertTrue(gap < 0.05, rate + " Hz : écart après 1 s : " + gap);
		}
	}

	@Test
	void jumpIsContinuousAndDamped() {
		FollowSpring3 follow = new FollowSpring3();
		double dt = 1.0 / 60.0;
		double speed = 20.0;
		follow.reset(0.0, 0.0, 0.0);
		double x = 0.0;
		for (int i = 0; i < 120; i++) {
			x += speed * dt;
			follow.step(x, 0.0, 0.0, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
		}
		// Recalage de 3 blocs (prédiction corrigée) : la cible saute, le pivot non.
		double jump = 3.0;
		int discontinuitiesBefore = follow.discontinuities;
		double previous = follow.position().x();
		double bound = jump * (1.0 - Math.exp(-VEHICLE_OMEGA * dt)) + speed * dt + 1.0e-9;
		double gapAt075 = Double.NaN;
		for (int i = 1; i <= 120; i++) {
			x += speed * dt + (i == 1 ? jump : 0.0);
			follow.step(x, 0.0, 0.0, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
			double step = follow.position().x() - previous;
			assertTrue(Math.abs(step) <= bound, "pas de l'image " + i + " : " + step + " > " + bound);
			previous = follow.position().x();
			if (i == 45) {
				gapAt075 = Math.abs(follow.position().x() - x);
			}
		}
		assertEquals(1, follow.discontinuities - discontinuitiesBefore, "un seul recalage détecté");
		// Ressort critique de 8 rad/s (7 dans la conception, au bord du critère 3) : 3·(1 + 8t)·e^(−8t) < 0,1 bloc à t = 0,75 s.
		assertTrue(gapAt075 < 0.1, "écart après 0,75 s : " + gapAt075);

		FollowSpring3 foot = new FollowSpring3();
		foot.reset(0.0, 0.0, 0.0);
		foot.step(3.0, 0.0, 0.0, FOOT_OMEGA, FOOT_LAMBDA, dt, NO_RESET);
		for (int i = 1; i < 39; i++) {
			foot.step(3.0, 0.0, 0.0, FOOT_OMEGA, FOOT_LAMBDA, dt, NO_RESET);
		}
		assertTrue(Math.abs(foot.position().x() - 3.0) < 0.05, "à pied, écart après 0,65 s : " + Math.abs(foot.position().x() - 3.0));
	}

	@Test
	void realisticTrajectoryMatchesAcrossFrameRates() {
		// Écart pivot − cible aux instants communs (tous les 1/30 s), à 30 et 240 images par seconde.
		Vector3d[] at30 = run(30);
		Vector3d[] at240 = run(240);
		double worst = 0.0;
		for (int i = 0; i < at30.length; i++) {
			worst = Math.max(worst, at30[i].distance(at240[i]));
		}
		assertTrue(worst < 0.02, "30 Hz contre 240 Hz : " + worst);
	}

	/**
	 * Vaisseau qui accélère à 10 m/s² pendant 2 s en virant, puis file et freine, en altitude ondulante ; poses tirées à 20 Hz
	 * (ticks) et interpolées linéairement comme la pose de rendu ; 4 s à {@code rate} images par seconde. Écart pivot − cible
	 * tous les 1/30 s.
	 */
	private static Vector3d[] run(int rate) {
		FollowSpring3 follow = new FollowSpring3();
		double dt = 1.0 / rate;
		Vector3d t = rendered(0.0, new Vector3d());
		follow.reset(t.x, t.y, t.z);
		Vector3d[] gaps = new Vector3d[120];
		int perSample = rate / 30;
		for (int i = 1; i <= 4 * rate; i++) {
			rendered(i * dt, t);
			follow.step(t.x, t.y, t.z, VEHICLE_OMEGA, VEHICLE_LAMBDA, dt, NO_RESET);
			if (i % perSample == 0) {
				gaps[i / perSample - 1] = new Vector3d(follow.position()).sub(t);
			}
		}
		return gaps;
	}

	private static Vector3d rendered(double time, Vector3d dest) {
		double tick = Math.floor(time * 20.0);
		Vector3d a = path(tick / 20.0, new Vector3d());
		Vector3d b = path((tick + 1.0) / 20.0, new Vector3d());
		return a.lerp(b, time * 20.0 - tick, dest);
	}

	private static Vector3d path(double time, Vector3d dest) {
		double distance = time < 2.0 ? 5.0 * time * time : time < 3.0 ? 20.0 + 20.0 * (time - 2.0) : 40.0 + 20.0 * (time - 3.0) - 5.0 * (time - 3.0) * (time - 3.0);
		double angle = 0.3 * time;
		return dest.set(distance * Math.cos(angle), 2.0 * Math.sin(1.5 * time), distance * Math.sin(angle));
	}

	@Test
	void farBeyondThresholdRecentres() {
		FollowSpring3 follow = new FollowSpring3();
		follow.reset(0.0, 0.0, 0.0);
		follow.step(1000.0, 0.0, 0.0, FOOT_OMEGA, FOOT_LAMBDA, 1.0 / 60.0, 24.0);
		assertEquals(1000.0, follow.position().x(), 1.0e-12, "au-delà du seuil : pivot recalé");
		assertEquals(1, follow.resets);
		follow.step(1001.0, 0.0, 0.0, FOOT_OMEGA, FOOT_LAMBDA, 1.0 / 60.0, 24.0);
		assertTrue(Math.abs(follow.position().x() - 1001.0) < 1.0, "puis suivi normal");
	}

	@Test
	void rigidFollowsExactly() {
		FollowSpring3 follow = new FollowSpring3();
		follow.reset(0.0, 0.0, 0.0);
		follow.step(5.0, 1.0, -2.0, Double.POSITIVE_INFINITY, FOOT_LAMBDA, 1.0 / 60.0, 24.0);
		assertEquals(new Vector3d(5.0, 1.0, -2.0), new Vector3d(follow.position()));
	}
}
