package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModCreativeTabs;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.ModRecipes;
import com.spacecraft.ship.interact.ShipInteractionRules;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBlockTags;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalItemTags;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * Blocs de minerai brut (demande du joueur du 2026-12-22 : « rajouter des blocs de minerais bruts craftables avec 9 minerais
 * bruts ») : recettes dans les deux sens, casse selon l'outil, mêmes règles que les blocs bruts de Minecraft. Leur masse à bord est
 * vérifiée avec les autres ({@link EnergyGameTests#conveyorAndRawOreBlockMasses}), leur forage aussi ({@link DrillBlocksGameTests}).
 */
public class RawOreBlockGameTests {
	/** Résultat de l'établi 3 × 3 pour ces neuf cases ; pile vide sans recette. */
	private static ItemStack craft(ServerLevel level, List<ItemStack> grid) {
		CraftingInput input = CraftingInput.of(3, 3, grid);
		return level.recipeAccess().getRecipeFor(RecipeType.CRAFTING, input, level).map(holder -> holder.value().assemble(input)).orElse(ItemStack.EMPTY);
	}

	/** Neuf cases garnies d'un exemplaire de {@code item}. */
	private static List<ItemStack> nine(Item item) {
		List<ItemStack> grid = new ArrayList<>();
		for (int i = 0; i < 9; i++) {
			grid.add(new ItemStack(item));
		}
		return grid;
	}

	private static void assertStack(GameTestHelper helper, ItemStack stack, Item item, int count, String what) {
		helper.assertTrue(stack.is(item) && stack.getCount() == count, what + " : " + stack + ", attendu " + count + " " + item);
	}

	private static CraftingRecipe recipe(GameTestHelper helper, Identifier id) {
		RecipeHolder<?> holder = helper.getLevel().recipeAccess().byKey(ResourceKey.create(Registries.RECIPE, id)).orElse(null);
		helper.assertTrue(holder != null && holder.value() instanceof CraftingRecipe, "recette d'établi absente : " + id);
		return (CraftingRecipe) holder.value();
	}

	/** La recette {@code path} du mod se range et se débloque comme la recette vanilla {@code vanillaPath}. */
	private static void assertLikeVanilla(GameTestHelper helper, String path, String vanillaPath, String folder) {
		CraftingRecipe ours = recipe(helper, SpaceCraft.id(path));
		CraftingRecipe vanilla = recipe(helper, Identifier.withDefaultNamespace(vanillaPath));
		helper.assertValueEqual(ours.group(), vanilla.group(), path + " : groupe");
		helper.assertValueEqual(ours.category(), vanilla.category(), path + " : catégorie du livre");
		helper.assertValueEqual(ours.showNotification(), vanilla.showNotification(), path + " : notification");
		helper.assertTrue(helper.getLevel().getServer().getAdvancements().get(SpaceCraft.id("recipes/" + folder + "/" + path)) != null,
			path + " : déblocage absent");
	}

	/**
	 * 9 minerais bruts → 1 bloc, 1 bloc → 9 minerais bruts, pour les sept matériaux ; ni 8 minerais, ni un mélange de deux minerais ne
	 * donnent de bloc. Le bloc ne se raffine pas (on le décompose d'abord), le minerai brut toujours.
	 */
	@GameTest
	public void recipesGoBothWays(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		OreType[] ores = OreType.values();
		for (OreType ore : ores) {
			Item raw = ModItems.raw(ore);
			Item block = ModBlocks.rawBlock(ore).asItem();
			assertStack(helper, craft(level, nine(raw)), block, 1, "9 " + raw);

			List<ItemStack> unpack = new ArrayList<>(Collections.nCopies(9, ItemStack.EMPTY));
			unpack.set(4, new ItemStack(block));
			assertStack(helper, craft(level, unpack), raw, 9, "1 " + block);

			List<ItemStack> eight = nine(raw);
			eight.set(8, ItemStack.EMPTY);
			helper.assertTrue(craft(level, eight).isEmpty(), "8 minerais bruts donnent " + craft(level, eight));
			List<ItemStack> mixed = nine(raw);
			mixed.set(4, new ItemStack(ModItems.raw(ores[(ore.ordinal() + 1) % ores.length])));
			helper.assertTrue(craft(level, mixed).isEmpty(), "un mélange de minerais donne " + craft(level, mixed));

			assertLikeVanilla(helper, ore.rawBlockId(), "raw_iron_block", "building_blocks");
			assertLikeVanilla(helper, ore.rawId(), "raw_iron", "misc");

			helper.assertTrue(level.recipeAccess().getRecipeFor(ModRecipes.REFINING, new SingleRecipeInput(new ItemStack(raw)), level).isPresent(),
				"raffinage du minerai brut : " + raw);
			helper.assertTrue(level.recipeAccess().getRecipeFor(ModRecipes.REFINING, new SingleRecipeInput(new ItemStack(block)), level).isEmpty(),
				"le bloc se raffine : " + block);
		}
		helper.succeed();
	}

	/**
	 * Vraie casse d'un joueur en survie : le bloc se rend lui-même à partir de la pioche de son minerai (pierre pour le nickel et le
	 * silicium, comme le fer brut ; fer pour les autres, comme l'or brut), rien en dessous ni à la main, jamais d'expérience.
	 */
	@GameTest
	public void dropsItselfWithTheRightPickaxe(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos target = new BlockPos(4, 2, 4);
		BlockPos pos = helper.absolutePos(target);
		AABB around = new AABB(pos).inflate(1.5);
		// Rang de la première pioche qui suffit, dans tools ; les deux blocs vanilla servent de témoins.
		List<Item> tools = List.of(Items.AIR, Items.WOODEN_PICKAXE, Items.STONE_PICKAXE, Items.IRON_PICKAXE, Items.DIAMOND_PICKAXE);
		Map<Block, Integer> firstTool = new LinkedHashMap<>();
		firstTool.put(Blocks.RAW_IRON_BLOCK, 2);
		firstTool.put(Blocks.RAW_GOLD_BLOCK, 3);
		for (OreType ore : OreType.values()) {
			firstTool.put(ModBlocks.rawBlock(ore), ore.rarity() == OreType.Rarity.COMMON ? 2 : 3);
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
		try {
			for (Map.Entry<Block, Integer> entry : firstTool.entrySet()) {
				Block block = entry.getKey();
				for (int rank = 0; rank < tools.size(); rank++) {
					String what = block + " avec " + tools.get(rank);
					player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(tools.get(rank)));
					helper.setBlock(target, block);
					helper.assertTrue(player.gameMode.destroyBlock(pos), "casse refusée : " + what);
					helper.assertTrue(level.getBlockState(pos).isAir(), "bloc resté en place : " + what);
					int blocks = TopologyTests.droppedItems(helper, around, block.asItem());
					int total = level.getEntitiesOfClass(ItemEntity.class, around).stream().mapToInt(entity -> entity.getItem().getCount()).sum();
					helper.assertValueEqual(blocks, rank >= entry.getValue() ? 1 : 0, "bloc rendu : " + what);
					helper.assertValueEqual(total, blocks, "autre butin : " + what);
					helper.assertValueEqual(OreExperienceGameTests.orbExperience(level, around), 0, "expérience : " + what);
					level.getEntitiesOfClass(ItemEntity.class, around).forEach(ItemEntity::discard);
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Mêmes règles que le bloc de fer brut : dureté, résistance, son, outil exigé, piston, instrument ; hors des grilles et de l'assemblage
	 * des vaisseaux, pas posable à bord ; étiquettes de bloc de stockage, jamais de minerai (rien ne le prend pour un gisement).
	 */
	@GameTest
	public void followsTheRulesOfVanillaRawBlocks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
		BlockState vanilla = Blocks.RAW_IRON_BLOCK.defaultBlockState();
		helper.assertTrue(!GridMembership.isMember(vanilla) && !ShipInteractionRules.isPlaceable(new ItemStack(Items.RAW_IRON_BLOCK)),
			"le bloc de fer brut a changé de règle : revoir celle des blocs du mod");
		for (OreType ore : OreType.values()) {
			Block block = ModBlocks.rawBlock(ore);
			BlockState state = block.defaultBlockState();
			ItemStack stack = new ItemStack(block);
			helper.assertValueEqual(state.getDestroySpeed(level, pos), vanilla.getDestroySpeed(level, pos), block + " : dureté");
			helper.assertValueEqual(block.getExplosionResistance(), Blocks.RAW_IRON_BLOCK.getExplosionResistance(), block + " : résistance");
			helper.assertValueEqual(state.getSoundType(), vanilla.getSoundType(), block + " : son");
			helper.assertValueEqual(state.requiresCorrectToolForDrops(), vanilla.requiresCorrectToolForDrops(), block + " : outil exigé");
			helper.assertValueEqual(state.getPistonPushReaction(), vanilla.getPistonPushReaction(), block + " : piston");
			helper.assertValueEqual(state.instrument(), vanilla.instrument(), block + " : instrument");
			helper.assertTrue(!GridMembership.isMember(state), block + " : membre de grille");
			helper.assertTrue(!ShipInteractionRules.isPlaceable(stack), block + " : posable à bord");

			TagKey<Block> blockTag = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "storage_blocks/" + ore.rawId()));
			TagKey<Item> itemTag = TagKey.create(Registries.ITEM, blockTag.location());
			helper.assertTrue(state.is(blockTag) && state.is(ConventionalBlockTags.STORAGE_BLOCKS), block + " : étiquettes de bloc");
			helper.assertTrue(stack.is(itemTag) && stack.is(ConventionalItemTags.STORAGE_BLOCKS), block + " : étiquettes d'objet");
			helper.assertTrue(state.is(BlockTags.MINEABLE_WITH_PICKAXE), block + " : pioche");
			helper.assertTrue(!state.is(ConventionalBlockTags.ORES) && !stack.is(ConventionalItemTags.ORES) && !state.is(HandDrill.DRILL_OVERRIDES_USE),
				block + " : compté comme un minerai");
		}
		helper.succeed();
	}

	/** Onglet créatif : les sept blocs suivent les sept minerais bruts, dans le même ordre. */
	@GameTest
	public void creativeTabListsThemAfterTheRawOres(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<Item> expected = new ArrayList<>();
		for (OreType ore : OreType.values()) {
			expected.add(ModItems.raw(ore));
		}
		for (OreType ore : OreType.values()) {
			expected.add(ModBlocks.rawBlock(ore).asItem());
		}
		ModCreativeTabs.MAIN.buildContents(new CreativeModeTab.ItemDisplayParameters(level.enabledFeatures(), true, level.registryAccess()));
		List<Item> listed = ModCreativeTabs.MAIN.getDisplayItems().stream().map(ItemStack::getItem).toList();
		int first = listed.indexOf(expected.getFirst());
		helper.assertTrue(first >= 0 && first + expected.size() <= listed.size(), "minerais bruts absents de l'onglet");
		helper.assertValueEqual(listed.subList(first, first + expected.size()), expected, "minerais bruts puis leurs blocs");
		helper.succeed();
	}
}
