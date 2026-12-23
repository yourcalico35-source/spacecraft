package com.spacecraft.client.render.multicell;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.spacecraft.SpaceCraft;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.model.loading.v1.CustomUnbakedBlockStateModel;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.Variant;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * État de bloc d'une case de bloc à empreinte dont la rotation est cuite à la demande (levier L2, docs/MULTICELL_L2_DESIGN.md §3 et
 * §4) : la géométrie du modèle, cuite une fois en identité et partagée par tous les états qui le désignent, et le groupe de la
 * variante. Désigné dans les états de bloc par {@code {"fabric:type": "spacecraft:multicell_part", "model": …, "x"/"y"/"z": …}}
 * ({@link Unbaked}, champs de {@code Variant}, sans {@code uvlock}).
 * <ul>
 *   <li>Rendu : {@link #collectParts} et {@link #emitQuads} donnent la part du groupe ({@link MultiCellPartGeometry#part}, cache sans
 *       verrou) ; {@link #emitQuads} reprend {@code SingleVariantMixin} de Fabric (feuilles opaques forcées).</li>
 *   <li>Particule et drapeaux de matériau : ceux de l'identité, égaux à ceux de toute rotation (mêmes {@code MaterialInfo}) ; une
 *       question de couche ne matérialise aucune rotation.</li>
 *   <li>Cuisson : {@link Unbaked#asRoot} rend une {@link Root} qui appelle {@code compute} au premier niveau seulement (H3) ; la
 *       géométrie est une clé partagée du baker ({@link GeometryKey}), une par modèle et par rechargement.</li>
 * </ul>
 */
public final class MultiCellPartModel implements BlockStateModel {
	private static final Map<String, LongAdder> TRACE_CALLS = new ConcurrentHashMap<>();
	/** Numéro final d'un nom de fil ({@code Worker-Main-12} → {@code Worker-Main}) : familles de fils de la trace. */
	private static final ThreadLocal<ThreadKeys> THREAD_KEYS = ThreadLocal.withInitial(() -> new ThreadKeys(""));
	private static final Pattern THREAD_NUMBER = Pattern.compile("[\\s#_-]*\\d+$");

	private final MultiCellPartGeometry geometry;
	private final OctahedralGroup group;

	public MultiCellPartModel(MultiCellPartGeometry geometry, OctahedralGroup group) {
		if (!geometry.lazy()) {
			throw new IllegalArgumentException("géométrie non paresseuse : " + geometry.model());
		}
		this.geometry = geometry;
		this.group = group;
	}

	/** Enregistre le type d'état {@code spacecraft:multicell_part} (client et datagen ; idempotent : même identifiant, même codec). */
	public static void register() {
		CustomUnbakedBlockStateModel.register(Unbaked.ID, Unbaked.MAP_CODEC);
	}

	@Override
	public void collectParts(RandomSource random, List<BlockStateModelPart> output) {
		if (MultiCellPartGeometry.TRACE) {
			trace(false);
		}
		output.add(geometry.part(group));
	}

	@Override
	public void emitQuads(QuadEmitter emitter, BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random,
		Predicate<@Nullable Direction> cullTest) {
		if (MultiCellPartGeometry.TRACE) {
			trace(true);
		}
		// Copie de SingleVariantMixin (Fabric) : feuilles opaques forcées, puis la part. La part est obtenue (au besoin matérialisée)
		// avant pushTransform : rien entre pushTransform et popTransform que l'émission elle-même.
		BlockStateModelPart part = geometry.part(group);
		boolean cutoutLeaves = Minecraft.getInstance().options.cutoutLeaves().get();
		boolean forceOpaque = ModelBlockRenderer.forceOpaque(cutoutLeaves, state);
		if (forceOpaque) {
			emitter.pushTransform(quad -> {
				quad.chunkLayer(ChunkSectionLayer.SOLID);
				return true;
			});
		}
		part.emitQuads(emitter, cullTest);
		if (forceOpaque) {
			emitter.popTransform();
		}
	}

	@Override
	public Object createGeometryKey(BlockAndTintGetter level, BlockPos pos, BlockState state, RandomSource random) {
		return this;
	}

	@Override
	public Material.Baked particleMaterial() {
		return geometry.identity().particleMaterial();
	}

	@BakedQuad.MaterialFlags
	@Override
	public int materialFlags() {
		return geometry.identity().materialFlags();
	}

	/** Géométrie partagée (tests et mesures). */
	@VisibleForTesting
	public MultiCellPartGeometry geometry() {
		return geometry;
	}

	/** Groupe de la variante (tests et mesures). */
	@VisibleForTesting
	public OctahedralGroup group() {
		return group;
	}

	// --- Trace (-Dspacecraft.l2.trace=true) --------------------------------------------------------------------------------

	private static void trace(boolean emit) {
		ThreadKeys keys = THREAD_KEYS.get();
		String name = Thread.currentThread().getName();
		if (!name.equals(keys.name)) {
			keys = new ThreadKeys(name);
			THREAD_KEYS.set(keys);
		}
		TRACE_CALLS.computeIfAbsent(emit ? keys.emit : keys.collect, key -> new LongAdder()).increment();
	}

	/** Famille du fil courant : son nom sans numéro final (trace). */
	static String threadFamily() {
		return THREAD_NUMBER.matcher(Thread.currentThread().getName()).replaceFirst("");
	}

	/** Remet à zéro les compteurs de trace, ceux d'ici et ceux de {@link MultiCellPartGeometry} (début d'une mesure). */
	@VisibleForTesting
	public static void resetTrace() {
		TRACE_CALLS.clear();
		MultiCellPartGeometry.resetTrace();
	}

	/** Clés de trace du fil courant, calculées une fois par nom de fil (l'expression régulière ne tourne pas à chaque appel). */
	private static final class ThreadKeys {
		private final String name;
		private final String collect;
		private final String emit;

		ThreadKeys(String name) {
			this.name = name;
			String family = THREAD_NUMBER.matcher(name).replaceFirst("");
			this.collect = "collect@" + family;
			this.emit = "emit@" + family;
		}
	}

	/** Appels relevés par chemin et famille de fil ({@code emit@<fil>}, {@code collect@<fil>}), triés ; vide sans trace. */
	public static Map<String, Long> traceCalls() {
		Map<String, Long> calls = new TreeMap<>();
		TRACE_CALLS.forEach((key, count) -> calls.put(key, count.sum()));
		return calls;
	}

	/** Trace active ({@code -Dspacecraft.l2.trace=true}). */
	public static boolean tracing() {
		return MultiCellPartGeometry.TRACE;
	}

	private static OctahedralGroup group(Variant variant) {
		Variant.SimpleModelState state = variant.modelState();
		return Quadrant.fromXYZAngles(state.x(), state.y(), state.z());
	}

	// --- Cuisson ---------------------------------------------------------------------------------------------------------

	/**
	 * Entrée d'état de bloc {@code spacecraft:multicell_part} : une variante vanilla ({@code model}, {@code x}, {@code y}, {@code z}),
	 * {@code uvlock} refusé (au décodage comme à la construction : {@code MaterialInfo} ne dépend alors plus seulement de l'élément).
	 */
	public record Unbaked(Variant variant) implements CustomUnbakedBlockStateModel {
		public static final Identifier ID = SpaceCraft.id("multicell_part");
		public static final MapCodec<Unbaked> MAP_CODEC = Variant.MAP_CODEC.flatXmap(Unbaked::of, unbaked -> DataResult.success(unbaked.variant()));

		public Unbaked {
			if (variant.modelState().uvLock()) {
				throw new IllegalArgumentException("uvlock refusé par " + ID + " : " + variant.modelLocation());
			}
		}

		private static DataResult<Unbaked> of(Variant variant) {
			return variant.modelState().uvLock()
				? DataResult.error(() -> "uvlock refusé par " + ID + " : " + variant.modelLocation())
				: DataResult.success(new Unbaked(variant));
		}

		@Override
		public MapCodec<Unbaked> codec() {
			return MAP_CODEC;
		}

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			variant.resolveDependencies(resolver);
		}

		/** Racine propre (H3) : {@code compute} au premier niveau, jamais depuis une autre clé partagée. */
		@Override
		public BlockStateModel.UnbakedRoot asRoot() {
			return new Root(variant);
		}

		/**
		 * Modèle imbriqué dans un autre (liste pondérée, composite ; jamais dans les états du mod) : déjà sous un {@code compute}, donc
		 * une géométrie privée sans clé partagée.
		 */
		@Override
		public BlockStateModel bake(ModelBaker baker) {
			MultiCellPartGeometry geometry = MultiCellPartGeometry.bake(baker, variant.modelLocation());
			return geometry.lazy() ? new MultiCellPartModel(geometry, group(variant)) : new SingleVariant(variant.bake(baker));
		}
	}

	/**
	 * Racine d'une entrée d'états : un modèle cuit par entrée, partagé par tous les états qu'elle couvre (comme
	 * {@code SimpleCachedUnbakedRoot}) ; première instance publiée gardée, une cuisson concurrente perdante est jetée.
	 * <p><b>Cache partagé entre bakers.</b> Le modèle cuit est gardé dans la racine ({@code baked}), et non dans le cache d'opérations
	 * du baker comme {@code SimpleCachedUnbakedRoot} (une clé partagée par racine imbriquerait le {@code compute} de la géométrie,
	 * H3) : tout baker qui cuirait la même racine recevrait le modèle, donc la géométrie, du premier. Sans effet en pratique : une
	 * racine naît du décodage des états d'un rechargement, et seul le baker de ce rechargement ({@code ModelBakery#bakeModels}) la
	 * cuit ; ne pas réutiliser une racine d'un rechargement à l'autre.
	 */
	public static final class Root implements BlockStateModel.UnbakedRoot {
		private final Variant variant;
		private final OctahedralGroup group;
		private final AtomicReference<BlockStateModel> baked = new AtomicReference<>();

		Root(Variant variant) {
			this.variant = variant;
			this.group = group(variant);
		}

		@Override
		public BlockStateModel bake(BlockState state, ModelBaker baker) {
			BlockStateModel known = baked.get();
			if (known != null) {
				return known;
			}
			// Premier niveau : appelé par ModelBakery#bakeModels (ParallelMapTransform), jamais depuis un autre compute (H3).
			MultiCellPartGeometry geometry = baker.compute(new GeometryKey(variant.modelLocation()));
			BlockStateModel model = geometry.lazy()
				? new MultiCellPartModel(geometry, group)
				: new SingleVariant(SimpleModelWrapper.bake(baker, variant.modelLocation(), BlockModelRotation.get(group)));
			BlockStateModel witness = baked.compareAndExchange(null, model);
			return witness != null ? witness : model;
		}

		@Override
		public Object visualEqualityGroup(BlockState state) {
			return this;
		}

		/** Variante décodée de l'entrée (test d'équivalence : maillon variante → modèle et groupe). */
		@VisibleForTesting
		public Variant variant() {
			return variant;
		}

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			variant.resolveDependencies(resolver);
		}
	}

	/** Clé partagée du baker : la géométrie d'un modèle, une par rechargement pour toutes les entrées et tous les blocs qui le désignent. */
	record GeometryKey(Identifier model) implements ModelBaker.SharedOperationKey<MultiCellPartGeometry> {
		@Override
		public MultiCellPartGeometry compute(ModelBaker baker) {
			return MultiCellPartGeometry.bake(baker, model);
		}
	}
}
