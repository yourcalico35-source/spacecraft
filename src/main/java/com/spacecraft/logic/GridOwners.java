package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Propriétaire effectif d'un bloc (P9_DESIGN §4.1) : à bord, celui du vaisseau ({@code ShipEntity#owner}, joueur qui l'a
 * assemblé) ; dans le monde, le joueur qui a posé le bloc ({@link SEBlockEntity#placer}, nom gardé à la pose). Sert aux agents automatiques
 * ({@link GridAgent} : faux joueur à son UUID) et à l'équipage ({@link Crew}). Thread du serveur.
 */
public final class GridOwners {
	private GridOwners() {
	}

	public static @Nullable UUID ownerOf(GridContext context, @Nullable SEBlockEntity blockEntity) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ship.owner();
		}
		return blockEntity == null ? null : blockEntity.placer();
	}

	/** Nom du propriétaire : enregistré avec le vaisseau, sinon celui du joueur connecté ; null s'il est inconnu. */
	public static @Nullable String ownerNameOf(GridContext context, @Nullable SEBlockEntity blockEntity) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ship.ownerName();
		}
		UUID owner = ownerOf(context, blockEntity);
		MinecraftServer server = context.level().getServer();
		ServerPlayer online = owner == null || server == null ? null : server.getPlayerList().getPlayer(owner);
		if (online != null) {
			return online.getScoreboardName();
		}
		// Hors ligne : le nom enregistré à la pose (docs/OWNERSHIP.md), sinon celui du cache des profils (Crew#teamOf).
		return owner == null || blockEntity == null ? null : blockEntity.placerName();
	}

	/** Nom de la grille : nom personnalisé du vaisseau (vide sans nom, et pour une grille du monde). */
	public static String gridName(GridContext context) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return Optional.ofNullable(ship.getCustomName()).map(Component::getString).orElse("");
		}
		return "";
	}
}
