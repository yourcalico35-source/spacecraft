package com.spacecraft.client.ship;

import com.spacecraft.projectile.StuckOrientation;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.entity.state.ArrowRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.entity.state.ThrownTridentRenderState;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;

/**
 * Rendu d'une entité attachée à un vaisseau (mixins K6 et K7) : vrais pieds, corps et tête locaux, modèle tourné par
 * l'orientation de rendu du vaisseau, sans ombre. La pose de rendu est celle du maillage du vaisseau : l'entité reste
 * collée au pont à toute fraction d'image. Éclairage : le plus fort de la lumière du monde et de la lumière interne du
 * vaisseau à la hauteur des yeux (lanternes à bord, P8 lot F3). Flèche ou trident planté (docs/PROJECTILES_DESIGN.md) : son
 * modèle n'est pas tourné par le vaisseau (pas un être vivant) ; ses angles de flèche sont ceux de sa direction locale tournée par
 * la pose de rendu.
 */
public final class AttachedRendering {
	/** Orientation de rendu du vaisseau porteur, à appliquer au modèle (autour des pieds). */
	public static final RenderStateDataKey<Quaternionf> SHIP_FRAME = RenderStateDataKey.create(() -> "spacecraft:ship_frame");

	private AttachedRendering() {
	}

	public static void apply(Entity entity, EntityRenderState state, float partialTicks) {
		ShipAttachment attachment = ShipAttachable.of(entity);
		ShipEntity ship = attachment == null ? null : ShipManager.get(entity.level()).byId(attachment.shipId);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState shipState) || Double.isNaN(shipState.playbackTick())) {
			return;
		}
		ShipTransform pose = shipState.renderTransform(partialTicks);
		Vec3 localFeet = attachment.renderFeet(partialTicks);
		Vec3 feet = pose.toWorld(localFeet);
		int internal = shipState.mesh().blockLight(Mth.floor(localFeet.x), Mth.floor(localFeet.y + entity.getEyeHeight()), Mth.floor(localFeet.z));
		if (internal > 0) {
			state.lightCoords = LightCoordsUtil.max(state.lightCoords, LightCoordsUtil.pack(internal, 0));
		}
		state.x = feet.x;
		state.y = feet.y;
		state.z = feet.z;
		state.shadowPieces.clear();
		if (state instanceof LivingEntityRenderState living) {
			float body = Mth.rotLerp(partialTicks, attachment.bodyYawO, attachment.bodyYaw);
			float head = Mth.rotLerp(partialTicks, attachment.headYawO, attachment.headYaw);
			living.bodyRot = body;
			living.yRot = Mth.wrapDegrees(head - body);
			living.xRot = Mth.lerp(partialTicks, attachment.pitchO, attachment.renderPitch);
		}
		if (state instanceof ArrowRenderState arrow) {
			Vec3 direction = stuckDirection(pose, attachment);
			arrow.yRot = StuckOrientation.yaw(direction);
			arrow.xRot = StuckOrientation.pitch(direction);
		} else if (state instanceof ThrownTridentRenderState trident) {
			Vec3 direction = stuckDirection(pose, attachment);
			trident.yRot = StuckOrientation.yaw(direction);
			trident.xRot = StuckOrientation.pitch(direction);
		}
		Quaterniondc rotation = pose.rotation();
		if (state.nameTagAttachment != null) {
			// Point d'attache de l'étiquette (au-dessus de la tête) dans le repère du vaisseau ; l'étiquette reste face caméra.
			state.nameTagAttachment = pose.toWorldDir(state.nameTagAttachment);
		}
		state.setData(SHIP_FRAME, new Quaternionf((float) rotation.x(), (float) rotation.y(), (float) rotation.z(), (float) rotation.w()));
	}

	/** Direction monde d'une flèche plantée : direction locale (sens des flèches, {@code yaw}/{@code pitch} de l'attache) tournée. */
	private static Vec3 stuckDirection(ShipTransform pose, ShipAttachment attachment) {
		return pose.toWorldDir(StuckOrientation.direction(attachment.yaw, attachment.pitch));
	}
}
