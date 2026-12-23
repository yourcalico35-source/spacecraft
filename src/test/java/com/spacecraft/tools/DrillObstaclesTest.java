package com.spacecraft.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Obstacles de la foreuse de vaisseau ({@link ShipDrill.Obstacles}, revue I3 du 2026-12-16) : les paires obstacle × candidate
 * écartées sans {@code VoxelShape#clip} (obstacle au-delà de la candidate, autre colonne d'une zone alignée) ne changent aucun
 * résultat : comparaison avec le test complet (chaque obstacle, segment de la face avant au centre de la candidate) pour des têtes
 * alignées dans les six directions, des têtes tournées au hasard, des quarts de tour exacts (composantes d'environ 6e-17) et des
 * roulis autour de l'axe de la tête, avec des formes pleines, des dalles, des poteaux et des formes plus hautes qu'un bloc.
 */
class DrillObstaclesTest {
	private static final double HALF_WIDTH = 1.5;
	private static final double DEPTH = 2.0;
	private static final VoxelShape[] SHAPES = {
		Shapes.block(),
		Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0),
		Shapes.box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0),
		Shapes.box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625),
		Shapes.box(0.0, 0.0, 0.0, 0.1875, 1.0, 1.0),
		Shapes.box(0.8125, 0.0, 0.0, 1.0, 1.0, 1.0)
	};

	@Test
	void alignedHeadsMatchTheFullTest() {
		Random random = new Random(20261216L);
		BlockPos tool = new BlockPos(7, 64, -12);
		for (Direction facing : Direction.values()) {
			ToolVolume.DrillBox zone = ToolVolume.drillBox(tool, facing, HALF_WIDTH, DEPTH);
			for (int round = 0; round < 200; round++) {
				compare(zone, random, facing + " #" + round);
			}
		}
	}

	@Test
	void rotatedHeadsMatchTheFullTest() {
		Random random = new Random(45L);
		BlockPos tool = new BlockPos(0, 0, 0);
		Vec3 origin = new Vec3(3.25, 70.0, -8.5);
		for (int round = 0; round < 400; round++) {
			Quaterniond rotation = new Quaterniond().rotateXYZ(random.nextDouble() * Math.PI, random.nextDouble() * Math.PI, random.nextDouble() * Math.PI);
			Direction facing = Direction.values()[random.nextInt(6)];
			ToolVolume.DrillBox zone = ToolVolume.drillBox(tool, facing, HALF_WIDTH, DEPTH)
				.transformed(point -> rotate(rotation, point).add(origin), direction -> rotate(rotation, direction));
			compare(zone, random, "tournée #" + round);
		}
	}

	/**
	 * Quart de tour exact (revue M-d) : les composantes nulles de l'axe valent environ 6e-17 ; la zone est reconnue alignée et le
	 * filtre par colonne s'applique, sans changer aucune réponse.
	 */
	@Test
	void exactQuarterTurnsMatchTheFullTest() {
		Random random = new Random(90L);
		Vec3 origin = new Vec3(-4.0, 65.0, 11.0);
		for (Direction facing : Direction.values()) {
			for (Quaterniond rotation : List.of(new Quaterniond().rotateY(Math.PI / 2), new Quaterniond().rotateX(-Math.PI / 2),
				new Quaterniond().rotateZ(Math.PI), new Quaterniond().rotateY(Math.PI / 2).rotateX(Math.PI / 2))) {
				ToolVolume.DrillBox zone = ToolVolume.drillBox(BlockPos.ZERO, facing, HALF_WIDTH, DEPTH)
					.transformed(point -> rotate(rotation, point).add(origin), direction -> rotate(rotation, direction));
				assertTrue(Math.abs(Math.abs(zone.axis().x) + Math.abs(zone.axis().y) + Math.abs(zone.axis().z) - 1.0) < 1.0e-12,
					"axe d'un quart de tour : " + zone.axis());
				for (int round = 0; round < 50; round++) {
					compare(zone, random, facing + " quart de tour #" + round);
				}
			}
		}
	}

	/** Roulis autour de l'axe de la tête (revue M-d) : axe inchangé, donc aligné ; section de la zone tournée. */
	@Test
	void rollAroundAnAlignedAxisMatchesTheFullTest() {
		Random random = new Random(7L);
		Vec3 origin = new Vec3(0.5, 80.25, -3.75);
		for (Direction facing : Direction.values()) {
			for (double angle : new double[] {0.3, Math.PI / 4, 1.1, 2.0}) {
				Vec3 unit = facing.getUnitVec3();
				Quaterniond rotation = new Quaterniond().rotateAxis(angle, unit.x, unit.y, unit.z);
				ToolVolume.DrillBox zone = ToolVolume.drillBox(BlockPos.ZERO, facing, HALF_WIDTH, DEPTH)
					.transformed(point -> rotate(rotation, point).add(origin), direction -> rotate(rotation, direction));
				for (int round = 0; round < 50; round++) {
					compare(zone, random, facing + " roulis " + angle + " #" + round);
				}
			}
		}
	}

	@Test
	void wallInFrontHidesEverythingBehindIt() {
		ToolVolume.DrillBox zone = ToolVolume.drillBox(BlockPos.ZERO, Direction.EAST, HALF_WIDTH, DEPTH);
		ShipDrill.Obstacles obstacles = new ShipDrill.Obstacles(zone);
		for (int y = -1; y <= 1; y++) {
			for (int z = -1; z <= 1; z++) {
				obstacles.add(new BlockPos(1, y, z), Shapes.block());
			}
		}
		for (int y = -1; y <= 1; y++) {
			for (int z = -1; z <= 1; z++) {
				assertFalse(obstacles.reachable(new BlockPos(2, y, z)), "derrière le mur : " + y + ", " + z);
			}
		}
		ShipDrill.Obstacles behind = new ShipDrill.Obstacles(zone);
		behind.add(new BlockPos(2, 0, 0), Shapes.block());
		assertTrue(behind.reachable(new BlockPos(1, 0, 0)), "obstacle derrière la candidate");
		assertTrue(behind.reachable(new BlockPos(2, 1, 0)), "obstacle d'une autre colonne");
	}

	/** Obstacles et candidates tirés au hasard parmi les cases de la zone, réponses comparées au test complet. */
	private static void compare(ToolVolume.DrillBox zone, Random random, String label) {
		List<BlockPos> cells = new ArrayList<>(zone.cells());
		ShipDrill.Obstacles obstacles = new ShipDrill.Obstacles(zone);
		List<BlockPos> walls = new ArrayList<>();
		List<VoxelShape> shapes = new ArrayList<>();
		List<BlockPos> candidates = new ArrayList<>();
		for (BlockPos cell : cells) {
			if (random.nextInt(3) == 0) {
				VoxelShape shape = SHAPES[random.nextInt(SHAPES.length)];
				obstacles.add(cell, shape);
				walls.add(cell);
				shapes.add(shape);
			} else {
				candidates.add(cell);
			}
		}
		for (BlockPos cell : candidates) {
			assertEquals(fullTest(zone, cell, walls, shapes), obstacles.reachable(cell), label + " : " + cell);
		}
	}

	/** Test complet, sans rien écarter : la version d'avant la revue. */
	private static boolean fullTest(ToolVolume.DrillBox zone, BlockPos cell, List<BlockPos> walls, List<VoxelShape> shapes) {
		Vec3 center = Vec3.atCenterOf(cell);
		double along = center.subtract(zone.front()).dot(zone.axis());
		if (!(along > 0.0)) {
			return true;
		}
		Vec3 start = center.subtract(zone.axis().scale(along));
		for (int i = 0; i < walls.size(); i++) {
			if (shapes.get(i).clip(start, center, walls.get(i)) != null) {
				return false;
			}
		}
		return true;
	}

	private static Vec3 rotate(Quaterniond rotation, Vec3 vector) {
		Vector3d rotated = rotation.transform(new Vector3d(vector.x, vector.y, vector.z));
		return new Vec3(rotated.x, rotated.y, rotated.z);
	}
}
