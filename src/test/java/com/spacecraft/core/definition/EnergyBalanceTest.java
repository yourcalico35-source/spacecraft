package com.spacecraft.core.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerProducer;
import com.spacecraft.grid.power.PowerStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.util.EasingType;
import org.junit.jupiter.api.Test;

/**
 * Cibles d'équilibrage de l'énergie (BACKLOG 18, tableau dans ARCHITECTURE §7), vérifiées en faisant tourner le vrai
 * {@link PowerNetwork} sur des journées Minecraft avec les valeurs de {@link BlockDefinitions}.
 *
 * <p>Soleil : courbe {@code visual/sun_angle} de l'overworld en 26.1.2 ({@code Timelines#bootstrap} : 0° à midi,
 * 360° un jour plus tard, adoucie par {@code EasingType.symmetricCubicBezier(0.362, 0.241)}). Un panneau à plein ciel
 * produit sa puissance crête × cos(angle), réévaluée toutes les 20 ticks comme {@code SolarPanelBlockEntity}.
 */
class EnergyBalanceTest {
	private static final EasingType SUN_EASE = EasingType.symmetricCubicBezier(0.362F, 0.241F);
	private static final int DAY_TICKS = 24_000;
	private static final int NOON = 6000;
	private static final int STEP_TICKS = 20;
	private static final double STEP_HOURS = STEP_TICKS * PowerNetwork.TICK_HOURS;
	private static final int STEPS_PER_DAY = DAY_TICKS / STEP_TICKS;
	/** Commande moyenne des propulseurs en pilotage normal (cible c) et sollicitation moyenne du gyroscope. */
	private static final double LOW_THROTTLE = 0.30;
	private static final double HIGH_THROTTLE = 0.40;
	private static final double GYRO_USAGE = 0.30;

	/** Éclairement d'une face tournée vers le ciel au tick {@code tick} de la journée (plein ciel, temps clair). */
	static double exposure(int tick) {
		float progress = Math.floorMod(tick - NOON, DAY_TICKS) / (float) DAY_TICKS;
		return Math.max(0.0, Math.cos(Math.toRadians(360.0 * SUN_EASE.apply(progress))));
	}

	/** Premier tick éclairé après la nuit. */
	static int sunrise() {
		for (int tick = NOON; tick < NOON + DAY_TICKS; tick += STEP_TICKS) {
			if (exposure(tick) == 0 && exposure(tick + STEP_TICKS) > 0) {
				return (tick + STEP_TICKS) % DAY_TICKS;
			}
		}
		throw new AssertionError("pas de lever de soleil");
	}

	/** Durée du jour (soleil levé), en ticks. */
	static int daylightTicks() {
		int lit = 0;
		for (int tick = 0; tick < DAY_TICKS; tick += STEP_TICKS) {
			if (exposure(tick) > 0) {
				lit += STEP_TICKS;
			}
		}
		return lit;
	}

	@Test
	void sunCurveMatchesTheDocumentedFigures() {
		double sum = 0;
		for (int tick = 0; tick < DAY_TICKS; tick += STEP_TICKS) {
			sum += exposure(tick);
		}
		double mean = sum / STEPS_PER_DAY;
		assertEquals(0.381, mean, 0.002, "éclairement moyen sur la journée");
		assertEquals(11.3, daylightTicks() / 1200.0, 0.1, "minutes de soleil par jour");
		double panelKWhPerDay = BlockDefinitions.SOLAR_PANEL.maxOutputMW() * mean * DAY_TICKS * PowerNetwork.TICK_HOURS * 1000;
		assertEquals(2.54, panelKWhPerDay, 0.01, "production journalière d'un panneau (kWh)");
	}

