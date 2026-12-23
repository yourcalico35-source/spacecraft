package com.spacecraft.blueprint;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.logic.LogicBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.registry.ModItems;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Projecteur de plans (P9_DESIGN §9.4) : face avant vers le joueur qui le pose, {@link #ACTIVE} allumée pendant la projection.
 * Clic avec un plan écrit : le plan est copié dans le projecteur (droit de configurer le bloc exigé ; débit borné pour un joueur
 * distant, {@link BlueprintSettings#loadsPerSecond}) ; clic à main vide : son
 * écran (décalage, rotation, bilan) ; accroupi à main vide : écran générique (nom, groupes, marche/arrêt).
 */
public class ProjectorBlock extends LogicBlock {
	public static final MapCodec<ProjectorBlock> CODEC = simpleCodec(ProjectorBlock::new);
	public static final BooleanProperty ACTIVE = BooleanProperty.create("active");

	public ProjectorBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected BooleanProperty indicator() {
		return ACTIVE;
	}

	@Override
	protected MapCodec<ProjectorBlock> codec() {
		return CODEC;
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		ItemStack held = player.getMainHandItem();
		if (held.is(ModItems.BLUEPRINT) && BlueprintItem.ref(held) != null && !player.isSecondaryUseActive()) {
			if (!context.isFunctional(gridPos)) {
				ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			} else if (player instanceof ServerPlayer serverPlayer && context.getBlockEntity(gridPos) instanceof ProjectorBlockEntity projector
				&& LogicPermissions.checkConfigure(serverPlayer, context, gridPos)) {
				if (!BlueprintCapture.sharesFolder(serverPlayer)
					&& !RateLimits.tryConsume(serverPlayer, RateLimits.Channel.BLUEPRINT_LOAD, Math.max(1, BlueprintSettings.loadsPerSecond))) {
					// Joueur distant : chaque chargement peut relire et décoder un plan sur le fil du serveur.
					serverPlayer.sendOverlayMessage(Component.translatable("message.spacecraft.blueprint.load_too_fast"));
				} else {
					serverPlayer.sendOverlayMessage(projector.load(serverPlayer, BlueprintItem.ref(held)));
				}
			}
			return InteractionResult.SUCCESS;
		}
		return super.useInGrid(context, state, gridPos, player, hitResult);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new ProjectorBlockEntity(pos, state);
	}
}
