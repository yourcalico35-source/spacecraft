package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Salle médicale à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, mêmes soins, même block entity et même clic que
 * {@link MedicalRoomBlock}. On réapparaît devant sa case principale, qui est une case avant.
 */
public class LargeMedicalRoomBlock extends FootprintEntityBlock implements ConveyorConnectable {
	private final MapCodec<LargeMedicalRoomBlock> codec;

	public LargeMedicalRoomBlock(Properties properties, MultiCellSpec spec) {
		super(properties, spec);
		this.codec = simpleCodec(props -> new LargeMedicalRoomBlock(props, spec));
	}

	@Override
	protected MapCodec<LargeMedicalRoomBlock> codec() {
		return codec;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new MedicalRoomBlockEntity(pos, state);
	}

	@Override
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		InteractionResult result = MedicalRoomBlock.useStation(context, mainState, mainPos, player);
		return result != null ? result : super.useMain(context, mainState, mainPos, clickedPos, player, hitResult);
	}
}
