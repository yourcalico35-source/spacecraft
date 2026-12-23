package com.spacecraft.content.block;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.ship.interact.ShipPlaceContext;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Pente d'armure légère : escalier vanilla rendu {@link Constructible} (P4). À bord d'un vaisseau, l'état de pose ne lit
 * pas le monde (pas d'eau, forme droite) : un escalier vanilla y lirait les blocs du monde aux coordonnées locales.
 */
public class ArmorSlopeBlock extends StairBlock implements Constructible {
	public static final MapCodec<ArmorSlopeBlock> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
		BlockState.CODEC.fieldOf("base_state").forGetter(block -> block.baseState),
		propertiesCodec()
	).apply(i, ArmorSlopeBlock::new));

	public ArmorSlopeBlock(BlockState baseState, Properties properties) {
		super(baseState, properties);
	}

	@Override
	public MapCodec<? extends ArmorSlopeBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(BuildStage.PROPERTY);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		if (!(context instanceof ShipPlaceContext)) {
			return super.getStateForPlacement(context);
		}
		// Même règle que StairBlock (moitié selon la face et le point cliqués), sans lire les blocs du monde.
		Direction face = context.getClickedFace();
		boolean bottom = face != Direction.DOWN && (face == Direction.UP || context.getClickLocation().y - context.getClickedPos().getY() <= 0.5);
		return defaultBlockState()
			.setValue(FACING, context.getHorizontalDirection())
			.setValue(HALF, bottom ? Half.BOTTOM : Half.TOP)
			.setValue(SHAPE, StairsShape.STRAIGHT)
			.setValue(WATERLOGGED, false);
	}

	@Override
	protected VoxelShape getOcclusionShape(BlockState state) {
		return ConstructibleBehaviour.occlusionShape(state, () -> super.getOcclusionShape(state));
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
