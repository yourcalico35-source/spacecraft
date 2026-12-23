package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.GridInfoPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Menu d'un bloc fonctionnel. Côté serveur, il connaît sa block entity (validité, actions) et
 * envoie régulièrement au joueur le bilan électrique de la grille ; côté client, il travaille sur
 * des copies synchronisées par le mécanisme vanilla (emplacements et {@code ContainerData}).
 */
public abstract class SEMenu extends AbstractContainerMenu {
	private static final int GRID_INFO_INTERVAL = 10;

	protected final @Nullable SEBlockEntity blockEntity;
	private final @Nullable ServerPlayer serverPlayer;
	private int gridInfoCooldown;

	protected SEMenu(MenuType<?> type, int containerId, Inventory inventory, @Nullable SEBlockEntity blockEntity) {
		super(type, containerId);
		this.blockEntity = blockEntity;
		this.serverPlayer = inventory.player instanceof ServerPlayer player ? player : null;
	}

	/** Block entity du menu côté serveur (null côté client) : une station sait ainsi quels joueurs la regardent. */
	public @Nullable SEBlockEntity blockEntity() {
		return blockEntity;
	}

	/** Un joueur du niveau a-t-il l'écran de ce bloc ouvert (côté serveur) ? */
	public static boolean isOpenOn(Level level, SEBlockEntity blockEntity) {
		for (Player player : level.players()) {
			if (player.containerMenu instanceof SEMenu menu && menu.blockEntity == blockEntity) {
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean stillValid(Player player) {
		return blockEntity == null || blockEntity.stillValid(player);
	}

	@Override
	public void broadcastChanges() {
		super.broadcastChanges();
		if (serverPlayer != null && blockEntity != null && --gridInfoCooldown <= 0) {
			gridInfoCooldown = GRID_INFO_INTERVAL;
			sendGridInfo(serverPlayer, blockEntity);
		}
	}

	private void sendGridInfo(ServerPlayer player, SEBlockEntity source) {
		GridContext context = source.gridContext();
		if (context == null || !ServerPlayNetworking.canSend(player, GridInfoPayload.TYPE)) {
			return;
		}
		BlockGrid grid = context.grid();
		ServerPlayNetworking.send(player, new GridInfoPayload(containerId, grid.id(), grid.size(), grid.power().lastReport()));
	}
}
