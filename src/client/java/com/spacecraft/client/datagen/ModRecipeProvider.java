package com.spacecraft.client.datagen;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.RefiningRecipe;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricRecipeProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.recipes.RecipeCategory;
import net.minecraft.data.recipes.RecipeOutput;
import net.minecraft.data.recipes.RecipeProvider;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.ItemLike;

/**
 * Recettes : raffinage et assemblage (types du mod), plus l'établi pour démarrer. Gameplay façon
 * Space Engineers : les minerais du mod ne passent plus au four, ils se raffinent ; le four vanilla
 * reste inchangé pour le fer et l'or. Un bloc de minerai brut vaut ses neuf minerais bruts : neuf produits, en neuf fois plus de temps.
 *
 * <p>Construction (P4) : les blocs ne se fabriquent plus à l'établi, ils se construisent (squelette posé à l'outil de
 * construction, puis soudure avec les composants de leur liste, {@code ConstructionDefinitions}). Seuls les trois blocs de
 * départ (kit de survie, panneau solaire et batterie de base) gardent leur recette d'établi en objets vanilla, et leur
 * liste de construction est exactement cette recette : fabriquer puis meuler rend les ingrédients. Un administrateur qui
 * ajoute une recette de bloc par datapack doit l'aligner sur la liste du bloc (sinon : conversion de valeur).
 */
public class ModRecipeProvider extends FabricRecipeProvider {
	/** Minerais bruts dans un bloc de minerai brut. */
	private static final int RAW_PER_BLOCK = 9;

