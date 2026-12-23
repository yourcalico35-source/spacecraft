package com.spacecraft.test;

import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.material.Fluids;

/**
 * Eau et lave figées dans l'espace (mixins C18a, C18b, C19 ; {@code SpaceRules#fluidsFrozen}), dans l'End qui joue la tranche
 * 0 (environnement {@code space_slices}, sites 0 à 4 de {@link SpaceSites}), et contrôles dans l'Overworld du même lot : tout
 * y reste vanilla.
 */
public class SpaceFluidGameTests {
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST};

	/** Les quatre voisines horizontales de la case sont de l'air. */
	private static void assertDryAround(GameTestHelper helper, Level level, BlockPos pos, String what) {
		for (Direction direction : HORIZONTAL) {
			BlockPos side = pos.relative(direction);
			helper.assertTrue(level.getBlockState(side).isAir(), what + " : " + direction + " n'est plus de l'air (" + level.getBlockState(side) + ")");
		}
	}

	private static void assertSource(GameTestHelper helper, Level level, BlockPos pos, Block liquid, String what) {
		BlockState state = level.getBlockState(pos);
		helper.assertTrue(state.is(liquid) && state.getValue(LiquidBlock.LEVEL) == 0 && level.getFluidState(pos).isSource(),
			what + " : source attendue, " + state);
	}

	/** Aucun bloc de mélange (pierre, pierre taillée, obsidienne, basalte) dans le cube 3 × 3 × 3 centré sur la case. */
	private static void assertNoMixing(GameTestHelper helper, Level level, BlockPos center, String what) {
		for (BlockPos pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
			BlockState state = level.getBlockState(pos);
			helper.assertFalse(state.is(Blocks.STONE) || state.is(Blocks.COBBLESTONE) || state.is(Blocks.OBSIDIAN) || state.is(Blocks.BASALT),
				what + " : mélange en " + pos.toShortString() + " (" + state + ")");
		}
	}

	/** Règle du feu autour des joueurs à −1 (partout) le temps d'un appel synchrone, puis remise à sa valeur. */
	private static void withFireEverywhere(ServerLevel level, Runnable action) {
		GameRules rules = level.getGameRules();
		int saved = rules.get(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER);
		rules.set(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, -1, level.getServer());
		try {
			action.run();
		} finally {
			rules.set(GameRules.FIRE_SPREAD_RADIUS_AROUND_PLAYER, saved, level.getServer());
		}
	}

	/** Lave entourée de ses huit voisines en planches (sur une plateforme de verre) ; 2 000 tics aléatoires forcés du fluide. */
	private static boolean lavaLightsFire(ServerLevel level, BlockPos lava) {
		SpaceSites.floor(level, lava.offset(-2, -1, -2), lava.offset(2, -1, 2), Blocks.GLASS.defaultBlockState());
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				if (dx != 0 || dz != 0) {
					level.setBlockAndUpdate(lava.offset(dx, 0, dz), Blocks.OAK_PLANKS.defaultBlockState());
				}
			}
		}
		level.setBlockAndUpdate(lava, Blocks.LAVA.defaultBlockState());
		boolean[] fire = new boolean[1];
		withFireEverywhere(level, () -> {
			RandomSource random = RandomSource.create(1805L);
			for (int i = 0; i < 2000; i++) {
				level.getFluidState(lava).randomTick(level, lava, random);
			}
			for (BlockPos pos : BlockPos.betweenClosed(lava.offset(-2, 0, -2), lava.offset(2, 2, 2))) {
				if (level.getBlockState(pos).getBlock() instanceof BaseFireBlock) {
					fire[0] = true;
				}
			}
			// Nettoyage dans le même appel : aucun feu ne tique ensuite.
			for (BlockPos pos : BlockPos.betweenClosed(lava.offset(-2, 0, -2), lava.offset(2, 2, 2))) {
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
			}
		});
		return fire[0];
	}

	// --- Espace (End = tranche 0) ------------------------------------------------------------------------------------

	/**
	 * Sources d'eau et de lave posées sur une plateforme : la pose ne planifie aucun tic (C19). Un bloc posé puis retiré contre
	 * chacune en planifie un par {@code LiquidBlock#updateShape} : C18a l'annule. Rien ne coule, 40 ticks plus tard pour l'eau,
	 * 90 pour la lave.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void sourcesDoNotFlowInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(0);
		BlockPos water = site.offset(-4, 0, 0);
		BlockPos lava = site.offset(4, 0, 0);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				SpaceSites.floor(end, water.offset(-2, -1, -2), water.offset(2, -1, 2), Blocks.STONE.defaultBlockState());
				SpaceSites.floor(end, lava.offset(-2, -1, -2), lava.offset(2, -1, 2), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
				end.setBlockAndUpdate(lava, Blocks.LAVA.defaultBlockState());
				helper.assertFalse(end.getFluidTicks().hasScheduledTick(water, Fluids.WATER), "eau posée : aucun tic planifié");
				helper.assertFalse(end.getFluidTicks().hasScheduledTick(lava, Fluids.LAVA), "lave posée : aucun tic planifié");
			})
			.thenExecuteAfter(1, () -> {
				end.setBlockAndUpdate(water.north(), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(lava.north(), Blocks.STONE.defaultBlockState());
				helper.assertTrue(end.getFluidTicks().hasScheduledTick(water, Fluids.WATER), "bloc posé contre l'eau : tic planifié");
				helper.assertTrue(end.getFluidTicks().hasScheduledTick(lava, Fluids.LAVA), "bloc posé contre la lave : tic planifié");
			})
			.thenExecuteAfter(1, () -> {
				end.setBlockAndUpdate(water.north(), Blocks.AIR.defaultBlockState());
				end.setBlockAndUpdate(lava.north(), Blocks.AIR.defaultBlockState());
			})
			.thenExecuteAfter(40, () -> {
				helper.assertFalse(end.getFluidTicks().hasScheduledTick(water, Fluids.WATER), "le tic de l'eau est passé");
				assertSource(helper, end, water, Blocks.WATER, "eau");
				assertDryAround(helper, end, water, "eau après 40 ticks");
			})
			.thenExecuteAfter(50, () -> {
				helper.assertFalse(end.getFluidTicks().hasScheduledTick(lava, Fluids.LAVA), "le tic de la lave est passé");
				assertSource(helper, end, lava, Blocks.LAVA, "lave");
				assertDryAround(helper, end, lava, "lave après 90 ticks");
				assertSource(helper, end, water, Blocks.WATER, "eau");
				assertDryAround(helper, end, water, "eau après 90 ticks");
				SpaceSites.release(end, site, site.offset(-7, -1, -3), site.offset(7, 1, 3));
			})
			.thenSucceed();
	}

	/**
	 * Écoulement isolé (niveau 3) avec un tic de fluide planifié : le tic passe (il n'est plus en attente) mais ne fait rien,
	 * l'écoulement reste identique 40 ticks plus tard (C18a ; dans l'Overworld, il disparaît).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void isolatedFlowStaysInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(1);
		BlockState flow = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				SpaceSites.floor(end, site.offset(-2, -1, -2), site.offset(2, -1, 2), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(site, flow);
				end.scheduleTick(site, Fluids.FLOWING_WATER, 5);
				helper.assertTrue(end.getFluidTicks().hasScheduledTick(site, Fluids.FLOWING_WATER), "tic de fluide planifié");
			})
			.thenExecuteAfter(40, () -> {
				helper.assertFalse(end.getFluidTicks().hasScheduledTick(site, Fluids.FLOWING_WATER), "le tic planifié est passé");
				helper.assertTrue(end.getBlockState(site) == flow, "écoulement inchangé : " + end.getBlockState(site));
				assertDryAround(helper, end, site, "écoulement");
				SpaceSites.release(end, site, site.offset(-2, -1, -2), site.offset(2, 1, 2));
			})
			.thenSucceed();
	}

	/**
	 * Pas de mélange (C19) : lave puis eau à côté (changement d'un voisin), et eau puis lave (pose) ; 90 ticks plus tard,
	 * quatre sources et ni pierre ni obsidienne autour.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void lavaAndWaterDoNotMixInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(2);
		BlockPos lavaFirst = site.offset(-4, 0, 0);
		BlockPos waterSecond = lavaFirst.east();
		BlockPos waterFirst = site.offset(4, 0, 0);
		BlockPos lavaSecond = waterFirst.east();
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				SpaceSites.floor(end, site.offset(-6, -1, -2), site.offset(7, -1, 2), Blocks.GLASS.defaultBlockState());
				end.setBlockAndUpdate(lavaFirst, Blocks.LAVA.defaultBlockState());
				end.setBlockAndUpdate(waterFirst, Blocks.WATER.defaultBlockState());
			})
			.thenExecuteAfter(1, () -> {
				end.setBlockAndUpdate(waterSecond, Blocks.WATER.defaultBlockState());
				end.setBlockAndUpdate(lavaSecond, Blocks.LAVA.defaultBlockState());
				assertSource(helper, end, lavaFirst, Blocks.LAVA, "lave, l'eau posée à côté");
				assertSource(helper, end, lavaSecond, Blocks.LAVA, "lave posée à côté de l'eau");
			})
			.thenExecuteAfter(90, () -> {
				assertSource(helper, end, lavaFirst, Blocks.LAVA, "lave puis eau : lave");
				assertSource(helper, end, waterSecond, Blocks.WATER, "lave puis eau : eau");
				assertSource(helper, end, waterFirst, Blocks.WATER, "eau puis lave : eau");
				assertSource(helper, end, lavaSecond, Blocks.LAVA, "eau puis lave : lave");
				assertNoMixing(helper, end, lavaFirst, "lave puis eau");
				assertNoMixing(helper, end, waterSecond, "lave puis eau");
				assertNoMixing(helper, end, waterFirst, "eau puis lave");
				assertNoMixing(helper, end, lavaSecond, "eau puis lave");
				SpaceSites.release(end, site, site.offset(-6, -1, -2), site.offset(7, 1, 2));
			})
			.thenSucceed();
	}

	/**
	 * Seaux : une source reprise donne un seau d'eau et laisse de l'air ; vidée, elle redevient une source qui ne coule pas ;
	 * même chose pour la lave ; une dalle remplie au seau devient gorgée d'eau et ne fuit pas.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void bucketsStillWorkInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(3);
		BlockPos water = site.offset(-6, 0, 0);
		BlockPos lava = site;
		BlockPos slab = site.offset(6, 0, 0);
		BlockState bottomSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				SpaceSites.floor(end, site.offset(-8, -1, -2), site.offset(8, -1, 2), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
				end.setBlockAndUpdate(lava, Blocks.LAVA.defaultBlockState());
				end.setBlockAndUpdate(slab, bottomSlab);
			})
			.thenExecuteAfter(1, () -> {
				ItemStack waterBucket = ((LiquidBlock) Blocks.WATER).pickupBlock(null, end, water, end.getBlockState(water));
				helper.assertTrue(waterBucket.is(Items.WATER_BUCKET), "seau d'eau attendu : " + waterBucket);
				helper.assertTrue(end.getBlockState(water).isAir(), "air après le seau d'eau");
				ItemStack lavaBucket = ((LiquidBlock) Blocks.LAVA).pickupBlock(null, end, lava, end.getBlockState(lava));
				helper.assertTrue(lavaBucket.is(Items.LAVA_BUCKET), "seau de lave attendu : " + lavaBucket);
				helper.assertTrue(end.getBlockState(lava).isAir(), "air après le seau de lave");
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(((BucketItem) Items.WATER_BUCKET).emptyContents(null, end, water, null), "seau d'eau vidé");
				helper.assertTrue(((BucketItem) Items.LAVA_BUCKET).emptyContents(null, end, lava, null), "seau de lave vidé");
				helper.assertTrue(((BucketItem) Items.WATER_BUCKET).emptyContents(null, end, slab, null), "seau d'eau vidé dans la dalle");
				helper.assertTrue(end.getBlockState(slab).is(Blocks.STONE_SLAB) && end.getBlockState(slab).getValue(BlockStateProperties.WATERLOGGED),
					"dalle gorgée d'eau : " + end.getBlockState(slab));
				assertSource(helper, end, water, Blocks.WATER, "eau reposée");
				assertSource(helper, end, lava, Blocks.LAVA, "lave reposée");
			})
			.thenExecuteAfter(40, () -> {
				assertDryAround(helper, end, water, "eau reposée, 40 ticks");
				assertDryAround(helper, end, slab, "dalle gorgée d'eau, 40 ticks");
				helper.assertTrue(end.getBlockState(slab).getValue(BlockStateProperties.WATERLOGGED), "dalle toujours gorgée d'eau");
			})
			.thenExecuteAfter(50, () -> {
				assertSource(helper, end, lava, Blocks.LAVA, "lave reposée");
				assertDryAround(helper, end, lava, "lave reposée, 90 ticks");
				SpaceSites.release(end, site, site.offset(-8, -1, -2), site.offset(8, 1, 2));
			})
			.thenSucceed();
	}

	/** Décision D1 : la lave n'allume pas de feu dans l'espace (C18b), même avec 2 000 tics aléatoires forcés au milieu de planches. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void lavaLightsNoFireInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(4);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				helper.assertFalse(lavaLightsFire(end, site), "la lave a allumé un feu dans l'espace");
				SpaceSites.release(end, site, site.offset(-2, -1, -2), site.offset(2, 2, 2));
			})
			.thenSucceed();
	}

	// --- Contrôles dans l'Overworld (même lot) : vanilla -----------------------------------------------------------------

	/** L'eau coule en moins de 20 ticks ; l'écoulement isolé avec un tic planifié disparaît. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 200)
	public void overworldWaterStillFlows(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos source = helper.absolutePos(new BlockPos(2, 1, 2));
		BlockPos flowPos = helper.absolutePos(new BlockPos(6, 1, 6));
		for (int x = 0; x <= 7; x++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		// L'écoulement isolé dans une cuvette : il ne touche ni l'eau de la source ni le bord.
		for (Direction direction : HORIZONTAL) {
			level.setBlockAndUpdate(flowPos.relative(direction), Blocks.STONE.defaultBlockState());
		}
		BlockState flow = Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 3);
		long since = level.getGameTime();
		level.setBlockAndUpdate(source, Blocks.WATER.defaultBlockState());
		level.setBlockAndUpdate(flowPos, flow);
		level.scheduleTick(flowPos, Fluids.FLOWING_WATER, 5);
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(level.getFluidState(source.east()).is(Fluids.FLOWING_WATER), "l'eau ne coule pas encore");
				helper.assertTrue(level.getBlockState(flowPos).isAir(), "l'écoulement isolé n'a pas encore disparu");
			})
			.thenExecute(() -> {
				long elapsed = level.getGameTime() - since;
				helper.assertTrue(elapsed < 20, "eau écoulée en " + elapsed + " ticks (moins de 20 attendus)");
				for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 1, 0)), helper.absolutePos(new BlockPos(7, 1, 7)))) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
				}
			})
			.thenSucceed();
	}

	/** Lave puis eau à côté : obsidienne ; le tic aléatoire de la lave allume un feu au milieu de planches. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 200)
	public void overworldLavaStillMixesAndBurns(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos lava = helper.absolutePos(new BlockPos(1, 1, 1));
		BlockPos water = lava.east();
		BlockPos burning = helper.absolutePos(new BlockPos(5, 1, 5));
		for (int x = 0; x <= 3; x++) {
			for (int z = 0; z <= 2; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.GLASS);
			}
		}
		level.setBlockAndUpdate(lava, Blocks.LAVA.defaultBlockState());
		helper.startSequence()
			.thenExecuteAfter(1, () -> level.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState()))
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(level.getBlockState(lava).is(Blocks.OBSIDIAN), "obsidienne attendue : " + level.getBlockState(lava));
				helper.assertTrue(lavaLightsFire(level, burning), "la lave aurait dû allumer un feu dans l'Overworld");
				for (BlockPos pos : List.of(lava, water)) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
				}
			})
			.thenSucceed();
	}
}
