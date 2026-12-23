package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ThrusterDamageSettings;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.thrust.ThrusterFlame;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Coût serveur des dégâts des flammes (THRUSTER_DAMAGE_DESIGN §8.4), un lot seul par banc :
 * <ul>
 *   <li>{@code thruster_damage_perf} : 64 gros hydrogènes à fond (12 rayons chacun, zone dangereuse plafonnée à 4 blocs, le pire
 *       faisceau) ;</li>
 *   <li>{@code thruster_damage_perf_ion} : 64 gros ioniques à fond dans le vide (I = 1), le banc de la conception, alimentés par
 *       {@value #ION_BATTERIES} batteries (1 MW chacune pour 4,5 MW par propulseur ; d'une case, à la place des batteries avancées
 *       d'une case d'avant leur passage en 2×2×2).</li>
 * </ul>
 * Chaque vaisseau est maintenu en place, d'abord à commande nulle (vaisseau au repos : le service ne fait aucun travail, aucun
 * état), puis à fond, flammes contre un mur de pierre de 4 blocs d'épaisseur, puis à l'air libre, puis coupé. Mesures journalisées
 * ({@code [ThrusterDamage]}) : temps du service par tick (médiane, p90, pire), lectures de case et évaluations par tick, destructions.
 *
 * <p>Bornes : le double des cibles de §8.4 (64 gros ioniques à fond contre de la pierre : médiane 0,15 ms, p90 0,4 ms), les mêmes
 * pour les deux bancs (le gros hydrogène lance plus de rayons que le gros ionique, 12 contre 5 : borne plus sévère) ; budget jamais
 * épuisé (chaque propulseur évalué à chacune de ses périodes, aucune évaluation remise), lectures de case effectivement comptées.
 * Le plafond de destructions de grille n'est pas en jeu ici (mur de pierre) : il a son lot, {@code thruster_damage_breaks}
 * ({@link ThrusterBudgetGameTests}).
 *
 * <p>Le vaisseau (jusqu'à 16 × 48 × 6 blocs) ne tient pas dans une zone de test : il est monté au-dessus de la zone large (y ≥ 12,
 * mêmes colonnes de chunks, chargées), puis tout est retiré à la fin. Il est remis à sa pose d'apparition, vitesses nulles, après
 * chaque tick ; plaqué contre un mur de barrières, il finissait par s'y enfoncer puis en être éjecté à près de 100 m/s. En un tick,
 * il s'éloigne d'au plus 0,2 bloc de la pierre, comme un vaisseau qui décolle ; les flammes sont évaluées sur cette pose.
 *
 * <p>Chauffe (revue du build de la 0.3.0) : avant la mesure, {@value #JIT_WARMUP_TICKS} ticks à fond contre le mur, puis le mur
 * refait à neuf (air, puis pierre : usure et destructions en file oubliées). Le premier banc lancé dans un serveur de test neuf
 * mesurait le code des flammes encore interprété : médiane de 0,32 à 0,43 ms pour le premier, 0,09 à 0,13 ms pour le second du même
 * lancement ; le banc lancé en tête d'une campagne échouait ainsi. Bornes inchangées.
 */
public class ThrusterDamageCostGameTests {
	static final String PERF = "spacecraft-test:thruster_damage_perf";
	/** Banc des gros ioniques : atmosphère supprimée, ioniques à plein rendement. */
	static final String PERF_ION = "spacecraft-test:thruster_damage_perf_ion";
	/** Colonnes et rangées de propulseurs. */
	static final int COLUMNS = 4;
	static final int ROWS = 16;
	/** Bas du vaisseau (relatif à la zone), au-dessus du plafond de barrières de la zone large. */
	static final int BASE_Y = 12;
	/** Épaisseur du mur de pierre devant les tuyères. */
	static final int WALL = 4;
	/**
	 * Batteries du banc des gros ioniques : 64 × 4,5 MW = 288 MW, 1 MW chacune, et une marge. Des batteries d'une case : la batterie
	 * avancée (2×2×2, REFONTE_BLOCS_PLAN D2) ne se range plus case par case dans la tranche du dos.
	 */
	static final int ION_BATTERIES = 300;
	/** Ticks à fond contre le mur avant la mesure, mur refait ensuite : code des flammes compilé, comme pour le second banc d'un lancement. */
	static final int JIT_WARMUP_TICKS = 200;
	static final long MEDIAN_LIMIT_NANOS = 300_000L;
	static final long P90_LIMIT_NANOS = 800_000L;

	/**
	 * Vaisseau de {@link #COLUMNS} × {@link #ROWS} propulseurs {@code block}, tuyères au sud, dos en z = 1, réservoir au port du dos de
	 * chacun pour l'hydrogène (z = 0), poste et batteries au dos ; lest d'armure lourde dans le reste de la tranche z = 0 et dans
	 * {@code ballast} tranches pleines derrière (z = −1, −2…). Sans lest, 64 gros hydrogènes (7,36 MN chacun) pour 790 t donnent plus
	 * de 600 m/s² : plus d'un bloc parcouru en un tick, la flamme évaluée loin de la pierre ; le lest ramène l'accélération sous
	 * 90 m/s², au plus 0,2 bloc en un tick.
	 */
	record Fleet(ShipBlockStorage storage, List<BlockPos> tanks, BlockPos seat, List<BlockPos> batteries, BlockDefinitions.PowerStorageDefinition battery,
		int front, int width, int height) {
	}

	static Fleet fleet(Block block, Block batteryBlock, BlockDefinitions.PowerStorageDefinition battery, int batteryCount, int ballast) {
		Footprint footprint = FootprintThrusters.footprint(block);
		boolean hydrogen = FootprintThrusters.block(block).type().usesHydrogen();
		BlockPos reference = FootprintThrusters.mainAgainst(block, new BlockPos(0, 0, 1), Direction.SOUTH);
		List<BlockPos> cells = FootprintThrusters.cells(block, reference, Direction.SOUTH);
		int minX = cells.stream().mapToInt(BlockPos::getX).min().orElseThrow();
		int minY = cells.stream().mapToInt(BlockPos::getY).min().orElseThrow();
		int minZ = cells.stream().mapToInt(BlockPos::getZ).min().orElseThrow();
		int maxZ = cells.stream().mapToInt(BlockPos::getZ).max().orElseThrow();
		int sizeX = cells.stream().mapToInt(BlockPos::getX).max().orElseThrow() - minX + 1;
		int sizeY = cells.stream().mapToInt(BlockPos::getY).max().orElseThrow() - minY + 1;
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> tanks = new ArrayList<>();
		for (int column = 0; column < COLUMNS; column++) {
			for (int row = 0; row < ROWS; row++) {
				BlockPos main = reference.offset(column * sizeX - minX, row * sizeY - minY, 1 - minZ);
				FootprintThrusters.put(storage, block, main, Direction.SOUTH);
				if (hydrogen) {
					BlockPos tank = ThrusterChecks.beside(footprint, main, FootprintThrusters.orientation(Direction.SOUTH),
						new ThrusterChecks.Port(1, 0, 3, Direction.SOUTH));
					storage.setBlockState(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState());
					tanks.add(tank);
				}
			}
		}
		int width = COLUMNS * sizeX;
		int height = ROWS * sizeY;
		// Batteries au dos (z = 0), du coin haut-est vers le bas, hors des ports.
		List<BlockPos> batteries = new ArrayList<>();
		for (int y = height - 1; y >= 0 && batteries.size() < batteryCount; y--) {
			for (int x = width - 1; x >= 0 && batteries.size() < batteryCount; x--) {
				BlockPos pos = new BlockPos(x, y, 0);
				if (storage.getBlockState(pos).isAir()) {
					storage.setBlockState(pos, batteryBlock.defaultBlockState());
					batteries.add(pos);
				}
			}
		}
		if (batteries.size() < batteryCount) {
			throw new IllegalStateException("pas de place pour " + batteryCount + " batteries au dos");
		}
		for (int x = 0; x < width; x++) {
			for (int y = 0; y < height; y++) {
				for (int z = -ballast; z < 0; z++) {
					storage.setBlockState(x, y, z, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
				if (storage.getBlockState(x, y, 0).isAir()) {
					storage.setBlockState(x, y, 0, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		// Poste de 6 cases (COCKPIT_L_DESIGN) posé sur le coin haut-est de la tranche du dos : siège en z = 0, nez au-dessus du lest,
		// masse arrière au-dessus des propulseurs (une tranche de 1 × 2 × 3 ne tient plus dans la tranche du dos).
		BlockPos seat = new BlockPos(width - 1, height, 0);
		Cockpits.put(storage, seat, Direction.NORTH);
		return new Fleet(storage, tanks, seat, batteries, battery, maxZ - minZ + 2, width, height);
	}

	/** Remplit (ou vide, {@code block} air) la boîte relative [{@code from}, {@code to}] sans mise à jour de voisins. */
	static void fill(GameTestHelper helper, BlockPos from, BlockPos to, Block block) {
		ServerLevel level = helper.getLevel();
		for (BlockPos pos : BlockPos.betweenClosed(from, to)) {
			level.setBlock(helper.absolutePos(pos), block.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	/** État de la flotte pour le journal : position, vitesse, état de mouvement, poussée, propulseurs non muets, intensité moyenne. */
	static String describe(GameTestHelper helper, ShipEntity ship) {
		int working = 0;
		int total = 0;
		double intensity = 0.0;
		ShipThrust thrust = ship.control().thrustAt(helper.getLevel().getGameTime());
		for (ThrusterBlockEntity thruster : ship.control().thrusters()) {
			total++;
			if (!ShipController.flameMuted(thruster)) {
				working++;
			}
			if (thrust != null) {
				intensity += ThrusterFlame.intensity(thrust, thruster.thrusterType(), thruster.nozzle().getOpposite());
			}
		}
		BlockPos zone = helper.absolutePos(BlockPos.ZERO);
		Vec3 corner = ship.getTransform().toWorld(Vec3.ZERO);
		return String.format(Locale.ROOT, "coin (%.3f, %.3f, %.3f), vitesse %s, état %s, poussée %s, %d propulseurs en service sur %d, "
			+ "intensité moyenne %.3f", corner.x - zone.getX(), corner.y - zone.getY(), corner.z - zone.getZ(), ship.getVelocity(),
			ship.getMotionState(), thrust, working, total, total == 0 ? 0.0 : intensity / total);
	}

	static void check(List<String> failures, boolean condition, String message) {
		if (!condition) {
			failures.add(message);
		}
	}

	static long percentile(List<Long> samples, double p) {
		List<Long> sorted = samples.stream().sorted().toList();
		return sorted.isEmpty() ? 0L : sorted.get(Math.min(sorted.size() - 1, (int) Math.floor(p * sorted.size())));
	}

	static String ms(long nanos) {
		return String.format(Locale.ROOT, "%.3f", nanos / 1.0e6);
	}

	/**
	 * 64 gros hydrogènes : au repos, puis à fond contre un mur de pierre épais, puis à l'air libre, puis coupés : coût du service,
	 * lectures de case, évaluations et destructions ; aucun travail ni état au repos et une fois la poussée coupée.
	 */
	@GameTest(environment = PERF, structure = TopologyTests.WIDE, maxTicks = 900)
	public void sixtyFourLargeHydrogensCostBounded(GameTestHelper helper) {
		bench(helper, "gros hydrogènes", fleet(ModBlocks.LARGE_HYDROGEN_THRUSTER, ModBlocks.BATTERY, BlockDefinitions.BATTERY, 1, 1));
	}

	/**
	 * Banc de la conception (§8.4) : 64 gros ioniques à fond dans le vide, au repos puis contre un mur de pierre épais, puis à l'air
	 * libre, puis coupés. 288 MW tirés de {@value #ION_BATTERIES} batteries ; lest de trois tranches d'armure lourde (64 × 6 MN pour
	 * environ 5 300 t, moins de 90 m/s²).
	 */
	@GameTest(environment = PERF_ION, structure = TopologyTests.WIDE, maxTicks = 900)
	public void sixtyFourLargeIonsCostBounded(GameTestHelper helper) {
		bench(helper, "gros ioniques", fleet(ModBlocks.LARGE_ION_THRUSTER, ModBlocks.BATTERY, BlockDefinitions.BATTERY, ION_BATTERIES, 3));
	}

	/** Banc commun : repos, mur, air libre, coupure, oubli ; verdict après retrait de tout ce qui a été monté hors de la zone. */
	private static void bench(GameTestHelper helper, String label, Fleet fleet) {
		ServerLevel level = helper.getLevel();
		// Vaisseau de z = 1 (lest, z local −lest) à spawn + fleet.front() − 1 (tuyères) ; pierre devant, sur WALL blocs.
		int ballast = fleet.storage().bounds() == null ? 0 : -fleet.storage().bounds().minZ();
		int spawn = 1 + ballast;
		BlockPos clearFrom = new BlockPos(0, BASE_Y, 0);
		BlockPos high = new BlockPos(fleet.width() - 1, BASE_Y + fleet.height() - 1, spawn + fleet.front() + WALL);
		fill(helper, clearFrom, high, Blocks.AIR);
		BlockPos wallFrom = new BlockPos(0, BASE_Y, spawn + fleet.front());
		BlockPos wallTo = new BlockPos(fleet.width() - 1, BASE_Y + fleet.height() - 1, spawn + fleet.front() + WALL - 1);
		fill(helper, wallFrom, wallTo, Blocks.STONE);
		ShipEntity ship = TopologyTests.spawn(helper, fleet.storage(), new BlockPos(0, BASE_Y, spawn));
		ship.setOwner(ThrusterDamageGameTests.OWNER, ThrusterDamageGameTests.OWNER_NAME);
		for (BlockPos battery : fleet.batteries()) {
			TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(fleet.battery().capacityMWh());
		}
		for (BlockPos tank : fleet.tanks()) {
			GasTankBlockEntity entity = TopologyTests.hosted(helper, ship, tank, GasTankBlockEntity.class);
			entity.setGasAmount(GasType.HYDROGEN, entity.capacity());
		}
		ship.wakeUp();
		int thrusters = COLUMNS * ROWS;
		Vector3d position = new Vector3d(ship.getTransform().position());
		Quaterniond rotation = new Quaterniond(ship.getTransform().rotation());
		float[] throttle = {0.0F};
		helper.onEachTick(() -> {
			if (!ship.isRemoved()) {
				ship.setPose(position, rotation);
				ship.setVelocity(new Vector3d());
				ship.setAngularVelocity(new Vector3d());
				ship.applyPilotInput(new PilotInput(0, 0, throttle[0], 0, 0, 0), false);
			}
		});
		List<Long> wall = new ArrayList<>();
		List<Long> open = new ArrayList<>();
		int[] maxVisits = {0, 0};
		int[] exhausted = {0, 0};
		int[] maxVanillaBreaks = {0};
		long[] evaluations = {0L, 0L};
		long[] brokenBefore = {0L};
		long[] burnedBefore = {0L};
		long[] brokenLast = {0L};
		List<String> failures = new ArrayList<>();
		int rest = 20;
		int warmup = 20;
		int wallTicks = 200;
		int openTicks = 40;
		helper.startSequence()
			// Vaisseaux d'un lot précédent encore suivis (oubliés en 40 ticks au plus) : attendre qu'il n'en reste aucun.
			.thenWaitUntil(() -> helper.assertTrue(ThrusterFlames.trackedShips(level) == 0, "vaisseaux d'un lot précédent encore suivis : "
				+ ThrusterFlames.trackedShips(level)))
			// Repos : vaisseau éveillé, commande nulle, règle vraie. Rien n'est offert, aucun état n'est créé (§8.4, première ligne).
			.thenExecuteFor(rest, () -> {
				check(failures, ThrusterFlames.trackedShips(level) == 0 && ThrusterFlames.lastTickNanos(level) == 0L && ThrusterFlames.cellVisits(level) == 0,
					"au repos : aucun travail (" + ThrusterFlames.trackedShips(level) + " vaisseaux suivis, " + ThrusterFlames.lastTickNanos(level) + " ns)");
			})
			.thenExecute(() -> {
				check(failures, ThrusterFlames.enabled(level), "règle de jeu vraie pendant le repos");
				throttle[0] = 1.0F;
			})
			// Chauffe à fond contre le mur, puis mur refait à neuf : la mesure part des mêmes conditions qu'un banc lancé à chaud.
			.thenIdle(JIT_WARMUP_TICKS)
			.thenExecute(() -> {
				throttle[0] = 0.0F;
				fill(helper, wallFrom, wallTo, Blocks.AIR);
			})
			.thenIdle(3)
			.thenExecute(() -> {
				fill(helper, wallFrom, wallTo, Blocks.STONE);
				throttle[0] = 1.0F;
			})
			.thenIdle(warmup)
			.thenExecute(() -> {
				brokenBefore[0] = VanillaBlockDamage.broken();
				brokenLast[0] = brokenBefore[0];
				burnedBefore[0] = ThrusterFlames.burnedBlocks();
				SpaceCraft.LOGGER.info("[ThrusterDamage] flotte de {} après {} ticks : {}", label, warmup, describe(helper, ship));
			})
			.thenExecuteFor(wallTicks, () -> {
				wall.add(ThrusterFlames.lastTickNanos(level));
				maxVisits[0] = Math.max(maxVisits[0], ThrusterFlames.cellVisits(level));
				evaluations[0] += ThrusterFlames.evaluations(level);
				if (ThrusterFlames.exhausted(level)) {
					exhausted[0]++;
				}
				long broken = VanillaBlockDamage.broken();
				maxVanillaBreaks[0] = (int) Math.max(maxVanillaBreaks[0], broken - brokenLast[0]);
				brokenLast[0] = broken;
			})
			.thenExecute(() -> fill(helper, wallFrom, wallTo, Blocks.AIR))
			.thenIdle(2)
			.thenExecuteFor(openTicks, () -> {
				open.add(ThrusterFlames.lastTickNanos(level));
				maxVisits[1] = Math.max(maxVisits[1], ThrusterFlames.cellVisits(level));
				evaluations[1] += ThrusterFlames.evaluations(level);
				if (ThrusterFlames.exhausted(level)) {
					exhausted[1]++;
				}
			})
			.thenExecute(() -> {
				long broken = VanillaBlockDamage.broken() - brokenBefore[0];
				long burned = ThrusterFlames.burnedBlocks() - burnedBefore[0];
				SpaceCraft.LOGGER.info("[ThrusterDamage] 64 {} à fond contre {} blocs de pierre : médiane {} ms, p90 {} ms, pire {} ms ; lectures de case "
						+ "au plus {} par tick, budget épuisé à {} ticks ; {} évaluations par tick en moyenne ; {} coups portés, {} pierres détruites, au plus "
						+ "{} par tick", label, WALL, ms(percentile(wall, 0.5)), ms(percentile(wall, 0.9)), ms(percentile(wall, 1.0)), maxVisits[0], exhausted[0],
					String.format(Locale.ROOT, "%.1f", evaluations[0] / (double) wallTicks), burned, broken, maxVanillaBreaks[0]);
				SpaceCraft.LOGGER.info("[ThrusterDamage] 64 {} à fond à l'air libre : médiane {} ms, p90 {} ms, pire {} ms ; lectures de case au plus {} par "
						+ "tick, budget épuisé à {} ticks ; {} évaluations par tick en moyenne ; {}", label, ms(percentile(open, 0.5)), ms(percentile(open, 0.9)),
					ms(percentile(open, 1.0)), maxVisits[1], exhausted[1], String.format(Locale.ROOT, "%.1f", evaluations[1] / (double) openTicks),
					describe(helper, ship));
				check(failures, burned > 0 && broken > 0, "le mur brûle et cède : " + burned + " coups, " + broken + " pierres");
				check(failures, evaluations[0] >= (long) ((double) thrusters / ThrusterDamageSettings.rayIntervalTicks * wallTicks * 0.95),
					"chaque propulseur évalué tous les " + ThrusterDamageSettings.rayIntervalTicks + " ticks contre le mur : " + evaluations[0]);
				check(failures, evaluations[1] >= (long) ((double) thrusters / ThrusterDamageSettings.rayIntervalTicks * openTicks * 0.95),
					"chaque propulseur évalué tous les " + ThrusterDamageSettings.rayIntervalTicks + " ticks à l'air libre : " + evaluations[1]);
				// Le budget n'a jamais interrompu une évaluation : la flotte tient dans le budget, rien n'est remis au tick suivant.
				check(failures, exhausted[0] == 0 && exhausted[1] == 0, "budget de " + ThrusterDamageSettings.maxCellVisitsPerTick + " lectures épuisé à "
					+ exhausted[0] + " ticks contre le mur, " + exhausted[1] + " à l'air libre");
				check(failures, maxVisits[0] > 0 && maxVisits[1] > 0, "lectures de case comptées : " + maxVisits[0] + " et " + maxVisits[1]);
				check(failures, percentile(wall, 0.5) <= MEDIAN_LIMIT_NANOS, "médiane contre la pierre : " + ms(percentile(wall, 0.5)) + " ms (borne "
					+ ms(MEDIAN_LIMIT_NANOS) + ")");
				check(failures, percentile(wall, 0.9) <= P90_LIMIT_NANOS, "p90 contre la pierre : " + ms(percentile(wall, 0.9)) + " ms (borne "
					+ ms(P90_LIMIT_NANOS) + ")");
				throttle[0] = 0.0F;
			})
			.thenIdle(3)
			.thenExecute(() -> {
				check(failures, ThrusterFlames.lastTickNanos(level) == 0L, "poussée coupée : aucun travail (" + ThrusterFlames.lastTickNanos(level) + " ns)");
				check(failures, ThrusterFlames.cellVisits(level) == 0, "poussée coupée : aucune lecture de case");
			})
			// Oubli : 40 ticks sans offre, nettoyage tous les 20 ticks.
			.thenIdle(70)
			.thenExecute(() -> {
				check(failures, ThrusterFlames.trackedShips(level) == 0, "vaisseau oublié après l'arrêt : " + ThrusterFlames.trackedShips(level));
				// Retrait de tout ce qui a été monté hors de la zone, avant de rendre le verdict.
				ship.discard();
				fill(helper, clearFrom, high, Blocks.AIR);
				AABB area = new AABB(Vec3.atCenterOf(helper.absolutePos(clearFrom)), Vec3.atCenterOf(helper.absolutePos(high))).inflate(4.0);
				level.getEntitiesOfClass(ItemEntity.class, area).forEach(ItemEntity::discard);
				helper.assertTrue(failures.isEmpty(), String.join(" ; ", failures));
			})
			.thenSucceed();
	}
}
