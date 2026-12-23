package com.spacecraft.test.mixin;

import net.minecraft.client.server.IntegratedServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Interblocage du harnais des tests client à la fermeture du monde (docs/api-26.1.md, « Interblocage du harnais »).
 *
 * <p>{@code IntegratedServer#halt} confie au fil serveur le renvoi des invités, puis attend que ce soit fait. Le harnais appelle
 * {@code halt} pendant la phase « tick », où le serveur ne vide sa file qu'une fois, à la fin de son tick. Déposée après cette
 * vidange, la tâche attend le tick suivant ; or le serveur, garé dans la barrière {@code ThreadingImpl.enterPhase}, ne le commence
 * qu'une fois le client arrivé, et le client attend la tâche.
 *
 * <p>Ici le client dépose la tâche sans attendre. La suite de {@code Minecraft#disconnect} attend déjà l'arrêt du serveur en passant
 * la barrière à chaque image, et {@code MinecraftServer#stopServer} renvoie de toute façon tous les joueurs.
 */
@Mixin(IntegratedServer.class)
abstract class HarnessHaltMixin {
	@Redirect(method = "halt", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/server/IntegratedServer;executeBlocking(Ljava/lang/Runnable;)V"))
	private void spacecrafttest$haltWithoutWaiting(IntegratedServer server, Runnable removeGuests) {
		server.execute(removeGuests);
	}
}
