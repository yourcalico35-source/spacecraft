package com.spacecraft.content.recipe;

import com.spacecraft.registry.ModRecipes;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.recipe.v1.sync.SynchronizedRecipes;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Accès aux recettes des machines, identique côté serveur et côté client : on lit les recettes
 * « synchronisées » de Fabric (toutes les recettes sur le serveur, celles de nos sérialiseurs sur
 * le client). Les menus peuvent ainsi valider un emplacement de la même façon des deux côtés.
 */
public final class MachineRecipes {
	/**
	 * Objets qui peuvent entrer dans une recette, par jeu de recettes (une nouvelle instance à chaque
	 * rechargement des datapacks ; clés faibles, comparées par identité). Sert de filtre rapide avant
	 * le test exact des ingrédients, qui reste fait pour les objets retenus.
	 */
	private static final Map<SynchronizedRecipes, ItemIndex> INDEXES = Collections.synchronizedMap(new WeakHashMap<>());

	private MachineRecipes() {
	}

	public static Optional<RecipeHolder<RefiningRecipe>> refining(Level level, ItemStack stack) {
		if (stack.isEmpty()) {
			return Optional.empty();
		}
		return level.recipeAccess().getSynchronizedRecipes().getFirstMatch(ModRecipes.REFINING, new SingleRecipeInput(stack), level);
	}

	public static boolean isRefinable(Level level, ItemStack stack) {
		return refinable(level).test(stack);
	}

	/**
	 * {@link #isRefinable} pour un parcours de beaucoup de piles (réseau de convoyeurs) : l'index est cherché ici, une fois, et la plupart
	 * des piles sont écartées sur leur seul objet. À refaire à chaque parcours, jamais à garder : un rechargement des datapacks change les
	 * recettes.
	 */
	public static Predicate<ItemStack> refinable(Level level) {
		Set<Item> items = index(level).refinable();
		return stack -> items.contains(stack.getItem()) && refining(level, stack).isPresent();
	}

	/** Vrai si l'objet est un ingrédient d'une recette d'assemblage (de base seulement si {@code basicOnly}). */
	public static boolean isAssemblyIngredient(Level level, ItemStack stack, boolean basicOnly) {
		if (stack.isEmpty()) {
			return false;
		}
		ItemIndex index = index(level);
		if (!(basicOnly ? index.basicIngredients() : index.ingredients()).contains(stack.getItem())) {
			return false;
		}
		for (RecipeHolder<AssemblingRecipe> holder : level.recipeAccess().getSynchronizedRecipes().getAllOfType(ModRecipes.ASSEMBLING)) {
			if (basicOnly && !holder.value().basic()) {
				continue;
			}
			for (AssemblingRecipe.CountedIngredient ingredient : holder.value().ingredients()) {
				if (ingredient.ingredient().test(stack)) {
					return true;
				}
			}
		}
		return false;
	}

	public static @Nullable RecipeHolder<AssemblingRecipe> assembling(Level level, ResourceKey<Recipe<?>> key) {
		return level.recipeAccess().getSynchronizedRecipes().get(ModRecipes.ASSEMBLING, key);
	}

	private static ItemIndex index(Level level) {
		return INDEXES.computeIfAbsent(level.recipeAccess().getSynchronizedRecipes(), ItemIndex::of);
	}

	private record ItemIndex(Set<Item> refinable, Set<Item> ingredients, Set<Item> basicIngredients) {
		static ItemIndex of(SynchronizedRecipes recipes) {
			Set<Item> refinable = new HashSet<>();
			for (RecipeHolder<RefiningRecipe> holder : recipes.getAllOfType(ModRecipes.REFINING)) {
				holder.value().ingredient().items().map(Holder::value).forEach(refinable::add);
			}
			Set<Item> ingredients = new HashSet<>();
			Set<Item> basicIngredients = new HashSet<>();
			for (RecipeHolder<AssemblingRecipe> holder : recipes.getAllOfType(ModRecipes.ASSEMBLING)) {
				for (AssemblingRecipe.CountedIngredient ingredient : holder.value().ingredients()) {
					List<Item> items = ingredient.ingredient().items().map(Holder::value).toList();
					ingredients.addAll(items);
					if (holder.value().basic()) {
						basicIngredients.addAll(items);
					}
				}
			}
			// Par identité (un objet du registre est unique) : lu pour chaque emplacement d'un réseau de convoyeurs.
			return new ItemIndex(new ReferenceOpenHashSet<>(refinable), new ReferenceOpenHashSet<>(ingredients), new ReferenceOpenHashSet<>(basicIngredients));
		}
	}

	/**
	 * Liste triée des recettes d'assemblage d'une machine, recalculée seulement quand les recettes
	 * changent (rechargement des datapacks). Les menus s'échangent des indices dans cette liste.
	 */
	public static final class AssemblyIndex {
		private final boolean basicOnly;
		private @Nullable SynchronizedRecipes source;
		private List<RecipeHolder<AssemblingRecipe>> recipes = List.of();

		public AssemblyIndex(boolean basicOnly) {
			this.basicOnly = basicOnly;
		}

		public List<RecipeHolder<AssemblingRecipe>> recipes(Level level) {
			SynchronizedRecipes current = level.recipeAccess().getSynchronizedRecipes();
			if (current != source) {
				source = current;
				recipes = AssemblingRecipe.sorted(level.recipeAccess(), basicOnly);
			}
			return recipes;
		}

		public int indexOf(Level level, ResourceKey<Recipe<?>> key) {
			List<RecipeHolder<AssemblingRecipe>> list = recipes(level);
			for (int i = 0; i < list.size(); i++) {
				if (list.get(i).id().equals(key)) {
					return i;
				}
			}
			return -1;
		}

		public @Nullable RecipeHolder<AssemblingRecipe> byIndex(Level level, int index) {
			List<RecipeHolder<AssemblingRecipe>> list = recipes(level);
			return index >= 0 && index < list.size() ? list.get(index) : null;
		}
	}
}
