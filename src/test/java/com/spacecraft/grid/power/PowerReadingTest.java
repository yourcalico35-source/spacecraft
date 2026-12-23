package com.spacecraft.grid.power;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Relevé par nœud d'une résolution ({@link PowerReading}, 2026-12-22) : valeurs du calcul lui-même (tiré = demande × satisfaction,
 * disponible lu avant la combustion), durée de vie d'un tick, une résolution par demande, et aucun effet sur le résultat.
 */
class PowerReadingTest {
	private static final double EPS = 1.0E-9;
	private static final double ONE_HOUR = 1.0;
	private static final long NOW = 1000;

	@Test
	void drawnIsDemandTimesSatisfactionOfItsClass() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 0.3));
		Consumer life = new Consumer(PowerPriority.LIFE_SUPPORT, 0.1);
		Consumer refinery = new Consumer(PowerPriority.FACTORY, 0.3);
		Consumer assembler = new Consumer(PowerPriority.FACTORY, 0.1);
		Consumer charging = new Consumer(PowerPriority.CHARGING, 0.1);
		Consumer negative = new Consumer(PowerPriority.FACTORY, -1.0);
		for (Consumer consumer : List.of(charging, refinery, life, assembler, negative)) {
			network.add(consumer);
		}
		network.requestReading();
		PowerReport report = network.resolve(ONE_HOUR, NOW);
		PowerReading reading = network.reading(NOW);

		assertNotNull(reading);
		assertEquals(0.1, reading.drawn(life), EPS, "classe servie en premier");
		// 0,2 MW restants pour 0,4 MW demandés dans la classe : moitié pour chacun.
		assertEquals(0.15, reading.drawn(refinery), EPS);
		assertEquals(0.05, reading.drawn(assembler), EPS);
		assertEquals(0.0, reading.drawn(charging), EPS, "plus rien pour la dernière classe");
		assertEquals(0.0, reading.drawn(negative), EPS, "demande négative comptée 0, comme dans la résolution");
		assertEquals(0.0, reading.drawn(new Consumer(PowerPriority.FACTORY, 0.3)), EPS, "nœud absent : 0");
		double total = 0;
		for (PowerConsumer consumer : network.consumers()) {
			total += reading.drawn(consumer);
		}
		assertEquals(report.totalSupplied(), total, EPS, "somme des parts = puissance livrée");
	}

	@Test
	void demandIsTheOneUsedByTheResolution() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 1.0));
		// Demande qui retombe dès qu'elle est servie : une relecture donnerait 0.
		Consumer pulse = new Consumer(PowerPriority.UTILITY, 0.4) {
			@Override
			public void onPowerSupplied(double satisfaction) {
				demand = 0;
			}
		};
		network.add(pulse);
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		assertEquals(0.4, network.reading(NOW).drawn(pulse), EPS);
	}

	@Test
	void availableIsReadBeforeTheFuelBurns() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.2);
		Producer engine = new Producer(PowerProducer.PowerSource.FUEL, 0.5) {
			@Override
			public void onOutput(double outputMW) {
				max = 0;
			}
		};
		network.add(solar);
		network.add(engine);
		network.add(new Consumer(PowerPriority.UTILITY, 0.3));
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		PowerReading reading = network.reading(NOW);

		assertEquals(0.0, engine.availableOutput(), EPS, "réservoir vidé par la résolution");
		assertEquals(0.5, reading.available(engine), EPS);
		assertEquals(0.1, reading.produced(engine), EPS);
		assertEquals(0.2, reading.available(solar), EPS);
		assertEquals(0.2, reading.produced(solar), EPS);
	}

	@Test
	void storageFlowIsPositiveWhenChargingAndNegativeWhenDischarging() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.3);
		Consumer load = new Consumer(PowerPriority.UTILITY, 0.0);
		Battery big = new Battery(0.5, 1.0, 0.4);
		Battery small = new Battery(0.5, 1.0, 0.2);
		for (Object node : List.of(solar, load, big, small)) {
			network.add(node);
		}
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		assertEquals(0.2, network.reading(NOW).flow(big), EPS, "0,3 MW de surplus, au prorata");
		assertEquals(0.1, network.reading(NOW).flow(small), EPS);

		load.demand = 0.6;
		network.requestReading();
		network.resolve(ONE_HOUR, NOW + 1);
		assertEquals(-0.2, network.reading(NOW + 1).flow(big), EPS, "0,3 MW de déficit, au prorata");
		assertEquals(-0.1, network.reading(NOW + 1).flow(small), EPS);
	}

	@Test
	void validForItsTickAndTheNextLikeSuppliedPower() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Consumer(PowerPriority.UTILITY, 0.1));
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		SuppliedPower supplied = new SuppliedPower();
		supplied.set(1.0, NOW);
		for (long at = NOW - 1; at <= NOW + 2; at++) {
			assertEquals(supplied.valid(at), network.reading(at) != null, "même règle qu'un nœud, au tick " + at);
		}
		assertNotNull(network.reading(NOW + 1));
		assertNull(network.reading(NOW + 2));
	}

	@Test
	void oneRequestServesOneResolution() {
		PowerNetwork network = new PowerNetwork();
		Consumer consumer = new Consumer(PowerPriority.UTILITY, 0.1);
		network.add(consumer);
		network.resolve(ONE_HOUR, NOW);
		assertNull(network.reading(NOW), "rien demandé, rien noté");

		network.requestReading();
		assertTrue(network.readingRequested());
		network.resolve(ONE_HOUR, NOW);
		assertFalse(network.readingRequested(), "demande consommée");
		assertNotNull(network.reading(NOW));
		network.resolve(ONE_HOUR, NOW);
		assertNull(network.reading(NOW), "la résolution suivante l'oublie");

		// Sans horloge du jeu : la demande est prise, mais aucun relevé n'est jamais valable.
		network.requestReading();
		network.resolve(ONE_HOUR);
		assertFalse(network.readingRequested());
		assertNull(network.reading(NOW));
		assertNull(network.reading(Long.MIN_VALUE));

		// Réseau vidé : sortie anticipée, la demande est prise quand même et l'ancien relevé oublié.
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		network.remove(consumer);
		network.requestReading();
		network.resolve(ONE_HOUR, NOW);
		assertFalse(network.readingRequested());
		assertNull(network.reading(NOW));
	}

	@Test
	void adoptedOnlyIfRequested() {
		PowerNetwork source = new PowerNetwork();
		source.add(new Consumer(PowerPriority.UTILITY, 0.1));
		source.requestReading();
		source.resolve(ONE_HOUR, NOW);
		PowerReading shared = source.reading(NOW);
		PowerNetwork member = new PowerNetwork();
		member.adoptReading(shared);
		assertNull(member.reading(NOW), "membre qui n'a rien demandé");
		member.requestReading();
		member.adoptReading(shared);
		assertNotNull(member.reading(NOW));
		assertFalse(member.readingRequested());
		member.adoptReading(shared);
		assertNull(member.reading(NOW), "sans nouvelle demande, oublié");
	}

	/** Même suite de résolutions avec et sans relevé : bilans et valeurs notifiées identiques au bit près. */
	@Test
	void requestingChangesNothingInTheResult() {
		assertArrayEquals(run(false), run(true));
	}

	private static double[] run(boolean requested) {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.17);
		Producer engine = new Producer(PowerProducer.PowerSource.FUEL, 0.13);
		Consumer life = new Consumer(PowerPriority.LIFE_SUPPORT, 0.05);
		Consumer factory = new Consumer(PowerPriority.FACTORY, 0.7);
		Battery battery = new Battery(0.3, 1.0, 0.21);
		for (Object node : List.of(solar, engine, life, factory, battery)) {
			network.add(node);
		}
		List<Double> seen = new ArrayList<>();
		for (int tick = 0; tick < 40; tick++) {
			factory.demand = tick % 2 == 0 ? 0.7 : 0.02;
			if (requested) {
				network.requestReading();
			}
			PowerReport report = network.resolve(0.1, NOW + tick);
			seen.addAll(List.of(report.renewableUsed(), report.fuelUsed(), report.batteryCharge(), report.batteryDischarge(), report.storedMWh(),
				report.totalSupplied(), solar.lastOutput, engine.lastOutput, life.satisfaction, factory.satisfaction, battery.stored, battery.lastFlow));
		}
		return seen.stream().mapToDouble(Double::doubleValue).toArray();
	}

	private static class Producer implements PowerProducer {
		private final PowerSource source;
		protected double max;
		private double lastOutput = -1;

		Producer(PowerSource source, double max) {
			this.source = source;
			this.max = max;
		}

		@Override
		public PowerSource source() {
			return source;
		}

		@Override
		public double availableOutput() {
			return max;
		}

		@Override
		public void onOutput(double outputMW) {
			lastOutput = outputMW;
		}
	}

	private static class Consumer implements PowerConsumer {
		private final PowerPriority priority;
		protected double demand;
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
		private double lastFlow;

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
			lastFlow = flowMW;
		}
	}
}
