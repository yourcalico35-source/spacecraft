package com.spacecraft.grid.power;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.space.gravity.ArtificialGravity;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/**
 * Combustible des réacteurs (P6B_DESIGN §5, §10) : combustion proportionnelle à la puissance tirée, lingots entamés un à
 * un, aucune production sans uranium ; cibles (e), (f) et (g) avec le vrai {@link PowerNetwork}.
 */
class ReactorFuelTest {
	private static final double TICK = PowerNetwork.TICK_HOURS;

	/** Réacteur de test : comptabilité réelle ({@link ReactorFuel}) et lingots comptés. */
	private static final class Reactor implements PowerProducer {
		final ReactorFuel fuel = new ReactorFuel();
		final double maxMW;
		int ingots;
		int consumed;
		double lastOutput;

		Reactor(BlockDefinitions.ReactorDefinition definition, int ingots) {
			this.maxMW = definition.maxOutputMW();
			this.ingots = ingots;
		}

		@Override
		public PowerSource source() {
			return PowerSource.FUEL;
		}

		@Override
		public double availableOutput() {
			return fuel.available(maxMW, ingots, TICK);
		}

		@Override
		public void onOutput(double outputMW) {
			lastOutput = outputMW;
			consumed += fuel.burn(outputMW, TICK, new ReactorFuel.IngotSupply() {
				@Override
				public int ingots() {
					return ingots;
				}

				@Override
				public boolean takeOne() {
					if (ingots <= 0) {
						return false;
					}
					ingots--;
					return true;
				}
			});
		}
	}

	private static final class Load implements PowerConsumer {
		final double demand;
		double satisfaction = 1.0;

		Load(double demand) {
			this.demand = demand;
		}

