package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.IngredientAllocation;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.grid.staticgrid.WorldGridContext;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerBlockEntityEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.PushReaction;
import org.jspecify.annotations.Nullable;

public class SpaceCraftGameTests {
	@GameTest
	public void armorBlockCanBePlaced(GameTestHelper helper) {
		BlockPos pos = new BlockPos(0, 1, 0);
		helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, pos);
		helper.succeed();
	}

	/**
	 * Deux batteries séparées d'un trou : poser un bloc de liaison fusionne les grilles, le retirer les
	 * scinde. Une grille n'est refaite qu'une fois par délai : juste après le retrait, l'ancienne reste en service.
	 */
	@GameTest(maxTicks = 120)
	public void staticGridMergesAndSplits(GameTestHelper helper) {
		BlockPos left = new BlockPos(1, 1, 1);
		BlockPos link = new BlockPos(2, 1, 1);
		BlockPos right = new BlockPos(3, 1, 1);
		helper.setBlock(left, ModBlocks.BATTERY);
		helper.setBlock(right, ModBlocks.BATTERY);
		assertSeparate(helper, left, right, "sans liaison");

		helper.startSequence()
			// Liaison par un bloc du mod.
			.thenExecute(() -> helper.setBlock(link, ModBlocks.LIGHT_ARMOR_BLOCK))
			.thenWaitUntil(() -> assertMerged(helper, left, right, 3, "armure posée"))
			.thenExecute(() -> {
				helper.setBlock(link, Blocks.AIR);
				helper.assertTrue(gridAt(helper, left) == gridAt(helper, right), "grille scindée avant la fin de son délai");
			})
			.thenWaitUntil(() -> assertSeparate(helper, left, right, "armure retirée"))
			// Liaison par un bloc vanilla décoratif (détecté par le mixin LevelChunk).
			.thenExecute(() -> helper.setBlock(link, Blocks.GLASS))
			.thenWaitUntil(() -> assertMerged(helper, left, right, 3, "verre posé"))
			.thenExecute(() -> helper.setBlock(link, Blocks.STONE))
			.thenWaitUntil(() -> assertSeparate(helper, left, right, "verre remplacé par de la pierre"))
			.thenSucceed();
	}

	/**
	 * Retrait incrémental (HANGAR_SHUTTER_DESIGN, étape 12) : deux batteries reliées par une bande d'armure de 2 de large ; retirer
	 * un bloc de la bande (ses voisins restent reliés par l'autre rangée) le sort de la grille sans la refaire ; retirer ensuite son
	 * voisin de l'autre rangée coupe la bande : la grille se scinde à la reconstruction suivante.
	 */
	@GameTest(maxTicks = 80)
	public void memberRemovalThatKeepsTheGridWholeDoesNotRebuild(GameTestHelper helper) {
		BlockPos left = new BlockPos(1, 1, 1);
		BlockPos right = new BlockPos(5, 1, 1);
		helper.setBlock(left, ModBlocks.BATTERY);
		helper.setBlock(right, ModBlocks.BATTERY);
		for (int x = 2; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.startSequence()
			.thenWaitUntil(() -> assertMerged(helper, left, right, 8, "bande posée"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 1)
			.thenExecute(() -> {
				StaticGrid grid = gridAt(helper, left);
				helper.setBlock(new BlockPos(3, 1, 1), Blocks.AIR);
				StaticGrid after = gridAt(helper, left);
				helper.assertTrue(after == grid, "grille refaite pour un retrait qui ne la scinde pas");
				helper.assertValueEqual(after.size(), 7, "taille après le retrait incrémental");
				helper.assertTrue(gridAt(helper, new BlockPos(3, 1, 1)) == null, "position retirée encore indexée");
				helper.setBlock(new BlockPos(3, 1, 2), Blocks.AIR);
			})
			.thenWaitUntil(() -> {
				StaticGrid gridLeft = gridAt(helper, left);
				StaticGrid gridRight = gridAt(helper, right);
				helper.assertTrue(gridLeft != null && gridRight != null && gridLeft != gridRight, "grilles non séparées (bande coupée)");
				helper.assertValueEqual(gridLeft.size(), 3, "taille de la grille de gauche (bande coupée)");
				helper.assertValueEqual(gridRight.size(), 3, "taille de la grille de droite (bande coupée)");
			})
			.thenSucceed();
	}

	/** Écrit un bloc avec notification de la grille mais sans mise à jour de voisinage (rien ne vide la file entre deux écritures). */
	private static void setQuietly(GameTestHelper helper, BlockPos relative, BlockState state) {
		helper.getLevel().setBlock(helper.absolutePos(relative), state, Block.UPDATE_CLIENTS);
	}

	/**
	 * Corrections après revue (point bloquant) : batterie, 4 armures, batterie ; les armures 2 et 3 retirées dans le même tick,
	 * sans requête de grille entre les deux (lot traité d'un coup, comme après une explosion ou un {@code /fill}) : la région retirée
	 * coupe la grille, qui se scinde à la reconstruction suivante (avant : chaque armure, voyant l'autre comme non membre, passait
	 * pour une feuille et la grille gardait deux morceaux séparés).
	 */
	@GameTest(maxTicks = 80)
	public void neighboursRemovedInTheSameTickSplitTheGrid(GameTestHelper helper) {
		BlockPos left = new BlockPos(1, 1, 1);
		BlockPos right = new BlockPos(6, 1, 1);
		helper.setBlock(left, ModBlocks.BATTERY);
		helper.setBlock(right, ModBlocks.BATTERY);
		for (int x = 2; x <= 5; x++) {
			helper.setBlock(new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.startSequence()
			.thenWaitUntil(() -> assertMerged(helper, left, right, 6, "ligne posée"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 1)
			.thenExecute(() -> {
				setQuietly(helper, new BlockPos(3, 1, 1), Blocks.AIR.defaultBlockState());
				setQuietly(helper, new BlockPos(4, 1, 1), Blocks.AIR.defaultBlockState());
			})
			.thenWaitUntil(() -> {
				StaticGrid gridLeft = gridAt(helper, left);
				StaticGrid gridRight = gridAt(helper, right);
				helper.assertTrue(gridLeft != null && gridRight != null && gridLeft != gridRight, "grille gardée en deux morceaux séparés");
				helper.assertValueEqual(gridLeft.size(), 2, "taille de la grille de gauche");
				helper.assertValueEqual(gridRight.size(), 2, "taille de la grille de droite");
				helper.assertValueEqual(gridLeft.blockEntities().size(), 1, "batteries de la grille de gauche");
			})
			.thenSucceed();
	}

	/**
	 * Variante (porte de 2 blocs retirée d'un coup par le service de construction) : batterie, armure, porte (moitié basse puis
	 * moitié haute), armure, batterie, reliées seulement par la porte ; la porte retirée, les deux côtés forment deux grilles.
	 */
	@GameTest(maxTicks = 80)
	public void tallDoorRemovedAtOnceSplitsTheGrid(GameTestHelper helper) {
		BlockPos left = new BlockPos(1, 1, 1);
		BlockPos lower = new BlockPos(3, 1, 1);
		BlockPos right = new BlockPos(5, 2, 1);
		helper.setBlock(left, ModBlocks.BATTERY);
		helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		TallDoorGameTests.setDoor(helper, lower, Direction.SOUTH);
		helper.setBlock(new BlockPos(4, 2, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(right, ModBlocks.BATTERY);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gridAt(helper, left) != null && gridAt(helper, left) == gridAt(helper, right), "porte pas reliée"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 1)
			.thenExecute(() -> com.spacecraft.grid.construction.ConstructionService.remove(ConstructionTests.context(helper, lower),
				helper.absolutePos(lower), (net.minecraft.world.entity.player.Player) null))
			.thenWaitUntil(() -> {
				helper.assertTrue(helper.getBlockState(lower).isAir() && helper.getBlockState(lower.above()).isAir(), "porte restée");
				StaticGrid gridLeft = gridAt(helper, left);
				StaticGrid gridRight = gridAt(helper, right);
				helper.assertTrue(gridLeft != null && gridRight != null && gridLeft != gridRight, "grille gardée en deux morceaux séparés");
				helper.assertValueEqual(gridLeft.size(), 2, "taille de la grille de gauche");
				helper.assertValueEqual(gridRight.size(), 2, "taille de la grille de droite");
			})
			.thenSucceed();
	}

	/**
	 * Corrections après revue (point 2) : un bloc qui portait une block entity ne quitte jamais sa grille par retrait incrémental.
	 * Batterie au bout d'une ligne d'armures : retirée (une « feuille »), la grille est refaite, et sans block entity elle n'existe
	 * plus (avant : une grille vide de block entity restait en service et absorbait les blocs posés contre elle).
	 */
	@GameTest(maxTicks = 60)
	public void removingTheLastBlockEntityDissolvesTheGrid(GameTestHelper helper) {
		BlockPos battery = new BlockPos(1, 1, 1);
		BlockPos armor = new BlockPos(2, 1, 1);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(3, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gridAt(helper, armor) != null && gridAt(helper, armor).size() == 3, "grille pas construite"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 1)
			.thenExecute(() -> helper.setBlock(battery, Blocks.AIR))
			.thenWaitUntil(() -> helper.assertTrue(gridAt(helper, armor) == null, "grille sans block entity restée : " + gridAt(helper, armor)))
			.thenSucceed();
	}

	/**
	 * Ajouts en lot (corrections après revue, point 3) : trois armures en ligne posées dans le même tick contre une grille, sans
	 * requête entre elles : toutes la rejoignent sans reconstruction, quel que soit l'ordre de traitement.
	 */
	@GameTest(maxTicks = 60)
	public void neighboursPlacedTogetherJoinWithoutRebuild(GameTestHelper helper) {
		BlockPos battery = new BlockPos(1, 1, 1);
		helper.setBlock(battery, ModBlocks.BATTERY);
		StaticGrid[] grid = new StaticGrid[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gridAt(helper, battery) != null, "pas de grille pour la batterie"))
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 1)
			.thenExecute(() -> {
				grid[0] = gridAt(helper, battery);
				for (int x = 4; x >= 2; x--) {
					setQuietly(helper, new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				setQuietly(helper, new BlockPos(4, 2, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				StaticGrid after = gridAt(helper, battery);
				helper.assertTrue(after == grid[0], "grille refaite pour des ajouts voisins posés ensemble");
				helper.assertValueEqual(after.size(), 5, "taille après les ajouts");
				for (int x = 2; x <= 4; x++) {
					helper.assertTrue(gridAt(helper, new BlockPos(x, 1, 1)) == grid[0], "armure en " + x + " hors de la grille");
				}
			})
			.thenIdle(StaticGridManager.REBUILD_COOLDOWN + 2)
			.thenExecute(() -> helper.assertTrue(gridAt(helper, battery) == grid[0], "grille refaite après les ajouts"))
			.thenSucceed();
	}

	/** Un bloc sans BE posé contre une grille la rejoint aussitôt, sans reconstruction ; un convoyeur, lui, attend la reconstruction. */
	@GameTest(maxTicks = 60)
	public void blockPlacedAgainstGridJoinsWithoutRebuild(GameTestHelper helper) {
		BlockPos battery = new BlockPos(1, 1, 1);
		helper.setBlock(battery, ModBlocks.BATTERY);
		StaticGrid grid = gridAt(helper, battery);
		helper.assertTrue(grid != null, "pas de grille pour la batterie");
		for (int x = 2; x <= 4; x++) {
			BlockPos armor = new BlockPos(x, 1, 1);
			helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.assertTrue(gridAt(helper, armor) == grid, "armure en " + x + " hors de la grille d'origine");
		}
		helper.assertValueEqual(grid.size(), 4, "taille après ajouts");

		BlockPos tube = new BlockPos(5, 1, 1);
		helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
		helper.assertTrue(gridAt(helper, tube) == null, "tube ajouté sans reconstruction");
		helper.succeedWhen(() -> {
			StaticGrid rebuilt = gridAt(helper, tube);
			helper.assertTrue(rebuilt != null && rebuilt != grid && rebuilt == gridAt(helper, battery), "tube absent de la grille refaite");
			helper.assertValueEqual(rebuilt.size(), 5, "taille après reconstruction");
		});
	}

	/**
	 * Une BE posée au bout d'un chemin que la grille voisine ne connaît pas (blocs écrits sans
	 * notification, comme une structure générée) : son parcours s'arrête à cette grille au lieu de la
	 * recouvrir, puis la grille l'absorbe en se refaisant. Chaque batterie n'est comptée qu'une fois.
	 */
	@GameTest(maxTicks = 60)
	public void seedMeetingAnotherGridIsAbsorbedByIt(GameTestHelper helper) {
		BlockPos first = new BlockPos(1, 1, 1);
		BlockPos second = new BlockPos(4, 1, 1);
		helper.setBlock(first, ModBlocks.BATTERY);
		helper.assertTrue(gridAt(helper, first) != null, "pas de grille pour la première batterie");
		writeSilently(helper, new BlockPos(2, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		writeSilently(helper, new BlockPos(3, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		helper.setBlock(second, ModBlocks.BATTERY);
		helper.assertTrue(gridAt(helper, second) == null, "seconde grille chevauchant la première");

		helper.succeedWhen(() -> {
			StaticGrid merged = gridAt(helper, first);
			helper.assertTrue(merged != null && merged == gridAt(helper, second), "batteries non réunies");
			helper.assertValueEqual(merged.size(), 4, "taille de la grille réunie");
			helper.assertValueEqual(merged.blockEntities().size(), 2, "BE de la grille réunie");
			helper.assertValueEqual(merged.power().lastReport().storages(), 2, "batteries du réseau électrique");
		});
	}

	/**
	 * Une BE dont le chunk n'est pas accessible n'a pas de grille (pas de grille « fantôme » sans
	 * réseau électrique) ; elle en reçoit une dès que le chunk le devient.
	 */
	@GameTest
	public void blockEntityInInaccessibleChunkWaitsForIt(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos far = helper.absolutePos(BlockPos.ZERO).offset(4096, 0, 0);
		int chunkX = far.getX() >> 4;
		int chunkZ = far.getZ() >> 4;
		helper.assertTrue(level.getChunkSource().getChunkNow(chunkX, chunkZ) == null, "le chunk lointain est déjà accessible");

		BatteryBlockEntity battery = new BatteryBlockEntity(far, ModBlocks.BATTERY.defaultBlockState());
		battery.setLevel(level);
		ServerBlockEntityEvents.BLOCK_ENTITY_LOAD.invoker().onLoad(battery, level);
		StaticGridManager manager = StaticGridManager.get(level);
		try {
			helper.assertTrue(manager.gridAt(far) == null, "grille créée dans un chunk inaccessible");
			level.getChunk(chunkX, chunkZ);
			StaticGrid grid = manager.gridAt(far);
			helper.assertTrue(grid != null && grid.owns(battery), "la batterie n'a pas reçu de grille quand son chunk est devenu accessible");
		} finally {
			battery.setRemoved();
			ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.invoker().onUnload(battery, level);
		}
		helper.succeed();
	}

	/** Une satisfaction que plus aucun réseau ne résout est périmée : la machine ne travaille pas dessus. */
	@GameTest(maxTicks = 40)
	public void staleSatisfactionPowersNothing(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		MachineBlockEntity machine = new MachineBlockEntity(MachineKind.REFINERY, helper.absolutePos(new BlockPos(1, 1, 1)),
			ModBlocks.REFINERY.defaultBlockState());
		machine.setLevel(level);
		GridContext context = new WorldGridContext(level, new UnresolvedGrid());
		machine.attachToHost(context);
		machine.setItem(0, new ItemStack(raw, 4));
		machine.serverTick(context);
		machine.onPowerSupplied(1.0);
		helper.assertValueEqual(machine.satisfaction(), 1.0, "satisfaction juste après la résolution");

		helper.runAfterDelay(5, () -> {
			helper.assertValueEqual(machine.satisfaction(), 0.0, "satisfaction périmée");
			for (int i = 0; i < 2000; i++) {
				machine.serverTick(context);
			}
			helper.assertValueEqual(count(machine, ingot), 0, "lingots produits avec une satisfaction périmée");
			helper.assertValueEqual(count(machine, raw), 4, "minerai consommé avec une satisfaction périmée");
			helper.succeed();
		});
	}

	/**
	 * Cargo → tube → raffinerie → tube → cargo, alimentés par une batterie chargée. La raffinerie fait 2×4×2 cases (fiche 02) : case
	 * principale (2,2,2), empreinte x 2–3, y 1–4, z 2–3 ; le cargo d'entrée arrive par le port du bas de la façade (case (1,0,0),
	 * face nord), le cargo de sortie part du port du dos (case (0,0,1), face sud).
	 */
	@GameTest(maxTicks = 400)
	public void conveyorFeedsRefineryBetweenCargos(GameTestHelper helper) {
		BlockPos inputCargo = new BlockPos(3, 1, 0);
		BlockPos refinery = new BlockPos(2, 2, 2);
		BlockPos outputCargo = new BlockPos(2, 1, 5);
		BlockPos battery = new BlockPos(1, 1, 2);
		helper.setBlock(inputCargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(new BlockPos(3, 1, 1), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		helper.setBlock(new BlockPos(2, 1, 4), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(outputCargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		helper.getBlockEntity(inputCargo, CargoContainerBlockEntity.class).setItem(0, new ItemStack(raw, 4));

		StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(refinery));
		helper.assertTrue(grid != null && grid.conveyorNetwork(helper.absolutePos(refinery)) != null, "la raffinerie doit être sur un réseau de convoyeurs");

		helper.succeedWhen(() -> {
			Container in = helper.getBlockEntity(inputCargo, CargoContainerBlockEntity.class);
			Container out = helper.getBlockEntity(outputCargo, CargoContainerBlockEntity.class);
			MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
			int ingots = count(in, ingot) + count(out, ingot);
			helper.assertValueEqual(count(in, raw) + count(machine, raw), 0, "minerai restant");
			helper.assertValueEqual(ingots, 4, "lingots livrés aux cargos");
			helper.assertValueEqual(count(machine, ingot), 0, "lingots restés dans la raffinerie");
			helper.assertTrue(helper.getBlockEntity(battery, BatteryBlockEntity.class).stored() < BlockDefinitions.BATTERY.capacityMWh(),
				"la batterie a fourni l'énergie");
		});
	}

	/**
	 * Sans énergie, une raffinerie chargée de minerai ne progresse pas ; une batterie la relance. Raffinerie de 2×4×2 cases : case
	 * principale (1,2,1), empreinte x 1–2, y 1–4, z 1–2 ; la batterie se pose contre son flanc est.
	 */
	@GameTest(maxTicks = 200)
	public void refineryStopsWithoutPower(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 2, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		helper.getBlockEntity(refinery, MachineBlockEntity.class).setItem(0, new ItemStack(raw, 2));

		helper.runAfterDelay(60, () -> {
			MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
			helper.assertValueEqual(count(machine, raw), 2, "minerai consommé sans énergie");
			helper.assertValueEqual(count(machine, ingot), 0, "lingots produits sans énergie");
			helper.assertTrue(machine.isProcessing() && machine.satisfaction() == 0, "la raffinerie devrait attendre de l'énergie");
			BlockPos battery = new BlockPos(3, 1, 1);
			helper.setBlock(battery, ModBlocks.BATTERY);
			helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		});
		helper.succeedWhen(() -> helper.assertTrue(count(helper.getBlockEntity(refinery, MachineBlockEntity.class), ingot) >= 1,
			"aucun lingot après l'arrivée de la batterie"));
	}

	/**
	 * Le cuivre vanilla se raffine comme le fer et l'or : cuivre brut → lingot de cuivre, rendement 1 (raffinerie de 2×4×2 cases,
	 * case principale (1,2,1), batterie contre son flanc est).
	 */
	@GameTest(maxTicks = 300)
	public void refineryRefinesRawCopper(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 2, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		BlockPos battery = new BlockPos(3, 1, 1);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.getBlockEntity(refinery, MachineBlockEntity.class).setItem(0, new ItemStack(Items.RAW_COPPER, 2));
		helper.succeedWhen(() -> {
			MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
			helper.assertValueEqual(count(machine, Items.COPPER_INGOT), 2, "lingots de cuivre raffinés");
			helper.assertValueEqual(count(machine, Items.RAW_COPPER), 0, "cuivre brut restant");
		});
	}

	/** Changer d'objet dans l'entrée de raffinage remet l'avancement à zéro (raffinerie de 2×4×2, batterie contre son flanc est). */
	@GameTest(maxTicks = 200)
	public void refiningProgressResetsWhenInputChanges(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 2, 1);
		BlockPos battery = new BlockPos(3, 1, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
		machine.setItem(0, new ItemStack(ModItems.raw(OreType.NICKEL), 4));

		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(machine.refiningProgress() > 0.3F, "le raffinage n'avance pas"))
			.thenExecute(() -> machine.setItem(0, new ItemStack(ModItems.raw(OreType.COBALT), 4)))
			.thenIdle(1)
			.thenExecute(() -> helper.assertTrue(machine.refiningProgress() < 0.1F,
				"avancement du nickel reporté sur le cobalt : " + machine.refiningProgress()))
			.thenSucceed();
	}

	/** Un panneau solaire à midi, en plein ciel, charge la batterie voisine. */
	@GameTest(skyAccess = true, maxTicks = 100)
	public void batteryChargesInSunlight(GameTestHelper helper) {
		helper.setTime(6000);
		BlockPos panel = new BlockPos(1, 1, 1);
		BlockPos battery = new BlockPos(2, 1, 1);
		helper.setBlock(panel, ModBlocks.SOLAR_PANEL);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.succeedWhen(() -> {
			double stored = helper.getBlockEntity(battery, BatteryBlockEntity.class).stored();
			helper.assertTrue(stored > 0, "batterie toujours vide : " + stored);
		});
	}

	/** Recette « fer ×2 + c:ingots ×2 » : deux lingots de fer ne suffisent pas aux deux ingrédients. */
	@GameTest
	public void overlappingIngredientsNeedDistinctItems(GameTestHelper helper) {
		HolderSet<Item> ingots = helper.getLevel().registryAccess().lookupOrThrow(Registries.ITEM).getOrThrow(ConventionalItemTags.INGOTS);
		List<AssemblingRecipe.CountedIngredient> ingredients = List.of(
			new AssemblingRecipe.CountedIngredient(Ingredient.of(Items.IRON_INGOT), 2),
			new AssemblingRecipe.CountedIngredient(Ingredient.of(ingots), 2));
		SimpleContainer inputs = new SimpleContainer(4);
		inputs.setItem(0, new ItemStack(Items.IRON_INGOT, 2));

		helper.assertFalse(IngredientAllocation.of(inputs, 0, 4, ingredients).complete(), "deux lingots comptés pour deux ingrédients");
		helper.assertFalse(IngredientAllocation.consume(inputs, 0, 4, ingredients), "consommation malgré un ingrédient manquant");
		helper.assertValueEqual(inputs.getItem(0).getCount(), 2, "lingots retirés par une consommation refusée");

		inputs.setItem(1, new ItemStack(Items.COPPER_INGOT, 2));
		helper.assertTrue(IngredientAllocation.consume(inputs, 0, 4, ingredients), "recette complète refusée");
		helper.assertTrue(inputs.isEmpty(), "ingrédients restants après consommation");
		helper.succeed();
	}

	/**
	 * Les entrées de l'assembleur qui ne servent pas à la tête de file repartent vers le cargo (toutes
	 * si la file est vide), sans perte : sans place dans le cargo, elles restent.
	 */
	@GameTest(maxTicks = 120)
	public void assemblerReturnsUnusedInputsToCargo(GameTestHelper helper) {
		BlockPos assemblerPos = new BlockPos(1, 1, 1);
		BlockPos cargoPos = new BlockPos(3, 1, 1);
		helper.setBlock(assemblerPos, ModBlocks.ASSEMBLER);
		helper.setBlock(new BlockPos(2, 1, 1), ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER);
		MachineBlockEntity assembler = helper.getBlockEntity(assemblerPos, MachineBlockEntity.class);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(cargoPos, CargoContainerBlockEntity.class);
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			cargo.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		Item nickel = ModItems.refined(OreType.NICKEL);
		Item cobalt = ModItems.refined(OreType.COBALT);
		assembler.setItem(0, new ItemStack(nickel, 5));

		helper.startSequence()
			.thenIdle(BlockDefinitions.CONVEYOR_INTERVAL * 2 + 2)
			.thenExecute(() -> {
				helper.assertValueEqual(count(assembler, nickel), 5, "entrées perdues alors que le cargo est plein");
				cargo.setItem(0, ItemStack.EMPTY);
				cargo.setItem(1, new ItemStack(Items.IRON_INGOT, 3));
			})
			.thenWaitUntil(() -> {
				helper.assertValueEqual(count(assembler, nickel), 0, "file vide : nickel resté dans l'assembleur");
				helper.assertValueEqual(count(cargo, nickel), 5, "nickel rendu au cargo");
			})
			.thenExecute(() -> {
				// Tête de file : plaque d'acier (fer ×3). Le cobalt ne lui sert pas, le fer est tiré du cargo.
				cargo.setItem(0, ItemStack.EMPTY);
				assembler.setItem(1, new ItemStack(cobalt, 2));
				int index = new MachineRecipes.AssemblyIndex(false).indexOf(helper.getLevel(), recipeKey("assembling/steel_plate"));
				helper.assertTrue(assembler.enqueue(index, 1), "plaque d'acier refusée dans la file");
			})
			.thenWaitUntil(() -> {
				helper.assertValueEqual(count(assembler, cobalt), 0, "cobalt resté dans les entrées");
				helper.assertValueEqual(count(cargo, cobalt), 2, "cobalt rendu au cargo");
				helper.assertValueEqual(count(assembler, Items.IRON_INGOT), 3, "fer tiré du cargo pour la tête de file");
			})
			.thenSucceed();
	}

	/** Kit de survie : minerai dans l'entrée de raffinage, ingrédients dans 1–6, rien dans les sorties. */
	@GameTest
	public void machineSlotsAcceptOnlyUsefulItems(GameTestHelper helper) {
		BlockPos kitPos = new BlockPos(1, 1, 1);
		helper.setBlock(kitPos, ModBlocks.SURVIVAL_KIT);
		MachineBlockEntity kit = helper.getBlockEntity(kitPos, MachineBlockEntity.class);
		MachineLayout layout = kit.kind().layout();
		ItemStack dirt = new ItemStack(Items.DIRT);
		ItemStack iron = new ItemStack(Items.IRON_INGOT);
		ItemStack raw = new ItemStack(ModItems.raw(OreType.NICKEL));

		helper.assertTrue(kit.canPlaceItem(layout.refineInput(), raw), "minerai refusé dans l'entrée de raffinage");
		helper.assertFalse(kit.canPlaceItem(layout.refineInput(), dirt), "terre acceptée dans l'entrée de raffinage");
		for (int slot = layout.assemblyInFrom(); slot < layout.assemblyInTo(); slot++) {
			helper.assertTrue(kit.canPlaceItem(slot, iron), "lingot de fer refusé dans l'emplacement " + slot);
			helper.assertFalse(kit.canPlaceItem(slot, dirt), "terre acceptée dans l'emplacement " + slot);
		}
		for (int slot = layout.outputFrom(); slot < layout.outputTo(); slot++) {
			helper.assertFalse(kit.canPlaceItem(slot, iron), "dépôt accepté dans la sortie " + slot);
		}
		helper.succeed();
	}

	/** Nos blocs de grille ne se laissent pas pousser par un piston. */
	@GameTest
	public void gridBlocksResistPistons(GameTestHelper helper) {
		List<Block> blocks = new ArrayList<>(ModBlocks.FUNCTIONAL);
		blocks.addAll(ModBlocks.LIFE_SUPPORT);
		blocks.addAll(List.of(ModBlocks.LIGHT_ARMOR_BLOCK, ModBlocks.HEAVY_ARMOR_BLOCK, ModBlocks.LIGHT_ARMOR_SLOPE, ModBlocks.WINDOW_BLOCK));
		for (Block block : blocks) {
			helper.assertTrue(block.defaultBlockState().getPistonPushReaction() == PushReaction.BLOCK, block + " peut être poussé");
		}
		helper.succeed();
	}

	/** Sauvegarde puis rechargement : inventaire, file d'attente et charge identiques. */
	@GameTest
	public void machineAndBatteryStatePersists(GameTestHelper helper) {
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		BlockPos assemblerPos = new BlockPos(1, 1, 1);
		BlockPos batteryPos = new BlockPos(3, 1, 1);
		helper.setBlock(assemblerPos, ModBlocks.ASSEMBLER);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		MachineBlockEntity assembler = helper.getBlockEntity(assemblerPos, MachineBlockEntity.class);
		helper.assertTrue(assembler.enqueue(0, 5) && assembler.enqueue(1, 2), "ajout à la file refusé");
		assembler.setItem(4, new ItemStack(ModItems.refined(OreType.NICKEL), 7));
		double charge = 0.42 * BlockDefinitions.BATTERY.capacityMWh();
		helper.getBlockEntity(batteryPos, BatteryBlockEntity.class).setStored(charge);

		BlockEntity assemblerCopy = reload(helper.getBlockEntity(assemblerPos, MachineBlockEntity.class), registries);
		BlockEntity batteryCopy = reload(helper.getBlockEntity(batteryPos, BatteryBlockEntity.class), registries);
		helper.assertTrue(assemblerCopy instanceof MachineBlockEntity, "assembleur non rechargé");
		MachineBlockEntity reloaded = (MachineBlockEntity) assemblerCopy;
		helper.assertValueEqual(reloaded.queueLength(), 2, "entrées de la file");
		helper.assertValueEqual(reloaded.queueCount(0), 5, "quantité de la première entrée");
		helper.assertValueEqual(reloaded.getItem(4).getCount(), 7, "lingots dans l'emplacement 4");
		helper.assertTrue(batteryCopy instanceof BatteryBlockEntity battery && Math.abs(battery.stored() - charge) < 1.0E-12, "charge de la batterie");
		helper.succeed();
	}

	/** Une entrée de file ou une fraction de raffinage illisible est ignorée, le reste est conservé. */
	@GameTest
	public void invalidSavedEntriesAreSkipped(GameTestHelper helper) {
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		BlockPos assemblerPos = new BlockPos(1, 1, 1);
		BlockPos refineryPos = new BlockPos(3, 1, 1);
		helper.setBlock(assemblerPos, ModBlocks.ASSEMBLER);
		helper.setBlock(refineryPos, ModBlocks.REFINERY);
		MachineBlockEntity assembler = helper.getBlockEntity(assemblerPos, MachineBlockEntity.class);
		helper.assertTrue(assembler.enqueue(0, 5) && assembler.enqueue(1, 2), "ajout à la file refusé");

		CompoundTag assemblerTag = assembler.saveWithFullMetadata(registries);
		assemblerTag.getListOrEmpty("queue").getCompoundOrEmpty(0).putInt("count", 0);
		BlockEntity assemblerCopy = BlockEntity.loadStatic(assembler.getBlockPos(), assembler.getBlockState(), assemblerTag, registries);
		helper.assertTrue(assemblerCopy instanceof MachineBlockEntity, "assembleur non rechargé");
		MachineBlockEntity reloaded = (MachineBlockEntity) assemblerCopy;
		helper.assertValueEqual(reloaded.queueLength(), 1, "entrées valides conservées");
		helper.assertValueEqual(reloaded.queueCount(0), 2, "quantité de l'entrée conservée");

		MachineBlockEntity refinery = helper.getBlockEntity(refineryPos, MachineBlockEntity.class);
		CompoundTag refineryTag = refinery.saveWithFullMetadata(registries);
		CompoundTag fractions = new CompoundTag();
		fractions.putDouble(BuiltInRegistries.ITEM.getKey(ModItems.refined(OreType.NICKEL)).toString(), 0.5);
		fractions.putDouble("spacecraft:objet_disparu", 0.3);
		refineryTag.put("refine_fractions", fractions);
		BlockEntity refineryCopy = BlockEntity.loadStatic(refinery.getBlockPos(), refinery.getBlockState(), refineryTag, registries);
		helper.assertTrue(refineryCopy != null, "raffinerie non rechargée");
		CompoundTag saved = refineryCopy.saveWithFullMetadata(registries).getCompoundOrEmpty("refine_fractions");
		helper.assertValueEqual(saved.size(), 1, "fractions conservées");
		helper.succeed();
	}

	private static BlockEntity reload(BlockEntity original, HolderLookup.Provider registries) {
		CompoundTag tag = original.saveWithFullMetadata(registries);
		BlockEntity copy = BlockEntity.loadStatic(original.getBlockPos(), original.getBlockState(), tag, registries);
		if (copy == null) {
			throw new AssertionError("Rechargement impossible : " + tag);
		}
		return copy;
	}

	/**
	 * Casser un cargo par un chemin vanilla ({@code destroyBlock}) répand son contenu une seule fois ; depuis P4 le bloc n'a
	 * plus de table de butin : l'objet du cargo n'est pas lâché (seule la meuleuse le démonte, en rendant ses composants).
	 */
	@GameTest
	public void brokenCargoDropsItsContentOnce(GameTestHelper helper) {
		BlockPos cargo = new BlockPos(1, 1, 1);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(5, new ItemStack(ModItems.STEEL_PLATE, 23));
		helper.getLevel().destroyBlock(helper.absolutePos(cargo), true);
		helper.assertBlockNotPresent(ModBlocks.SMALL_CARGO_CONTAINER, cargo);
		helper.assertItemEntityCountIs(ModItems.STEEL_PLATE, cargo, 2.0, 23);
		helper.assertItemEntityCountIs(ModBlocks.SMALL_CARGO_CONTAINER.asItem(), cargo, 2.0, 0);
		helper.succeed();
	}

	private static void assertMerged(GameTestHelper helper, BlockPos a, BlockPos b, int expectedSize, String step) {
		StaticGrid gridA = gridAt(helper, a);
		helper.assertTrue(gridA != null && gridA == gridAt(helper, b), "grilles distinctes (" + step + ")");
		helper.assertValueEqual(gridA.size(), expectedSize, "taille de la grille (" + step + ")");
		helper.assertValueEqual(gridA.blockEntities().size(), 2, "batteries de la grille (" + step + ")");
	}

	private static void assertSeparate(GameTestHelper helper, BlockPos a, BlockPos b, String step) {
		StaticGrid gridA = gridAt(helper, a);
		StaticGrid gridB = gridAt(helper, b);
		helper.assertTrue(gridA != null && gridB != null && gridA != gridB, "grilles non séparées (" + step + ")");
		helper.assertValueEqual(gridA.size(), 1, "taille de la grille de gauche (" + step + ")");
	}

	private static @Nullable StaticGrid gridAt(GameTestHelper helper, BlockPos relative) {
		return StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(relative));
	}

	/** Écrit un bloc directement dans la section du chunk, sans aucune notification (comme la génération du monde). */
	private static void writeSilently(GameTestHelper helper, BlockPos relative, BlockState state) {
		BlockPos pos = helper.absolutePos(relative);
		LevelChunk chunk = helper.getLevel().getChunkAt(pos);
		chunk.getSection(chunk.getSectionIndex(pos.getY())).setBlockState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15, state);
	}

	private static ResourceKey<Recipe<?>> recipeKey(String path) {
		return ResourceKey.create(Registries.RECIPE, SpaceCraft.id(path));
	}

	private static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/** Grille isolée que personne ne résout : simule une machine sortie de tout réseau électrique. */
	private static final class UnresolvedGrid implements BlockGrid {
		private final PowerNetwork power = new PowerNetwork();

		@Override
		public long id() {
			return -1;
		}

		@Override
		public int size() {
			return 1;
		}

		@Override
		public boolean contains(BlockPos gridPos) {
			return false;
		}

		@Override
		public Collection<SEBlockEntity> blockEntities() {
			return List.of();
		}

		@Override
		public PowerNetwork power() {
			return power;
		}

		@Override
		public @Nullable ConveyorNetwork conveyorNetwork(BlockPos gridPos) {
			return null;
		}
	}
}
