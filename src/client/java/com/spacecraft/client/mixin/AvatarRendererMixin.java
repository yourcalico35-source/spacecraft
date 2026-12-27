package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.client.suit.SeatedRendering;
import com.spacecraft.client.suit.look.ClientSuitLooks;
import com.spacecraft.client.suit.look.SuitRender;
import com.spacecraft.survival.look.SuitSlot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K10 — tenue du joueur (docs/SUIT_LOOK_DESIGN.md). La tenue elle-même est une couche ordinaire ({@code SuitLayer}, événement de Fabric)
 * et suit donc la pose finale du modèle, K7 et K9 compris ; ces injections font ce qu'aucun événement ne permet :
 *
 * <ul>
 *   <li>{@code extractRenderState} (TAIL, version {@code Avatar}) : la tenue à dessiner est photographiée avec l'état du joueur, et ce
 *       qu'elle recouvre est ôté de cette photo : armure, objet sur la tête, cape et surcouches de l'apparence. L'équipement réel n'est
 *       pas touché. Garde : une tenue activée ; un joueur invisible ou spectateur garde l'affichage normal
 *       (l'aperçu de l'écran de tenue, lui, montre toujours la tenue).</li>
 *   <li>{@code renderHand} (enveloppée) : le bras à la première personne porte la manche de la tenue, sans celle de l'apparence.</li>
 *   <li>{@code setupRotations} (TAIL) : un joueur qui vole au jetpack, en tenue ou non, penche tout entier dans le sens de son mouvement
 *       ({@link JetpackPose#lean}). Garde : donnée {@link JetpackPose#KEY}, posée par K6.</li>
 * </ul>
 */
@Mixin(AvatarRenderer.class)
abstract class AvatarRendererMixin {
	@Inject(
		method = "extractRenderState(Lnet/minecraft/world/entity/Avatar;Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;F)V",
		at = @At("TAIL"))
	private void spacecraft$wearSuit(Avatar entity, AvatarRenderState state, float partialTicks, CallbackInfo ci) {
		boolean preview = ClientSuitLooks.previewing();
		SuitRender.State suit = entity instanceof Player player && (preview || !state.isInvisible) && !state.isSpectator
			? ClientSuitLooks.renderState(player) : null;
		if (suit == null) {
			return;
		}
		// La cape de la tenue flotte comme celle de Minecraft.
		state.setData(SuitRender.KEY, suit.seen(SuitRender.CAPE_REST + state.capeLean / 2.0F + state.capeFlap,
			preview ? SuitRender.Detail.FULL : spacecraft$detail(state.distanceToCameraSq), !preview && SeatedRendering.has(entity)));
		state.headEquipment = ItemStack.EMPTY;
		state.chestEquipment = ItemStack.EMPTY;
		state.legsEquipment = ItemStack.EMPTY;
		state.feetEquipment = ItemStack.EMPTY;
		state.headItem.clear();
		state.wornHeadType = null;
		state.showCape = false;
		state.showJacket = false;
		state.showLeftSleeve = false;
		state.showRightSleeve = false;
		state.showLeftPants = false;
		state.showRightPants = false;
	}

	@Inject(
		method = "setupRotations(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;FF)V",
		at = @At("TAIL"))
	private void spacecraft$leanInFlight(AvatarRenderState state, PoseStack poseStack, float bodyRot, float entityScale, CallbackInfo ci) {
		FlightMotion.Pose flight = state.getData(JetpackPose.KEY);
		if (flight != null) {
			JetpackPose.lean(flight, poseStack);
		}
	}

	/** Détails visibles à cette distance, longue-vue et zoom des caméras du mod compris (K1 : le champ de la caméra les contient). */
	@Unique
	private static SuitRender.Detail spacecraft$detail(double distanceSq) {
		Minecraft minecraft = Minecraft.getInstance();
		return SuitRender.Detail.at(distanceSq,
			SuitRender.Detail.zoom(minecraft.options.fov().get(), minecraft.gameRenderer.mainCamera().getFov()));
	}

	@WrapMethod(method = "renderHand")
	private void spacecraft$firstPersonArm(PoseStack poseStack, SubmitNodeCollector collector, int light, Identifier skin, ModelPart arm,
		boolean hasSleeve, Operation<Void> original) {
		LocalPlayer player = Minecraft.getInstance().player;
		SuitRender.State suit = player == null || player.isInvisible() ? null : ClientSuitLooks.renderState(player);
		original.call(poseStack, collector, light, skin, arm, hasSleeve && suit == null);
		if (suit != null) {
			PlayerModel model = ((AvatarRenderer<?>) (Object) this).getModel();
			SuitSlot slot = arm == model.rightArm ? SuitSlot.RIGHT_ARM : SuitSlot.LEFT_ARM;
			SuitRender.submitSlot(arm, slot, suit, poseStack, collector, light, OverlayTexture.NO_OVERLAY);
		}
	}
}
