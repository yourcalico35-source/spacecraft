package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.content.block.armor.shape.ShapeNormals;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Soumission du maillage d'un vaisseau (P6c, étape 12), extraite de {@link ShipEntityRenderer} et partagée avec les vaisseaux
 * fantômes de la tranche voisine ({@code GhostShipRenderer}) : mêmes rappels de géométrie ({@code submitCustomGeometry}), mêmes
 * types de rendu « bloc en mouvement », même ombrage directionnel. Aucun état : les rappels, exécutés plus tard dans l'image, ne
 * capturent que des données immuables (maillages de section, lumières, ombrages).
 *
 * <p>Ordre attendu : {@code poseStack} déjà translaté au centre de masse (relatif à la caméra), puis {@link #pushLocalFrame}
 * (rotation, {@code −c} : repère local des blocs), {@link #submitSections}, éventuellement {@link #submitInherited}, puis
 * {@code popPose} par l'appelant. Caméra (lot 5) : {@link #submitOutline} ajoute la géométrie de contour du halo.
 */
public final class ShipMeshSubmitter {
	/** Mesure des émissions (temps, quads) : {@link ShipRenderStats#addEmit} pour les vaisseaux, compteurs propres aux fantômes. */
	@FunctionalInterface
	public interface EmitStats {
		void emitted(long nanos, int quads);
	}

	private ShipMeshSubmitter() {
	}

	/** Pousse le repère local des blocs : {@code pushPose}, rotation, {@code −centreDeMasse} (à refermer par {@code popPose}). */
	public static void pushLocalFrame(PoseStack poseStack, Quaternionf rotation, Vector3f centerOfMass) {
		poseStack.pushPose();
		poseStack.mulPose(rotation);
		poseStack.translate(-centerOfMass.x(), -centerOfMass.y(), -centerOfMass.z());
	}

	/** Sections visibles, une soumission par couche présente, repère local déjà poussé. */
	public static void submitSections(List<ShipRenderState.VisibleSection> sections, float[] shades, PoseStack poseStack,
		SubmitNodeCollector submitNodeCollector, EmitStats stats) {
		for (ChunkSectionLayer layer : ShipSectionMesh.LAYERS) {
			if (sections.stream().noneMatch(section -> section.mesh().layer(layer) != null)) {
				continue;
			}
			// Rappel exécuté plus tard dans l'image : il ne capture que des données immuables.
			submitNodeCollector.order(order(layer)).submitCustomGeometry(poseStack, renderType(layer), (pose, buffer) -> {
				long emitStart = System.nanoTime();
				int quads = 0;
				for (ShipRenderState.VisibleSection section : sections) {
					ShipLayerMesh mesh = section.mesh().layer(layer);
					if (mesh != null) {
						mesh.emit(pose.pose(), buffer, section.worldLight(), shades);
						quads += mesh.quadCount();
					}
				}
				stats.emitted(System.nanoTime() - emitStart, quads);
			});
		}
	}

	/**
	 * Maillages hérités, repère local du survivant déjà poussé : application de la fusion {@code p' = M·(p − ½) + t + ½}, ombrage
	 * des faces selon leur direction dans le survivant.
	 */
	public static void submitInherited(ShipMesh.Inherited inherited, int[] lights, float[] survivorShades, PoseStack poseStack,
		SubmitNodeCollector submitNodeCollector, EmitStats stats) {
		float[] shades = inherited.shades(survivorShades);
		List<ShipSectionMesh> meshes = inherited.sections();
		pushInheritedFrame(poseStack, inherited);
		for (ChunkSectionLayer layer : ShipSectionMesh.LAYERS) {
			if (meshes.stream().noneMatch(mesh -> mesh.layer(layer) != null)) {
				continue;
			}
			submitNodeCollector.order(order(layer)).submitCustomGeometry(poseStack, renderType(layer), (pose, buffer) -> {
				long emitStart = System.nanoTime();
				int quads = 0;
				for (int i = 0; i < meshes.size(); i++) {
					ShipLayerMesh mesh = meshes.get(i).layer(layer);
					if (mesh != null) {
						mesh.emit(pose.pose(), buffer, lights[i], shades);
						quads += mesh.quadCount();
					}
				}
				stats.emitted(System.nanoTime() - emitStart, quads);
			});
		}
		poseStack.popPose();
	}

	/** Repère local de l'absorbé dans celui du survivant : {@code p' = M·(p − ½) + t + ½} (à refermer par {@code popPose}). */
	private static void pushInheritedFrame(PoseStack poseStack, ShipMesh.Inherited inherited) {
		poseStack.pushPose();
		poseStack.translate(inherited.mapping().offset().getX() + 0.5F, inherited.mapping().offset().getY() + 0.5F,
			inherited.mapping().offset().getZ() + 0.5F);
		poseStack.mulPose(inherited.rotation());
		poseStack.translate(-0.5F, -0.5F, -0.5F);
	}

	/** Couches du contour (halo) : solide et découpée ; les vitres translucides n'y entrent pas. */
	private static final ChunkSectionLayer[] OUTLINE_LAYERS = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT};
	/** Plafond du contour : au-delà, pas de contour (coût d'une seconde émission de très grands vaisseaux). */
	public static final int OUTLINE_MAX_QUADS = 120_000;

	/** Quads des couches du contour (sections visibles et maillages hérités). */
	public static int outlineQuads(List<ShipRenderState.VisibleSection> sections, ShipMesh.@Nullable Inherited inherited) {
		int quads = 0;
		for (ChunkSectionLayer layer : OUTLINE_LAYERS) {
			for (ShipRenderState.VisibleSection section : sections) {
				ShipLayerMesh mesh = section.mesh().layer(layer);
				quads += mesh == null ? 0 : mesh.quadCount();
			}
			if (inherited != null) {
				for (ShipSectionMesh section : inherited.sections()) {
					ShipLayerMesh mesh = section.layer(layer);
					quads += mesh == null ? 0 : mesh.quadCount();
				}
			}
		}
		return quads;
	}

	/**
	 * Halo de la caméra (lot 5) : géométrie de contour du vaisseau, repère local déjà poussé. Les types « bloc en mouvement » ont
	 * {@code AFFECTS_OUTLINE} : leur {@code outline()} est le type {@code OUTLINE} de l'atlas des blocs, écrit dans la cible
	 * {@code entity_outline} (profondeur propre) que la post-chaîne vanilla détoure et fusionne sans test de profondeur.
	 * {@code CustomFeatureRenderer} n'écrit jamais dans l'{@code OutlineBufferSource} : d'où cette soumission supplémentaire,
	 * couleur portée par les sommets. À n'appeler que si l'état de rendu brille ({@code outlineColor != 0} au moment du
	 * {@code submit} : vanilla le remet à 0 quand le contour est inactif, la cible existe donc).
	 *
	 * @return quads soumis, 0 si rien à dessiner, −1 au-delà de {@link #OUTLINE_MAX_QUADS} (rien soumis)
	 */
	public static int submitOutline(List<ShipRenderState.VisibleSection> sections, ShipMesh.@Nullable Inherited inherited, int color,
		PoseStack poseStack, SubmitNodeCollector submitNodeCollector, EmitStats stats) {
		int total = outlineQuads(sections, inherited);
		if (total == 0) {
			return 0;
		}
		if (total > OUTLINE_MAX_QUADS) {
			return -1;
		}
		for (ChunkSectionLayer layer : OUTLINE_LAYERS) {
			RenderType outline = renderType(layer).outline().orElseThrow();
			if (sections.stream().anyMatch(section -> section.mesh().layer(layer) != null)) {
				submitNodeCollector.submitCustomGeometry(poseStack, outline, (pose, buffer) -> {
					long emitStart = System.nanoTime();
					int quads = 0;
					for (ShipRenderState.VisibleSection section : sections) {
						ShipLayerMesh mesh = section.mesh().layer(layer);
						if (mesh != null) {
							mesh.emitOutline(pose.pose(), buffer, color);
							quads += mesh.quadCount();
						}
					}
					stats.emitted(System.nanoTime() - emitStart, quads);
				});
			}
			if (inherited != null && inherited.sections().stream().anyMatch(mesh -> mesh.layer(layer) != null)) {
				List<ShipSectionMesh> meshes = inherited.sections();
				pushInheritedFrame(poseStack, inherited);
				submitNodeCollector.submitCustomGeometry(poseStack, outline, (pose, buffer) -> {
					long emitStart = System.nanoTime();
					int quads = 0;
					for (ShipSectionMesh section : meshes) {
						ShipLayerMesh mesh = section.layer(layer);
						if (mesh != null) {
							mesh.emitOutline(pose.pose(), buffer, color);
							quads += mesh.quadCount();
						}
					}
					stats.emitted(System.nanoTime() - emitStart, quads);
				});
				poseStack.popPose();
			}
		}
		return total;
	}

	/**
	 * Rang de dessin d'une couche : la découpée après la solide. Elle porte des images posées exactement sur un bloc plein (reflets de
	 * peinture, herbe d'un bloc d'herbe) : la dernière dessinée gagne. Au même rang, vanilla range les types de rendu dans une
	 * {@code HashMap} dont l'ordre change d'un lancement à l'autre. Les couches translucides passent après tous les rangs.
	 */
	private static int order(ChunkSectionLayer layer) {
		return layer == ChunkSectionLayer.CUTOUT ? 1 : 0;
	}

	public static RenderType renderType(ChunkSectionLayer layer) {
		return switch (layer) {
			case SOLID -> RenderTypes.solidMovingBlock();
			case CUTOUT -> RenderTypes.cutoutMovingBlock();
			case TRANSLUCENT -> RenderTypes.translucentMovingBlock();
		};
	}

	/**
	 * Ombrage directionnel de chaque face locale selon sa normale monde : identique au vanilla pour une face
	 * alignée sur un axe, mélange pondéré par les carrés des composantes sinon (pas de saut en tournant). Les faces inclinées
	 * des formes d'armure (indices {@link ShipLayerMesh#FIRST_SHAPE_NORMAL} et suivants) suivent la même formule sur leur
	 * normale : une pente à 45° vaut 0,9 au lieu de 1,0 pour un dessus, le pli se voit.
	 */
	public static float[] directionalShades(CardinalLighting lighting, Quaterniondc rotation) {
		return directionalShades(lighting, rotation, new float[ShipLayerMesh.SHADE_COUNT]);
	}

	/** Même calcul, écrit dans {@code shades} ({@link ShipLayerMesh#SHADE_COUNT} valeurs, réutilisé d'une image à l'autre). */
	public static float[] directionalShades(CardinalLighting lighting, Quaterniondc rotation, float[] shades) {
		Vector3d normal = new Vector3d();
		for (Direction direction : Direction.values()) {
			rotation.transform(normal.set(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
			shades[direction.ordinal()] = shade(lighting, normal);
		}
		shades[ShipLayerMesh.UNSHADED] = lighting.up();
		for (int i = 0; i < ShipLayerMesh.SHADE_COUNT - ShipLayerMesh.FIRST_SHAPE_NORMAL; i++) {
			rotation.transform(normal.set(ShapeNormals.x(i), ShapeNormals.y(i), ShapeNormals.z(i)));
			shades[ShipLayerMesh.FIRST_SHAPE_NORMAL + i] = shade(lighting, normal);
		}
		return shades;
	}

	/** Ombrage d'une normale unitaire monde : moyenne des ombrages vanilla des faces pondérée par les carrés des composantes. */
	private static float shade(CardinalLighting lighting, Vector3d normal) {
		double xx = normal.x * normal.x;
		double yy = normal.y * normal.y;
		double zz = normal.z * normal.z;
		return (float) (xx * (normal.x > 0 ? lighting.east() : lighting.west())
			+ yy * (normal.y > 0 ? lighting.up() : lighting.down())
			+ zz * (normal.z > 0 ? lighting.south() : lighting.north()));
	}

	/**
	 * AABB monde contenant les blocs pour toute pose interpolée entre {@code from} et {@code to} (position
	 * linéaire, orientation sphérique). Un point à la distance r du centre de masse s'écarte de la corde entre ses
	 * deux positions extrêmes d'au plus r·sin(θ/2), θ étant l'angle de rotation entre les deux poses (≤ π).
	 */
	public static AABB renderBounds(ShipTransform from, ShipTransform to, BoundingBox bounds) {
		double minX = bounds.minX(), minY = bounds.minY(), minZ = bounds.minZ();
		double maxX = bounds.maxX() + 1, maxY = bounds.maxY() + 1, maxZ = bounds.maxZ() + 1;
		AABB box = from.toWorldAabb(minX, minY, minZ, maxX, maxY, maxZ).minmax(to.toWorldAabb(minX, minY, minZ, maxX, maxY, maxZ));
		double dot = Math.min(1.0, Math.abs(from.rotation().dot(to.rotation())));
		double halfAngle = Math.acos(dot);
		if (halfAngle > 1.0e-9) {
			double radius = Math.max(farthestCorner(from.centerOfMass(), bounds), farthestCorner(to.centerOfMass(), bounds));
			box = box.inflate(radius * Math.sin(halfAngle));
		}
		return box;
	}

	/** Distance du centre de masse local au coin le plus éloigné de la boîte des blocs. */
	private static double farthestCorner(Vector3dc center, BoundingBox bounds) {
		double dx = Math.max(Math.abs(bounds.minX() - center.x()), Math.abs(bounds.maxX() + 1 - center.x()));
		double dy = Math.max(Math.abs(bounds.minY() - center.y()), Math.abs(bounds.maxY() + 1 - center.y()));
		double dz = Math.max(Math.abs(bounds.minZ() - center.z()), Math.abs(bounds.maxZ() + 1 - center.z()));
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** AABB monde d'une section, limitée aux bornes réelles du vaisseau. */
	public static AABB sectionBounds(ShipTransform pose, long key, BoundingBox bounds) {
		int ox = SectionPos.x(key) << 4;
		int oy = SectionPos.y(key) << 4;
		int oz = SectionPos.z(key) << 4;
		return pose.toWorldAabb(
			Math.max(ox, bounds.minX()), Math.max(oy, bounds.minY()), Math.max(oz, bounds.minZ()),
			Math.min(ox + 16, bounds.maxX() + 1), Math.min(oy + 16, bounds.maxY() + 1), Math.min(oz + 16, bounds.maxZ() + 1));
	}
}
