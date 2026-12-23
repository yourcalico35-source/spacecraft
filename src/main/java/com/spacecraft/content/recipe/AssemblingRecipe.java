package com.spacecraft.content.recipe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.registry.ModRecipes;
import java.util.Comparator;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeAccess;
import net.minecraft.world.item.crafting.RecipeBookCategory;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;

/**
 * Assemblage ({@code spacecraft:assembling}) : plusieurs ingrédients comptés donnent un composant
 * en {@code time} ticks à vitesse 1. {@code basic} indique les composants que le kit de survie
 * sait aussi fabriquer.
 *
 * <pre>{"type": "spacecraft:assembling", "ingredients": [{"ingredient": "minecraft:iron_ingot", "count": 3}],
 *  "result": "spacecraft:steel_plate", "time": 40, "basic": true}</pre>
 */
public record AssemblingRecipe(List<CountedIngredient> ingredients, ItemStackTemplate result, int time, boolean basic)
	implements Recipe<AssemblingRecipe.Input> {
	public static final MapCodec<AssemblingRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		ExtraCodecs.nonEmptyList(CountedIngredient.CODEC.listOf()).fieldOf("ingredients").forGetter(AssemblingRecipe::ingredients),
		ItemStackTemplate.CODEC.fieldOf("result").forGetter(AssemblingRecipe::result),
		ExtraCodecs.POSITIVE_INT.fieldOf("time").forGetter(AssemblingRecipe::time),
		Codec.BOOL.optionalFieldOf("basic", false).forGetter(AssemblingRecipe::basic)
	).apply(instance, AssemblingRecipe::new));
	public static final StreamCodec<RegistryFriendlyByteBuf, AssemblingRecipe> STREAM_CODEC = StreamCodec.composite(
		CountedIngredient.STREAM_CODEC.apply(ByteBufCodecs.list()), AssemblingRecipe::ingredients,
		ItemStackTemplate.STREAM_CODEC, AssemblingRecipe::result,
		ByteBufCodecs.VAR_INT, AssemblingRecipe::time,
		ByteBufCodecs.BOOL, AssemblingRecipe::basic,
		AssemblingRecipe::new
	);
	public static final RecipeSerializer<AssemblingRecipe> SERIALIZER = new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	public AssemblingRecipe {
		ingredients = List.copyOf(ingredients);
	}

	/**
	 * Recettes d'assemblage triées par identifiant. Même ordre côté serveur (gestionnaire de
	 * recettes) et côté client (recettes synchronisées par Fabric) : les menus échangent des indices.
	 */
	public static List<RecipeHolder<AssemblingRecipe>> sorted(RecipeAccess recipes, boolean basicOnly) {
		return recipes.getSynchronizedRecipes().getAllOfType(ModRecipes.ASSEMBLING).stream()
			.filter(holder -> !basicOnly || holder.value().basic())
			.sorted(Comparator.comparing(holder -> holder.id().identifier().toString()))
			.toList();
	}

	@Override
	public boolean matches(Input input, Level level) {
		for (CountedIngredient ingredient : ingredients) {
			int found = 0;
			for (ItemStack stack : input.items()) {
				if (ingredient.ingredient().test(stack)) {
					found += stack.getCount();
				}
			}
			if (found < ingredient.count()) {
				return false;
			}
		}
		return true;
	}

	@Override
	public ItemStack assemble(Input input) {
		return result.create();
	}

	@Override
	public boolean showNotification() {
		return false;
	}

	@Override
	public String group() {
		return "";
	}

	@Override
	public RecipeSerializer<AssemblingRecipe> getSerializer() {
		return SERIALIZER;
	}

	@Override
	public RecipeType<AssemblingRecipe> getType() {
		return ModRecipes.ASSEMBLING;
	}

	/** Décrit les entrées (le gestionnaire ignore sinon la recette pour ses index) ; aucun livre n'affiche nos recettes. */
	@Override
	public PlacementInfo placementInfo() {
		return PlacementInfo.create(ingredients.stream().map(CountedIngredient::ingredient).toList());
	}

	@Override
	public RecipeBookCategory recipeBookCategory() {
		return ModRecipes.MACHINE_BOOK_CATEGORY;
	}

	/** Contenu des emplacements d'entrée d'une machine. */
	public record Input(List<ItemStack> items) implements RecipeInput {
		@Override
		public ItemStack getItem(int index) {
			return items.get(index);
		}

		@Override
		public int size() {
			return items.size();
		}
	}

	/** Ingrédient avec quantité. */
	public record CountedIngredient(Ingredient ingredient, int count) {
		public static final Codec<CountedIngredient> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Ingredient.CODEC.fieldOf("ingredient").forGetter(CountedIngredient::ingredient),
			ExtraCodecs.POSITIVE_INT.optionalFieldOf("count", 1).forGetter(CountedIngredient::count)
		).apply(instance, CountedIngredient::new));
		public static final StreamCodec<RegistryFriendlyByteBuf, CountedIngredient> STREAM_CODEC = StreamCodec.composite(
			Ingredient.CONTENTS_STREAM_CODEC, CountedIngredient::ingredient,
			ByteBufCodecs.VAR_INT, CountedIngredient::count,
			CountedIngredient::new
		);
	}
}
