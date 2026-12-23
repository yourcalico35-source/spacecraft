package com.spacecraft.ship.physics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

class MassPropertiesTest {
	private static final double EPS = 1.0e-9;

	/** Inertie d'une boîte pleine homogène [min, max] autour d'un point, par Huygens. */
	private static Matrix3d boxInertia(double mass, double x0, double y0, double z0, double x1, double y1, double z1, Vector3d about) {
		double lx = x1 - x0, ly = y1 - y0, lz = z1 - z0;
		Vector3d d = new Vector3d((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2).sub(about);
		Matrix3d own = new Matrix3d().scaling(mass * (ly * ly + lz * lz) / 12, mass * (lx * lx + lz * lz) / 12, mass * (lx * lx + ly * ly) / 12);
		double dd = d.lengthSquared();
		Matrix3d shift = new Matrix3d(
			dd - d.x * d.x, -d.x * d.y, -d.x * d.z,
			-d.y * d.x, dd - d.y * d.y, -d.y * d.z,
			-d.z * d.x, -d.z * d.y, dd - d.z * d.z).scale(mass);
		return own.add(shift);
	}

	private static void assertMatrixEquals(Matrix3d expected, Matrix3d actual) {
		for (int col = 0; col < 3; col++) {
			for (int row = 0; row < 3; row++) {
				assertEquals(expected.get(col, row), actual.get(col, row), 1.0e-6, "élément (" + row + "," + col + ")");
			}
		}
	}

	@Test
	void cubeMatchesSolidCube() {
		MassProperties props = new MassProperties();
		int n = 3;
		double m = 2.0;
		for (int x = 0; x < n; x++) {
			for (int y = 0; y < n; y++) {
				for (int z = 0; z < n; z++) {
					props.add(x, y, z, m);
				}
			}
		}
		double total = m * n * n * n;
		assertEquals(total, props.mass(), EPS);
		Vector3d c = props.centerOfMass(new Vector3d());
		assertEquals(1.5, c.x, EPS);
		assertEquals(1.5, c.y, EPS);
		assertEquals(1.5, c.z, EPS);
		// Cube plein de côté L : I = M·L²/6 sur chaque axe, produits d'inertie nuls.
		Matrix3d expected = new Matrix3d().scaling(total * n * n / 6.0);
		assertMatrixEquals(expected, props.inertiaAboutCenterOfMass(new Matrix3d()));
	}

	@Test
	void lShapeMatchesComposedBoxes() {
		MassProperties props = new MassProperties();
		double m = 500.0;
		// Barre A : x ∈ [0,3], y ∈ [0,1] ; barre B : x ∈ [0,1], y ∈ [1,3] (z ∈ [0,1]).
		props.add(0, 0, 0, m);
		props.add(1, 0, 0, m);
		props.add(2, 0, 0, m);
		props.add(0, 1, 0, m);
		props.add(0, 2, 0, m);

		Vector3d c = props.centerOfMass(new Vector3d());
		assertEquals(1.1, c.x, EPS);
		assertEquals(1.1, c.y, EPS);
		assertEquals(0.5, c.z, EPS);

		Matrix3d expected = boxInertia(3 * m, 0, 0, 0, 3, 1, 1, c).add(boxInertia(2 * m, 0, 1, 0, 1, 3, 1, c));
		Matrix3d actual = props.inertiaAboutCenterOfMass(new Matrix3d());
		assertMatrixEquals(expected, actual);
		// Le L est dans le plan z : produit d'inertie xy non nul, xz et yz nuls.
		assertEquals(0.0, actual.m02, 1.0e-6);
		assertEquals(0.0, actual.m12, 1.0e-6);
	}

	@Test
	void removeRestoresPreviousState() {
		MassProperties props = new MassProperties();
		props.add(0, 0, 0, 1000);
		props.add(4, 0, 0, 1000);
		Matrix3d before = props.inertiaAboutCenterOfMass(new Matrix3d());
		props.add(2, 5, -3, 3300);
		props.remove(2, 5, -3, 3300);
		assertEquals(2000, props.mass(), EPS);
		assertMatrixEquals(before, props.inertiaAboutCenterOfMass(new Matrix3d()));
		props.remove(0, 0, 0, 1000);
		props.remove(4, 0, 0, 1000);
		assertEquals(0, props.mass(), 0.0);
		assertEquals(0, props.blockCount());
	}
}
