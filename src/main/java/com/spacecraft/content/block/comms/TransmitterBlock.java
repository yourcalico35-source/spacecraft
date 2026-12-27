package com.spacecraft.content.block.comms;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.gps.TransmitterKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Émetteur GPS (balise ou antenne, P6B_DESIGN §7.2) : orientable ; clic droit : son menu (nom, portée, marche). Un
 * émetteur alimenté s'affiche dans le HUD des joueurs dans sa portée, avec son nom et sa distance.
 */
public class TransmitterBlock extends SEEntityBlock implements FacingRollBlock, Transmitter {
	private final TransmitterKind kind;
	private final MapCodec<TransmitterBlock> codec;

	public TransmitterBlock(Properties properties, TransmitterKind kind) {
		super(properties);
		this.kind = kind;
		this.codec = simpleCodec(props -> new TransmitterBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	public TransmitterKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<TransmitterBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new TransmitterBlockEntity(pos, state);
	}
}
