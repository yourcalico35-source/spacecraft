package com.spacecraft.grid.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Résolution du réseau électrique : pénurie, priorités, rationnement, batteries. */
class PowerNetworkTest {
	private static final double EPS = 1.0E-9;
	/** Une heure entière : rend les variations de stock lisibles (MW × 1 h = MWh). */
	private static final double ONE_HOUR = 1.0;

	@Test
	void surplusSolarServesConsumerAndChargesBattery() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.16);
		Consumer kit = new Consumer(PowerPriority.LIFE_SUPPORT, 0.05);
		Battery battery = new Battery(0.0, 1.0, 0.5, 0.5);
		network.add(solar);
		network.add(kit);
		network.add(battery);

		PowerReport report = network.resolve(ONE_HOUR);

		assertEquals(1.0, kit.satisfaction, EPS);
		assertEquals(0.11, battery.lastFlow, EPS);
		assertEquals(0.11, battery.stored, EPS);
		assertEquals(0.16, solar.lastOutput, EPS);
		assertEquals(0.11, report.batteryCharge(), EPS);
		assertEquals(0.0, report.batteryDischarge(), EPS);
		assertFalse(report.hasShortage());
	}

	@Test
	void shortageServesPrioritiesInOrder() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 0.3));
		Consumer life = new Consumer(PowerPriority.LIFE_SUPPORT, 0.1);
		Consumer utility = new Consumer(PowerPriority.UTILITY, 0.1);
		Consumer factory = new Consumer(PowerPriority.FACTORY, 0.2);
		Consumer charging = new Consumer(PowerPriority.CHARGING, 0.1);
		network.add(charging);
		network.add(factory);
		network.add(utility);
		network.add(life);

		PowerReport report = network.resolve(ONE_HOUR);

		assertEquals(1.0, life.satisfaction, EPS);
		assertEquals(1.0, utility.satisfaction, EPS);
		assertEquals(0.5, factory.satisfaction, EPS);
		assertEquals(0.0, charging.satisfaction, EPS);
		assertEquals(0.3, report.totalSupplied(), EPS);
		assertEquals(1.0, report.satisfaction(PowerPriority.DEFENSE), EPS, "une classe sans demande est satisfaite");
		assertTrue(report.hasShortage());
	}

	@Test
	void rationingIsProportionalWithinAClass() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 0.2));
		Consumer refinery = new Consumer(PowerPriority.FACTORY, 0.3);
		Consumer assembler = new Consumer(PowerPriority.FACTORY, 0.1);
		network.add(refinery);
		network.add(assembler);

		network.resolve(ONE_HOUR);

		assertEquals(0.5, refinery.satisfaction, EPS);
		assertEquals(0.5, assembler.satisfaction, EPS);
	}

	@Test
	void batteriesCoverTheDeficitWithinTheirOutputLimit() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 0.1));
		Consumer factory = new Consumer(PowerPriority.FACTORY, 0.8);
		Battery battery = new Battery(1.0, 1.0, 0.5, 0.5);
		network.add(factory);
		network.add(battery);

		PowerReport report = network.resolve(ONE_HOUR);

		// 0,1 MW de solaire + 0,5 MW de batterie (bridée par sa sortie) pour 0,8 MW demandés.
		assertEquals(0.6 / 0.8, factory.satisfaction, EPS);
		assertEquals(-0.5, battery.lastFlow, EPS);
		assertEquals(0.5, battery.stored, EPS);
		assertEquals(0.5, report.batteryDischarge(), EPS);
		assertEquals(0.0, report.batteryCharge(), EPS);
	}

	@Test
	void batteryDischargeIsLimitedByItsStoredEnergy() {
		PowerNetwork network = new PowerNetwork();
		Consumer kit = new Consumer(PowerPriority.LIFE_SUPPORT, 0.4);
		Battery battery = new Battery(0.1, 1.0, 0.5, 0.5);
		network.add(kit);
		network.add(battery);

		network.resolve(ONE_HOUR);

		assertEquals(0.25, kit.satisfaction, EPS);
		assertEquals(0.0, battery.stored, EPS);
	}

	@Test
	void batteriesShareDischargeProportionally() {
		PowerNetwork network = new PowerNetwork();
		Consumer factory = new Consumer(PowerPriority.FACTORY, 0.3);
		Battery big = new Battery(1.0, 1.0, 0.5, 0.4);
		Battery small = new Battery(1.0, 1.0, 0.5, 0.2);
		network.add(factory);
		network.add(big);
		network.add(small);

		network.resolve(ONE_HOUR);

		assertEquals(1.0, factory.satisfaction, EPS);
		assertEquals(-0.2, big.lastFlow, EPS);
		assertEquals(-0.1, small.lastFlow, EPS);
	}

	@Test
	void fullBatteryDoesNotOvercharge() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.4);
		Battery battery = new Battery(0.9, 1.0, 0.5, 0.5);
		network.add(solar);
		network.add(battery);

		PowerReport report = network.resolve(ONE_HOUR);

		assertEquals(1.0, battery.stored, EPS);
		assertEquals(0.1, battery.lastFlow, EPS);
		assertEquals(0.1, solar.lastOutput, EPS, "le panneau ne fournit que ce qui est absorbé");
		assertEquals(0.1, report.renewableUsed(), EPS);
	}

	@Test
	void fuelIsOnlyUsedWhenRenewableIsInsufficient() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.2);
		Producer reactor = new Producer(PowerProducer.PowerSource.FUEL, 1.0);
		Consumer thrusters = new Consumer(PowerPriority.THRUSTERS, 0.5);
		network.add(solar);
		network.add(reactor);
		network.add(thrusters);

		network.resolve(ONE_HOUR);
		assertEquals(1.0, thrusters.satisfaction, EPS);
		assertEquals(0.2, solar.lastOutput, EPS);
		assertEquals(0.3, reactor.lastOutput, EPS);

		thrusters.demand = 0.1;
		network.resolve(ONE_HOUR);
		assertEquals(0.0, reactor.lastOutput, EPS, "le solaire suffit : pas de carburant brûlé");
	}

	@Test
	void fuelSurplusRechargesBatteriesAfterRenewable() {
		PowerNetwork network = new PowerNetwork();
		Producer solar = new Producer(PowerProducer.PowerSource.RENEWABLE, 0.1);
		Producer reactor = new Producer(PowerProducer.PowerSource.FUEL, 1.0);
		Battery battery = new Battery(0.0, 1.0, 0.5, 0.5);
		network.add(solar);
		network.add(reactor);
		network.add(battery);

		network.resolve(ONE_HOUR);

		assertEquals(0.5, battery.lastFlow, EPS);
		assertEquals(0.1, solar.lastOutput, EPS);
		assertEquals(0.4, reactor.lastOutput, EPS);
	}

	@Test
	void networkWithoutProductionStarvesConsumers() {
		PowerNetwork network = new PowerNetwork();
		Consumer kit = new Consumer(PowerPriority.LIFE_SUPPORT, 0.05);
		network.add(kit);

		PowerReport report = network.resolve();

		assertEquals(0.0, kit.satisfaction, EPS);
		assertEquals(0.0, report.totalSupplied(), EPS);
		assertTrue(report.hasShortage());
	}

	@Test
	void standardTickConvertsMegawattsToMegawattHours() {
		PowerNetwork network = new PowerNetwork();
		network.add(new Producer(PowerProducer.PowerSource.RENEWABLE, 0.04));
		Battery battery = new Battery(0.0, 1.0, 0.5, 0.5);
		network.add(battery);

		for (int tick = 0; tick < 72000; tick++) {
			network.resolve();
		}

		// 72 000 ticks = 1 h de jeu réel : 0,04 MW pendant 1 h = 0,04 MWh.
		assertEquals(0.04, battery.stored, 1.0E-6);
	}

	@Test
	void nodeImplementingSeveralRolesIsRegisteredInEach() {
		PowerNetwork network = new PowerNetwork();
		assertTrue(network.add(new ProducingBattery()));
		assertFalse(network.add("pas un nœud"));
		assertEquals(1, network.resolve().producers());
		assertEquals(1, network.lastReport().storages());
	}

	@Test
	void removedNodeNoLongerTakesPart() {
		PowerNetwork network = new PowerNetwork();
		Consumer factory = new Consumer(PowerPriority.FACTORY, 0.2);
		Battery battery = new Battery(1.0, 1.0, 0.5, 0.5);
		network.add(factory);
		network.add(battery);
		network.resolve(ONE_HOUR);
		assertEquals(0.8, battery.stored, EPS);

		// Batterie déchargée avec son chunk : elle ne doit plus rien fournir.
		network.remove(battery);
		PowerReport report = network.resolve(ONE_HOUR);

		assertEquals(0.8, battery.stored, EPS);
		assertEquals(0.0, factory.satisfaction, EPS);
		assertEquals(0, report.storages());
	}

	@Test
	void emptyNetworkIsSkipped() {
		PowerNetwork network = new PowerNetwork();
		Consumer consumer = new Consumer(PowerPriority.FACTORY, 0.1);
		network.add(consumer);
		network.resolve(ONE_HOUR);
		network.remove(consumer);

		assertTrue(network.isEmpty());
		assertSame(PowerReport.EMPTY, network.resolve(ONE_HOUR));
		assertSame(PowerReport.EMPTY, network.lastReport());
	}

	@Test
	void rejectsNonPositiveDuration() {
		assertThrows(IllegalArgumentException.class, () -> new PowerNetwork().resolve(0));
	}

	private static final class Producer implements PowerProducer {
		private final PowerSource source;
		private final double max;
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

	private static final class Consumer implements PowerConsumer {
		private final PowerPriority priority;
		private double demand;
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

	private static class Battery implements PowerStorage {
		private final double capacity;
		private final double maxInput;
		private final double maxOutput;
		private double stored;
		private double lastFlow;

		Battery(double stored, double capacity, double maxInput, double maxOutput) {
			this.stored = stored;
			this.capacity = capacity;
			this.maxInput = maxInput;
			this.maxOutput = maxOutput;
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
			return maxInput;
		}

		@Override
		public double maxOutput() {
			return maxOutput;
		}

		@Override
		public void onStorageResolved(double storedMWh, double flowMW) {
			stored = storedMWh;
			lastFlow = flowMW;
		}
	}

	private static final class ProducingBattery extends Battery implements PowerProducer {
		ProducingBattery() {
			super(0, 1, 1, 1);
		}

		@Override
		public PowerSource source() {
			return PowerSource.RENEWABLE;
		}

		@Override
		public double availableOutput() {
			return 0;
		}
	}
}
