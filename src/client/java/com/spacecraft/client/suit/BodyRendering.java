package com.spacecraft.client.suit;

import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Modèle d'un joueur en orientation libre (P6, point 7), mixins K6 et K7 : le joueur local (troisième personne, vue
 * miroir) d'après {@link FreeOrientation}, les autres d'après {@link RemoteBodyOrientations}.
 *
 * <p>K6 (fin de {@code createRenderState}) : le corps vanilla est neutralisé ({@code bodyRot = 0}, tête alignée sur le
 * corps, nage annulée) ; la tête garde son tangage par rapport au corps ; la donnée {@link #BODY} porte la rotation du
 * modèle {@code corps·rotY(π)} (vanilla tourne ensuite de 180° pour {@code bodyRot = 0} : à part de tête 1 et roulis nul,
 * c'est exactement la pose vanilla) et le pivot, la hauteur d'œil ; le point d'attache de l'étiquette de nom tourne autour
 * de l'œil. K7 (dans {@code submit}, après l'orientation du vaisseau éventuelle) applique
 * {@code translate(0, pivot, 0)·rotation·translate(0, −pivot, 0)} : le modèle tourne autour de l'œil, là où sont la caméra
 * et la visée ; la boîte de collision, elle, ne tourne pas.
 *
 * <p>Posée seulement pendant l'extraction des entités du niveau ({@code LevelEntityExtraction}, garde de K6) : la poupée de
 * l'inventaire, extraite par le même appel, reste droite.
 *
 * <p>Repère : monde → rotation telle quelle (rendu vanilla/P3 si l'entité est attachée ici à un vaisseau) ; vaisseau
 * auquel l'entité est attachée ici → rotation locale, appliquée après celle du vaisseau ({@code SHIP_FRAME}) ; vaisseau
 * connu mais entité non attachée ici → pose de rendu du vaisseau ⊗ orientation locale ; vaisseau inconnu → rendu vanilla.
 */
public final class BodyRendering {
	/** Rotation du modèle et pivot (hauteur d'œil, blocs au-dessus des pieds). */
	public record BodyRender(Quaternionf rotation, float pivot) {
	}

	public static final RenderStateDataKey<BodyRender> BODY = RenderStateDataKey.create(() -> "spacecraft:body_orientation");
	private static final Quaternionf HALF_TURN = new Quaternionf().rotationY((float) Math.PI);
	/** Marge (blocs) de la sphère de culling autour de l'œil, au-delà de la boîte : bras, objet tenu, cape. */
	private static final double CULLING_MARGIN = 0.75;
	/** Données {@code BODY} posées (tests : le modèle est bien tourné pendant l'extraction du niveau). */
	public static int applied;

	private BodyRendering() {
	}

	/** Garde bon marché (K6) : un joueur dont l'orientation libre est connue de ce client. */
	public static boolean has(Entity entity) {
		if (!(entity instanceof Player)) {
			return false;
		}
		return entity == Minecraft.getInstance().player ? FreeOrientation.isActive() : RemoteBodyOrientations.has(entity);
	}

	public static void apply(Entity entity, EntityRenderState state, float partialTicks) {
		if (!(state instanceof LivingEntityRenderState living)) {
			return;
		}
		FreeOrientation.Pose pose = entity == Minecraft.getInstance().player ? FreeOrientation.modelPose()
			: RemoteBodyOrientations.pose(entity, partialTicks);
		if (pose == null) {
			return;
		}
		Quaternionf shipFrame = state.getData(AttachedRendering.SHIP_FRAME);
		Quaternionf body = bodyInRenderFrame(entity, pose, shipFrame, partialTicks);
		if (body == null) {
			return;
		}
		applyResolved(living, body, pose.headPitch(), entity.getEyeHeight());
	}

	/**
	 * Pose la donnée {@link #BODY} d'un modèle dont l'orientation dans son repère de rendu est déjà connue ({@code body} : le monde,
	 * ou le repère du vaisseau si {@code SHIP_FRAME} est posée ; non modifié) : corps vanilla neutralisé, tangage de tête relatif,
	 * étiquette tournée autour de l'œil ({@code pivot}). Utilisée par {@link #apply} et par les joueurs fantômes de la tranche
	 * voisine (P6c, étape 12), qui ne sont pas des entités du niveau.
	 */
	public static void applyResolved(LivingEntityRenderState living, Quaternionf body, float headPitch, float pivot) {
		applyResolved(living, body, 0.0F, headPitch, pivot);
	}

	/**
	 * Comme {@link #applyResolved(LivingEntityRenderState, Quaternionf, float, float)}, avec le lacet de la tête par rapport au
	 * corps ({@code headYaw}, degrés, convention de {@code LivingEntityRenderState#yRot} : positif vers la droite). Le corps assis
	 * dans le repère d'un poste ({@link SeatedRendering}) tourne la tête dans ce repère.
	 */
	public static void applyResolved(LivingEntityRenderState living, Quaternionf body, float headYaw, float headPitch, float pivot) {
		Quaternionf shipFrame = living.getData(AttachedRendering.SHIP_FRAME);
		living.bodyRot = 0.0F;
		living.yRot = headYaw;
		living.xRot = headPitch;
		if (living instanceof HumanoidRenderState humanoid) {
			humanoid.swimAmount = 0.0F;
		}
		if (living.nameTagAttachment != null) {
			living.nameTagAttachment = rotateTag(living.nameTagAttachment, body, shipFrame, pivot);
		}
		living.setData(BODY, new BodyRender(new Quaternionf(body).mul(HALF_TURN), pivot));
		applied++;
	}

	/**
	 * Boîte de culling d'un joueur en orientation libre : la boîte vanilla, plus le cube qui contient la sphère balayée par
	 * le modèle tourné autour de l'œil (rayon : la plus grande distance de l'œil à un bout de la boîte, plus une marge).
	 */
	public static AABB cullingBox(Entity entity, AABB original) {
		double eyeHeight = entity.getEyeHeight();
		double reach = Math.max(eyeHeight, entity.getBbHeight() - eyeHeight) + entity.getBbWidth() + CULLING_MARGIN;
		Vec3 eye = entity.getEyePosition();
		return original.minmax(new AABB(eye.x - reach, eye.y - reach, eye.z - reach, eye.x + reach, eye.y + reach, eye.z + reach));
	}

	/**
	 * Orientation du corps dans le repère où K7 l'applique : le monde, ou le repère local du vaisseau quand
	 * {@code SHIP_FRAME} a déjà tourné le modèle. Null : rendu vanilla (ou P3).
	 */
	private static @Nullable Quaternionf bodyInRenderFrame(Entity entity, FreeOrientation.Pose pose, @Nullable Quaternionf shipFrame,
		float partialTicks) {
		if (pose.frameShipId() < 0) {
			return shipFrame != null ? null : new Quaternionf(pose.body());
		}
		if (shipFrame != null) {
			ShipAttachment attachment = ShipAttachable.of(entity);
			return attachment != null && attachment.shipId == pose.frameShipId() ? new Quaternionf(pose.body()) : null;
		}
		ShipEntity ship = ShipManager.get(entity.level()).byId(pose.frameShipId());
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState shipState) || Double.isNaN(shipState.playbackTick())) {
			return null;
		}
		Quaterniondc rotation = shipState.renderTransform(partialTicks).rotation();
		return new Quaternionf((float) rotation.x(), (float) rotation.y(), (float) rotation.z(), (float) rotation.w()).mul(pose.body());
	}

	/** Point d'attache de l'étiquette tourné autour de l'œil (dans le repère du vaisseau si le modèle y est rendu). */
	private static Vec3 rotateTag(Vec3 attachment, Quaternionf body, @Nullable Quaternionf shipFrame, float pivot) {
		Vector3f point = new Vector3f((float) attachment.x, (float) attachment.y, (float) attachment.z);
		if (shipFrame != null) {
			point.rotate(new Quaternionf(shipFrame).conjugate());
		}
		point.sub(0.0F, pivot, 0.0F).rotate(body).add(0.0F, pivot, 0.0F);
		if (shipFrame != null) {
			point.rotate(shipFrame);
		}
		return new Vec3(point.x, point.y, point.z);
	}
}
