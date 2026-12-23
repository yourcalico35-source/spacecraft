package com.spacecraft.grid.link;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReading;
import com.spacecraft.grid.power.PowerStorage;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Énergie partagée par les connecteurs (P8_DESIGN §5.7, étape B3) : une seule résolution par clé de tick pour des grilles
 * reliées, bilan adopté par tous ; une batterie sur A alimente une raffinerie sur B (B satisfaite, A se décharge) ; le nœud
 * d'un membre qui n'a pas tické est exclu ; une grille non reliée garde la résolution habituelle. Relevé par nœud (2026-12-22) :
 * remis aux seuls membres qui l'ont demandé, daté de l'horloge du jeu et non de la clé de tick.
 */
class PowerLinksTest {
	private static final double EPS = 1.0e-12;

	private TestLinkGraph graph;
	private TestLinkGraph.TestGrid a;
	private TestLinkGraph.TestGrid b;
	private Battery battery;
	private Consumer refinery;

	@BeforeEach
	void setUp() {
		PowerLinks.clear();
		graph = new TestLinkGraph();
		a = new TestLinkGraph.TestGrid();
		b = new TestLinkGraph.TestGrid();
		battery = new Battery(1.0, 1.0, 0.5);
		refinery = new Consumer(PowerPriority.FACTORY, 0.2);
		a.power.add(battery);
		b.power.add(refinery);
		graph.link(graph.connector(a, BlockPos.ZERO), graph.connector(b, new BlockPos(5, 0, 0)));
	}

	@Test
	void batteryOnAFeedsRefineryOnBOncePerTick() {
		// Premier tick : aucune grille n'a encore tické, chacune est résolue seule.
		PowerLinks.resolve(graph, a, 99);
		PowerLinks.resolve(graph, b, 99);
		assertEquals(0, PowerLinks.combinedResolutions);
		double before = battery.stored;
		PowerLinks.resolve(graph, a, 100);
		double afterFirst = battery.stored;
		PowerLinks.resolve(graph, b, 100);
		assertEquals(1, PowerLinks.combinedResolutions, "une seule résolution pour la clé");
		assertEquals(afterFirst, battery.stored, EPS, "la seconde grille saute la résolution");
		assertEquals(1.0, refinery.satisfaction, EPS, "raffinerie de B satisfaite");
		assertEquals(before - 0.2 * PowerNetwork.TICK_HOURS, battery.stored, EPS, "batterie de A déchargée de 0,2 MW pendant un tick");
		assertSame(a.power.lastReport(), b.power.lastReport(), "bilan adopté par les deux grilles");
		assertEquals(0.2, a.power.lastReport().batteryDischarge(), EPS);
	}

	@Test
	void memberThatDidNotTickIsExcluded() {
		// Premier tick : B a tické (clé 99), A le fait à la clé 100 : B est inclus.
		PowerLinks.resolve(graph, b, 99);
		refinery.satisfaction = -1;
		PowerLinks.resolve(graph, a, 101);
		assertEquals(-1.0, refinery.satisfaction, EPS, "B n'a pas tické depuis 99 : exclu à la clé 101");
		PowerLinks.resolve(graph, b, 101);
		assertEquals(0.0, refinery.satisfaction, EPS, "B résolu seul : aucune source");
	}

	@Test
	void unlinkedGridResolvesAlone() {
		graph.unlink(graph.connectorsOn(a).getFirst());
		PowerLinks.resolve(graph, b, 100);
		assertEquals(0.0, refinery.satisfaction, EPS);
		PowerLinks.resolve(graph, b, 100);
		assertEquals(0, PowerLinks.combinedResolutions);
		assertEquals(1.0, battery.stored, EPS, "la batterie de A n'est pas sollicitée");
	}

	@Test
	void readingOnlyReachesTheMembersThatAsked() {
		PowerLinks.resolve(graph, a, 99);
		PowerLinks.resolve(graph, b, 99);
		a.power.requestReading();
		// Horloge du jeu loin de la clé de tick : c'est elle qui date le relevé.
		PowerLinks.resolve(graph, b, 100, 5000);
		assertEquals(1, PowerLinks.combinedResolutions);
		PowerReading reading = a.power.reading(5000);
		assertNotNull(reading, "A l'a demandé, la résolution menée par B le lui remet");
		assertEquals(0.2, reading.drawn(refinery), EPS, "les nœuds de B y sont");
		assertEquals(-0.2, reading.flow(battery), EPS, "ceux de A aussi");
		assertSame(reading, a.power.reading(5001), "valable au tick suivant");
		assertNull(a.power.reading(5002), "puis périmé");
		assertNull(a.power.reading(100), "la clé de tick n'est pas son horloge");
		assertNull(b.power.reading(5000), "B n'avait rien demandé");
		assertFalse(a.power.readingRequested(), "demande consommée");

		PowerLinks.resolve(graph, a, 101, 5001);
		assertNull(a.power.reading(5001), "sans nouvelle demande, le relevé disparaît");
		PowerLinks.resolve(graph, b, 101, 5001);

		a.power.requestReading();
		b.power.requestReading();
		PowerLinks.resolve(graph, a, 102, 5002);
		assertNotNull(a.power.reading(5002));
		assertSame(a.power.reading(5002), b.power.reading(5002), "un seul relevé pour les deux demandeurs");
	}

	@Test
	void readingOfAnExcludedOrLoneMember() {
		// B n'a pas tické : A est résolu seul, son relevé n'a pas les nœuds de B, et la demande de B attend toujours.
		a.power.requestReading();
		b.power.requestReading();
		PowerLinks.resolve(graph, a, 200, 7000);
		PowerReading alone = a.power.reading(7000);
		assertNotNull(alone);
		assertEquals(0.0, alone.drawn(refinery), EPS, "membre non tiqué absent");
		assertEquals(0.0, alone.flow(battery), EPS);
		assertNull(b.power.reading(7000));
		assertTrue(b.power.readingRequested(), "B pas encore résolu");

		// Grille sans lien : même règle.
		graph.unlink(graph.connectorsOn(a).getFirst());
		PowerLinks.resolve(graph, b, 201, 7001);
		assertNotNull(b.power.reading(7001));
		assertEquals(0.0, b.power.reading(7001).drawn(refinery), EPS, "aucune source : rien de tiré");
	}

	private static final class Consumer implements PowerConsumer {
		private final PowerPriority priority;
		private final double demand;
		private double satisfaction = -1;

		Consumer(PowerPriority priority, double demand) {
			this.priority = priority;
			this.demand = demand;
		}

		@Override
		public PowerPriority priority() {
			return priority;
		}

		@Override
		public double demand() {
			return demand;
		}

		@Override
		public double maxDemand() {
			return demand;
		}

		@Override
		public void onPowerSupplied(double satisfaction) {
			this.satisfaction = satisfaction;
		}
	}

	private static final class Battery implements PowerStorage {
		private final double capacity;
		private final double maxPower;
		private double stored;

		Battery(double stored, double capacity, double maxPower) {
			this.stored = stored;
			this.capacity = capacity;
			this.maxPower = maxPower;
		}

		@Override
		public double stored() {
			return stored;
		}

		@Override
		public double capacity() {
			return capacity;
		}

		@Override
		public double maxInput() {
			return maxPower;
		}

		@Override
		public double maxOutput() {
			return maxPower;
		}

		@Override
		public void onStorageResolved(double storedMWh, double flowMW) {
			stored = storedMWh;
		}
	}
}
