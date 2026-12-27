package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Construction façon SE dans le monde (P4_DESIGN §13, étapes 2 à 5 et 7) : propriété et défauts, casse à la main,
 * squelette posé à l'outil (un seul composant), soudure jusqu'au bout puis meulage au bilan nul, composant manquant,
 * refus de pose, orientation imposée, recettes de départ = listes, purge des entrées, sauvegarde dans le chunk,
 * explosions sans duplication, et fonctionnalité sous le seuil critique (raffinerie, batterie, cargo, tube).
 */
public class ConstructionGameTests {
	/**
	 * Tous les blocs constructibles : palier par défaut complet, définition, aucune table de butin, incassables à la main.
	 * Les blocs de P4, de survie (P5, P7) et les portes ont une liste déclarée (pas de définition de repli).
	 */
	@GameTest
	public void constructibleBlocksAreDeclaredCompleteAndLootless(GameTestHelper helper) {
		List<Block> blocks = ModBlocks.constructible();
		List<Block> p4 = new ArrayList<>(ModBlocks.ARMOR);
		p4.addAll(ModBlocks.FUNCTIONAL);
		p4.addAll(ModBlocks.SHIP_PARTS);
		p4.addAll(ModBlocks.LIFE_SUPPORT);
		p4.addAll(ModBlocks.DOORS);
		helper.assertTrue(blocks.containsAll(p4), "blocs déclarés non constructibles : " + p4);
		for (Block block : blocks) {
			BlockState state = block.defaultBlockState();
			helper.assertValueEqual(BuildStage.of(state), BuildStage.COMPLETE, block + " : palier par défaut");
			helper.assertTrue(block.getLootTable().isEmpty(), block + " a une table de butin");
			helper.assertTrue(ConstructionDefinitions.get(block) != null, block + " sans définition");
		}
		for (Block block : p4) {
			ConstructionDefinition def = ConstructionDefinitions.get(block);
			helper.assertTrue(ConstructionDefinitions.isDeclared(block), block + " sans liste déclarée");
			if (!(block instanceof EntityBlock)) {
				helper.assertValueEqual(def.criticalUnit(), def.unitCount() - 1, block + " : sans block entity, critique = dernière unité");
			}
		}
		helper.succeed();
	}

