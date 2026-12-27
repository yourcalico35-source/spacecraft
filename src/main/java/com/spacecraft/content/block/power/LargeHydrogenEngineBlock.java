package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Moteur à hydrogène à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, même puissance, même block entity et même clic
 * que {@link HydrogenEngineBlock}.
 */
public class LargeHydrogenEngineBlock extends FootprintEntityBlock implements ConveyorConnectable {
	private final MapCodec<LargeHydrogenEngineBlock> codec;

	public LargeHydrogenEngineBlock(Properties properties, MultiCellSpec spec) {
		super(properties, spec);
		this.codec = simpleCodec(props -> new LargeHydrogenEngineBlock(props, spec));
	}

	@Override
	protected MapCodec<LargeHydrogenEngineBlock> codec() {
		return codec;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new HydrogenEngineBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		return HydrogenEngineBlock.useEngine(context, mainState, mainPos, player);
	}
}
