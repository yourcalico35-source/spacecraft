package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Train d'atterrissage : bloc orienté dont la face avant ({@link #FACING}) est le patin. Sur un vaisseau, quand un
 * patin touche le monde et que le vaisseau est quasi immobile, celui-ci se gare (état {@code PARKED} : pose
 * figée, plus de simulation) jusqu'à ce qu'une source de force le réveille (voir {@code ShipEntity}).
 *
 * <p>À la pose, le patin regarde à l'opposé de la face sur laquelle on le colle : posé sous une coque, il
 * regarde le sol.
 */
public class LandingGearBlock extends SEBlock implements FacingRollBlock, LandingPad {
	public static final MapCodec<LandingGearBlock> CODEC = simpleCodec(LandingGearBlock::new);

	public LandingGearBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.DOWN));
	}

	@Override
	protected MapCodec<? extends LandingGearBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), context.getClickedFace(), context);
	}
}
