package com.spacecraft.survival.orientation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.survival.jetpack.JetpackMotion;
import java.util.Random;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.junit.jupiter.api.Test;

/**
 * Orientation libre du corps (P6, point 7), mathématiques pures : convention de la caméra vanilla, décomposition en
 * lacet/tangage/roulis (pôle compris), souris dans le repère du corps sans butée, roulis, stabilité numérique, base du
 * jetpack, quaternions reçus du réseau.
 *
 * <p>Les comparaisons avec {@code AttachFrames.viewVector} et {@code JetpackMotion.Basis.ofYaw} tolèrent 2e-4 : ces deux
 * fonctions passent par la table de {@code Mth.sin} (65 536 entrées, troncature), précise à 1e-4 près.
 */
class BodyOrientationTest {
	private static final double EXACT = 1.0e-9;
	private static final double TABLE = 2.0e-4;

	private static Quaterniond look(double yaw, double pitch, double roll) {
		return BodyOrientation.fromLook(yaw, pitch, roll, new Quaterniond());
	}

	private static void assertVec(Vec3 expected, Vec3 actual, double tolerance, String message) {
		assertTrue(expected.distanceTo(actual) <= tolerance, message + " : attendu " + expected + ", obtenu " + actual);
	}

	/** Même rotation au signe près. */
	private static void assertSameRotation(Quaterniondc expected, Quaterniondc actual, double tolerance, String message) {
		double dot = Math.abs(expected.dot(actual));
		assertTrue(1.0 - dot <= tolerance, message + " : " + expected + " / " + actual + " (1 − |dot| = " + (1.0 - dot) + ")");
	}

	private static double wrap(double degrees) {
		return Mth.wrapDegrees(degrees);
	}

