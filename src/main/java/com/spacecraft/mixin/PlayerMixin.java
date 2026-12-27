package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.spacecraft.seat.SeatExits;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachmentHooks;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipWorldShapes;
import com.spacecraft.survival.SuitMotion;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C2 — vie à bord (P3).
 * <ul>
 *   <li>C2a {@code travel} (HEAD, annulable) : le joueur local attaché se déplace dans le repère du vaisseau
 *       ({@code ClientAttachment}, via {@link AttachmentHooks}) ; non attaché, il peut s'y attacher. Côté serveur, le
 *       déplacement vanilla d'un joueur attaché est annulé : sa position vient du client, validée, puis placée par le
 *       serveur. Côté serveur encore, un joueur porté par son jetpack ou en dérive en apesanteur n'est pas simulé non plus :
 *       sa vitesse serveur devient son dernier mouvement connu ({@link SuitMotion#travel} : sans cela, la chute simulée
 *       partait vers le client avec le moindre dégât). Vise {@code Player#travel} et non {@code LivingEntity#travel} :
 *       {@code Player} retouche la vitesse autour de {@code super.travel} (vol créatif, nage). Garde : client, joueur local
 *       et gestionnaire installé ; serveur, attache non nulle, puis le régime du jetpack.</li>
 *   <li>C2b {@code canPlayerFitWithinBlocksAndEntitiesWhen} : le test de changement de pose (s'accroupir sous un
 *       plafond bas) se fait contre les blocs du vaisseau et ceux du monde ({@link ShipWorldShapes}), en local. Garde :
 *       attache non nulle. Non attaché (onzième passage, M-10.3), la pose est refusée aussi si les blocs d'un vaisseau la
 *       gênent ({@link ShipEntityCollisions#poseBlocked}), puis vanilla teste le monde : sous une coque basse, il reste
 *       accroupi au lieu de se relever dans la coque.</li>
 *   <li>C2c {@code rideTick}, valeur de {@code wantsToStopRiding} (un seul appel dans {@code rideTick}, évalué côté serveur
 *       seulement) : la touche Maj ne lève pas un joueur assis à un poste, à bord ou sur une grille du monde, qui n'a aucune
 *       place de sortie libre ({@link SeatExits#mayStandUp}) ; il reste assis au lieu de finir dans un bloc. Une descente
 *       forcée ({@code stopRiding}) ne passe pas par là. Garde : Maj tenue, puis la classe ({@code ServerPlayer}) et la
 *       monture (un poste du mod).</li>
 * </ul>
 * Aucun événement Fabric ne couvre le mouvement d'un joueur, ni sa descente de monture par Maj.
 */
@Mixin(Player.class)
abstract class PlayerMixin {
	@Inject(method = "travel", at = @At("HEAD"), cancellable = true)
	private void spacecraft$travelAboard(Vec3 input, CallbackInfo ci) {
		Player self = (Player) (Object) this;
		if (self.level().isClientSide()) {
			AttachmentHooks.ClientTravelHandler handler = AttachmentHooks.client;
			if (handler != null && self.isLocalPlayer() && handler.travel(self, input)) {
				ci.cancel();
			}
		} else if (ShipAttachable.isAttached(self) || self instanceof ServerPlayer player && SuitMotion.travel(player)) {
			ci.cancel();
		}
	}

	@Inject(method = "canPlayerFitWithinBlocksAndEntitiesWhen", at = @At("HEAD"), cancellable = true)
	private void spacecraft$poseFitsAboard(Pose pose, CallbackInfoReturnable<Boolean> cir) {
		Player self = (Player) (Object) this;
		ShipAttachment attachment = ShipAttachable.of(self);
		if (attachment == null) {
			EntityDimensions dimensions = self.getDimensions(pose);
			if (ShipEntityCollisions.poseBlocked(self, dimensions.width(), dimensions.height())) {
				cir.setReturnValue(false);
			}
			return;
		}
		ShipEntity ship = ShipManager.get(self.level()).byId(attachment.shipId);
		if (ship != null) {
			EntityDimensions dimensions = self.getDimensions(pose);
			// Pas debout sous un plafond du monde : se relever y enfoncerait la tête, que le pas suivant laisserait passer.
			cir.setReturnValue(ShipLocalCollider.isFree(ship.getStorage(), new ShipWorldShapes(self.level(), ship.getTransform()),
				AttachFrames.box(dimensions.width(), dimensions.height(), attachment.actualFeet()).deflate(1.0E-7)));
		}
	}

	@ModifyExpressionValue(method = "rideTick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Player;wantsToStopRiding()Z"))
	private boolean spacecraft$stayWithoutExit(boolean wants) {
		return wants && (!((Object) this instanceof ServerPlayer player) || SeatExits.mayStandUp(player));
	}
}
