package com.spacecraft.grid.construction;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Inventaire d'un joueur comme source de composants (P4_DESIGN §2.3) : inventaire principal, barre rapide et main
 * secondaire, comparaison par objet ({@code stack.is(item)}). En créatif ({@code hasInfiniteMaterials}), rien n'est
 * consommé ; et comme pour la casse créative vanilla ({@code preventsBlockDrops}), rien n'est rendu.
 *
 * <p>Les unités démontées sont d'abord réservées ; {@link #canAccept} tient compte des réservations du tick (simulation
 * sur une copie de l'inventaire), et {@link #commit} les donne après l'écriture de l'état du bloc (règle A2). La place
 * ayant été vérifiée, rien ne tombe au sol ; par sécurité, un reste éventuel est lâché aux pieds du joueur (jamais perdu).
 */
public final class PlayerComponentSource implements ComponentSource {
	private final Player player;
	private final List<ItemStack> pending = new ArrayList<>();

	public PlayerComponentSource(Player player) {
		this.player = player;
	}

	public Player player() {
		return player;
	}

	@Override
	public boolean tryTake(Item item) {
		if (infinite()) {
			return true;
		}
		Inventory inventory = player.getInventory();
		NonNullList<ItemStack> items = inventory.getNonEquipmentItems();
		for (ItemStack stack : items) {
			if (!stack.isEmpty() && stack.is(item)) {
				stack.shrink(1);
				inventory.setChanged();
				return true;
			}
		}
		ItemStack offhand = player.getOffhandItem();
		if (!offhand.isEmpty() && offhand.is(item)) {
			offhand.shrink(1);
			inventory.setChanged();
			return true;
		}
		return false;
	}

	/** Nombre d'unités de cet objet disponibles (inventaire principal et main secondaire). */
	public int count(Item item) {
		int total = 0;
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		ItemStack offhand = player.getOffhandItem();
		return offhand.is(item) ? total + offhand.getCount() : total;
	}

	@Override
	public boolean canAccept(Item item) {
		if (!receivesItems()) {
			return true;
		}
		List<ItemStack> simulated = new ArrayList<>();
		for (ItemStack stack : player.getInventory().getNonEquipmentItems()) {
			simulated.add(stack.copy());
		}
		for (ItemStack reserved : pending) {
			if (!insert(simulated, reserved.copy())) {
				return false;
			}
		}
		return insert(simulated, new ItemStack(item));
	}

	/** Insertion simulée : piles existantes d'abord, puis emplacements vides (comme {@code Inventory#add}). */
	private static boolean insert(List<ItemStack> slots, ItemStack stack) {
		for (ItemStack slot : slots) {
			if (stack.isEmpty()) {
				return true;
			}
			if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack) && slot.getCount() < slot.getMaxStackSize()) {
				int moved = Math.min(stack.getCount(), slot.getMaxStackSize() - slot.getCount());
				slot.grow(moved);
				stack.shrink(moved);
			}
		}
		for (int i = 0; i < slots.size() && !stack.isEmpty(); i++) {
			if (slots.get(i).isEmpty()) {
				int moved = Math.min(stack.getCount(), stack.getMaxStackSize());
				slots.set(i, stack.copyWithCount(moved));
				stack.shrink(moved);
			}
		}
		return stack.isEmpty();
	}

	@Override
	public void reserve(Item item) {
		if (!receivesItems()) {
			return;
		}
		for (ItemStack stack : pending) {
			if (stack.is(item) && stack.getCount() < stack.getMaxStackSize()) {
				stack.grow(1);
				return;
			}
		}
		pending.add(new ItemStack(item));
	}

	@Override
	public void commit() {
		for (ItemStack stack : pending) {
			ItemStack rest = stack.copy();
			give(player, rest);
			if (!rest.isEmpty()) {
				player.drop(rest, false);
			}
		}
		pending.clear();
	}

	/**
	 * Range {@code stack} dans l'inventaire du joueur (piles existantes, puis emplacements vides) ; ce qui ne rentre pas
	 * reste dans {@code stack}, à lâcher par l'appelant. En créatif, {@code Inventory#add} détruit ce qui ne rentre pas
	 * (« matériaux infinis ») : on range alors à la main, pour que le contenu d'un conteneur meulé ne soit jamais perdu.
	 */
	public static void give(Player player, ItemStack stack) {
		if (stack.isEmpty()) {
			return;
		}
		Inventory inventory = player.getInventory();
		if (!player.hasInfiniteMaterials()) {
			inventory.add(stack);
			return;
		}
		NonNullList<ItemStack> items = inventory.getNonEquipmentItems();
		for (ItemStack slot : items) {
			if (stack.isEmpty()) {
				break;
			}
			int max = inventory.getMaxStackSize(slot);
			if (!slot.isEmpty() && ItemStack.isSameItemSameComponents(slot, stack) && slot.getCount() < max) {
				int moved = Math.min(stack.getCount(), max - slot.getCount());
				slot.grow(moved);
				stack.shrink(moved);
			}
		}
		for (int i = 0; i < items.size() && !stack.isEmpty(); i++) {
			if (items.get(i).isEmpty()) {
				int moved = Math.min(stack.getCount(), inventory.getMaxStackSize(stack));
				inventory.setItem(i, stack.split(moved));
			}
		}
		inventory.setChanged();
	}

	@Override
	public boolean infinite() {
		return player.hasInfiniteMaterials();
	}

	@Override
	public boolean receivesItems() {
		return !player.preventsBlockDrops();
	}
}
