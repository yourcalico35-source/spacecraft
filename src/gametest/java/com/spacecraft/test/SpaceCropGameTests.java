package com.spacecraft.test;

import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.space.SpaceGrowth;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.BoneMealItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Cultures de l'espace ({@link SpaceGrowth}, mixins C20 et C21) dans l'End qui joue la tranche 0 (environnement
 * {@code space_slices}, sites 5 à 12 de {@link SpaceSites}), et contrôle dans l'Overworld du même lot.
 *
 * <p>Parcelle : pierre, sol (terre labourée, ou terre pour la pousse), plante, et pierre lumineuse deux cases au-dessus de la
 * plante (lumière 13 sur la plante : il faut des lampes, l'espace n'a pas de lumière du ciel). Parcelle fermée : coquille de
 * pierre de 3 × 5 × 3 autour (la pierre lumineuse est au plafond) ; pièce de 3 cases (sol labouré, plante, case du dessus).
 * Croissance : 2 000 tics aléatoires forcés, graine fixe (vanilla : le blé mûrit en 200 environ).
 */
public class SpaceCropGameTests {
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	private static final int TICKS = 2000;

	private static void openPlot(ServerLevel level, BlockPos plant, Block soil, BlockState state) {
		level.setBlockAndUpdate(plant.below(2), Blocks.STONE.defaultBlockState());
		level.setBlockAndUpdate(plant.below(), soil.defaultBlockState());
		level.setBlockAndUpdate(plant.above(2), Blocks.GLOWSTONE.defaultBlockState());
		level.setBlockAndUpdate(plant, state);
	}

	private static void enclosedPlot(ServerLevel level, BlockPos plant, Block soil, BlockState state) {
		SpaceSites.shell(level, plant.offset(-1, -2, -1), plant.offset(1, 2, 1), Blocks.STONE.defaultBlockState());
		level.setBlockAndUpdate(plant.above(2), Blocks.GLOWSTONE.defaultBlockState());
		level.setBlockAndUpdate(plant.below(), soil.defaultBlockState());
		level.setBlockAndUpdate(plant, state);
	}

	private static void wheat(ServerLevel level, BlockPos plant, boolean enclosed) {
		if (enclosed) {
			enclosedPlot(level, plant, Blocks.FARMLAND, Blocks.WHEAT.defaultBlockState());
		} else {
			openPlot(level, plant, Blocks.FARMLAND, Blocks.WHEAT.defaultBlockState());
		}
	}

	private static int age(Level level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		return state.hasProperty(CropBlock.AGE) ? state.getValue(CropBlock.AGE) : -1;
	}

	private static void assertAge(GameTestHelper helper, Level level, BlockPos pos, int expected, String what) {
		helper.assertTrue(level.getBlockState(pos).is(Blocks.WHEAT), what + " : le blé a disparu (" + level.getBlockState(pos) + ")");
		helper.assertValueEqual(age(level, pos), expected, what + " : âge du blé");
	}

	private static void assertGrew(GameTestHelper helper, Level level, BlockPos pos, String what) {
		helper.assertTrue(age(level, pos) > 0, what + " : le blé aurait dû pousser (" + level.getBlockState(pos) + ")");
	}

	private static ItemStack boneMeal() {
		return new ItemStack(Items.BONE_MEAL, 3);
	}

