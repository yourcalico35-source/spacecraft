package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.logic.TimerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/** Minuterie (P9_DESIGN §6.2) : {@link #RUNNING} allume sa face avant pendant le décompte. */
public class TimerBlock extends LogicBlock {
	public static final MapCodec<TimerBlock> CODEC = simpleCodec(TimerBlock::new);
	public static final BooleanProperty RUNNING = BooleanProperty.create("running");

	public TimerBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected BooleanProperty indicator() {
		return RUNNING;
	}

	@Override
	protected MapCodec<TimerBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new TimerBlockEntity(pos, state);
	}
}
