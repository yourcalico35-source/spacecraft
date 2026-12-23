package com.spacecraft.remote;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Session distante d'un joueur (REMOTE_CONTROL_DESIGN, D1) : le joueur (UUID et identifiant d'entité), le drone (UUID et
 * identifiant d'entité de l'instance commandée), le niveau commun du corps et du drone, la commande à distance (position locale du
 * drone) et le tick de jeu du début. Aucune monture ni caméra vanilla : le corps reste où il est. Tenue par {@link RemoteSessions},
 * jamais sauvegardée.
 */
public record RemoteSession(UUID player, int playerEntityId, UUID ship, int shipEntityId, ResourceKey<Level> dimension, BlockPos remotePos,
	long startTick) {
	public RemoteSession {
		remotePos = remotePos.immutable();
	}

	/** Ticks écoulés depuis le début de la session au tick de jeu {@code gameTime}. */
	public long age(long gameTime) {
		return gameTime - startTick;
	}
}
