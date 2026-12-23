package com.spacecraft.content.block.door;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Formes du rideau (HANGAR_SHUTTER_DESIGN, décision 1) : panneau de 4/16 sur l'axe de la normale et plein ailleurs pour chaque
 * orientation ; contours par avancement, depuis le côté du caisson ; même instance de collision pour les quatre avancements ;
 * {@code down_z} est le repère du modèle (panneau z 6..10, rideau qui descend depuis le haut de la case).
 */
class HangarShutterShapesTest {
	private static final double EPS = 1.0e-9;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static double min(AABB box, Direction.Axis axis) {
		return switch (axis) {
			case X -> box.minX;
			case Y -> box.minY;
			case Z -> box.minZ;
		};
	}

	private static double max(AABB box, Direction.Axis axis) {
		return switch (axis) {
			case X -> box.maxX;
			case Y -> box.maxY;
			case Z -> box.maxZ;
		};
	}

	@Test
	void collisionIsTheWholePanelOnTheNormal() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			VoxelShape shape = ShutterShapes.collision(orientation);
			assertEquals(1, shape.toAabbs().size(), orientation + " : une seule boîte");
			AABB box = shape.bounds();
			for (Direction.Axis axis : Direction.Axis.values()) {
				boolean normal = axis == orientation.normal();
				assertEquals(normal ? 6.0 / 16.0 : 0.0, min(box, axis), EPS, orientation + " min " + axis);
				assertEquals(normal ? 10.0 / 16.0 : 1.0, max(box, axis), EPS, orientation + " max " + axis);
			}
		}
	}

	@Test
	void sameCollisionInstanceForEveryExtent() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			assertSame(ShutterShapes.collision(orientation), ShutterShapes.collision(orientation));
			assertSame(ShutterShapes.collision(orientation), ShutterShapes.outline(orientation, 4), orientation + " : contour plein = collision");
		}
	}

	@Test
	void outlinesGrowFromTheCaissonSide() {
		for (ShutterOrientation orientation : ShutterOrientation.values()) {
			Direction exit = orientation.exit();
			Direction.Axis along = exit.getAxis();
			for (int extent = 1; extent <= 4; extent++) {
				AABB box = ShutterShapes.outline(orientation, extent).bounds();
				double length = extent / 4.0;
				assertEquals(length, max(box, along) - min(box, along), EPS, orientation + " extent " + extent + " : longueur");
				if (exit.getAxisDirection() == Direction.AxisDirection.POSITIVE) {
					assertEquals(0.0, min(box, along), EPS, orientation + " : collé au caisson (côté négatif)");
				} else {
					assertEquals(1.0, max(box, along), EPS, orientation + " : collé au caisson (côté positif)");
				}
				assertEquals(6.0 / 16.0, min(box, orientation.normal()), EPS);
				assertEquals(10.0 / 16.0, max(box, orientation.normal()), EPS);
				assertEquals(0.0, min(box, orientation.width()), EPS);
				assertEquals(1.0, max(box, orientation.width()), EPS);
			}
			assertSame(ShutterShapes.outline(orientation, 1), ShutterShapes.outline(orientation, 0), "avancement borné");
		}
	}

	@Test
	void downZIsTheModelFrame() {
		AABB panel = ShutterShapes.collision(ShutterOrientation.DOWN_Z).bounds();
		assertEquals(new AABB(0.0, 0.0, 6.0 / 16.0, 1.0, 1.0, 10.0 / 16.0), panel);
		AABB first = ShutterShapes.outline(ShutterOrientation.DOWN_Z, 1).bounds();
		assertEquals(new AABB(0.0, 12.0 / 16.0, 6.0 / 16.0, 1.0, 1.0, 10.0 / 16.0), first);
		assertTrue(ShutterShapes.outline(ShutterOrientation.UP_X, 2).bounds().maxY <= 0.5 + EPS, "sortie vers le haut : part du bas");
	}
}
