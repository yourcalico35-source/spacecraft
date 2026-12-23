package com.spacecraft.client.render.ship;

import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Instantané de rendu d'un vaisseau pour une image : pose interpolée et références vers des maillages
 * immuables (les rappels de géométrie s'exécutent plus tard dans l'image).
 */
public class ShipRenderState extends EntityRenderState {
	/** Section visible et lumière monde à lui appliquer. */
	public record VisibleSection(ShipSectionMesh mesh, int worldLight) {
	}

	/** Orientation interpolée (local → monde). */
	public final Quaternionf rotation = new Quaternionf();
	/** Centre de masse local interpolé. */
	public final Vector3f centerOfMass = new Vector3f();
	/** Ombrage directionnel par direction locale (6) + quads non ombrés ; tableau neuf à chaque image. */
	public float[] shades = new float[ShipLayerMesh.SHADE_COUNT];
	public List<VisibleSection> sections = List.of();
	/** Pièces animées extraites pour cette image ({@link ShipPartRenderers}, P9 lot S) ; vide sans rendu de pièce. */
	public List<ShipPartRenderers.Extracted<?>> parts = List.of();
	/** Maillages hérités d'un vaisseau absorbé (fusion, P8 lot G) et lumière monde de chacun, ou null. */
	public ShipMesh.@Nullable Inherited inherited;
	public int[] inheritedLights = new int[0];
	/** Pose de rendu de l'image (local → monde), pour les pièces qui élaguent elles-mêmes, ou null. */
	public @Nullable ShipTransform renderPose;
	/** Champ de vision de l'image (élagage des pièces indépendant des maillages), ou null s'il n'est pas connu. */
	public @Nullable Frustum frustum;
}
