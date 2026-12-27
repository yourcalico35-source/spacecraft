package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.forcefield.ForceFieldFrameBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.shield.ShieldGeneratorBlockEntity;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ServerLevelData;
import net.minecraft.world.phys.Vec3;

/**
 * Coût serveur des boucliers et des champs de force (docs/SHIELD_FIELD_DESIGN.md). Les ticks sont simulés d'un trait, l'heure du niveau
 * avancée d'un tick à chaque tour puis rendue : la moyenne comprend les relevés périodiques, que la mesure d'un seul tick manquerait.
 */
public class ShieldFieldPerfGameTests {
	private static final String PERF = "spacecraft-test:shield_perf";
	private static final int TICKS = 2_000;

	/** Temps moyen (ns) d'un tick de ces blocs, courant servi, sur {@link #TICKS} ticks simulés ; meilleur de trois passes. */
	private static double tickNanos(GameTestHelper helper, GridContext context, List<? extends SEBlockEntity> blocks) {
		ServerLevel level = helper.getLevel();
		ServerLevelData data = (ServerLevelData) level.getLevelData();
		long before = data.getGameTime();
		double best = Double.MAX_VALUE;
		try {
			for (int pass = 0; pass < 3; pass++) {
				long start = System.nanoTime();
				for (int i = 1; i <= TICKS; i++) {
					data.setGameTime(before + (long) pass * TICKS + i);
					for (SEBlockEntity block : blocks) {
						((PowerConsumer) block).onPowerSupplied(1.0);
						block.serverTick(context);
					}
				}
				best = Math.min(best, (System.nanoTime() - start) / (double) TICKS);
			}
		} finally {
			data.setGameTime(before);
		}
		return best;
	}

	/** Chunks chargés pour les tests de cette classe, et combien de tests s'en servent encore : leurs zones se recouvrent. */
	private static final Set<ChunkPos> FORCED = new HashSet<>();
	private static int users;

	/** Chunks couverts par les grands vaisseaux d'essai : sans eux, un vaisseau qui déborde du chargé reste figé. */
	private static void force(GameTestHelper helper, boolean on) {
		ServerLevel level = helper.getLevel();
		users += on ? 1 : -1;
		if (on) {
			BlockPos origin = helper.absolutePos(BlockPos.ZERO);
			for (int x = origin.getX() - 16 >> 4; x <= origin.getX() + 32 >> 4; x++) {
				for (int z = origin.getZ() - 16 >> 4; z <= origin.getZ() + 96 >> 4; z++) {
					level.setChunkForced(x, z, true);
					FORCED.add(new ChunkPos(x, z));
				}
			}
		} else if (users == 0) {
			FORCED.forEach(chunk -> level.setChunkForced(chunk.x(), chunk.z(), false));
			FORCED.clear();
		}
	}

	private static void log(String what, double nanos) {
		SpaceCraft.LOGGER.info("[ShieldPerf] {} : {} µs par tick", what, String.format(Locale.ROOT, "%.2f", nanos / 1_000.0));
	}

