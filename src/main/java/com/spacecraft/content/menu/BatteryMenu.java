package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.registry.ModMenus;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import org.jspecify.annotations.Nullable;

/**
 * Menu de la batterie (sans emplacements) : charge, flux, capacité et puissances maximales (qui dépendent du modèle de
 * batterie, inconnu du client), et bilan de la grille via le payload. Une donnée de menu ne porte que 16 bits, soit 3,27 MW au pas
 * de 0,1 kW : chaque valeur en occupe deux, la batterie avancée débite 16 MW.
 */
public class BatteryMenu extends OwnBlockMenu {
	public static final int DATA_STORED = 0;
	public static final int DATA_FLOW = 1;
	public static final int DATA_CAPACITY = 2;
	public static final int DATA_MAX_INPUT = 3;
	public static final int DATA_MAX_OUTPUT = 4;
	private static final int VALUES = 5;
	public static final int DATA_COUNT = 2 * VALUES;

	/** Pas de 0,1 kWh ou 0,1 kW. */
	private static final double STEPS = 10_000.0;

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

	/** Valeur ({@code DATA_STORED}…) que porte la donnée de menu {@code index}. */
	public static int valueOf(int index) {
		return index / 2;
	}

	/** MWh ou MW (pas de 0,1 kWh / 0,1 kW) vers la donnée {@code index} : 16 bits de poids faible, puis de poids fort. */
	public static int encode(double value, int index) {
		int steps = (int) Math.round(value * STEPS);
		return index % 2 == 0 ? (short) steps : steps >> 16;
	}

	private double decode(int value) {
		return (data.get(2 * value + 1) << 16 | data.get(2 * value) & 0xFFFF) / STEPS;
	}

	public double storedMWh() {
		return decode(DATA_STORED);
	}

	/** Positif en charge, négatif en décharge (MW). */
	public double flowMW() {
		return decode(DATA_FLOW);
	}

	public double capacityMWh() {
		return decode(DATA_CAPACITY);
	}

	public double maxInputMW() {
		return decode(DATA_MAX_INPUT);
	}

	public double maxOutputMW() {
		return decode(DATA_MAX_OUTPUT);
	}
}
