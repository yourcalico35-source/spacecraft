package com.spacecraft.content.recipe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Répartition des emplacements d'entrée d'une machine entre les ingrédients d'une recette
 * d'assemblage : chaque exemplaire ne sert qu'à un ingrédient. Deux lingots de fer ne satisfont
 * donc pas à la fois « fer ×2 » et « lingots (tag) ×2 ».
 *
 * <p>Répartition gloutonne : les ingrédients compatibles avec le moins d'emplacements se servent
 * d'abord, chacun dans les emplacements que le moins d'autres ingrédients peuvent utiliser.
 */
public final class IngredientAllocation {
	private final int from;
	private final int[] missing;
	/** Exemplaires réservés, par ingrédient puis par emplacement (relatif à {@code from}). */
	private final int[][] taken;

	private IngredientAllocation(int from, int[] missing, int[][] taken) {
		this.from = from;
		this.missing = missing;
		this.taken = taken;
	}

	/** Répartit le contenu de [from, to) entre les ingrédients, sans rien modifier. */
	public static IngredientAllocation of(Container container, int from, int to, List<AssemblingRecipe.CountedIngredient> ingredients) {
		int slots = Math.max(0, to - from);
		int count = ingredients.size();
		int[] available = new int[slots];
		boolean[][] matches = new boolean[count][slots];
		int[] slotDemand = new int[slots];
		int[] ingredientChoices = new int[count];
		for (int s = 0; s < slots; s++) {
			ItemStack stack = container.getItem(from + s);
			if (stack.isEmpty()) {
				continue;
			}
			available[s] = stack.getCount();
			for (int i = 0; i < count; i++) {
				if (ingredients.get(i).ingredient().test(stack)) {
					matches[i][s] = true;
					slotDemand[s]++;
					ingredientChoices[i]++;
				}
			}
		}

		List<Integer> ingredientOrder = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			ingredientOrder.add(i);
		}
		ingredientOrder.sort(Comparator.comparingInt(i -> ingredientChoices[i]));
		List<Integer> slotOrder = new ArrayList<>(slots);
		for (int s = 0; s < slots; s++) {
			slotOrder.add(s);
		}
		slotOrder.sort(Comparator.comparingInt(s -> slotDemand[s]));

		int[] missing = new int[count];
		int[][] taken = new int[count][slots];
		for (int i : ingredientOrder) {
			int need = ingredients.get(i).count();
			for (int s : slotOrder) {
				if (need <= 0) {
					break;
				}
				if (matches[i][s] && available[s] > 0) {
					int amount = Math.min(need, available[s]);
					taken[i][s] = amount;
					available[s] -= amount;
					need -= amount;
				}
			}
			missing[i] = need;
		}
		return new IngredientAllocation(from, missing, taken);
	}

	/**
	 * Retire les ingrédients d'une recette de [from, to) si tous sont présents.
	 *
	 * @return faux, sans rien retirer, s'il en manque
	 */
	public static boolean consume(Container container, int from, int to, List<AssemblingRecipe.CountedIngredient> ingredients) {
		IngredientAllocation allocation = of(container, from, to, ingredients);
		if (!allocation.complete()) {
			return false;
		}
		for (int s = 0; s < allocation.slotCount(); s++) {
			int total = allocation.reserved(from + s);
			if (total > 0) {
				container.removeItem(from + s, total);
			}
		}
		return true;
	}

	/** Vrai si chaque ingrédient a sa quantité. */
	public boolean complete() {
		for (int value : missing) {
			if (value > 0) {
				return false;
			}
		}
		return true;
	}

	/** Quantité manquante de l'ingrédient {@code index} (dans l'ordre de la recette). */
	public int missing(int index) {
		return missing[index];
	}

	/** Exemplaires réservés dans l'emplacement {@code slot} (indice du conteneur), tous ingrédients confondus. */
	public int reserved(int slot) {
		int s = slot - from;
		if (s < 0 || s >= slotCount()) {
			return 0;
		}
		int total = 0;
		for (int[] row : taken) {
			total += row[s];
		}
		return total;
	}

	private int slotCount() {
		return taken.length > 0 ? taken[0].length : 0;
	}
}
