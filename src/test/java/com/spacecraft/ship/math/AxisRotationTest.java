package com.spacecraft.ship.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Rotation;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

class AxisRotationTest {
	@Test
	void twentyFourDistinctRotations() {
		assertEquals(24, AxisRotation.ALL.size());
		Set<String> seen = new HashSet<>();
		for (AxisRotation rotation : AxisRotation.ALL) {
			seen.add(rotation.toString());
		}
		assertEquals(24, seen.size());
	}

	@Test
	void eachRotationIsItsOwnNearestAndMatchesItsQuaternion() {
		for (AxisRotation rotation : AxisRotation.ALL) {
			Quaterniond q = rotation.toQuaternion();
			assertSame(rotation, AxisRotation.nearest(q));
			// Une petite perturbation ramène à la même rotation.
			Quaterniond perturbed = new Quaterniond().rotationXYZ(0.2, -0.15, 0.1).mul(q);
			assertSame(rotation, AxisRotation.nearest(perturbed));
			// Cohérence matrice entière / quaternion.
			for (Direction direction : Direction.values()) {
				Vector3d v = q.transform(new Vector3d(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
				BlockPos expected = rotation.apply(direction.getStepX(), direction.getStepY(), direction.getStepZ());
				assertEquals(expected.getX(), v.x, 1.0e-9);
				assertEquals(expected.getY(), v.y, 1.0e-9);
				assertEquals(expected.getZ(), v.z, 1.0e-9);
			}
		}
	}

	@Test
	void yawRotationsMatchVanilla() {
		// +90° autour de +Y (main droite) : l'est (+X) part vers le nord (−Z), soit un quart de tour
		// anti-horaire vu du dessus.
		AxisRotation quarter = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2));
		assertEquals(Direction.NORTH, quarter.apply(Direction.EAST));
		assertSame(Rotation.COUNTERCLOCKWISE_90, quarter.asYawRotation());
		assertSame(Rotation.NONE, AxisRotation.IDENTITY.asYawRotation());
		assertSame(Rotation.CLOCKWISE_180, AxisRotation.nearest(new Quaterniond().rotationY(Math.PI)).asYawRotation());
		assertNull(AxisRotation.nearest(new Quaterniond().rotationX(Math.PI / 2)).asYawRotation());
	}
}
