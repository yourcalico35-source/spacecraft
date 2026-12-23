package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.logic.EventControllerBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/** Contrôleur d'événements (P9_DESIGN §6.4) : {@link #ACTIVE} allume sa face avant tant que la condition est remplie. */
public class EventControllerBlock extends LogicBlock {
	public static final MapCodec<EventControllerBlock> CODEC = simpleCodec(EventControllerBlock::new);
	public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

	public EventControllerBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected BooleanProperty indicator() {
		return ACTIVE;
	}

	@Override
	protected MapCodec<EventControllerBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new EventControllerBlockEntity(pos, state);
	}
}
