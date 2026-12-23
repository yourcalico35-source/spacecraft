package com.spacecraft.content.item;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.Direction;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Rotation à la Space Engineers (ARMOR_SHAPES_DESIGN, « Rotation à la Space Engineers ») : repère de la vue ramené à la grille, sens
 * des six touches (la position de la touche dit le mouvement de la face visible), compensation des paires, nombre d'appuis pour
 * atteindre une orientation, faces des blocs à orientation simple.
 */
class BuildRotationTest {
	/** Repère d'une caméra sans roulis (lacet vanilla : 0 = sud, 180 = nord ; tangage positif vers le bas). */
	private static AxisRotation frame(double yawDegrees, double pitchDegrees, AxisRotation previous) {
		double yaw = Math.toRadians(yawDegrees);
		double pitch = Math.toRadians(pitchDegrees);
		Vector3d forward = new Vector3d(-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch));
		Vector3d right = new Vector3d(-Math.cos(yaw), 0.0, -Math.sin(yaw));
		Vector3d up = new Vector3d(right).cross(forward).normalize();
		return BuildRotation.snap(right, up, new Vector3d(forward).negate(), previous);
	}

	private static Direction turned(AxisRotation frame, BuildRotation.Axis axis, boolean plus, Direction face) {
		return AxisRotation.quarterTurn(BuildRotation.turnAxis(frame, axis, plus)).apply(face);
	}

	@Test
	void frameFollowsTheViewAndSnapsToTheGrid() {
		AxisRotation north = frame(180.0, 10.0, null);
		assertEquals(Direction.UP, BuildRotation.plus(north, BuildRotation.Axis.YAW));
		assertEquals(Direction.WEST, BuildRotation.plus(north, BuildRotation.Axis.PITCH), "gauche d'un regard au nord : l'ouest");
		assertEquals(Direction.SOUTH, BuildRotation.plus(north, BuildRotation.Axis.ROLL), "arrière (vers l'œil) : le sud");

		AxisRotation east = frame(-90.0, 0.0, null);
		assertEquals(Direction.UP, BuildRotation.plus(east, BuildRotation.Axis.YAW));
		assertEquals(Direction.NORTH, BuildRotation.plus(east, BuildRotation.Axis.PITCH));
		assertEquals(Direction.WEST, BuildRotation.plus(east, BuildRotation.Axis.ROLL));

		// Plongée (70° vers le bas, tourné vers le nord) : le haut de l'écran est le nord, la vue remonte vers le haut.
		AxisRotation down = frame(180.0, 70.0, null);
		assertEquals(Direction.NORTH, BuildRotation.plus(down, BuildRotation.Axis.YAW));
		assertEquals(Direction.WEST, BuildRotation.plus(down, BuildRotation.Axis.PITCH));
		assertEquals(Direction.UP, BuildRotation.plus(down, BuildRotation.Axis.ROLL));

		// Roulis de la caméra de 90° (vol libre, vaisseau couché) : la droite de l'écran est le haut du monde.
		AxisRotation rolled = BuildRotation.snap(new Vector3d(0, 1, 0), new Vector3d(-1, 0, 0), new Vector3d(0, 0, 1), null);
		assertEquals(Direction.WEST, BuildRotation.plus(rolled, BuildRotation.Axis.YAW));
		assertEquals(Direction.DOWN, BuildRotation.plus(rolled, BuildRotation.Axis.PITCH));
	}

	/**
	 * Direction horizontale du regard dans la grille : l'avant de la caméra, y compris en forte plongée ou contre-plongée (lacet
	 * vanilla : 0 = sud, 90 = ouest, 180 = nord, 270 = est) ; dans un vaisseau tourné d'un quart de tour en lacet, la direction locale.
	 */
	@Test
	void horizontalLookFollowsTheYawEvenLookingStraightDown() {
		Map<Integer, Direction> byYaw = Map.of(0, Direction.SOUTH, 90, Direction.WEST, 180, Direction.NORTH, 270, Direction.EAST);
		for (Map.Entry<Integer, Direction> entry : byYaw.entrySet()) {
			for (double pitch : new double[] {0.0, 30.0, 80.0, 89.0, -30.0, -80.0, -89.0}) {
				assertEquals(entry.getValue(), BuildRotation.horizontalLook(frame(entry.getKey(), pitch, null)),
					"lacet " + entry.getKey() + ", tangage " + pitch);
			}
		}
		// Grille tournée de 90° en lacet (son est local regarde le nord du monde) : un regard vers le nord du monde est l'est local.
		AxisRotation world = frame(180.0, 75.0, null);
		AxisRotation yaw = AxisRotation.nearest(new org.joml.Quaterniond().rotationY(Math.PI / 2.0));
		assertEquals(Direction.NORTH, yaw.apply(Direction.EAST), "est local vers le nord du monde");
		assertEquals(Direction.EAST, BuildRotation.horizontalLook(yaw.inverse().compose(world)), "regard local");
	}

	@Test
	void hysteresisKeepsThePreviousFrameNearTheBoundary() {
		AxisRotation level = frame(180.0, 40.0, null);
		assertEquals(Direction.UP, BuildRotation.plus(level, BuildRotation.Axis.YAW));
		assertSame(level, frame(180.0, 47.0, level), "à 47°, le repère « à plat » reste");
		AxisRotation tipped = frame(180.0, 47.0, null);
		assertEquals(Direction.NORTH, BuildRotation.plus(tipped, BuildRotation.Axis.YAW), "sans repère précédent, 47° bascule");
		assertEquals(Direction.NORTH, BuildRotation.plus(frame(180.0, 60.0, level), BuildRotation.Axis.YAW), "à 60°, il bascule quand même");
		assertSame(tipped, frame(180.0, 43.0, tipped), "retour à 43° : le repère basculé reste");
	}

	@Test
	void keyPositionTellsHowTheVisibleFaceMoves() {
		// Regard au nord : face proche = sud, droite = est, gauche = ouest.
		AxisRotation north = frame(180.0, 0.0, null);
		assertEquals(Direction.EAST, turned(north, BuildRotation.Axis.YAW, true, Direction.SOUTH), "Page ↓ : face proche vers la droite");
		assertEquals(Direction.WEST, turned(north, BuildRotation.Axis.YAW, false, Direction.SOUTH), "Suppr : face proche vers la gauche");
		assertEquals(Direction.UP, turned(north, BuildRotation.Axis.PITCH, true, Direction.SOUTH), "Début : face proche vers le haut");
		assertEquals(Direction.DOWN, turned(north, BuildRotation.Axis.PITCH, false, Direction.SOUTH), "Fin : face proche vers le bas");
		assertEquals(Direction.WEST, turned(north, BuildRotation.Axis.ROLL, true, Direction.UP), "Inser : haut vers la gauche");
		assertEquals(Direction.EAST, turned(north, BuildRotation.Axis.ROLL, false, Direction.UP), "Page ↑ : haut vers la droite");
		// Regard à l'est : face proche = ouest, droite = sud.
		AxisRotation east = frame(-90.0, 0.0, null);
		assertEquals(Direction.SOUTH, turned(east, BuildRotation.Axis.YAW, true, Direction.WEST));
		assertEquals(Direction.UP, turned(east, BuildRotation.Axis.PITCH, true, Direction.WEST));
		assertEquals(Direction.NORTH, turned(east, BuildRotation.Axis.ROLL, true, Direction.UP));
	}

	@Test
	void pairsCompensate() {
		for (AxisRotation frame : new AxisRotation[] {frame(180.0, 0.0, null), frame(-90.0, 0.0, null), frame(30.0, 75.0, null)}) {
			for (BuildRotation.Axis axis : BuildRotation.Axis.values()) {
				AxisRotation plus = AxisRotation.quarterTurn(BuildRotation.turnAxis(frame, axis, true));
				AxisRotation minus = AxisRotation.quarterTurn(BuildRotation.turnAxis(frame, axis, false));
				assertSame(AxisRotation.IDENTITY, minus.compose(plus), axis + " : + puis − ne change rien");
			}
		}
	}

	/**
	 * Depuis n'importe quelle orientation, 18 des 24 sont à deux appuis au plus et les 6 autres (demi-tours autour d'une diagonale
	 * d'arête) à trois ; une forme symétrique a moins de classes, la pente ne demande jamais plus de deux appuis.
	 */
	@Test
	void pressesNeededToReachEveryOrientation() {
		AxisRotation frame = frame(180.0, 0.0, null);
		for (ShapeOrientation start : ShapeOrientation.values()) {
			Map<ShapeOrientation, Integer> depth = distances(frame, start, null);
			assertEquals(24, depth.size());
			assertEquals(18, depth.values().stream().filter(d -> d <= 2).count(), "à deux appuis depuis " + start);
			assertEquals(6, depth.values().stream().filter(d -> d == 3).count(), "à trois appuis depuis " + start);
		}
		for (ShapeOrientation start : ArmorShape.SLOPE_1X1.canonicalOrientations()) {
			Map<ShapeOrientation, Integer> depth = distances(frame, start, ArmorShape.SLOPE_1X1);
			assertEquals(ArmorShape.SLOPE_1X1.canonicalOrientations().size(), depth.size());
			assertEquals(2, depth.values().stream().mapToInt(Integer::intValue).max().orElseThrow(), "pente depuis " + start);
		}
	}

	private static Map<ShapeOrientation, Integer> distances(AxisRotation frame, ShapeOrientation start, ArmorShape shape) {
		Map<ShapeOrientation, Integer> depth = new EnumMap<>(ShapeOrientation.class);
		ArrayDeque<ShapeOrientation> queue = new ArrayDeque<>();
		ShapeOrientation first = shape == null ? start : shape.canonical(start);
		depth.put(first, 0);
		queue.add(first);
		while (!queue.isEmpty()) {
			ShapeOrientation current = queue.poll();
			for (BuildRotation.Axis axis : BuildRotation.Axis.values()) {
				for (boolean plus : new boolean[] {true, false}) {
					ShapeOrientation next = current.then(AxisRotation.quarterTurn(BuildRotation.turnAxis(frame, axis, plus)));
					if (shape != null) {
						next = shape.canonical(next);
					}
					if (!depth.containsKey(next)) {
						depth.put(next, depth.get(current) + 1);
						queue.add(next);
					}
				}
			}
		}
		return depth;
	}

	@Test
	void facingTurnsWithTheAxisOrIsRefused() {
		Set<Direction> all = EnumSet.allOf(Direction.class);
		Set<Direction> horizontal = EnumSet.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
		assertEquals(Direction.WEST, BuildRotation.rotateFacing(Direction.NORTH, Direction.UP, all));
		assertEquals(Direction.EAST, BuildRotation.rotateFacing(Direction.NORTH, Direction.DOWN, all));
		assertEquals(Direction.DOWN, BuildRotation.rotateFacing(Direction.NORTH, Direction.WEST, all));
		assertNull(BuildRotation.rotateFacing(Direction.NORTH, Direction.SOUTH, all), "le long de l'axe de la face : rien ne change");
		// Roue : la face de montage reste horizontale, seul le lacet agit.
		assertEquals(Direction.WEST, BuildRotation.rotateFacing(Direction.NORTH, Direction.UP, horizontal));
		assertNull(BuildRotation.rotateFacing(Direction.NORTH, Direction.WEST, horizontal), "basculement vers le bas refusé");
		assertNull(BuildRotation.rotateFacing(Direction.NORTH, Direction.NORTH, horizontal));
	}
}
