package com.spacecraft.grid.gas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Réserve de gaz d'un réseau (P5_DESIGN §7.2) : tampons des générateurs puisés d'abord, réservoirs au prorata,
 * insertion au prorata de la place libre, conservation, nœud retiré ignoré, jamais de stock négatif ni de dépassement.
 */
class GasPoolTest {
	/** Nœud de test : un réservoir (accepte et fournit) ou un tampon de générateur (fournit seulement, priorité 0). */
	private static final class Node implements GasNode {
		private final GasType gas;
		private final double capacity;
		private final boolean tank;
		private double amount;
		private boolean removed;

		Node(GasType gas, double capacity, double amount, boolean tank) {
			this.gas = gas;
			this.capacity = capacity;
			this.amount = amount;
			this.tank = tank;
		}

		@Override
		public double gasAmount(GasType type) {
			return type == gas ? amount : 0.0;
		}

		@Override
		public double gasCapacity(GasType type) {
			return type == gas ? capacity : 0.0;
		}

		@Override
		public boolean acceptsGas(GasType type) {
			return tank && type == gas;
		}

		@Override
		public boolean providesGas(GasType type) {
			return type == gas;
		}

		@Override
		public void setGasAmount(GasType type, double litres) {
			if (type == gas) {
				amount = litres;
			}
		}

		@Override
		public int extractPriority() {
			return tank ? 1 : 0;
		}

		@Override
		public boolean isRemoved() {
			return removed;
		}
	}

	private static Node tank(double capacity, double amount) {
		return new Node(GasType.OXYGEN, capacity, amount, true);
	}

	@Test
	void generatorBuffersAreDrawnFirst() {
		Node buffer = new Node(GasType.OXYGEN, 200, 150, false);
		Node tank = tank(20_000, 10_000);
		GasPool pool = new GasPool(List.of(tank, buffer));
		assertEquals(10_150, pool.available(GasType.OXYGEN), 1.0e-9);
		assertEquals(20_000, pool.capacity(GasType.OXYGEN), 1.0e-9, "le tampon ne compte pas dans la capacité");
		assertEquals(100, pool.extract(GasType.OXYGEN, 100), 1.0e-9);
		assertEquals(50, buffer.amount, 1.0e-9);
		assertEquals(10_000, tank.amount, 1.0e-9);
		assertEquals(200, pool.extract(GasType.OXYGEN, 200), 1.0e-9);
		assertEquals(0, buffer.amount, 1.0e-9);
		assertEquals(9_850, tank.amount, 1.0e-9);
	}

	@Test
	void tanksShareExtractionByContentAndInsertionByFreeSpace() {
		Node full = tank(20_000, 10_000);
		Node empty = tank(20_000, 0);
		Node half = tank(10_000, 5_000);
		GasPool pool = new GasPool(List.of(full, empty, half));
		assertEquals(4_000, pool.extract(GasType.OXYGEN, 4_000), 1.0e-9);
		assertEquals(10_000 - 4_000 * 10_000.0 / 15_000.0, full.amount, 1.0e-9);
		assertEquals(0, empty.amount, 0.0);
		assertEquals(5_000 - 4_000 * 5_000.0 / 15_000.0, half.amount, 1.0e-9);

		double freeFull = 20_000 - full.amount;
		double freeHalf = 10_000 - half.amount;
		double free = freeFull + 20_000 + freeHalf;
		assertEquals(free, pool.free(GasType.OXYGEN), 1.0e-9);
		double before = full.amount;
		assertEquals(3_000, pool.insert(GasType.OXYGEN, 3_000), 1.0e-9);
		assertEquals(before + 3_000 * freeFull / free, full.amount, 1.0e-9);
		assertEquals(3_000 * 20_000 / free, empty.amount, 1.0e-9);
	}

	@Test
	void removedNodesAreIgnored() {
		Node tank = tank(20_000, 8_000);
		Node gone = tank(20_000, 8_000);
		gone.removed = true;
		GasPool pool = new GasPool(List.of(tank, gone));
		assertEquals(8_000, pool.available(GasType.OXYGEN), 1.0e-9);
		assertEquals(8_000, pool.extract(GasType.OXYGEN, 50_000), 1.0e-9);
		assertEquals(8_000, gone.amount, 0.0, "un nœud retiré n'est jamais modifié");
		assertEquals(20_000, pool.insert(GasType.OXYGEN, 50_000), 1.0e-9);
		assertEquals(8_000, gone.amount, 0.0);
	}

	@Test
	void otherGasIsUntouched() {
		Node oxygen = tank(1_000, 500);
		Node hydrogen = new Node(GasType.HYDROGEN, 1_000, 500, true);
		GasPool pool = new GasPool(List.of(oxygen, hydrogen));
		assertEquals(500, pool.available(GasType.HYDROGEN), 1.0e-9);
		pool.extract(GasType.HYDROGEN, 200);
		assertEquals(500, oxygen.amount, 0.0);
		assertEquals(300, hydrogen.amount, 1.0e-9);
		assertEquals(0.3, pool.fillFraction(GasType.HYDROGEN), 1.0e-9);
		assertEquals(-1.0, new GasPool(List.of()).fillFraction(GasType.OXYGEN), 0.0, "aucun réservoir");
	}

	@Test
	void randomOperationsConserveGasAndStayInBounds() {
		Random random = new Random(42);
		List<Node> nodes = new ArrayList<>();
		for (int i = 0; i < 6; i++) {
			nodes.add(tank(1_000 + random.nextInt(5_000), random.nextInt(1_000)));
		}
		nodes.add(new Node(GasType.OXYGEN, 200, 120, false));
		GasPool pool = new GasPool(nodes);
		for (int step = 0; step < 2_000; step++) {
			double total = nodes.stream().mapToDouble(node -> node.amount).sum();
			double amount = random.nextDouble() * 3_000 - 500;
			double moved = random.nextBoolean() ? -pool.extract(GasType.OXYGEN, amount) : pool.insert(GasType.OXYGEN, amount);
			double after = nodes.stream().mapToDouble(node -> node.amount).sum();
			assertEquals(total + moved, after, 1.0e-6, "conservation au pas " + step);
			for (Node node : nodes) {
				assertTrue(node.amount >= -1.0e-9 && node.amount <= node.capacity + 1.0e-9, "borne au pas " + step + " : " + node.amount);
			}
		}
	}
}
