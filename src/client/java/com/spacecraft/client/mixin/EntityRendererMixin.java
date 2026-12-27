package com.spacecraft.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.render.LevelEntityExtraction;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.suit.BodyRendering;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.client.suit.SeatedRendering;
import com.spacecraft.ship.attach.ShipAttachable;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * K6 — vie à bord (P3) : en retour de {@code createRenderState(Entity, float)} (publique et finale), l'état de rendu d'une
 * entité attachée prend ses vrais pieds (pose de rendu du vaisseau · pieds locaux interpolés), son corps, sa tête et son
 * tangage locaux, perd son ombre (projetée sur le monde sous le vaisseau) et reçoit l'orientation du vaisseau, appliquée
 * au modèle par K7. Aucun événement Fabric n'intervient sur l'extraction ; {@code FabricRenderState} ne fait que stocker la
 * donnée. Garde : attache non nulle.
 *
 * <p>P6 (point 7), même injection : un joueur en orientation libre (jetpack en apesanteur ; le joueur local en troisième
 * personne ou les autres) reçoit son orientation 3 axes ({@link BodyRendering}), appliquée au modèle par K7 autour de
 * l'œil, après celle du vaisseau. Garde : joueur dont l'orientation libre est connue. Ces données ne sont posées que pendant
 * l'extraction des entités du niveau ({@link LevelEntityExtraction}) : la poupée de l'inventaire, extraite par le même
 * appel, reste droite (les extractions hors fenêtre sont comptées). Même cible encore : la boîte de culling d'un joueur en
 * orientation libre est élargie ({@code getBoundingBoxForCulling}).
 *
 * <p>Poste de commande (COCKPIT_L_DESIGN, lot 5), même injection : un joueur assis à un poste (vaisseau ou grille du monde) a son
 * corps rendu dans le repère du poste ({@link SeatedRendering}), par la même donnée que l'orientation libre, qu'il remplace ; sa
 * boîte de culling est élargie de même. Garde : joueur dont la monture est un poste.
 *
 * <p>Vol au jetpack (SUIT_LOOK_DESIGN §5), même injection, en dernier : un joueur debout qui vole reçoit sa pose de vol
 * ({@link JetpackPose}), appliquée au corps entier par K10 et aux membres par K9. Garde : joueur en vol, ou qui vient de se poser.
 *
 * <p>Caméra (lot 5), même cible : la cible du halo ({@link CameraHalo}, rendue brillante par M16) prend la couleur ambre
 * {@link HudPalette#AMBER} au lieu de la couleur d'équipe, seulement pendant l'extraction du niveau.
 */
@Mixin(EntityRenderer.class)
abstract class EntityRendererMixin {
	@Inject(method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
		at = @At("RETURN"))
	private void spacecraft$renderAboard(Entity entity, float partialTicks, CallbackInfoReturnable<EntityRenderState> cir) {
		if (!LevelEntityExtraction.isActive()) {
			// Poupée de l'inventaire ou autre rendu d'interface : jamais l'orientation du vaisseau, l'orientation libre ni le corps assis.
			if (ShipAttachable.isAttached(entity) || BodyRendering.has(entity) || SeatedRendering.has(entity)) {
				LevelEntityExtraction.skippedOutsideLevel++;
			}
			return;
		}
		if (ShipAttachable.isAttached(entity)) {
			AttachedRendering.apply(entity, cir.getReturnValue(), partialTicks);
		}
		if (SeatedRendering.has(entity)) {
			SeatedRendering.apply(entity, cir.getReturnValue(), partialTicks);
		} else if (BodyRendering.has(entity)) {
			BodyRendering.apply(entity, cir.getReturnValue(), partialTicks);
		}
		if (entity instanceof Player player) {
			JetpackPose.apply(player, cir.getReturnValue());
		}
	}

	/**
	 * Halo (caméra, lot 5) : contour ambre de la cible cachée. Vanilla a déjà posé {@code outlineColor} (couleur d'équipe
	 * opaque, M16 rendant l'entité brillante) ; hors de l'extraction du niveau (poupée de l'inventaire, que vanilla remet
	 * d'ailleurs à 0), rien. Garde : {@link CameraHalo#anyTarget()}.
	 */
	@Inject(method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
		at = @At("RETURN"))
	private void spacecraft$haloColor(Entity entity, float partialTicks, CallbackInfoReturnable<EntityRenderState> cir) {
		if (CameraHalo.anyTarget() && LevelEntityExtraction.isActive() && CameraHalo.isTarget(entity)) {
			EntityRenderState state = cir.getReturnValue();
			if (state.outlineColor != 0) {
				state.outlineColor = HudPalette.AMBER;
			}
		}
	}

	/**
	 * Culling (P6, point 7) : le modèle d'un joueur en orientation libre tourne autour de l'œil, hors de sa boîte non
	 * tournée (couché ou tête en bas, il disparaîtrait trop tôt au bord de l'écran) : la boîte de culling englobe aussi la
	 * sphère que le modèle peut balayer autour de l'œil. Au retour de la méthode elle-même (et non à son appel dans
	 * {@code shouldRender}) : Sodium la relit par un accesseur pour l'occlusion des sections ({@code isEntityVisible}) ;
	 * {@code LivingEntityRenderer} la redéfinit en appelant {@code super}. Garde : joueur dont l'orientation libre est connue, ou
	 * assis à un poste (corps tourné avec le poste).
	 */
	@ModifyReturnValue(method = "getBoundingBoxForCulling", at = @At("RETURN"))
	private AABB spacecraft$cullRotatedBody(AABB original, Entity entity) {
		return BodyRendering.has(entity) || SeatedRendering.has(entity) ? BodyRendering.cullingBox(entity, original) : original;
	}
}
