package com.spacecraft.content.blockentity;

import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DispenserMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Block entity du bloc de test {@code spacecraft:test_footprint} (MULTICELL_DESIGN, étape 5), sur sa seule case principale :
 * petit conteneur (9 emplacements, menu de distributeur : aucun menu vanilla n'a un seul emplacement), point d'entrée du réseau de
 * convoyeurs (dépôt et retrait libres), pour éprouver contenu, menus et réseau à travers les cases.
 */
public class TestFootprintBlockEntity extends SEContainerBlockEntity implements ConveyorEndpoint {
	public static final int SIZE = 9;

	public TestFootprintBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.TEST_FOOTPRINT, pos, state, SIZE);
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return new DispenserMenu(containerId, inventory, this);
	}

	@Override
	public Container conveyorInventory() {
		return this;
	}

	@Override
	public boolean canConveyorExtract(int slot) {
		return true;
	}

	@Override
	public boolean canConveyorInsert(int slot, ItemStack stack) {
		return true;
	}
}
