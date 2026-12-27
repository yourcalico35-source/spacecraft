package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.core.GasFormat;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.LogicPermissions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Moteur à hydrogène (P5_DESIGN §7.4) : source d'énergie à carburant, relié aux convoyeurs par toutes ses faces pour
 * puiser l'H2 des réservoirs. Clic droit : marche ou arrêt, avec l'état en barre d'action.
 */
public class HydrogenEngineBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	public static final MapCodec<HydrogenEngineBlock> CODEC = simpleCodec(HydrogenEngineBlock::new);

	public HydrogenEngineBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH));
	}

	@Override
	protected MapCodec<HydrogenEngineBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new HydrogenEngineBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		return useEngine(context, state, gridPos, player);
	}

	/** Clic sur un moteur à hydrogène de l'une ou l'autre taille ; {@code gridPos} porte la block entity. */
	static InteractionResult useEngine(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		// Sous son seuil critique (P4) : ni menu, ni bouteille, ni bascule ; le message dit pourquoi.
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (!(context.getBlockEntity(gridPos) instanceof HydrogenEngineBlockEntity engine)) {
			return InteractionResult.PASS;
		}
		// Basculer et lire la réserve d'hydrogène : droit de régler le bloc (docs/OWNERSHIP.md).
		if (player instanceof ServerPlayer serverPlayer && !LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
			return InteractionResult.SUCCESS;
		}
		engine.setEnabled(!engine.isEnabled());
		player.sendOverlayMessage(Component.translatable(engine.isEnabled() ? "message.spacecraft.hydrogen_engine.on" : "message.spacecraft.hydrogen_engine.off",
			PowerFormat.megawatts(engine.lastOutput()), GasFormat.litres(engine.buffer())));
		return InteractionResult.SUCCESS;
	}
}
