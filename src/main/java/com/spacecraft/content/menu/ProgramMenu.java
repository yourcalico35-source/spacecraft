package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.payload.ProgramSourcePayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import org.jspecify.annotations.Nullable;

/**
 * Menu de l'éditeur du bloc programmable (P9_DESIGN §10.3) : celui des blocs logiques (réglages par
 * {@code BlockConfigPayload}, état par {@code BlockScreenStatePayload}, construction par {@code GridTerminalPayload} pour la
 * liste des noms et groupes), plus la source enregistrée ({@link ProgramSourcePayload}), envoyée au premier tick et à chaque
 * nouvelle version (enregistrement, rechargement), jamais avec l'état périodique.
 */
public class ProgramMenu extends LogicBlockMenu {
	private final @Nullable ServerPlayer viewer;
	private int sentVersion = Integer.MIN_VALUE;

	/** Constructeur client. */
	public ProgramMenu(MenuType<?> type, int containerId, Inventory inventory) {
		this(type, containerId, inventory, null);
	}

	public ProgramMenu(MenuType<?> type, int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		super(type, containerId, inventory, target);
		this.viewer = inventory.player instanceof ServerPlayer player ? player : null;
	}

	/** Bloc édité (serveur), ou null. */
	public @Nullable ProgrammableBlockEntity program() {
		return blockEntity instanceof ProgrammableBlockEntity program ? program : null;
	}

	@Override
	public void broadcastChanges() {
		super.broadcastChanges();
		ProgrammableBlockEntity program = program();
		if (viewer != null && program != null && program.sourceVersion() != sentVersion) {
			sentVersion = program.sourceVersion();
			if (ServerPlayNetworking.canSend(viewer, ProgramSourcePayload.TYPE)) {
				ServerPlayNetworking.send(viewer, new ProgramSourcePayload(containerId, program.source()));
			}
		}
	}
}
