package com.spacecraft.content.block.armor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.junit.jupiter.api.Test;

/**
 * Orientations des formes (ARMOR_SHAPES_DESIGN, décision 2, §9) : 24 rotations distinctes, identité d'ordinal 0, forme
 * canonique idempotente et géométriquement équivalente, tailles des classes, loi de composition, rotations et miroirs exacts
 * sur la géométrie, pose automatique sur les 24 cas, quart de tour de l'outil.
 */
class ShapeOrientationTest {
	@Test
	void twentyFourDistinctRotationsWithIdentityFirst() {
		assertEquals(24, ShapeOrientation.values().length);
		assertSame(AxisRotation.IDENTITY, ShapeOrientation.NORTH_UP.rotation());
		assertEquals(0, ShapeOrientation.NORTH_UP.ordinal());
		Set<AxisRotation> rotations = new HashSet<>();
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			assertTrue(rotations.add(orientation.rotation()), "rotation en double : " + orientation);
			assertSame(orientation, ShapeOrientation.of(orientation.rotation()));
			assertEquals(orientation.north(), orientation.rotation().apply(Direction.NORTH));
			assertEquals(orientation.up(), orientation.rotation().apply(Direction.UP));
			assertEquals(orientation.north().getSerializedName() + "_" + orientation.up().getSerializedName(), orientation.getSerializedName());
		}
	}

	@Test
	void canonicalIsIdempotentEquivalentAndClassSizesMatch() {
		Map<ArmorShape, Integer> expected = Map.ofEntries(Map.entry(ArmorShape.SLOPE_1X1, 12), Map.entry(ArmorShape.CORNER, 8),
			Map.entry(ArmorShape.INV_CORNER, 8), Map.entry(ArmorShape.HALF_BLOCK, 6), Map.entry(ArmorShape.SLOPE_2X1_BASE, 24),
			Map.entry(ArmorShape.SLOPE_2X1_TIP, 24), Map.entry(ArmorShape.CORNER_2X1_BASE, 24), Map.entry(ArmorShape.CORNER_2X1_TIP, 24),
			Map.entry(ArmorShape.INV_CORNER_2X1_BASE, 24), Map.entry(ArmorShape.INV_CORNER_2X1_TIP, 24), Map.entry(ArmorShape.SLOPED_CORNER, 24),
			Map.entry(ArmorShape.INV_SLOPED_CORNER, 24));
		for (ArmorShape shape : ArmorShape.values()) {
			Set<ShapeOrientation> canonical = new TreeSet<>();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				ShapeOrientation c = shape.canonical(orientation);
				assertSame(c, shape.canonical(c), shape + " : forme canonique non idempotente");
				assertTrue(c.ordinal() <= orientation.ordinal());
				assertEquals(faces(shape.geometry(orientation)), faces(shape.geometry(c)), shape + " " + orientation + " ≠ " + c);
				canonical.add(c);
			}
			assertEquals(expected.get(shape), canonical.size(), shape + " : orientations distinctes");
			assertEquals(canonical.size(), shape.canonicalOrientations().size());
			assertEquals(24 / shape.symmetries().size(), canonical.size(), shape + " : taille des classes");
			// Deux orientations canoniques distinctes ont des géométries distinctes.
			Set<Set<Set<Long>>> geometries = new HashSet<>();
			for (ShapeOrientation c : canonical) {
				assertTrue(geometries.add(faces(shape.geometry(c))), shape + " : deux représentants de même géométrie");
			}
		}
	}

	@Test
	void compositionLaw() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			for (AxisRotation a : AxisRotation.ALL) {
				for (AxisRotation b : AxisRotation.ALL) {
					assertSame(orientation.then(a).then(b), orientation.then(b.compose(a)));
				}
			}
		}
	}

	/** Géométrie de l'état tourné = géométrie tournée, pour toute rotation et tout miroir. */
	@Test
	void rotationAndMirrorAreGeometricallyExact() {
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				Set<Set<Long>> original = faces(shape.geometry(orientation));
				for (AxisRotation rotation : AxisRotation.ALL) {
					ShapeOrientation turned = shape.canonical(orientation.then(rotation));
					assertEquals(ArmorShape.faceKeys(shape.geometry(orientation), rotation.matrix()), faces(shape.geometry(turned)),
						shape + " " + orientation + " par " + rotation);
				}
				for (Mirror mirror : Mirror.values()) {
					ShapeOrientation mirrored = shape.mirrored(orientation, mirror);
					assertEquals(ArmorShape.faceKeys(shape.geometry(orientation), ShapeOrientation.mirrorMatrix(mirror)), faces(shape.geometry(mirrored)),
						shape + " " + orientation + " miroir " + mirror);
					assertSame(mirrored, shape.canonical(mirrored));
				}
				assertTrue(!original.isEmpty());
			}
		}
	}

	/** Rotation vanilla autour de la verticale : la rotation axiale de lacet correspondante. */
	@Test
	void yawRotationsMatchVanilla() {
		for (Rotation rotation : Rotation.values()) {
			AxisRotation yaw = ShapeOrientation.yaw(rotation);
			for (Direction direction : Direction.values()) {
				assertEquals(rotation.rotate(direction), yaw.apply(direction), rotation + " " + direction);
			}
		}
	}

	/** Pose automatique : base et dos donnés, pour les 6 bases × 4 dos. */
	@Test
	void placementFromBaseAndBack() {
		int cases = 0;
		for (Direction base : Direction.values()) {
			for (Direction back : Direction.values()) {
				if (back.getAxis() == base.getAxis()) {
					continue;
				}
				ShapeOrientation orientation = ShapeOrientation.fromBaseAndBack(base, back);
				assertEquals(base, orientation.rotation().apply(Direction.DOWN));
				assertEquals(back, orientation.rotation().apply(Direction.NORTH));
				assertEquals(base, orientation.base());
				cases++;
			}
		}
		assertEquals(24, cases);
	}

	/** Quart de tour de l'outil : sens antihoraire vu depuis la pointe de l'axe, ordre 4, axe fixe. */
	@Test
	void quarterTurns() {
		assertEquals(Direction.NORTH, AxisRotation.quarterTurn(Direction.UP).apply(Direction.EAST));
		assertEquals(Direction.WEST, AxisRotation.quarterTurn(Direction.UP).apply(Direction.NORTH));
		for (Direction axis : Direction.values()) {
			AxisRotation q = AxisRotation.quarterTurn(axis);
			assertEquals(axis, q.apply(axis));
			assertSame(AxisRotation.IDENTITY, q.compose(q).compose(q).compose(q));
			assertSame(q.inverse(), AxisRotation.quarterTurn(axis.getOpposite()));
		}
		// Lacet et tangage engendrent les 24 rotations.
		Set<AxisRotation> reached = new HashSet<>();
		reached.add(AxisRotation.IDENTITY);
		boolean grew = true;
		while (grew) {
			grew = false;
			for (AxisRotation r : Set.copyOf(reached)) {
				grew |= reached.add(AxisRotation.quarterTurn(Direction.UP).compose(r));
				grew |= reached.add(AxisRotation.quarterTurn(Direction.EAST).compose(r));
			}
		}
		assertEquals(24, reached.size());
	}

	/** Faces de la géométrie (ensembles de sommets) : la géométrie exacte, non convexe comprise. */
	static Set<Set<Long>> faces(ShapeGeometry geometry) {
		return ArmorShape.faceKeys(geometry, null);
	}

	static Set<String> vertexSet(ShapeGeometry geometry) {
		Set<String> keys = new TreeSet<>();
		for (double[] v : geometry.vertices()) {
			keys.add(key(v));
		}
		return keys;
	}

	static String key(double[] v) {
		return Math.round(v[0] * 1024) + "," + Math.round(v[1] * 1024) + "," + Math.round(v[2] * 1024);
	}
}
