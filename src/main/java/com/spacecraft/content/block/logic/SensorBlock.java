package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.logic.SensorBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/** Capteur (P9_DESIGN §6.3) : {@link #ACTIVE} allume sa face avant tant qu'il détecte quelque chose. */
public class SensorBlock extends LogicBlock {
	public static final MapCodec<SensorBlock> CODEC = simpleCodec(SensorBlock::new);
	public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

	public SensorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected BooleanProperty indicator() {
		return ACTIVE;
	}

	/** Sans socle : appliqué sur la face visée, l'œil vers le joueur. */
	@Override
	protected boolean standsUpright() {
		return false;
	}

	@Override
	protected MapCodec<SensorBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new SensorBlockEntity(pos, state);
	}
}
