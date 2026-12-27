package com.spacecraft.content.block.life;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.registry.SESound;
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
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Bouche d'aération (P7_DESIGN §8.1, D9). La face avant est la sortie d'air (sa case est la graine de la pièce) ; les cinq
 * autres faces sont des accès convoyeur : la bouche est un composant du réseau de convoyeurs, d'où elle puise l'O2 des
 * réservoirs (P5). Le mode est porté par l'état de bloc ({@link #DEPRESSURIZE}). Cube plein : une paroi s'il est opérationnel.
 *
 * <p>Clic droit à main vide : état en barre d'action ; accroupi : bascule pressuriser / dépressuriser.
 */
public class AirVentBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock {
	public static final MapCodec<AirVentBlock> CODEC = simpleCodec(AirVentBlock::new);
	public static final BooleanProperty DEPRESSURIZE = BooleanProperty.create("depressurize");

	public AirVentBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(DEPRESSURIZE, false));
	}

	@Override
	protected MapCodec<AirVentBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL, DEPRESSURIZE);
	}

	/** Toutes les faces sauf la sortie d'air. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new AirVentBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (player.isShiftKeyDown()) {
			// Basculer la dépressurisation : droit de régler le bloc (docs/OWNERSHIP.md).
			if (player instanceof ServerPlayer serverPlayer && !LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
				return InteractionResult.SUCCESS;
			}
			BlockState toggled = state.cycle(DEPRESSURIZE);
			context.setBlockState(gridPos, toggled, Block.UPDATE_ALL);
			playToggle(context, gridPos, toggled);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.vent.mode_set", modeName(toggled)));
			return InteractionResult.SUCCESS;
		}
		// Lire l'état de la pièce et de la réserve : accès au bloc (docs/OWNERSHIP.md).
		if (context.getBlockEntity(gridPos) instanceof AirVentBlockEntity vent && AccessRules.checkAccess(player, context, gridPos)) {
			player.sendOverlayMessage(vent.describe(context));
		}
		return InteractionResult.SUCCESS;
	}

	/** Son de la bascule vers {@code toggled} : le même, un peu plus grave quand la bouche aspire, un peu plus aigu quand elle souffle. */
	public static void playToggle(GridContext context, BlockPos gridPos, BlockState toggled) {
		context.playSound(gridPos, SESound.AIR_VENT_TOGGLE.event(), SESound.AIR_VENT_TOGGLE.volume(),
			toggled.getValue(DEPRESSURIZE) ? SESound.VENT_INTAKE_PITCH : SESound.VENT_OUTLET_PITCH);
	}

	/** Nom du mode de la bouche (pressurisation ou dépressurisation). */
	public static Component modeName(BlockState state) {
		return Component.translatable(state.getValue(DEPRESSURIZE) ? "message.spacecraft.vent.mode.depressurize" : "message.spacecraft.vent.mode.pressurize");
	}
}
