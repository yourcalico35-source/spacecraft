package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.projectile.PearlLandings;
import com.spacecraft.projectile.ShipProjectiles;
import com.spacecraft.projectile.StuckProjectiles;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Coût des projectiles vanilla près des vaisseaux (docs/PROJECTILES_DESIGN.md §8) : passerelle des coques
 * ({@link ShipProjectiles}) et passe des flèches plantées ({@link StuckProjectiles}), mesurés ensemble par niveau et par tick
 * ({@link ShipProjectiles#cost}). Lots seuls ({@code projectiles_perf}, {@code projectiles_no_ships}) : les compteurs sont ceux du
 * niveau. Arrivées des perles ({@link PearlLandings#landingCost}, compteur global) : lots seuls {@code projectiles_pearl_perf}
 * (coût d'une arrivée) et {@code projectiles_pearl_burst} (coût d'un tick d'arrivées en rafale).
 */
public class ProjectilePerfGameTests {
	/**
	 * Ticks de chauffe avant la mesure : les chemins de la passerelle et des flèches plantées sont alors compilés (JIT), comme sur
	 * un serveur qui tourne. Mesurés plus tôt, ils coûtent deux à trois fois plus (premiers essais : 0,9 à 1,2 ms après 20 ticks).
	 */
	private static final int WARMUP = 200;
	/** Chauffe du test sans vaisseau, qui compte des appels et ne mesure pas de temps. */
	private static final int COUNT_WARMUP = 20;
	private static final int SAMPLES = 60;
	private static final int IN_FLIGHT = 100;
	private static final int MAX_PLANTED = 200;
	/** Flèches tirées au plus par tick pour regarnir le vol. */
	private static final int SPAWN_PER_TICK = 30;
	private static final long BOUND_NANOS = 1_000_000L;
	private static final int BOX = 7;

	/**
	 * Dix boîtes creuses 7 × 7 × 7, dont cinq qui tournent sur place à 0,5 rad/s (chacune dans un carré libre de 10 blocs, sans
	 * contact) ; environ 100 flèches en vol, regarnies à chaque tick, jusqu'à 200 plantées (les plus anciennes retirées au-delà).
	 * Médiane du coût par tick (passerelle et flèches plantées) sur 60 ticks après {@value #WARMUP} de chauffe : cible 0,3 ms, borne
	 * 1,0 ms.
	 */
	@GameTest(environment = ProjectileTests.PERF, structure = ProjectileTests.ROOMY, maxTicks = 400)
	public void hundredArrowsTenShipsBudget(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		// Centres (x, z) relatifs : trois rangées ; les boîtes qui tournent ont un rayon de 4,95 à l'horizontale.
		double[][] rotating = {{5.5, 5.5}, {15.5, 5.5}, {25.5, 5.5}, {5.5, 16.5}, {15.5, 16.5}};
		double[][] still = {{25.5, 16.5}, {3.5, 26.5}, {11.5, 26.5}, {19.5, 26.5}, {27.5, 26.5}};
		List<ShipEntity> ships = new ArrayList<>();
		for (double[] c : rotating) {
			ships.add(ProjectileTests.hollowShip(helper, BOX, new BlockPos((int) (c[0] - 3.5), 2, (int) (c[1] - 3.5))));
		}
		for (double[] c : still) {
			ships.add(ProjectileTests.hollowShip(helper, BOX, new BlockPos((int) (c[0] - 3.5), 2, (int) (c[1] - 3.5))));
		}
		Random random = new Random(0x5EED_A770L);
		List<Arrow> flying = new ArrayList<>();
		Deque<Arrow> planted = new ArrayDeque<>();
		List<Long> samples = new ArrayList<>();
		List<Long> passes = new ArrayList<>();
		long[] lastTick = {Long.MIN_VALUE};
		int[] ticks = new int[1];
		int[] calls = new int[1];
		int[] sweeps = new int[1];
		int[] maxPlanted = new int[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				for (int i = 0; i < rotating.length; i++) {
					ships.get(i).setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
				}
				helper.onEachTick(() -> {
					// Coût du dernier tick complet (lu une seule fois par tick du niveau).
					ShipProjectiles.Cost cost = ShipProjectiles.cost(level);
					if (cost.tick() != lastTick[0]) {
						lastTick[0] = cost.tick();
						ticks[0]++;
						if (ticks[0] > WARMUP && samples.size() < SAMPLES) {
							samples.add(cost.nanos());
							passes.add(cost.passNanos());
							calls[0] += cost.calls();
							sweeps[0] += cost.sweeps();
						}
					}
					sortArrows(flying, planted);
					while (planted.size() > MAX_PLANTED) {
						planted.removeFirst().discard();
					}
					maxPlanted[0] = Math.max(maxPlanted[0], planted.size());
					for (int i = 0; i < SPAWN_PER_TICK && flying.size() < IN_FLIGHT; i++) {
						flying.add(shoot(helper, random, ships));
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= SAMPLES, "mesure en cours : " + samples.size() + " ticks"))
			.thenExecute(() -> {
				try {
					List<Long> sorted = samples.stream().sorted().toList();
					long median = sorted.get(sorted.size() / 2);
					long passMedian = passes.stream().sorted().toList().get(passes.size() / 2);
					SpaceCraft.LOGGER.info("[ProjectilePerf] {} flèches en vol, {} plantées au plus, 10 vaisseaux : tick médian {} ms (dont flèches "
							+ "plantées {} ms), meilleur {} ms, pire {} ms sur {} ticks ; {} appels et {} balayages par tick (cible 0,3 ms)", IN_FLIGHT,
						maxPlanted[0], String.format(Locale.ROOT, "%.3f", median / 1.0e6), String.format(Locale.ROOT, "%.3f", passMedian / 1.0e6),
						String.format(Locale.ROOT, "%.3f", sorted.getFirst() / 1.0e6), String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6),
						sorted.size(), calls[0] / sorted.size(), sweeps[0] / sorted.size());
					helper.assertTrue(maxPlanted[0] >= MAX_PLANTED / 2, "scène mal construite : " + maxPlanted[0] + " flèches plantées au plus");
					helper.assertTrue(sweeps[0] > 0, "scène mal construite : aucun balayage");
					helper.assertTrue(median < BOUND_NANOS, String.format(Locale.ROOT, "coût des projectiles : %.3f ms par tick (borne 1,0 ms)",
						median / 1.0e6));
				} finally {
					flying.forEach(Arrow::discard);
					planted.forEach(Arrow::discard);
					ships.forEach(ShipEntity::discard);
				}
			})
			.thenSucceed();
	}

	/**
	 * Sans vaisseau dans le niveau : 100 flèches en vol ; tous les appels de la passerelle sortent par le chemin rapide, avant les
	 * compteurs du niveau et la mesure du temps (revue, M2) : le compteur global des sorties rapides avance, les compteurs du niveau
	 * ne sont jamais touchés (aucun tick compté, aucun appel, aucun balayage, aucun temps).
	 */
	@GameTest(environment = ProjectileTests.NO_SHIPS, structure = ProjectileTests.ROOMY, maxTicks = 200)
	public void noShipsNoProjectileCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Random random = new Random(0x0A11_0FF5L);
		List<Arrow> flying = new ArrayList<>();
		Deque<Arrow> planted = new ArrayDeque<>();
		int[] ticks = new int[1];
		int[] touched = new int[1];
		long[] exits = {-1L, -1L};
		helper.startSequence()
			.thenExecuteAfter(2, () -> helper.onEachTick(() -> {
				ticks[0]++;
				if (ticks[0] == COUNT_WARMUP) {
					exits[0] = ShipProjectiles.fastExits();
				} else if (ticks[0] > COUNT_WARMUP && ticks[0] <= COUNT_WARMUP + SAMPLES) {
					// Compteurs du niveau roulés pendant ce tick : un appel est passé par eux.
					if (ShipProjectiles.cost(level).tick() == level.getGameTime()) {
						touched[0]++;
					}
					exits[1] = ShipProjectiles.fastExits();
				}
				sortArrows(flying, planted);
				planted.forEach(Arrow::discard);
				planted.clear();
				for (int i = 0; i < SPAWN_PER_TICK && flying.size() < IN_FLIGHT; i++) {
					Vec3 from = helper.absoluteVec(new Vec3(1.0 + random.nextDouble() * 30.0, 9.0, 1.0 + random.nextDouble() * 30.0));
					Vec3 to = helper.absoluteVec(new Vec3(1.0 + random.nextDouble() * 30.0, 1.0, 1.0 + random.nextDouble() * 30.0));
					flying.add(ProjectileTests.arrow(helper, from, to.subtract(from), ProjectileTests.BOW_SPEED));
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(ticks[0] > COUNT_WARMUP + SAMPLES, "mesure en cours"))
			.thenExecute(() -> {
				try {
					long fast = exits[1] - exits[0];
					SpaceCraft.LOGGER.info("[ProjectilePerf] sans vaisseau : {} sorties rapides, compteurs du niveau touchés à {} ticks sur {}", fast,
						touched[0], SAMPLES);
					helper.assertTrue(ShipManager.get(level).size() == 0, "scène mal construite : " + ShipManager.get(level).size() + " vaisseaux");
					helper.assertTrue(fast >= (long) IN_FLIGHT * SAMPLES / 2, "trop peu de sorties rapides (" + fast
						+ ") : les flèches ne passent pas par la passerelle");
					helper.assertTrue(touched[0] == 0, "compteurs du niveau touchés sans vaisseau, à " + touched[0] + " ticks sur " + SAMPLES);
				} finally {
					flying.forEach(Arrow::discard);
					planted.forEach(Arrow::discard);
				}
			})
			.thenSucceed();
	}

	/**
	 * Range les flèches : retirées oubliées, plantées dans un vaisseau passées à {@code planted}, plantées dans le monde (sol,
	 * barrières) retirées.
	 */
	private static void sortArrows(List<Arrow> flying, Deque<Arrow> planted) {
		for (Iterator<Arrow> it = flying.iterator(); it.hasNext(); ) {
			Arrow arrow = it.next();
			if (arrow.isRemoved()) {
				it.remove();
			} else if (((AbstractArrowAccessor) arrow).spacecraft$isInGround()) {
				it.remove();
				if (StuckProjectiles.isStuck(arrow)) {
					planted.addLast(arrow);
				} else {
					arrow.discard();
				}
			}
		}
		planted.removeIf(Arrow::isRemoved);
	}

	/** Flèche tirée d'au-dessus de la scène vers le centre d'un vaisseau tiré au sort, à 3 blocs près. */
	private static Arrow shoot(GameTestHelper helper, Random random, List<ShipEntity> ships) {
		ShipEntity target = ships.get(random.nextInt(ships.size()));
		Vec3 aim = target.getTransform().toWorld(new Vec3(BOX / 2.0, BOX / 2.0, BOX / 2.0))
			.add((random.nextDouble() - 0.5) * 6.0, (random.nextDouble() - 0.5) * 6.0, (random.nextDouble() - 0.5) * 6.0);
		Vec3 from = helper.absoluteVec(new Vec3(1.0 + random.nextDouble() * 30.0, 9.6, 1.0 + random.nextDouble() * 30.0));
		return ProjectileTests.arrow(helper, from, aim.subtract(from), ProjectileTests.BOW_SPEED);
	}

	// --- Arrivées des perles (contre-revue, mineur 7) ------------------------------------------------------------------

	/** Perles lancées avant la mesure (chauffe du JIT). */
	private static final int PEARL_WARMUP = 100;
	/** Borne du coût moyen d'une arrivée de perle (médiane par tick). */
	static final long PEARL_BOUND_NANOS = 500_000L;
	/** Côté de la grande coque fermée (728 blocs). */
	private static final int LARGE_HULL = 12;

	/**
	 * Arrivées des perles sur un grand vaisseau : coque fermée de 12 × 12 × 12 (728 blocs) ; un joueur non attaché dans la cabine (pose
	 * serveur en retard, cas C1) lance une perle par tick vers le plancher. Chaque arrivée est cherchée puis refusée, le cas le plus
	 * cher : tous les candidats, chacun jugé contre le vaisseau (place libre, passage, sorties le long des six axes). Coût moyen d'une
	 * arrivée ({@link PearlLandings#landingCost}), médiane sur {@value #SAMPLES} ticks après {@value #PEARL_WARMUP} perles de chauffe :
	 * borne {@value #PEARL_BOUND_NANOS} ns.
	 */
	@GameTest(environment = ProjectileTests.PEARL_PERF, structure = ProjectileTests.ROOMY, maxTicks = 400)
	public void pearlLandingCostOnLargeHull(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, LARGE_HULL, new BlockPos(10, 0, 10));
		ShipTransform pose = ship.getTransform();
		ServerPlayer player = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(2.5, 1.0, 6.5)), -90.0F, 0.0F);
		Vec3 before = player.position();
		Vec3 aim = pose.toWorld(new Vec3(6.5, 1.0, 6.5));
		List<Long> samples = new ArrayList<>();
		List<ThrownEnderpearl> pearls = new ArrayList<>();
		PearlLandings.LandingCost[] last = new PearlLandings.LandingCost[1];
		int[] judged = {0};
		long[] sampled = {0L, 0L};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ship.getStorage().blockCount() >= 500, "scène mal construite : " + ship.getStorage().blockCount() + " blocs");
				last[0] = PearlLandings.landingCost();
				helper.onEachTick(() -> {
					PearlLandings.LandingCost now = PearlLandings.landingCost();
					long count = now.landings() - last[0].landings();
					long nanos = now.nanos() - last[0].nanos();
					long cells = now.cells() - last[0].cells();
					last[0] = now;
					judged[0] += (int) count;
					if (count > 0 && judged[0] > PEARL_WARMUP && samples.size() < SAMPLES) {
						samples.add(nanos / count);
						sampled[0] += count;
						sampled[1] += cells;
					}
					if (samples.size() < SAMPLES) {
						ThrownEnderpearl pearl = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
						Vec3 direction = aim.subtract(pearl.position());
						pearl.shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
						helper.assertTrue(helper.getLevel().addFreshEntity(pearl), "ajout de la perle");
						pearls.add(pearl);
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= SAMPLES, "mesure en cours : " + samples.size() + " ticks"))
			.thenExecute(() -> {
				try {
					List<Long> sorted = samples.stream().sorted().toList();
					long median = sorted.get(sorted.size() / 2);
					SpaceCraft.LOGGER.info("[ProjectilePerf] arrivées des perles, coque fermée de {} blocs : {} µs médian par perle, meilleur {} µs, "
							+ "pire {} µs sur {} ticks ({} perles jugées) ; {} cases par perle en moyenne", ship.getStorage().blockCount(),
						String.format(Locale.ROOT, "%.1f", median / 1.0e3), String.format(Locale.ROOT, "%.1f", sorted.getFirst() / 1.0e3),
						String.format(Locale.ROOT, "%.1f", sorted.getLast() / 1.0e3), sorted.size(), judged[0],
						sampled[0] == 0 ? 0 : sampled[1] / sampled[0]);
					helper.assertTrue(player.position().distanceTo(before) < 1.0e-6, "scène mal construite : le lanceur a été téléporté, "
						+ player.position());
					helper.assertTrue(median < PEARL_BOUND_NANOS, String.format(Locale.ROOT, "coût d'une arrivée de perle : %.1f µs (borne %.1f µs)",
						median / 1.0e3, PEARL_BOUND_NANOS / 1.0e3));
				} finally {
					pearls.forEach(ThrownEnderpearl::discard);
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Perles d'une rafale (troisième contre-revue, M-3). */
	private static final int BURST = 100;
	/** Coût au plus d'un tick d'arrivées de perles pendant la rafale (ns) : le budget d'un tick et une arrivée de plus. */
	static final long BURST_TICK_BOUND_NANOS = 6_000_000L;

	/**
	 * Rafale de {@value #BURST} perles qui touchent au même tick le plancher de la coque fermée de 12 (728 blocs), lancées par un
	 * joueur non attaché dans la cabine : chaque arrivée est cherchée puis refusée, la plus chère. Le coût d'un tick d'arrivées
	 * ({@link PearlLandings#landingCost}) reste sous {@value #BURST_TICK_BOUND_NANOS} ns : le reste de la file attend le tick suivant.
	 * Toutes les perles sont jugées. Chauffe : {@value #PEARL_WARMUP} perles, une par tick. Lot seul {@code projectiles_pearl_burst}.
	 */
	@GameTest(environment = ProjectileTests.PEARL_BURST, structure = ProjectileTests.ROOMY, maxTicks = 600)
	public void pearlBurstTickCostBounded(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, LARGE_HULL, new BlockPos(10, 0, 10));
		ShipTransform pose = ship.getTransform();
		ServerPlayer player = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(2.5, 1.0, 6.5)), -90.0F, 0.0F);
		Vec3 aim = pose.toWorld(new Vec3(6.5, 1.0, 6.5));
		List<ThrownEnderpearl> pearls = new ArrayList<>();
		PearlLandings.LandingCost[] last = new PearlLandings.LandingCost[1];
		int[] judged = {0};
		int[] warm = {0};
		long[] burstStart = {-1L};
		List<Long> ticks = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				last[0] = PearlLandings.landingCost();
				helper.onEachTick(() -> {
					PearlLandings.LandingCost now = PearlLandings.landingCost();
					long count = now.landings() - last[0].landings();
					long nanos = now.nanos() - last[0].nanos();
					last[0] = now;
					if (burstStart[0] >= 0) {
						judged[0] += (int) count;
						if (count > 0) {
							ticks.add(nanos);
						}
						return;
					}
					warm[0] += (int) count;
					if (warm[0] < PEARL_WARMUP) {
						// Chauffe : une perle par tick, jusqu'à PEARL_WARMUP lancées ; la rafale attend qu'elles soient toutes jugées.
						if (pearls.size() >= PEARL_WARMUP) {
							return;
						}
						ThrownEnderpearl pearl = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
						Vec3 direction = aim.subtract(pearl.position());
						pearl.shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
						helper.assertTrue(helper.getLevel().addFreshEntity(pearl), "ajout de la perle");
						pearls.add(pearl);
						return;
					}
					// Rafale : toutes posées juste au-dessus du plancher, elles le touchent au tick suivant.
					burstStart[0] = helper.getLevel().getGameTime();
					for (int i = 0; i < BURST; i++) {
						ThrownEnderpearl pearl = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
						helper.assertTrue(helper.getLevel().addFreshEntity(pearl), "ajout de la perle");
						Vec3 spot = pose.toWorld(new Vec3(2.5 + i % 10 * 0.8, 1.6, 2.5 + i / 10 * 0.8));
						pearl.snapTo(spot.x, spot.y, spot.z, 0.0F, 0.0F);
						pearl.setDeltaMovement(pose.toWorldDir(new Vec3(0.0, -1.0, 0.0)));
						pearls.add(pearl);
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(judged[0] >= BURST, "rafale en cours : " + judged[0] + " perles jugées"))
			.thenExecute(() -> {
				try {
					long worst = ticks.stream().mapToLong(Long::longValue).max().orElse(0L);
					SpaceCraft.LOGGER.info("[ProjectilePerf] rafale de {} perles sur une coque fermée de {} blocs : {} ticks d'arrivées, pire tick {} ms ; "
							+ "ticks (ms) {}", BURST, ship.getStorage().blockCount(), ticks.size(), String.format(Locale.ROOT, "%.2f", worst / 1.0e6),
						ticks.stream().map(t -> String.format(Locale.ROOT, "%.2f", t / 1.0e6)).toList());
					helper.assertTrue(judged[0] == BURST, "cas mal construit : " + judged[0] + " perles jugées pour " + BURST);
					helper.assertTrue(worst < BURST_TICK_BOUND_NANOS, String.format(Locale.ROOT, "coût d'un tick d'arrivées : %.2f ms (borne %.2f ms)",
						worst / 1.0e6, BURST_TICK_BOUND_NANOS / 1.0e6));
				} finally {
					pearls.forEach(ThrownEnderpearl::discard);
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}
}
