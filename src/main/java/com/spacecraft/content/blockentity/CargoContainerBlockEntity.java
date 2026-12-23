package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.logistics.CargoContainerBlock;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.registry.ModBlockEntities;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/** Conteneur cargo : stockage du réseau de convoyeurs (le seul qui accepte les dépôts). */
public class CargoContainerBlockEntity extends SEContainerBlockEntity implements ConveyorEndpoint {
	private final int rows;

	public CargoContainerBlockEntity(BlockPos pos, BlockState state) {
		this(pos, state, state.getBlock() instanceof CargoContainerBlock cargo ? cargo.rows() : 3);
	}

	private CargoContainerBlockEntity(BlockPos pos, BlockState state, int rows) {
		super(ModBlockEntities.CARGO_CONTAINER, pos, state, rows * 9);
		this.rows = rows;
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return rows >= 6 ? ChestMenu.sixRows(containerId, inventory, this) : ChestMenu.threeRows(containerId, inventory, this);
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
