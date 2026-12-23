package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Blocs du monde dans le repère local d'un vaisseau ({@link ShipWorldShapes}) et leur effet sur la physique du joueur
 * attaché : conversion exacte pour un vaisseau à plat (grille tout juste assemblée, quart de tour compris), englobante
 * sous 45° ; saut contre un mur du monde contigu au pont, chute sous un pont surélevé jusqu'au sol du monde, rejeu serveur.
 */
class ShipWorldShapesTest {
	// Avant les constantes de blocs : Gradle lance d'abord les classes qui ont échoué, et un bloc lu avant l'amorçage empoisonne la JVM.
	static {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	private static final Vec3 GRAVITY = new Vec3(0, -0.08, 0);

	/** Monde minimal : quelques blocs posés, de l'air ailleurs. */
	private static final class World implements CollisionGetter {
		private final Map<BlockPos, BlockState> blocks = new HashMap<>();
		private final WorldBorder border = new WorldBorder();

		World set(int x, int y, int z, BlockState state) {
			blocks.put(new BlockPos(x, y, z), state);
			return this;
		}

		@Override
		public WorldBorder getWorldBorder() {
			return border;
		}

		@Override
		public BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
			return this;
		}

		@Override
		public List<VoxelShape> getEntityCollisions(@Nullable Entity source, AABB testArea) {
			return List.of();
		}

		@Override
		public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
			return null;
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			return blocks.getOrDefault(pos, Blocks.AIR.defaultBlockState());
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return getBlockState(pos).getFluidState();
		}

		@Override
		public int getHeight() {
			return 384;
		}

