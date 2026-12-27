package com.spacecraft.client.projection;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Maillage d'un hologramme de projection (P9_DESIGN §9.4), immuable : quads des modèles <b>complets</b> des cases montrées
 * (comme l'aperçu fantôme de l'outil de construction, P4), en coordonnées relatives à {@link #origin} (position de grille
 * du projecteur : flottants petits, monde comme vaisseau), teintés par sorte de case (à construire, en attente d'appui,
 * indicative, en conflit, partie mobile sans tête), et arêtes des cases en conflit et des blocs en trop. Les faces entre deux cases pleines montrées,
 * ou contre un bloc réel opaque, sont retirées à la construction ({@link Cell#cullMask}).
 *
 * <p>Construit sur un fil de maillage des vaisseaux (P8 F1) à partir de cases relevées sur le fil du client
 * ({@link ClientProjections}), émis à chaque image sur le fil de rendu ({@link #emit}) ; les quads tournés à l'opposé de la
 * caméra (test exact du plan de chaque quad, normale géométrique calculée à la construction) ne sont pas émis : à peu près la
 * moitié du travail, et un hologramme plus lisible (pas de faces arrière superposées par la translucidité).
 */
final class HologramMesh {
	static final int BUILDABLE = 0;
	static final int FLOATING = 1;
	static final int INDICATIVE = 2;
	static final int CONFLICT = 3;
	/** Case d'une partie mobile qui attend sa tête, au repos. */
	static final int WAITING = 4;
	/** Couleurs (ARGB, alpha de sommet) par sorte : bleu de l'aperçu fantôme, bleu pâle, gris clair, rouge, gris. */
	private static final int[] COLORS = {0x705AA8FF, 0x385AA8FF, 0x48D8DEE6, 0x80FF4D4D, 0x8C909090};
	/** Arêtes des conflits et des blocs en trop. */
	static final int CONFLICT_EDGE = 0xE0FF4D4D;
	static final int EXTRA_EDGE = 0xE0FF9A3C;
	/** Réduction (cases à construire) ou agrandissement (conflits, qui enveloppent le bloc gênant) autour du centre de la case. */
	private static final float INSET = 0.998F;
	private static final float OUTSET = 1.004F;

	/**
	 * Case montrée.
	 *
	 * @param pos      position de grille
	 * @param state    modèle à dessiner (état prévu ; état du plan si la rotation est impossible)
	 * @param kind     {@link #BUILDABLE}, {@link #FLOATING}, {@link #INDICATIVE}, {@link #CONFLICT} ou {@link #WAITING}
	 * @param cullMask faces cachées (bit {@code 1 << Direction#ordinal()})
	 */
	record Cell(BlockPos pos, BlockState state, int kind, int cullMask) {
	}

	static final HologramMesh EMPTY = new HologramMesh(BlockPos.ZERO, new float[0], new float[0], new int[0], new byte[0], new float[0], new float[0],
		new int[0]);

	final BlockPos origin;
	private final float[] positions;
	private final float[] uvs;
	private final int[] colors;
	private final byte[] normals;
	/** Normale géométrique de chaque quad (3 flottants), orientée comme sa face. */
	private final float[] planes;
	private final float[] lines;
	private final int[] lineColors;

	private HologramMesh(BlockPos origin, float[] positions, float[] uvs, int[] colors, byte[] normals, float[] planes, float[] lines,
		int[] lineColors) {
		this.origin = origin;
		this.positions = positions;
		this.uvs = uvs;
		this.colors = colors;
		this.normals = normals;
		this.planes = planes;
		this.lines = lines;
		this.lineColors = lineColors;
	}

	int quadCount() {
		return colors.length;
	}

	int lineCount() {
		return lineColors.length;
	}

	boolean isEmpty() {
		return colors.length == 0 && lineColors.length == 0;
	}

	/** Construit le maillage (fil de maillage : ne lit que les cases et les modèles cuits). */
	static HologramMesh build(BlockPos origin, List<Cell> cells, List<BlockPos> extras, BlockStateModelSet models) {
		FloatArrayList positions = new FloatArrayList();
		FloatArrayList uvs = new FloatArrayList();
		IntArrayList colors = new IntArrayList();
		ByteArrayList normals = new ByteArrayList();
		FloatArrayList lines = new FloatArrayList();
		IntArrayList lineColors = new IntArrayList();
		List<BlockStateModelPart> parts = new ArrayList<>();
		for (Cell cell : cells) {
			float ox = cell.pos().getX() - origin.getX();
			float oy = cell.pos().getY() - origin.getY();
			float oz = cell.pos().getZ() - origin.getZ();
			float scale = cell.kind() == CONFLICT ? OUTSET : INSET;
			int color = COLORS[cell.kind()];
			BlockState state = cell.state();
			if (state.getRenderShape() == RenderShape.MODEL) {
				BlockStateModel model = models.get(state);
				parts.clear();
				model.collectParts(RandomSource.create(42L), parts);
				for (BlockStateModelPart part : parts) {
					for (BakedQuad quad : part.getQuads(null)) {
						put(quad, ox, oy, oz, scale, color, positions, uvs, colors, normals);
					}
					for (Direction direction : Direction.values()) {
						if ((cell.cullMask() & (1 << direction.ordinal())) != 0) {
							continue;
						}
						for (BakedQuad quad : part.getQuads(direction)) {
							put(quad, ox, oy, oz, scale, color, positions, uvs, colors, normals);
						}
					}
				}
			}
			if (cell.kind() == CONFLICT) {
				box(lines, lineColors, ox, oy, oz, OUTSET, CONFLICT_EDGE);
			}
		}
		for (BlockPos extra : extras) {
			box(lines, lineColors, extra.getX() - origin.getX(), extra.getY() - origin.getY(), extra.getZ() - origin.getZ(), OUTSET, EXTRA_EDGE);
		}
		float[] positionArray = positions.toFloatArray();
		byte[] normalArray = normals.toByteArray();
		float[] planes = new float[normalArray.length * 3];
		for (int quad = 0; quad < normalArray.length; quad++) {
			plane(positionArray, quad, Direction.values()[normalArray[quad]], planes);
		}
		return new HologramMesh(origin.immutable(), positionArray, uvs.toFloatArray(), colors.toIntArray(), normalArray, planes,
			lines.toFloatArray(), lineColors.toIntArray());
	}

	private static void put(BakedQuad quad, float ox, float oy, float oz, float scale, int color, FloatArrayList positions, FloatArrayList uvs,
		IntArrayList colors, ByteArrayList normals) {
		for (int corner = 0; corner < 4; corner++) {
			Vector3fc p = quad.position(corner);
			positions.add(ox + 0.5F + (p.x() - 0.5F) * scale);
			positions.add(oy + 0.5F + (p.y() - 0.5F) * scale);
			positions.add(oz + 0.5F + (p.z() - 0.5F) * scale);
			long uv = quad.packedUV(corner);
			uvs.add(UVPair.unpackU(uv));
			uvs.add(UVPair.unpackV(uv));
		}
		colors.add(color);
		normals.add((byte) quad.direction().ordinal());
	}

	/**
	 * Normale géométrique du quad {@code quad} (produit vectoriel de deux diagonales), orientée du côté de sa face
	 * {@code facing} ; la normale de la face si le quad est dégénéré.
	 */
	private static void plane(float[] positions, int quad, Direction facing, float[] planes) {
		int o = quad * 12;
		float ax = positions[o + 6] - positions[o], ay = positions[o + 7] - positions[o + 1], az = positions[o + 8] - positions[o + 2];
		float bx = positions[o + 9] - positions[o + 3], by = positions[o + 10] - positions[o + 4], bz = positions[o + 11] - positions[o + 5];
		float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
		float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (length < 1.0e-6F) {
			nx = facing.getStepX();
			ny = facing.getStepY();
			nz = facing.getStepZ();
		} else if (nx * facing.getStepX() + ny * facing.getStepY() + nz * facing.getStepZ() < 0.0F) {
			nx = -nx;
			ny = -ny;
			nz = -nz;
		}
		planes[quad * 3] = nx;
		planes[quad * 3 + 1] = ny;
		planes[quad * 3 + 2] = nz;
	}

	/** Douze arêtes d'une case agrandie de {@code scale} autour de son centre. */
	private static void box(FloatArrayList lines, IntArrayList lineColors, float ox, float oy, float oz, float scale, int color) {
		float lo = 0.5F - 0.5F * scale;
		float hi = 0.5F + 0.5F * scale;
		float[][] corners = new float[8][];
		for (int i = 0; i < 8; i++) {
			corners[i] = new float[] {ox + ((i & 1) != 0 ? hi : lo), oy + ((i & 2) != 0 ? hi : lo), oz + ((i & 4) != 0 ? hi : lo)};
		}
		int[][] edges = {{0, 1}, {2, 3}, {4, 5}, {6, 7}, {0, 2}, {1, 3}, {4, 6}, {5, 7}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
		for (int[] edge : edges) {
			float[] a = corners[edge[0]];
			float[] b = corners[edge[1]];
			lines.add(a[0]);
			lines.add(a[1]);
			lines.add(a[2]);
			lines.add(b[0]);
			lines.add(b[1]);
			lines.add(b[2]);
			lineColors.add(color);
		}
	}

	/**
	 * Quads translucides en pleine lumière (l'hologramme brille), repère de la grille déjà poussé et translaté à {@link #origin} ;
	 * renvoie le nombre de quads émis (faces arrière omises : la caméra est l'origine de l'espace de vue, ramenée dans le repère
	 * du maillage par l'inverse de la pose).
	 */
	int emit(PoseStack.Pose pose, VertexConsumer buffer) {
		Matrix4f matrix = pose.pose();
		Vector3f camera = new Matrix4f(matrix).invert().transformPosition(0.0F, 0.0F, 0.0F, new Vector3f());
		float cx = camera.x(), cy = camera.y(), cz = camera.z();
		Vector3f[] transformedNormals = new Vector3f[Direction.values().length];
		for (Direction direction : Direction.values()) {
			transformedNormals[direction.ordinal()] = pose.transformNormal(direction.getUnitVec3f(), new Vector3f());
		}
		Vector3f scratch = new Vector3f();
		int quads = colors.length;
		int emitted = 0;
		for (int quad = 0; quad < quads; quad++) {
			int o = quad * 12;
			if ((cx - positions[o]) * planes[quad * 3] + (cy - positions[o + 1]) * planes[quad * 3 + 1] + (cz - positions[o + 2]) * planes[quad * 3 + 2]
				<= 0.0F) {
				continue;
			}
			emitted++;
			Vector3f normal = transformedNormals[normals[quad]];
			int color = colors[quad];
			for (int corner = 0; corner < 4; corner++) {
				int v = quad * 4 + corner;
				matrix.transformPosition(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2], scratch);
				buffer.addVertex(scratch.x(), scratch.y(), scratch.z(), color, uvs[v * 2], uvs[v * 2 + 1], OverlayTexture.NO_OVERLAY,
					LightCoordsUtil.FULL_BRIGHT, normal.x(), normal.y(), normal.z());
			}
		}
		return emitted;
	}

	/** Arêtes (type de rendu {@code lines}). */
	void emitLines(PoseStack.Pose pose, VertexConsumer buffer, float width) {
		Vector3f normal = new Vector3f();
		for (int i = 0; i < lineColors.length; i++) {
			int o = i * 6;
			normal.set(lines[o + 3] - lines[o], lines[o + 4] - lines[o + 1], lines[o + 5] - lines[o + 2]).normalize();
			buffer.addVertex(pose, lines[o], lines[o + 1], lines[o + 2]).setColor(lineColors[i]).setNormal(pose, normal).setLineWidth(width);
			buffer.addVertex(pose, lines[o + 3], lines[o + 4], lines[o + 5]).setColor(lineColors[i]).setNormal(pose, normal).setLineWidth(width);
		}
	}
}
