package com.spacecraft.ship.light;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.SectionPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Lumière interne des vaisseaux (P8 lot F3) : propagation façon vanilla, blocs opaques, formes, différences par section. */
class ShipLightEngineTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void lanternIsFifteenThenMinusOnePerCell() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(0, 0, 0, Blocks.LANTERN.defaultBlockState());
		// Bloc lointain : la boîte du vaisseau couvre toute la portée de la lanterne.
		storage.setBlockState(20, 20, 20, Blocks.GLASS.defaultBlockState());
		ShipLightEngine.Field field = ShipLightEngine.compute(storage);
		assertEquals(15, field.get(0, 0, 0));
		for (int d = 1; d <= 16; d++) {
			assertEquals(Math.max(0, 15 - d), field.get(d, 0, 0), "axe x, distance " + d);
			assertEquals(Math.max(0, 15 - d), field.get(0, d, 0), "axe y, distance " + d);
		}
		// Distance de Manhattan dans l'air.
		assertEquals(15 - 9, field.get(3, 3, 3));
		assertEquals(15 - 12, field.get(4, 5, 3));
		// Boîte élargie d'une case : la case -1 est encore éclairée, au-delà rien.
		assertEquals(14, field.get(-1, 0, 0));
		assertEquals(0, field.get(-2, 0, 0));
		// Le verre (atténuation nulle) transmet comme l'air.
		assertEquals(0, field.get(20, 20, 20));
	}

	@Test
	void opaqueBlocksStopTheLight() {
		ShipBlockStorage storage = new ShipBlockStorage();
		// Boîte de pierre 7 × 7 × 7 (paroi d'un bloc) avec une lanterne au centre.
		for (int x = 0; x < 7; x++) {
			for (int y = 0; y < 7; y++) {
				for (int z = 0; z < 7; z++) {
					boolean wall = x == 0 || y == 0 || z == 0 || x == 6 || y == 6 || z == 6;
					if (wall) {
						storage.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
					}
				}
			}
		}
		storage.setBlockState(3, 3, 3, Blocks.LANTERN.defaultBlockState());
		ShipLightEngine.Field field = ShipLightEngine.compute(storage);
		assertEquals(15, field.get(3, 3, 3));
		assertEquals(13, field.get(1, 3, 3));
		assertEquals(15 - 6, field.get(1, 1, 1));
		assertEquals(0, field.get(0, 3, 3), "paroi opaque");
		assertEquals(0, field.get(-1, 3, 3), "dehors");
		assertEquals(0, field.get(7, 3, 3), "dehors");
		assertEquals(125, field.litCells(), "seul l'intérieur 5 × 5 × 5 est éclairé");
	}

	@Test
	void slabFaceBlocksLikeVanilla() {
		BlockState bottomSlab = Blocks.SMOOTH_STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		for (BlockState plug : new BlockState[] {bottomSlab, Blocks.GLASS.defaultBlockState()}) {
			ShipBlockStorage storage = new ShipBlockStorage();
			// Plancher de pierre 31 × 31 : le contourner coûte plus de 15 cases.
			for (int x = 0; x <= 30; x++) {
				for (int z = 0; z <= 30; z++) {
					storage.setBlockState(x, 1, z, Blocks.STONE.defaultBlockState());
				}
			}
			storage.setBlockState(15, 1, 15, plug);
			storage.setBlockState(15, 2, 15, Blocks.LANTERN.defaultBlockState());
			ShipLightEngine.Field field = ShipLightEngine.compute(storage);
			assertEquals(14, field.get(15, 1, 15), "la lumière entre dans " + plug);
			int below = field.get(15, 0, 15);
			if (plug == bottomSlab) {
				assertEquals(0, below, "la face pleine du dessous de la dalle arrête la lumière");
			} else {
				assertEquals(13, below, "le verre la laisse passer");
			}
		}
	}

	@Test
	void changedSectionsCoverTheLitRegionAndItsNeighbours() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(15, 0, 0, Blocks.LANTERN.defaultBlockState());
		storage.setBlockState(90, 0, 0, Blocks.STONE.defaultBlockState());
		ShipLightEngine.Field lit = ShipLightEngine.compute(storage);
		// Modification loin de toute lumière : rien à refaire.
		storage.setBlockState(80, 0, 0, Blocks.STONE.defaultBlockState());
		ShipLightEngine.Field same = ShipLightEngine.compute(storage);
		assertTrue(ShipLightEngine.changedSections(lit, same).isEmpty(), "aucune case dont la lumière change");

		storage.setBlockState(15, 0, 0, Blocks.STONE.defaultBlockState());
		ShipLightEngine.Field dark = ShipLightEngine.compute(storage);
		assertTrue(dark.isEmpty(), "plus aucun émetteur");
		LongSet changed = ShipLightEngine.changedSections(lit, dark);
		assertTrue(changed.contains(SectionPos.asLong(0, 0, 0)));
		assertTrue(changed.contains(SectionPos.asLong(1, 0, 0)), "la lumière passait dans la section voisine (x 16 à 29)");
		assertTrue(changed.contains(SectionPos.asLong(0, -1, 0)), "et sous la section (y < 0)");
		assertTrue(changed.contains(SectionPos.asLong(0, 0, -1)));
		assertFalse(changed.contains(SectionPos.asLong(3, 0, 0)), "section sans lumière ni voisine éclairée");
		assertFalse(changed.contains(SectionPos.asLong(5, 0, 0)));
		assertEquals(changed, ShipLightEngine.changedSections(dark, lit), "symétrique");
	}

	@Test
	void tooLargeOrEmptyShipsHaveNoInternalLight() {
		ShipBlockStorage storage = new ShipBlockStorage();
		assertSame(ShipLightEngine.Field.EMPTY, ShipLightEngine.compute(storage));
		storage.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
		assertSame(ShipLightEngine.Field.EMPTY, ShipLightEngine.compute(storage), "aucun émetteur");
		storage.setBlockState(1, 0, 0, Blocks.GLOWSTONE.defaultBlockState());
		assertFalse(ShipLightEngine.compute(storage).isEmpty());
		storage.setBlockState(100, 100, 100, Blocks.STONE.defaultBlockState());
		assertSame(ShipLightEngine.Field.EMPTY, ShipLightEngine.compute(storage), "boîte de plus de 262 144 cases");
	}

	/** Coût (après chauffe) d'un calcul complet sur une coque de 24 × 12 × 32 avec ponts, cloisons et douze lanternes. */
	@Test
	void largeShipCost() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = 0; y < 12; y++) {
			for (int z = 0; z < 32; z++) {
				for (int x = 0; x < 24; x++) {
					boolean shell = x == 0 || x == 23 || y == 0 || y == 11 || z == 0 || z == 31;
					boolean inner = y == 3 || y == 7 || x == 8 || x == 16 || z == 8 || z == 16 || z == 24;
					if (shell || inner) {
						storage.setBlockState(x, y, z, Blocks.STONE.defaultBlockState());
					}
				}
			}
		}
		for (int x : new int[] {4, 12, 20}) {
			for (int z : new int[] {4, 12, 20, 28}) {
				storage.setBlockState(x, 4, z, Blocks.LANTERN.defaultBlockState());
			}
		}
		ShipLightEngine.Field field = null;
		for (int i = 0; i < 300; i++) {
			field = ShipLightEngine.compute(storage);
		}
		int runs = 300;
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			field = ShipLightEngine.compute(storage);
		}
		double millis = (System.nanoTime() - start) / 1.0e6 / runs;
		System.out.printf(java.util.Locale.ROOT, "[ShipPerf] lumière interne, %d blocs, 12 lanternes : %d cases éclairées, %.3f ms par calcul complet%n",
			storage.blockCount(), field.litCells(), millis);
		assertTrue(field.litCells() > 1000);
		assertTrue(millis < 20.0, "calcul de la lumière interne : " + millis + " ms");
	}

	@Test
	void manyEmittersMatchBruteForce() {
		Random random = new Random(42);
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState[] palette = {Blocks.STONE.defaultBlockState(), Blocks.GLASS.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(),
			Blocks.TORCH.defaultBlockState(), Blocks.GLOWSTONE.defaultBlockState()};
		for (int i = 0; i < 1500; i++) {
			storage.setBlockState(random.nextInt(24), random.nextInt(12), random.nextInt(24), palette[random.nextInt(palette.length)]);
		}
		ShipLightEngine.Field field = ShipLightEngine.compute(storage);
		assertFalse(field.isEmpty());
		net.minecraft.world.level.levelgen.structure.BoundingBox box = field.box();
		// Point fixe vérifié case par case : niveau = max(émission, max sur les voisines de la règle de propagation).
		for (int x = box.minX(); x <= box.maxX(); x++) {
			for (int y = box.minY(); y <= box.maxY(); y++) {
				for (int z = box.minZ(); z <= box.maxZ(); z++) {
					BlockState state = storage.getBlockState(x, y, z);
					int expected = state.getLightEmission();
					for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
						int nx = x - direction.getStepX();
						int ny = y - direction.getStepY();
						int nz = z - direction.getStepZ();
						int from = field.get(nx, ny, nz);
						if (from <= 1) {
							continue;
						}
						BlockState fromState = storage.getBlockState(nx, ny, nz);
						boolean occluded = net.minecraft.world.phys.shapes.Shapes.faceShapeOccludes(
							net.minecraft.world.level.lighting.LightEngine.getOcclusionShape(fromState, direction),
							net.minecraft.world.level.lighting.LightEngine.getOcclusionShape(state, direction.getOpposite()));
						if (!occluded) {
							expected = Math.max(expected, from - Math.max(1, state.getLightDampening()));
						}
					}
					assertEquals(Math.max(0, expected), field.get(x, y, z), "case " + x + " " + y + " " + z);
				}
			}
		}
	}
}
