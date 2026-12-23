package com.spacecraft.content.blockentity;

import com.mojang.serialization.Codec;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.content.recipe.RefiningRecipe;
import com.spacecraft.grid.conveyor.ItemTransfer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.fabricmc.fabric.api.recipe.v1.sync.SynchronizedRecipes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Raffinage d'une machine : un objet de l'emplacement d'entrée à la fois, produit déposé dans la
 * plage de sortie. Le rendement fractionnaire (recette × machine) est cumulé par produit et
 * sauvegardé : 0,7 lingot par minerai donne 7 lingots pour 10 minerais, sans perte d'arrondi.
 */
final class RefiningProcess {
	/** Fractions par identifiant d'objet : les clés sont résolues une à une au chargement (objet disparu ignoré). */
	private static final Codec<Map<String, Double>> FRACTIONS_CODEC = Codec.unboundedMap(Codec.STRING, Codec.DOUBLE);
	private static final double EPSILON = 1.0E-9;

	private final int inputSlot;
	private final int outputFrom;
	private final int outputTo;
	private final double speed;
	private final double yieldFactor;
	private final Map<Item, Double> fractions = new HashMap<>();
	private double progress;
	private int duration;
	private MachineStatus status = MachineStatus.IDLE;
	/** Objet en cours de raffinage (un exemplaire) ; null si l'entrée est vide ou inconnue (juste chargé). */
	private @Nullable ItemStack processing;
	// Recette de l'objet d'entrée, gardée tant que ni l'objet ni les recettes ne changent.
	private @Nullable SynchronizedRecipes cachedSource;
	private ItemStack cachedInput = ItemStack.EMPTY;
	private @Nullable RefiningRecipe cachedRecipe;
	private ItemStack cachedProduct = ItemStack.EMPTY;

	RefiningProcess(int inputSlot, int outputFrom, int outputTo, double speed, double yieldFactor) {
		this.inputSlot = inputSlot;
		this.outputFrom = outputFrom;
		this.outputTo = outputTo;
		this.speed = speed;
		this.yieldFactor = yieldFactor;
	}

	/**
	 * Avance d'un tick.
	 *
	 * @param power satisfaction électrique de la machine (0 à 1)
	 * @return vrai si la machine a du travail (et doit donc demander de l'énergie)
	 */
	boolean tick(Container container, Level level, double power) {
		ItemStack input = container.getItem(inputSlot);
		RefiningRecipe recipe = recipeFor(level, input);
		if (recipe == null) {
			progress = 0;
			processing = null;
			status = MachineStatus.IDLE;
			return false;
		}
		if (processing != null && !ItemStack.isSameItemSameComponents(input, processing)) {
			// Un autre objet a pris la place : l'avancement du précédent ne lui profite pas.
			progress = 0;
		}
		processing = cachedInput;
		duration = recipe.time();
		ItemStack product = cachedProduct;
		double perItem = recipe.yieldPerItem() * yieldFactor;
		int produced = (int) Math.floor(fractions.getOrDefault(product.getItem(), 0.0) + perItem + EPSILON);
		if (produced > 0 && ItemTransfer.spaceFor(container, outputFrom, outputTo, product, false) < produced * product.getCount()) {
			status = MachineStatus.BLOCKED;
			return false;
		}
		if (power <= 0) {
			// Prête mais sans énergie : elle continue d'en demander.
			status = MachineStatus.NO_POWER;
			return true;
		}

		status = MachineStatus.WORKING;
		progress += speed * power;
		if (progress >= duration) {
			progress = 0;
			container.removeItem(inputSlot, 1);
			double accumulated = fractions.getOrDefault(product.getItem(), 0.0) + perItem;
			int count = (int) Math.floor(accumulated + EPSILON);
			fractions.put(product.getItem(), Math.max(0, accumulated - count));
			if (count > 0) {
				// La machine écrit dans ses propres sorties : pas de règle de placement extérieure.
				ItemStack rest = ItemTransfer.insert(container, outputFrom, outputTo, product.copyWithCount(count * product.getCount()), false);
				if (!rest.isEmpty()) {
					// Place vérifiée plus haut : ne devrait pas arriver. Rien n'est détruit, le reste sera produit plus tard.
					fractions.merge(product.getItem(), rest.getCount() / (double) product.getCount(), Double::sum);
				}
			}
		}
		return true;
	}

	private @Nullable RefiningRecipe recipeFor(Level level, ItemStack input) {
		if (input.isEmpty()) {
			return null;
		}
		SynchronizedRecipes source = level.recipeAccess().getSynchronizedRecipes();
		if (source != cachedSource || !ItemStack.isSameItemSameComponents(input, cachedInput)) {
			cachedSource = source;
			cachedInput = input.copyWithCount(1);
			cachedRecipe = MachineRecipes.refining(level, input).map(RecipeHolder::value).orElse(null);
			cachedProduct = cachedRecipe != null ? cachedRecipe.result().create() : ItemStack.EMPTY;
		}
		return cachedRecipe;
	}

	float progressRatio() {
		return duration > 0 ? (float) Math.min(1.0, progress / duration) : 0;
	}

	MachineStatus status() {
		return status;
	}

	void save(ValueOutput output) {
		output.putDouble("refine_progress", progress);
		Map<String, Double> encoded = new HashMap<>();
		fractions.forEach((item, value) -> encoded.put(BuiltInRegistries.ITEM.getKey(item).toString(), value));
		output.store("refine_fractions", FRACTIONS_CODEC, encoded);
	}

	void load(ValueInput input) {
		progress = input.getDoubleOr("refine_progress", 0.0);
		processing = null;
		fractions.clear();
		input.read("refine_fractions", FRACTIONS_CODEC).ifPresent(map -> map.forEach((id, value) -> {
			Identifier key = Identifier.tryParse(id);
			Optional<Item> item = key != null ? BuiltInRegistries.ITEM.getOptional(key) : Optional.empty();
			if (item.isPresent() && Double.isFinite(value) && value >= 0) {
				fractions.put(item.get(), value);
			} else {
				SpaceCraft.LOGGER.warn("Fraction de raffinage ignorée (objet inconnu ou valeur invalide) : {} = {}", id, value);
			}
		}));
	}
}
