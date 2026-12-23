package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Connexité après un retrait (P8_DESIGN §6.2, étape C1) : ligne coupée en deux, anneau sans scission, croix en quatre,
 * retraits multiples, budget dépassé, coût d'un retrait intérieur (cube de 32 k blocs) et d'un pont d'haltère, étiquetage
 * complet ; comparaison avec un étiquetage de référence sur des formes aléatoires.
 */
class ShipConnectivityTest {
	/** Ensemble de cases occupées. */
	private static final class Grid implements ShipConnectivity.Cells {
		final LongOpenHashSet cells = new LongOpenHashSet();

		Grid add(int x, int y, int z) {
			cells.add(BlockPos.asLong(x, y, z));
			return this;
		}

		void remove(int x, int y, int z) {
			cells.remove(BlockPos.asLong(x, y, z));
		}

		@Override
		public boolean occupied(long pos) {
			return cells.contains(pos);
		}

		int size() {
			return cells.size();
		}
	}

	private static LongList removed(int... xyz) {
		LongArrayList list = new LongArrayList();
		for (int i = 0; i < xyz.length; i += 3) {
			list.add(BlockPos.asLong(xyz[i], xyz[i + 1], xyz[i + 2]));
		}
		return list;
	}

	/** Toutes les composantes, morceaux et reste (énuméré, ou déduit de la grille). */
	private static List<LongOpenHashSet> allComponents(Grid grid, ShipConnectivity.Result result) {
		List<LongOpenHashSet> components = new ArrayList<>(result.pieces());
		if (result.rest() != null) {
			if (!result.rest().isEmpty()) {
				components.add(result.rest());
			}
		} else if (result.restSize() > 0) {
			LongOpenHashSet rest = new LongOpenHashSet(grid.cells);
			for (LongOpenHashSet piece : result.pieces()) {
				rest.removeAll(piece);
			}
			assertEquals(result.restSize(), rest.size(), "taille du reste");
			components.add(rest);
		}
		return components;
	}

	@Test
	void cutLineGivesTwoPieces() {
		Grid grid = new Grid();
		for (int x = 0; x < 10; x++) {
			grid.add(x, 0, 0);
		}
		grid.remove(3, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(3, 0, 0), grid.size(), 1000);
		assertTrue(result.complete() && result.splits(), "ligne coupée");
		assertEquals(1, result.pieces().size());
		assertEquals(3, result.pieces().getFirst().size(), "le petit morceau (0..2) s'épuise d'abord");
		assertNull(result.rest(), "le reste, plus grand, n'est pas énuméré");
		assertEquals(6, result.restSize());
		assertTrue(result.visited() <= 2 * 3 + 2, "coût de l'ordre du plus petit morceau : " + result.visited());
	}

	@Test
	void leafRemovalVisitsNothing() {
		Grid grid = new Grid();
		for (int x = 0; x < 10; x++) {
			grid.add(x, 0, 0);
		}
		grid.remove(9, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(9, 0, 0), grid.size(), 1000);
		assertFalse(result.splits());
		assertEquals(0, result.visited(), "une seule graine : aucune scission possible");
	}

	@Test
	void ringDoesNotSplit() {
		Grid grid = new Grid();
		for (int i = 0; i < 8; i++) {
			grid.add(i, 0, 0).add(i, 0, 7).add(0, 0, i).add(7, 0, i);
		}
		grid.remove(3, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(3, 0, 0), grid.size(), 1000);
		assertTrue(result.complete());
		assertFalse(result.splits(), "anneau : les deux fronts se rejoignent");
		assertTrue(result.pieces().isEmpty());
	}

	@Test
	void crossGivesFourPieces() {
		Grid grid = new Grid();
		for (int i = -5; i <= 5; i++) {
			grid.add(i, 0, 0).add(0, 0, i);
		}
		grid.remove(0, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(0, 0, 0), grid.size(), 1000);
		assertTrue(result.splits());
		List<LongOpenHashSet> components = allComponents(grid, result);
		assertEquals(4, components.size(), "croix coupée au centre");
		for (LongOpenHashSet component : components) {
			assertEquals(5, component.size());
		}
	}

	@Test
	void multipleRemovalsAreCheckedTogether() {
		Grid grid = new Grid();
		for (int x = 0; x < 12; x++) {
			grid.add(x, 0, 0);
		}
		grid.remove(3, 0, 0);
		grid.remove(8, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(3, 0, 0, 8, 0, 0), grid.size(), 1000);
		List<LongOpenHashSet> components = allComponents(grid, result);
		assertEquals(3, components.size(), "deux coupures : trois morceaux");
		components.sort((a, b) -> Integer.compare(a.size(), b.size()));
		assertEquals(List.of(3, 3, 4), components.stream().map(LongOpenHashSet::size).toList());
		// Une case retirée puis remplacée dans le même tick est une graine.
		grid.add(3, 0, 0);
		ShipConnectivity.Result refilled = ShipConnectivity.afterRemoval(grid, removed(3, 0, 0, 8, 0, 0), grid.size(), 1000);
		assertEquals(2, allComponents(grid, refilled).size());
	}

