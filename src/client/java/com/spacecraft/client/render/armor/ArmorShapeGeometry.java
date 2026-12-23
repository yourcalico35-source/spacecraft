package com.spacecraft.client.render.armor;

import com.mojang.blaze3d.platform.Transparency;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelDebugName;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.geometry.UnbakedGeometry;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

/**
 * Cuisson d'une forme d'armure en quads vanilla (ARMOR_SHAPES_DESIGN, décision 3) :
 * <ul>
 *   <li>rotation de l'état ({@code ModelState}, quadrants x/y/z de la variante) ramenée à la rotation axiale exacte et
 *       appliquée à la géométrie partagée ({@code ShapeGeometry}), donc les mêmes sommets que la collision et la coque ;</li>
 *   <li>face posée sur le cube → {@code addCulledFace} vers sa face tournée ; face inclinée ou intérieure → non éliminée ;</li>
 *   <li>direction d'un quad = axe le plus proche de la normale (départage de {@code FaceBakery}) ; découpage et ordre des
 *       sommets de {@link ShapeQuads} (coins {@code FaceInfo} pour l'occlusion ambiante, triangles en quads dégénérés) ;</li>
 *   <li>UV calculées après rotation par projection sur le plan de cette direction (formules de {@code defaultFaceUV}) : les
 *       lignes de panneau restent alignées avec les blocs voisins ;</li>
 *   <li>transparence par face ({@code computeTransparency} sur le rectangle d'UV) : paliers partiels et squelette en découpe.</li>
 * </ul>
 */
public record ArmorShapeGeometry(ArmorShape shape) implements UnbakedGeometry {
	@Override
	public QuadCollection bake(TextureSlots textureSlots, ModelBaker baker, ModelState modelState, ModelDebugName name) {
		Material.Baked material = baker.materials().resolveSlot(textureSlots, "all", name);
		AxisRotation rotation = rotationOf(modelState.transformation().getMatrix());
		ShapeGeometry geometry = shape.geometry(ShapeOrientation.of(rotation));
		ModelBaker.Interner interner = baker.interner();
		TextureAtlasSprite sprite = material.sprite();
		QuadCollection.Builder builder = new QuadCollection.Builder();
		for (ShapeGeometry.Face face : geometry.faces()) {
			Direction direction = face.nearestDirection();
			for (double[][] quad : ShapeQuads.quads(face.vertices(), direction)) {
				BakedQuad baked = bakeQuad(quad, direction, material, sprite, interner);
				if (face.boundary() != null) {
					builder.addCulledFace(face.boundary(), baked);
				} else {
					builder.addUnculledFace(baked);
				}
			}
		}
		return builder.build();
	}

	/** Quads cuits d'une orientation (tests de parité : mêmes sommets que la géométrie tournée). */
	public static List<double[][]> quads(ArmorShape shape, ShapeOrientation orientation) {
		List<double[][]> result = new java.util.ArrayList<>();
		for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
			result.addAll(ShapeQuads.quads(face.vertices(), face.nearestDirection()));
		}
		return result;
	}

	private static BakedQuad bakeQuad(double[][] quad, Direction direction, Material.Baked material, TextureAtlasSprite sprite, ModelBaker.Interner interner) {
		Vector3f[] positions = new Vector3f[4];
		long[] uvs = new long[4];
		float minU = 1.0F, minV = 1.0F, maxU = 0.0F, maxV = 0.0F;
		for (int i = 0; i < 4; i++) {
			double[] p = quad[i];
			positions[i] = new Vector3f((float) p[0], (float) p[1], (float) p[2]);
			double[] uv = ShapeQuads.uv(p, direction);
			float u = (float) uv[0];
			float v = (float) uv[1];
			minU = Math.min(minU, u);
			maxU = Math.max(maxU, u);
			minV = Math.min(minV, v);
			maxV = Math.max(maxV, v);
			uvs[i] = UVPair.pack(sprite.getU(u), sprite.getV(v));
		}
		Transparency transparency = material.forceTranslucent() ? Transparency.TRANSLUCENT : sprite.contents().computeTransparency(minU, minV, maxU, maxV);
		BakedQuad.MaterialInfo info = interner.materialInfo(BakedQuad.MaterialInfo.of(material, transparency, -1, true, 0));
		return new BakedQuad(interner.vector(positions[0]), interner.vector(positions[1]), interner.vector(positions[2]), interner.vector(positions[3]),
			uvs[0], uvs[1], uvs[2], uvs[3], direction, info);
	}

	/** Rotation axiale de la matrice de l'état (images des vecteurs de base) ; identité si ce n'en est pas une. */
	static AxisRotation rotationOf(Matrix4fc matrix) {
		int[][] m = new int[3][3];
		for (int column = 0; column < 3; column++) {
			Vector3f image = matrix.transformDirection(new Vector3f(column == 0 ? 1 : 0, column == 1 ? 1 : 0, column == 2 ? 1 : 0));
			m[0][column] = Math.round(image.x);
			m[1][column] = Math.round(image.y);
			m[2][column] = Math.round(image.z);
		}
		AxisRotation rotation = AxisRotation.fromMatrix(m);
		return rotation == null ? AxisRotation.IDENTITY : rotation;
	}
}
