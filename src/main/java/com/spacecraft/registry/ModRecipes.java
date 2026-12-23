package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.RefiningRecipe;
import net.fabricmc.fabric.api.recipe.v1.sync.RecipeSynchronization;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeBookCategory;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

/**
 * Types de recettes des machines. Depuis 1.21.2 le gestionnaire de recettes n'existe que côté
 * serveur : on demande à Fabric (recipe-api, {@link RecipeSynchronization}) de synchroniser nos
 * recettes vers les clients, ce qui remplace un payload maison pour l'écran de l'assembleur.
 */
public final class ModRecipes {
	public static final RecipeType<RefiningRecipe> REFINING = registerType("refining");
	public static final RecipeType<AssemblingRecipe> ASSEMBLING = registerType("assembling");

	public static final RecipeSerializer<RefiningRecipe> REFINING_SERIALIZER =
		Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, SpaceCraft.id("refining"), RefiningRecipe.SERIALIZER);
	public static final RecipeSerializer<AssemblingRecipe> ASSEMBLING_SERIALIZER =
		Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, SpaceCraft.id("assembling"), AssemblingRecipe.SERIALIZER);

	/** Catégorie exigée par l'interface {@link Recipe} ; nos recettes n'apparaissent dans aucun livre. */
	public static final RecipeBookCategory MACHINE_BOOK_CATEGORY =
		Registry.register(BuiltInRegistries.RECIPE_BOOK_CATEGORY, SpaceCraft.id("machines"), new RecipeBookCategory());

	private ModRecipes() {
	}

	public static void initialize() {
		RecipeSynchronization.synchronizeRecipeSerializer(REFINING_SERIALIZER);
		RecipeSynchronization.synchronizeRecipeSerializer(ASSEMBLING_SERIALIZER);
	}

	private static <T extends Recipe<?>> RecipeType<T> registerType(String name) {
		return Registry.register(BuiltInRegistries.RECIPE_TYPE, SpaceCraft.id(name), new RecipeType<T>() {
			@Override
			public String toString() {
				return SpaceCraft.MOD_ID + ":" + name;
			}
		});
	}
}
