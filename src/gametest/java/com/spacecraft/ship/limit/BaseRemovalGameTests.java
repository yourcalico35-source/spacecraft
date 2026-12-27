package com.spacecraft.ship.limit;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.test.TestPlayers;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Retrait étalé d'une grosse base ({@link BaseRemoval}), avec {@code GridDeletionGameTests} pour la commande. Lot à part : le nombre de
 * blocs retirés par tick est partagé par tout le serveur, une autre suppression du même tick fausserait la mesure (et l'inverse).
 */
public class BaseRemovalGameTests {
	/** Colonne de 7 × 7 × 102 blocs : 4 998, dont une batterie sur huit (plus qu'un tick n'en retire). */
	private static final int SIDE = 7;
	private static final int HEIGHT = 102;
	/** Base refaite et retirée plusieurs fois : la première mesure compte aussi la mise en route de la machine virtuelle. */
	private static final int ROUNDS = 3;

	/**
	 * Base d'environ 5 000 blocs : jamais plus de {@value BaseRemoval#BLOCKS_PER_TICK} blocs retirés par tick, blocs fonctionnels
	 * d'abord ; le compte tombe à 0 dès le premier lot et n'en remonte pas pendant que la base se défait ; rien au sol. Coûts écrits au
	 * journal (examen, puis chaque tick de retrait). La dernière fois, le serveur s'arrête après le premier lot : le retrait est achevé
	 * d'un coup ({@link BaseRemoval#finishAll}, ce que fait l'arrêt avant la dernière sauvegarde).
	 */
	@GameTest(environment = "spacecraft-test:ship_limits_removal", maxTicks = 400)
	public void bigBaseLeavesOverSeveralTicks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		UUID owner = UUID.randomUUID();
		Vec3 feet = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(0, 1, 7))).add(-3.0, 0.0, 3.0);
		ServerPlayer player = TestPlayers.online(server, level, feet, new GameProfile(owner, "bigbase" + owner.toString().substring(0, 6)),
			GameType.SURVIVAL);
		TestHooks.setShipLimitMeta(owner, "20");
		ShipLimits.status(player);
		List<BlockPos> blocks = new ArrayList<>();
		for (BlockPos relative : BlockPos.betweenClosed(0, 2, 0, SIDE - 1, HEIGHT + 1, SIDE - 1)) {
			blocks.add(helper.absolutePos(relative));
		}
		int functional = (int) blocks.stream().filter(BaseRemovalGameTests::battery).count();
		helper.assertTrue(functional > BaseRemoval.BLOCKS_PER_TICK, "plus d'un tick de blocs fonctionnels : " + functional);
		GameTestSequence sequence = helper.startSequence();
		for (int round = 1; round <= ROUNDS; round++) {
			round(helper, sequence, player, blocks, functional, round);
		}
		stop(helper, sequence, player, blocks, functional);
		sequence.thenExecute(() -> {
			AABB area = AABB.encapsulatingFullBlocks(blocks.getFirst(), blocks.getLast()).inflate(2.0);
			helper.assertValueEqual(level.getEntitiesOfClass(ItemEntity.class, area).size(), 0, "objets au sol");
			TestHooks.setShipLimitMeta(owner, null);
			ShipLimits.forget(server, owner);
			server.getPlayerList().remove(player);
		}).thenSucceed();
	}

	private static boolean battery(BlockPos pos) {
		return Math.floorMod(pos.getX() + pos.getY() * 3 + pos.getZ() * 5, 8) == 0;
	}

	private static void round(GameTestHelper helper, GameTestSequence sequence, ServerPlayer player, List<BlockPos> blocks, int functional, int round) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		UUID owner = player.getUUID();
		int[] most = new int[1];
		int[] left = {blocks.size()};
		List<String> costs = new ArrayList<>();
		boolean[] ended = new boolean[1];
		String[] wrong = new String[1];
		build(helper, sequence, player, blocks, functional);
		sequence
			.thenExecute(() -> {
				GridIds.Target target = new GridIds.Target.Base(ShipLimits.count(server, owner).bases().getFirst().id());
				long start = System.nanoTime();
				DeletionGroup group = DeletionGroup.find(server, target, Set.of());
				DeletionGroup.Inspection inspection = group.inspect(player);
				costs.add("examen " + millis(start));
				helper.assertTrue(group.complete() && inspection.refusal() == null, "permise : " + inspection.refusal());
				helper.assertValueEqual(inspection.blocks(), blocks.size(), "blocs");
				start = System.nanoTime();
				BaseRemoval removal = BaseRemoval.start(owner, group, done -> ended[0] = true);
				costs.add("premier lot " + millis(start));
				helper.assertValueEqual(removal.removed(), BaseRemoval.BLOCKS_PER_TICK, "premier lot");
				helper.assertValueEqual(ShipLimits.count(server, owner).total(), 0, "ne compte plus dès le premier lot");
			})
			.thenWaitUntil(() -> {
				if (!ended[0]) {
					// Avant la fin du tick, pour le mesurer : le budget du tick est pris ici, le mod n'a plus rien à y faire.
					long start = System.nanoTime();
					BaseRemoval.tick(server);
					costs.add(millis(start));
				}
				int now = 0;
				int working = 0;
				for (BlockPos pos : blocks) {
					BlockState state = level.getBlockState(pos);
					now += state.isAir() ? 0 : 1;
					working += state.is(ModBlocks.BATTERY) ? 1 : 0;
				}
				int removed = left[0] - now;
				left[0] = now;
				most[0] = Math.max(most[0], ShipLimits.count(server, owner).total());
				if (wrong[0] == null && (removed > BaseRemoval.BLOCKS_PER_TICK || most[0] > 0 || now < blocks.size() - functional && working > 0)) {
					wrong[0] = "retiré en un tick : " + removed + ", compte : " + most[0] + ", batteries restantes : " + working;
				}
				helper.assertTrue(ended[0], "retrait fini");
			})
			.thenExecuteFor(25, () -> most[0] = Math.max(most[0], ShipLimits.count(server, owner).total()))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("Retrait d'une base de {} blocs, passage {} (ms) : {}", blocks.size(), round, String.join(", ", costs));
				helper.assertTrue(wrong[0] == null, "pendant le retrait : " + wrong[0]);
				helper.assertValueEqual(left[0], 0, "blocs restants");
				helper.assertValueEqual(most[0], 0, "compte pendant et après le retrait");
				helper.assertTrue(BaseRegistry.get(server).ownedBy(owner).isEmpty(), "registre");
			});
	}

	/** Pose la base et attend que sa grille et le registre la voient en entier. */
	private static void build(GameTestHelper helper, GameTestSequence sequence, ServerPlayer player, List<BlockPos> blocks, int functional) {
		ServerLevel level = helper.getLevel();
		sequence
			.thenExecute(() -> {
				for (BlockPos pos : blocks) {
					level.setBlock(pos, (battery(pos) ? ModBlocks.BATTERY : ModBlocks.LIGHT_ARMOR_BLOCK).defaultBlockState(), ShipAssembler.SILENT_FLAGS);
					if (level.getBlockEntity(pos) instanceof SEBlockEntity blockEntity) {
						blockEntity.setPlacer(player.getUUID(), player.getScoreboardName());
					}
				}
			})
			.thenWaitUntil(() -> {
				ShipLimits.Count count = ShipLimits.count(level.getServer(), player.getUUID());
				helper.assertTrue(count.bases().size() == 1 && count.bases().getFirst().functional() == functional, "base entière");
				StaticGridBases.Site site = StaticGridBases.siteAt(level, blocks.getFirst());
				helper.assertTrue(site != null && site.settled() && site.members().size() == blocks.size(), "grille entière");
			});
	}

	/** Arrêt du serveur juste après le premier lot : plus un bloc, plus de base au registre, chunks rendus. */
	private static void stop(GameTestHelper helper, GameTestSequence sequence, ServerPlayer player, List<BlockPos> blocks, int functional) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		UUID owner = player.getUUID();
		boolean[] ended = new boolean[1];
		build(helper, sequence, player, blocks, functional);
		sequence.thenExecute(() -> {
			GridIds.Target target = new GridIds.Target.Base(ShipLimits.count(server, owner).bases().getFirst().id());
			DeletionGroup group = DeletionGroup.find(server, target, Set.of());
			helper.assertTrue(group.inspect(player).refusal() == null, "permise");
			BaseRemoval removal = BaseRemoval.start(owner, group, done -> ended[0] = true);
			helper.assertTrue(!ended[0] && !removal.finished() && removal.removed() < blocks.size(), "retrait en cours");
			ChunkPos chunk = ChunkPos.containing(blocks.getFirst());
			helper.assertValueEqual(SharedTickets.holders(level, GridLoading.TICKET, chunk, 0), 1, "chunk tenu pendant le retrait");
			BaseRemoval.finishAll();
			helper.assertTrue(ended[0] && removal.finished() && !BaseRemoval.anyRunning(), "retrait achevé");
			helper.assertValueEqual(removal.removed(), blocks.size(), "blocs retirés");
			helper.assertTrue(blocks.stream().allMatch(pos -> level.getBlockState(pos).isAir()), "plus un bloc");
			helper.assertTrue(BaseRegistry.get(server).ownedBy(owner).isEmpty(), "registre");
			helper.assertValueEqual(SharedTickets.holders(level, GridLoading.TICKET, chunk, 0), 0, "chunk rendu");
		});
	}

	private static String millis(long start) {
		return String.format(java.util.Locale.ROOT, "%.1f", (System.nanoTime() - start) / 1.0e6);
	}
}
