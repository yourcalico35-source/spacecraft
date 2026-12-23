package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Collisions dans le repère local d'un vaisseau : chute, murs, marches, plafond, coins, MTV, appui, parité vanilla. */
class ShipLocalColliderTest {
	private static final BlockState STONE = Blocks.STONE.defaultBlockState();
	/** Boîte d'un joueur debout (0,6 × 1,8) posée pieds en {@code (x, y, z)}. */
	private static AABB player(double x, double y, double z) {
		return new AABB(x - 0.3, y, z - 0.3, x + 0.3, y + 1.8, z + 0.3);
	}

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Plancher 9×9 en y = 0 (dessus en y = 1). */
	private static ShipBlockStorage floor() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 9; x++) {
			for (int z = 0; z < 9; z++) {
				storage.setBlockState(x, 0, z, STONE);
			}
		}
		return storage;
	}

	@Test
	void fallingOntoTheFloorStopsExactlyOnTop() {
		ShipBlockStorage storage = floor();
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, player(4.5, 1.3, 4.5), new Vec3(0, -0.8, 0), 0.6F, false);
		assertEquals(-0.3, result.movement().y, 1.0e-12);
		assertTrue(result.y());
		assertFalse(result.horizontal());
	}

	@Test
	void wallClipsHorizontalMovement() {
		ShipBlockStorage storage = floor();
		for (int y = 1; y <= 3; y++) {
			storage.setBlockState(6, y, 4, STONE);
		}
		// Boîte à 0,2 du mur (bord max x = 5,8) : avance de 0,5 rognée à 0,2.
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, player(5.5, 1, 4.5), new Vec3(0.5, 0, 0), 0.6F, true);
		assertEquals(0.2, result.movement().x, 1.0e-9);
		assertTrue(result.x());
		assertFalse(result.z());
	}

	@Test
	void stepsOntoHalfSlabButNotOntoFullBlock() {
		ShipBlockStorage storage = floor();
		storage.setBlockState(6, 1, 4, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
		ShipLocalCollider.Result slab = ShipLocalCollider.collide(storage, player(5.6, 1, 4.5), new Vec3(0.3, 0, 0), 0.6F, true);
		assertEquals(0.3, slab.movement().x, 1.0e-9, "la marche de 0,5 est franchie");
		assertEquals(0.5, slab.movement().y, 1.0e-6);

		storage.setBlockState(6, 1, 4, STONE);
		ShipLocalCollider.Result block = ShipLocalCollider.collide(storage, player(5.6, 1, 4.5), new Vec3(0.3, 0, 0), 0.6F, true);
		assertEquals(0.1, block.movement().x, 1.0e-9, "un bloc plein n'est pas une marche");
		assertEquals(0.0, block.movement().y, 1.0e-12);
		assertTrue(block.x());
	}

	@Test
	void lowCeilingBlocksAStandingBox() {
		ShipBlockStorage storage = floor();
		// Plafond : dessous en y = 2,5 (dalle haute en y = 2), soit 1,5 au-dessus du pont.
		storage.setBlockState(4, 2, 4, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		assertFalse(ShipLocalCollider.isFree(storage, player(4.5, 1, 4.5)), "une boîte de 1,8 ne tient pas sous 1,5");
		assertTrue(ShipLocalCollider.isFree(storage, new AABB(4.2, 1, 4.2, 4.8, 2.5, 4.8)), "une boîte de 1,5 y tient, au contact");
		// En venant de côté, la boîte debout est arrêtée par la dalle.
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, player(3.5, 1, 4.5), new Vec3(0.5, 0, 0), 0.6F, true);
		assertEquals(0.2, result.movement().x, 1.0e-9);
	}

	@Test
	void cornerClipsBothAxes() {
		ShipBlockStorage storage = floor();
		for (int i = 0; i < 9; i++) {
			storage.setBlockState(8, 1, i, STONE);
			storage.setBlockState(i, 1, 8, STONE);
		}
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, player(7.5, 1, 7.5), new Vec3(0.4, 0, 0.4), 0.6F, true);
		assertEquals(0.2, result.movement().x, 1.0e-9);
		assertEquals(0.2, result.movement().z, 1.0e-9);
		assertTrue(result.x() && result.z());
	}

	@Test
	void minimumTranslationPrefersUpAndPicksTheShortest() {
		ShipBlockStorage storage = floor();
		// Enfoncé de 0,2 dans le pont : on remonte de 0,2.
		Vec3 up = ShipLocalCollider.minimumTranslation(storage, player(4.5, 0.8, 4.5), 2.0);
		assertNotNull(up);
		assertEquals(0.2, up.y, 1.0e-5);
		assertEquals(0.0, up.horizontalDistance(), 1.0e-12);
		// Contre un mur de 3 blocs, enfoncé de 0,1 sur le côté : poussée latérale (le haut coûterait bien plus).
		ShipBlockStorage wall = new ShipBlockStorage();
		for (int y = 0; y < 3; y++) {
			wall.setBlockState(0, y, 0, STONE);
		}
		Vec3 side = ShipLocalCollider.minimumTranslation(wall, new AABB(0.9, 0.5, 0.2, 1.5, 2.3, 0.8), 2.0);
		assertNotNull(side);
		assertEquals(0.1, side.x, 1.0e-5);
		assertEquals(0.0, side.y, 1.0e-12);
		// Libre : vecteur nul ; prisonnier d'un bloc massif : aucune solution sous la poussée maximale.
		assertEquals(Vec3.ZERO, ShipLocalCollider.minimumTranslation(storage, player(4.5, 1, 4.5), 2.0));
		ShipBlockStorage solid = new ShipBlockStorage();
		for (int x = -3; x <= 3; x++) {
			for (int y = -3; y <= 5; y++) {
				for (int z = -3; z <= 3; z++) {
					solid.setBlockState(x, y, z, STONE);
				}
			}
		}
		assertNull(ShipLocalCollider.minimumTranslation(solid, player(0.5, 0, 0.5), 2.0));
	}

	@Test
	void supportDistanceMeasuresTheGapBelow() {
		ShipBlockStorage storage = floor();
		assertEquals(0.75, ShipLocalCollider.supportDistance(storage, player(4.5, 1.75, 4.5), 2.0), 1.0e-9);
		assertEquals(0.0, ShipLocalCollider.supportDistance(storage, player(4.5, 1, 4.5), 2.0), 1.0e-12);
		assertEquals(2.0, ShipLocalCollider.supportDistance(storage, player(4.5, 3.5, 4.5), 2.0), 1.0e-12, "rien à moins de 2 blocs");
		assertEquals(2.0, ShipLocalCollider.supportDistance(storage, player(20.5, 1, 4.5), 2.0), 1.0e-12, "hors du plancher");
		assertEquals(new BlockPos(4, 0, 4), ShipLocalCollider.supportingBlock(storage, player(4.5, 1, 4.5), new Vec3(4.5, 1, 4.5)));
		assertNull(ShipLocalCollider.supportingBlock(storage, player(4.5, 1.5, 4.5), new Vec3(4.5, 1.5, 4.5)));
	}

	/** Parité : résolution identique à {@link Shapes#collide} axe par axe sur toutes les formes, pour des scènes aléatoires. */
	@Test
	void matchesVanillaAxisResolutionOnRandomScenes() {
		Random random = new Random(1234);
		BlockState[] palette = {STONE, Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_FENCE.defaultBlockState(),
			Blocks.OAK_STAIRS.defaultBlockState(), Blocks.GLASS_PANE.defaultBlockState()};
		for (int scene = 0; scene < 200; scene++) {
			ShipBlockStorage storage = new ShipBlockStorage();
			List<VoxelShape> all = new ArrayList<>();
			for (int i = 0; i < 40; i++) {
				BlockPos pos = new BlockPos(random.nextInt(8) - 4, random.nextInt(8) - 4, random.nextInt(8) - 4);
				BlockState state = palette[random.nextInt(palette.length)];
				storage.setBlockState(pos, state);
			}
			storage.forEachBlock((x, y, z, state) -> {
				BlockPos pos = new BlockPos(x, y, z);
				VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, pos, CollisionContext.empty());
				if (!shape.isEmpty()) {
					all.add(shape.move(pos));
				}
			});
			AABB box = player(random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3, random.nextDouble() * 6 - 3);
			if (!ShipLocalCollider.isFree(storage, box)) {
				continue;
			}
			Vec3 movement = new Vec3(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).scale(0.7);
			Vec3 expected = Vec3.ZERO;
			for (Direction.Axis axis : Direction.axisStepOrder(movement)) {
				double distance = movement.get(axis);
				if (distance != 0.0) {
					expected = expected.with(axis, Shapes.collide(axis, box.move(expected), all, distance));
				}
			}
			Vec3 actual = ShipLocalCollider.collide(storage, box, movement, 0.0F, false).movement();
			assertEquals(expected, actual, "scène " + scene);
		}
	}
}