		@Override
		public PowerPriority priority() {
			return PowerPriority.UTILITY;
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

	@Test
	void burnFollowsTheDrawnPower() {
		Reactor reactor = new Reactor(BlockDefinitions.SMALL_REACTOR, 2);
		// 0,5 MW pendant 3600 ticks (3 min) : 0,025 MWh, un lingot entamé.
		for (int tick = 0; tick < 3600; tick++) {
			reactor.onOutput(0.5);
		}
		assertEquals(1, reactor.consumed, "un lingot entamé");
		assertEquals(1, reactor.ingots);
		assertEquals(BlockDefinitions.URANIUM_INGOT_MWH - 0.025, reactor.fuel.fuelMWh(), 1.0e-9);
		// Énergie conservée : restante + brûlée = initiale.
		double total = reactor.fuel.totalMWh(reactor.ingots);
		assertEquals(2 * BlockDefinitions.URANIUM_INGOT_MWH - 0.025, total, 1.0e-9);
	}

	@Test
	void noFuelNoOutput() {
		Reactor reactor = new Reactor(BlockDefinitions.LARGE_REACTOR, 0);
		assertEquals(0.0, reactor.availableOutput(), 0.0);
		reactor.fuel.setFuelMWh(1.0e-6);
		double available = reactor.availableOutput();
		assertTrue(available > 0.0 && available < BlockDefinitions.LARGE_REACTOR.maxOutputMW(), "bornée par le reste du lingot : " + available);
		reactor.onOutput(available);
		assertEquals(0.0, reactor.fuel.fuelMWh(), 1.0e-12);
		assertEquals(0.0, reactor.availableOutput(), 0.0);
	}

	@Test
	void fuelIsClampedWhenRead() {
		ReactorFuel fuel = new ReactorFuel();
		fuel.setFuelMWh(5.0);
		assertEquals(BlockDefinitions.URANIUM_INGOT_MWH, fuel.fuelMWh(), 0.0, "au plus un lingot entamé");
		fuel.setFuelMWh(Double.NaN);
		assertEquals(0.0, fuel.fuelMWh(), 0.0);
		fuel.setFuelMWh(-1.0);
		assertEquals(0.0, fuel.fuelMWh(), 0.0);
	}

	/** Minutes réelles par lingot pour une grille qui tire {@code demandMW} d'un réacteur ; vérifie la pleine satisfaction. */
	private static double minutesPerIngot(BlockDefinitions.ReactorDefinition definition, double demandMW) {
		Reactor reactor = new Reactor(definition, 64);
		Load load = new Load(demandMW);
		PowerNetwork network = new PowerNetwork();
		network.add(reactor);
		network.add(load);
		int ticks = 0;
		while (reactor.consumed < 3 && ticks < 10_000_000) {
			network.resolve();
			assertEquals(1.0, load.satisfaction, 1.0e-9, "demande de " + demandMW + " MW rationnée");
			ticks++;
		}
		// Deux lingots entiers brûlés entre la première entame (premier tick) et la troisième.
		return ticks / 1200.0 / 2.0;
	}

	/** Cible (e) : base industrielle autonome (≈ 639 kW) sur un petit réacteur, un lingot pour ≈ 7,8 min réelles. */
	@Test
	void smallReactorRunsAnIndustrialBase() {
		double base = BlockDefinitions.SURVIVAL_KIT.powerMW() + 2 * BlockDefinitions.REFINERY.powerMW() + 2 * BlockDefinitions.ASSEMBLER.powerMW()
			+ BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.powerMW() + BlockDefinitions.MEDICAL_ROOM.powerMW()
			+ ArtificialGravity.powerMW(BlockDefinitions.GRAVITY_DEFAULT_HALF_X, BlockDefinitions.GRAVITY_DEFAULT_HALF_Y,
				BlockDefinitions.GRAVITY_DEFAULT_HALF_Z, 1.0);
		assertEquals(0.639, base, 0.001, "base industrielle (MW)");
		assertTrue(base < BlockDefinitions.SMALL_REACTOR.maxOutputMW());
		double minutes = minutesPerIngot(BlockDefinitions.SMALL_REACTOR, base);
		assertEquals(7.8, minutes, 0.1, String.format(Locale.ROOT, "minutes par lingot : %.1f", minutes));
	}

	/** Cible (f) : vaisseau de référence (250 t) en vol stationnaire (0,75 MW) sur un petit réacteur ; le plein régime (1,14 MW) demande une batterie en plus. */
	@Test
	void smallReactorPowersTheReferenceShip() {
		double full = 4 * BlockDefinitions.ATMOSPHERIC_THRUSTER.maxPowerMW() + BlockDefinitions.GYROSCOPE.maxPowerMW();
		assertEquals(1.14, full, 1.0e-9);
		assertTrue(full > BlockDefinitions.SMALL_REACTOR.maxOutputMW());
		assertTrue(full < BlockDefinitions.SMALL_REACTOR.maxOutputMW() + BlockDefinitions.BATTERY.maxOutputMW());
		double minutes = minutesPerIngot(BlockDefinitions.SMALL_REACTOR, 0.75);
		assertEquals(6.67, minutes, 0.1, String.format(Locale.ROOT, "vol stationnaire, minutes par lingot : %.1f", minutes));
	}

	/** Cible (g) : plus gros vaisseau (≈ 3,4 kt, 48 propulseurs à 0,76) en vol stationnaire au sol sur trois grands réacteurs. */
	@Test
	void threeLargeReactorsPowerTheLargestShip() {
		double hover = 48 * BlockDefinitions.ATMOSPHERIC_THRUSTER.maxPowerMW() * 0.76;
		assertEquals(10.2, hover, 0.05);
		assertTrue(hover > 2 * BlockDefinitions.LARGE_REACTOR.maxOutputMW() && hover < 3 * BlockDefinitions.LARGE_REACTOR.maxOutputMW());
		double minutes = minutesPerIngot(BlockDefinitions.LARGE_REACTOR, hover / 3);
		assertEquals(1.47, minutes, 0.05, String.format(Locale.ROOT, "minutes par lingot : %.2f", minutes));
		assertEquals(5.0, BlockDefinitions.LARGE_REACTOR.maxOutputMW() / BlockDefinitions.SMALL_REACTOR.maxOutputMW(), 1.0e-9);
	}

	/** À pleine sortie : un lingot toutes les 5 min pour un petit réacteur, un par minute pour un grand. */
	@Test
	void fullOutputBurnsAnIngotEveryFiveMinutesOrEveryMinute() {
		assertEquals(5.0, minutesPerIngot(BlockDefinitions.SMALL_REACTOR, BlockDefinitions.SMALL_REACTOR.maxOutputMW()), 0.01);
		assertEquals(1.0, minutesPerIngot(BlockDefinitions.LARGE_REACTOR, BlockDefinitions.LARGE_REACTOR.maxOutputMW()), 0.01);
	}
}
