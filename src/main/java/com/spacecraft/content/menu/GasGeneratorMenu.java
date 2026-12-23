package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.item.GasBottleItem;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.registry.ModTags;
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
 * Menu du générateur O2/H2 : un emplacement de glace, les cases à bouteilles, la réserve de glace, les deux tampons, la
 * satisfaction électrique, l'état, et le contenu des réservoirs du réseau (sur deux shorts chacun, {@link MenuValues}). Le bilan de
 * la grille arrive par {@code GridInfoPayload} ({@link SEMenu}).
 */
public class GasGeneratorMenu extends SEMenu {
	public static final int DATA_ICE = 0;
	public static final int DATA_OXYGEN = 1;
	public static final int DATA_HYDROGEN = 2;
	public static final int DATA_SATISFACTION = 3;
	public static final int DATA_DEMAND = 4;
	public static final int DATA_STATUS = 5;
	/** Réservoirs du réseau : O2 contenu, O2 capacité, H2 contenu, H2 capacité (deux emplacements chacun). */
	public static final int DATA_NETWORK = 6;
	public static final int DATA_COUNT = DATA_NETWORK + 8;

	public static final int WIDTH = 176;
	public static final int HEIGHT = 214;
	public static final int ICE_X = 11;
	public static final int ICE_Y = 48;
	/** Cases à bouteilles, alignées sur les six dernières colonnes de l'inventaire. */
	public static final int BOTTLES_X = 62;
	public static final int BOTTLES_Y = 100;
	public static final int INVENTORY_Y = 132;

	private final ContainerData data;

	/** Constructeur client. */
	public GasGeneratorMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, new SimpleContainer(GasGeneratorBlockEntity.SLOT_COUNT), new SimpleContainerData(DATA_COUNT), null);
	}

	public GasGeneratorMenu(int containerId, Inventory inventory, Container container, ContainerData data, @Nullable GasGeneratorBlockEntity generator) {
		super(ModMenus.OXYGEN_HYDROGEN_GENERATOR, containerId, inventory, generator);
		checkContainerSize(container, GasGeneratorBlockEntity.SLOT_COUNT);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		addSlot(new Slot(container, GasGeneratorBlockEntity.SLOT_ICE, ICE_X, ICE_Y) {
			@Override
			public boolean mayPlace(ItemStack stack) {
				return ModTags.iceUnits(stack) > 0;
			}
		});
		for (int i = 0; i < GasGeneratorBlockEntity.BOTTLE_SLOTS; i++) {
			addSlot(new Slot(container, GasGeneratorBlockEntity.SLOT_BOTTLES + i, BOTTLES_X + 18 * i, BOTTLES_Y) {
				@Override
				public boolean mayPlace(ItemStack stack) {
					return stack.getItem() instanceof GasBottleItem;
				}
			});
		}
		addStandardInventorySlots(inventory, 8, INVENTORY_Y);
		addDataSlots(data);
	}

	/** Maj + clic : la glace et les bouteilles à remplir vont à leurs cases ; une bouteille pleine reste dans l'inventaire. */
	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		Slot slot = slots.get(slotIndex);
		if (!slot.hasItem()) {
			return ItemStack.EMPTY;
		}
		ItemStack stack = slot.getItem();
		ItemStack original = stack.copy();
		int machineEnd = GasGeneratorBlockEntity.SLOT_COUNT;
		int inventoryEnd = machineEnd + 27;
		int hotbarEnd = inventoryEnd + 9;
		if (slotIndex < machineEnd) {
			if (!moveItemStackTo(stack, machineEnd, hotbarEnd, true)) {
				return ItemStack.EMPTY;
			}
		} else if (ModTags.iceUnits(stack) > 0) {
			if (!moveItemStackTo(stack, GasGeneratorBlockEntity.SLOT_ICE, GasGeneratorBlockEntity.SLOT_ICE + 1, false)) {
				return ItemStack.EMPTY;
			}
		} else if (GasBottleItem.isFillable(stack)) {
			if (!moveItemStackTo(stack, GasGeneratorBlockEntity.SLOT_BOTTLES, machineEnd, false)) {
				return ItemStack.EMPTY;
			}
		} else {
			boolean fromInventory = slotIndex < inventoryEnd;
			if (!moveItemStackTo(stack, fromInventory ? inventoryEnd : machineEnd, fromInventory ? hotbarEnd : inventoryEnd, false)) {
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

	/** Réserve de glace (unités). */
	public double iceReserve() {
		return data.get(DATA_ICE) / 100.0;
	}

	public int oxygenBuffer() {
		return data.get(DATA_OXYGEN);
	}

	public int hydrogenBuffer() {
		return data.get(DATA_HYDROGEN);
	}

	public double satisfaction() {
		return data.get(DATA_SATISFACTION) / 1000.0;
	}

	public double demandMW() {
		return MachineMenu.decodePower(data.get(DATA_DEMAND));
	}

	public GasGeneratorBlockEntity.Status status() {
		return GasGeneratorBlockEntity.Status.byOrdinal(data.get(DATA_STATUS));
	}

	/** Réservoirs du réseau : 0 = O2 contenu, 1 = O2 capacité, 2 = H2 contenu, 3 = H2 capacité (litres). */
	public int network(int index) {
		return MenuValues.join(data.get(DATA_NETWORK + index * 2), data.get(DATA_NETWORK + index * 2 + 1));
	}
}
