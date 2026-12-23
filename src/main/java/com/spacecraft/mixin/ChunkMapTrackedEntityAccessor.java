package com.spacecraft.mixin;

import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) de l'entité suivie de vanilla ({@code ChunkMap.TrackedEntity}, classe privée) : la vue
 * déportée (REMOTE_CONTROL_DESIGN, lot 3 : {@code RemoteView}) réévalue une entité pour un joueur ({@code updatePlayer}) quand l'œil de
 * sa vue change de section ou qu'il reçoit des chunks, comme vanilla le fait quand le corps bouge ({@code ChunkMap#move}). Les
 * joueurs qui la voient ({@code seenBy}) servent aux tests.
 */
@Mixin(targets = "net.minecraft.server.level.ChunkMap$TrackedEntity")
public interface ChunkMapTrackedEntityAccessor {
	@Invoker("updatePlayer")
	void spacecraft$updatePlayer(ServerPlayer player);

	@Accessor("entity")
	Entity spacecraft$entity();

	/** Connexions des joueurs qui voient l'entité (lecture seule). */
	@Accessor("seenBy")
	Set<ServerPlayerConnection> spacecraft$seenBy();
}
