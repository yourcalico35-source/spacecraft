package com.spacecraft.client.render.connected;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ConnectedTiles;
import com.spacecraft.content.block.armor.shape.ShapeConnections;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.model.loading.v1.CustomUnbakedBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.Variant;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Textures connectées des armures et de la vitre blindée (ARMOR_SHAPES_DESIGN, « Textures connectées ») : une grande surface se lit d'un
 * seul tenant, bordure sur les seuls bords libres. Désigné dans les états de bloc par {@code {"fabric:type": "spacecraft:connected",
 * "model": …, "x"/"y"/"z": …, "tiles": …, "painted": …}} ({@link Unbaked} : une variante vanilla, le préfixe des tuiles et, s'il en faut
 * d'autres, celui des tuiles à teinter).
 * <ul>
 *   <li><b>Avec contexte</b>, {@link #resolve} choisit la tuile de chaque face visible d'après les voisins. Deux appelants, même calcul :
 *       les chunks par {@link #emitQuads} (Indigo ou Sodium), et le maillage des vaisseaux ({@code ShipMeshBuilder}), car le moteur vanilla
 *       qu'il emploie appelle {@link #collectParts} sans niveau ni position.</li>
 *   <li><b>Sans contexte</b> ({@link #collectParts}, ou {@code emitQuads} hors monde : aperçu, hologramme, fissures, bloc présenté), la
 *       variante vanilla : bordure complète, comme l'objet.</li>
 *   <li>Autant de quads qu'avant par face visible : seule la texture change. Les quads des tuiles sont cuits à la demande et partagés
 *       ({@link ConnectedTileset}).</li>
 *   <li><b>Peinture</b> (docs/PAINT_DESIGN.md) : un bloc peint reprend ses tuiles, teintées ({@link PaintedPart}), ou les textures de sa
 *       finition ({@link PaintTileset}) s'il est complet et opaque. Elle est lue avec les voisins, donc seulement pour un bloc visible, et
 *       pas du tout si la vue n'a aucun bloc peint ({@link PaintView}).</li>
 * </ul>
 */
public final class ConnectedModel implements BlockStateModel {
	private static final Direction[] DIRECTIONS = Direction.values();

	private final BlockStateModelPart base;
	private final ConnectedTileset tileset;
	/** Tuiles à teinter d'un bloc peint : les mêmes, sauf pour la vitre. */
	private final ConnectedTileset tinted;
	/** Finitions, ou null si l'état n'en montre pas (vitre, bloc endommagé) : couleur seule. */
	private final @Nullable PaintTileset finishes;
	private final int code;
	@BakedQuad.MaterialFlags
	private final int materialFlags;

	private ConnectedModel(BlockStateModelPart base, ConnectedTileset tileset, ConnectedTileset tinted, @Nullable PaintTileset finishes, int code) {
		this.base = base;
		this.tileset = tileset;
		this.tinted = tinted;
		this.finishes = finishes;
		this.code = code;
		this.materialFlags = base.materialFlags() | tileset.materialFlags() | tinted.materialFlags()
			| (finishes == null ? 0 : finishes.materialFlags());
	}

	/** Enregistre le type d'état {@code spacecraft:connected} (client et datagen ; idempotent). */
	public static void register() {
		CustomUnbakedBlockStateModel.register(Unbaked.ID, Unbaked.MAP_CODEC);
	}

	/**
	 * Part du bloc {@code state} en {@code pos}, raccordée à ses voisins, faces cachées retirées par la règle vanilla
	 * ({@code Block#shouldRenderFace}) ; null si aucune de ses faces n'est visible. {@code cells} : blocs du maillage en cours.
	 */
	public @Nullable BlockStateModelPart resolve(ConnectedCells cells, BlockPos pos, BlockState state) {
		cells.center(pos, code);
		return resolve(cells, null, pos, side -> !Block.shouldRenderFace(state, cells.neighbor(side), side));
	}

	/** Comme {@link #resolve(ConnectedCells, BlockPos, BlockState)}, pour un bloc seul : ses voisins sont lus dans {@code level}. */
	public @Nullable BlockStateModelPart resolve(BlockAndTintGetter level, BlockPos pos, BlockState state) {
		return resolve(null, level, pos, side -> !Block.shouldRenderFace(state, level.getBlockState(pos.relative(side)), side));
	}

	/**
	 * Part du bloc {@code pos}, sans les faces cachées par {@code culled}. Lit les voisins des seules faces visibles : dans {@code cells},
	 * centrées sur lui, ou, si {@code cells} est null, dans {@code level} (cases créées à la première face visible : un bloc enterré n'en
	 * paie pas le prix).
	 */
	private @Nullable BlockStateModelPart resolve(@Nullable ConnectedCells cells, @Nullable BlockAndTintGetter level, BlockPos pos,
		Predicate<@Nullable Direction> culled) {
		int geometry = ConnectedStates.geometry(code);
		List<BakedQuad>[] faces = null;
		int count = ShapeConnections.faceCount(geometry);
		for (int face = 0; face < count; face++) {
			Direction side = ShapeConnections.boundary(geometry, face);
			if (side != null && culled.test(side)) {
				continue;
			}
			if (faces == null) {
				faces = emptyFaces();
				if (cells == null) {
					cells = ConnectedCells.around(level, pos);
					cells.center(pos, code);
				}
				if (Paint.isPainted(cells.paint())) {
					return painted(cells, pos, culled, cells.paint());
				}
			}
			List<BakedQuad> quads = tileset.quads(ShapeConnections.polygon(geometry, face),
				ConnectedTiles.index(ShapeConnections.mask(geometry, face, cells)));
			add(faces, side, quads);
		}
		return faces == null ? null : new ConnectedPart(base, faces, materialFlags);
	}

	/** Même choix pour un bloc peint, dont une face au moins est visible. */
	private BlockStateModelPart painted(ConnectedCells cells, BlockPos pos, Predicate<@Nullable Direction> culled, int paint) {
		PaintFinish finish = finishes == null ? PaintFinish.STANDARD : Paint.finish(paint);
		int geometry = ConnectedStates.geometry(code);
		int count = ShapeConnections.faceCount(geometry);
		int[] tiles = new int[count];
		boolean joined = false;
		for (int face = 0; face < count; face++) {
			Direction side = ShapeConnections.boundary(geometry, face);
			tiles[face] = side != null && culled.test(side) ? -1
				: finish == PaintFinish.STANDARD || finish.framed() ? ConnectedTiles.index(ShapeConnections.mask(geometry, face, cells)) : PaintTileset.ALONE;
			joined |= tiles[face] > 0;
		}
		// Cube sans aucun voisin raccordé : la texture faite pour être vue seule, sauf le néon, qui garde son anneau sur le tour.
		boolean alone = !joined && geometry == ShapeConnections.CUBE && finish != PaintFinish.NEON;
		List<BakedQuad>[] faces = emptyFaces();
		for (int face = 0; face < count; face++) {
			if (tiles[face] < 0) {
				continue;
			}
			int polygon = ShapeConnections.polygon(geometry, face);
			Direction side = ShapeConnections.boundary(geometry, face);
			add(faces, side, finish == PaintFinish.STANDARD ? tinted.quads(polygon, tiles[face])
				: finishes.quads(finish, alone ? PaintTileset.ALONE : tiles[face], polygon,
					PaintTileset.parity(pos, ShapeConnections.polygonDirection(polygon))));
		}
		return new PaintedPart(base, faces, materialFlags, 0xFF000000 | Paint.rgb(paint), finish == PaintFinish.STANDARD);
	}

	private static void add(List<BakedQuad>[] faces, @Nullable Direction side, List<BakedQuad> quads) {
		int slot = side == null ? 6 : side.ordinal();
		// Formes à deux faces inclinées (coin incliné, noue) : réunies.
		faces[slot] = faces[slot].isEmpty() ? quads : join(faces[slot], quads);
	}

	private static List<BakedQuad> join(List<BakedQuad> first, List<BakedQuad> second) {
		if (first.size() == 1 && second.size() == 1) {
			// Deux triangles, le cas courant : une seule petite liste.
			return List.of(first.get(0), second.get(0));
		}
		List<BakedQuad> all = new ArrayList<>(first.size() + second.size());
		all.addAll(first);
		all.addAll(second);
		return all;
	}

	@SuppressWarnings("unchecked")
	private static List<BakedQuad>[] emptyFaces() {
		List<BakedQuad>[] faces = new List[7];
		Arrays.fill(faces, List.of());
		return faces;
	}

	@Override
	public void collectParts(RandomSource random, List<BlockStateModelPart> output) {
		output.add(base);
	}

	/** Chunks : part raccordée. Hors monde ({@link BlockAndTintGetter#EMPTY} : fissures, bloc présenté) : la variante vanilla. */
	@Override
	public void emitQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random,
		Predicate<@Nullable Direction> cullTest) {
		BlockStateModelPart part = base;
		if (level != BlockAndTintGetter.EMPTY) {
			part = resolve(null, level, pos, cullTest);
		}
		if (part != null) {
			part.emitQuads(emitter, cullTest);
		}
	}

	@Override
	public Material.Baked particleMaterial() {
		return base.particleMaterial();
	}

	@BakedQuad.MaterialFlags
	@Override
	public int materialFlags() {
		return materialFlags;
	}

	/** Part sans contexte (tests et mesures). */
	@VisibleForTesting
	public BlockStateModelPart base() {
		return base;
	}

	/** Préfixe des tuiles (tests). */
	@VisibleForTesting
	public Identifier tiles() {
		return tileset.tiles().sprite();
	}

	/** Sprite de la tuile {@code tile} (tests). */
	@VisibleForTesting
	public TextureAtlasSprite tileSprite(int tile) {
		return tileset.sprite(tile);
	}

	/** Quads des tuiles déjà cuits pour ce matériau, toutes formes comprises (tests). */
	@VisibleForTesting
	public void forEachCachedQuad(Consumer<BakedQuad> action) {
		tileset.forEachCached(action);
	}

	/** Objet partagé par tous les modèles d'un même jeu de tuiles (tests). */
	@VisibleForTesting
	public Object tilesetIdentity() {
		return tileset;
	}

	// --- Cuisson ---------------------------------------------------------------------------------------------------------

	/**
	 * Entrée d'état de bloc {@code spacecraft:connected} : une variante vanilla, {@code uvlock} refusé, le préfixe des 47 tuiles, et celui
	 * des tuiles à teinter d'un bloc peint, si ce ne sont pas les mêmes (vitre : sa texture est déjà bleue).
	 */
	public record Unbaked(Variant variant, Material tiles, Optional<Material> painted) implements CustomUnbakedBlockStateModel {
		public static final Identifier ID = SpaceCraft.id("connected");
		public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.<Unbaked>mapCodec(i -> i.group(
			Variant.MAP_CODEC.forGetter(Unbaked::variant),
			Material.CODEC.fieldOf("tiles").forGetter(Unbaked::tiles),
			Material.CODEC.optionalFieldOf("painted").forGetter(Unbaked::painted)
		).apply(i, Unbaked::new)).validate(unbaked -> unbaked.variant().modelState().uvLock()
			? DataResult.error(() -> "uvlock refusé par " + ID + " : " + unbaked.variant().modelLocation()) : DataResult.success(unbaked));

		@Override
		public MapCodec<Unbaked> codec() {
			return MAP_CODEC;
		}

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			variant.resolveDependencies(resolver);
		}

		/** Racine propre : la géométrie d'un modèle raccordé dépend de l'état, que {@code bake(ModelBaker)} ne reçoit pas. */
		@Override
		public BlockStateModel.UnbakedRoot asRoot() {
			return new Root(this);
		}

		/** Modèle imbriqué dans un autre (liste pondérée ; jamais dans les états du mod) : sans état, donc sans raccord. */
		@Override
		public BlockStateModel bake(ModelBaker baker) {
			return new SingleVariant(variant.bake(baker));
		}
	}

	private static final String OTHER_GEOMETRY = "géométrie différente de celle du bloc (modèle remplacé par un pack ?)";
	private static final String OTHER_TEXTURE = "texture différente de celle du bloc (modèle remplacé par un pack ?)";

	/** Tuiles d'un bloc nu : leurs quads, partagés, sont gardés. */
	static ConnectedTileset plainTiles(Unbaked unbaked, ModelBaker baker) {
		return baker.compute(new ConnectedTileset.Key(unbaked.tiles(), true));
	}

	/** Tuiles à teinter du même bloc peint : les mêmes, ou celles de {@code painted}, dont aucun quad n'est gardé. */
	static ConnectedTileset paintedTiles(Unbaked unbaked, ModelBaker baker) {
		return unbaked.painted().map(tiles -> baker.compute(new ConnectedTileset.Key(tiles, false))).orElseGet(() -> plainTiles(unbaked, baker));
	}

	/** Racine d'une entrée d'états : cuite pour chaque état qu'elle couvre. */
	private record Root(Unbaked unbaked) implements BlockStateModel.UnbakedRoot {
		@Override
		public BlockStateModel bake(BlockState state, ModelBaker baker) {
			BlockStateModelPart base = unbaked.variant().bake(baker);
			int code = ConnectedStates.code(state);
			// Premier niveau (ModelBakery#bakeModels), jamais depuis un autre compute.
			ConnectedTileset tileset = plainTiles(unbaked, baker);
			ConnectedTileset tinted = paintedTiles(unbaked, baker);
			String refusal = code == ConnectedStates.NONE ? "état qui ne se raccorde pas"
				: !tileset.inBlockAtlas() || !tinted.inBlockAtlas() ? "tuiles hors de l'atlas des blocs"
				: mismatch(base, ConnectedStates.geometry(code), ConnectedStates.texture(state));
			if (refusal != null) {
				baker.compute(new Refusal(unbaked.variant().modelLocation(), refusal));
				return new SingleVariant(base);
			}
			PaintTileset finishes = BuildStage.isComplete(state) && !ConnectedStates.isGlass(code) ? baker.compute(new PaintTileset.Key()) : null;
			return new ConnectedModel(base, tileset, tinted, finishes, code);
		}

		@Override
		public Object visualEqualityGroup(BlockState state) {
			return this;
		}

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			unbaked.resolveDependencies(resolver);
		}
	}

	/** Modèle qui garde sa variante simple : une ligne au journal par rechargement (clé partagée du baker), pas une par état du bloc. */
	private record Refusal(Identifier model, String reason) implements ModelBaker.SharedOperationKey<Refusal> {
		@Override
		public Refusal compute(ModelBaker baker) {
			SpaceCraft.LOGGER.warn("Textures connectées : le modèle {} s'affiche sans raccord, {}", model, reason);
			return this;
		}
	}

	/**
	 * Ce qui empêche de remplacer les quads de la variante par des tuiles, ou null : elle doit avoir, face par face, les quads de la
	 * géométrie (mêmes sommets, même ordre), tous avec {@code texture}. Un pack qui remplace le modèle garde ainsi le sien.
	 */
	private static @Nullable String mismatch(BlockStateModelPart base, int geometry, Identifier texture) {
		List<List<double[][]>> expected = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			expected.add(new ArrayList<>());
		}
		for (int face = 0; face < ShapeConnections.faceCount(geometry); face++) {
			Direction side = ShapeConnections.boundary(geometry, face);
			expected.get(side == null ? 6 : side.ordinal()).addAll(ShapeConnections.polygonQuads(ShapeConnections.polygon(geometry, face)));
		}
		for (int i = 0; i < 7; i++) {
			List<BakedQuad> quads = base.getQuads(i == 6 ? null : DIRECTIONS[i]);
			if (quads.size() != expected.get(i).size()) {
				return OTHER_GEOMETRY;
			}
			for (int q = 0; q < quads.size(); q++) {
				if (!quads.get(q).materialInfo().sprite().contents().name().equals(texture)) {
					return OTHER_TEXTURE;
				}
				for (int vertex = 0; vertex < 4; vertex++) {
					Vector3fc actual = quads.get(q).position(vertex);
					double[] wanted = expected.get(i).get(q)[vertex];
					if (Math.abs(actual.x() - wanted[0]) > 1.0e-5 || Math.abs(actual.y() - wanted[1]) > 1.0e-5 || Math.abs(actual.z() - wanted[2]) > 1.0e-5) {
						return OTHER_GEOMETRY;
					}
				}
			}
		}
		return null;
	}
}
