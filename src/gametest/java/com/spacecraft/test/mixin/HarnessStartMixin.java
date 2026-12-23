package com.spacecraft.test.mixin;

import java.util.concurrent.Phaser;
import java.util.concurrent.locks.LockSupport;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Interblocage du harnais des tests client au démarrage (docs/api-26.1.md, « Interblocage du harnais au démarrage »).
 *
 * <p>{@code runTestThread}, appelée par le client pendant son tick, remplit {@code testThread} puis lance le fil de test, qui
 * s'inscrit lui-même à la barrière. S'il tarde (PC chargé), le client passe seul la phase « test » suivante, voit un fil de test et
 * attend {@code CLIENT_SEMAPHORE} ; le fil de test, inscrit après coup, attend le client à la barrière.
 *
 * <p>Ici le client ne quitte {@code runTestThread} qu'une fois le fil de test inscrit, donc deux inscrits à la barrière : aucun
 * serveur ne tourne avant le premier essai, et le fil de test ne peut pas en repartir, sa première phase attendant le client.
 */
@Mixin(targets = "net.fabricmc.fabric.impl.client.gametest.threading.ThreadingImpl")
abstract class HarnessStartMixin {
	@Shadow
	@Final
	public static Phaser PHASER;

	@Inject(method = "runTestThread", at = @At("RETURN"))
	private static void spacecrafttest$awaitTestThread(Runnable testRunner, CallbackInfo ci) {
		while (PHASER.getRegisteredParties() < 2) {
			LockSupport.parkNanos(100_000L);
		}
	}
}
