package com.spacecraft.client.render.multicell;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.HashMultimap;
import com.google.common.collect.Multimap;
import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.mixin.FaceBakeryAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.CuboidModelElement;
import net.minecraft.client.resources.model.cuboid.CuboidRotation;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.client.resources.model.cuboid.UnbakedCuboidGeometry;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Géométrie d'un modèle de case cuite <b>une fois</b>, en identité, et ses rotations produites à la demande (levier L2,
 * docs/MULTICELL_L2_DESIGN.md §4).
 * <ul>
 *   <li>Cuisson ({@link #bake}, pendant {@code ModelBakery#bakeModels} seulement) : la boucle élément/face de
 *       {@code UnbakedCuboidGeometry#bake} avec le vrai baker et la première surcharge de {@code FaceBakery#bakeQuad}, en
 *       {@link BlockModelRotation#IDENTITY} ; pour chaque face dessinée, une {@link FaceRecipe} : les arguments que la première surcharge
 *       passe à la seconde (UV résolues, {@code MaterialInfo} interné du quad d'identité), et la face cachée.</li>
 *   <li>Rotation ({@link #part}, au rendu, sur n'importe quel fil) : la seconde surcharge, publique, avec ces arguments et la
 *       {@link BlockModelRotation} du groupe ; aucun baker, aucune lecture de pixels (seulement les champs u0/u1/v0/v1 des sprites),
 *       aucun verrou. Les quads sortent de la fonction même que vanilla appelle, avec les mêmes arguments : rendu identique au bit
 *       près ({@code L2EquivalenceClientGameTest}).</li>
 *   <li>Cache : un emplacement par {@link OctahedralGroup} ({@link AtomicReferenceArray}, lecture sans verrou) ; une rotation est
 *       construite entière avant sa publication par {@code compareAndExchange}, une cuisson concurrente perdante est jetée. Le cache
 *       vit dans les objets cuits d'une génération (aucun état statique hors des compteurs de trace).</li>
 * </ul>
 * Repli : une géométrie qui n'est pas un cuboïde n'est pas paresseuse ({@link #lazy()} faux, la racine cuit alors en vanilla) ; un
 * modèle rejeté par le contrôle d'atlas reçoit la part manquante dans tous ses emplacements, comme vanilla à chaque rotation ; une
 * exception pendant une rotation à la demande est journalisée une fois par géométrie et l'emplacement reçoit la part manquante,
 * gardée à la cuisson (comme vanilla, qui journalise un modèle impossible à cuire et lui substitue le modèle manquant).
 */
public final class MultiCellPartGeometry {
	/** Compteurs de trace ({@code -Dspacecraft.l2.trace=true}) : cuissons paresseuses et temps cumulé. */
	static final boolean TRACE = Boolean.getBoolean("spacecraft.l2.trace");
	private static final LongAdder LAZY_BAKES = new LongAdder();
	private static final LongAdder LAZY_NANOS = new LongAdder();
	/** Cuissons paresseuses par famille de fil (trace) : nombre, nanosecondes cumulées, plus longue. */
	private static final Map<String, ThreadBakes> BAKES_BY_THREAD = new ConcurrentHashMap<>();
	private static final int SLOTS = OctahedralGroup.values().length;

	/**
	 * Arguments de la seconde surcharge de {@code FaceBakery#bakeQuad} pour une face dessinée, et sa face cachée (avant rotation).
	 * {@code uvs} : celles de la face, sinon {@code defaultFaceUV} (locales à l'élément, sans uvlock : indépendantes de la rotation) ;
	 * {@code materialInfo} : celle du quad d'identité, internée par le baker du rechargement.
	 */
	record FaceRecipe(Vector3fc from, Vector3fc to, CuboidFace.UVs uvs, Quadrant uvRotation, BakedQuad.MaterialInfo materialInfo,
		Direction facing, @Nullable CuboidRotation elementRotation, @Nullable Direction cull) {
	}

	private final Identifier model;
	private final boolean lazy;
	private final List<FaceRecipe> recipes;
	private final boolean ao;
	private final Material.@Nullable Baked particle;
	private final @Nullable BlockStateModelPart identity;
	/** Part posée dans tous les emplacements (modèle rejeté par le contrôle d'atlas), sinon null. */
	private final @Nullable BlockStateModelPart everywhere;
	/** Part manquante du baker de la cuisson, publiée si une rotation lève (null si la géométrie n'est pas paresseuse). */
	private final @Nullable BlockStateModelPart missing;
	/** Une rotation de cette géométrie a déjà levé : l'erreur est journalisée une seule fois. */
	private final AtomicBoolean reported = new AtomicBoolean();
	private final int identityQuadCount;
	private final AtomicReferenceArray<BlockStateModelPart> slots = new AtomicReferenceArray<>(SLOTS);

	private MultiCellPartGeometry(Identifier model, boolean lazy, List<FaceRecipe> recipes, boolean ao, Material.@Nullable Baked particle,
		@Nullable BlockStateModelPart identity, @Nullable BlockStateModelPart everywhere, @Nullable BlockStateModelPart missing) {
		this.model = model;
		this.lazy = lazy;
		this.recipes = List.copyOf(recipes);
		this.ao = ao;
		this.particle = particle;
		this.identity = identity;
		this.everywhere = everywhere;
		this.missing = missing;
		this.identityQuadCount = identity == null ? 0 : quadCount(identity);
		if (everywhere != null) {
			for (int i = 0; i < SLOTS; i++) {
				slots.set(i, everywhere);
			}
		} else if (identity != null) {
			slots.set(OctahedralGroup.IDENTITY.ordinal(), identity);
		}
	}

	/** Géométrie non paresseuse (pas un cuboïde) : la racine cuit ce modèle en vanilla, une fois par rotation. */
	private static MultiCellPartGeometry unsupported(Identifier id) {
		return new MultiCellPartGeometry(id, false, List.of(), false, null, null, null, null);
	}

	/**
	 * Cuisson en identité et recettes du modèle {@code id}, pendant {@code ModelBakery#bakeModels}. N'appelle que {@code getModel},
	 * {@code materials().resolveSlot}, {@code interner()} (par la première surcharge de FaceBakery) et {@code missingBlockModelPart()} :
	 * jamais {@code compute}, d'où un appel sûr depuis une clé partagée du baker (docs/MULTICELL_L2_DESIGN.md, H3).
	 */
	public static MultiCellPartGeometry bake(ModelBaker baker, Identifier id) {
		ResolvedModel model = baker.getModel(id);
		TextureSlots textures = model.getTopTextureSlots();
		boolean ao = model.getTopAmbientOcclusion();
		Material.Baked particle = model.resolveParticleMaterial(textures, baker);
		if (!(model.getTopGeometry() instanceof UnbakedCuboidGeometry cuboid)) {
			SpaceCraft.LOGGER.warn("[L2] modèle {} : géométrie {} hors cuboïde, rotations cuites en vanilla", id,
				model.getTopGeometry().getClass().getName());
			return unsupported(id);
		}
		BlockModelRotation identity = BlockModelRotation.IDENTITY;
		Matrix4fc identityMatrix = identity.transformation().getMatrix();
		QuadCollection.Builder builder = new QuadCollection.Builder();
		List<FaceRecipe> recipes = new ArrayList<>();
		// Copie de la boucle de UnbakedCuboidGeometry#bake (drapeaux des faces dessinées, ordre des faces, seau de face cachée).
		for (CuboidModelElement element : cuboid.elements()) {
			boolean drawXFaces = true;
			boolean drawYFaces = true;
			boolean drawZFaces = true;
			Vector3fc from = element.from();
			Vector3fc to = element.to();
			if (from.x() == to.x()) {
				drawYFaces = false;
				drawZFaces = false;
			}
			if (from.y() == to.y()) {
				drawXFaces = false;
				drawZFaces = false;
			}
			if (from.z() == to.z()) {
				drawXFaces = false;
				drawYFaces = false;
			}
			if (!(drawXFaces || drawYFaces || drawZFaces)) {
				continue;
			}
			for (Map.Entry<Direction, CuboidFace> entry : element.faces().entrySet()) {
				Direction facing = entry.getKey();
				CuboidFace face = entry.getValue();
				boolean shouldDrawFace = switch (facing.getAxis()) {
					case X -> drawXFaces;
					case Y -> drawYFaces;
					case Z -> drawZFaces;
				};
				if (!shouldDrawFace) {
					continue;
				}
				Material.Baked material = baker.materials().resolveSlot(textures, face.texture(), model);
				BakedQuad quad = FaceBakery.bakeQuad(baker, from, to, face, material, facing, identity, element.rotation(), element.shade(),
					element.lightEmission());
				CuboidFace.UVs uvs = face.uvs() != null ? face.uvs() : FaceBakeryAccessor.spacecraft$defaultFaceUV(from, to, facing);
				recipes.add(new FaceRecipe(from, to, uvs, face.rotation(), quad.materialInfo(), facing, element.rotation(), face.cullForDirection()));
				add(builder, identityMatrix, face.cullForDirection(), quad);
			}
		}
		QuadCollection quads = builder.build();
		// Contrôle d'atlas : copie de SimpleModelWrapper#bake, même message ; le rejet vaut pour toutes les rotations.
		Multimap<Identifier, Identifier> forbiddenSprites = null;
		for (BakedQuad bakedQuad : quads.getAll()) {
			TextureAtlasSprite sprite = bakedQuad.materialInfo().sprite();
			if (!sprite.atlasLocation().equals(TextureAtlas.LOCATION_BLOCKS)) {
				if (forbiddenSprites == null) {
					forbiddenSprites = HashMultimap.create();
				}
				forbiddenSprites.put(sprite.atlasLocation(), sprite.contents().name());
			}
		}
		if (forbiddenSprites != null) {
			SpaceCraft.LOGGER.warn("Rejecting block model {}, since it contains sprites from outside of supported atlas: {}", id, forbiddenSprites);
			BlockStateModelPart missing = baker.missingBlockModelPart();
			return new MultiCellPartGeometry(id, true, List.of(), ao, particle, missing, missing, missing);
		}
		// Champ paresseux de QuadCollection forcé avant publication : aucune écriture ensuite, sur aucun fil.
		quads.materialFlags();
		return new MultiCellPartGeometry(id, true, recipes, ao, particle, new SimpleModelWrapper(quads, ao, particle), null,
			baker.missingBlockModelPart());
	}

	/** Rangement d'un quad : même expression que {@code UnbakedCuboidGeometry#bake}. */
	private static void add(QuadCollection.Builder builder, Matrix4fc matrix, @Nullable Direction cull, BakedQuad quad) {
		if (cull == null) {
			builder.addUnculledFace(quad);
		} else {
			builder.addCulledFace(Direction.rotate(matrix, cull), quad);
		}
	}

	/**
	 * Part du groupe {@code group} : lue dans le cache, sinon cuite (pure, sans verrou) puis publiée ; tout appelant reçoit l'instance
	 * publiée. Si la cuisson lève, la part manquante est publiée (journal une fois par géométrie) : l'exception ne sort pas au rendu.
	 */
	public BlockStateModelPart part(OctahedralGroup group) {
		int i = group.ordinal();
		BlockStateModelPart part = slots.get(i);
		if (part != null) {
			return part;
		}
		if (!lazy) {
			throw new IllegalStateException("géométrie non paresseuse " + model + " : pas de rotation à la demande");
		}
		BlockStateModelPart baked;
		try {
			baked = bakeRotation(BlockModelRotation.get(group));
		} catch (RuntimeException e) {
			if (reported.compareAndSet(false, true)) {
				SpaceCraft.LOGGER.error("[L2] rotation {} du modèle {} impossible à cuire, part manquante publiée", group.getSerializedName(), model, e);
			}
			baked = missing;
		}
		BlockStateModelPart witness = slots.compareAndExchange(i, null, baked);
		return witness != null ? witness : baked;
	}

	/** Seconde surcharge de {@code FaceBakery#bakeQuad} sur chaque recette, seaux de faces cachées tournés comme vanilla. */
	private BlockStateModelPart bakeRotation(BlockModelRotation rotation) {
		long start = TRACE ? System.nanoTime() : 0L;
		ModelBaker.Interner interner = new LocalInterner();
		Matrix4fc matrix = rotation.transformation().getMatrix();
		QuadCollection.Builder builder = new QuadCollection.Builder();
		for (FaceRecipe recipe : recipes) {
			BakedQuad quad = FaceBakery.bakeQuad(interner, recipe.from(), recipe.to(), recipe.uvs(), recipe.uvRotation(), recipe.materialInfo(),
				recipe.facing(), rotation, recipe.elementRotation());
			add(builder, matrix, recipe.cull(), quad);
		}
		QuadCollection quads = builder.build();
		quads.materialFlags();
		SimpleModelWrapper part = new SimpleModelWrapper(quads, ao, particle);
		if (TRACE) {
			long nanos = System.nanoTime() - start;
			LAZY_BAKES.increment();
			LAZY_NANOS.add(nanos);
			BAKES_BY_THREAD.computeIfAbsent(MultiCellPartModel.threadFamily(), key -> new ThreadBakes()).add(nanos);
		}
		return part;
	}

	/**
	 * Interning des sommets local à une rotation ({@code HashMap}, égalité JOML au bit près : -0,0 et 0,0 restent distincts) ;
	 * {@code materialInfo} n'est pas appelée par la seconde surcharge (la recette porte l'instance internée), elle rend son argument.
	 */
	private static final class LocalInterner implements ModelBaker.Interner {
		private final Map<Vector3fc, Vector3fc> vectors = new HashMap<>();

		@Override
		public Vector3fc vector(Vector3fc vector) {
			Vector3fc known = vectors.putIfAbsent(vector, vector);
			return known != null ? known : vector;
		}

		@Override
		public BakedQuad.MaterialInfo materialInfo(BakedQuad.MaterialInfo material) {
			return material;
		}
	}

	private static int quadCount(BlockStateModelPart part) {
		int count = part.getQuads(null).size();
		for (Direction direction : Direction.values()) {
			count += part.getQuads(direction).size();
		}
		return count;
	}

	// --- Accès des tests et des mesures ------------------------------------------------------------------------------------

	/** Modèle cuit. */
	@VisibleForTesting
	public Identifier model() {
		return model;
	}

	/** Rotations à la demande ; faux : géométrie hors cuboïde, cuite en vanilla par la racine. */
	@VisibleForTesting
	public boolean lazy() {
		return lazy;
	}

	/** Part d'identité (la part manquante si le modèle est rejeté) ; lève si la géométrie n'est pas paresseuse. */
	@VisibleForTesting
	public BlockStateModelPart identity() {
		if (identity == null) {
			throw new IllegalStateException("géométrie non paresseuse " + model + " : pas de part d'identité");
		}
		return identity;
	}

	/** Quads de la part d'identité. */
	@VisibleForTesting
	public int identityQuadCount() {
		return identityQuadCount;
	}

	/** Nombre de recettes (faces dessinées). */
	@VisibleForTesting
	public int recipeCount() {
		return recipes.size();
	}

	/** Part du groupe déjà publiée, sans cuisson ; null sinon. */
	@VisibleForTesting
	public @Nullable BlockStateModelPart cached(OctahedralGroup group) {
		return slots.get(group.ordinal());
	}

	/** Parts publiées, identité comprise. */
	@VisibleForTesting
	public void forEachCached(BiConsumer<OctahedralGroup, BlockStateModelPart> action) {
		OctahedralGroup[] groups = OctahedralGroup.values();
		for (int i = 0; i < SLOTS; i++) {
			BlockStateModelPart part = slots.get(i);
			if (part != null) {
				action.accept(groups[i], part);
			}
		}
	}

	/** Même recettes et même identité, emplacements vides (identité seule) : test de course. */
	@VisibleForTesting
	public MultiCellPartGeometry fresh() {
		return new MultiCellPartGeometry(model, lazy, recipes, ao, particle, identity, everywhere, missing);
	}

	/**
	 * Même identité et même part manquante, emplacements vides, une seule recette impossible à cuire (UV absentes : la seconde
	 * surcharge de {@code FaceBakery#bakeQuad} lève) : test du repli d'une rotation qui lève ({@link #part}). Géométrie paresseuse
	 * exigée.
	 */
	@VisibleForTesting
	@SuppressWarnings("DataFlowIssue")
	public MultiCellPartGeometry failing() {
		if (!lazy || everywhere != null || missing == null) {
			throw new IllegalStateException("géométrie " + model + " : pas une géométrie paresseuse cuite normalement");
		}
		FaceRecipe broken = new FaceRecipe(new Vector3f(), new Vector3f(16.0F, 16.0F, 16.0F), null, Quadrant.R0, null, Direction.NORTH, null,
			null);
		return new MultiCellPartGeometry(model, true, List.of(broken), ao, particle, identity, null, missing);
	}

	/** Part manquante publiée quand une rotation lève (test du repli). */
	@VisibleForTesting
	public @Nullable BlockStateModelPart missingPart() {
		return missing;
	}

	/** Cuissons paresseuses depuis le lancement (trace seulement). */
	public static long lazyBakes() {
		return LAZY_BAKES.sum();
	}

	/** Nanosecondes cumulées des cuissons paresseuses (trace seulement). */
	public static long lazyBakeNanos() {
		return LAZY_NANOS.sum();
	}

	/**
	 * Cuissons paresseuses par famille de fil ({@code Worker-Main}, {@code Render thread}, {@code SpaceCraft ship mesher}…), triées :
	 * {nombre, nanosecondes cumulées, plus longue en nanosecondes} ; vide sans trace.
	 */
	public static Map<String, long[]> lazyBakesByThread() {
		Map<String, long[]> out = new TreeMap<>();
		BAKES_BY_THREAD.forEach((thread, bakes) -> out.put(thread, new long[] {bakes.count.sum(), bakes.nanos.sum(), bakes.max.get()}));
		return out;
	}

	/** Remet à zéro les compteurs de trace (début d'une mesure ; ne touche pas aux caches). */
	@VisibleForTesting
	static void resetTrace() {
		LAZY_BAKES.reset();
		LAZY_NANOS.reset();
		BAKES_BY_THREAD.clear();
	}

	/** Compteurs d'une famille de fil (trace). */
	private static final class ThreadBakes {
		private final LongAdder count = new LongAdder();
		private final LongAdder nanos = new LongAdder();
		private final AtomicLong max = new AtomicLong();

		void add(long ns) {
			count.increment();
			nanos.add(ns);
			max.accumulateAndGet(ns, Math::max);
		}
	}
}
