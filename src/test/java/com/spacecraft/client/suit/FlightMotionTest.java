package com.spacecraft.client.suit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Pose de vol au jetpack (docs/SUIT_LOOK_DESIGN.md §5) : le mouvement seul, sans le jeu. Vitesses en blocs par tick. */
class FlightMotionTest {
	private static final float FRAME = 1.0F / 60.0F;
	private static final int WORLD = -1;

	private static FlightMotion.Pose fly(FlightMotion motion, boolean flying, boolean free, float forward, float up, float right, float ground,
		float frame, float seconds) {
		for (float t = 0.0F; t < seconds; t += frame) {
			motion.advance(flying, free, forward, up, right, 0.0F, WORLD, ground, frame);
		}
		return motion.pose(0.0F);
	}

	private static FlightMotion.Pose hover(FlightMotion motion, float seconds) {
		return fly(motion, true, false, 0.0F, 0.0F, 0.0F, 0.0F, FRAME, seconds);
	}

	@Test
	void takesOffThenComesBackToRest() {
		FlightMotion motion = new FlightMotion(false);
		assertTrue(motion.settled(), "au sol, aucune pose");
		float before = 0.0F;
		for (int i = 0; i < 120; i++) {
			motion.advance(true, false, 0.3F, 0.0F, 0.0F, 0.0F, WORLD, 0.0F, FRAME);
			FlightMotion.Pose pose = motion.pose(0.0F);
			assertTrue(pose.limbs() >= before && pose.limbs() <= 1.0F, "la pose vient sans revenir en arrière");
			before = pose.limbs();
		}
		assertEquals(1.0F, before, 0.01F);
		assertFalse(motion.settled());
		FlightMotion.Pose landed = fly(motion, false, false, 0.0F, 0.0F, 0.0F, 0.0F, FRAME, 3.0F);
		assertTrue(motion.settled(), "posé, la pose s'efface");
		assertEquals(0.0F, landed.lean(), 0.1F);
		assertEquals(0.0F, landed.body(), "sous le seuil, le corps ne penche plus du tout");
	}

	@Test
	void leansWhereItGoesAndStaysStraightWhenStill() {
		assertEquals(0.0F, hover(new FlightMotion(false), 3.0F).lean(), 0.01F, "immobile, ou porté par un vaisseau rapide : droit");
		assertTrue(fly(new FlightMotion(false), true, false, 0.35F, 0.0F, 0.0F, 0.0F, FRAME, 3.0F).lean() > 8.0F, "en avant");
		assertTrue(fly(new FlightMotion(false), true, false, -0.25F, 0.0F, 0.0F, 0.0F, FRAME, 3.0F).lean() < -5.0F, "en arrière");
		assertTrue(fly(new FlightMotion(false), true, false, 0.0F, 0.0F, 0.25F, 0.0F, FRAME, 3.0F).bank() > 5.0F, "à droite");
		assertTrue(fly(new FlightMotion(false), true, false, 0.0F, 0.0F, -0.25F, 0.0F, FRAME, 3.0F).bank() < -5.0F, "à gauche");
	}

	@Test
	void rearsUpWhenBraking() {
		FlightMotion motion = new FlightMotion(false);
		fly(motion, true, false, 0.4F, 0.0F, 0.0F, 0.0F, FRAME, 3.0F);
		float lowest = Float.MAX_VALUE;
		for (int i = 0; i < 60; i++) {
			motion.advance(true, false, 0.0F, 0.0F, 0.0F, 0.0F, WORLD, 0.0F, FRAME);
			lowest = Math.min(lowest, motion.pose(0.0F).lean());
		}
		assertTrue(lowest < -4.0F, "le corps se cabre en freinant : " + lowest);
		assertEquals(0.0F, hover(motion, 3.0F).lean(), 0.1F, "puis se redresse");
	}

	/** Le ressort est calculé par petits pas : ni explosion ni oscillation sans fin, même à 2 images par seconde. */
	@Test
	void springIsStableAtAnyFrameRate() {
		float reference = fly(new FlightMotion(false), true, false, 0.35F, 0.0F, 0.2F, 0.0F, FRAME, 10.0F).lean();
		for (float frame : new float[] {1.0F / 500.0F, 1.0F / 144.0F, 1.0F / 30.0F, 0.1F, 0.5F, 5.0F}) {
			FlightMotion motion = new FlightMotion(false);
			for (int i = 0; i < 6_000; i++) {
				motion.advance(true, false, 0.35F, 0.0F, 0.2F, 0.0F, WORLD, 0.0F, frame);
				FlightMotion.Pose pose = motion.pose(0.0F);
				assertTrue(Math.abs(pose.lean()) < 25.0F && Math.abs(pose.bank()) < 18.0F, "image de " + frame + " s : " + pose);
			}
			assertEquals(reference, motion.pose(0.0F).lean(), 0.05F, "image de " + frame + " s");
		}
	}

