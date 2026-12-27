package com.spacecraft.forcefield;

import com.mojang.serialization.MapCodec;
import com.spacecraft.pressure.AirtightBlock;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Voile d'un champ de force (docs/SHIELD_FIELD_DESIGN.md, d'après l'addon « Bouclier et champ de force » de Maxou, licence MIT) : étanche
 * à l'air et à l'eau ; joueurs, objets, projectiles et vaisseaux passent au travers. Sans forme, sans objet et sans masse : posé et repris
 * par le cadre qui l'entoure ({@link ForceFieldFrameBlockEntity}), aucun outil ne le touche.
 */
public final class ForceFieldBlock extends Block implements AirtightBlock, LiquidBlockContainer {
	public static final MapCodec<ForceFieldBlock> CODEC = simpleCodec(ForceFieldBlock::new);
	/** Normale du voile. */
	public static final EnumProperty<Direction.Axis> AXIS = BlockStateProperties.AXIS;

	public ForceFieldBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(AXIS, Direction.Axis.Z));
	}

	/** Case de voile ? */
	public static boolean is(BlockState state) {
		return state.getBlock() instanceof ForceFieldBlock;
	}

	/** Case du milieu d'un voile {@code veil} : rien que du voile autour, ou de l'air. Son retrait ne peut rien détacher. */
	public static boolean isInner(Function<BlockPos, BlockState> blocks, BlockPos pos, BlockState veil) {
		for (Direction side : Direction.values()) {
			BlockState beside = blocks.apply(pos.relative(side));
			if (!beside.isAir() && !beside.equals(veil)) {
				return false;
			}
		}
		return true;
	}

	@Override
	protected MapCodec<ForceFieldBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(AXIS);
	}

	@Override
	public int airtightFaces(BlockState state) {
		return ALL_FACES;
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return Shapes.empty();
	}

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return state.setValue(AXIS, ForceFieldFrameBlock.turned(state.getValue(AXIS), rotation));
	}

	/** Sans forme, il passerait pour un bloc que l'eau emporte. */
	@Override
	protected boolean canBeReplaced(BlockState state, Fluid fluid) {
		return false;
	}

	@Override
	public boolean canPlaceLiquid(LivingEntity user, BlockGetter level, BlockPos pos, BlockState state, Fluid type) {
		return false;
	}

	@Override
	public boolean placeLiquid(LevelAccessor level, BlockPos pos, BlockState state, FluidState fluid) {
		return false;
	}

	/** Dans le monde, un voisin a changé : on vérifie un peu plus tard qu'un cadre tient encore ce voile. */
	@Override
	protected BlockState updateShape(BlockState state, LevelReader level, ScheduledTickAccess ticks, BlockPos pos, Direction side,
		BlockPos neighbourPos, BlockState neighbour, RandomSource random) {
		if (side.getAxis() != state.getValue(AXIS) && !ForceFieldPlane.holds(neighbour, state.getValue(AXIS))) {
			ticks.scheduleTick(pos, this, 60);
		}
		return super.updateShape(state, level, ticks, pos, side, neighbourPos, neighbour, random);
	}

	/** Plus tenu : toute la nappe tombe d'un coup. Son cadre la retend si le tour est encore fermé. */
	@Override
	protected void tick(BlockState state, ServerLevel level, BlockPos pos, RandomSource random) {
		for (Direction side : ForceFieldPlane.sides(state.getValue(AXIS))) {
			BlockPos next = pos.relative(side);
			if (ForceFieldFrameBlockEntity.ready(level, next) && !ForceFieldPlane.holds(level.getBlockState(next), state.getValue(AXIS))) {
				ForceFieldPlane.collapse(pos, state.getValue(AXIS), at -> ForceFieldFrameBlockEntity.ready(level, at), level::getBlockState,
					cell -> level.setBlock(cell, Blocks.AIR.defaultBlockState(), ForceFieldPlane.removeFlags(cell, at -> ForceFieldFrameBlockEntity.ready(level, at))));
				return;
			}
		}
	}
}
