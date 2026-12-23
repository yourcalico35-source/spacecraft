package com.spacecraft.content.recipe;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.registry.ModRecipes;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.ExtraCodecs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeBookCategory;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;

/**
 * Raffinage ({@code spacecraft:refining}) : un objet d'entrée donne {@code yield} objets de sortie
 * (fraction possible, cumulée par la machine d'un objet à l'autre), en {@code time} ticks à
 * vitesse 1. La machine applique ensuite sa propre vitesse et son propre rendement.
 *
 * <pre>{"type": "spacecraft:refining", "ingredient": "spacecraft:raw_nickel",
 *  "result": "spacecraft:nickel_ingot", "yield": 1.0, "time": 40}</pre>
 */
public record RefiningRecipe(Ingredient ingredient, ItemStackTemplate result, float yieldPerItem, int time)
	implements Recipe<SingleRecipeInput> {
	public static final MapCodec<RefiningRecipe> MAP_CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Ingredient.CODEC.fieldOf("ingredient").forGetter(RefiningRecipe::ingredient),
		ItemStackTemplate.CODEC.fieldOf("result").forGetter(RefiningRecipe::result),
		Codec.floatRange(0.001F, 64.0F).optionalFieldOf("yield", 1.0F).forGetter(RefiningRecipe::yieldPerItem),
		ExtraCodecs.POSITIVE_INT.fieldOf("time").forGetter(RefiningRecipe::time)
	).apply(instance, RefiningRecipe::new));
	public static final StreamCodec<RegistryFriendlyByteBuf, RefiningRecipe> STREAM_CODEC = StreamCodec.composite(
		Ingredient.CONTENTS_STREAM_CODEC, RefiningRecipe::ingredient,
		ItemStackTemplate.STREAM_CODEC, RefiningRecipe::result,
		ByteBufCodecs.FLOAT, RefiningRecipe::yieldPerItem,
		ByteBufCodecs.VAR_INT, RefiningRecipe::time,
		RefiningRecipe::new
	);
	public static final RecipeSerializer<RefiningRecipe> SERIALIZER = new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

	@Override
	public boolean matches(SingleRecipeInput input, Level level) {
		return ingredient.test(input.item());
	}

	/** Un exemplaire du produit ; la quantité réelle dépend du rendement cumulé. */
	@Override
	public ItemStack assemble(SingleRecipeInput input) {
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
	public RecipeSerializer<RefiningRecipe> getSerializer() {
		return SERIALIZER;
	}

	@Override
	public RecipeType<RefiningRecipe> getType() {
		return ModRecipes.REFINING;
	}

	/** Décrit l'entrée (le gestionnaire ignore sinon la recette pour ses index) ; aucun livre n'affiche nos recettes. */
	@Override
	public PlacementInfo placementInfo() {
		return PlacementInfo.create(ingredient);
	}

	@Override
	public RecipeBookCategory recipeBookCategory() {
		return ModRecipes.MACHINE_BOOK_CATEGORY;
	}
}
