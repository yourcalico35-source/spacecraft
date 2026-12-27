package com.spacecraft.content.block.logic;

import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.LogicPermissions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Bloc logique orientable du lot 2 (P9_DESIGN §6.2 à §6.5) : face avant vers le joueur qui le pose, un état visuel booléen
 * ({@link #indicator()} : en cours, actif, appuyé), une block entity qui tique. Clic : son écran propre, réservé à qui peut
 * configurer le bloc ({@code LogicPermissions#mayConfigure}) ; accroupi à main vide : écran générique (nom, groupes,
 * marche/arrêt) ; sous le seuil critique : message (P4).
 */
public abstract class LogicBlock extends SEEntityBlock implements FacingRollBlock {
	protected LogicBlock(Properties properties) {
		super(properties);
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(indicator(), false));
	}

	/**
	 * Bloc à socle (bloc programmable, minuterie, contrôleur d'événements, panneau de boutons, projecteur) : posé debout, avant vers le
	 * joueur, même s'il vise le sol ou le plafond (comme {@code AutoOrientation#UPRIGHT}). Les touches de rotation gardent les 24
	 * orientations. Faux pour un bloc appliqué sur la face visée (capteur).
	 */
	protected boolean standsUpright() {
		return true;
	}

	@Override
	public Direction autoFront(BlockPlaceContext context) {
		return standsUpright() ? context.getHorizontalDirection().getOpposite() : FacingRollBlock.super.autoFront(context);
	}

	/** État visuel de la face avant (constante statique de la sous-classe). */
	protected abstract BooleanProperty indicator();

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL, indicator());
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		return openScreen(context, gridPos, player);
	}

	/** Ouvre l'écran propre du bloc si le joueur peut le configurer (refus annoncé). */
	protected static InteractionResult openScreen(GridContext context, BlockPos gridPos, Player player) {
		if (player instanceof ServerPlayer serverPlayer && context.getBlockEntity(gridPos) instanceof MenuProvider provider
			&& LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
			serverPlayer.openMenu(provider);
		}
		return InteractionResult.SUCCESS;
	}
}
