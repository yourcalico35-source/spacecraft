package com.spacecraft.mixin;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) :
 * <ul>
 *   <li>écriture d'un chunk de terrain, celle de la sauvegarde anticipée de vanilla ({@code saveChunkIfNeeded}) sans son délai de
 *       10 s. Sert à {@code ShipSaves}, qui écrit tout de suite les blocs posés ou retirés par un assemblage ou un désassemblage, en
 *       même temps que les entités (audit de sécurité du 2026-12-05, 3.H2) ; {@code ReliefLight} y prend les chunks qui attendent
 *       leur lumière avant d'être envoyés ;</li>
 *   <li>vue déportée (REMOTE_CONTROL_DESIGN, lot 3 : {@code RemoteView}) : suivi des chunks d'un joueur recentré tout de suite
 *       ({@code updateChunkTracking}), sa distance de vue effective ({@code getPlayerViewDistance}), et les entités suivies du
 *       niveau (réévaluées pour lui par {@link ChunkMapTrackedEntityAccessor}).</li>
 * </ul>
 */
@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
	@Invoker("getVisibleChunkIfPresent")
	@Nullable ChunkHolder spacecraft$getVisibleChunkIfPresent(long key);

	@Invoker("save")
	boolean spacecraft$save(ChunkAccess chunk);

	@Invoker("updateChunkTracking")
	void spacecraft$updateChunkTracking(ServerPlayer player);

	@Invoker("getPlayerViewDistance")
	int spacecraft$getPlayerViewDistance(ServerPlayer player);

	/** Entités suivies du niveau ({@code ChunkMap.TrackedEntity}, classe privée : lues par {@link ChunkMapTrackedEntityAccessor}). */
	@Accessor("entityMap")
	Int2ObjectMap<?> spacecraft$entityMap();
}
