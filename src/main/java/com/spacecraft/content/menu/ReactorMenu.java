package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModMenus;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu d'un réacteur (P6B_DESIGN §5.2) : emplacements d'uranium (3 ou 9, filtrés), inventaire du joueur, et en données
 * l'énergie du lingot entamé (‰), la sortie et la sortie maximale (kW, un short suffit jusqu'à 32 MW), la marche et le
 * {@link Status statut} calculé par la block entity (le même que le cœur allumé : prêt ou en production). Bouton
 * {@value #BUTTON_TOGGLE} : marche/arrêt (validé par vanilla : menu ouvert et valide). Le bilan de la grille arrive par
 * {@code GridInfoPayload} ({@link SEMenu}).
 */
public class ReactorMenu extends SEMenu {
	public static final int DATA_FUEL = 0;
	public static final int DATA_OUTPUT = 1;
	public static final int DATA_MAX_OUTPUT = 2;
	public static final int DATA_ENABLED = 3;
	/** Statut ({@link Status#ordinal}), calculé par la block entity. */
	public static final int DATA_STATUS = 4;
	public static final int DATA_COUNT = 5;

	/**
	 * Statut affiché, dans l'ordre de priorité : à l'arrêt, hors service (sous le seuil critique), sans uranium, puis — cœur allumé —
	 * prêt (aucune demande) ou en production. {@link #lit} correspond à l'état visible {@code active}.
	 */
	public enum Status {
		OFF, OUT_OF_SERVICE, NO_FUEL, READY, PRODUCING;

		/** Cœur allumé (état visible {@code active}) : le réacteur peut fournir. */
		public boolean lit() {
			return this == READY || this == PRODUCING;
		}

		static Status byOrdinal(int ordinal) {
			Status[] values = values();
			return ordinal >= 0 && ordinal < values.length ? values[ordinal] : OFF;
		}
	}

	public static final int BUTTON_TOGGLE = 0;

	public static final int WIDTH = 176;
	public static final int HEIGHT = 212;
	public static final int SLOTS_X = 116;
	public static final int SLOTS_Y = 44;
	public static final int INVENTORY_Y = 130;

	private final ContainerData data;
	private final @Nullable ReactorBlockEntity reactor;
	private final int slotCount;

	/** Constructeur client : la taille de l'inventaire vient du serveur (petit ou grand réacteur) via le type de menu. */
	public static ReactorMenu small(int containerId, Inventory inventory) {
		return new ReactorMenu(containerId, inventory, new SimpleContainer(BlockDefinitions.SMALL_REACTOR.slots()), new SimpleContainerData(DATA_COUNT), null);
	}

	public static ReactorMenu large(int containerId, Inventory inventory) {
		return new ReactorMenu(containerId, inventory, new SimpleContainer(BlockDefinitions.LARGE_REACTOR.slots()), new SimpleContainerData(DATA_COUNT), null);
	}

	public ReactorMenu(int containerId, Inventory inventory, Container container, ContainerData data, @Nullable ReactorBlockEntity reactor) {
		super(container.getContainerSize() > BlockDefinitions.SMALL_REACTOR.slots() ? ModMenus.LARGE_REACTOR : ModMenus.SMALL_REACTOR,
			containerId, inventory, reactor);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		this.reactor = reactor;
		this.slotCount = container.getContainerSize();
		// Une rangée de 3 (petit) ou une grille de 3 × 3 (grand).
		for (int slot = 0; slot < slotCount; slot++) {
			int column = slot % 3;
			int row = slot / 3;
			addSlot(new Slot(container, slot, SLOTS_X + column * 18, SLOTS_Y + row * 18) {
				@Override
				public boolean mayPlace(ItemStack stack) {
					return ReactorBlockEntity.isUranium(stack);
				}
			});
		}
		addStandardInventorySlots(inventory, 8, INVENTORY_Y);
		addDataSlots(data);
	}

	@Override
	public boolean clickMenuButton(Player player, int buttonId) {
		if (buttonId == BUTTON_TOGGLE && reactor != null) {
			reactor.setEnabled(!reactor.isEnabled());
			return true;
		}
		return false;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		Slot slot = slots.get(slotIndex);
		if (!slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		ItemStack original = stack.copy();
		int inventoryEnd = slotCount + 27;
		int hotbarEnd = inventoryEnd + 9;
		if (slotIndex < slotCount) {
			if (!moveItemStackTo(stack, slotCount, hotbarEnd, true)) {
				return ItemStack.EMPTY;
			}
		} else if (ReactorBlockEntity.isUranium(stack)) {
			if (!moveItemStackTo(stack, 0, slotCount, false)) {
				return ItemStack.EMPTY;
			}
		} else {
			boolean fromInventory = slotIndex < inventoryEnd;
			if (!moveItemStackTo(stack, fromInventory ? inventoryEnd : slotCount, fromInventory ? hotbarEnd : inventoryEnd, false)) {
				return ItemStack.EMPTY;
			}
		}
		if (stack.isEmpty()) {
			slot.setByPlayer(ItemStack.EMPTY);
		} else {
			slot.setChanged();
		}
		if (stack.getCount() == original.getCount()) {
			return ItemStack.EMPTY;
		}
		slot.onTake(player, stack);
		return original;
	}

	/** Lingots dans les emplacements du réacteur (copies synchronisées côté client). */
	public int ingots() {
		int count = 0;
		for (int slot = 0; slot < slotCount; slot++) {
			count += slots.get(slot).getItem().getCount();
		}
		return count;
	}

	public int slotCount() {
		return slotCount;
	}

	/** Énergie restante du lingot entamé, de 0 à 1. */
	public double fuelFraction() {
		return data.get(DATA_FUEL) / 1000.0;
	}

	public double outputMW() {
		return data.get(DATA_OUTPUT) / 1000.0;
	}

	public double maxOutputMW() {
		return data.get(DATA_MAX_OUTPUT) / 1000.0;
	}

	public boolean enabled() {
		return data.get(DATA_ENABLED) != 0;
	}

	/** Statut du réacteur (même source que le cœur allumé). */
	public Status status() {
		return Status.byOrdinal(data.get(DATA_STATUS));
	}

	/** kW dans un short (jusqu'à 32,7 MW). */
	public static int encodeKilowatts(double megawatts) {
		return (int) Math.max(0, Math.min(Short.MAX_VALUE, Math.round(megawatts * 1000.0)));
	}
}
