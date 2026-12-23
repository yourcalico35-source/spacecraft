package com.spacecraft.ship.storage;

import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.paint.Paint;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Un bloc à poser en masse dans un vaisseau ({@code ShipEntity#importBlocks}) : position locale, état (non vide), NBT
 * complet de sa block entity ({@code saveWithFullMetadata}, position quelconque : la block entity est recréée à
 * {@link #local()}), entrée de construction (bloc incomplet ou endommagé), chacun facultatif, usure d'un bloc vanilla
 * ({@code vanillaWear}, fraction de sa résistance, 0 : intact ; ignorée pour un bloc constructible) et peinture ({@code Paint}).
 */
public record ImportedBlock(BlockPos local, BlockState state, @Nullable CompoundTag blockEntityData,
		@Nullable ConstructionState construction, float vanillaWear, int paint) {
	public ImportedBlock {
		local = local.immutable();
		vanillaWear = vanillaWear > 0.0F ? Math.min(vanillaWear, 1.0F) : 0.0F;
	}

	/** Bloc sans usure vanilla ni peinture. */
	public ImportedBlock(BlockPos local, BlockState state, @Nullable CompoundTag blockEntityData, @Nullable ConstructionState construction) {
		this(local, state, blockEntityData, construction, 0.0F, Paint.NONE);
	}
}
