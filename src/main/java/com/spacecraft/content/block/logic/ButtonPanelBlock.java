package com.spacecraft.content.block.logic;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.ButtonPanelLayout;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Panneau de boutons (P9_DESIGN §6.5) : quatre boutons sur la face avant, là où le modèle les dessine
 * ({@link ButtonPanelLayout}). Clic : le bouton visé (point d'impact moins le coin du bloc, dans le repère de la grille :
 * monde, ou local à bord comme le construit {@code ShipInteractionService}) ; ailleurs sur le panneau, rien. Accroupi : son
 * écran de configuration (libellés, listes, « utilisable par tous »), réservé à qui peut configurer le bloc.
 * {@link #PRESSED} allume un instant le bouton {@link #BUTTON} (seul : une texture par bouton).
 */
public class ButtonPanelBlock extends LogicBlock {
	public static final MapCodec<ButtonPanelBlock> CODEC = simpleCodec(ButtonPanelBlock::new);
	public static final BooleanProperty PRESSED = BooleanProperty.create("pressed");
	/** Dernier bouton appuyé (0 à 3), celui qu'allume {@link #PRESSED}. */
	public static final IntegerProperty BUTTON = IntegerProperty.create("button", 0, ButtonPanelLayout.BUTTONS - 1);

	public ButtonPanelBlock(Properties properties) {
		super(properties);
		registerDefaultState(defaultBlockState().setValue(BUTTON, 0));
	}

	@Override
	protected BooleanProperty indicator() {
		return PRESSED;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(BUTTON);
	}

	@Override
	protected MapCodec<ButtonPanelBlock> codec() {
		return CODEC;
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (player.isSecondaryUseActive()) {
			return openScreen(context, gridPos, player);
		}
		if (player instanceof ServerPlayer serverPlayer && context.getBlockEntity(gridPos) instanceof ButtonPanelBlockEntity panel) {
			Vec3 point = hitResult.getLocation().subtract(Vec3.atLowerCornerOf(gridPos));
			panel.press(serverPlayer, context, point.x, point.y, point.z);
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ButtonPanelBlockEntity(pos, state);
	}
}