	private static void power(GameTestHelper helper, ShipEntity ship, BlockPos pos) {
		TopologyTests.hosted(helper, ship, pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	/** Vaisseau de {@code count} cadres 12 × 12 (44 blocs, 100 cases de voile chacun). */
	private static ShipEntity fields(GameTestHelper helper, int count) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = 0; z < count * 2 - 1; z++) {
			storage.setBlockState(new BlockPos(-1, 0, z), TopologyTests.armor());
			for (int x = 0; x < 12 && z % 2 == 0; x++) {
				for (int y = 0; y < 12; y++) {
					if (x == 0 || x == 11 || y == 0 || y == 11) {
						storage.setBlockState(new BlockPos(x, y, z), ModBlocks.FORCE_FIELD_FRAME.defaultBlockState());
					}
				}
			}
		}
		storage.setBlockState(new BlockPos(-1, 1, 0), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 24, 0));
		TopologyTests.hosted(helper, ship, new BlockPos(-1, 1, 0), BatteryBlockEntity.class).setStored(BlockDefinitions.ADVANCED_BATTERY.capacityMWh());
		return ship;
	}

	/** Champs au repos : un seul, puis quarante. */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 200)
	public void idleFieldsAreCheap(GameTestHelper helper) {
		force(helper, true);
		ShipEntity one = fields(helper, 1), many = fields(helper, 40);
		many.setPose(new org.joml.Vector3d(many.getTransform().position()).add(0.0, 30.0, 0.0), many.getTransform().rotation());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(many.getStorage().blockCount() - many.getStorage().builtCount(), 4_000, "voiles tendus"))
			.thenExecuteAfter(20, () -> {
				double[] cost = new double[2];
				for (int i = 0; i < 2; i++) {
					ShipEntity ship = i == 0 ? one : many;
					List<ForceFieldFrameBlockEntity> frames = new ArrayList<>();
					ship.blockEntityHost().blockEntities().forEach(entity -> {
						if (entity instanceof ForceFieldFrameBlockEntity frame) {
							frames.add(frame);
						}
					});
					cost[i] = tickNanos(helper, ship.blockEntityHost().context(), frames);
				}
				log("1 champ de 100 cases au repos (44 cadres)", cost[0]);
				log("40 champs de 100 cases au repos (1760 cadres)", cost[1]);
				one.discard();
				many.discard();
				force(helper, false);
				helper.assertTrue(cost[0] < 20_000.0, "un champ au repos : " + cost[0] + " ns par tick (borne 20 µs)");
				helper.assertTrue(cost[1] < 800_000.0, "quarante champs au repos : " + cost[1] + " ns par tick (borne 0,8 ms)");
			})
			.thenSucceed();
	}

	/** Grand tour de 48 × 48 resté ouvert d'un bloc : ses 195 cadres ne le parcourent pas chacun de leur côté. */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 60)
	public void openRingIsCheap(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 50; x++) {
			for (int y = 0; y < 50; y++) {
				if ((x == 0 || x == 49 || y == 0 || y == 49) && (x != 49 || y != 25)) {
					storage.setBlockState(new BlockPos(x, y, 0), ModBlocks.FORCE_FIELD_FRAME.defaultBlockState());
				}
			}
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 100, 0));
		helper.runAfterDelay(5, () -> {
			List<ForceFieldFrameBlockEntity> frames = new ArrayList<>();
			ship.blockEntityHost().blockEntities().forEach(entity -> {
				if (entity instanceof ForceFieldFrameBlockEntity frame) {
					frames.add(frame);
				}
			});
			double cost = tickNanos(helper, ship.blockEntityHost().context(), frames);
			log("tour ouvert de 48 × 48 (195 cadres)", cost);
			ship.discard();
			helper.assertTrue(cost < 200_000.0, "tour ouvert : " + cost + " ns par tick (borne 0,2 ms)");
			helper.succeed();
		});
	}

	/** Deux cents objets en mouvement dans un grand voile, puis dans l'air au même endroit : traverser un voile ne coûte rien au serveur. */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 40)
	public void entitiesInTheVeilCostNoMore(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos low = helper.absolutePos(new BlockPos(0, 10, 0));
		List<BlockPos> cells = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(low, low.offset(7, 7, 7))) {
			cells.add(pos.immutable());
		}
		Vec3 middle = Vec3.atCenterOf(low.offset(3, 3, 3));
		List<ItemEntity> items = new ArrayList<>();
		for (int i = 0; i < 200; i++) {
			// Piles pleines : elles ne fusionnent pas.
			ItemEntity item = new ItemEntity(level, middle.x, middle.y, middle.z, new ItemStack(Items.COBBLESTONE, 64));
			item.setNoGravity(true);
			items.add(item);
		}
		double[] best = {Double.MAX_VALUE, Double.MAX_VALUE};
		for (int round = 0; round < 40; round++) {
			int kind = round % 2;
			BlockState state = kind == 0 ? Blocks.AIR.defaultBlockState() : ModBlocks.FORCE_FIELD.defaultBlockState();
			cells.forEach(pos -> level.setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS));
			for (int i = 0; i < items.size(); i++) {
				items.get(i).setPos(middle);
				items.get(i).setDeltaMovement(Math.cos(i) * 0.1, Math.sin(i * 0.7) * 0.1, Math.sin(i) * 0.1);
			}
			long start = System.nanoTime();
			for (int tick = 0; tick < 20; tick++) {
				items.forEach(ItemEntity::tick);
			}
			best[kind] = Math.min(best[kind], (System.nanoTime() - start) / 20.0);
		}
		cells.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE));
		log("200 objets en mouvement dans l'air", best[0]);
		log("200 objets en mouvement dans un voile", best[1]);
		items.forEach(item -> helper.assertTrue(item.position().distanceTo(middle) > 0.2, "un objet est resté pris dans le voile"));
		helper.assertTrue(best[1] < best[0] * 1.5 + 50_000.0, "le voile freine le serveur : " + best[1] + " ns contre " + best[0]);
		helper.succeed();
	}

	private static ShipEntity plate(GameTestHelper helper, BlockPos origin, boolean shield) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(24, 1, 24), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		storage.setBlockState(new BlockPos(12, 0, 12), ModBlocks.BATTERY.defaultBlockState());
		if (shield) {
			storage.setBlockState(new BlockPos(13, 0, 12), ModBlocks.SHIELD_GENERATOR.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		power(helper, ship, new BlockPos(12, 0, 12));
		if (shield) {
			TopologyTests.hosted(helper, ship, new BlockPos(13, 0, 12), ShieldGeneratorBlockEntity.class).setEnabled(true);
		}
		return ship;
	}

	/** Bouclier au repos, puis coût d'un coup : sans bouclier (rien d'autre qu'une lecture de champ) et avec. */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 80)
	public void idleShieldAndGuardAreCheap(GameTestHelper helper) {
		force(helper, true);
		ShipEntity bare = plate(helper, new BlockPos(0, 24, 0), false), covered = plate(helper, new BlockPos(0, 40, 0), true);
		ShieldGeneratorBlockEntity shield = TopologyTests.hosted(helper, covered, new BlockPos(13, 0, 12), ShieldGeneratorBlockEntity.class);
		helper.runAfterDelay(10, () -> {
			shield.setCharge(1.0);
			double idle = tickNanos(helper, covered.blockEntityHost().context(), List.of(shield));
			log("bouclier plein au repos (627 blocs)", idle);
			BlockPos at = new BlockPos(3, 1, 3);
			int calls = 2_000_000;
			double[] each = new double[2];
			float sum = 0.0F;
			for (int i = 0; i < 2; i++) {
				ShipEntity ship = i == 0 ? bare : covered;
				double best = Double.MAX_VALUE;
				for (int pass = 0; pass < 3; pass++) {
					shield.setCharge(1.0);
					long start = System.nanoTime();
					for (int n = 0; n < calls; n++) {
						sum += ShieldGuard.shot(ship, at, 1.0e-6F, Shooter.anonymous());
					}
					best = Math.min(best, (System.nanoTime() - start) / (double) calls);
				}
				each[i] = best;
			}
			SpaceCraft.LOGGER.info("[ShieldPerf] coup sans bouclier : {} ns, avec : {} ns ({})", String.format(Locale.ROOT, "%.1f", each[0]),
				String.format(Locale.ROOT, "%.1f", each[1]), sum);
			bare.discard();
			covered.discard();
			force(helper, false);
			helper.assertTrue(idle < 20_000.0, "bouclier au repos : " + idle + " ns par tick (borne 20 µs)");
			helper.assertTrue(each[0] < 500.0, "coup sans bouclier : " + each[0] + " ns (borne 500 ns)");
			helper.succeed();
		});
	}

	/** 200 balles par tick sur une plaque, sans puis avec bouclier : le bouclier ne rend pas les tirs plus chers. */
	@GameTest(environment = PERF, skyAccess = true, maxTicks = 160)
	public void bulletsOnShieldCostNoMore(GameTestHelper helper) {
		force(helper, true);
		ShipEntity bare = plate(helper, new BlockPos(0, 160, 0), false), covered = plate(helper, new BlockPos(0, 180, 0), true);
		ShieldGeneratorBlockEntity shield = TopologyTests.hosted(helper, covered, new BlockPos(13, 0, 12), ShieldGeneratorBlockEntity.class);
		long[][] samples = new long[2][20];
		Shooter shooter = Shooter.natural(helper.getLevel());
		int[] tick = {0}, seen = {0, 0};
		helper.startSequence()
			.thenIdle(10)
			.thenExecuteFor(82, () -> {
				BulletSystem bullets = WeaponService.bullets(helper.getLevel());
				int now = tick[0]++, side = now / 41, turn = now % 41;
				if (turn % 2 == 1) {
					samples[side][turn / 2] = bullets.lastStepNanos();
					seen[side] += bullets.lastStepCount();
				}
				if (turn < 40 && turn % 2 == 0) {
					ShipEntity ship = side == 0 ? bare : covered;
					shield.setCharge(1.0);
					for (int i = 0; i < 200; i++) {
						Vec3 target = ship.getTransform().toWorld(new Vec3(i * 7 % 25 + 0.5, 2.0, i / 8 + 0.5));
						bullets.add(target.add(0.0, 2.0, 0.0), new Vec3(0.0, -400.0, 0.0), BlockDefinitions.GATLING, shooter);
					}
				}
			})
			.thenExecute(() -> {
				java.util.Arrays.sort(samples[0]);
				java.util.Arrays.sort(samples[1]);
				double without = samples[0][10], with = samples[1][10];
				log("200 impacts de balle sans bouclier", without);
				log("200 impacts de balle sur bouclier", with);
				helper.assertValueEqual(seen[0], seen[1], "autant de balles des deux côtés");
				helper.assertTrue(shield.charge() < 1.0, "le bouclier a bien pris les balles");
				bare.discard();
				covered.discard();
				force(helper, false);
				helper.assertTrue(with < 3_000_000.0, "200 impacts sur bouclier : " + with + " ns (borne 3 ms)");
			})
			.thenSucceed();
	}
}