	public ModRecipeProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries) {
		super(output, registries);
	}

	@Override
	protected RecipeProvider createRecipeProvider(HolderLookup.Provider registries, RecipeOutput output) {
		return new RecipeProvider(registries, output) {
			@Override
			public void buildRecipes() {
				refiningRecipes();
				assemblingRecipes();
				starterRecipes();
				toolRecipes();
				rawBlockRecipes();
			}

			// --- Raffinage : rendement par objet et durée (ticks à vitesse 1) -------------------

			private void refiningRecipes() {
				for (OreType ore : OreType.values()) {
					int time = switch (ore.rarity()) {
						case COMMON -> 40;
						case MEDIUM -> 50;
						case RARE -> 60;
					};
					oreRefining(ore.material(), Ingredient.of(ModItems.raw(ore), ModBlocks.ore(ore), ModBlocks.deepslateOre(ore)),
						ModBlocks.rawBlock(ore), ModItems.refined(ore), time);
				}
				oreRefining("iron", Ingredient.of(Items.RAW_IRON, Items.IRON_ORE, Items.DEEPSLATE_IRON_ORE), Items.RAW_IRON_BLOCK, Items.IRON_INGOT, 40);
				oreRefining("gold", Ingredient.of(Items.RAW_GOLD, Items.GOLD_ORE, Items.DEEPSLATE_GOLD_ORE), Items.RAW_GOLD_BLOCK, Items.GOLD_INGOT, 50);
				oreRefining("copper", Ingredient.of(Items.RAW_COPPER, Items.COPPER_ORE, Items.DEEPSLATE_COPPER_ORE), Items.RAW_COPPER_BLOCK,
					Items.COPPER_INGOT, 40);
				// La roche ne donne que du gravier, à moitié : on cumule les fractions d'un bloc à l'autre.
				refining("gravel", Ingredient.of(Items.STONE, Items.COBBLESTONE, Items.DEEPSLATE, Items.COBBLED_DEEPSLATE),
					ModItems.REFINED_GRAVEL, 0.5F, 20);
			}

			/**
			 * Un minerai (brut ou en bloc de minerai) donne un produit en {@code time} ticks ; son bloc de minerai brut en donne
			 * {@value #RAW_PER_BLOCK}, en {@value #RAW_PER_BLOCK} fois plus de temps : même débit, ni gain ni perte à empaqueter.
			 */
			private void oreRefining(String material, Ingredient ore, ItemLike rawBlock, ItemLike result, int time) {
				refining(material, ore, result, 1.0F, time);
				refining("raw_" + material + "_block", Ingredient.of(rawBlock), result, RAW_PER_BLOCK, RAW_PER_BLOCK * time);
			}

			private void refining(String name, Ingredient input, ItemLike result, float yield, int time) {
				output.accept(key("refining/" + name), new RefiningRecipe(input, new ItemStackTemplate(result.asItem()), yield, time), null);
			}

			// --- Assemblage : ingrédients (lingots), durée, composant de base ou non ----------------

			private void assemblingRecipes() {
				Item iron = Items.IRON_INGOT;
				Item gold = Items.GOLD_INGOT;
				Item nickel = ModItems.refined(OreType.NICKEL);
				Item cobalt = ModItems.refined(OreType.COBALT);
				Item silver = ModItems.refined(OreType.SILVER);
				Item platinum = ModItems.refined(OreType.PLATINUM);
				Item silicon = ModItems.refined(OreType.SILICON);
				Item gravel = ModItems.REFINED_GRAVEL;

				// Composants de base (aussi au kit de survie).
				assembling(ModItems.STEEL_PLATE, 40, true, of(iron, 3));
				assembling(ModItems.INTERIOR_PLATE, 20, true, of(iron, 1));
				assembling(ModItems.CONSTRUCTION_COMPONENT, 30, true, of(iron, 2));
				assembling(ModItems.METAL_GRID, 60, true, of(iron, 2), of(nickel, 1), of(cobalt, 1));
				assembling(ModItems.GIRDER, 30, true, of(iron, 2));
				assembling(ModItems.SMALL_STEEL_TUBE, 20, true, of(iron, 1));
				assembling(ModItems.LARGE_STEEL_TUBE, 40, true, of(iron, 3));
				assembling(ModItems.MOTOR, 60, true, of(iron, 2), of(nickel, 1));
				assembling(ModItems.COMPUTER, 40, true, of(iron, 1), of(silicon, 1));
				assembling(ModItems.DISPLAY, 40, true, of(iron, 1), of(silicon, 1));
				assembling(ModItems.BULLETPROOF_GLASS, 60, true, of(silicon, 3));
				// Composants avancés (assembleur uniquement).
				assembling(ModItems.POWER_CELL, 60, false, of(iron, 2), of(nickel, 1), of(silicon, 1));
				assembling(ModItems.SOLAR_CELL, 60, false, of(nickel, 1), of(silicon, 2));
				assembling(ModItems.REACTOR_COMPONENT, 100, false, of(iron, 3), of(gravel, 2), of(silver, 1));
				assembling(ModItems.THRUSTER_COMPONENT, 100, false, of(iron, 3), of(cobalt, 1), of(gold, 1), of(platinum, 1));
				assembling(ModItems.GRAVITY_COMPONENT, 120, false, of(silver, 1), of(gold, 2), of(cobalt, 2), of(iron, 2));
				assembling(ModItems.MEDICAL_COMPONENT, 100, false, of(iron, 2), of(nickel, 1), of(silver, 1));
				assembling(ModItems.RADIO_COMPONENT, 60, false, of(iron, 1), of(silicon, 1));
				assembling(ModItems.DETECTOR_COMPONENT, 60, false, of(iron, 1), of(nickel, 1));
				assembling(ModItems.SUPERCONDUCTOR, 80, false, of(iron, 2), of(gold, 1));

				// Outils de construction (P4), inspirés de SE : de base, donc aussi au kit de survie.
				assembling(ModItems.WELDER, 60, true, of(iron, 5), of(nickel, 1), of(gravel, 1));
				assembling(ModItems.GRINDER, 60, true, of(iron, 3), of(nickel, 1), of(gravel, 2), of(silicon, 1));
				assembling(ModItems.HAND_DRILL, 80, true, of(iron, 6), of(nickel, 2), of(gravel, 2), of(silicon, 1));
				assembling(ModItems.CONSTRUCTION_TOOL, 40, true, of(iron, 2), of(silicon, 1));
				assembling(ModItems.PAINT_GUN, 60, true, of(iron, 3), of(nickel, 1), of(silicon, 1), of(Items.DYE.pick(DyeColor.RED), 1),
					of(Items.DYE.pick(DyeColor.YELLOW), 1), of(Items.DYE.pick(DyeColor.BLUE), 1));
				// Bouteilles de gaz (P5), vides à la fabrication.
				assembling(ModItems.OXYGEN_BOTTLE, 60, false, of(iron, 3), of(nickel, 1), of(silicon, 1));
				assembling(ModItems.HYDROGEN_BOTTLE, 60, false, of(iron, 3), of(nickel, 1), of(cobalt, 1));
				// Munitions (P9, lot 4) : assembleur seulement ; la poudre de magnésium sert enfin (BACKLOG 19).
				Item magnesium = ModItems.refined(OreType.MAGNESIUM);
				assembling(ModItems.GATLING_AMMO, 60, false, of(iron, 4), of(nickel, 1), of(magnesium, 2));
				assembling(ModItems.MISSILE, 120, false, of(iron, 6), of(nickel, 2), of(silicon, 1), of(magnesium, 4), of(platinum, 1));
			}

			private void assembling(Item result, int time, boolean basic, AssemblingRecipe.CountedIngredient... ingredients) {
				output.accept(key("assembling/" + getItemName(result)),
					new AssemblingRecipe(List.of(ingredients), new ItemStackTemplate(result), time, basic), null);
			}

			private static AssemblingRecipe.CountedIngredient of(ItemLike item, int count) {
				return new AssemblingRecipe.CountedIngredient(Ingredient.of(item), count);
			}

			// --- Établi : démarrage avec des objets vanilla (listes de construction identiques, P4) --------

			private void starterRecipes() {
				shaped(RecipeCategory.MISC, ModBlocks.SURVIVAL_KIT)
					.define('I', Items.IRON_INGOT).define('F', Items.FURNACE).define('R', Items.REDSTONE).define('C', Items.CRAFTING_TABLE)
					.pattern("IFI").pattern("RCR").pattern("III")
					.unlockedBy(getHasName(Items.IRON_INGOT), has(Items.IRON_INGOT))
					.save(output);
				shaped(RecipeCategory.MISC, ModBlocks.SOLAR_PANEL)
					.define('G', Items.GLASS).define('D', Items.DAYLIGHT_DETECTOR).define('I', Items.IRON_INGOT)
					.pattern("GGG").pattern("IDI").pattern("III")
					.unlockedBy(getHasName(Items.DAYLIGHT_DETECTOR), has(Items.DAYLIGHT_DETECTOR))
					.save(output);
				shaped(RecipeCategory.MISC, ModBlocks.BATTERY)
					.define('I', Items.IRON_INGOT).define('R', Items.REDSTONE).define('C', Items.COPPER_INGOT)
					.pattern("IRI").pattern("CRC").pattern("IRI")
					.unlockedBy(getHasName(Items.REDSTONE), has(Items.REDSTONE))
					.save(output);
			}

			// --- Établi : outil d'assemblage des vaisseaux ---------------------------------------------

			/**
			 * Convertisseur de grille : composants de base du kit de survie, abordable dès le premier silicium. Les blocs, eux,
			 * ne se fabriquent plus (P4) : ils se construisent à l'outil de construction et à la soudeuse.
			 */
			private void toolRecipes() {
				shaped(RecipeCategory.TOOLS, ModItems.GRID_CONVERTER)
					.define('D', ModItems.DISPLAY).define('C', ModItems.CONSTRUCTION_COMPONENT).define('T', ModItems.COMPUTER)
					.define('P', ModItems.STEEL_PLATE)
					.pattern(" D ").pattern("CTC").pattern(" P ")
					.unlockedBy(getHasName(ModItems.COMPUTER), has(ModItems.COMPUTER))
					.save(output);
				// Plan vierge (P9, lot 5, §9.3) : papier et ordinateur.
				shapeless(RecipeCategory.TOOLS, ModItems.BLUEPRINT)
					.requires(Items.PAPER, 3).requires(ModItems.COMPUTER)
					.unlockedBy(getHasName(ModItems.COMPUTER), has(ModItems.COMPUTER))
					.save(output);
			}

			// --- Établi : blocs de minerai brut ---------------------------------------------------------

			/** 9 minerais bruts ↔ 1 bloc, par la méthode de vanilla pour le fer brut (mêmes noms, catégories et déblocages). */
			private void rawBlockRecipes() {
				for (OreType ore : OreType.values()) {
					nineBlockStorageRecipes(RecipeCategory.MISC, ModItems.raw(ore), RecipeCategory.BUILDING_BLOCKS, ModBlocks.rawBlock(ore));
				}
			}

			private ResourceKey<Recipe<?>> key(String path) {
				return ResourceKey.create(Registries.RECIPE, SpaceCraft.id(path));
			}
		};
	}

	@Override
	public String getName() {
		return "SpaceCraft Recipes";
	}
}
