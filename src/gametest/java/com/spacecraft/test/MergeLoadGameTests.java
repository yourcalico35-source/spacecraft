package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * Coût de la détection des blocs de fusion (audit de sécurité de la 0.3.0) : proportionnel au nombre de blocs, plus au produit de ceux de
 * deux vaisseaux voisins, et nul pour un vaisseau à l'écart. Le choix des partenaires est comparé à une recherche exhaustive par {@code
 * MergePairsTest} ; le décompte et la fusion eux-mêmes par {@code ShipMergeGameTests}.
 */
public class MergeLoadGameTests {
	private static final String MERGE_LOAD = "spacecraft-test:merge_load";
	/** Blocs de fusion de chacun des deux vaisseaux : 16 × 8 × 16. */
	private static final int BLOCKS = 2_048;
	private static final BlockPos S_BLOCK = new BlockPos(1, 0, 0);
	private static final BlockPos A_BLOCK = BlockPos.ZERO;

	private static BlockState merge(Direction facing) {
		return ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static ShipEntity solid(GameTestHelper helper, Direction facing, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(15, 7, 15), merge(facing));
		helper.assertValueEqual(storage.blockCount(), BLOCKS, "blocs de fusion");
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/**
	 * Deux vaisseaux de 2 048 blocs de fusion face à face, à 0,6 bloc (trop loin pour s'aligner, assez près pour être comparés) : chaque
	 * bloc parcouru une fois, quelques paires par bloc au lieu de quatre millions, durée bornée largement (meilleure de 20 ticks). Écartés
	 * de 40 blocs : plus aucun bloc parcouru.
	 */
	@GameTest(environment = MERGE_LOAD, structure = TopologyTests.WIDE, maxTicks = 200)
	public void detectionFollowsTheNumberOfBlocks(GameTestHelper helper) {
		ShipEntity s = solid(helper, Direction.UP, new BlockPos(0, 12, 0));
		ShipEntity a = solid(helper, Direction.DOWN, new BlockPos(0, 60, 0));
		a.setPose(new Vector3d(s.getTransform().position()).add(0.0, 8.6, 0.0), a.getTransform().rotation());
		List<MergeService.Detection> near = new ArrayList<>();
		List<MergeService.Detection> apart = new ArrayList<>();
		helper.startSequence()
			.thenIdle(5)
			.thenExecuteFor(20, () -> near.add(MergeService.lastDetection(helper.getLevel())))
			.thenExecute(() -> {
				MergeService.Detection last = near.getLast();
				long best = near.stream().mapToLong(MergeService.Detection::nanos).min().orElseThrow();
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[MergeLoad] 2 × %d blocs : %d parcourus, %d paires comparées, %.3f ms au mieux",
					BLOCKS, last.visitedBlocks(), last.comparedPairs(), best / 1.0e6));
				for (MergeService.Detection detection : near) {
					helper.assertValueEqual(detection.visitedBlocks(), 2 * BLOCKS, "blocs parcourus par tick");
					helper.assertTrue(detection.comparedPairs() <= 16 * 2 * BLOCKS, "paires comparées : " + detection.comparedPairs());
				}
				helper.assertTrue(last.comparedPairs() > 0, "préparation : vaisseaux assez proches pour être comparés");
				helper.assertTrue(best < 50_000_000L, "détection au mieux en " + best / 1.0e6 + " ms");
				helper.assertTrue(!s.isRemoved() && !a.isRemoved(), "vaisseaux fusionnés");
				a.setPose(new Vector3d(a.getTransform().position()).add(0.0, 40.0, 0.0), a.getTransform().rotation());
			})
			.thenIdle(3)
			.thenExecuteFor(20, () -> apart.add(MergeService.lastDetection(helper.getLevel())))
			.thenExecute(() -> {
				for (MergeService.Detection detection : apart) {
					helper.assertValueEqual(detection.visitedBlocks(), 0, "blocs parcourus, vaisseaux à l'écart");
					helper.assertValueEqual(detection.comparedPairs(), 0, "paires comparées, vaisseaux à l'écart");
				}
			})
			.thenSucceed();
	}

	/**
	 * Un vaisseau aligné qui part d'un coup loin de l'autre : décompte et état visible des deux blocs remis au repos, bien que plus aucun
	 * voisin ne les fasse comparer ; revenu, il recompte depuis zéro et fusionne au bout des 10 ticks.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 100)
	public void leavingFarAwayResetsTheCount(GameTestHelper helper) {
		ShipBlockStorage survivor = new ShipBlockStorage();
		TopologyTests.box(survivor, new BlockPos(-1, 0, 0), BlockPos.ZERO, TopologyTests.armor());
		survivor.setBlockState(S_BLOCK, merge(Direction.EAST));
		ShipBlockStorage absorbed = new ShipBlockStorage();
		absorbed.setBlockState(A_BLOCK, merge(Direction.WEST));
		absorbed.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		ShipEntity s = TopologyTests.spawn(helper, survivor, new BlockPos(2, 10, 3));
		ShipEntity a = TopologyTests.spawn(helper, absorbed, new BlockPos(2, 34, 3));
		TestCleanups.always(helper, s::discard);
		TestCleanups.always(helper, a::discard);
		Runnable align = () -> ShipMergeGameTests.align(s, S_BLOCK, Direction.EAST, a, A_BLOCK, AxisRotation.IDENTITY, new Vector3d(0.05, 0.0, 0.0), 0.0);
		long[] back = new long[1];
		align.run();
		helper.startSequence()
			.thenExecuteAfter(4, () -> {
				assertCount(helper, s, S_BLOCK, true);
				assertCount(helper, a, A_BLOCK, true);
				a.setPose(new Vector3d(a.getTransform().position()).add(0.0, 24.0, 0.0), a.getTransform().rotation());
			})
			.thenExecuteAfter(2, () -> {
				assertCount(helper, s, S_BLOCK, false);
				assertCount(helper, a, A_BLOCK, false);
			})
			.thenExecuteAfter(5, () -> {
				align.run();
				back[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(a.isRemoved() || s.isRemoved(), "fusion attendue"))
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - back[0];
				helper.assertTrue(elapsed >= ShipSettings.mergeAlignTicks - 1, "fusion trop tôt après le retour : " + elapsed + " ticks");
			})
			.thenSucceed();
	}

	private static void assertCount(GameTestHelper helper, ShipEntity ship, BlockPos pos, boolean counting) {
		int ticks = TopologyTests.hosted(helper, ship, pos, MergeBlockEntity.class).alignedTicks();
		helper.assertTrue(counting ? ticks >= 2 : ticks == 0, "décompte du bloc " + pos.toShortString() + " : " + ticks);
		helper.assertValueEqual(ship.getBlockState(pos).getValue(MergeBlock.MERGE), counting ? MergeBlock.MergeState.ALIGNING : MergeBlock.MergeState.IDLE,
			"état visible du bloc " + pos.toShortString());
		helper.assertValueEqual(MergeService.isAligning(ship), counting, "HUD de fusion");
	}
}
