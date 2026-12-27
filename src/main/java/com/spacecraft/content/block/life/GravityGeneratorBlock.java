package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Générateur de gravité artificielle (P6B_DESIGN §6) : orientable, sa face avant regarde vers le « haut » du champ (posé
 * au sol face vers le haut, il tire vers le bas). Clic droit : son menu (dimensions, intensité, inclinaison, marche).
 *
 * <p>Pose automatique : toujours face vers le haut, quel que soit le regard. La règle commune (face vers le joueur) le couchait dès
 * qu'on regardait devant soi : sans effet dans une station, traction de côté à bord. Une autre orientation se choisit à l'outil de
 * construction (touches de rotation, pipette).
 */
public class GravityGeneratorBlock extends SEEntityBlock implements FacingRollBlock {
	public static final MapCodec<GravityGeneratorBlock> CODEC = simpleCodec(GravityGeneratorBlock::new);

	public GravityGeneratorBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.UP));
	}

	@Override
	protected MapCodec<GravityGeneratorBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new GravityGeneratorBlockEntity(pos, state);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), Direction.UP, context);
	}

	/** Direction du champ sans inclinaison (repère de la grille) : à l'opposé de la face avant. */
	public static Direction down(BlockState state) {
		return facing(state).getOpposite();
	}

	/** Avant du bloc, vers lequel le champ s'incline : le haut du modèle. Posé au sol, la direction où regardait le joueur. */
	public static Direction forward(BlockState state) {
		return FacingRollBlock.orientation(state).up();
	}
}
