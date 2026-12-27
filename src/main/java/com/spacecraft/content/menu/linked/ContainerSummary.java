package com.spacecraft.content.menu.linked;

import it.unimi.dsi.fastutil.objects.Reference2IntMap;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Résumé du contenu d'un conteneur, pour sa ligne de la liste des conteneurs reliés. Il lit toutes les cases : le bloc le garde jusqu'au
 * prochain changement de son contenu ({@code CargoContainerBlockEntity#summary}).
 *
 * @param main objet le plus abondant ({@code minecraft:air} : vide)
 * @param used cases occupées
 */
public record ContainerSummary(Item main, int used) {
	private static final ContainerSummary EMPTY = new ContainerSummary(Items.AIR, 0);

	public static ContainerSummary of(Container container) {
		Reference2IntMap<Item> counts = new Reference2IntOpenHashMap<>();
		int used = 0;
		Item main = Items.AIR;
		int most = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty()) {
				continue;
			}
			used++;
			int count = counts.getInt(stack.getItem()) + stack.getCount();
			counts.put(stack.getItem(), count);
			if (count > most) {
				most = count;
				main = stack.getItem();
			}
		}
		return used == 0 ? EMPTY : new ContainerSummary(main, used);
	}
}
