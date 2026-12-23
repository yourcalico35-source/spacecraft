package com.spacecraft.content.block.door;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.junit.jupiter.api.Test;

/**
 * Orientations de la porte de hangar à caisson (HANGAR_SHUTTER_DESIGN, décision 4) : 12 valeurs (6 sorties × 2 axes de normale),
 * noms {@code <sortie>_<axe>}, aller-retour avec les 24 orientations (chaque orientation à 12 valeurs a exactement deux
 * antécédents, l'un l'autre tournés d'un demi-tour autour de la sortie), rotations et miroirs.
 */
class ShutterOrientationTest {
	@Test
	void twelveOrientationsWithNames() {
		assertEquals(12, ShutterOrientation.values().length);
		Set<String> names = new HashSet<>();
		Set<String> pairs = new HashSet<>();
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			assertNotEquals(orientation.exit().getAxis(), orientation.normal(), orientation + " : sortie et normale de même axe");
			assertNotEquals(orientation.exit().getAxis(), orientation.width());
			assertNotEquals(orientation.normal(), orientation.width());
			assertEquals(orientation.exit().getSerializedName() + "_" + orientation.normal().getSerializedName(), orientation.getSerializedName());
			assertTrue(names.add(orientation.getSerializedName()));
			assertTrue(pairs.add(orientation.exit() + "/" + orientation.normal()));
			assertSame(orientation, ShutterOrientation.of(orientation.exit(), orientation.normal()));
		}
		assertEquals("down_z", ShutterOrientation.DOWN_Z.getSerializedName());
	}

	@Test
	void modelFrameIsDownZ() {
		assertSame(ShapeOrientation.NORTH_UP, ShutterOrientation.DOWN_Z.toShape());
		assertSame(ShutterOrientation.DOWN_Z, ShutterOrientation.of(ShapeOrientation.NORTH_UP));
	}

	@Test
	void roundTripTwelveAndTwentyFour() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			ShapeOrientation shape = orientation.toShape();
			assertSame(orientation, ShutterOrientation.of(shape), orientation + " : aller-retour");
			assertEquals(orientation.exit(), shape.base(), orientation + " : base = sortie");
			assertEquals(orientation.normal(), shape.north().getAxis(), orientation + " : dos sur l'axe de la normale");
		}
		for (ShapeOrientation shape : ShapeOrientation.values()) {
			ShutterOrientation reduced = ShutterOrientation.of(shape);
			// Le représentant et son demi-tour autour de la sortie se réduisent à la même orientation.
			AxisRotation quarter = AxisRotation.quarterTurn(shape.base());
			ShapeOrientation turned = shape.then(quarter).then(quarter);
			assertNotEquals(shape, turned);
			assertSame(reduced, ShutterOrientation.of(turned), shape + " : demi-tour autour de la sortie");
			assertTrue(reduced.toShape() == shape || reduced.toShape() == turned, shape + " : représentant hors de la classe");
		}
	}

	@Test
	void rotationsTurnTheExitAndTheNormal() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			Set<ShutterOrientation> reached = EnumSet.noneOf(ShutterOrientation.class);
			for (AxisRotation rotation : AxisRotation.ALL) {
				ShutterOrientation turned = orientation.rotated(rotation);
				assertEquals(rotation.apply(orientation.exit()), turned.exit(), orientation + " par " + rotation + " : sortie");
				assertEquals(rotation.apply(orientation.normal()), turned.normal(), orientation + " par " + rotation + " : normale");
				reached.add(turned);
			}
			assertEquals(12, reached.size(), orientation + " : toutes les orientations atteintes");
			assertSame(orientation, orientation.rotated(AxisRotation.IDENTITY));
			for (Rotation rotation : Rotation.values()) {
				assertEquals(rotation.rotate(orientation.exit()), orientation.rotated(rotation).exit(), orientation + " lacet " + rotation);
			}
		}
		// Même résultat depuis l'un ou l'autre antécédent à 24 valeurs.
		for (ShapeOrientation shape : ShapeOrientation.values()) {
			for (AxisRotation rotation : AxisRotation.ALL) {
				assertSame(ShutterOrientation.of(shape).rotated(rotation), ShutterOrientation.of(shape.then(rotation)), shape + " par " + rotation);
			}
		}
	}

	@Test
	void mirrorsReflectTheExitAndKeepTheNormalAxis() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			for (Mirror mirror : Mirror.values()) {
				ShutterOrientation mirrored = orientation.mirrored(mirror);
				assertEquals(mirror.mirror(orientation.exit()), mirrored.exit(), orientation + " miroir " + mirror);
				assertEquals(orientation.normal(), mirrored.normal());
				assertSame(orientation, mirrored.mirrored(mirror), "miroir involutif");
			}
		}
		assertSame(ShutterOrientation.SOUTH_X, ShutterOrientation.NORTH_X.mirrored(Mirror.LEFT_RIGHT));
		assertSame(ShutterOrientation.DOWN_Z, ShutterOrientation.DOWN_Z.mirrored(Mirror.FRONT_BACK));
		assertSame(Direction.WEST, ShutterOrientation.EAST_Y.mirrored(Mirror.FRONT_BACK).exit());
	}
}
