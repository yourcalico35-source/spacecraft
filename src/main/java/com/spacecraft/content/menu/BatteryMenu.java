package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.registry.ModMenus;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu de la batterie (sans emplacements) : charge, flux, capacité et puissances maximales (qui dépendent du modèle de
 * batterie, inconnu du client), et bilan de la grille via le payload.
 */
public class BatteryMenu extends SEMenu {
	public static final int DATA_STORED = 0;
	public static final int DATA_FLOW = 1;
	public static final int DATA_CAPACITY = 2;
	public static final int DATA_MAX_INPUT = 3;
	public static final int DATA_MAX_OUTPUT = 4;
	public static final int DATA_COUNT = 5;

	private final ContainerData data;

	public BatteryMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, new SimpleContainerData(DATA_COUNT), null);
	}

	public BatteryMenu(int containerId, Inventory inventory, ContainerData data, @Nullable BatteryBlockEntity battery) {
		super(ModMenus.BATTERY, containerId, inventory, battery);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		addDataSlots(data);
	}

	/** MWh ou MW vers un short (pas de 0,1 kWh / 0,1 kW). */
	public static int encode(double value) {
		return MachineMenu.encodePower(value);
	}

	public double storedMWh() {
		return MachineMenu.decodePower(data.get(DATA_STORED));
	}

	/** Positif en charge, négatif en décharge (MW). */
	public double flowMW() {
		return MachineMenu.decodePower(data.get(DATA_FLOW));
	}

	public double capacityMWh() {
		return MachineMenu.decodePower(data.get(DATA_CAPACITY));
	}

	public double maxInputMW() {
		return MachineMenu.decodePower(data.get(DATA_MAX_INPUT));
	}

	public double maxOutputMW() {
		return MachineMenu.decodePower(data.get(DATA_MAX_OUTPUT));
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}
}
