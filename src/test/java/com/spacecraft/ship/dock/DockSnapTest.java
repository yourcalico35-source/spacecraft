package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import net.minecraft.core.Direction;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Recalage d'un connecteur au verrouillage (P8_DESIGN §5.5, étape B4) : rotation la plus courte qui oppose exactement les
 * normales, roulis arrondi au multiple de 90° sous 5° (lien axial), au-delà roulis conservé.
 */
class DockSnapTest {
	private static final double EPS = 1.0e-9;

	private static Vector3d axis(Direction direction) {
		return new Vector3d(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}

	@Test
	void normalsBecomeExactlyOpposed() {
		Random random = new Random(3);
		for (int trial = 0; trial < 200; trial++) {
			Direction movedFacing = Direction.values()[random.nextInt(6)];
			Direction fixedFacing = Direction.values()[random.nextInt(6)];
			Quaterniond fixed = new Quaterniond().rotationXYZ(random.nextDouble() * 6, random.nextDouble() * 6, random.nextDouble() * 6);
			// Grille déplacée presque alignée (à moins de 15°), avec un roulis quelconque.
			Vector3d targetNormal = fixed.transform(axis(fixedFacing)).negate();
			Quaterniond aligned = new Quaterniond(DockSnap.shortestArc(axis(movedFacing), targetNormal));
			Quaterniond roll = new Quaterniond().fromAxisAngleRad(targetNormal, random.nextDouble() * 6.28);
			Vector3d tiltAxis = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
			Quaterniond tilt = new Quaterniond().fromAxisAngleRad(tiltAxis, Math.toRadians(random.nextDouble() * 14));
			Quaterniond moved = new Quaterniond(tilt).mul(roll).mul(aligned).normalize();
			DockSnap.Result result = DockSnap.snap(moved, movedFacing, fixed, fixedFacing, 5.0);
			Vector3d movedNormal = result.rotation().transform(axis(movedFacing));
			assertEquals(-1.0, movedNormal.dot(fixed.transform(axis(fixedFacing))), EPS, "normales opposées (essai " + trial + ")");
		}
	}

	@Test
	void smallRollSnapsToAxial() {
		Quaterniond fixed = new Quaterniond().rotationY(0.4);
		// Connecteur déplacé face au sud contre un connecteur fixe face au nord, roulis de 3° autour de la normale.
		Quaterniond moved = new Quaterniond(fixed).mul(new Quaterniond().rotationZ(Math.toRadians(3.0)));
		DockSnap.Result result = DockSnap.snap(moved, Direction.SOUTH, fixed, Direction.NORTH, 5.0);
		assertTrue(result.axial());
		assertNotNull(result.relative());
		Quaterniond relative = new Quaterniond(fixed).conjugate().mul(result.rotation());
		assertEquals(1.0, Math.abs(relative.dot(result.relative().toQuaternion())), EPS, "orientation relative axiale exacte");
		assertEquals(Direction.NORTH.getOpposite(), result.relative().apply(Direction.SOUTH));
	}

	@Test
	void largeRollIsKeptAndShortestRotationIsUsed() {
		Quaterniond fixed = new Quaterniond();
		Quaterniond moved = new Quaterniond().rotationZ(Math.toRadians(30.0));
		DockSnap.Result result = DockSnap.snap(moved, Direction.SOUTH, fixed, Direction.NORTH, 5.0);
		assertFalse(result.axial());
		// Les normales étaient déjà opposées : aucune correction, le roulis de 30° reste.
		assertEquals(1.0, Math.abs(result.rotation().dot(moved)), EPS);
		// Normale à 10° : correction de 10° exactement (rotation la plus courte).
		Quaterniond tilted = new Quaterniond().rotationX(Math.toRadians(10.0));
		DockSnap.Result corrected = DockSnap.snap(tilted, Direction.SOUTH, fixed, Direction.NORTH, 5.0);
		double angle = 2.0 * Math.acos(Math.min(1.0, Math.abs(new Quaterniond(corrected.rotation()).dot(tilted))));
		assertEquals(Math.toRadians(10.0), angle, 1.0e-9);
		assertTrue(corrected.axial(), "sans roulis, l'orientation corrigée est axiale");
	}
}