	/** Un joueur en survie ne casse rien à la main (début puis fin de casse 200 ticks plus tard) ; le créatif casse. */
	@GameTest(maxTicks = 260)
	public void survivalHandCannotBreakButCreativeCan(GameTestHelper helper) {
		BlockPos armor = new BlockPos(1, 1, 1);
		BlockPos refinery = new BlockPos(3, 1, 1);
		helper.setBlock(armor, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		ServerLevel level = helper.getLevel();
		ServerPlayer survivor = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 1, 3));
		BlockPos target = helper.absolutePos(armor);
		helper.assertValueEqual(level.getBlockState(target).getDestroyProgress(survivor, level, target), 0.0F, "progression de casse à la main");
		survivor.gameMode.handleBlockBreakAction(target, ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, Direction.UP, level.getMaxY(), 1);
		helper.runAfterDelay(200, () -> {
			try {
				survivor.gameMode.handleBlockBreakAction(target, ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, Direction.UP,
					level.getMaxY(), 2);
				helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, armor);
				ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 1, 3));
				try {
					creative.gameMode.handleBlockBreakAction(helper.absolutePos(refinery), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
						Direction.UP, level.getMaxY(), 3);
					helper.assertBlockNotPresent(ModBlocks.REFINERY, refinery);
					helper.assertItemEntityCountIs(ModBlocks.REFINERY.asItem(), refinery, 3.0, 0);
				} finally {
					ConstructionTests.remove(helper, creative);
				}
			} finally {
				ConstructionTests.remove(helper, survivor);
			}
			helper.succeed();
		});
	}

	/**
	 * Raffinerie posée à l'outil de construction : squelette pour une plaque d'acier ; soudée jusqu'au bout (paliers
	 * squelette → partiel → complet, plus d'entrée), elle a consommé exactement sa liste ; meulée, elle rend tout.
	 */
	@GameTest
	public void frameWeldAndGrindBalanceExactly(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.REFINERY),
				ConstructionSelectPayload.AUTO), "sélection refusée");
			ConstructionTests.giveList(player, ModBlocks.REFINERY);
			Map<Item, Integer> list = ConstructionTests.listOf(ModBlocks.REFINERY);
			Map<Item, Integer> before = counts(player, list);

			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
			helper.assertBlockPresent(ModBlocks.REFINERY, target);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.FRAME, "palier posé");
			helper.assertValueEqual(ConstructionTests.read(helper, target), new ConstructionState(1, 1.0F), "état du squelette");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), before.get(ModItems.STEEL_PLATE) - 1,
				"plaques après la pose");

			GridContext context = ConstructionTests.context(helper, target);
			BlockPos pos = helper.absolutePos(target);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.REFINERY);
			List<BuildStage> stages = new ArrayList<>();
			for (int tick = 0; tick < 1000 && !BuildStage.isComplete(helper.getBlockState(target)); tick++) {
				ConstructionService.weld(context, pos, source, def.weldPerTick(1.0));
				BuildStage stage = BuildStage.of(helper.getBlockState(target));
				if (stages.isEmpty() || stages.getLast() != stage) {
					stages.add(stage);
				}
			}
			helper.assertValueEqual(stages, List.of(BuildStage.FRAME, BuildStage.PARTIAL, BuildStage.COMPLETE), "paliers successifs");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), pos) == null, "entrée restée sur un bloc complet");
			for (Map.Entry<Item, Integer> entry : list.entrySet()) {
				helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()), before.get(entry.getKey()) - entry.getValue(),
					"consommé : " + entry.getKey());
			}
			ConstructionTests.grind(context, pos, source, player, 10_000);
			helper.assertBlockNotPresent(ModBlocks.REFINERY, target);
			helper.assertValueEqual(counts(player, list), before, "bilan d'inventaire d'un cycle poser-souder-meuler");
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4.0)).isEmpty(), "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** La soudure s'arrête sur le premier composant manquant (unités payées gardées), puis reprend quand il arrive. */
	@GameTest
	public void weldingStopsOnAMissingComponentThenResumes(GameTestHelper helper) {
		BlockPos target = new BlockPos(2, 1, 2);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			ConstructionTests.give(player, ModItems.STEEL_PLATE, 3);
			GridContext context = ConstructionTests.context(helper, target);
			BlockPos pos = helper.absolutePos(target);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, pos, ModBlocks.REFINERY.defaultBlockState(), source, player,
				ItemStack.EMPTY);
			helper.assertTrue(placed.placed(), "squelette refusé");
			ConstructionRules.WeldResult result = ConstructionTests.weld(context, pos, source, 2000);
			helper.assertValueEqual(result.outcome(), ConstructionRules.WeldOutcome.MISSING, "issue");
			helper.assertValueEqual(result.missing(), ModItems.CONSTRUCTION_COMPONENT, "composant manquant");
			helper.assertValueEqual(ConstructionTests.read(helper, target), new ConstructionState(3, 300.0F), "trois plaques montées et soudées");
			ConstructionTests.give(player, ModItems.CONSTRUCTION_COMPONENT, 2);
			ConstructionTests.give(player, ModItems.LARGE_STEEL_TUBE, 2);
			result = ConstructionTests.weld(context, pos, source, 2000);
			helper.assertValueEqual(result.missing(), ModItems.MOTOR, "reprise jusqu'au composant suivant");
			helper.assertValueEqual(ConstructionTests.read(helper, target).mounted(), 7, "unités montées après la reprise");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.CONSTRUCTION_COMPONENT), 0, "composants de construction consommés");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Pose refusée sans le premier composant, ou si une entité occupe la case ; rien n'est consommé. */
	@GameTest
	public void frameRefusedWithoutComponentOrWhenOccupied(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.LIGHT_ARMOR_BLOCK),
				ConstructionSelectPayload.AUTO);
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
			helper.assertBlockNotPresent(ModBlocks.LIGHT_ARMOR_BLOCK, target);

			ConstructionTests.give(player, ModItems.STEEL_PLATE, 1);
			helper.spawn(EntityTypes.ARMOR_STAND, target);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
			helper.assertBlockNotPresent(ModBlocks.LIGHT_ARMOR_BLOCK, target);
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.STEEL_PLATE), 1, "plaque gardée");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Orientation imposée : appliquée à la pose ; une orientation interdite (poste de pilotage vers le haut) ou un bloc non déclaré est ignoré. */
	@GameTest
	public void forcedFacingIsAppliedAndInvalidSelectionsIgnored(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			// Siège de pilotage : quatre faces horizontales imposables (le poste de pilotage, à empreinte, n'a plus de face imposée).
			Identifier seat = BuiltInRegistries.BLOCK.getKey(ModBlocks.PILOT_SEAT);
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, seat, (byte) Direction.EAST.ordinal()), "est refusé");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, seat, (byte) Direction.UP.ordinal()), "haut accepté");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(Blocks.STONE),
				ConstructionSelectPayload.AUTO), "bloc vanilla accepté");
			helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, seat, (byte) 9), "orientation hors bornes acceptée");
			helper.assertValueEqual(ConstructionToolItem.selection(player.getMainHandItem()).facing(), Optional.of(Direction.EAST),
				"sélection inchangée");
			// Première unité de la liste du siège (plaque intérieure) : la pose en prélève une.
			ConstructionTests.give(player, ConstructionDefinitions.get(ModBlocks.PILOT_SEAT).unit(0), 1);
			BlockPos absoluteBase = helper.absolutePos(base);
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
			helper.assertBlockPresent(ModBlocks.PILOT_SEAT, target);
			helper.assertValueEqual(helper.getBlockState(target).getValue(SEBlock.FACING), Direction.EAST,
				"orientation imposée");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Les trois blocs de départ gardent leur recette d'établi, qui égale leur liste (multiensemble) ; aucune autre recette
	 * du mod ne produit de bloc, sauf les blocs de minerai brut (simple stockage, pas constructibles). Une batterie de départ
	 * meulée rend exactement sa recette.
	 */
	@GameTest
	public void starterListsEqualRecipesAndBlockRecipesAreGone(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (Block block : List.of(ModBlocks.SURVIVAL_KIT, ModBlocks.SOLAR_PANEL, ModBlocks.BATTERY)) {
			ResourceKey<Recipe<?>> key = ResourceKey.create(Registries.RECIPE, SpaceCraft.id(BuiltInRegistries.BLOCK.getKey(block).getPath()));
			RecipeHolder<?> holder = level.recipeAccess().byKey(key).orElse(null);
			helper.assertTrue(holder != null && holder.value() instanceof ShapedRecipe, "recette de départ absente : " + key);
			ShapedRecipe recipe = (ShapedRecipe) holder.value();
			helper.assertTrue(recipe.assemble(CraftingInput.EMPTY).is(block.asItem()), "résultat de " + key);
			Map<Item, Integer> ingredients = new HashMap<>();
			for (Optional<Ingredient> ingredient : recipe.getIngredients()) {
				ingredient.ifPresent(value -> ingredients.merge(value.items().findFirst().orElseThrow().value(), 1, Integer::sum));
			}
			helper.assertValueEqual(ingredients, ConstructionTests.listOf(block), "recette et liste de " + block);
			// Le bloc que l'objet pose (successeur à sa vraie taille) : même liste, un objet posé puis meulé rend une recette.
			helper.assertValueEqual(ingredients, ConstructionTests.listOf(BlockSuccessors.current(block)), "recette et liste du bloc posé, " + block);
		}
		Set<Block> craftable = new HashSet<>(List.of(ModBlocks.SURVIVAL_KIT, ModBlocks.SOLAR_PANEL, ModBlocks.BATTERY));
		for (OreType ore : OreType.values()) {
			craftable.add(ModBlocks.rawBlock(ore));
		}
		for (RecipeHolder<?> holder : level.recipeAccess().getRecipes()) {
			if (holder.id().identifier().getNamespace().equals(SpaceCraft.MOD_ID) && holder.value() instanceof ShapedRecipe recipe) {
				ItemStack result = recipe.assemble(CraftingInput.EMPTY);
				Block block = Block.byItem(result.getItem());
				Block legacy = BlockSuccessors.predecessor(block);
				helper.assertTrue(block == Blocks.AIR || craftable.contains(legacy == null ? block : legacy),
					"recette de bloc complet restante : " + holder.id());
			}
		}

		BlockPos battery = new BlockPos(1, 1, 1);
		helper.setBlock(battery, ModBlocks.BATTERY);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			ConstructionTests.grind(ConstructionTests.context(helper, battery), helper.absolutePos(battery), new PlayerComponentSource(player), player,
				10_000);
			helper.assertBlockNotPresent(ModBlocks.BATTERY, battery);
			helper.assertValueEqual(ConstructionTests.count(player, Items.IRON_INGOT), 4, "fer rendu");
			helper.assertValueEqual(ConstructionTests.count(player, Items.REDSTONE), 3, "redstone rendue");
			helper.assertValueEqual(ConstructionTests.count(player, Items.COPPER_INGOT), 2, "cuivre rendu");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Le contenu d'un cargo meulé va dans l'inventaire du meuleur, avec les composants ; rien au sol. */
	@GameTest
	public void cargoContentGoesToTheGrinder(GameTestHelper helper) {
		BlockPos cargo = new BlockPos(1, 1, 1);
		helper.setBlock(cargo, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(cargo, CargoContainerBlockEntity.class).setItem(5, new ItemStack(Items.DIAMOND, 23));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			BlockPos pos = helper.absolutePos(cargo);
			ConstructionTests.grind(ConstructionTests.context(helper, cargo), pos, new PlayerComponentSource(player), player, 10_000);
			helper.assertBlockNotPresent(ModBlocks.SMALL_CARGO_CONTAINER, cargo);
			helper.assertValueEqual(ConstructionTests.count(player, Items.DIAMOND), 23, "contenu du cargo");
			helper.assertValueEqual(counts(player, ConstructionTests.listOf(ModBlocks.SMALL_CARGO_CONTAINER)),
				ConstructionTests.listOf(ModBlocks.SMALL_CARGO_CONTAINER), "composants rendus");
			helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4.0)).isEmpty(), "objets au sol");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Purge (mixin M11) : un changement de palier garde l'entrée ; remplacer le bloc par de l'air ou un autre bloc
	 * l'efface. L'entrée est écrite dans le NBT du chunk (attachement Fabric persistant).
	 */
	@GameTest
	public void blockChangePurgesEntryAndEntryIsSavedWithTheChunk(GameTestHelper helper) {
		BlockPos target = new BlockPos(2, 1, 2);
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(target);
		GridContext context = ConstructionTests.context(helper, target);
		ConstructionService.placeFrame(context, pos, ModBlocks.REFINERY.defaultBlockState(), ComponentSource.CREATIVE, null, ItemStack.EMPTY);
		// Créatif : posé complet ; on impose ensuite un état partiel (commande d'opérateur).
		helper.assertTrue(ConstructionService.set(context, pos, new ConstructionState(6, 400.0F)), "état refusé");
		helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.PARTIAL, "palier");
		helper.setBlock(target, helper.getBlockState(target).setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		helper.assertValueEqual(ChunkConstructionStore.get(level, pos), new ConstructionState(6, 400.0F), "entrée gardée au changement de palier");

		LevelChunk chunk = level.getChunkAt(pos);
		CompoundTag saved = SerializableChunkData.copyOf(level, chunk).write();
		helper.assertTrue(saved.getCompoundOrEmpty("fabric:attachments").contains("spacecraft:construction"),
			"entrée absente du NBT du chunk : " + saved.getCompoundOrEmpty("fabric:attachments"));

		helper.setBlock(target, Blocks.AIR);
		helper.assertTrue(ChunkConstructionStore.get(level, pos) == null, "entrée restée sous de l'air");
		helper.setBlock(target, ModBlocks.REFINERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		ConstructionService.set(context, pos, new ConstructionState(2, 150.0F));
		helper.assertTrue(ChunkConstructionStore.get(level, pos) != null, "entrée non écrite");
		helper.setBlock(target, ModBlocks.ASSEMBLER);
		helper.assertTrue(ChunkConstructionStore.get(level, pos) == null, "entrée restée sur un autre bloc");
		helper.succeed();
	}

	/**
	 * Une explosion (TNT) contre une raffinerie partielle assez entamée pour être détruite (P9 lot 4, W7 : l'explosion retire
	 * 375 points au centre) : aucun objet de raffinerie, seulement une récupération des premières unités de sa liste (au
	 * plus 30 % des unités montées, arrondi au-dessus) ; l'entrée est purgée. La raffinerie fait 2×4×2 cases (fiche 02, case
	 * principale (3,2,3), empreinte x 3–4, y 1–4, z 3–4) : l'explosion touche plusieurs cases, le bloc n'est frappé qu'une fois et
	 * disparaît en entier, avec une seule récupération.
	 */
	@GameTest(maxTicks = 40)
	public void explosionGivesOnlySalvage(GameTestHelper helper) {
		BlockPos target = new BlockPos(3, 2, 3);
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(target);
		helper.setBlock(target, ModBlocks.REFINERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		GridContext context = ConstructionTests.context(helper, target);
		ConstructionService.set(context, pos, new ConstructionState(3, 200.0F));
		Vec3 center = Vec3.atCenterOf(pos);
		level.explode(null, center.x, center.y, center.z, 3.0F, Level.ExplosionInteraction.TNT);
		helper.runAfterDelay(2, () -> {
			helper.assertBlockNotPresent(ModBlocks.REFINERY, target);
			for (BlockPos cell : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
				helper.assertBlockNotPresent(ModBlocks.REFINERY, cell);
			}
			helper.assertTrue(ChunkConstructionStore.get(level, pos) == null, "entrée restée après l'explosion");
			int refineries = 0;
			int plates = 0;
			int others = 0;
			for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(4.0))) {
				if (item.getItem().is(ModBlocks.REFINERY.asItem())) {
					refineries += item.getItem().getCount();
				} else if (item.getItem().is(ModItems.STEEL_PLATE)) {
					plates += item.getItem().getCount();
				} else {
					others += item.getItem().getCount();
				}
			}
			helper.assertValueEqual(refineries, 0, "objets de raffinerie");
			helper.assertTrue(plates <= 3, "récupération supérieure à 30 % des 7 unités : " + plates);
			helper.assertValueEqual(others, 0, "autres objets (seules les premières unités, des plaques)");
			helper.succeed();
		});
	}

	// --- Fonctionnalité (§5) -------------------------------------------------------------------------

	/**
	 * Raffinerie sous le seuil critique : ni demande d'énergie, ni raffinage ; au-dessus, elle travaille (raffinerie de 2×4×2 cases :
	 * case principale (1,2,1), empreinte x 1–2, y 1–4, z 1–2 ; batterie contre son flanc est).
	 */
	@GameTest(maxTicks = 300)
	public void refineryBelowThresholdDoesNotWork(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 2, 1);
		BlockPos battery = new BlockPos(3, 1, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		GridContext context = ConstructionTests.context(helper, refinery);
		BlockPos pos = helper.absolutePos(refinery);
		// Seuil : 591 (ordinateur monté) ; 590,5 est juste dessous.
		ConstructionService.set(context, pos, new ConstructionState(10, 590.5F));
		Item raw = ModItems.raw(OreType.NICKEL);
		Item ingot = ModItems.refined(OreType.NICKEL);
		MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
		machine.setItem(0, new ItemStack(raw, 4));
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				helper.assertTrue(!machine.isFunctional(), "raffinerie fonctionnelle sous le seuil");
				helper.assertValueEqual(machine.demand(), 0.0, "demande d'énergie sous le seuil");
				helper.assertValueEqual(machine.getItem(0).getCount(), 4, "minerai consommé sous le seuil");
				helper.assertValueEqual(count(machine, ingot), 0, "lingots produits sous le seuil");
				ConstructionService.set(context, pos, new ConstructionState(11, 591.0F));
				helper.assertTrue(machine.isFunctional(), "raffinerie non fonctionnelle au seuil (drapeau poussé)");
			})
			.thenWaitUntil(() -> helper.assertTrue(count(machine, ingot) >= 1, "aucun lingot au-dessus du seuil"))
			.thenSucceed();
	}

	/**
	 * Batterie sous le seuil : ni charge ni décharge (une raffinerie à côté reste sans énergie), charge conservée (raffinerie de
	 * 2×4×2 cases, case principale (1,2,1), batterie contre son flanc est).
	 */
	@GameTest(maxTicks = 100)
	public void nonFunctionalBatteryNeitherChargesNorDischarges(GameTestHelper helper) {
		BlockPos refinery = new BlockPos(1, 2, 1);
		BlockPos battery = new BlockPos(3, 1, 1);
		helper.setBlock(refinery, ModBlocks.REFINERY);
		helper.setBlock(battery, ModBlocks.BATTERY.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		BatteryBlockEntity cell = helper.getBlockEntity(battery, BatteryBlockEntity.class);
		double charge = 0.5 * BlockDefinitions.BATTERY.capacityMWh();
		cell.setStored(charge);
		// Seuil : 85 (redstone montée) ; 80 est dessous.
		ConstructionService.set(ConstructionTests.context(helper, battery), helper.absolutePos(battery), new ConstructionState(7, 80.0F));
		MachineBlockEntity machine = helper.getBlockEntity(refinery, MachineBlockEntity.class);
		machine.setItem(0, new ItemStack(ModItems.raw(OreType.NICKEL), 2));
		helper.runAfterDelay(60, () -> {
			helper.assertValueEqual(cell.maxInput(), 0.0, "entrée d'une batterie non fonctionnelle");
			helper.assertValueEqual(cell.maxOutput(), 0.0, "sortie d'une batterie non fonctionnelle");
			helper.assertValueEqual(cell.stored(), charge, "charge conservée");
			helper.assertValueEqual(count(machine, ModItems.refined(OreType.NICKEL)), 0, "raffinage alimenté par une batterie non fonctionnelle");
			helper.succeed();
		});
	}

	/** Un cargo sous le seuil reste un nœud du réseau de convoyeurs mais n'échange rien ; complet, il reçoit. */
	@GameTest(maxTicks = 100)
	public void nonFunctionalCargoIsIgnoredByConveyors(GameTestHelper helper) {
		BlockPos source = new BlockPos(1, 1, 1);
		BlockPos tube = new BlockPos(2, 1, 1);
		BlockPos target = new BlockPos(3, 1, 1);
		helper.setBlock(source, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE);
		helper.setBlock(target, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		GridContext context = ConstructionTests.context(helper, target);
		// Seuil : 151 (ordinateur monté) ; 140 est dessous.
		ConstructionService.set(context, helper.absolutePos(target), new ConstructionState(7, 140.0F));
		CargoContainerBlockEntity cargo = helper.getBlockEntity(target, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.DIAMOND, 5));
		CargoContainerBlockEntity origin = helper.getBlockEntity(source, CargoContainerBlockEntity.class);
		helper.succeedWhen(() -> {
			ConveyorNetwork network = network(helper, source);
			helper.assertTrue(network != null && network == network(helper, target), "cargos non reliés");
			helper.assertTrue(!cargo.isFunctional(), "cargo fonctionnel sous le seuil");
			ItemStack rest = network.push(new ItemStack(Items.IRON_INGOT, 10), origin);
			helper.assertValueEqual(rest.getCount(), 10, "dépôt dans un cargo non fonctionnel");
			SimpleContainer sink = new SimpleContainer(9);
			helper.assertValueEqual(network.pull(stack -> true, 10, origin, sink, 0, 9), 0, "retrait d'un cargo non fonctionnel");
			ConstructionService.weld(context, helper.absolutePos(target), ComponentSource.CREATIVE, 1000.0F);
			helper.assertTrue(cargo.isFunctional(), "cargo soudé non fonctionnel");
			helper.assertValueEqual(network.push(new ItemStack(Items.IRON_INGOT, 10), origin).getCount(), 0, "dépôt refusé une fois complet");
		});
	}

	/** Un tube en squelette coupe le réseau ; soudé à 100 %, il le rétablit (M11 prévient la grille). */
	@GameTest(maxTicks = 120)
	public void frameTubeCutsTheConveyorNetwork(GameTestHelper helper) {
		BlockPos left = new BlockPos(1, 1, 1);
		BlockPos tube = new BlockPos(2, 1, 1);
		BlockPos right = new BlockPos(3, 1, 1);
		helper.setBlock(left, ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(tube, ModBlocks.CONVEYOR_TUBE.defaultBlockState().setValue(BuildStage.PROPERTY, BuildStage.FRAME));
		helper.setBlock(right, ModBlocks.SMALL_CARGO_CONTAINER);
		boolean[] welded = {false};
		helper.startSequence()
			.thenWaitUntil(() -> {
				StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(left));
				helper.assertTrue(grid != null && grid == StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(right)), "même grille");
				helper.assertTrue(network(helper, left) != network(helper, right), "le tube en squelette relie les cargos");
			})
			.thenExecute(() -> {
				ConstructionService.weld(ConstructionTests.context(helper, tube), helper.absolutePos(tube), ComponentSource.CREATIVE, 1000.0F);
				welded[0] = BuildStage.isComplete(helper.getBlockState(tube));
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(welded[0], "tube non complet");
				helper.assertTrue(network(helper, left) != null && network(helper, left) == network(helper, right), "réseau non rétabli");
			})
			.thenSucceed();
	}

	// --- Aides ------------------------------------------------------------------------------------------

	private static Map<Item, Integer> counts(ServerPlayer player, Map<Item, Integer> items) {
		Map<Item, Integer> counts = new HashMap<>();
		for (Item item : items.keySet()) {
			counts.put(item, ConstructionTests.count(player, item));
		}
		return counts;
	}

	private static int count(MachineBlockEntity machine, Item item) {
		int total = 0;
		for (int slot = 0; slot < machine.getContainerSize(); slot++) {
			if (machine.getItem(slot).is(item)) {
				total += machine.getItem(slot).getCount();
			}
		}
		return total;
	}

	private static ConveyorNetwork network(GameTestHelper helper, BlockPos relative) {
		StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(relative));
		return grid == null ? null : grid.conveyorNetwork(helper.absolutePos(relative));
	}
}