	/** Le joueur clique sur la face {@code face} de la case avec la pile en main (comme {@code ServerPlayerGameMode#useItemOn}). */
	private static InteractionResult useBoneMeal(Level level, TestPlayers.Probe player, ItemStack stack, BlockPos pos, Direction face) {
		BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(face, 0.5), face, pos, false);
		return Items.BONE_MEAL.useOn(new UseOnContext(level, player, InteractionHand.MAIN_HAND, stack, hit));
	}

	// --- Espace (End = tranche 0) ------------------------------------------------------------------------------------

	/**
	 * Rien ne pousse sans air : blé, tige de melon et pousse de chêne à l'air libre (avec la même lumière), blé dans une
	 * coquille étanche jamais calculée (pièce inconnue : règle prudente) et dans une coquille étanche vide.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void nothingGrowsWithoutAir(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(5);
		BlockPos wheat = site.offset(-6, 0, -4);
		BlockPos stem = site.offset(-2, 0, -4);
		BlockPos sapling = site.offset(2, 0, -4);
		BlockPos unknown = site.offset(-6, 0, 4);
		BlockPos empty = site.offset(-2, 0, 4);
		BlockPos[] plants = {wheat, stem, sapling, unknown, empty};
		BlockState[] before = new BlockState[plants.length];
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				wheat(end, wheat, false);
				openPlot(end, stem, Blocks.FARMLAND, Blocks.MELON_STEM.defaultBlockState());
				openPlot(end, sapling, Blocks.DIRT, Blocks.OAK_SAPLING.defaultBlockState());
				wheat(end, unknown, true);
				wheat(end, empty, true);
			})
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, wheat, stem, sapling.above(), unknown, empty))
			.thenExecute(() -> {
				Room room = SpaceSites.sealedRoom(helper, end, empty);
				helper.assertTrue(room.oxygen() == 0.0 && !room.breathable(), "coquille vide : " + room);
				helper.assertTrue(SpaceSites.roomAt(end, unknown) == null, "coquille jamais calculée : aucune pièce connue");
				for (int i = 0; i < plants.length; i++) {
					helper.assertFalse(PressureService.breathableRoomAt(end, plants[i]), "pas d'air en " + plants[i].toShortString());
					before[i] = end.getBlockState(plants[i]);
					SpaceSites.randomTicks(end, plants[i], TICKS, 31L + i);
				}
				String[] names = {"blé à l'air libre", "tige de melon à l'air libre", "pousse de chêne à l'air libre", "blé, pièce inconnue",
					"blé, pièce vide"};
				for (int i = 0; i < plants.length; i++) {
					helper.assertTrue(end.getBlockState(plants[i]) == before[i], names[i] + " : a changé (" + end.getBlockState(plants[i]) + ")");
				}
				SpaceSites.release(end, site, site.offset(-8, -2, -6), site.offset(4, 2, 6));
			})
			.thenSucceed();
	}

	/** Dans une pièce pleine : le blé mûrit, la tige de melon grandit, la pousse de chêne passe au stade 1 (ou devient un arbre). */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void plantsGrowInAFullRoom(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(6);
		BlockPos wheat = site.offset(-4, 0, 0);
		BlockPos stem = site;
		BlockPos sapling = site.offset(4, 0, 0);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				wheat(end, wheat, true);
				enclosedPlot(end, stem, Blocks.FARMLAND, Blocks.MELON_STEM.defaultBlockState());
				enclosedPlot(end, sapling, Blocks.DIRT, Blocks.OAK_SAPLING.defaultBlockState());
			})
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, wheat, stem, sapling.above()))
			.thenExecute(() -> {
				for (BlockPos plant : new BlockPos[] {wheat, stem, sapling}) {
					SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, plant), 1.0);
					helper.assertTrue(PressureService.breathableRoomAt(end, plant), "pièce pleine en " + plant.toShortString());
				}
				SpaceSites.randomTicks(end, wheat, TICKS, 41L);
				SpaceSites.randomTicks(end, stem, TICKS, 42L);
				SpaceSites.randomTicks(end, sapling, TICKS, 43L);
				assertAge(helper, end, wheat, CropBlock.MAX_AGE, "blé dans une pièce pleine");
				BlockState stemState = end.getBlockState(stem);
				helper.assertTrue(!stemState.is(Blocks.MELON_STEM) || stemState.getValue(StemBlock.AGE) > 0, "tige de melon : " + stemState);
				BlockState saplingState = end.getBlockState(sapling);
				helper.assertTrue(!saplingState.is(Blocks.OAK_SAPLING) || saplingState.getValue(SaplingBlock.STAGE) == 1, "pousse : " + saplingState);
				SpaceSites.release(end, site, site.offset(-5, -2, -1), site.offset(5, 2, 1));
			})
			.thenSucceed();
	}

	/**
	 * Poudre d'os : refusée et non consommée sans air (avec un message pour le joueur seulement, décision D2), acceptée dans une
	 * pièce pleine ; jamais sous l'eau dans l'espace, herbes et coraux comme algue (message à part) ; un distributeur échoue sans
	 * rien consommer.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void boneMealNeedsAir(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(7);
		BlockPos outCrop = site.offset(-8, 0, -4);
		BlockPos outClick = site.offset(-4, 0, -4);
		BlockPos outDispensed = site.offset(0, 0, -4);
		BlockPos dispenser = outDispensed.north();
		BlockPos inCrop = site.offset(-8, 0, 4);
		BlockPos inClick = site.offset(-4, 0, 4);
		BlockPos seabed = site.offset(4, -1, 4);
		BlockPos water = seabed.above();
		BlockPos kelp = site.offset(8, 0, 4);
		TestPlayers.Probe[] player = new TestPlayers.Probe[1];
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				wheat(end, outCrop, false);
				wheat(end, outClick, false);
				end.setBlockAndUpdate(dispenser, Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, Direction.SOUTH));
				wheat(end, outDispensed, false);
				wheat(end, inCrop, true);
				wheat(end, inClick, true);
				// Source d'eau dans une cuvette de pierre (figée de toute façon) : cible des herbes et coraux sous l'eau.
				end.setBlockAndUpdate(seabed, Blocks.STONE.defaultBlockState());
				for (Direction direction : Direction.Plane.HORIZONTAL) {
					end.setBlockAndUpdate(water.relative(direction), Blocks.STONE.defaultBlockState());
				}
				end.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
				// Algue au fond d'un puits d'eau de pierre, une source au-dessus d'elle : elle accepterait la poudre d'os.
				end.setBlockAndUpdate(kelp.below(), Blocks.STONE.defaultBlockState());
				for (Direction direction : Direction.Plane.HORIZONTAL) {
					end.setBlockAndUpdate(kelp.relative(direction), Blocks.STONE.defaultBlockState());
					end.setBlockAndUpdate(kelp.above().relative(direction), Blocks.STONE.defaultBlockState());
				}
				end.setBlockAndUpdate(kelp.above(), Blocks.WATER.defaultBlockState());
				end.setBlockAndUpdate(kelp, Blocks.KELP.defaultBlockState());
				player[0] = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.validName("jardinier"), false);
			})
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, outCrop, outClick, outDispensed, inCrop, inClick))
			.thenExecute(() -> {
				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, inCrop), 1.0);
				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, inClick), 1.0);

				ItemStack stack = boneMeal();
				helper.assertFalse(BoneMealItem.growCrop(stack, end, outCrop), "poudre d'os acceptée à l'air libre");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée à l'air libre");
				assertAge(helper, end, outCrop, 0, "blé à l'air libre");

				stack = boneMeal();
				helper.assertTrue(BoneMealItem.growCrop(stack, end, inCrop), "poudre d'os refusée dans une pièce pleine");
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os dans une pièce pleine");
				assertGrew(helper, end, inCrop, "poudre d'os dans une pièce pleine");

				stack = boneMeal();
				helper.assertFalse(BoneMealItem.growWaterPlant(stack, end, water, null), "herbes sous l'eau dans l'espace");
				helper.assertFalse(BoneMealItem.growWaterPlant(stack, end, water, Direction.UP), "coraux sous l'eau dans l'espace");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée sous l'eau");

				// D2 : le joueur voit pourquoi, sans rien perdre ; dans la pièce, pas de message.
				TestPlayers.Probe probe = player[0];
				probe.clearMessages();
				stack = boneMeal();
				InteractionResult result = useBoneMeal(end, probe, stack, outClick, Direction.UP);
				helper.assertTrue(result == InteractionResult.PASS, "clic à l'air libre : " + result);
				helper.assertTrue(probe.shown(SpaceGrowth.NO_AIR_MESSAGE), "message attendu à l'air libre : " + probe.overlays);
				helper.assertValueEqual(probe.overlays.size(), 1, "un clic, un message");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée par le clic à l'air libre");
				assertAge(helper, end, outClick, 0, "blé cliqué à l'air libre");

				probe.clearMessages();
				stack = boneMeal();
				result = useBoneMeal(end, probe, stack, seabed, Direction.UP);
				helper.assertTrue(result == InteractionResult.PASS, "clic sous l'eau : " + result);
				helper.assertTrue(probe.shown(SpaceGrowth.UNDERWATER_MESSAGE), "message « sous l'eau » attendu : " + probe.overlays);
				helper.assertValueEqual(probe.overlays.size(), 1, "un clic sous l'eau, un message");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée sous l'eau");

				probe.clearMessages();
				stack = boneMeal();
				BlockState kelpBefore = end.getBlockState(kelp);
				result = useBoneMeal(end, probe, stack, kelp, Direction.UP);
				helper.assertTrue(result == InteractionResult.PASS, "clic sur l'algue : " + result);
				helper.assertTrue(probe.shown(SpaceGrowth.UNDERWATER_MESSAGE), "message « sous l'eau » attendu sur l'algue : " + probe.overlays);
				helper.assertValueEqual(probe.overlays.size(), 1, "un clic sur l'algue, un message");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée par l'algue");
				helper.assertTrue(end.getBlockState(kelp) == kelpBefore && end.getBlockState(kelp.above()).is(Blocks.WATER), "l'algue a poussé");

				probe.clearMessages();
				stack = boneMeal();
				result = useBoneMeal(end, probe, stack, inClick, Direction.UP);
				helper.assertTrue(result.consumesAction(), "clic dans la pièce : " + result);
				helper.assertTrue(probe.overlays.isEmpty(), "aucun message dans la pièce : " + probe.overlays);
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os du clic dans la pièce");
				assertGrew(helper, end, inClick, "clic dans la pièce");

				DispenserBlockEntity entity = (DispenserBlockEntity) end.getBlockEntity(dispenser);
				entity.setItem(0, boneMeal());
				end.setBlockAndUpdate(dispenser.north(), Blocks.REDSTONE_BLOCK.defaultBlockState());
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(end.getBlockState(dispenser).getValue(DispenserBlock.TRIGGERED), "distributeur non déclenché");
				DispenserBlockEntity entity = (DispenserBlockEntity) end.getBlockEntity(dispenser);
				helper.assertValueEqual(entity.getItem(0).getCount(), 3, "poudre d'os du distributeur à l'air libre");
				assertAge(helper, end, outDispensed, 0, "blé du distributeur");
				entity.clearContent();
				TestPlayers.disconnect(helper, player[0]);
				SpaceSites.release(end, site, site.offset(-10, -2, -6), site.offset(10, 2, 6));
			})
			.thenSucceed();
	}

	/** Seuil (décision D3) : à 40 % d'O2, rien ne pousse et la poudre d'os est refusée ; à 50 %, comme pour respirer, tout pousse. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void growthStartsAtHalfFull(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(8);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> wheat(end, site, true))
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, site))
			.thenExecute(() -> {
				helper.assertValueEqual(PressureSettings.breathableRoomLevel, 0.5, "seuil respirable");
				Room room = SpaceSites.sealedRoom(helper, end, site);
				SpaceSites.fill(helper, end, room, 0.4);
				helper.assertFalse(PressureService.breathableRoomAt(end, site), "pièce à 40 % respirable");
				SpaceSites.randomTicks(end, site, TICKS, 51L);
				assertAge(helper, end, site, 0, "blé à 40 %");
				ItemStack stack = boneMeal();
				helper.assertFalse(BoneMealItem.growCrop(stack, end, site), "poudre d'os acceptée à 40 %");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée à 40 %");

				SpaceSites.fill(helper, end, room, 0.5);
				helper.assertTrue(PressureService.breathableRoomAt(end, site), "pièce à 50 % non respirable");
				helper.assertTrue(BoneMealItem.growCrop(stack, end, site), "poudre d'os refusée à 50 %");
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os à 50 %");
				SpaceSites.randomTicks(end, site, TICKS, 52L);
				assertAge(helper, end, site, CropBlock.MAX_AGE, "blé à 50 %");
				SpaceSites.release(end, site, site.offset(-1, -2, -1), site.offset(1, 2, 1));
			})
			.thenSucceed();
	}

	/**
	 * Brèche (décision D5) : la pièce n'est plus respirable au plus 5 ticks après ; le blé remis à l'âge 0 ne pousse plus, ne
	 * meurt pas, et la poudre d'os est refusée. La paroi remise et la pièce de nouveau pleine, il repousse.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void breachStopsGrowthWithoutKillingThePlant(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(9);
		// Paroi à côté de la case au-dessus du blé (pas contre lui) : la brèche ne le touche pas.
		BlockPos wall = site.offset(1, 1, 0);
		BlockState young = Blocks.WHEAT.defaultBlockState();
		long[] breachTick = new long[1];
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> wheat(end, site, true))
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, site))
			.thenExecute(() -> {
				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, site), 1.0);
				SpaceSites.randomTicks(end, site, TICKS, 61L);
				assertAge(helper, end, site, CropBlock.MAX_AGE, "blé avant la brèche");
				breachTick[0] = end.getGameTime();
				end.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
			})
			.thenWaitUntil(() -> helper.assertFalse(PressureService.breathableRoomAt(end, site), "pièce encore respirable après la brèche"))
			.thenExecute(() -> {
				long elapsed = end.getGameTime() - breachTick[0];
				helper.assertTrue(elapsed <= PressureSettings.recomputeDelayTicks + 1, "pièce non respirable après " + elapsed + " ticks (au plus 5)");
				end.setBlock(site, young, Block.UPDATE_CLIENTS);
				SpaceSites.randomTicks(end, site, TICKS, 62L);
				assertAge(helper, end, site, 0, "blé après la brèche");
				ItemStack stack = boneMeal();
				helper.assertFalse(BoneMealItem.growCrop(stack, end, site), "poudre d'os acceptée après la brèche");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée après la brèche");
				end.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
			})
			.thenExecuteAfter(PressureSettings.recomputeDelayTicks + 2, () -> {
				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, site), 1.0);
				SpaceSites.randomTicks(end, site, TICKS, 63L);
				assertAge(helper, end, site, CropBlock.MAX_AGE, "blé, paroi remise et pièce remplie");
				SpaceSites.release(end, site, site.offset(-1, -2, -1), site.offset(1, 2, 1));
			})
			.thenSucceed();
	}

	/**
	 * Chunk de la pièce devenu inaccessible (sa pièce est détachée, son O2 gardé dans le chunk) : pièce inconnue, rien ne
	 * pousse. Le chunk de nouveau accessible, la pièce revient avec son O2 en quelques ticks et le blé pousse.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void inaccessibleRoomStopsGrowthUntilItReturns(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(10);
		long[] since = new long[1];
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> wheat(end, site, true))
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, end, site))
			.thenExecute(() -> {
				WorldRoomManager manager = PressureService.world(end);
				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, site), 1.0);
				LevelChunk chunk = end.getChunkAt(site);
				manager.onChunkInaccessible(chunk);
				helper.assertTrue(manager.roomAt(site) == null, "pièce encore indexée, chunk inaccessible");
				helper.assertFalse(PressureService.breathableRoomAt(end, site), "pièce respirable, chunk inaccessible");
				SpaceSites.randomTicks(end, site, TICKS, 71L);
				assertAge(helper, end, site, 0, "blé, chunk inaccessible");
				since[0] = end.getGameTime();
				manager.onChunkAccessible(chunk);
			})
			.thenWaitUntil(() -> helper.assertTrue(PressureService.breathableRoomAt(end, site), "pièce pas encore revenue"))
			.thenExecute(() -> {
				long elapsed = end.getGameTime() - since[0];
				helper.assertTrue(elapsed <= 20, "pièce revenue après " + elapsed + " ticks");
				SpaceSites.randomTicks(end, site, TICKS, 72L);
				assertAge(helper, end, site, CropBlock.MAX_AGE, "blé, chunk de nouveau accessible");
				SpaceSites.release(end, site, site.offset(-1, -2, -1), site.offset(1, 2, 1));
			})
			.thenSucceed();
	}

	/**
	 * Poudre d'os sur ce qu'elle ferait pousser sans être une plante : l'herbe (des herbes et des fleurs au-dessus) et la terre
	 * racinée (des racines en dessous). Dehors : refusée, non consommée, message au joueur. Dans une pièce pleine dont l'herbe
	 * est le sol et la terre racinée le plafond (parois : air de la case du dessus ou du dessous) : acceptée.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void boneMealOnGrassAndRootsNeedsAir(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(11);
		BlockPos outGrass = site.offset(-4, 0, -4);
		BlockPos outRoots = site.offset(0, 2, -4);
		// Coquille de 3 × 4 × 3 : herbe au milieu du sol, terre racinée au milieu du plafond, deux cases d'air entre elles.
		BlockPos inGrass = site.offset(-2, 0, 4);
		BlockPos inRoots = inGrass.above(3);
		TestPlayers.Probe[] player = new TestPlayers.Probe[1];
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				end.setBlockAndUpdate(outGrass.below(), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(outGrass, Blocks.GRASS_BLOCK.defaultBlockState());
				end.setBlockAndUpdate(outRoots, Blocks.ROOTED_DIRT.defaultBlockState());
				SpaceSites.shell(end, inGrass.offset(-1, 0, -1), inRoots.offset(1, 0, 1), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(inGrass, Blocks.GRASS_BLOCK.defaultBlockState());
				end.setBlockAndUpdate(inRoots, Blocks.ROOTED_DIRT.defaultBlockState());
				player[0] = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.validName("jardinier"), false);
			})
			.thenExecuteAfter(1, () -> {
				TestPlayers.Probe probe = player[0];
				ItemStack stack = boneMeal();
				InteractionResult result = useBoneMeal(end, probe, stack, outGrass, Direction.UP);
				helper.assertTrue(result == InteractionResult.PASS, "herbe dehors : " + result);
				helper.assertTrue(probe.shown(SpaceGrowth.NO_AIR_MESSAGE), "message attendu sur l'herbe dehors : " + probe.overlays);
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée sur l'herbe dehors");
				helper.assertTrue(end.getBlockState(outGrass.above()).isAir(), "l'herbe dehors a fait pousser " + end.getBlockState(outGrass.above()));
				helper.assertFalse(BoneMealItem.growCrop(stack, end, outRoots), "poudre d'os acceptée sur la terre racinée dehors");
				helper.assertValueEqual(stack.getCount(), 3, "poudre d'os consommée sur la terre racinée dehors");
				helper.assertTrue(end.getBlockState(outRoots.below()).isAir(), "racines dehors : " + end.getBlockState(outRoots.below()));

				SpaceSites.fill(helper, end, SpaceSites.sealedRoom(helper, end, inGrass.above()), 1.0);
				// Terre racinée d'abord : l'herbe pourrait sinon faire pousser une grande herbe jusque sous le plafond.
				stack = boneMeal();
				helper.assertTrue(BoneMealItem.growCrop(stack, end, inRoots), "poudre d'os refusée sur la terre racinée de la pièce (air dessous)");
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os sur la terre racinée de la pièce");
				helper.assertTrue(end.getBlockState(inRoots.below()).is(Blocks.HANGING_ROOTS), "racines dans la pièce : " + end.getBlockState(inRoots.below()));
				probe.clearMessages();
				stack = boneMeal();
				result = useBoneMeal(end, probe, stack, inGrass, Direction.UP);
				helper.assertTrue(result.consumesAction(), "herbe de la pièce : " + result);
				helper.assertTrue(probe.overlays.isEmpty(), "aucun message dans la pièce : " + probe.overlays);
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os sur l'herbe de la pièce");
				TestPlayers.disconnect(helper, probe);
				SpaceSites.release(end, site, site.offset(-5, -1, -5), site.offset(1, 3, 5));
			})
			.thenSucceed();
	}

	/**
	 * Un bloc qui n'est pas une plante garde son tic aléatoire dans l'espace, hors de toute pièce : de la glace sous une pierre
	 * lumineuse fond (une source d'eau), et cette source reste immobile (C18, C19).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void nonPlantsKeepTheirRandomTicksInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(12);
		BlockState ice = Blocks.ICE.defaultBlockState();
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				SpaceSites.floor(end, site.offset(-2, -1, -2), site.offset(2, -1, 2), Blocks.STONE.defaultBlockState());
				end.setBlockAndUpdate(site.above(), Blocks.GLOWSTONE.defaultBlockState());
				end.setBlockAndUpdate(site, ice);
			})
			// Seuil de IceBlock#randomTick : lumière de bloc au-dessus de 11 moins l'atténuation de la glace.
			.thenWaitUntil(() -> helper.assertTrue(end.getBrightness(LightLayer.BLOCK, site) > 11 - ice.getLightDampening(),
				"lumière pas encore prête sur la glace : " + end.getBrightness(LightLayer.BLOCK, site)))
			.thenExecute(() -> {
				helper.assertFalse(PressureService.breathableRoomAt(end, site), "aucune pièce autour de la glace");
				SpaceSites.randomTicks(end, site, 20, 91L);
				BlockState melted = end.getBlockState(site);
				helper.assertTrue(melted.is(Blocks.WATER) && end.getFluidState(site).isSource(), "la glace aurait dû fondre : " + melted);
			})
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(end.getBlockState(site).is(Blocks.WATER) && end.getFluidState(site).isSource(), "source de la glace fondue");
				for (Direction direction : Direction.Plane.HORIZONTAL) {
					helper.assertTrue(end.getBlockState(site.relative(direction)).isAir(), "la glace fondue coule vers " + direction);
				}
				SpaceSites.release(end, site, site.offset(-2, -1, -2), site.offset(2, 1, 2));
			})
			.thenSucceed();
	}

	// --- Contrôle dans l'Overworld (même lot) : vanilla --------------------------------------------------------------------

	/** Sans pièce : le blé éclairé pousse sous tics forcés, la poudre d'os est acceptée (sans message), sous l'eau aussi. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 200)
	public void overworldCropsStayVanilla(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos ticked = helper.absolutePos(new BlockPos(1, 2, 1));
		BlockPos fed = helper.absolutePos(new BlockPos(5, 2, 1));
		BlockPos clicked = helper.absolutePos(new BlockPos(1, 2, 5));
		BlockPos water = helper.absolutePos(new BlockPos(5, 1, 5));
		for (BlockPos plant : new BlockPos[] {ticked, fed, clicked}) {
			openPlot(level, plant, Blocks.FARMLAND, Blocks.WHEAT.defaultBlockState());
		}
		level.setBlockAndUpdate(water.below(), Blocks.STONE.defaultBlockState());
		for (Direction direction : Direction.Plane.HORIZONTAL) {
			level.setBlockAndUpdate(water.relative(direction), Blocks.STONE.defaultBlockState());
		}
		level.setBlockAndUpdate(water, Blocks.WATER.defaultBlockState());
		TestPlayers.Probe probe = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 1, 3), TestPlayers.validName("fermier"), false);
		helper.startSequence()
			.thenWaitUntil(() -> SpaceSites.assertLit(helper, level, ticked, fed, clicked))
			.thenExecute(() -> {
				helper.assertFalse(PressureService.breathableRoomAt(level, ticked), "aucune pièce dans l'Overworld");
				SpaceSites.randomTicks(level, ticked, TICKS, 81L);
				assertAge(helper, level, ticked, CropBlock.MAX_AGE, "blé de l'Overworld sous tics forcés");

				ItemStack stack = boneMeal();
				helper.assertTrue(BoneMealItem.growCrop(stack, level, fed), "poudre d'os refusée dans l'Overworld");
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os dans l'Overworld");

				stack = boneMeal();
				helper.assertTrue(BoneMealItem.growWaterPlant(stack, level, water, null), "herbes sous l'eau refusées dans l'Overworld");
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os sous l'eau dans l'Overworld");

				stack = boneMeal();
				InteractionResult result = useBoneMeal(level, probe, stack, clicked, Direction.UP);
				helper.assertTrue(result.consumesAction(), "clic dans l'Overworld : " + result);
				helper.assertFalse(probe.shown(SpaceGrowth.NO_AIR_MESSAGE), "message dans l'Overworld : " + probe.overlays);
				helper.assertValueEqual(stack.getCount(), 2, "poudre d'os du clic dans l'Overworld");
				TestPlayers.disconnect(helper, probe);
				for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 0, 0)), helper.absolutePos(new BlockPos(7, 4, 7)))) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
				}
			})
			.thenSucceed();
	}
}
