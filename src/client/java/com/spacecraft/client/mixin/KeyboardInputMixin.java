package com.spacecraft.client.mixin;

import com.spacecraft.client.remote.ClientRemoteView;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.KeyboardInput;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * M21 (REMOTE_CONTROL_DESIGN, lot 4) — corps immobile pendant une vue déportée. {@code KeyboardInput#tick} (TAIL) : touches de
 * mouvement, saut, accroupissement et course remises à zéro ({@link Input#EMPTY}, vecteur nul). ZQSD, Espace et C pilotent le drone
 * ({@code PilotInputCollector} lit les touches elles-mêmes) ; le corps ne marche pas, ne saute pas, ne s'accroupit pas et ne descend
 * pas de sa monture (Maj rend la main). Le jetpack lit aussi ces entrées (sa commande est en outre nulle en vue déportée). Aucun
 * événement Fabric ne couvre l'entrée du joueur. Garde : {@code ClientRemoteView#isViewing} (un booléen). Après la vue, Maj seul reste
 * masqué jusqu'à la fin du tick où il est vu lâché ({@code ClientRemoteView#masksShift}, revue du lot 4, I-1) : le corps assis ne
 * descend pas de sa monture sur le Maj qui a rendu la main.
 */
@Mixin(KeyboardInput.class)
abstract class KeyboardInputMixin extends ClientInput {
	@Inject(method = "tick", at = @At("TAIL"))
	private void spacecraft$stillBodyDuringRemoteView(CallbackInfo ci) {
		if (ClientRemoteView.isViewing()) {
			keyPresses = Input.EMPTY;
			moveVector = Vec2.ZERO;
		} else if (ClientRemoteView.masksShift() && keyPresses.shift()) {
			keyPresses = new Input(keyPresses.forward(), keyPresses.backward(), keyPresses.left(), keyPresses.right(), keyPresses.jump(), false,
				keyPresses.sprint());
		}
	}
}
