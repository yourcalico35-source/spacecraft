package com.spacecraft.client.mixin;

import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.Optional;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * K3a — vie à bord (P3) : {@code moveOrInterpolateTo(Optional, Optional, Optional)} (finale, appelée par les paquets de
 * mouvement, de synchronisation et de téléportation d'entité) est ignorée pour un joueur distant attaché dont le
 * vaisseau est présent sur ce client : il est placé par {@code RemoteAttachments} avec la pose locale du vaisseau. La
 * base du codec de position reste à jour (mise à jour avant l'appel), d'où un raccord en douceur au détachement. Sans
 * le vaisseau, comportement vanilla. Aucun événement Fabric ne couvre l'interpolation. Garde : attache non nulle.
 */
@Mixin(Entity.class)
abstract class EntityClientMixin {
	@Inject(method = "moveOrInterpolateTo(Ljava/util/Optional;Ljava/util/Optional;Ljava/util/Optional;)V", at = @At("HEAD"), cancellable = true)
	private void spacecraft$ignoreVanillaMovesAboard(Optional<Vec3> position, Optional<Float> yRot, Optional<Float> xRot, CallbackInfo ci) {
		Entity self = (Entity) (Object) this;
		ShipAttachment attachment = ShipAttachable.of(self);
		if (attachment != null && !(self instanceof LocalPlayer) && self.level().isClientSide()
			&& ShipManager.get(self.level()).byId(attachment.shipId) != null) {
			ci.cancel();
		}
	}
}
