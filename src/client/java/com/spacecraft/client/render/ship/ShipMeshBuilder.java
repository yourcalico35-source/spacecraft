package com.spacecraft.client.render.ship;

import com.mojang.blaze3d.vertex.QuadInstance;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.block.BlockModelLighter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import com.spacecraft.client.render.connected.ConnectedCells;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.connected.PaintedPart;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ShapeNormals;
import com.spacecraft.content.block.ship.ThrusterTypeBlock;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.ship.storage.ShipSection;
import net.minecraft.util.ARGB;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Tessellation d'une section de vaisseau avec le moteur vanilla ({@link ModelBlockRenderer}, élimination des
 * faces cachées activée), comme {@code SectionCompiler} pour les chunks. Le {@link QuadInstance} fourni par
 * le moteur est réutilisé d'un quad à l'autre : couleur et lumière sont copiées sommet par sommet.
 *
 * <p>Hélices des propulseurs (THRUSTER_EFFECTS_DESIGN §4.2) : les quads marqués {@link ThrusterVisual#ROTOR_TINT} d'un propulseur
 * qui déclare une hélice ({@code visual().rotor() != null}, le critère même du redessin par {@code AtmosphericRotorRenderer}) sont
 * sautés (un test d'entier par quad), sauf effets coupés ({@code -Dspacecraft.thrusterEffects=false}) et maillages qui gardent
 * l'hélice fixe (vaisseaux fantômes, {@link #rotorTest}). La poussée ne change jamais le maillage.
 *
 * <p>Textures connectées ({@link ConnectedModel}) : le moteur vanilla demande ses quads au modèle sans niveau ni position ; la part
 * raccordée aux voisins est donc choisie ici, avec le même calcul que dans les chunks, et lui est remise toute faite. Un bloc dont
 * aucune face n'est visible s'arrête là. Peinture ({@link PaintedPart}) : sa couleur est appliquée ici, faces inclinées comprises.
 *
 * <p>Une instance par fil ({@link #forCurrentThread}, P8 lot F1) : le moteur de modèles est à état, et son
 * {@code BlockModelLighter} prend à la construction le cache de lumière ({@code ThreadLocal}) du fil qui le crée. Le jeu de
 * modèles est passé à chaque section (il change au rechargement des ressources).
 */
public final class ShipMeshBuilder {
	private static final ThreadLocal<ShipMeshBuilder> PER_THREAD = new ThreadLocal<>();

	private final ModelBlockRenderer blockRenderer;
	/** Même moteur, sans le test des faces cachées : {@link ConnectedModel#resolve} ne rend que des faces visibles. */
	private final ModelBlockRenderer visibleFacesRenderer;
	private final BlockColors blockColors;
	private final boolean ambientOcclusion;
	private final boolean cutoutLeaves;
	private final ShipLayerMesh.Builder[] builders = new ShipLayerMesh.Builder[ShipSectionMesh.LAYERS.length];
	private final BlockPos.MutableBlockPos getterPos = new BlockPos.MutableBlockPos();
	/** Le bloc en cours de tessellation est-il une forme d'armure (faces inclinées traitées à part) ? */
	private boolean shapeBlock;
	/** Le bloc en cours de tessellation a-t-il une hélice dont les quads marqués sont sautés ? */
	private boolean skipRotor;
	/** Part du bloc en cours s'il est peint, null sinon. */
	private @Nullable PaintedPart painted;

	private ShipMeshBuilder(BlockColors blockColors, boolean ambientOcclusion, boolean cutoutLeaves) {
		this.blockRenderer = new ModelBlockRenderer(ambientOcclusion, true, blockColors);
		this.visibleFacesRenderer = new ModelBlockRenderer(ambientOcclusion, false, blockColors);
		this.blockColors = blockColors;
		this.ambientOcclusion = ambientOcclusion;
		this.cutoutLeaves = cutoutLeaves;
		for (int i = 0; i < builders.length; i++) {
			builders[i] = new ShipLayerMesh.Builder();
		}
	}

	/** Constructeur du fil courant pour ces réglages (recréé quand ils changent). */
	static ShipMeshBuilder forCurrentThread(BlockColors blockColors, boolean ambientOcclusion, boolean cutoutLeaves) {
		ShipMeshBuilder builder = PER_THREAD.get();
		if (builder == null || builder.blockColors != blockColors || builder.ambientOcclusion != ambientOcclusion
			|| builder.cutoutLeaves != cutoutLeaves) {
			builder = new ShipMeshBuilder(blockColors, ambientOcclusion, cutoutLeaves);
			PER_THREAD.set(builder);
		}
		return builder;
	}

	/** Construit le maillage d'une section (positions dans le repère local du vaisseau). */
	ShipSectionMesh build(ShipBlockAndTintGetter getter, BlockStateModelSet modelSet, long sectionKey, ShipSection section, boolean keepRotors) {
		boolean skipRotors = !keepRotors && ThrusterEffects.enabled();
		for (ShipLayerMesh.Builder builder : builders) {
			builder.clear();
		}
		int originX = SectionPos.x(sectionKey) << 4;
		int originY = SectionPos.y(sectionKey) << 4;
		int originZ = SectionPos.z(sectionKey) << 4;
		ConnectedCells connectedCells = null;

		BlockModelLighter.enableCaching();
		try {
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						BlockState state = section.get(x, y, z);
						if (state.isAir() || state.getRenderShape() != RenderShape.MODEL) {
							continue;
						}
						int localX = originX + x, localY = originY + y, localZ = originZ + z;
						BlockPos pos = getter.toGetterPos(localX, localY, localZ, getterPos).immutable();
						BlockStateModel model = modelSet.get(state);
						ModelBlockRenderer renderer = blockRenderer;
						painted = null;
						if (model instanceof ConnectedModel connected) {
							if (connectedCells == null) {
								connectedCells = ConnectedCells.section(getter, getter.toGetterPos(originX, originY, originZ, getterPos));
							}
							BlockStateModelPart part = connected.resolve(connectedCells, pos, state);
							if (part == null) {
								continue;
							}
							painted = part instanceof PaintedPart own ? own : null;
							model = new SingleVariant(part);
							renderer = visibleFacesRenderer;
						}
						BlockQuadOutput output = ModelBlockRenderer.forceOpaque(cutoutLeaves, state) ? this::putSolid : this::putQuad;
						shapeBlock = state.getBlock() instanceof ArmorShapeBlock;
						skipRotor = skipRotors && rotorTest(state);
						renderer.tesselateBlock(output, localX, localY, localZ, getter, pos, state, model, state.getSeed(pos));
					}
				}
			}
		} finally {
			BlockModelLighter.clearCache();
			painted = null;
		}

		ShipLayerMesh[] layers = new ShipLayerMesh[builders.length];
		for (int i = 0; i < builders.length; i++) {
			layers[i] = builders[i].isEmpty() ? null : builders[i].build();
		}
		return new ShipSectionMesh(sectionKey, layers);
	}

	/** L'état est celui d'un propulseur qui déclare une hélice (ses quads marqués sont redessinés tournés à bord). */
	static boolean rotorTest(BlockState state) {
		return state.getBlock() instanceof ThrusterTypeBlock thruster && thruster.visual().rotor() != null;
	}

	private void putQuad(float x, float y, float z, BakedQuad quad, QuadInstance instance) {
		if (skipRotor && quad.materialInfo().tintIndex() == ThrusterVisual.ROTOR_TINT) {
			return;
		}
		put(builders[quad.materialInfo().layer().ordinal()], x, y, z, quad, instance, shapeBlock, painted == null ? -1 : painted.color(quad));
	}

	private void putSolid(float x, float y, float z, BakedQuad quad, QuadInstance instance) {
		if (skipRotor && quad.materialInfo().tintIndex() == ThrusterVisual.ROTOR_TINT) {
			return;
		}
		put(builders[ChunkSectionLayer.SOLID.ordinal()], x, y, z, quad, instance, shapeBlock, painted == null ? -1 : painted.color(quad));
	}

	/**
	 * Copie un quad. Face inclinée d'une forme d'armure (ARMOR_SHAPES_DESIGN, décision 3) : ombrage selon sa normale (indice
	 * {@link ShipLayerMesh#FIRST_SHAPE_NORMAL} + rang dans {@link ShapeNormals}) et occlusion ambiante neutralisée (blanc) :
	 * l'algorithme vanilla l'éclairerait depuis le plan de l'axe le plus proche, à hauteur du bloc lui-même, d'où un joint
	 * sombre en haut d'une pente contre un cube. La lumière lissée est gardée. Rien ne change pour les autres blocs. {@code paint} : couleur
	 * à appliquer au quad d'un bloc peint, ou −1.
	 */
	private static void put(ShipLayerMesh.Builder builder, float x, float y, float z, BakedQuad quad, QuadInstance instance, boolean shapeBlock,
		int paint) {
		BakedQuad.MaterialInfo material = quad.materialInfo();
		int inclined = shapeBlock && material.shade() ? inclinedNormal(quad) : -1;
		builder.beginQuad(inclined >= 0 ? ShipLayerMesh.FIRST_SHAPE_NORMAL + inclined
			: material.shade() ? quad.direction().ordinal() : ShipLayerMesh.UNSHADED);
		int emission = material.lightEmission();
		for (int corner = 0; corner < 4; corner++) {
			Vector3fc position = quad.position(corner);
			long uv = quad.packedUV(corner);
			int color = inclined >= 0 ? -1 : instance.getColor(corner);
			builder.vertex(position.x() + x, position.y() + y, position.z() + z,
				UVPair.unpackU(uv), UVPair.unpackV(uv),
				paint == -1 ? color : ARGB.multiply(color, paint), instance.getLightCoordsWithEmission(corner, emission));
		}
	}

	/** Rang de la normale inclinée du quad dans {@link ShapeNormals} (normale de Newell, sûre avec un sommet dupliqué), ou −1. */
	static int inclinedNormal(BakedQuad quad) {
		float nx = 0.0F, ny = 0.0F, nz = 0.0F;
		for (int i = 0; i < 4; i++) {
			Vector3fc c = quad.position(i);
			Vector3fc d = quad.position((i + 1) % 4);
			nx += (c.y() - d.y()) * (c.z() + d.z());
			ny += (c.z() - d.z()) * (c.x() + d.x());
			nz += (c.x() - d.x()) * (c.y() + d.y());
		}
		float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
		if (length < 1.0e-6F) {
			return -1;
		}
		// Face d'axe : deux composantes nulles, ombrage par direction comme les autres blocs.
		int zeros = (Math.abs(nx) < 1.0e-4F * length ? 1 : 0) + (Math.abs(ny) < 1.0e-4F * length ? 1 : 0) + (Math.abs(nz) < 1.0e-4F * length ? 1 : 0);
		return zeros >= 2 ? -1 : ShapeNormals.index(nx, ny, nz);
	}
}
