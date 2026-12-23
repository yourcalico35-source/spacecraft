package com.spacecraft.content.block;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.armor.WindowShapeBlock;
import com.spacecraft.grid.construction.BuildStage;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Fenêtre blindée : verre vanilla rendu {@link Constructible} (P4). Les faces entre deux fenêtres ne sont masquées que si
 * les deux sont complètes : sinon un squelette collé à une fenêtre laisserait voir un trou. Même règle contre une forme en vitre
 * ({@link WindowShapeBlock}), dont la face doit en plus être pleine.
 */
public class WindowBlock extends TransparentBlock implements Constructible {
	public static final MapCodec<WindowBlock> CODEC = simpleCodec(WindowBlock::new);

	public WindowBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<? extends WindowBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(BuildStage.PROPERTY);
	}

	@Override
	protected boolean skipRendering(BlockState state, BlockState neighborState, Direction direction) {
		if (WindowShapeBlock.isGlass(neighborState)) {
			return WindowShapeBlock.glassFaceHidden(state, neighborState, direction);
		}
		return super.skipRendering(state, neighborState, direction);
	}

	@Override
	protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
		return ConstructibleBehaviour.destroyProgress();
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand,
		BlockHitResult hitResult) {
		return ConstructibleBehaviour.useItemOn(stack);
	}

	@Override
	protected void onExplosionHit(BlockState state, ServerLevel level, BlockPos pos, Explosion explosion, BiConsumer<ItemStack, BlockPos> onHit) {
		if (!ConstructibleBehaviour.onExplosionHit(state, level, pos, explosion, onHit)) {
			super.onExplosionHit(state, level, pos, explosion, onHit);
		}
	}
}
