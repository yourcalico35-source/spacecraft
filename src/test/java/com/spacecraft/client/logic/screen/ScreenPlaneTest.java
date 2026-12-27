package com.spacecraft.client.logic.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.logic.screen.ScreenSize;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Plan du texte des trois écrans dans les 24 orientations : sur la dalle (3,52 px devant le dos), un pixel de cadre autour, lu de gauche à
 * droite et de haut en bas par qui regarde la face avant, donc jamais en miroir ; vu de face seulement.
 */
class ScreenPlaneTest {
	private static final double EPSILON = 1.0e-5;
	private static final BlockPos MAIN = new BlockPos(100, 64, -200);

	private static Vec3 at(Matrix4f matrix, float x, float y, float z) {
		Vector3f point = matrix.transformPosition(new Vector3f(x, y, z));
		return new Vec3(point.x, point.y, point.z);
	}

	private static double along(Vec3 vector, Direction direction) {
		return vector.x * direction.getStepX() + vector.y * direction.getStepY() + vector.z * direction.getStepZ();
	}

	private static Vec3 cross(Direction a, Direction b) {
		return new Vec3(a.getStepX(), a.getStepY(), a.getStepZ()).cross(new Vec3(b.getStepX(), b.getStepY(), b.getStepZ()));
	}

	@Test
	void textLiesOnTheSlabInEveryOrientation() {
		Vec3 origin = Vec3.atLowerCornerOf(MAIN);
		for (ScreenSize size : ScreenSize.values()) {
			Footprint footprint = size.spec().footprint();
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				String label = size + " " + orientation.getSerializedName();
				ScreenPlane plane = ScreenPlane.of(size, orientation, MAIN);
				Matrix4f matrix = plane.matrix(origin);
				Direction front = orientation.north();
				Direction up = orientation.up();
				AABB cells = null;
				for (int part = 0; part < footprint.parts(); part++) {
					AABB box = new AABB(footprint.cell(MAIN, orientation, part)).move(origin.scale(-1.0));
					cells = cells == null ? box : cells.minmax(box);
				}
				Vec3 corner = at(matrix, 0.0F, 0.0F, 0.0F);
				Vec3 opposite = at(matrix, size.width(), size.height(), 0.0F);
				// Celui qui lit regarde vers −avant : sa droite est −avant × haut.
				Vec3 right = cross(front.getOpposite(), up);
				Vec3 across = opposite.subtract(corner);
				assertEquals(size.width() / 96.0, across.dot(right), EPSILON, label + " : de gauche à droite");
				assertEquals(-size.height() / 96.0, along(across, up), EPSILON, label + " : de haut en bas");
				assertEquals(0.0, along(across, front), EPSILON, label + " : dans le plan de la dalle");
				assertEquals(1.0 / 96.0, along(at(matrix, 0.0F, 0.0F, 1.0F).subtract(corner), front), EPSILON, label + " : la profondeur va vers le lecteur");
				Vec3 center = corner.add(opposite).scale(0.5);
				assertEquals(3.52 / 16.0, along(center.subtract(cells.getCenter()), front) + 0.5, EPSILON, label + " : devant la dalle");
				assertEquals(0.0, along(center.subtract(cells.getCenter()), up), EPSILON, label + " : centré en hauteur");
				assertEquals(0.0, center.subtract(cells.getCenter()).dot(right), EPSILON, label + " : centré en largeur");
				assertTrue(plane.center().distanceTo(center.add(origin)) < EPSILON, label + " : centre");
				assertTrue(plane.bounds().contains(corner.add(origin)) && plane.bounds().contains(opposite.add(origin)), label + " : boîte");
				Vec3 ahead = plane.center().add(front.getStepX() * 5.0, front.getStepY() * 5.0, front.getStepZ() * 5.0);
				Vec3 behind = plane.center().add(front.getStepX() * -5.0, front.getStepY() * -5.0, front.getStepZ() * -5.0);
				assertTrue(plane.isFacing(ahead), label + " : vu de face");
				assertFalse(plane.isFacing(behind), label + " : pas vu de dos");
			}
		}
	}
}
