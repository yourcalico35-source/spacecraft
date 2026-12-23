package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Gyroscope (non orientable : il agit sur les trois axes). Fait tourner le vaisseau et freine sa rotation. */
public class GyroscopeBlock extends SEEntityBlock {
	public static final MapCodec<GyroscopeBlock> CODEC = simpleCodec(GyroscopeBlock::new);

	public GyroscopeBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<GyroscopeBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new GyroscopeBlockEntity(pos, state);
	}

	/** Le contrôleur du vaisseau pilote la block entity : aucun tick propre. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	public boolean isInteractive(BlockState state) {
		return false;
	}
}
