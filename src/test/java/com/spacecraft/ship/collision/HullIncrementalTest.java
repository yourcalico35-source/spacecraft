package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * P8, lot A (critère A2) : la coque incrémentale ({@link ShipHull}, journal du stockage) reste égale, échantillon pour
 * échantillon et dans le même ordre, à une coque refaite de zéro, après 1 000 modifications aléatoires (pose, retrait,
 * changement de forme, aux bords des briques et des sections) ; une modification ne refait que quelques blocs.
 */
class HullIncrementalTest {
	private static BlockState[] palette;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		palette = new BlockState[] {
			Blocks.AIR.defaultBlockState(),
			Blocks.AIR.defaultBlockState(),
			Blocks.STONE.defaultBlockState(),
			Blocks.STONE.defaultBlockState(),
			Blocks.STONE_SLAB.defaultBlockState(),
			Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP),
			Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.EAST),
			Blocks.GLASS_PANE.defaultBlockState(),
			Blocks.GLASS.defaultBlockState(),
			Blocks.TORCH.defaultBlockState(),
		};
	}

	@Test
	void thousandRandomEditsMatchFullResampling() {
		Random random = new Random(20261008L);
		ShipBlockStorage storage = new ShipBlockStorage();
		// Volume de 20 × 12 × 20 à cheval sur des sections (−4 à 15) : bords de briques et de sections.
		for (BlockPos pos : BlockPos.betweenClosed(-4, -2, -4, 15, 9, 15)) {
			if (random.nextInt(3) > 0) {
				storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
			}
		}
		ShipHull hull = new ShipHull(storage);
		assertSameHull(HullSampler.sample(storage), hull.samples(), "état initial");
		int fullBuilds = hull.fullBuilds();
		for (int edit = 0; edit < 1000; edit++) {
			int edits = random.nextInt(10) == 0 ? 1 + random.nextInt(6) : 1;
			for (int i = 0; i < edits; i++) {
				int x = -4 + random.nextInt(20);
				int y = -2 + random.nextInt(12);
				int z = -4 + random.nextInt(20);
				storage.setBlockState(x, y, z, palette[random.nextInt(palette.length)]);
			}
			if (edit % 3 == 0 || edit > 990) {
				assertSameHull(HullSampler.sample(storage), hull.samples(), "modification " + edit);
			}
		}
		assertEquals(fullBuilds, hull.fullBuilds(), "aucune reconstruction complète : le journal suffit");
		assertTrue(hull.incrementalUpdates() > 300, "mises à jour incrémentales : " + hull.incrementalUpdates());
	}

	@Test
	void gearsFollowEditsAndUnchangedHullKeepsItsSnapshot() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 3, 0, 3)) {
			storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
		}
		ShipHull hull = new ShipHull(storage);
		HullSamples first = hull.samples();
		assertSame(first, hull.samples(), "même instantané tant que rien ne change");
		// Un état identique reposé ne change rien.
		storage.setBlockState(1, 0, 1, Blocks.STONE.defaultBlockState());
		assertSame(first, hull.samples(), "pas de modification effective");
		storage.setBlockState(1, 1, 1, Blocks.STONE.defaultBlockState());
		HullSamples second = hull.samples();
		assertTrue(second != first && second.size() > first.size(), "un bloc ajouté sur le dessus ajoute des échantillons");
		assertSameHull(HullSampler.sample(storage), second, "après ajout");
	}

	@Test
	void journalOverflowRebuildsEverything() {
		ShipBlockStorage storage = new ShipBlockStorage();
		ShipHull hull = new ShipHull(storage);
		hull.samples();
		int builds = hull.fullBuilds();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 15, 7, 15)) {
			storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
		}
		assertSameHull(HullSampler.sample(storage), hull.samples(), "après 2 048 poses");
		assertEquals(builds + 1, hull.fullBuilds(), "journal dépassé : une reconstruction complète");
	}

	/** Coût d'une modification sur un vaisseau de 5 000 blocs (journalisé ; critère ≤ 0,2 ms, borne large ici). */
	@Test
	void singleEditOnFiveThousandBlocksIsCheap() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
			storage.setBlockState(pos, Blocks.STONE.defaultBlockState());
		}
		ShipHull hull = new ShipHull(storage);
		long fullStart = System.nanoTime();
		int samples = hull.samples().size();
		double fullMs = (System.nanoTime() - fullStart) / 1.0e6;
		assertEquals(7602, samples, "échantillons du pavé 20 × 10 × 25");
		Random random = new Random(5L);
		// Chauffe, puis mesure : alternance pose / retrait sur la surface et à l'intérieur.
		for (int i = 0; i < 2000; i++) {
			edit(storage, random, i);
			hull.samples();
		}
		int runs = 2000;
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			edit(storage, random, i);
			hull.samples();
		}
		double perEdit = (System.nanoTime() - start) / 1.0e6 / runs;
		System.out.printf(Locale.ROOT, "[collisions] coque de %d échantillons : complète %.2f ms, une modification %.4f ms%n", samples, fullMs,
			perEdit);
		assertTrue(perEdit < 2.0, "modification de la coque trop coûteuse : " + perEdit + " ms");
	}

	private static void edit(ShipBlockStorage storage, Random random, int i) {
		int x = random.nextInt(20);
		int y = random.nextInt(10);
		int z = random.nextInt(25);
		storage.setBlockState(x, y, z, i % 2 == 0 ? Blocks.AIR.defaultBlockState() : Blocks.STONE.defaultBlockState());
	}

	private static void assertSameHull(HullSamples expected, HullSamples actual, String label) {
		assertEquals(expected.size(), actual.size(), label + " : nombre d'échantillons");
		long[] expectedKeys = new long[expected.size()];
		long[] actualKeys = new long[actual.size()];
		double[] expectedPoints = new double[expected.size() * 3];
		double[] actualPoints = new double[actual.size() * 3];
		for (int i = 0; i < expected.size(); i++) {
			expectedKeys[i] = expected.key(i);
			actualKeys[i] = actual.key(i);
			expectedPoints[i * 3] = expected.x(i);
			expectedPoints[i * 3 + 1] = expected.y(i);
			expectedPoints[i * 3 + 2] = expected.z(i);
			actualPoints[i * 3] = actual.x(i);
			actualPoints[i * 3 + 1] = actual.y(i);
			actualPoints[i * 3 + 2] = actual.z(i);
		}
		assertArrayEquals(expectedKeys, actualKeys, label + " : clés (ensemble et ordre)");
		assertArrayEquals(expectedPoints, actualPoints, label + " : coordonnées");
		assertEquals(expected.groupCount(), actual.groupCount(), label + " : groupes");
		for (int g = 0; g < expected.groupCount(); g++) {
			assertEquals(expected.groupStart(g), actual.groupStart(g), label + " : début du groupe " + g);
			for (int k = 0; k < 6; k++) {
				assertEquals(expected.groupBound(g, k), actual.groupBound(g, k), label + " : borne du groupe " + g);
			}
		}
		assertEquals(expected.gearCount(), actual.gearCount(), label + " : trains");
	}
}
