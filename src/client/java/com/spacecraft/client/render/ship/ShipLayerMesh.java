package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.content.block.armor.shape.ShapeNormals;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.ARGB;
import org.joml.Matrix4f;

/**
 * Géométrie précalculée d'une couche (solide, découpée ou translucide) d'une section de vaisseau, en
 * tableaux compacts et immuables. Positions dans le repère local des blocs du vaisseau.
 *
 * <p>La couleur stockée contient l'occlusion ambiante et la teinte ; la lumière stockée est la lumière
 * « neutre » (ciel plein) issue du lissage. À l'émission on applique l'ombrage directionnel selon
 * l'orientation monde de la face et la lumière du monde échantillonnée pour la section.
 */
public final class ShipLayerMesh {
	/** Indice d'ombrage des quads sans ombrage directionnel ({@code shade=false}). */
	public static final int UNSHADED = 6;
	/**
	 * Premier indice d'ombrage des faces inclinées des formes d'armure (ARMOR_SHAPES_DESIGN, décision 3) : un quad incliné
	 * prend {@code FIRST_SHAPE_NORMAL + i}, {@code i} étant sa normale dans {@code ShapeNormals} (ombrage selon la normale).
	 */
	public static final int FIRST_SHAPE_NORMAL = 7;
	/** Nombre d'indices d'ombrage : 6 directions, {@link #UNSHADED}, puis les normales inclinées des formes. */
	public static final int SHADE_COUNT = FIRST_SHAPE_NORMAL + ShapeNormals.count();

	private final float[] positions;
	private final float[] uvs;
	private final int[] colors;
	private final int[] lights;
	private final byte[] quadShades;

	private ShipLayerMesh(float[] positions, float[] uvs, int[] colors, int[] lights, byte[] quadShades) {
		this.positions = positions;
		this.uvs = uvs;
		this.colors = colors;
		this.lights = lights;
		this.quadShades = quadShades;
	}

	public int quadCount() {
		return quadShades.length;
	}

	/** Même géométrie, au bit près (tests : maillage asynchrone identique au synchrone). */
	public boolean contentEquals(ShipLayerMesh other) {
		return java.util.Arrays.equals(positions, other.positions) && java.util.Arrays.equals(uvs, other.uvs)
			&& java.util.Arrays.equals(colors, other.colors) && java.util.Arrays.equals(lights, other.lights)
			&& java.util.Arrays.equals(quadShades, other.quadShades);
	}

	/** Mémoire des tableaux (octets, en-têtes d'objets non comptés). */
	public long memoryBytes() {
		return 4L * (positions.length + uvs.length + colors.length + lights.length) + quadShades.length;
	}

	/**
	 * Écrit les sommets (thread de rendu, plus tard dans l'image).
	 *
	 * @param worldLight lumière monde de la section ({@code LightCoordsUtil.pack(bloc, ciel)})
	 * @param shades     ombrage par direction locale (6 valeurs), {@link #UNSHADED}, puis par normale inclinée ({@link #SHADE_COUNT} valeurs)
	 */
	public void emit(Matrix4f pose, VertexConsumer buffer, int worldLight, float[] shades) {
		int worldSky = (worldLight >>> 20) & 0xF;
		int worldBlockRaw = worldLight & 0xFFFF;
		float m00 = pose.m00(), m01 = pose.m01(), m02 = pose.m02();
		float m10 = pose.m10(), m11 = pose.m11(), m12 = pose.m12();
		float m20 = pose.m20(), m21 = pose.m21(), m22 = pose.m22();
		float m30 = pose.m30(), m31 = pose.m31(), m32 = pose.m32();
		int quads = quadShades.length;
		for (int quad = 0; quad < quads; quad++) {
			float shade = shades[quadShades[quad]];
			for (int corner = 0; corner < 4; corner++) {
				int v = quad * 4 + corner;
				float x = positions[v * 3];
				float y = positions[v * 3 + 1];
				float z = positions[v * 3 + 2];
				int baked = lights[v];
				// Ciel : lumière lissée neutre × ciel du monde ; blocs : le plus fort des deux.
				int sky = ((baked >>> 16) & 0xFFFF) * worldSky / 15;
				int block = Math.max(baked & 0xFFFF, worldBlockRaw);
				buffer.addVertex(
					m00 * x + m10 * y + m20 * z + m30,
					m01 * x + m11 * y + m21 * z + m31,
					m02 * x + m12 * y + m22 * z + m32,
					ARGB.scaleRGB(colors[v], shade),
					uvs[v * 2], uvs[v * 2 + 1],
					OverlayTexture.NO_OVERLAY,
					block | sky << 16,
					0.0F, 1.0F, 0.0F);
			}
		}
	}

	/**
	 * Écrit la géométrie de contour (halo de la caméra, lot 5) pour le type de rendu {@code OUTLINE} ({@code POSITION_TEX_COLOR} :
	 * position, UV pour la découpe alpha de la texture, couleur du contour), sans lumière ni ombrage. Thread de rendu.
	 */
	public void emitOutline(Matrix4f pose, VertexConsumer buffer, int color) {
		float m00 = pose.m00(), m01 = pose.m01(), m02 = pose.m02();
		float m10 = pose.m10(), m11 = pose.m11(), m12 = pose.m12();
		float m20 = pose.m20(), m21 = pose.m21(), m22 = pose.m22();
		float m30 = pose.m30(), m31 = pose.m31(), m32 = pose.m32();
		int vertices = quadShades.length * 4;
		for (int v = 0; v < vertices; v++) {
			float x = positions[v * 3];
			float y = positions[v * 3 + 1];
			float z = positions[v * 3 + 2];
			buffer.addVertex(
				m00 * x + m10 * y + m20 * z + m30,
				m01 * x + m11 * y + m21 * z + m31,
				m02 * x + m12 * y + m22 * z + m32)
				.setUv(uvs[v * 2], uvs[v * 2 + 1])
				.setColor(color);
		}
	}

	/** Accumulateur utilisé pendant la tessellation. */
	static final class Builder {
		private final FloatArrayList positions = new FloatArrayList();
		private final FloatArrayList uvs = new FloatArrayList();
		private final IntArrayList colors = new IntArrayList();
		private final IntArrayList lights = new IntArrayList();
		private final ByteArrayList quadShades = new ByteArrayList();

		void beginQuad(int shadeIndex) {
			quadShades.add((byte) shadeIndex);
		}

		void vertex(float x, float y, float z, float u, float v, int color, int light) {
			positions.add(x);
			positions.add(y);
			positions.add(z);
			uvs.add(u);
			uvs.add(v);
			colors.add(color);
			lights.add(light);
		}

		boolean isEmpty() {
			return quadShades.isEmpty();
		}

		ShipLayerMesh build() {
			return new ShipLayerMesh(positions.toFloatArray(), uvs.toFloatArray(), colors.toIntArray(), lights.toIntArray(), quadShades.toByteArray());
		}

		void clear() {
			positions.clear();
			uvs.clear();
			colors.clear();
			lights.clear();
			quadShades.clear();
		}
	}
}
