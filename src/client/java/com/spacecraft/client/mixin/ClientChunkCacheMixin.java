package com.spacecraft.client.mixin;

import com.spacecraft.client.camera.DrawnTerrain;
import net.minecraft.client.multiplayer.ClientChunkCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Centre de la zone de chunks envoyée par le serveur, pour la caméra orbitale ({@link DrawnTerrain}). Vanilla ne le garde que dans
 * une classe interne privée. {@code ChunkMap#applyChunkTrackingView} envoie ce centre avec l'oubli des chunks quittés : c'est lui, et
 * non la position du joueur, qui dit où s'arrête la zone reçue. Lecture seule ; aucun événement Fabric.
 */
@Mixin(ClientChunkCache.class)
abstract class ClientChunkCacheMixin {
	@Inject(method = "updateViewCenter", at = @At("TAIL"))
	private void spacecraft$cameraTerrainCenter(int x, int z, CallbackInfo ci) {
		DrawnTerrain.center(x, z);
	}
}
