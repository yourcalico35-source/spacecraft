package com.spacecraft.shield;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.grid.GridContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Générateur de bouclier (docs/SHIELD_FIELD_DESIGN.md, d'après l'addon « Bouclier et champ de force » de Maxou, licence MIT) : une cage où
 * tourne un cœur bleu quand il est allumé. Un clic ouvre son écran, accroupi ses réglages communs.
 */
public final class ShieldGeneratorBlock extends SEEntityBlock {
	public static final MapCodec<ShieldGeneratorBlock> CODEC = simpleCodec(ShieldGeneratorBlock::new);
	/** Allumé : le cœur du modèle laisse la place à celui qui tourne. */
	public static final BooleanProperty LIT = BooleanProperty.create("lit");

	public ShieldGeneratorBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(LIT, false));
	}

	@Override
	protected MapCodec<ShieldGeneratorBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(LIT);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos) || !(context.getBlockEntity(gridPos) instanceof ShieldGeneratorBlockEntity shield)) {
			return super.useInGrid(context, state, gridPos, player, hitResult);
		}
		if (player instanceof ServerPlayer one) {
			ShieldMenu.open(one, context, shield);
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ShieldGeneratorBlockEntity(pos, state);
	}
}
