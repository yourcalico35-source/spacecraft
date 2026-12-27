package com.spacecraft.content.blockentity;

import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.ship.interact.HeldContents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;

/**
 * Block entity à inventaire (conteneur vanilla à emplacements). Quand le bloc est cassé dans le
 * monde, {@code BlockEntity#preRemoveSideEffects} répand le contenu : le bloc lui-même ne lâche que
 * son item (aucune copie du contenu dans l'item, donc pas de duplication).
 */
public abstract class SEContainerBlockEntity extends SEBlockEntity implements Container, MenuProvider {
	protected NonNullList<ItemStack> items;

	protected SEContainerBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, int size) {
		super(type, pos, state);
		this.items = NonNullList.withSize(size, ItemStack.EMPTY);
	}

	@Override
	public int getContainerSize() {
		return items.size();
	}

	@Override
	public boolean isEmpty() {
		for (ItemStack stack : items) {
			if (!stack.isEmpty()) {
				return false;
			}
		}
		return true;
	}

	@Override
	public ItemStack getItem(int slot) {
		return items.get(slot);
	}

	@Override
	public ItemStack removeItem(int slot, int count) {
		ItemStack removed = ContainerHelper.removeItem(items, slot, count);
		if (!removed.isEmpty()) {
			setChanged();
		}
		return removed;
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		return ContainerHelper.takeItem(items, slot);
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		// Un raccourci de construction n'entre dans aucun conteneur : il est supprimé (ConstructionShortcuts#admit).
		stack = ConstructionShortcuts.admit(stack);
		items.set(slot, stack);
		stack.limitSize(getMaxStackSize(stack));
		setChanged();
	}

	@Override
	public void clearContent() {
		items.clear();
	}

	/**
	 * Bloc du monde cassé ou remplacé : le contenu d'un très grand conteneur tombe regroupé, par piles entières ({@link BulkDrops}) ;
	 * vanilla répand ensuite un conteneur vide. Celui des autres est répandu par vanilla.
	 */
	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		if (!isHosted() && level != null && BulkDrops.applies(this)) {
			for (ItemStack stack : HeldContents.takeContainer(this)) {
				BulkDrops.drop(level, Vec3.atCenterOf(pos), stack);
			}
		}
		super.preRemoveSideEffects(pos, state);
	}

	@Override
	public Component getDisplayName() {
		return Component.translatable(getBlockState().getBlock().getDescriptionId());
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		items = NonNullList.withSize(getContainerSize(), ItemStack.EMPTY);
		SlotStorage.load(input, items);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		SlotStorage.save(output, items);
	}
}
