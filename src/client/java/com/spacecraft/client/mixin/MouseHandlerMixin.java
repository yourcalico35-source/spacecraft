package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.input.PilotInputCollector;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.PassengerLook;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.suit.FreeOrientation;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.ScrollWheelHandler;
import net.minecraft.client.player.LocalPlayer;
import org.joml.Vector2i;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * M6 (P2b) et K3b (P3) — souris liée à un vaisseau. Pour le pilote aux commandes, elle pilote le tangage et le lacet du
 * vaisseau au lieu de tourner la tête du joueur (son regard suit le siège) : le déplacement, déjà mis à l'échelle de la
 * sensibilité et inversé selon les options, est transmis à {@link PilotInputCollector}. Un passager assis à un autre
 * poste ne pilote rien : elle tourne son regard libre dans le repère du siège ({@link PassengerLook}). Attaché à un
 * vaisseau, elle tourne le regard local (lacet, tangage) ; le regard monde en est dérivé à chaque image. En vol libre
 * (jetpack en apesanteur, P6 point 7), elle tourne l'orientation 3 axes dans le repère du corps, sans butée
 * ({@link FreeOrientation}). Plus ciblé qu'une injection dans {@code Entity#turn} (classe commune). Garde : le joueur
 * local est assis à un poste, en orientation libre ou attaché.
 *
 * <p>Vue déportée (REMOTE_CONTROL_DESIGN, lot 4), juste après l'orbite : pendant une session distante, la souris pilote le drone
 * comme au poste ({@link PilotInputCollector}, sensibilité divisée par le zoom de la vue), et la molette ne change pas l'emplacement
 * de la barre du corps. Garde : {@code ClientRemoteView#isViewing} (un booléen). Vue de caméra (lot 6) : la molette zoome
 * ({@code ClientCameraView#scroll}) et, assis aux commandes, la souris pilote le vaisseau du poste divisée par le zoom.
 *
 * <p>Caméra orbitale ({@code CAMERA_DESIGN.md} décision 3), avant tout le reste : touche d'orbite tenue (Alt gauche) à la
 * troisième personne du mod, la souris tourne la caméra et rien d'autre (M6, première branche : ni le regard, ni les gyroscopes,
 * ni le regard du passager) et la molette zoome (M6b : crans entiers de {@code ScrollWheelHandler} rendus nuls pour vanilla, ni
 * barre ni vitesse de vol ; les écrans reçoivent la molette avant, vanilla ne nous appelle pas alors). Garde : booléens d'activité
 * et de touche ({@link OrbitCamera#orbitHeld}).
 */
@Mixin(MouseHandler.class)
abstract class MouseHandlerMixin {
	@WrapOperation(method = "turnPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;turn(DD)V"))
	private void spacecraft$mouseSteersShip(LocalPlayer player, double xo, double yo, Operation<Void> original) {
		if (OrbitCamera.consumeMouse(xo, yo)) {
			return;
		}
		if (ClientRemoteView.isViewing()) {
			// Vue déportée (lot 4) : la souris pilote le drone, sensibilité divisée par le zoom ; la tête du corps ne tourne pas. Vue de
			// caméra depuis un poste (lot 6) : elle pilote le vaisseau du poste comme assis, divisée par le zoom de la caméra.
			if (ClientRemoteView.hasSession() || PilotView.isControlling()) {
				float zoom = ClientRemoteView.zoom();
				PilotInputCollector.addMouseTurn(xo / zoom, yo / zoom);
			}
			return;
		}
		if (PilotView.isControlling()) {
			PilotInputCollector.addMouseTurn(xo, yo);
		} else if (PilotView.isPiloting()) {
			PassengerLook.turn(xo, yo);
		} else if (!FreeOrientation.turn(player, xo, yo) && !ClientAttachment.turn(player, xo, yo)) {
			original.call(player, xo, yo);
		}
	}

	/** M6b : orbite tenue, la molette zoome la caméra ; vanilla reçoit « aucun cran ». */
	@WrapOperation(method = "onScroll", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/ScrollWheelHandler;onMouseScroll(DD)Lorg/joml/Vector2i;"))
	private Vector2i spacecraft$orbitZoom(ScrollWheelHandler handler, double x, double y, Operation<Vector2i> original) {
		Vector2i wheel = original.call(handler, x, y);
		// Vue de caméra (lot 6) : la molette zoome ({@code ClientCameraView#scroll}), avant tout le reste.
		if (wheel.y != 0 && ClientCameraView.scroll(wheel.y)) {
			return new Vector2i();
		}
		if ((wheel.x != 0 || wheel.y != 0) && (OrbitCamera.consumeScroll(wheel.y == 0 ? -wheel.x : wheel.y) || ClientRemoteView.isViewing())) {
			// Instance neuve : un autre mod qui enveloppe le même appel pourrait modifier celle qu'il reçoit. Vue déportée (lot 4) : la
			// molette ne change pas l'emplacement de la barre du corps.
			return new Vector2i();
		}
		return wheel;
	}
}