	/** Cible (a) : 8 panneaux et 1 batterie font tourner un kit de survie dès la première nuit, 7 en régime établi ; 6 ne suffisent pas. */
	@Test
	void eightPanelsAndOneBatteryRunASurvivalKitAroundTheClock() {
		double kit = BlockDefinitions.SURVIVAL_KIT.powerMW();
		Grid seven = new Grid(7, BlockDefinitions.SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		assertEquals(1.0, seven.run(sunrise(), 3), 1.0E-9, "7 panneaux + 1 batterie : kit rationné pendant le 3e jour");
		// Dès la première nuit, avec une batterie vide installée dans la matinée (2000 ticks avant midi).
		Grid firstDay = new Grid(8, BlockDefinitions.SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		assertEquals(1.0, firstDay.runFromStart(NOON - 2000, 1, true), 1.0E-9, "premier cycle depuis une batterie vide");

		Grid six = new Grid(6, BlockDefinitions.SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		assertTrue(six.run(sunrise(), 3) < 0.999, "6 panneaux ne doivent pas suffire au kit de survie");
		Grid noBattery = new Grid(7, BlockDefinitions.SOLAR_PANEL, 0, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		assertTrue(noBattery.run(sunrise(), 3) < 0.999, "sans batterie, le kit s'arrête la nuit");
	}

	/** Cible (b) : une raffinerie et un assembleur en continu demandent 25 à 30 panneaux (avec 1 batterie). */
	@Test
	void refineryAndAssemblerNeedTwentyFiveToThirtyPanels() {
		int needed = -1;
		for (int panels = 1; panels <= 40 && needed < 0; panels++) {
			Grid base = new Grid(panels, BlockDefinitions.SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0)
				.load(PowerPriority.FACTORY, BlockDefinitions.REFINERY.powerMW())
				.load(PowerPriority.FACTORY, BlockDefinitions.ASSEMBLER.powerMW());
			if (base.run(sunrise(), 4) > 0.999) {
				needed = panels;
			}
		}
		assertTrue(needed >= 25 && needed <= 30, "panneaux nécessaires à la raffinerie et à l'assembleur : " + needed);
		assertEquals(27, needed, "valeur documentée (ARCHITECTURE §7, README)");

		// Avec les panneaux avancés (deux fois plus), il en faut 14.
		int advanced = -1;
		for (int panels = 1; panels <= 20 && advanced < 0; panels++) {
			Grid base = new Grid(panels, BlockDefinitions.ADVANCED_SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0)
				.load(PowerPriority.FACTORY, BlockDefinitions.REFINERY.powerMW())
				.load(PowerPriority.FACTORY, BlockDefinitions.ASSEMBLER.powerMW());
			if (base.run(sunrise(), 4) > 0.999) {
				advanced = panels;
			}
		}
		assertEquals(14, advanced, "panneaux avancés nécessaires à la raffinerie et à l'assembleur");
	}

	/**
	 * Cible (c) : petit vaisseau (≈ 60 t), propulseurs atmosphériques commandés à 30–40 % en moyenne, un gyroscope à 30 %.
	 * 4 propulseurs avec 1 batterie et 6 propulseurs avec 2 batteries volent 5 à 10 minutes.
	 */
	@Test
	void smallShipFliesFiveToTenMinutes() {
		for (double throttle : new double[]{LOW_THROTTLE, HIGH_THROTTLE}) {
			double fourOne = flightMinutes(4, 1, throttle);
			double sixTwo = flightMinutes(6, 2, throttle);
			String label = String.format(Locale.ROOT, "commande %.0f %% : 4 propulseurs/1 batterie %.2f min, 6/2 %.2f min",
				throttle * 100, fourOne, sixTwo);
			assertTrue(fourOne >= 5 && fourOne <= 10, label);
			assertTrue(sixTwo >= 5 && sixTwo <= 10, label);
		}
		// Une batterie de base délivre assez de puissance pour 3 propulseurs atmosphériques à plein régime.
		assertTrue(BlockDefinitions.BATTERY.maxOutputMW() >= 3 * BlockDefinitions.ATMOSPHERIC_THRUSTER.maxPowerMW());
	}

	/** Cible (d) : 16 panneaux remplissent une batterie vide en une journée (avant le coucher) ; 12 n'y arrivent pas. */
	@Test
	void sixteenPanelsFillAnEmptyBatteryInOneDay() {
		int sixteen = ticksToFill(16);
		assertTrue(sixteen > 0 && sixteen <= daylightTicks(), "16 panneaux : batterie pleine après " + sixteen + " ticks");
		assertTrue(sixteen >= 0.75 * daylightTicks(), "16 panneaux : pas beaucoup plus vite qu'une journée (" + sixteen + " ticks)");
		int twelve = ticksToFill(12);
		assertTrue(twelve < 0 || twelve > daylightTicks(), "12 panneaux ne doivent pas la remplir en une journée (" + twelve + " ticks)");
	}

	/**
	 * Cible (h), espace (P6b) : soleil fixe à 50° au-dessus de l'horizon, sans météo ni nuit ; un panneau posé à plat reçoit
	 * 0,766 (15,3 kW en continu). Quatre panneaux font tourner un kit de survie sans batterie ; trois ne suffisent pas.
	 */
	@Test
	void fourFlatPanelsRunASurvivalKitInSpace() {
		double flat = com.spacecraft.space.solar.SunDirection.ofAngle(320.0F).y;
		assertEquals(0.766, flat, 0.001, "éclairement d'un panneau à plat dans l'espace");
		double kit = BlockDefinitions.SURVIVAL_KIT.powerMW();
		Grid four = new Grid(4, BlockDefinitions.SOLAR_PANEL, 0, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		Grid three = new Grid(3, BlockDefinitions.SOLAR_PANEL, 0, BlockDefinitions.BATTERY, 0.0).load(PowerPriority.LIFE_SUPPORT, kit);
		four.panels.forEach(panel -> panel.exposure = flat);
		three.panels.forEach(panel -> panel.exposure = flat);
		assertEquals(1.0, four.resolveFixed(), 1.0E-9, "4 panneaux à plat : kit alimenté en continu");
		assertTrue(three.resolveFixed() < 0.999, "3 panneaux ne suffisent pas");
		double kWhPerDay = BlockDefinitions.SOLAR_PANEL.maxOutputMW() * flat * DAY_TICKS * PowerNetwork.TICK_HOURS * 1000;
		assertEquals(5.1, kWhPerDay, 0.03, "production d'une journée de 20 min (kWh), ≈ 2 fois l'overworld");
	}

	/**
	 * Variantes avancées : plus productives, plus capacitives, et au moins aussi puissantes. La batterie avancée (2×2×2, REFONTE_BLOCS_PLAN
	 * D2) vaut huit anciennes batteries avancées d'une case : 24 fois la capacité de la batterie de base et 16 fois ses puissances, donc
	 * mieux que les huit batteries de base qui tiendraient à sa place.
	 */
	@Test
	void advancedVariantsOutclassTheBasicOnes() {
		assertEquals(2.0, BlockDefinitions.ADVANCED_SOLAR_PANEL.maxOutputMW() / BlockDefinitions.SOLAR_PANEL.maxOutputMW(), 1.0E-9);
		assertEquals(24.0, BlockDefinitions.ADVANCED_BATTERY.capacityMWh() / BlockDefinitions.BATTERY.capacityMWh(), 1.0E-9);
		assertEquals(16.0, BlockDefinitions.ADVANCED_BATTERY.maxInputMW() / BlockDefinitions.BATTERY.maxInputMW(), 1.0E-9);
		assertEquals(16.0, BlockDefinitions.ADVANCED_BATTERY.maxOutputMW() / BlockDefinitions.BATTERY.maxOutputMW(), 1.0E-9);
		assertTrue(BlockDefinitions.ADVANCED_BATTERY.capacityMWh() > 8 * BlockDefinitions.BATTERY.capacityMWh(), "mieux que 8 batteries");
		assertTrue(BlockDefinitions.ADVANCED_BATTERY.maxOutputMW() > 8 * BlockDefinitions.BATTERY.maxOutputMW(), "mieux que 8 batteries");
	}

	/** Minutes de vol, batteries pleines au départ, jusqu'au premier rationnement de la propulsion. */
	private static double flightMinutes(int thrusters, int batteries, double throttle) {
		double demand = thrusters * BlockDefinitions.ATMOSPHERIC_THRUSTER.maxPowerMW() * throttle
			+ BlockDefinitions.GYROSCOPE.maxPowerMW() * GYRO_USAGE;
		Grid ship = new Grid(0, BlockDefinitions.SOLAR_PANEL, batteries, BlockDefinitions.BATTERY, 1.0).load(PowerPriority.THRUSTERS, demand);
		for (int step = 1; step <= 60 * 60; step++) {
			if (ship.step(NOON) < 0.999) {
				return (step - 1) * STEP_TICKS / 1200.0;
			}
		}
		return Double.POSITIVE_INFINITY;
	}

	/** Ticks pour remplir une batterie vide depuis le lever du soleil, sans consommateur ; -1 au-delà de deux jours. */
	private static int ticksToFill(int panels) {
		Grid grid = new Grid(panels, BlockDefinitions.SOLAR_PANEL, 1, BlockDefinitions.BATTERY, 0.0);
		int start = sunrise();
		for (int step = 0; step < 2 * STEPS_PER_DAY; step++) {
			grid.step(start + step * STEP_TICKS);
			if (grid.batteries.getFirst().stored >= BlockDefinitions.BATTERY.capacityMWh() - 1.0E-12) {
				return (step + 1) * STEP_TICKS;
			}
		}
		return -1;
	}

	/** Grille de test : panneaux identiques, batteries identiques, consommateurs constants. */
	private static final class Grid {
		private final PowerNetwork network = new PowerNetwork();
		private final List<Panel> panels = new ArrayList<>();
		private final List<Battery> batteries = new ArrayList<>();
		private final List<Load> loads = new ArrayList<>();

		Grid(int panelCount, BlockDefinitions.PowerSourceDefinition panel, int batteryCount, BlockDefinitions.PowerStorageDefinition battery,
			double initialCharge) {
			for (int i = 0; i < panelCount; i++) {
				Panel node = new Panel(panel.maxOutputMW());
				panels.add(node);
				network.add(node);
			}
			for (int i = 0; i < batteryCount; i++) {
				Battery node = new Battery(battery, initialCharge * battery.capacityMWh());
				batteries.add(node);
				network.add(node);
			}
		}

		Grid load(PowerPriority priority, double demandMW) {
			Load load = new Load(priority, demandMW);
			loads.add(load);
			network.add(load);
			return this;
		}

		/** Un pas de 20 ticks au tick {@code tick} de la journée ; renvoie la plus faible satisfaction des consommateurs. */
		double step(int tick) {
			double sun = exposure(tick);
			for (Panel panel : panels) {
				panel.exposure = sun;
			}
			network.resolve(STEP_HOURS);
			double min = 1.0;
			for (Load load : loads) {
				min = Math.min(min, load.satisfaction);
			}
			return min;
		}

		/** Un pas avec l'éclairement déjà fixé sur chaque panneau (espace : soleil fixe) ; plus faible satisfaction. */
		double resolveFixed() {
			network.resolve(STEP_HOURS);
			double min = 1.0;
			for (Load load : loads) {
				min = Math.min(min, load.satisfaction);
			}
			return min;
		}

		/** {@code days} journées depuis {@code startTick} ; plus faible satisfaction pendant la dernière. */
		double run(int startTick, int days) {
			return runFromStart(startTick, days, false);
		}

		/** Idem ; {@code wholeRun} : plus faible satisfaction sur toute la durée plutôt que sur la dernière journée. */
		double runFromStart(int startTick, int days, boolean wholeRun) {
			double min = 1.0;
			for (int step = 0; step < days * STEPS_PER_DAY; step++) {
				double satisfaction = step(startTick + step * STEP_TICKS);
				if (wholeRun || step >= (days - 1) * STEPS_PER_DAY) {
					min = Math.min(min, satisfaction);
				}
			}
			return min;
		}
	}

	private static final class Panel implements PowerProducer {
		private final double peak;
		private double exposure;

		Panel(double peak) {
			this.peak = peak;
		}

		@Override
		public PowerSource source() {
			return PowerSource.RENEWABLE;
		}

		@Override
		public double availableOutput() {
			return peak * exposure;
		}
	}

	private static final class Load implements PowerConsumer {
		private final PowerPriority priority;
		private final double demand;
		private double satisfaction = 1.0;

		Load(PowerPriority priority, double demand) {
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
		private final BlockDefinitions.PowerStorageDefinition definition;
		private double stored;

		Battery(BlockDefinitions.PowerStorageDefinition definition, double stored) {
			this.definition = definition;
			this.stored = stored;
		}

		@Override
		public double stored() {
			return stored;
		}

		@Override
		public double capacity() {
			return definition.capacityMWh();
		}

		@Override
		public double maxInput() {
			return definition.maxInputMW();
		}

		@Override
		public double maxOutput() {
			return definition.maxOutputMW();
		}

		@Override
		public void onStorageResolved(double storedMWh, double flowMW) {
			stored = storedMWh;
		}
	}
}
