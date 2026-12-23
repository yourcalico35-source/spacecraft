package com.spacecraft.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) de l'anticheat de vol vanilla (audit de sécurité du 2026-12-05, 1.H2 et 6.B6).
 * <ul>
 *   <li>{@code clientIsFloating} : état « en l'air » tiré du dernier paquet de position vanilla accepté. Pendant l'attache, les
 *       paquets vanilla passent par la branche « passager » (mixin C3a) et ne le mettent plus à jour : l'état d'avant l'attache
 *       resterait figé. Il est remis à faux à l'attache ; le compteur de vol vanilla n'a alors plus besoin d'être remis à zéro à
 *       chaque tick (le vol sans appui à bord est jugé par {@code ServerShipAttachments}).</li>
 *   <li>{@code aboveGroundTickCount} et {@code noBlocksAround} : lecture et appel pour les GameTests.</li>
 *   <li>{@code awaitingPositionFromClient} (lecture) : téléportation pas encore confirmée par le client ; le garde des coques en
 *       mouvement n'empile pas de correction tant qu'elle attend ({@code HullGuard}, 1.H2, sixième passage).</li>
 * </ul>
 */
@Mixin(ServerGamePacketListenerImpl.class)
public interface ServerGamePacketListenerImplAccessor {
	@Accessor("clientIsFloating")
	boolean spacecraft$isClientFloating();

	@Accessor("clientIsFloating")
	void spacecraft$setClientFloating(boolean floating);

	@Accessor("aboveGroundTickCount")
	int spacecraft$aboveGroundTicks();

	@Accessor("aboveGroundTickCount")
	void spacecraft$setAboveGroundTicks(int ticks);

	@Accessor("awaitingPositionFromClient")
	@Nullable Vec3 spacecraft$awaitingPosition();

	/** Cible de la téléportation en attente, déplacée sans nouvel identifiant (garde des coques, neuvième passage, I-A). */
	@Accessor("awaitingPositionFromClient")
	void spacecraft$setAwaitingPosition(@Nullable Vec3 position);

	@Invoker("noBlocksAround")
	boolean spacecraft$noBlocksAround(Entity entity);
}
