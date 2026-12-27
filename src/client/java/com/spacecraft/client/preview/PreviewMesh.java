package com.spacecraft.client.preview;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.PlanGrid;
import com.spacecraft.blueprint.preview.PreviewCamera;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.connected.PaintView;
import com.spacecraft.client.render.connected.PaintedPart;
import com.spacecraft.paint.Paint;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Maillage d'un plan pour l'aperçu 3D (P9_DESIGN §9.9), immuable. Construit hors du fil de rendu par {@link PreviewMeshes} : ne
 * lit que le plan (jamais modifié une fois reçu), les modèles cuits et les teintes des blocs.
 *
 * <ul>
 *   <li>Toutes les grilles du plan, parties mobiles au repos (P9_DESIGN §9.12) : chacune se lit seule, voisins et peintures compris, puis se
 *       place d'un décalage entier. Boîte et plafond de quads sont ceux du tout.</li>
 *   <li>Seuls les blocs en {@link RenderShape#MODEL} comptent : ceux qu'un rendu de block entity dessine seul manquent (accepté).</li>
 *   <li>Faces cachées retirées comme le fait le jeu entre deux blocs voisins d'une grille ({@link Block#shouldRenderFace}).</li>
 *   <li>Quads opaques (couches pleine et découpée) d'abord, translucides ensuite ({@code materialInfo().layer()}).</li>
 *   <li>Bloc peint (docs/PAINT_DESIGN.md) : dessiné comme en jeu, raccordé aux blocs peints pareil ({@link ConnectedModel}).</li>
 *   <li>Teinte du bloc quand le quad en a une (repli sur le blanc), normale géométrique (pentes d'armure bien ombrées),
 *       positions relatives au coin minimal du plan.</li>
 *   <li>Faces arrière éliminées à l'émission ({@link #emit}) : la vue est orthographique, une seule direction suffit.</li>
 *   <li>Au plus {@value #MAX_QUADS} quads : au-delà, le maillage est abandonné et la vue affiche « trop détaillé »
 *       ({@link #tooDetailed}). Le serveur borne déjà ses plans ({@code BlueprintSettings#MAX_BLOCKS}) ; ce plafond protège la
 *       mémoire et le fil de rendu du client contre un plan démesuré (serveur aux réglages élargis ou hostile).</li>
 * </ul>
 */
public final class PreviewMesh {
	/**
	 * Quads au plus d'un maillage : environ 12 Mo de tableaux, 5 ms par rendu à 10 Hz (moitié arrière omise). Un plan de 4 096
	 * blocs aux faces toutes visibles en fait 24 576.
	 */
	public static final int MAX_QUADS = 131_072;

	/** 4 coins × 3 coordonnées par quad. */
	final float[] positions;
	/** 4 coins × 2 coordonnées de texture par quad. */
	final float[] uvs;
	/** Couleur ARGB par quad. */
	final int[] colors;
	/** Normale géométrique unitaire par quad (3 flottants). */
	final float[] normals;
	/** Indice du premier quad translucide (les quads opaques le précèdent). */
	final int translucentStart;
	final float centerX;
	final float centerY;
	final float centerZ;
	/** Rayon de la sphère qui entoure la boîte du plan ({@link PreviewCamera#radius}). */
	final float radius;
	/** Maillage abandonné au-delà de {@link #MAX_QUADS} quads : vue vide, message à la place. */
	private final boolean tooDetailed;

	private PreviewMesh(float[] positions, float[] uvs, int[] colors, float[] normals, int translucentStart, BoundingBox box, boolean tooDetailed) {
		this.tooDetailed = tooDetailed;
		this.positions = positions;
		this.uvs = uvs;
		this.colors = colors;
		this.normals = normals;
		this.translucentStart = translucentStart;
		int sx = box.getXSpan();
		int sy = box.getYSpan();
		int sz = box.getZSpan();
		this.centerX = box.minX() + sx / 2.0F;
		this.centerY = box.minY() + sy / 2.0F;
		this.centerZ = box.minZ() + sz / 2.0F;
		this.radius = PreviewCamera.radius(sx, sy, sz);
	}

	public int quadCount() {
		return colors.length;
	}

	public int translucentCount() {
		return colors.length - translucentStart;
	}

	/** Le plan dépasse {@link #MAX_QUADS} quads : rien à dessiner, la vue affiche « trop détaillé ». */
	public boolean tooDetailed() {
		return tooDetailed;
	}

	/** Maillage vide à la boîte du plan (maillage impossible : la vue reste vide, le panneau reste). */
	static PreviewMesh empty(BlueprintData plan) {
		return new PreviewMesh(new float[0], new float[0], new int[0], new float[0], 0, plan.restBounds(), false);
	}

	private static PreviewMesh tooDetailed(BlueprintData plan) {
		return new PreviewMesh(new float[0], new float[0], new int[0], new float[0], 0, plan.restBounds(), true);
	}

	/** Construit le maillage du plan (n'importe quel fil) ; au-delà de {@link #MAX_QUADS} quads, un maillage « trop détaillé ». */
	static PreviewMesh build(BlueprintData plan, BlockStateModelSet models, BlockColors blockColors) {
		return build(plan, models, blockColors, MAX_QUADS);
	}

	/** Comme {@link #build(BlueprintData, BlockStateModelSet, BlockColors)}, au plus {@code maxQuads} quads (tests : plafond abaissé). */
	public static PreviewMesh build(BlueprintData plan, BlockStateModelSet models, BlockColors blockColors, int maxQuads) {
		Layer opaque = new Layer();
		Layer translucent = new Layer();
		boolean fits = true;
		for (int index = 0; index <= plan.parts().size() && fits; index++) {
			fits = add(plan.grid(index), plan.restOffset(index), models, blockColors, maxQuads, opaque, translucent);
		}
		if (!fits) {
			return tooDetailed(plan);
		}
		int translucentStart = opaque.colors.size();
		opaque.append(translucent);
		float[] positions = opaque.positions.toFloatArray();
		return new PreviewMesh(positions, opaque.uvs.toFloatArray(), opaque.colors.toIntArray(), geometricNormals(positions, opaque.facings),
			translucentStart, plan.restBounds(), false);
	}

	/** Ajoute une grille du plan, décalée de {@code offset} ; faux dès que le tout dépasse {@code maxQuads} quads. */
	private static boolean add(PlanGrid grid, BlockPos offset, BlockStateModelSet models, BlockColors blockColors, int maxQuads, Layer opaque,
			Layer translucent) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		Direction[] directions = Direction.values();
		BlockState[] neighbours = new BlockState[directions.length];
		boolean[] over = new boolean[1];
		GridView painted = grid.hasPaint() ? new GridView(grid) : null;
		grid.forEachBlock((x, y, z, state) -> {
			if (over[0] || state.getRenderShape() != RenderShape.MODEL) {
				return;
			}
			if (opaque.colors.size() + translucent.colors.size() > maxQuads) {
				over[0] = true;
				return;
			}
			for (Direction direction : directions) {
				neighbours[direction.ordinal()] = grid.getBlockState(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ());
			}
			int px = x + offset.getX();
			int py = y + offset.getY();
			int pz = z + offset.getZ();
			parts.clear();
			BlockStateModel model = models.get(state);
			if (painted != null && Paint.isPainted(grid.getPaint(x, y, z)) && model instanceof ConnectedModel connected) {
				if (connected.resolve(painted, new BlockPos(x, y, z), state) instanceof PaintedPart part) {
					for (Direction direction : directions) {
						for (BakedQuad quad : part.getQuads(direction)) {
							put(quad, px, py, pz, part.color(quad), opaque, translucent);
						}
					}
					for (BakedQuad quad : part.getQuads(null)) {
						put(quad, px, py, pz, part.color(quad), opaque, translucent);
					}
				}
				return;
			}
			model.collectParts(RandomSource.create(42L), parts);
			for (BlockStateModelPart part : parts) {
				for (BakedQuad quad : part.getQuads(null)) {
					put(quad, px, py, pz, tint(quad, state, blockColors), opaque, translucent);
				}
				for (Direction direction : directions) {
					if (!Block.shouldRenderFace(state, neighbours[direction.ordinal()], direction)) {
						continue;
					}
					for (BakedQuad quad : part.getQuads(direction)) {
						put(quad, px, py, pz, tint(quad, state, blockColors), opaque, translucent);
					}
				}
			}
		});
		return !over[0] && opaque.colors.size() + translucent.colors.size() <= maxQuads;
	}

	/** Quads en cours de construction d'une couche. */
	private static final class Layer {
		final FloatArrayList positions = new FloatArrayList();
		final FloatArrayList uvs = new FloatArrayList();
		final IntArrayList colors = new IntArrayList();
		/** Direction du quad (ordinal), pour orienter la normale géométrique. */
		final IntArrayList facings = new IntArrayList();

		void append(Layer other) {
			positions.addAll(other.positions);
			uvs.addAll(other.uvs);
			colors.addAll(other.colors);
			facings.addAll(other.facings);
		}
	}

	private static void put(BakedQuad quad, int x, int y, int z, int color, Layer opaque, Layer translucent) {
		Layer layer = quad.materialInfo().layer() == ChunkSectionLayer.TRANSLUCENT ? translucent : opaque;
		for (int corner = 0; corner < 4; corner++) {
			Vector3fc p = quad.position(corner);
			layer.positions.add(x + p.x());
			layer.positions.add(y + p.y());
			layer.positions.add(z + p.z());
			long uv = quad.packedUV(corner);
			layer.uvs.add(UVPair.unpackU(uv));
			layer.uvs.add(UVPair.unpackV(uv));
		}
		layer.colors.add(color);
		layer.facings.add(quad.direction().ordinal());
	}

	/** Couleur du quad : teinte du bloc si le quad en a une et qu'elle se calcule sans le monde, sinon blanc opaque. */
	private static int tint(BakedQuad quad, BlockState state, BlockColors blockColors) {
		int index = quad.materialInfo().tintIndex();
		if (index < 0) {
			return 0xFFFFFFFF;
		}
		try {
			BlockTintSource source = blockColors.getTintSource(state, index);
			return source == null ? 0xFFFFFFFF : 0xFF000000 | source.color(state);
		} catch (RuntimeException e) {
			return 0xFFFFFFFF;
		}
	}

	/**
	 * Normales géométriques (produit vectoriel des deux diagonales), orientées du côté de la face du quad ; la normale de la face
	 * pour un quad dégénéré (comme {@code HologramMesh}).
	 */
	private static float[] geometricNormals(float[] positions, IntArrayList facings) {
		Direction[] directions = Direction.values();
		float[] normals = new float[facings.size() * 3];
		for (int quad = 0; quad < facings.size(); quad++) {
			Direction facing = directions[facings.getInt(quad)];
			int o = quad * 12;
			float ax = positions[o + 6] - positions[o], ay = positions[o + 7] - positions[o + 1], az = positions[o + 8] - positions[o + 2];
			float bx = positions[o + 9] - positions[o + 3], by = positions[o + 10] - positions[o + 4], bz = positions[o + 11] - positions[o + 5];
			float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
			float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
			if (length < 1.0e-6F) {
				nx = facing.getStepX();
				ny = facing.getStepY();
				nz = facing.getStepZ();
			} else {
				float sign = nx * facing.getStepX() + ny * facing.getStepY() + nz * facing.getStepZ() < 0.0F ? -1.0F : 1.0F;
				nx *= sign / length;
				ny *= sign / length;
				nz *= sign / length;
			}
			normals[quad * 3] = nx;
			normals[quad * 3 + 1] = ny;
			normals[quad * 3 + 2] = nz;
		}
		return normals;
	}

	/**
	 * Émet les quads opaques ({@code translucent} faux) ou translucides, sauf ceux qui tournent le dos à la vue : {@code (vx, vy,
	 * vz)} est la direction vers l'observateur dans le repère du maillage. Renvoie le nombre de quads émis.
	 */
	int emit(PoseStack.Pose pose, VertexConsumer buffer, boolean translucent, float vx, float vy, float vz) {
		Matrix4f matrix = pose.pose();
		Vector3f point = new Vector3f();
		Vector3f normal = new Vector3f();
		int from = translucent ? translucentStart : 0;
		int to = translucent ? colors.length : translucentStart;
		int emitted = 0;
		for (int quad = from; quad < to; quad++) {
			float nx = normals[quad * 3], ny = normals[quad * 3 + 1], nz = normals[quad * 3 + 2];
			if (nx * vx + ny * vy + nz * vz <= 0.0F) {
				continue;
			}
			emitted++;
			pose.transformNormal(nx, ny, nz, normal);
			int color = colors[quad];
			for (int corner = 0; corner < 4; corner++) {
				int v = quad * 4 + corner;
				matrix.transformPosition(positions[v * 3], positions[v * 3 + 1], positions[v * 3 + 2], point);
				buffer.addVertex(point.x(), point.y(), point.z(), color, uvs[v * 2], uvs[v * 2 + 1], OverlayTexture.NO_OVERLAY,
					LightCoordsUtil.FULL_BRIGHT, normal.x(), normal.y(), normal.z());
			}
		}
		return emitted;
	}

	/** Vue « niveau » d'une grille du plan, le minimum pour raccorder ses blocs peints : états et peintures, sans lumière ni biome. */
	private record GridView(PlanGrid grid) implements BlockAndTintGetter, PaintView {
		@Override
		public BlockState getBlockState(BlockPos pos) {
			return grid.getBlockState(pos);
		}

		@Override
		public int paint(BlockPos pos) {
			return grid.getPaint(pos);
		}

		@Override
		public boolean painted() {
			return true;
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return getBlockState(pos).getFluidState();
		}

		@Override
		public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
			return null;
		}

		@Override
		public LevelLightEngine getLightEngine() {
			return LevelLightEngine.EMPTY;
		}

		@Override
		public CardinalLighting cardinalLighting() {
			return CardinalLighting.DEFAULT;
		}

		@Override
		public int getBlockTint(BlockPos pos, ColorResolver color) {
			return -1;
		}

		@Override
		public int getHeight() {
			return grid.bounds().getYSpan();
		}

		@Override
		public int getMinY() {
			return grid.bounds().minY();
		}
	}
}