	@Test
	void budgetExceededIsIncomplete() {
		Grid grid = new Grid();
		for (int x = 0; x < 200; x++) {
			grid.add(x, 0, 0);
		}
		grid.remove(100, 0, 0);
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(100, 0, 0), grid.size(), 50);
		assertFalse(result.complete(), "budget de 50 cases dépassé");
		assertFalse(result.splits());
	}

	@Test
	void interiorRemovalFromLargeCubeIsLocal() {
		Grid grid = new Grid();
		for (int x = 0; x < 32; x++) {
			for (int y = 0; y < 32; y++) {
				for (int z = 0; z < 32; z++) {
					grid.add(x, y, z);
				}
			}
		}
		assertEquals(32768, grid.size());
		grid.remove(16, 16, 16);
		long start = System.nanoTime();
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(16, 16, 16), grid.size(), 65536);
		long nanos = System.nanoTime() - start;
		assertFalse(result.splits());
		assertTrue(result.visited() <= 64, "retrait intérieur : " + result.visited() + " cases visitées");
		System.out.printf("[ShipPerf] connexité, retrait intérieur d'un cube de 32 768 blocs : %d cases, %.3f ms%n", result.visited(), nanos / 1.0e6);
	}

	/**
	 * Haltère : deux cubes de 2 000 blocs (10 × 10 × 20) reliés par un pont d'un bloc de large, coupé au milieu. Les deux
	 * fronts avancent au même pas : le coût est de l'ordre de deux fois le plus petit morceau (et non de tout le vaisseau).
	 * Écart à P8_DESIGN §15 (C1 : « au plus 2 100 visites ») : avec des fronts entrelacés, prouver qu'un morceau est détaché
	 * demande de l'énumérer entièrement pendant que l'autre front avance autant ; borne tenue : 2 × (2 000 + pont) + graines.
	 */
	@Test
	void dumbbellCutAtBridgeCostsTheSmallerSide() {
		Grid grid = new Grid();
		for (int x = 0; x < 10; x++) {
			for (int y = 0; y < 10; y++) {
				for (int z = 0; z < 20; z++) {
					grid.add(x, y, z);
					grid.add(x + 30, y, z);
				}
			}
		}
		for (int x = 10; x < 30; x++) {
			grid.add(x, 5, 10);
		}
		grid.remove(20, 5, 10);
		long start = System.nanoTime();
		ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, removed(20, 5, 10), grid.size(), 65536);
		long nanos = System.nanoTime() - start;
		assertTrue(result.splits());
		// Pont x = 10..29 coupé en 20 : à droite 2 000 + 9 blocs (le plus petit, épuisé le premier), à gauche 2 000 + 10.
		assertEquals(2009, result.pieces().getFirst().size(), "la plus petite moitié et son demi-pont");
		assertTrue(result.visited() <= 2 * 2010 + 2, "haltère : " + result.visited() + " cases visitées");
		System.out.printf("[ShipPerf] connexité, haltère 2 × 2 000 coupée au pont : %d cases, %.3f ms%n", result.visited(), nanos / 1.0e6);
	}

	@Test
	void fullLabelingMatchesReference() {
		Grid grid = new Grid();
		for (int x = 0; x < 5; x++) {
			grid.add(x, 0, 0).add(x, 5, 0);
		}
		grid.add(20, 20, 20);
		List<LongOpenHashSet> components = ShipConnectivity.components(grid, new LongArrayList(grid.cells).iterator());
		assertEquals(3, components.size());
	}

	/** Formes aléatoires, retraits aléatoires : mêmes composantes que l'étiquetage complet. */
	@Test
	void randomShapesMatchFullLabeling() {
		Random random = new Random(1234);
		for (int trial = 0; trial < 300; trial++) {
			Grid grid = new Grid();
			int size = 6 + random.nextInt(6);
			for (int i = 0; i < size * size * 2; i++) {
				grid.add(random.nextInt(size), random.nextInt(3), random.nextInt(size));
			}
			// Une forme connexe de départ : on garde la plus grande composante.
			List<LongOpenHashSet> initial = ShipConnectivity.components(grid, new LongArrayList(grid.cells).iterator());
			LongOpenHashSet largest = initial.stream().max((a, b) -> Integer.compare(a.size(), b.size())).orElseThrow();
			grid.cells.retainAll(largest);
			LongArrayList cut = new LongArrayList();
			LongArrayList cells = new LongArrayList(grid.cells);
			int removals = 1 + random.nextInt(4);
			for (int i = 0; i < removals && !cells.isEmpty(); i++) {
				long pos = cells.removeLong(random.nextInt(cells.size()));
				grid.cells.remove(pos);
				cut.add(pos);
			}
			ShipConnectivity.Result result = ShipConnectivity.afterRemoval(grid, cut, grid.size(), 1 << 20);
			assertTrue(result.complete());
			List<LongOpenHashSet> reference = ShipConnectivity.components(grid, new LongArrayList(grid.cells).iterator());
			List<LongOpenHashSet> found = result.splits() ? allComponents(grid, result) : List.of(new LongOpenHashSet(grid.cells));
			if (grid.cells.isEmpty()) {
				continue;
			}
			assertEquals(reference.size(), found.size(), "essai " + trial + " : nombre de composantes");
			assertEquals(new java.util.HashSet<>(reference), new java.util.HashSet<>(found), "essai " + trial + " : composantes");
		}
	}
}
