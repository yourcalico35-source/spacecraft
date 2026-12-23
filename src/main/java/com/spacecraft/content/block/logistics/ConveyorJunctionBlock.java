package com.spacecraft.content.block.logistics;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/** Jonction de convoyeurs : bloc plein relié par ses six faces (nœud de répartition), une fois complète (P4). */
public class ConveyorJunctionBlock extends SEBlock implements ConveyorConnectable {
	public static final MapCodec<ConveyorJunctionBlock> CODEC = simpleCodec(ConveyorJunctionBlock::new);

	public ConveyorJunctionBlock(Properties properties) {
		super(properties);
	}

	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return BuildStage.isOperational(state);
	}

	@Override
	protected MapCodec<ConveyorJunctionBlock> codec() {
		return CODEC;
	}
}
