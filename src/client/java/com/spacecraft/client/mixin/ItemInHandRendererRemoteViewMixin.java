package com.spacecraft.client.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.remote.ClientRemoteView;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M22 (REMOTE_CONTROL_DESIGN, lot 4, étape 5 ; revue du lot 4, I-4) — main et objet tenu du corps masqués pendant une vue déportée :
 * {@code ItemInHandRenderer#submitHandsWithItems} (HEAD, annulable). C'est le point commun des chemins qui dessinent la main :
 * {@code GameRenderer#renderItemInHand} en vanilla, et le {@code HandRenderer} d'Iris quand un pack de shaders est actif (ses passes
 * solide et translucide l'appellent par {@code iris$renderHandsWithCustomRenderer}, qui remet seul son état à zéro au retour ; son
 * injection RETURN, sautée ici, ne fait rien). Garde : {@code ClientRemoteView#isViewing} (un booléen).
 */
@Mixin(ItemInHandRenderer.class)
abstract class ItemInHandRendererRemoteViewMixin {
	@Inject(method = "submitHandsWithItems", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noHandInRemoteView(float frameInterp, PoseStack poseStack, SubmitNodeCollector submitNodeCollector,
			LocalPlayer player, int lightCoords, CallbackInfo ci) {
		if (ClientRemoteView.isViewing()) {
			ClientRemoteView.handsHidden++;
			ci.cancel();
		}
	}
}
