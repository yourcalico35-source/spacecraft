package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ThrusterDamageSettings;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.test.ThrusterDamageGameTests.Layout;
import com.spacecraft.test.ThrusterDamageGameTests.Rig;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;

/**
 * File des flammes sous contrainte (THRUSTER_DAMAGE_DESIGN §3.5, §3.8 ; relecture des lots B, important 3) : budget de lectures de case
 * épuisé, tourniquet entre vaisseaux, plafond de destructions de grille et coups remis. Chaque test a son lot, qui abaisse un réglage
 * ({@link SettingEnvironment#THRUSTER_BUDGET}, {@link SettingEnvironment#THRUSTER_BREAKS}) le temps du lot.
 */
public class ThrusterBudgetGameTests {
	/** Budget abaissé : seule la première évaluation de chaque tick passe. */
	static final String BUDGET = "spacecraft-test:thruster_damage_budget";
	/** Plafond de destructions de grille abaissé à une par tick. */
	static final String BREAKS = "spacecraft-test:thruster_damage_breaks";

	/**
	 * Budget épuisé et tourniquet : lot {@code thruster_damage_budget}, budget de {@value SettingEnvironment#THRUSTER_BUDGET} lecture de
	 * case par tick. Vaisseau A à quatre petits ioniques, apparu le premier (plus petit identifiant), vaisseau B à un seul ; chaque
	 * propulseur est dû une fois tous les {@code rayIntervalTicks} (4) ticks : 5 évaluations dues par période pour une seule par tick,
	 * la file est saturée. Attendu, sur 80 ticks :
	 * <ul>
	 *   <li>exactement une évaluation à chaque tick : jamais zéro (la première du tick va au bout même au-delà du budget, sans quoi une
	 *       évaluation plus chère que le budget bloquait tout), jamais deux (le budget tient pour les suivantes) ;</li>
	 *   <li>budget épuisé à la plupart des ticks ;</li>
	 *   <li>B évalué à chacune de ses périodes (au moins 80 % de ses 20 évaluations nominales), A recevant le reste : reprendre au
	 *       vaisseau interrompu, comme avant la relecture, affamait B, A ayant toujours un propulseur dû.</li>
	 * </ul>
	 */
	@GameTest(environment = BUDGET, structure = TopologyTests.WIDE, maxTicks = 200)
	public void saturatedBudgetStillEvaluatesEveryShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Rig a = ThrusterDamageGameTests.rig(helper, new Layout(ModBlocks.ION_THRUSTER, 3, 4), 1, 2);
		Rig b = ThrusterDamageGameTests.rig(helper, new Layout(ModBlocks.ION_THRUSTER, 1), 10, 2);
		helper.assertTrue(a.ship.getId() < b.ship.getId(), "A apparu avant B (identifiant plus petit)");
		int warmup = 12;
		int window = 80;
		int interval = Math.max(1, ThrusterDamageSettings.rayIntervalTicks);
		int[] perTick = {Integer.MAX_VALUE, Integer.MIN_VALUE};
		int[] exhausted = {0};
		long[] before = {0L, 0L};
		helper.onEachTick(() -> {
			a.tick();
			b.tick();
		});
		helper.startSequence()
			.thenIdle(warmup)
			.thenExecute(() -> {
				helper.assertTrue(ThrusterDamageSettings.maxCellVisitsPerTick == SettingEnvironment.THRUSTER_BUDGET, "budget abaissé par le lot : "
					+ ThrusterDamageSettings.maxCellVisitsPerTick);
				helper.assertTrue(a.ship.control().thrusters().size() == 4, "propulseurs de A : " + a.ship.control().thrusters().size());
				before[0] = ThrusterFlames.shipEvaluations(a.ship);
				before[1] = ThrusterFlames.shipEvaluations(b.ship);
			})
			.thenExecuteFor(window, () -> {
				int evaluations = ThrusterFlames.evaluations(level);
				perTick[0] = Math.min(perTick[0], evaluations);
				perTick[1] = Math.max(perTick[1], evaluations);
				if (ThrusterFlames.exhausted(level)) {
					exhausted[0]++;
				}
			})
			.thenExecute(() -> {
				try {
					long evaluationsA = ThrusterFlames.shipEvaluations(a.ship) - before[0];
					long evaluationsB = ThrusterFlames.shipEvaluations(b.ship) - before[1];
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] budget de %d lecture par tick, %d ticks : évaluations par tick "
						+ "entre %d et %d, budget épuisé à %d ticks ; A (4 propulseurs) %d évaluations, B (1 propulseur) %d", SettingEnvironment.THRUSTER_BUDGET,
						window, perTick[0], perTick[1], exhausted[0], evaluationsA, evaluationsB));
					helper.assertTrue(a.burning() && b.burning(), "A et B brûlent : " + a.describe() + " ; " + b.describe());
					helper.assertValueEqual(perTick[0], 1, "au moins une évaluation à chaque tick (la première va au bout)");
					helper.assertValueEqual(perTick[1], 1, "au plus une évaluation par tick au-delà du budget");
					helper.assertTrue(exhausted[0] >= window / 2, "budget épuisé à " + exhausted[0] + " ticks sur " + window);
					helper.assertValueEqual(evaluationsA + evaluationsB, (long) window, "une évaluation par tick au total");
					long nominalB = window / interval;
					helper.assertTrue(evaluationsB >= nominalB * 4 / 5, "B évalué à chaque période malgré A : " + evaluationsB + " évaluations, "
						+ nominalB + " nominales");
					helper.assertTrue(evaluationsA >= (window - nominalB) * 4 / 5, "A reçoit le reste : " + evaluationsA + " évaluations");
				} finally {
					a.discard();
					b.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Plafond de destructions de grille et coups remis (§3.5 ; relecture des lots B, important 3 et mineur « coup remis ») : lot
	 * {@code thruster_damage_breaks}, plafond de {@value SettingEnvironment#THRUSTER_BREAKS} destruction par tick. Un gros hydrogène à
	 * fond devant un mur d'armure légère du monde (blocs du mod d'une grille de station) couvrant sa section, à une case d'air de la
	 * tuyère ; chaque bloc du mur est d'abord abîmé jusqu'à 1 point d'intégrité, si bien que tous ceux que touche une évaluation
	 * cèdent à ce même coup. Attendu : jamais plus d'une destruction de grille par tick ; à la première évaluation qui atteint le mur,
	 * un bloc cède et les {@code k − 1} autres coups sont remis, puis rejoués un par tick : les {@code k} premiers blocs détruits le sont
	 * aux ticks {@code f, f + 1, …, f + k − 1}, et chaque bloc abîmé finit détruit. Avant la relecture, un coup remis était perdu et le
	 * bloc attendait l'évaluation suivante du propulseur (4 ticks plus tard, un seul bloc par évaluation).
	 */
	@GameTest(environment = BREAKS, structure = TopologyTests.WIDE, maxTicks = 160)
	public void gridBreaksAreCappedAndDeferredHitsAreKept(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 4, 1);
		List<BlockPos> wall = new ArrayList<>();
		for (int x = layout.minX; x <= layout.maxX; x++) {
			for (int y = layout.minY; y <= layout.maxY; y++) {
				BlockPos pos = rig.world(new BlockPos(x, y, layout.front + 1));
				helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
				float full = WeaponBlockDamageGameTests.integrity(helper, pos);
				ConstructionService.damage(ConstructionTests.context(helper, pos), helper.absolutePos(pos), full - 1.0F, level.getRandom());
				float left = WeaponBlockDamageGameTests.integrity(helper, pos);
				helper.assertTrue(helper.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_BLOCK) && Math.abs(left - 1.0F) < 0.01F, "bloc du mur "
					+ pos.toShortString() + " abîmé à 1 point : " + left);
				wall.add(pos);
			}
		}
		long[] broken = new long[wall.size()];
		Arrays.fill(broken, -1L);
		int[] maxBreaks = {0};
		// Coups remis à la fin du premier tick de destruction (k − 1), et ce tick (f).
		int[] firstDeferred = {-1};
		long[] firstBreak = {-1L};
		helper.onEachTick(() -> {
			long now = level.getGameTime();
			rig.tick();
			maxBreaks[0] = Math.max(maxBreaks[0], ThrusterFlames.gridBreaks(level));
			for (int i = 0; i < wall.size(); i++) {
				if (broken[i] < 0L && !helper.getBlockState(wall.get(i)).is(ModBlocks.LIGHT_ARMOR_BLOCK)) {
					broken[i] = now;
					if (firstBreak[0] < 0L) {
						firstBreak[0] = now;
						firstDeferred[0] = ThrusterFlames.deferredHits(level);
					}
				}
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(firstBreak[0] >= 0L, "aucun bloc du mur détruit ; " + rig.describe());
				helper.assertTrue(level.getGameTime() - firstBreak[0] >= Math.max(firstDeferred[0], 0) + 2L && ThrusterFlames.deferredHits(level) == 0,
					"coups remis encore en attente : " + ThrusterFlames.deferredHits(level));
			})
			.thenExecute(() -> {
				try {
					List<Long> ticks = new ArrayList<>();
					for (long tick : broken) {
						if (tick >= 0L) {
							ticks.add(tick - firstBreak[0]);
						}
					}
					ticks.sort(null);
					int k = firstDeferred[0] + 1;
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] plafond de %d destruction de grille par tick : %d blocs du mur "
						+ "détruits sur %d, aux ticks +%s après le premier (%d ticks de flamme avant) ; %d coups remis après la première destruction ; "
						+ "destructions au plus %d par tick", SettingEnvironment.THRUSTER_BREAKS, ticks.size(), wall.size(), ticks, rig.active,
						firstDeferred[0], maxBreaks[0]));
					helper.assertTrue(ThrusterDamageSettings.maxGridBreaksPerTick == SettingEnvironment.THRUSTER_BREAKS, "plafond abaissé par le lot");
					helper.assertTrue(maxBreaks[0] <= SettingEnvironment.THRUSTER_BREAKS, "destructions de grille par tick : " + maxBreaks[0]);
					helper.assertTrue(k >= 2, "plusieurs blocs touchés par la même évaluation, coups remis : " + firstDeferred[0] + " ; mur " + wall(helper,
						wall, broken));
					helper.assertTrue(ticks.size() >= k, "blocs détruits : " + ticks);
					for (int i = 0; i < k; i++) {
						helper.assertValueEqual(ticks.get(i), (long) i, "destruction " + (i + 1) + " sur " + k + " un tick après la précédente (" + ticks
							+ ")");
					}
					rig.assertStill();
				} finally {
					rig.discard();
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds()).forEach(ItemEntity::discard);
				}
			})
			.thenSucceed();
	}

	/**
	 * Flamme intermittente (§3.8 ; relecture des lots B, mineur « phase et rattrapage ») : un petit hydrogène poussé un tick sur cinq,
	 * armure légère du vaisseau porteur contre sa tuyère (critère 5). Le tick de phase du propulseur (un sur {@code rayIntervalTicks})
	 * tombe le plus souvent pendant une coupure : il doit compter au retour de la flamme, et une coupure ne doit pas effacer les ticks à
	 * rattraper. Attendu : l'armure perd ce que prévoit la conception pour les ticks où la flamme brûle ({@code 60 × h / 20} par tick),
	 * à 20 % près ; avant la relecture, seul un sursaut sur quatre (celui qui tombait sur le tick de phase) était évalué, d'un seul tick.
	 */
	@GameTest(environment = ThrusterDamageGameTests.DAMAGE, maxTicks = 200)
	public void intermittentFlameIsEvaluatedAtEachBurst(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		BlockPos armor = layout.ahead(0);
		layout.set(armor, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 3, 1);
		float full = ThrusterDamageGameTests.maxIntegrity(ModBlocks.LIGHT_ARMOR_BLOCK);
		int period = 5;
		double[] expected = {0.0};
		helper.onEachTick(() -> {
			long now = level.getGameTime();
			if (rig.burning()) {
				expected[0] += rig.pointsPerTick(layout.distance(0));
			}
			// Commande du tick suivant : un tick de poussée tous les cinq.
			rig.throttle = (now + 1) % period == 0 ? 1.0F : 0.0F;
			rig.tick();
		});
		helper.runAfterDelay(160, () -> {
			try {
				float integrity = ThrusterDamageGameTests.integrity(rig.ship, armor);
				double lost = full - integrity;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] flamme intermittente (1 tick sur %d) : %d ticks de flamme, armure %.2f "
					+ "points perdus, %.2f prévus ; %d évaluations", period, rig.active, lost, expected[0], ThrusterFlames.shipEvaluations(rig.ship)));
				helper.assertTrue(rig.active >= 20, "sursauts de flamme : " + rig.active + " ; " + rig.describe());
				helper.assertTrue(integrity > 0.0F, "armure encore là : " + integrity);
				helper.assertTrue(Math.abs(lost - expected[0]) <= 0.2 * expected[0], String.format(Locale.ROOT, "points perdus %.2f, prévus %.2f (20 %%)",
					lost, expected[0]));
			} finally {
				rig.discard();
			}
			helper.succeed();
		});
	}

	/** État du mur pour les messages : intégrité de chaque bloc encore là, tick de destruction des autres. */
	static String wall(GameTestHelper helper, List<BlockPos> wall, long[] broken) {
		List<String> parts = new ArrayList<>();
		for (int i = 0; i < wall.size(); i++) {
			BlockPos pos = wall.get(i);
			parts.add(pos.toShortString() + (broken[i] >= 0L ? " détruit à " + broken[i] : String.format(Locale.ROOT, " %.1f (%s)",
				WeaponBlockDamageGameTests.integrity(helper, pos), helper.getBlockState(pos))));
		}
		return String.join(" ; ", parts);
	}
}
