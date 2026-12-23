package com.spacecraft.client.mixin;

import com.spacecraft.client.remote.ClientRemoteView;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * M22 (REMOTE_CONTROL_DESIGN, lot 4, étape 5) — effets d'écran du corps coupés pendant une vue déportée ({@code ScreenEffectRenderer#submit}
 * dans {@code renderLevel}, premier argument) : ni l'eau ni le feu où se trouve le corps ne sont dans la vue du drone. La main est
 * masquée plus bas, dans {@link ItemInHandRendererRemoteViewMixin} (revue du lot 4, I-4 : Iris la dessine sans passer par
 * {@code GameRenderer#renderItemInHand}). Aucun événement Fabric ne couvre ces rendus. Garde : {@code ClientRemoteView#isViewing}
 * (un booléen).
 */
@Mixin(GameRenderer.class)
abstract class GameRendererRemoteViewMixin {
	/**
	 * Effets d'écran du corps (bloc dans la tête, eau, feu), lus sur le joueur : pas dans la vue du drone. Premier argument de
	 * {@code ScreenEffectRenderer#submit} (« première personne ») mis à faux ; l'animation d'activation d'un objet reste.
	 */
	@ModifyArg(method = "renderLevel", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/renderer/ScreenEffectRenderer;submit(ZZFLnet/minecraft/client/renderer/SubmitNodeCollector;Z)V"), index = 0)
	private boolean spacecraft$noBodyScreenEffectsInRemoteView(boolean firstPerson) {
		return firstPerson && !ClientRemoteView.isViewing();
	}
}
