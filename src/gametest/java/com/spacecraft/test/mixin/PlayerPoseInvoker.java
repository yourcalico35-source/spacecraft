package com.spacecraft.test.mixin;

import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Invocateur des tests (sans changement de comportement) : mise à jour de la pose du joueur, que le tick de la connexion fait faire
 * ({@code ServerPlayer#doTick}, jamais appelé pour les joueurs fictifs) ; {@code HullGuardGameTests} la fait à chaque tick.
 */
@Mixin(Player.class)
public interface PlayerPoseInvoker {
	@Invoker("updatePlayerPose")
	void spacecrafttest$updatePlayerPose();
}
