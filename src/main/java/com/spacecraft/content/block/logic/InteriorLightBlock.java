package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.logic.InteriorLightBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

/**
 * Lampe intérieure (P9_DESIGN §6.6), non orientable : {@link #LIT} vaut une lumière de 15 (propriétés du bloc), posé par la
 * block entity (en marche, fonctionnelle, alimentée). Clic à main vide : écran générique de configuration.
 */
public class InteriorLightBlock extends SEEntityBlock {
	public static final MapCodec<InteriorLightBlock> CODEC = simpleCodec(InteriorLightBlock::new);
	public static final BooleanProperty LIT = BooleanProperty.create("lit");

	public InteriorLightBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(LIT, false));
	}

	/** Lumière émise par un état : 15 allumée, 0 sinon. */
	public static int lightLevel(BlockState state) {
		return state.hasProperty(LIT) && state.getValue(LIT) ? 15 : 0;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(LIT);
	}

	@Override
	protected MapCodec<InteriorLightBlock> codec() {
		return CODEC;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new InteriorLightBlockEntity(pos, state);
	}
}
