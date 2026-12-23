package com.spacecraft.ship.interact;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.FluidState;
import org.jspecify.annotations.Nullable;

/**
 * Lecture seule des blocs d'un vaisseau en positions locales, pour les API vanilla qui demandent un {@link BlockGetter}
 * (vitesse de casse {@code getDestroyProgress}, formes) : pas de block entity, fluides des états seulement.
 */
public final class ShipBlockGetter implements BlockGetter {
	private final ShipBlockStorage storage;

	public ShipBlockGetter(ShipBlockStorage storage) {
		this.storage = storage;
	}

	@Override
	public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
		return null;
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return storage.getBlockState(pos);
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return storage.getBlockState(pos).getFluidState();
	}

	@Override
	public int getMinY() {
		BoundingBox bounds = storage.bounds();
		return bounds == null ? 0 : bounds.minY() - 1;
	}

	@Override
	public int getHeight() {
		BoundingBox bounds = storage.bounds();
		return bounds == null ? 1 : bounds.maxY() - bounds.minY() + 3;
	}
}
