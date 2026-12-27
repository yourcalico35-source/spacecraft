package com.spacecraft.content.blockentity;

import com.spacecraft.content.block.logistics.CargoContainer;
import com.spacecraft.content.menu.LargeCargoMenu;
import com.spacecraft.content.menu.linked.ContainerSummary;
import com.spacecraft.content.menu.linked.LinkedContainers;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.registry.ModBlockEntities;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.jspecify.annotations.Nullable;

/**
 * Conteneur cargo : stockage du réseau de convoyeurs (le seul qui accepte les dépôts). Un entonnoir voit tous ses emplacements par
 * toutes ses faces ({@link WorldlyContainer}, que demande le grand conteneur : {@code LargeCargoContainerBlock#getContainer}).
 */
public class CargoContainerBlockEntity extends SEContainerBlockEntity implements ConveyorEndpoint, WorldlyContainer {
	private final int rows;
	/** Tous les emplacements, dans l'ordre. */
	private final int[] allSlots;
	/** Résumé du contenu pour la liste des conteneurs reliés ; null : à refaire, le contenu a changé. */
	private @Nullable ContainerSummary summary;

	public CargoContainerBlockEntity(BlockPos pos, BlockState state) {
		this(pos, state, state.getBlock() instanceof CargoContainer cargo ? cargo.rows() : 3);
	}

	private CargoContainerBlockEntity(BlockPos pos, BlockState state, int rows) {
		super(ModBlockEntities.CARGO_CONTAINER, pos, state, rows * LargeCargoMenu.COLUMNS);
		this.rows = rows;
		this.allSlots = IntStream.range(0, rows * LargeCargoMenu.COLUMNS).toArray();
	}

	@Override
	public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
		return LinkedContainers.opened(player, this, rows > 6 ? new LargeCargoMenu(containerId, inventory, this)
			: rows == 6 ? ChestMenu.sixRows(containerId, inventory, this) : ChestMenu.threeRows(containerId, inventory, this));
	}

	@Override
	public int[] getSlotsForFace(Direction side) {
		return allSlots;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction side) {
		return true;
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction side) {
		return true;
	}

	/** Objet le plus abondant et cases occupées, recomptés seulement après un changement du contenu. */
	public ContainerSummary summary() {
		ContainerSummary known = summary;
		if (known == null) {
			known = ContainerSummary.of(this);
			summary = known;
		}
		return known;
	}

	/** Tout changement de contenu passe par ici (emplacements, convoyeurs, entonnoirs), sauf les trois qui suivent. */
	@Override
	public void setChanged() {
		summary = null;
		super.setChanged();
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		summary = null;
		return super.removeItemNoUpdate(slot);
	}

	@Override
	public void clearContent() {
		summary = null;
		super.clearContent();
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		summary = null;
		super.loadAdditional(input);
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
