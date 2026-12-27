package com.spacecraft.content.block.logistics;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Grand conteneur à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, même block entity que
 * {@link CargoContainerBlock}, relié aux convoyeurs par ses seuls ports. Un entonnoir contre n'importe quelle case voit l'inventaire de la
 * case principale ({@link WorldlyContainerHolder}), comme pour un réacteur.
 */
public class LargeCargoContainerBlock extends FootprintEntityBlock implements ConveyorConnectable, CargoContainer, WorldlyContainerHolder {
	private final int rows;
	private final MapCodec<LargeCargoContainerBlock> codec;

	public LargeCargoContainerBlock(Properties properties, int rows, MultiCellSpec spec) {
		super(properties, spec);
		this.rows = rows;
		this.codec = simpleCodec(props -> new LargeCargoContainerBlock(props, rows, spec));
	}

	@Override
	protected MapCodec<LargeCargoContainerBlock> codec() {
		return codec;
	}

	@Override
	public int rows() {
		return rows;
	}

	/** Aucune logique par tick : le réseau de convoyeurs le pilote. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new CargoContainerBlockEntity(pos, state);
	}

	/** Inventaire vu par un entonnoir contre la case {@code pos} ; null : case orpheline, ou case principale dans un chunk non chargé. */
	@Override
	public @Nullable WorldlyContainer getContainer(BlockState state, LevelAccessor level, BlockPos pos) {
		if (!level.hasChunkAt(mainCell(state, pos))) {
			return null;
		}
		BlockPos main = MultiCellBlock.owner(pos, state, level::getBlockState);
		return level.getBlockEntity(main) instanceof CargoContainerBlockEntity cargo ? cargo : null;
	}
}