		@Override
		public int getMinY() {
			return -64;
		}
	}

	/**
	 * Pose d'une grille assemblée avec l'origine locale au coin {@code origin} (monde) : bloc local {@code (x, y, z)} au bloc
	 * monde {@code origin + (x, y, z)}, centre de masse quelconque, tournée de {@code yawDegrees} autour de ce centre.
	 */
	private static ShipTransform pose(Vec3 origin, Vec3 centerOfMass, double yawDegrees) {
		Vector3d position = new Vector3d(origin.x + centerOfMass.x, origin.y + centerOfMass.y, origin.z + centerOfMass.z);
		return new ShipTransform(position, new Quaterniond().rotationY(Math.toRadians(yawDegrees)), new Vector3d(centerOfMass.x, centerOfMass.y,
			centerOfMass.z));
	}

	private static List<AABB> collect(ShipWorldShapes shapes, AABB area) {
		List<VoxelShape> out = new ArrayList<>();
		shapes.collect(area, out);
		List<AABB> boxes = new ArrayList<>();
		for (VoxelShape shape : out) {
			boxes.addAll(shape.toAabbs());
		}
		return boxes;
	}

	private static void assertBox(AABB expected, AABB actual) {
		assertEquals(expected.minX, actual.minX, 1.0e-9);
		assertEquals(expected.minY, actual.minY, 1.0e-9);
		assertEquals(expected.minZ, actual.minZ, 1.0e-9);
		assertEquals(expected.maxX, actual.maxX, 1.0e-9);
		assertEquals(expected.maxY, actual.maxY, 1.0e-9);
		assertEquals(expected.maxZ, actual.maxZ, 1.0e-9);
	}

	@Test
	void flatShipSeesWorldBlocksExactly() {
		World world = new World().set(15, -60, 3, STONE);
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.375, 0.5, 2.4375), 0.0));
		List<AABB> boxes = collect(shapes, new AABB(4.0, -1.0, 2.0, 6.0, 2.0, 5.0));
		assertEquals(1, boxes.size());
		assertBox(new AABB(5, 0, 3, 6, 1, 4), boxes.getFirst());
		// Contact de surface : pas une collision.
		assertTrue(collect(shapes, new AABB(4.0, 0.0, 3.0, 5.0, 1.0, 4.0)).isEmpty());
	}

	@Test
	void quarterTurnStaysExact() {
		World world = new World().set(10, -60, 5, STONE);
		ShipTransform pose = pose(new Vec3(10, -60, 0), new Vec3(0.0, 0.0, 0.0), 90.0);
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose);
		AABB expected = pose.toLocalAabb(new AABB(10, -60, 5, 11, -59, 6));
		List<AABB> boxes = collect(shapes, expected.inflate(0.5));
		assertEquals(1, boxes.size());
		assertBox(expected, boxes.getFirst());
		assertEquals(1.0, expected.getXsize(), 1.0e-12);
		assertEquals(1.0, expected.getZsize(), 1.0e-12);
	}

	@Test
	void slantedShipGetsAnEnclosingBoxWithExactHeight() {
		World world = new World().set(12, -60, 2, STONE);
		ShipTransform pose = pose(new Vec3(10, -60, 0), new Vec3(1.0, 0.0, 1.0), 45.0);
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose);
		Vec3 center = pose.toLocal(new Vec3(12.5, -59.5, 2.5));
		List<AABB> boxes = collect(shapes, new AABB(center, center).inflate(2.0));
		assertEquals(1, boxes.size());
		AABB box = boxes.getFirst();
		// Sous 45° de lacet, le cube devient un losange : sa boîte englobante fait √2 de côté, la hauteur ne change pas.
		assertEquals(Math.sqrt(2.0), box.getXsize(), 1.0e-9);
		assertEquals(Math.sqrt(2.0), box.getZsize(), 1.0e-9);
		assertEquals(1.0, box.getYsize(), 1.0e-9);
		for (double x : new double[] {12.0, 13.0}) {
			for (double z : new double[] {2.0, 3.0}) {
				Vec3 corner = pose.toLocal(new Vec3(x, -59.5, z));
				assertTrue(box.inflate(1.0e-9).contains(corner), "coin " + corner + " hors de " + box);
			}
		}
	}

	/** Pont 5×5 en y = 0 (local), grille assemblée au coin monde (10, −60, 0) : mur du monde contigu à l'est (x local 5). */
	private static ShipBlockStorage deck() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(x, 0, z, STONE);
			}
		}
		return storage;
	}

	private static ShipLocalMotion.Params params() {
		return new ShipLocalMotion.Params(0.6F, 1.8F, 0.6F, GRAVITY, 0.13F, 0.026F, 0.05F, 0.42F, 0.0F, true, false, false, 0.0F, -1, false,
			null);
	}

	@Test
	void jumpingAtAWorldWallBesideTheDeckStopsAtItsFace() {
		World world = new World();
		for (int y = -60; y <= -56; y++) {
			for (int z = -1; z <= 5; z++) {
				world.set(15, y, z, STONE);
			}
		}
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		ShipBlockStorage storage = deck();
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(2.5, 1.0, 2.5), -90.0F, 0.0F);
		state.onGround = true;
		state.velocity = new Vec3(0, -0.0784, 0);
		ShipLocalMotion.Params params = params();
		ShipLocalMotion.Input input = new ShipLocalMotion.Input(0.0F, 0.98F, true, 0);
		double maxX = 0.0;
		boolean jumped = false;
		for (int tick = 0; tick < 60; tick++) {
			if (state.onGround) {
				state.jumpRequested = true;
			}
			ShipLocalMotion.step(storage, shapes, state, params, input);
			jumped |= state.jumped;
			maxX = Math.max(maxX, state.feet.x + 0.3);
			assertTrue(state.feet.y >= 1.0 - 1.0e-9, "pieds sous le pont : " + state.feet);
		}
		assertTrue(jumped);
		assertEquals(5.0, maxX, 1.0e-7, "la boîte s'arrête à la face du mur du monde");
		// Sans les blocs du monde (comportement d'avant le correctif), le même saut emmène la boîte dans le mur.
		ShipAttachment blind = new ShipAttachment(1, UUID.randomUUID(), new Vec3(4.6, 1.0, 2.5), -90.0F, 0.0F);
		blind.onGround = true;
		blind.jumpRequested = true;
		ShipLocalMotion.step(storage, blind, params, input);
		ShipLocalMotion.step(storage, blind, params, input);
		assertTrue(blind.feet.x + 0.3 > 5.0);
	}

	@Test
	void fallingThroughAHatchLandsOnTheWorldGround() {
		// Pont surélevé : plancher local en y = 2 (dessus en 3) avec une trappe en x, z ∈ [2, 3[ ; sol du monde dessous.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 6; x++) {
			for (int z = 0; z < 6; z++) {
				if (x != 2 || z != 2) {
					storage.setBlockState(x, 2, z, STONE);
				}
			}
		}
		storage.setBlockState(0, 0, 0, STONE);
		storage.setBlockState(0, 1, 0, STONE);
		World world = new World();
		for (int x = 5; x < 20; x++) {
			for (int z = -5; z < 10; z++) {
				world.set(x, -61, z, Blocks.GRASS_BLOCK.defaultBlockState());
			}
		}
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.9, 1.7, 2.6), 0.0));
		ShipAttachment state = new ShipAttachment(1, UUID.randomUUID(), new Vec3(2.5, 3.0, 2.5), 0.0F, 0.0F);
		state.velocity = Vec3.ZERO;
		for (int tick = 0; tick < 40; tick++) {
			ShipLocalMotion.step(storage, shapes, state, params(), ShipLocalMotion.Input.NONE);
		}
		assertTrue(state.onGround, "posé sur le sol du monde");
		assertEquals(0.0, state.feet.y, 1.0e-9, "pieds sur l'herbe (dessus en y monde −60, local 0)");
	}

	@Test
	void serverReplayRefusesAStepIntoAWorldWall() {
		World world = new World();
		for (int y = -59; y <= -57; y++) {
			world.set(15, y, 2, STONE);
		}
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		ShipBlockStorage storage = deck();
		Vec3 feet = new Vec3(4.5, 1.0, 2.5);
		AABB box = new AABB(4.2, 1.0, 2.2, 4.8, 2.8, 2.8);
		Vec3 into = feet.add(0.8, 0.0, 0.0);
		assertEquals(ShipMoveValidator.Verdict.CORRECT, ShipMoveValidator.move(storage, shapes, box, feet, into, true, 0.6F, 1, true, true));
		assertEquals(ShipMoveValidator.Verdict.OK, ShipMoveValidator.move(storage, box, feet, into, true, 0.6F, 1, true, true),
			"sans les blocs du monde, le rejeu ne voyait pas le mur");
		assertEquals(ShipMoveValidator.Verdict.OK, ShipMoveValidator.move(storage, shapes, box, feet, feet.add(-0.8, 0.0, 0.0), true, 0.6F, 1,
			true, true));
		assertFalse(ShipLocalCollider.isFree(storage, shapes, box.move(0.5, 0.0, 0.0)));
		assertTrue(ShipLocalCollider.isFree(storage, shapes, box));
	}

	// --- Règles de collision de l'audit du 2026-12-05 (1.H2) ------------------------------------

	/** Boîte du joueur aux pieds locaux {@code feet} (0,6 × 1,8). */
	private static AABB playerBox(Vec3 feet) {
		return new AABB(feet.x - 0.3, feet.y, feet.z - 0.3, feet.x + 0.3, feet.y + 1.8, feet.z + 0.3);
	}

	/** Pas validé avec contrôle des déplacements : pose du pas {@code world}, pose du dernier pas accepté {@code start}. */
	private static ShipMoveValidator.Verdict strictMove(ShipBlockStorage storage, ShipWorldShapes world, ShipWorldShapes start, Vec3 from, Vec3 to,
		double contactHeight) {
		return ShipMoveValidator.move(storage, world, start, playerBox(from), contactHeight, from, to, true, 0.6F, 1, true, true);
	}

	@Test
	void embeddedBoxMakesNoNewContact() {
		// Pierre du monde dans la boîte de départ (local (2, 1, 2)), mur du monde en x local 4.
		World world = new World().set(12, -59, 2, STONE);
		for (int y = -59; y <= -58; y++) {
			for (int z = 0; z <= 4; z++) {
				world.set(14, y, z, STONE);
			}
		}
		ShipWorldShapes shapes = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		ShipBlockStorage storage = deck();
		Vec3 feet = new Vec3(2.0, 1.0, 2.5);
		assertFalse(ShipLocalCollider.isFree(storage, shapes, playerBox(feet)), "boîte de départ enfoncée");
		Vec3 intoWall = new Vec3(3.9, 1.0, 2.5);
		assertEquals(ShipMoveValidator.Verdict.CORRECT, strictMove(storage, shapes, shapes, feet, intoWall, 1.8), "nouveau contact avec le mur");
		assertEquals(ShipMoveValidator.Verdict.OK, ShipMoveValidator.move(storage, shapes, shapes, playerBox(feet), 1.8, feet, intoWall, true, 0.6F, 1,
			false, true), "sans contrôle des déplacements (solo), comme avant l'audit");
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, shapes, shapes, feet, new Vec3(0.5, 1.0, 2.5), 1.8),
			"sortir du bloc où il est enfoncé reste permis");
	}

	@Test
	void startBoxIsJudgedAtTheLastAcceptedPose() {
		// Cloison du vaisseau en x local 3 ; un bloc du monde (x monde 13) que la pose du pas, 0,5 bloc plus à l'est, met dans la
		// boîte de départ (x local 2,5 à 3,5), et que la pose du dernier pas accepté laisse dans la cloison (3 à 4).
		World world = new World();
		world.set(13, -59, 2, STONE);
		world.set(13, -58, 2, STONE);
		ShipBlockStorage storage = deck();
		for (int y = 1; y <= 2; y++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(3, y, z, STONE);
			}
		}
		ShipWorldShapes last = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		ShipWorldShapes chosen = new ShipWorldShapes(world, pose(new Vec3(10.5, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		Vec3 feet = new Vec3(2.6, 1.0, 2.5);
		Vec3 beyond = new Vec3(4.5, 1.0, 2.5);
		assertTrue(ShipLocalCollider.isFree(storage, last, playerBox(feet)));
		assertFalse(ShipLocalCollider.isFree(storage, chosen, playerBox(feet)));
		assertEquals(ShipMoveValidator.Verdict.CORRECT, strictMove(storage, chosen, last, feet, beyond, 1.8), "saut à travers la cloison");
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, chosen, chosen, feet, beyond, 1.8),
			"jugée à la pose choisie par le client, la boîte de départ coupait le rejeu");
	}

	@Test
	void terrainMovingIntoThePlayerDoesNotTrapHim() {
		// Rover longeant un rocher : à la pose du pas, le bloc du monde recoupe déjà le joueur, libre au pas précédent.
		World world = new World();
		world.set(13, -59, 2, STONE);
		ShipBlockStorage storage = deck();
		ShipWorldShapes last = new ShipWorldShapes(world, pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		ShipWorldShapes chosen = new ShipWorldShapes(world, pose(new Vec3(10.5, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		Vec3 feet = new Vec3(2.6, 1.0, 2.5);
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, chosen, last, feet, feet.add(-0.2, 0.0, 0.0), 1.8), "s'écarter du rocher");
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, chosen, last, feet, feet.add(0.0, 0.0, 0.2), 1.8), "longer le rocher");
	}

	@Test
	void shallowEmbeddingDoesNotOpenTheWall() {
		ShipBlockStorage storage = deck();
		for (int y = 1; y <= 2; y++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(3, y, z, STONE);
			}
		}
		ShipWorldShapes shapes = new ShipWorldShapes(new World(), pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		// Enfoncé de 0,0005 bloc dans la cloison (moins que le jeu de contact), puis 1,9 bloc vers l'est, au-delà.
		Vec3 feet = new Vec3(2.7005, 1.0, 2.5);
		assertEquals(ShipMoveValidator.Verdict.CORRECT, strictMove(storage, shapes, shapes, feet, new Vec3(4.6, 1.0, 2.5), 1.8));
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, shapes, shapes, feet, feet.add(0.0, 0.0, 0.2), 1.8), "longer la cloison");
	}

	@Test
	void crouchingUnderALowCeilingIsNotANewContact() {
		// Dalle haute en y local 2 (dessous à 2,5) au-dessus de x local 3 : passage de 1,5 bloc, la hauteur d'un joueur accroupi.
		ShipBlockStorage storage = deck();
		BlockState slab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
		for (int z = 0; z < 5; z++) {
			storage.setBlockState(3, 2, z, slab);
		}
		ShipWorldShapes shapes = new ShipWorldShapes(new World(), pose(new Vec3(10, -60, 0), new Vec3(2.5, 0.5, 2.5), 0.0));
		Vec3 feet = new Vec3(2.7, 1.0, 2.5);
		Vec3 under = feet.add(0.065, 0.0, 0.0);
		assertEquals(ShipMoveValidator.Verdict.OK, strictMove(storage, shapes, shapes, feet, under, 1.5),
			"accroupi annoncé, debout pour le serveur : le premier pas sous la dalle passe");
		assertEquals(ShipMoveValidator.Verdict.CORRECT, strictMove(storage, shapes, shapes, feet, under, 1.8), "debout, la tête entre dans la dalle");
	}
}
