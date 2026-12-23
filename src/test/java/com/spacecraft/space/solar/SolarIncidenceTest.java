package com.spacecraft.space.solar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Incidence du soleil sur la face active d'un panneau ({@link SolarExposure#incidence}, FACING_ROLL_DESIGN, annexe « Panneaux
 * solaires ») : la face du dessus garde la règle d'avant ({@code max(0, d.y)}) de jour comme de nuit, sur une planète comme dans
 * l'espace ; sur une planète, une face ne voit jamais le soleil sous l'horizon (face vers le bas à minuit, face inclinée vers un
 * soleil couché) ; dans l'espace, si. Le soleil passe dans le plan est-ouest ({@link SunDirection#ofAngle}) : une face nord ou sud
 * ne le voit jamais, l'est le matin, l'ouest le soir.
 */
class SolarIncidenceTest {
	private static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);
	private static final Vec3 DOWN = new Vec3(0.0, -1.0, 0.0);
	private static final Vec3 EAST = new Vec3(1.0, 0.0, 0.0);
	private static final Vec3 WEST = new Vec3(-1.0, 0.0, 0.0);
	private static final Vec3 NORTH = new Vec3(0.0, 0.0, -1.0);
	private static final Vec3 SOUTH = new Vec3(0.0, 0.0, 1.0);

	/** Soleil d'angle {@code visual/sun_angle} {@code degrees}, en double : {@code (−sin a, cos a, 0)}. */
	private static Vec3 sun(double degrees) {
		return new Vec3(-Math.sin(Math.toRadians(degrees)), Math.cos(Math.toRadians(degrees)), 0.0);
	}

	@Test
	void upFaceKeepsTheRuleOfBeforeDayAndNight() {
		for (int degrees = 0; degrees < 360; degrees += 5) {
			Vec3 sun = sun(degrees);
			// Règle d'avant : n·d, nulle si la face tourne le dos au soleil.
			double before = UP.dot(sun) <= 0.0 ? 0.0 : UP.dot(sun);
			assertEquals(before, SolarExposure.incidence(UP, sun, true), 0.0, "planète, angle " + degrees);
			assertEquals(before, SolarExposure.incidence(UP, sun, false), 0.0, "espace, angle " + degrees);
		}
		assertEquals(1.0, SolarExposure.incidence(UP, sun(0.0), true), 1.0e-12, "midi");
		assertEquals(0.0, SolarExposure.incidence(UP, sun(180.0), true), 0.0, "minuit");
		// Même formule que le jeu (SunDirection#ofAngle : table de sinus de Mth, précise à 1e-4 près).
		assertEquals(Math.cos(Math.toRadians(320.0)), SolarExposure.incidence(UP, SunDirection.ofAngle(320.0F), false), 1.0e-4, "soleil de l'espace");
	}

	@Test
	void downFaceAtMidnightSeesTheSunOnlyInSpace() {
		Vec3 midnight = sun(180.0);
		assertEquals(0.0, SolarExposure.incidence(DOWN, midnight, true), 0.0, "planète : le soleil est sous le sol");
		assertEquals(1.0, SolarExposure.incidence(DOWN, midnight, false), 1.0e-12, "espace : soleil en plein dessous");
		assertEquals(0.0, SolarExposure.incidence(DOWN, sun(0.0), false), 0.0, "espace, midi : face tournée à l'opposé");
	}

	@Test
	void tiltedFaceSeesNoSunBelowTheHorizonOfAPlanet() {
		// Soleil 5° sous l'horizon est (lever : 270°).
		Vec3 dawn = sun(265.0);
		assertTrue(dawn.x > 0.99 && dawn.y < 0.0, "soleil couché à l'est : " + dawn);
		Vec3 facingIt = dawn;
		Vec3 tiltedEast = new Vec3(1.0, 1.0, 0.0).normalize();
		assertTrue(tiltedEast.dot(dawn) > 0.6, "la face inclinée regarde le soleil");
		assertEquals(0.0, SolarExposure.incidence(facingIt, dawn, true), 0.0, "planète : face pointée sur le soleil couché");
		assertEquals(0.0, SolarExposure.incidence(tiltedEast, dawn, true), 0.0, "planète : face inclinée vers l'est");
		assertEquals(0.0, SolarExposure.incidence(EAST, dawn, true), 0.0, "planète : face est");
		assertEquals(1.0, SolarExposure.incidence(facingIt, dawn, false), 1.0e-12, "espace : pas d'horizon");
		assertEquals(tiltedEast.dot(dawn), SolarExposure.incidence(tiltedEast, dawn, false), 1.0e-12, "espace : face inclinée");
	}

	@Test
	void eastInTheMorningWestInTheEveningNeverNorthOrSouth() {
		for (int degrees = 0; degrees < 360; degrees += 5) {
			Vec3 sun = sun(degrees);
			boolean day = sun.y > 0.0;
			assertEquals(0.0, SolarExposure.incidence(NORTH, sun, true), 1.0e-12, "nord, angle " + degrees);
			assertEquals(0.0, SolarExposure.incidence(SOUTH, sun, true), 1.0e-12, "sud, angle " + degrees);
			// Matin : soleil côté +X (angles 270° à 360°) ; soir : côté −X (0° à 90°).
			assertEquals(day && sun.x > 0.0 ? sun.x : 0.0, SolarExposure.incidence(EAST, sun, true), 1.0e-12, "est, angle " + degrees);
			assertEquals(day && sun.x < 0.0 ? -sun.x : 0.0, SolarExposure.incidence(WEST, sun, true), 1.0e-12, "ouest, angle " + degrees);
		}
		// Soleil imposé des GameTests (0,6 ; 0,8 ; 0) : dessus 0,8, est 0,6.
		Vec3 forced = new Vec3(0.6, 0.8, 0.0);
		assertEquals(0.8, SolarExposure.incidence(UP, forced, true), 1.0e-12);
		assertEquals(0.6, SolarExposure.incidence(EAST, forced, true), 1.0e-12);
		assertEquals(0.0, SolarExposure.incidence(WEST, forced, true), 0.0);
	}
}
