package com.spacecraft.grid.conveyor;

import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Insertion dans une plage d'emplacements d'un {@link Container}, sans perte ni duplication.
 *
 * <p>Par défaut, un emplacement vide n'est rempli que si {@link Container#canPlaceItem} l'accepte
 * (règles vues de l'extérieur : réseau, entonnoirs). Une machine qui écrit dans ses propres
 * emplacements (sorties, produits du raffinage) passe {@code checkPlacement = false}.
 */
public final class ItemTransfer {
	private ItemTransfer() {
	}

	/** Nombre d'exemplaires de {@code stack} que la plage [from, to) peut encore recevoir. */
	public static int spaceFor(Container container, int from, int to, ItemStack stack) {
		return spaceFor(container, from, to, stack, true);
	}

	public static int spaceFor(Container container, int from, int to, ItemStack stack, boolean checkPlacement) {
		if (stack.isEmpty()) {
			return 0;
		}
		int space = 0;
		int limit = container.getMaxStackSize(stack);
		for (int slot = from; slot < to; slot++) {
			ItemStack current = container.getItem(slot);
			if (current.isEmpty()) {
				if (!checkPlacement || container.canPlaceItem(slot, stack)) {
					space += limit;
				}
			} else if (ItemStack.isSameItemSameComponents(current, stack)) {
				space += Math.max(0, Math.min(limit, current.getMaxStackSize()) - current.getCount());
			}
		}
		return space;
	}

	/** La plage [from, to) a-t-elle un emplacement vide ou une pile incomplète ? Sinon, aucun objet n'y entre ({@link #spaceFor} nul). */
	public static boolean hasRoom(Container container, int from, int to) {
		for (int slot = from; slot < to; slot++) {
			ItemStack current = container.getItem(slot);
			if (current.isEmpty() || current.getCount() < Math.min(container.getMaxStackSize(current), current.getMaxStackSize())) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Insère {@code stack} dans [from, to) : complète d'abord les piles identiques, puis remplit les
	 * emplacements vides. Ne modifie pas {@code stack}.
	 *
	 * @return ce qui n'a pas pu entrer (vide si tout est passé)
	 */
	public static ItemStack insert(Container container, int from, int to, ItemStack stack) {
		return insert(container, from, to, stack, true);
	}

	public static ItemStack insert(Container container, int from, int to, ItemStack stack, boolean checkPlacement) {
		if (stack.isEmpty()) {
			return ItemStack.EMPTY;
		}
		ItemStack rest = stack.copy();
		int limit = container.getMaxStackSize(stack);
		boolean changed = false;
		for (int slot = from; slot < to && !rest.isEmpty(); slot++) {
			ItemStack current = container.getItem(slot);
			if (!current.isEmpty() && ItemStack.isSameItemSameComponents(current, rest)) {
				int moved = Math.min(rest.getCount(), Math.min(limit, current.getMaxStackSize()) - current.getCount());
				if (moved > 0) {
					current.grow(moved);
					rest.shrink(moved);
					changed = true;
				}
			}
		}
		for (int slot = from; slot < to && !rest.isEmpty(); slot++) {
			if (container.getItem(slot).isEmpty() && (!checkPlacement || container.canPlaceItem(slot, rest))) {
				int moved = Math.min(rest.getCount(), limit);
				container.setItem(slot, rest.split(moved));
				changed = true;
			}
		}
		if (changed) {
			container.setChanged();
		}
		return rest;
	}
}
