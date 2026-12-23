package com.spacecraft.content.blockentity;

import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModMenus;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.block.entity.BlockEntityType;

/** Les trois machines de production : même logique, réglages et disposition différents. */
public enum MachineKind {
	/** Raffinage lent et composants de base ; servi en priorité (survie). */
	SURVIVAL_KIT(MachineLayout.SURVIVAL_KIT, BlockDefinitions.SURVIVAL_KIT, PowerPriority.LIFE_SUPPORT, true),
	REFINERY(MachineLayout.REFINERY, BlockDefinitions.REFINERY, PowerPriority.FACTORY, false),
	ASSEMBLER(MachineLayout.ASSEMBLER, BlockDefinitions.ASSEMBLER, PowerPriority.FACTORY, false);

	private final MachineLayout layout;
	private final BlockDefinitions.MachineDefinition definition;
	private final PowerPriority priority;
	private final boolean basicRecipesOnly;

	MachineKind(MachineLayout layout, BlockDefinitions.MachineDefinition definition, PowerPriority priority, boolean basicRecipesOnly) {
		this.layout = layout;
		this.definition = definition;
		this.priority = priority;
		this.basicRecipesOnly = basicRecipesOnly;
	}

	public MachineLayout layout() {
		return layout;
	}

	public BlockDefinitions.MachineDefinition definition() {
		return definition;
	}

	public PowerPriority priority() {
		return priority;
	}

	/** Le kit de survie n'assemble que les composants marqués {@code basic}. */
	public boolean basicRecipesOnly() {
		return basicRecipesOnly;
	}

	public BlockEntityType<MachineBlockEntity> blockEntityType() {
		return switch (this) {
			case SURVIVAL_KIT -> ModBlockEntities.SURVIVAL_KIT;
			case REFINERY -> ModBlockEntities.REFINERY;
			case ASSEMBLER -> ModBlockEntities.ASSEMBLER;
		};
	}

	public MenuType<MachineMenu> menuType() {
		return switch (this) {
			case SURVIVAL_KIT -> ModMenus.SURVIVAL_KIT;
			case REFINERY -> ModMenus.REFINERY;
			case ASSEMBLER -> ModMenus.ASSEMBLER;
		};
	}
}