	@Test
	void fromLookMatchesTheVanillaCameraAndViewVector() {
		for (int yaw = -180; yaw <= 180; yaw += 15) {
			for (int pitch = -90; pitch <= 90; pitch += 15) {
				Quaterniond q = look(yaw, pitch, 0.0);
				Quaterniond camera = new Quaterniond().rotationYXZ(Math.PI - Math.toRadians(yaw), -Math.toRadians(pitch), 0.0);
				assertSameRotation(camera, q, 1.0e-15, "convention de Camera#setRotation");
				Vec3 forward = BodyOrientation.forward(q);
				double y = Math.toRadians(yaw);
				double p = Math.toRadians(pitch);
				assertVec(new Vec3(-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)), forward, EXACT, "avant exact");
				assertVec(AttachFrames.viewVector(yaw, pitch), forward, TABLE, "avant = viewVector vanilla (" + yaw + ", " + pitch + ")");
				Vec3 left = BodyOrientation.left(q);
				assertVec(new Vec3(Math.cos(y), 0.0, Math.sin(y)), left, EXACT, "gauche sans roulis horizontale");
			}
		}
	}

	@Test
	void decomposeInvertsFromLookAwayFromThePoles() {
		for (int yaw = -165; yaw <= 180; yaw += 15) {
			for (double pitch : new double[] {-88.9, -60.0, -30.0, -5.0, 0.0, 5.0, 30.0, 60.0, 88.9}) {
				for (int roll = -165; roll <= 180; roll += 15) {
					BodyOrientation.Angles angles = BodyOrientation.decompose(look(yaw, pitch, roll), 0.0);
					String at = "(" + yaw + ", " + pitch + ", " + roll + ")";
					assertEquals(0.0, wrap(angles.yaw() - yaw), 1.0e-7, "lacet " + at);
					assertEquals(pitch, angles.pitch(), 1.0e-7, "tangage " + at);
					assertEquals(0.0, wrap(angles.roll() - roll), 1.0e-7, "roulis " + at);
				}
			}
		}
	}

	@Test
	void atThePoleThePreviousYawIsKeptAndRecompositionIsExact() {
		for (double pitch : new double[] {-90.0, 90.0}) {
			for (int yaw = -150; yaw <= 180; yaw += 30) {
				for (int roll = -150; roll <= 180; roll += 30) {
					Quaterniond q = look(yaw, pitch, roll);
					double previous = 42.0;
					BodyOrientation.Angles angles = BodyOrientation.decompose(q, previous);
					assertEquals(previous, angles.yaw(), 0.0, "lacet précédent gardé au pôle");
					assertEquals(pitch, angles.pitch(), 1.0e-6);
					Quaterniond recomposed = look(angles.yaw(), angles.pitch(), angles.roll());
					assertSameRotation(q, recomposed, 1.0e-12, "recomposition au pôle (" + yaw + ", " + pitch + ", " + roll + ")");
				}
			}
		}
	}

	@Test
	void mouseTurnsInTheBodyFrame() {
		// À l'endroit : comme Entity#turn (lacet +0,15·dx, tangage +0,15·dy). Le lacet tourne autour du haut du corps : regard
		// horizontal pour le comparer au lacet monde.
		Quaterniond q = look(30.0, 0.0, 0.0);
		BodyOrientation.turn(q, 10.0, 0.0);
		BodyOrientation.Angles yawed = BodyOrientation.decompose(q, 0.0);
		assertEquals(31.5, yawed.yaw(), 1.0e-6, "souris à droite : lacet augmente");
		assertEquals(0.0, yawed.pitch(), 1.0e-9);
		assertEquals(0.0, yawed.roll(), 1.0e-9);
		q = look(30.0, 10.0, 0.0);
		BodyOrientation.turn(q, 0.0, 10.0);
		BodyOrientation.Angles pitched = BodyOrientation.decompose(q, 0.0);
		assertEquals(11.5, pitched.pitch(), 1.0e-6, "souris vers le bas : tangage augmente");
		assertEquals(30.0, pitched.yaw(), 1.0e-6);
		// Tête en bas : la droite du corps est la gauche du monde.
		q = look(30.0, 0.0, 180.0);
		BodyOrientation.turn(q, 10.0, 0.0);
		Vec3 forward = BodyOrientation.forward(q);
		assertEquals(28.5, AttachFrames.yawOf(forward), 1.0e-4, "tête en bas : lacet monde −0,15·dx");
	}

	@Test
	void pitchHasNoStopAndPassesThePole() {
		Quaterniond q = look(20.0, 0.0, 0.0);
		Vec3 left0 = BodyOrientation.left(q);
		Vec3 forward0 = BodyOrientation.forward(q);
		boolean crossedPole = false;
		for (int i = 0; i < 1000; i++) {
			BodyOrientation.turn(q, 0.0, 1.0);
			Vec3 forward = BodyOrientation.forward(q);
			assertTrue(Double.isFinite(forward.x) && Double.isFinite(forward.y) && Double.isFinite(forward.z), "NaN au pas " + i);
			assertTrue(BodyOrientation.left(q).dot(left0) > 0.9999, "la gauche du corps reste l'axe de rotation (pas " + i + ")");
			assertEquals(0.0, forward.dot(left0), 1.0e-9, "l'avant tourne autour de la gauche (pas " + i + ")");
			crossedPole |= forward.y < -0.9999;
		}
		assertTrue(crossedPole, "le regard passe par le pôle (vers le bas)");
		assertEquals(Math.cos(Math.toRadians(150.0)), BodyOrientation.forward(q).dot(forward0), 1.0e-9, "1000 × 0,15° = 150°");
	}

	@Test
	void rollKeepsTheForwardAndTiltsTheHeadLeft() {
		for (double theta : new double[] {-170.0, -90.0, -30.0, 10.0, 45.0, 90.0, 135.0}) {
			Quaterniond q = look(-70.0, 25.0, 0.0);
			Vec3 forward = BodyOrientation.forward(q);
			Vec3 left0 = BodyOrientation.left(q);
			BodyOrientation.roll(q, theta);
			assertVec(forward, BodyOrientation.forward(q), EXACT, "avant gardé (θ = " + theta + ")");
			assertEquals(Math.sin(Math.toRadians(theta)), BodyOrientation.up(q).dot(left0), EXACT, "haut·gauche₀ = sin θ");
			assertEquals(theta, BodyOrientation.decompose(q, 0.0).roll(), 1.0e-7, "roulis décomposé");
		}
	}

	@Test
	void manySmallRotationsKeepTheNorm() {
		Random random = new Random(7L);
		Quaterniond q = look(0.0, 0.0, 0.0);
		for (int i = 0; i < 100_000; i++) {
			if (random.nextBoolean()) {
				BodyOrientation.turn(q, random.nextGaussian() * 5.0, random.nextGaussian() * 5.0);
			} else {
				BodyOrientation.roll(q, random.nextGaussian() * 4.5);
			}
		}
		assertEquals(1.0, q.lengthSquared(), 1.0e-9, "|q| = 1 après 10⁵ rotations");
		BodyOrientation.Angles angles = BodyOrientation.decompose(q, 0.0);
		assertTrue(Double.isFinite(angles.yaw()) && Double.isFinite(angles.pitch()) && Double.isFinite(angles.roll()));
	}

	@Test
	void uprightKeepsTheForwardAndRemovesTheRoll() {
		Quaterniond q = look(110.0, -35.0, 150.0);
		Quaterniond upright = BodyOrientation.upright(q, 0.0, new Quaterniond());
		assertVec(BodyOrientation.forward(q), BodyOrientation.forward(upright), EXACT, "avant gardé");
		assertEquals(0.0, BodyOrientation.decompose(upright, 0.0).roll(), 1.0e-9, "roulis nul");
		assertEquals(150.0, BodyOrientation.angle(q, upright), 1.0e-9, "écart = roulis");
	}

	@Test
	void modelBodyFollowsTheGazeOrStandsUp() {
		Quaterniond q = look(60.0, 40.0, 25.0);
		assertSameRotation(q, BodyOrientation.modelBody(q, 0.0, 0.0, new Quaterniond()), 1.0e-12, "h = 0 : corps = regard");
		assertEquals(0.0, BodyOrientation.headPitch(q, 0.0, 0.0), 1.0e-9);
		Quaterniond upright = look(60.0, 0.0, 0.0);
		Quaterniond standing = BodyOrientation.modelBody(look(60.0, 40.0, 0.0), 0.0, 1.0, new Quaterniond());
		assertSameRotation(upright, standing, 1.0e-12, "h = 1 sans roulis : corps debout");
		assertEquals(40.0, BodyOrientation.headPitch(q, 0.0, 1.0), 1.0e-9, "h = 1 : la tête porte tout le tangage");
	}

	@Test
	void basisOfAYawOnlyOrientationIsTheYawBasis() {
		for (int yaw = -180; yaw <= 180; yaw += 10) {
			JetpackMotion.Basis free = BodyOrientation.basis(look(yaw, 0.0, 0.0));
			JetpackMotion.Basis vanilla = JetpackMotion.Basis.ofYaw(yaw);
			assertVec(vanilla.forward(), free.forward(), TABLE, "avant (lacet " + yaw + ")");
			assertVec(vanilla.left(), free.left(), TABLE, "gauche (lacet " + yaw + ")");
			assertVec(vanilla.up(), free.up(), EXACT, "haut (lacet " + yaw + ")");
		}
	}

	@Test
	void networkQuaternionsAreValidated() {
		Quaterniond dest = new Quaterniond(0.1, 0.2, 0.3, 0.9).normalize();
		Quaterniond before = new Quaterniond(dest);
		assertNull(BodyOrientation.sanitize(Double.NaN, 0.0, 0.0, 1.0, dest), "NaN refusé");
		assertNull(BodyOrientation.sanitize(0.0, Double.POSITIVE_INFINITY, 0.0, 1.0, dest), "infini refusé");
		assertNull(BodyOrientation.sanitize(0.0, 0.0, 0.0, 0.5, dest), "|q| = 0,5 refusé");
		assertNull(BodyOrientation.sanitize(0.0, 0.0, 0.0, 2.0, dest), "|q| = 2 refusé");
		assertEquals(before, dest, "destination inchangée après un refus");
		Quaterniond accepted = BodyOrientation.sanitize(0.0, 0.0, 1.05 * Math.sin(0.3), 1.05 * Math.cos(0.3), dest);
		assertNotNull(accepted, "|q| = 1,05 accepté");
		assertEquals(1.0, accepted.lengthSquared(), 1.0e-12, "normalisé");
		assertEquals(Math.sin(0.3), accepted.z, 1.0e-12);
	}
}
