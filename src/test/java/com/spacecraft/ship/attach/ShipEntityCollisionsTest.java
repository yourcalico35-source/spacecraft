package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.UnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Entité hors vaisseau entre une coque penchée et les blocs du monde ({@link ShipEntityCollisions#keepOutOfWorld}) : elle n'entre ni dans
 * l'un ni dans l'autre, et avance le long des deux au lieu de rester figée.
 */
class ShipEntityCollisionsTest {
	static {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final BlockState STONE = Blocks.STONE.defaultBlockState();

	/** {@code Entity#collideBoundingBox} contre les blocs de {@code world}. */
	private static UnaryOperator<Vec3> terrain(ShipWorldShapesTest.World world, AABB box) {
		return movement -> {
			List<VoxelShape> shapes = new ArrayList<>();
			world.getBlockCollisions(null, box.expandTowards(movement)).forEach(shapes::add);
			Vec3 resolved = Vec3.ZERO;
			for (Direction.Axis axis : Direction.axisStepOrder(movement)) {
				double along = movement.get(axis);
				if (along != 0.0) {
					resolved = resolved.with(axis, Shapes.collide(axis, box.move(resolved), shapes, along));
				}
			}
			return resolved;
		};
	}

	/** Le vaisseau {@code storage} à la pose {@code pose}, comme pour une entité sans montée de marche. */
	private static UnaryOperator<Vec3> hull(ShipBlockStorage storage, ShipTransform pose, AABB box) {
		return movement -> {
			Vec3 local = pose.toLocalDir(movement);
			return ShipEntityCollisions.inWorld(pose, movement, local, ShipLocalCollider.collide(storage, pose.toLocalAabb(box), local, 0.0F, true).movement());
		};
	}

	private static ShipBlockStorage plate(int width, int height, int length) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < width; x++) {
			for (int y = 0; y < height; y++) {
				for (int z = 0; z < length; z++) {
					storage.setBlockState(x, y, z, STONE);
				}
			}
		}
		return storage;
	}

	private static ShipWorldShapesTest.World ground() {
		ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
		for (int x = -8; x <= 8; x++) {
			for (int z = -8; z <= 8; z++) {
				world.set(x, -1, z, STONE);
			}
		}
		return world;
	}

	/**
	 * Au sol, contre une coque penchée en surplomb de 1 à 75° : un pas de 0,2 vers elle et 0,1 le long avance de 0,1 le long, sans monter,
	 * sans entrer dans la coque ni dans le sol. Mur de biais (lacet) compris.
	 */
	@Test
	void anEntityWalksAlongAnOverhangingHull() {
		ShipBlockStorage wall = plate(1, 12, 24);
		List<String> stuck = new ArrayList<>();
		for (int yaw : new int[] {0, 25}) {
			for (int tilt = 1; tilt <= 75; tilt++) {
				// La coque se penche vers l'entité (vers -x en montant), qui est à l'ouest de sa face x = 0.
				Quaterniond rotation = new Quaterniond().rotationY(Math.toRadians(yaw)).rotateZ(Math.toRadians(tilt));
				ShipTransform pose = new ShipTransform(new Vector3d(), rotation, new Vector3d(0.0, 0.0, 12.0));
				AABB box = AttachFrames.box(0.6F, 1.8F, Vec3.ZERO);
				// Au contact : le coin le plus avancé vers la face, au ras d'elle.
				Vec3 out = pose.toWorldDir(new Vec3(-1.0, 0.0, 0.0));
				Vec3 level = new Vec3(out.x, 0.0, out.z).normalize();
				double gap = pose.toLocalAabb(box).maxX;
				box = box.move(level.scale((gap + 1.0E-6) / out.dot(level)));
				Vec3 along = new Vec3(-level.z, 0.0, level.x);
				Vec3 step = level.scale(-0.2).add(along.scale(0.1));
				UnaryOperator<Vec3> ships = hull(wall, pose, box);
				UnaryOperator<Vec3> world = terrain(ground(), box);
				Vec3 moved = ShipEntityCollisions.keepOutOfWorld(step, ships, world);
				AABB after = box.move(moved);
				assertTrue(ShipLocalCollider.isFree(wall, pose.toLocalAabb(after).deflate(1.0E-6)), "dans la coque à " + tilt + "°");
				assertTrue(after.minY >= -1.0E-7, "dans le sol à " + tilt + "°");
				if (Math.abs(moved.dot(along) - 0.1) > 1.0E-3 || Math.abs(moved.y) > 1.0E-6) {
					stuck.add(String.format(Locale.ROOT, "%d°/%d° : %.4f", tilt, yaw, moved.dot(along)));
				}
			}
		}
		assertTrue(stuck.isEmpty(), stuck.size() + " inclinaisons sur 150 sans les 0,1 bloc le long de la coque : " + stuck);
	}

	/** Un mur du monde en face : bloqué dans l'angle, il longe encore l'arête de la coque et du sol dans l'autre sens. */
	@Test
	void anEntityLeavesACornerOfHullAndWall() {
		ShipBlockStorage wall = plate(1, 12, 24);
		ShipWorldShapesTest.World world = ground();
		for (int x = -8; x <= 8; x++) {
			for (int y = 0; y <= 3; y++) {
				world.set(x, y, 1, STONE);
			}
		}
		for (int tilt : new int[] {10, 30, 50}) {
			ShipTransform pose = new ShipTransform(new Vector3d(), new Quaterniond().rotationZ(Math.toRadians(tilt)), new Vector3d(0.0, 0.0, 12.0));
			AABB box = AttachFrames.box(0.6F, 1.8F, new Vec3(0.0, 0.0, 0.69));
			box = box.move(-(pose.toLocalAabb(box).maxX + 1.0E-6) / Math.cos(Math.toRadians(tilt)), 0.0, 0.0);
			UnaryOperator<Vec3> terrain = terrain(world, box);
			Vec3 in = ShipEntityCollisions.keepOutOfWorld(terrain.apply(new Vec3(0.2, -0.08, 0.1)), hull(wall, pose, box), terrain);
			assertEquals(0.01, in.z, 1.0E-3, "contre le mur, à " + tilt + "°");
			assertEquals(0.0, in.y, 1.0E-6, "contre le sol, à " + tilt + "°");
			Vec3 away = ShipEntityCollisions.keepOutOfWorld(terrain.apply(new Vec3(0.2, -0.08, -0.1)), hull(wall, pose, box), terrain);
			assertEquals(-0.1, away.z, 1.0E-3, "en repartant, à " + tilt + "°");
		}
	}

	/**
	 * Dans l'angle d'une coque en surplomb, de biais, et d'un mur : la coque rabat le pas vers le mur et vers le sol à la fois ; ce qu'il a
	 * le long de la coque, en s'éloignant du mur, reste permis.
	 */
	@Test
	void anEntityBacksOutOfASlantedCorner() {
		ShipBlockStorage plate = plate(1, 12, 24);
		ShipWorldShapesTest.World world = ground();
		for (int z = -8; z <= 8; z++) {
			for (int y = 0; y <= 3; y++) {
				world.set(1, y, z, STONE);
			}
		}
		for (int yaw : new int[] {25, 45, 65}) {
			for (int tilt : new int[] {10, 25, 40, 60}) {
				Quaterniond rotation = new Quaterniond().rotationY(Math.toRadians(yaw)).rotateZ(Math.toRadians(tilt));
				AABB box = AttachFrames.box(0.6F, 1.8F, new Vec3(0.7 - 1.0E-6, 0.0, 0.5));
				ShipTransform pose = new ShipTransform(new Vector3d(), rotation, new Vector3d(0.0, 0.0, 12.0));
				Vec3 out = pose.toWorldDir(new Vec3(-1.0, 0.0, 0.0));
				Vec3 level = new Vec3(out.x, 0.0, out.z).normalize();
				Vec3 shift = level.scale(-(pose.toLocalAabb(box).maxX + 1.0E-6) / out.dot(level));
				pose = new ShipTransform(new Vector3d(shift.x, shift.y, shift.z), rotation, new Vector3d(0.0, 0.0, 12.0));
				Vec3 along = new Vec3(level.z, 0.0, -level.x);
				along = along.x < 0.0 ? along : along.scale(-1.0);
				UnaryOperator<Vec3> terrain = terrain(world, box);
				Vec3 step = terrain.apply(level.scale(-0.3).add(along.scale(0.05)));
				Vec3 moved = ShipEntityCollisions.keepOutOfWorld(step, hull(plate, pose, box), terrain);
				assertEquals(step.dot(along), moved.dot(along), 1.0E-3, "le long de la coque, à " + tilt + "°, lacet " + yaw + "° : " + moved);
			}
		}
	}

	/** Coques, terrains et pas tirés au sort : jamais dans la coque ni dans un bloc du monde, jamais plus loin que voulu. */
	@Test
	void randomStepsStayOutOfHullAndTerrain() {
		Random random = new Random(20261225L);
		int deflected = 0;
		for (int trial = 0; trial < 4000; trial++) {
			ShipWorldShapesTest.World world = new ShipWorldShapesTest.World();
			ShipBlockStorage ship = new ShipBlockStorage();
			for (int i = 0; i < 30; i++) {
				world.set(random.nextInt(7) - 3, random.nextInt(7) - 3, random.nextInt(7) - 3, STONE);
				ship.setBlockState(random.nextInt(7) - 3, random.nextInt(7) - 3, random.nextInt(7) - 3, STONE);
			}
			ShipTransform pose = new ShipTransform(new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()),
				new Quaterniond().rotationXYZ(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()), new Vector3d());
			AABB box = AttachFrames.box(0.6F, 1.8F, new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()));
			if (!world.noCollision(box) || !ShipLocalCollider.isFree(ship, pose.toLocalAabb(box))) {
				continue;
			}
			for (int tick = 0; tick < 10; tick++) {
				Vec3 step = new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).scale(0.3);
				UnaryOperator<Vec3> ships = hull(ship, pose, box);
				UnaryOperator<Vec3> terrain = terrain(world, box);
				Vec3 moved = ShipEntityCollisions.keepOutOfWorld(terrain.apply(step), ships, terrain);
				deflected += moved.equals(terrain.apply(step)) ? 0 : 1;
				assertFalse(moved.length() > step.length() + 1.0E-6, "essai " + trial + " : plus loin que voulu");
				box = box.move(moved);
				assertTrue(world.noCollision(box.deflate(1.0E-6)), "essai " + trial + " : dans un bloc du monde");
				assertTrue(ShipLocalCollider.isFree(ship, pose.toLocalAabb(box).deflate(1.0E-6)), "essai " + trial + " : dans la coque");
			}
		}
		assertTrue(deflected > 500, deflected + " pas déviés");
	}
}