	/** Une téléportation, un changement de tranche ou un rattrapage du serveur : un sursaut, jamais une culbute. */
	@Test
	void jumpsInPositionStayBounded() {
		FlightMotion motion = new FlightMotion(false);
		hover(motion, 1.0F);
		for (int i = 0; i < 3; i++) {
			motion.advance(true, false, -5_000.0F, 900.0F, 5_000.0F, 0.0F, WORLD, 0.0F, FRAME);
		}
		for (int i = 0; i < 120; i++) {
			motion.advance(true, false, 0.0F, 0.0F, 0.0F, 0.0F, WORLD, 0.0F, FRAME);
			FlightMotion.Pose pose = motion.pose(0.0F);
			assertTrue(Math.abs(pose.lean()) < 25.0F && Math.abs(pose.bank()) < 18.0F, pose.toString());
		}
		assertEquals(0.0F, hover(motion, 3.0F).lean(), 0.1F);
	}

	@Test
	void banksIntoTurns() {
		FlightMotion motion = new FlightMotion(false);
		float yaw = 170.0F;
		for (int i = 0; i < 120; i++) {
			// Vers la droite, en passant de 180 à -180 degrés.
			yaw += 1.5F;
			motion.advance(true, false, 0.4F, 0.0F, 0.0F, yaw > 180.0F ? yaw - 360.0F : yaw, WORLD, 0.0F, FRAME);
		}
		assertTrue(motion.pose(0.0F).bank() > 4.0F, "le corps se couche vers l'intérieur du virage : " + motion.pose(0.0F).bank());
	}

	/** Monter à bord change le repère du lacet : le joueur n'a pas tourné pour autant. */
	@Test
	void changingFrameIsNotATurn() {
		FlightMotion motion = new FlightMotion(false);
		for (int i = 0; i < 120; i++) {
			motion.advance(true, false, 0.4F, 0.0F, 0.0F, 0.0F, WORLD, 0.0F, FRAME);
		}
		float before = motion.pose(0.0F).bank();
		motion.advance(true, false, 0.4F, 0.0F, 0.0F, 90.0F, 7, 0.0F, FRAME);
		for (int i = 0; i < 30; i++) {
			motion.advance(true, false, 0.4F, 0.0F, 0.0F, 90.0F, 7, 0.0F, FRAME);
			assertEquals(before, motion.pose(0.0F).bank(), 0.1F);
		}
	}

	/** En orientation libre, le corps entier est déjà orienté : seuls les membres bougent, moins fort. */
	@Test
	void freeOrientationOnlyMovesTheLimbs() {
		FlightMotion motion = new FlightMotion(true);
		for (int i = 0; i < 300; i++) {
			motion.advance(true, true, 0.4F, 0.2F, 0.3F, 0.0F, WORLD, 1.0F, FRAME);
			FlightMotion.Pose pose = motion.pose(0.0F);
			assertEquals(0.0F, pose.body(), "le corps ne penche jamais");
			assertEquals(0.0F, pose.landing(), "en apesanteur, on ne se pose pas");
		}
		float limbs = motion.pose(0.0F).limbs();
		assertTrue(limbs > 0.5F && limbs < 0.8F, "membres adoucis : " + limbs);

		// En passant de la gravité à l'apesanteur, l'inclinaison s'efface en moins d'une seconde.
		FlightMotion leaving = new FlightMotion(false);
		assertEquals(1.0F, fly(leaving, true, false, 0.4F, 0.0F, 0.0F, 0.0F, FRAME, 3.0F).body(), 0.01F);
		assertEquals(0.0F, fly(leaving, true, true, 0.4F, 0.0F, 0.0F, 0.0F, FRAME, 1.0F).body());
	}

	@Test
	void preparesToLandOnlyWhenDescending() {
		FlightMotion motion = new FlightMotion(false);
		hover(motion, 1.0F);
		assertFalse(motion.descending(), "en palier, on ne cherche pas le sol");
		FlightMotion.Pose far = fly(motion, true, false, 0.0F, -0.3F, 0.0F, 0.0F, FRAME, 1.0F);
		assertTrue(motion.descending());
		assertEquals(0.0F, far.landing(), 0.01F);
		assertTrue(far.climb() < -0.7F);
		assertTrue(fly(motion, true, false, 0.0F, -0.3F, 0.0F, 0.9F, FRAME, 1.0F).landing() > 0.8F, "les jambes se tendent près du sol");
	}

	/** La même image extraite deux fois (passe d'ombre d'un moteur de rendu tiers) ne fait pas avancer le mouvement deux fois. */
	@Test
	void sameFrameTwiceChangesNothing() {
		FlightMotion motion = new FlightMotion(false);
		FlightMotion.Pose before = fly(motion, true, false, 0.3F, 0.0F, 0.0F, 0.0F, FRAME, 0.3F);
		motion.advance(true, false, -1.0F, 1.0F, 1.0F, 90.0F, WORLD, 1.0F, 0.0F);
		assertEquals(before, motion.pose(0.0F));
	}
}
