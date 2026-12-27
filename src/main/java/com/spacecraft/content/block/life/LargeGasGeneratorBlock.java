package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Générateur O2/H2 à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, mêmes valeurs, même block entity et même clic
 * que {@link GasGeneratorBlock}.
 */
public class LargeGasGeneratorBlock extends FootprintEntityBlock implements ConveyorConnectable {
	private final MapCodec<LargeGasGeneratorBlock> codec;

	public LargeGasGeneratorBlock(Properties properties, MultiCellSpec spec) {
		super(properties, spec);
		this.codec = simpleCodec(props -> new LargeGasGeneratorBlock(props, spec));
	}

	@Override
	protected MapCodec<LargeGasGeneratorBlock> codec() {
		return codec;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new GasGeneratorBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		InteractionResult result = GasGeneratorBlock.useGenerator(context, mainState, mainPos, player);
		return result != null ? result : super.useMain(context, mainState, mainPos, clickedPos, player, hitResult);
	}
}
