package com.spacecraft.content.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Ingrédients qui se recouvrent : « fer ×2 » + « lingots ×2 » (ici un ingrédient à plusieurs objets,
 * comme le tag {@code c:ingots}) demandent quatre lingots, pas deux.
 */
class IngredientAllocationTest {
	private static final int SLOTS = 4;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		// Les composants des objets (taille de pile…) ne sont liés qu'au chargement des registres d'un monde.
		BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createLookup())
			.forEach(DataComponentInitializers.PendingComponents::apply);
	}

	private static List<AssemblingRecipe.CountedIngredient> ironThenIngots() {
		return List.of(
			new AssemblingRecipe.CountedIngredient(Ingredient.of(Items.IRON_INGOT), 2),
			new AssemblingRecipe.CountedIngredient(Ingredient.of(Items.IRON_INGOT, Items.COPPER_INGOT, Items.GOLD_INGOT), 2));
	}

	@Test
	void sameStackDoesNotCountForTwoIngredients() {
		SimpleContainer container = container(new ItemStack(Items.IRON_INGOT, 2));

		IngredientAllocation allocation = IngredientAllocation.of(container, 0, SLOTS, ironThenIngots());

		assertFalse(allocation.complete());
		assertEquals(0, allocation.missing(0));
		assertEquals(2, allocation.missing(1));
	}

	@Test
	void consumeFailsCleanlyWhenSomethingIsMissing() {
		SimpleContainer container = container(new ItemStack(Items.IRON_INGOT, 2));

		assertFalse(IngredientAllocation.consume(container, 0, SLOTS, ironThenIngots()));
		assertEquals(2, count(container, Items.IRON_INGOT), "rien ne doit être retiré");
	}

	@Test
	void distinctStacksSatisfyBothIngredients() {
		SimpleContainer container = container(new ItemStack(Items.IRON_INGOT, 2), new ItemStack(Items.COPPER_INGOT, 2));

		assertTrue(IngredientAllocation.of(container, 0, SLOTS, ironThenIngots()).complete());
		assertTrue(IngredientAllocation.consume(container, 0, SLOTS, ironThenIngots()));
		assertTrue(container.isEmpty());
	}

	@Test
	void generalIngredientLeavesTheSpecificItemToTheSpecificIngredient() {
		// Ingrédient général en premier : il doit prendre le cuivre, pas le fer réclamé par l'autre.
		List<AssemblingRecipe.CountedIngredient> ingotsThenIron = ironThenIngots().reversed();
		SimpleContainer container = container(new ItemStack(Items.IRON_INGOT, 2), new ItemStack(Items.COPPER_INGOT, 2));

		assertTrue(IngredientAllocation.consume(container, 0, SLOTS, ingotsThenIron));
		assertTrue(container.isEmpty());
	}

	@Test
	void oneLargeStackCanServeBothIngredients() {
		SimpleContainer container = container(new ItemStack(Items.IRON_INGOT, 5));

		assertTrue(IngredientAllocation.consume(container, 0, SLOTS, ironThenIngots()));
		assertEquals(1, count(container, Items.IRON_INGOT));
	}

	private static SimpleContainer container(ItemStack... stacks) {
		SimpleContainer container = new SimpleContainer(SLOTS);
		for (int i = 0; i < stacks.length; i++) {
			container.setItem(i, stacks[i]);
		}
		return container;
	}

	private static int count(SimpleContainer container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			if (container.getItem(slot).is(item)) {
				total += container.getItem(slot).getCount();
			}
		}
		return total;
	}
}
