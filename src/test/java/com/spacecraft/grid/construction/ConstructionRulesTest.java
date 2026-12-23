package com.spacecraft.grid.construction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinition.ComponentGroup;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Règles pures de la construction (P4_DESIGN §2, étape 1) sur des définitions synthétiques en objets vanilla : soudure,
 * meulage, dégâts, paliers, seuil critique, bornage des entrées, et fuzzing de 100 000 opérations avec un comptable
 * indépendant (conservation exacte des unités, invariant I4).
 */
class ConstructionRulesTest {
	/** Comme la batterie de départ : fer×2, cuivre×2, redstone×3 (critique), fer×2 — 125 points, seuil 85. */
	private static ConstructionDefinition battery;
	/** Sans block entity : critique = dernière unité. */
	private static ConstructionDefinition armor;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		battery = ConstructionDefinition.of(List.of(new ComponentGroup(Items.IRON_INGOT, 2), new ComponentGroup(Items.COPPER_INGOT, 2),
			new ComponentGroup(Items.REDSTONE, 3), new ComponentGroup(Items.IRON_INGOT, 2)), 6, 6.0F, ConstructionDefinition.ALL_FACINGS);
		armor = ConstructionDefinition.of(List.of(new ComponentGroup(Items.IRON_INGOT, 4), new ComponentGroup(Items.GLASS, 2)), 5, 2.0F,
			ConstructionDefinition.ALL_FACINGS);
	}

	/** Inventaire de test : stock par objet et nombre maximal d'unités reçues. */
	private static final class TestSource implements ComponentSource {
		final Map<Item, Integer> stock = new HashMap<>();
		int capacity = Integer.MAX_VALUE;
		int received;
		int taken;
		int given;
		private int reserved;
		private final boolean infinite;

		TestSource(boolean infinite) {
			this.infinite = infinite;
		}

		TestSource with(Item item, int count) {
			stock.merge(item, count, Integer::sum);
			return this;
		}

		@Override
		public boolean tryTake(Item item) {
			if (infinite) {
				taken++;
				return true;
			}
			int count = stock.getOrDefault(item, 0);
			if (count <= 0) {
				return false;
			}
			stock.put(item, count - 1);
			taken++;
			return true;
		}

		@Override
		public boolean canAccept(Item item) {
			return received + reserved < capacity;
		}

		@Override
		public void reserve(Item item) {
			reserved++;
			stock.merge(item, 1, Integer::sum);
			given++;
		}

		@Override
		public void commit() {
			received += reserved;
			reserved = 0;
		}

		@Override
		public boolean infinite() {
			return infinite;
		}

		@Override
		public boolean receivesItems() {
			return true;
		}
	}

	@Test
	void derivedValuesMatchTheDesignTable() {
		assertEquals(9, battery.unitCount());
		assertEquals(125.0F, battery.maxIntegrity(), 1.0e-4);
		assertEquals(85.0F, battery.criticalIntegrity(), 1.0e-4);
		assertEquals(0.0F, battery.cumulative(0));
		assertEquals(40.0F, battery.cumulative(2), 1.0e-4);
		assertEquals(4, battery.totalOf(Items.IRON_INGOT));
		assertEquals(2, battery.mountedOf(Items.IRON_INGOT, 3));
	}

	@Test
	void frameHasOneUnitAndOnePoint() {
		ConstructionState frame = ConstructionRules.frame(battery);
		assertEquals(1, frame.mounted());
		assertEquals(1.0F, frame.integrity(), 1.0e-6);
		assertTrue(ConstructionRules.isValid(battery, frame));
		assertEquals(BuildStage.FRAME, ConstructionRules.stage(battery, frame, false));
	}

	@Test
	void weldingToTheEndTakesTheRestOfTheList() {
		TestSource source = new TestSource(false).with(Items.IRON_INGOT, 10).with(Items.COPPER_INGOT, 5).with(Items.REDSTONE, 5);
		ConstructionState state = ConstructionRules.frame(battery);
		ConstructionRules.WeldResult result = ConstructionRules.weld(battery, state, 1000.0F, source);
		assertEquals(ConstructionRules.WeldOutcome.COMPLETE, result.outcome());
		assertEquals(8, result.taken(), "toutes les unités sauf la première");
		assertEquals(ConstructionRules.full(battery), result.state());
		assertEquals(10 - 3, source.stock.get(Items.IRON_INGOT));
		assertEquals(5 - 2, source.stock.get(Items.COPPER_INGOT));
		assertEquals(5 - 3, source.stock.get(Items.REDSTONE));
	}

	@Test
	void weldingStopsOnAMissingComponentAndResumes() {
		TestSource source = new TestSource(false).with(Items.IRON_INGOT, 10);
		ConstructionRules.WeldResult result = ConstructionRules.weld(battery, ConstructionRules.frame(battery), 1000.0F, source);
		assertEquals(ConstructionRules.WeldOutcome.MISSING, result.outcome());
		assertEquals(Items.COPPER_INGOT, result.missing());
		assertEquals(2, result.state().mounted());
		assertEquals(40.0F, result.state().integrity(), 1.0e-4, "fer soudé jusqu'au bout avant de manquer de cuivre");
		source.with(Items.COPPER_INGOT, 2).with(Items.REDSTONE, 3);
		ConstructionRules.WeldResult resumed = ConstructionRules.weld(battery, result.state(), 1000.0F, source);
		assertEquals(ConstructionRules.WeldOutcome.COMPLETE, resumed.outcome());
	}

	@Test
	void weldingIsSpreadOverTicksAtTheDesignRate() {
		TestSource source = new TestSource(true);
		ConstructionState state = ConstructionRules.frame(battery);
		float perTick = battery.weldPerTick(1.0);
		int ticks = 0;
		while (!ConstructionRules.isComplete(battery, state)) {
			state = ConstructionRules.weld(battery, state, perTick, source).state();
			ticks++;
		}
		// 6 s à vitesse 1, moins le point de départ du squelette.
		assertEquals(120, ticks, 1);
	}

	@Test
	void stagesAndCriticalThreshold() {
		assertEquals(BuildStage.FRAME, ConstructionRules.stage(battery, new ConstructionState(3, 41.0F), false), "< 1/3");
		assertEquals(BuildStage.PARTIAL, ConstructionRules.stage(battery, new ConstructionState(4, 56.0F), false), "≥ 1/3");
		assertEquals(BuildStage.PARTIAL, ConstructionRules.stage(battery, new ConstructionState(4, 56.0F), true), "endommagé avec unités perdues");
		assertEquals(BuildStage.DAMAGED, ConstructionRules.stage(battery, new ConstructionState(9, 120.0F), true), "endommagé, toutes les unités");
		assertEquals(BuildStage.PARTIAL, ConstructionRules.stage(battery, new ConstructionState(9, 120.0F), false), "dernière unité en soudure");
		assertEquals(BuildStage.COMPLETE, ConstructionRules.stage(battery, ConstructionRules.full(battery), true));

		assertFalse(ConstructionRules.isFunctional(battery, new ConstructionState(7, 84.9F), BuildStage.PARTIAL));
		assertTrue(ConstructionRules.isFunctional(battery, new ConstructionState(7, 85.0F), BuildStage.PARTIAL));
		// Sans block entity : complet, ou endommagé avec toutes ses unités.
		assertFalse(ConstructionRules.isFunctional(armor, new ConstructionState(6, armor.maxIntegrity() - 1.0F), BuildStage.PARTIAL));
		assertTrue(ConstructionRules.isFunctional(armor, new ConstructionState(6, armor.maxIntegrity() - 1.0F), BuildStage.DAMAGED));
	}

	@Test
	void grindingReturnsEveryUnitThenRemoves() {
		TestSource sink = new TestSource(false);
		ConstructionState state = ConstructionRules.full(battery);
		ConstructionRules.GrindResult result = null;
		int released = 0;
		for (int tick = 0; tick < 10_000 && (result == null || result.outcome() != ConstructionRules.GrindOutcome.REMOVED); tick++) {
			result = ConstructionRules.grind(battery, state, battery.weldPerTick(2.0), sink);
			released += result.released().size();
			sink.commit();
			if (result.state() != null) {
				state = result.state();
			}
		}
		assertNotNull(result);
		assertEquals(ConstructionRules.GrindOutcome.REMOVED, result.outcome());
		assertNull(result.state());
		assertEquals(9, released);
		assertEquals(4, sink.stock.get(Items.IRON_INGOT));
		assertEquals(2, sink.stock.get(Items.COPPER_INGOT));
		assertEquals(3, sink.stock.get(Items.REDSTONE));
	}

	@Test
	void grindingStopsWhenTheInventoryIsFull() {
		TestSource sink = new TestSource(false);
		sink.capacity = 1;
		ConstructionRules.GrindResult first = ConstructionRules.grind(battery, ConstructionRules.full(battery), 1000.0F, sink);
		sink.commit();
		assertEquals(ConstructionRules.GrindOutcome.INVENTORY_FULL, first.outcome());
		assertEquals(1, first.released().size());
		assertEquals(8, first.state().mounted(), "une seule unité démontée, la suivante attend de la place");
		assertEquals(battery.cumulative(7), first.state().integrity(), 1.0e-4, "meulée jusqu'au seuil de l'unité suivante, sans la démonter");
		ConstructionRules.GrindResult second = ConstructionRules.grind(battery, first.state(), 1000.0F, sink);
		assertEquals(ConstructionRules.GrindOutcome.INVENTORY_FULL, second.outcome());
		assertTrue(second.released().isEmpty());
		assertEquals(first.state(), second.state(), "rien n'est retiré sans destination");
	}

	@Test
	void damageDestroysTheUnitsAboveTheNewIntegrity() {
		ConstructionRules.DamageResult result = ConstructionRules.damage(battery, ConstructionRules.full(battery), 50.0F, 0.3, RandomSource.create(1));
		assertFalse(result.destroyed());
		assertEquals(75.0F, result.state().integrity(), 1.0e-4);
		// c = 0 20 40 55 70 75 80 85 105 125 : 75 tombe au seuil de la 5e unité.
		assertEquals(5, result.state().mounted());
		assertEquals(4, result.destroyedUnits());
		assertTrue(ConstructionRules.isValid(battery, result.state()));
	}

	/**
	 * Revue finale (armement des volatils) : {@code destroys} suit la comparaison de {@code damage}, seuil {@code EPSILON} compris ;
	 * entre intégrité − EPSILON et l'intégrité, le bloc est détruit, et un volatil doit être armé.
	 */
	@Test
	void destroysMatchesDamageAtTheEpsilonThreshold() {
		ConstructionState full = ConstructionRules.full(battery);
		float integrity = full.integrity();
		float[] amounts = {integrity * 0.5F, integrity - 2.0F * ConstructionRules.EPSILON, integrity - 0.5F * ConstructionRules.EPSILON,
			integrity, integrity + 1.0F};
		for (float points : amounts) {
			ConstructionRules.DamageResult result = ConstructionRules.damage(battery, full, points, 0.3, RandomSource.create(3));
			assertEquals(result.destroyed(), ConstructionRules.destroys(full, points), "points " + points);
		}
		assertTrue(ConstructionRules.destroys(full, integrity - 0.5F * ConstructionRules.EPSILON), "sous l'intégrité, dans EPSILON : détruit");
		assertFalse(ConstructionRules.destroys(full, 0.0F), "aucun point");
	}

	@Test
	void destructionSalvagesAtMostTheRatioFromTheStartOfTheList() {
		RandomSource random = RandomSource.create(7);
		int total = 0;
		for (int i = 0; i < 1000; i++) {
			ConstructionRules.DamageResult result = ConstructionRules.damage(battery, ConstructionRules.full(battery), 1000.0F, 0.3, random);
			assertTrue(result.destroyed());
			assertTrue(result.salvage().size() <= 3, "≤ ⌈0,3 × 9⌉");
			assertEquals(9, result.salvage().size() + result.destroyedUnits());
			for (int unit = 0; unit < result.salvage().size(); unit++) {
				assertEquals(battery.unit(unit), result.salvage().get(unit));
			}
			total += result.salvage().size();
		}
		assertEquals(2.7, total / 1000.0, 0.1, "espérance 0,3 × 9");
	}

	@Test
	void sanitizeBoundsAStaleEntry() {
		assertEquals(new ConstructionState(9, 125.0F), ConstructionRules.sanitize(battery, new ConstructionState(40, 900.0F)));
		assertEquals(new ConstructionState(1, 0.0F), ConstructionRules.sanitize(battery, new ConstructionState(-3, -5.0F)));
		assertEquals(new ConstructionState(3, 40.0F), ConstructionRules.sanitize(battery, new ConstructionState(3, Float.NaN)));
		assertEquals(new ConstructionState(3, 55.0F), ConstructionRules.sanitize(battery, new ConstructionState(3, 60.0F)));
		assertTrue(ConstructionRules.isValid(battery, ConstructionRules.sanitize(battery, new ConstructionState(5, 1.0F))));
	}

	@Test
	void stochasticRoundingHasTheRightExpectation() {
		RandomSource random = RandomSource.create(3);
		long sum = 0;
		for (int i = 0; i < 100_000; i++) {
			sum += ConstructionRules.stochasticRound(2.25, random);
		}
		assertEquals(2.25, sum / 100_000.0, 0.01);
		assertEquals(0, ConstructionRules.stochasticRound(0.0, random));
		assertEquals(0, ConstructionRules.stochasticRound(Double.NaN, random));
	}

	/**
	 * 100 000 opérations aléatoires (souder, meuler, endommager, reposer un squelette) avec un comptable indépendant :
	 * à tout instant {@code pris − rendus − détruits − récupérés = montées} (0 sans bloc), et l'état respecte I1.
	 */
	@Test
	void fuzzingConservesEveryUnit() {
		Random random = new Random(20261007L);
		RandomSource damageRandom = RandomSource.create(42);
		for (ConstructionDefinition def : List.of(battery, armor)) {
			TestSource source = new TestSource(false).with(Items.IRON_INGOT, 1000).with(Items.COPPER_INGOT, 1000).with(Items.REDSTONE, 1000)
				.with(Items.GLASS, 1000);
			ConstructionState state = null;
			long taken = 0;
			long given = 0;
			long destroyed = 0;
			long salvaged = 0;
			for (int op = 0; op < 50_000; op++) {
				if (state == null) {
					if (source.tryTake(def.unit(0))) {
						taken++;
						state = ConstructionRules.frame(def);
					}
					continue;
				}
				switch (random.nextInt(3)) {
					case 0 -> {
						int before = source.taken;
						state = ConstructionRules.weld(def, state, random.nextFloat() * 40.0F, source).state();
						taken += source.taken - before;
					}
					case 1 -> {
						source.capacity = random.nextInt(10) == 0 ? source.received : Integer.MAX_VALUE;
						ConstructionRules.GrindResult result = ConstructionRules.grind(def, state, random.nextFloat() * 40.0F, source);
						given += result.released().size();
						source.commit();
						state = result.state();
					}
					default -> {
						ConstructionRules.DamageResult result = ConstructionRules.damage(def, state, random.nextFloat() * 60.0F, 0.3, damageRandom);
						destroyed += result.destroyedUnits();
						salvaged += result.salvage().size();
						state = result.state();
					}
				}
				int mounted = state == null ? 0 : state.mounted();
				assertEquals(mounted, taken - given - destroyed - salvaged, "conservation à l'opération " + op);
				if (state != null) {
					assertTrue(ConstructionRules.isValid(def, state), "invariant I1 à l'opération " + op + " : " + state);
				}
			}
		}
	}

	@Test
	void collisionEnergyFormula() {
		assertEquals(0.0, GridDamage.dissipatedEnergy(1000.0, 5.0, 5.0));
		assertEquals(0.0, GridDamage.dissipatedEnergy(1000.0, 3.0, 5.0), "sous la vitesse sûre");
		// ½ · J · (v − V²/v) = ½ · 1000 · (10 − 2,5)
		assertEquals(3750.0, GridDamage.dissipatedEnergy(1000.0, 10.0, 5.0), 1.0e-9);
		// Calibrage indicatif (§7.3) : 250 t arrêtées depuis 10 m/s, 25 blocs de face avant → ≈ 75 points par bloc.
		double perBlock = GridDamage.dissipatedEnergy(250_000.0 * 10.0, 10.0, 5.0) / 5000.0 / 25.0;
		assertEquals(75.0, perBlock, 1.0e-9);
	}
}
