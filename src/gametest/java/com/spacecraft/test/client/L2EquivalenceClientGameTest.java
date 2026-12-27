package com.spacecraft.test.client;

import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellPartGeometry;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.test.client.L2Reference.Couple;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Équivalence au bit près du levier L2 (docs/MULTICELL_L2_DESIGN.md §7), sur l'écran titre : un rechargement relève, pour chaque état
 * des blocs à empreinte et des blocs d'une case en relief, la cuisson vanilla de son couple (modèle, groupe) et le candidat L2 ({@link L2Reference}), puis
 * <ul>
 *   <li>chaque couple recensé est comparé ({@link QuadEquivalence}) : 0 écart exigé ; chaque bloc à empreinte a au moins un couple ;</li>
 *   <li>avant de choisir le mode : {@link MultiCellBudget#checkLazyLoaded} (des états de bloc qui déclarent
 *       {@code spacecraft:multicell_part} sans aucun état L2 chargé échouent). Sans {@code MultiCellPartModel.register()} à l'exécution,
 *       ces fichiers d'états ne se décodent pas et vanilla pose le modèle manquant sur tous leurs états
 *       ({@code ModelManager#createBlockStateToModelDispatch}) : sans ce contrôle, le test passerait en mode « avant » et seule la
 *       couverture (aucun couple relevé pour ces blocs) échouerait ;</li>
 *   <li>mode « après » (états {@link MultiCellPartModel}) : chaque bloc a au moins un état L2, aucune particule manquante,
 *       {@code collectParts} rend la part publiée (même instance d'un appel à l'autre), particule et drapeaux égaux à la référence, et
 *       les drapeaux de chaque rotation égaux à ceux de l'identité ;</li>
 *   <li>chemin des chunks (mode « après ») : pour un état de chaque couple L2, ce qu'émet {@code emitQuads} du modèle L2 est identique,
 *       quad par quad, à ce qu'émet un {@code SingleVariant} de la référence ({@link EmittedQuads}), sans face cachée puis avec deux
 *       faces cachées, puis avec un état de feuilles et {@code cutoutLeaves} faux (branche {@code forceOpaque}) ;</li>
 *   <li>repli (mode « après ») : une copie de géométrie dont la recette lève à la cuisson ({@code failing}) rend, au rendu, la part
 *       manquante pour chaque rotation hors identité, sans exception, avec une seule ligne de journal ;</li>
 *   <li>contrôle négatif : la référence d'un groupe comparée au candidat d'un autre doit différer (sinon le comparateur est aveugle) ;
 *       mutations : une UV, une position, une direction, un {@code MaterialInfo} (autre valeur, puis autre instance égale), deux quads
 *       permutés ; chacune doit être relevée par {@link QuadEquivalence} et, sauf l'instance égale, par {@link EmittedQuads} ;</li>
 *   <li>course : 8 fils matérialisent les 24 groupes de 20 copies vides ({@code fresh}) des plus grosses géométries, dans un ordre
 *       mélangé, 5 tours : une seule instance par groupe pour tous, celle du cache, équivalente à la référence.</li>
 * </ul>
 * Puis les tables sont vidées et les ressources rechargées (les tests suivants du même lancement n'en héritent pas). Rejoué sous
 * {@code -PwithCompatMods=sodium,iris}, la référence est la cuisson vanilla du même environnement.
 */
public class L2EquivalenceClientGameTest implements FabricClientGameTest {
	private static final int MAX_GAPS = 20;
	private static final int RACE_GEOMETRIES = 20;
	private static final int RACE_THREADS = 8;
	private static final int RACE_ROUNDS = 5;
	private static final @Nullable Direction[] SIDES = {null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST,
		Direction.EAST};
	/** Faces cachées de l'émission : aucune, puis le haut et l'ouest. */
	private static final List<Predicate<@Nullable Direction>> CULLS = List.of(side -> false, side -> side == Direction.UP || side == Direction.WEST);
	private static final String EQUAL_INSTANCE = "MaterialInfo (instance égale)";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		L2Reference.clear();
		L2Reference.install(context);
		try {
			L2Reference.active = true;
			MultiCellBudget.reload(context);
		} finally {
			L2Reference.active = false;
		}
		try {
			context.runOnClient(L2EquivalenceClientGameTest::check);
		} finally {
			L2Reference.clear();
			MultiCellBudget.reload(context);
		}
	}

	private static void check(Minecraft minecraft) {
		// Codec absent à l'exécution : modèle manquant sur tous les états des blocs déclarant L2, d'où un faux mode « avant » sans ce contrôle.
		MultiCellBudget.checkLazyLoaded(minecraft);
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		boolean after = false;
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			if (models.get(state) instanceof MultiCellPartModel) {
				after = true;
				break;
			}
		}
		String mode = after ? "après" : "avant";
		if (!L2Reference.errors.isEmpty()) {
			fail("relevé (mode " + mode + ")", new ArrayList<>(L2Reference.errors));
		}
		Map<BlockState, Couple> states = Map.copyOf(L2Reference.states);
		Set<BlockState> lazyStates = Set.copyOf(L2Reference.lazyStates);
		Set<Couple> couples = new TreeSet<>(Comparator.comparing((Couple c) -> c.model().toString()).thenComparing(c -> c.group().ordinal()));
		couples.addAll(states.values());
		check(!couples.isEmpty(), "[L2] aucun couple relevé (mode " + mode + ") : plugin de référence inactif ?");

		// Couverture : chaque bloc à empreinte, et chaque bloc d'une case en relief (un état L2 publié), a au moins un couple ; en mode « après », au moins un état L2 et aucune particule manquante.
		List<Block> reliefBlocks = BuiltInRegistries.BLOCK.stream().filter(block -> block instanceof FootprintBlock
			|| block.getStateDefinition().getPossibleStates().stream().anyMatch(state -> models.get(state) instanceof MultiCellPartModel)).toList();
		for (Block block : reliefBlocks) {
			String id = BuiltInRegistries.BLOCK.getKey(block).toString();
			check(states.keySet().stream().anyMatch(state -> state.getBlock() == block), "[L2] " + id + " : aucun couple relevé (mode " + mode + ")");
			if (after) {
				boolean lazy = false;
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					BlockStateModel model = models.get(state);
					lazy |= model instanceof MultiCellPartModel;
					check(!model.particleMaterial().sprite().contents().name().equals(MissingTextureAtlasSprite.getLocation()),
						"[L2] " + state + " : particule manquante (texture absente de l'atlas, ou modèle manquant)");
				}
				check(lazy, "[L2] " + id + " : aucun état L2 (mode après)");
			}
		}
		if (after) {
			for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
				check((models.get(state) instanceof MultiCellPartModel) == lazyStates.contains(state), "[L2] " + state
					+ " : état L2 du jeu de modèles publié absent du relevé L2, ou l'inverse");
			}
		}

		// Équivalence de chaque couple recensé.
		Set<MultiCellPartGeometry> geometries = Collections.newSetFromMap(new IdentityHashMap<>());
		int compared = 0;
		long quads = 0;
		for (Couple couple : couples) {
			BlockStateModelPart reference = L2Reference.references.get(couple);
			MultiCellPartGeometry candidate = L2Reference.candidates.get(couple);
			check(reference != null && candidate != null, "[L2] " + couple + " : référence ou candidat absent");
			geometries.add(candidate);
			BlockStateModelPart part = candidate.part(couple.group());
			List<String> gaps = QuadEquivalence.compare(reference, part);
			if (!gaps.isEmpty()) {
				fail(couple.model() + " / " + couple.group().getSerializedName() + " (mode " + mode + ")", gaps);
			}
			compared++;
			quads += candidate.identityQuadCount();
		}
		long identityQuads = geometries.stream().mapToLong(MultiCellPartGeometry::identityQuadCount).sum();
		// Géométries désignées par un état L2, et les autres (couples des états restés vanilla : cases intérieures, cages, treillis).
		Set<MultiCellPartGeometry> lazyGeometries = Collections.newSetFromMap(new IdentityHashMap<>());
		for (BlockState state : lazyStates) {
			lazyGeometries.add(L2Reference.candidates.get(states.get(state)));
		}
		Set<String> others = new TreeSet<>();
		for (MultiCellPartGeometry geometry : geometries) {
			if (!lazyGeometries.contains(geometry)) {
				others.add(geometry.model().getPath().replaceFirst("^block/", ""));
			}
		}

		// Niveau modèle (mode « après »).
		if (after) {
			RandomSource random = RandomSource.create(42L);
			for (BlockState state : lazyStates) {
				Couple couple = states.get(state);
				if (!(models.get(state) instanceof MultiCellPartModel model)) {
					throw new AssertionError("[L2] " + state + " : pas un état L2 dans le jeu de modèles publié");
				}
				check(model.geometry() == L2Reference.candidates.get(couple) && model.group() == couple.group(),
					"[L2] " + state + " : géométrie ou groupe publié différent du relevé");
				BlockStateModelPart expected = model.geometry().part(model.group());
				for (int call = 0; call < 2; call++) {
					List<BlockStateModelPart> parts = new ArrayList<>();
					model.collectParts(random, parts);
					check(parts.size() == 1 && parts.getFirst() == expected, "[L2] " + state + " : collectParts ne rend pas la part publiée (appel " + call
						+ ")");
				}
				BlockStateModelPart reference = L2Reference.references.get(couple);
				check(model.particleMaterial().equals(reference.particleMaterial()), "[L2] " + state + " : particule différente de la référence");
				check(model.materialFlags() == reference.materialFlags(), "[L2] " + state + " : drapeaux de matériau différents de la référence");
			}
			for (MultiCellPartGeometry geometry : geometries) {
				int identity = geometry.identity().materialFlags();
				geometry.forEachCached((group, part) -> check(part.materialFlags() == identity,
					"[L2] " + geometry.model() + " / " + group.getSerializedName() + " : drapeaux " + part.materialFlags() + " ≠ identité " + identity));
			}
		}

		String emitted = after ? emitted(models, states, lazyStates) : "chemin des chunks non comparé (mode avant)";
		String mutations = mutations(couples);
		String negative = negativeControl(couples);
		String race = race(couples);
		String fallback = after ? fallback(lazyGeometries) : "repli non testé (mode avant)";
		long lazyCouples = lazyStates.stream().map(states::get).distinct().count();
		SpaceCraft.LOGGER.info("[L2] équivalence (mode {}) : {} couples comparés / {} recensés ({} quads), 0 écart, dont {} couples d'états L2 ({} "
			+ "états) ; {} géométries ({} quads d'identité), dont {} désignées par un état L2 et {} par des états restés vanilla {} ; {} blocs en "
			+ "relief couverts ; {} ; {} ; {} ; {} ; {}", mode, compared, couples.size(), quads, lazyCouples, lazyStates.size(), geometries.size(),
			identityQuads, lazyGeometries.size(), geometries.size() - lazyGeometries.size(), others, reliefBlocks.size(), emitted, negative,
			mutations, race, fallback);
	}

	/**
	 * Chemin des chunks : pour un état de chaque couple L2, {@code emitQuads} du modèle L2 contre celui d'un {@code SingleVariant} de la
	 * référence (le chemin des états vanilla, {@code SingleVariantMixin}), avec chaque jeu de faces cachées de {@link #CULLS}.
	 */
	private static String emitted(BlockStateModelSet models, Map<BlockState, Couple> states, Set<BlockState> lazyStates) {
		Map<Couple, BlockState> sample = new HashMap<>();
		for (BlockState state : lazyStates) {
			sample.putIfAbsent(states.get(state), state);
		}
		long emittedQuads = 0;
		for (Map.Entry<Couple, BlockState> entry : sample.entrySet()) {
			BlockState state = entry.getValue();
			SingleVariant vanilla = new SingleVariant(L2Reference.references.get(entry.getKey()));
			for (int c = 0; c < CULLS.size(); c++) {
				List<EmittedQuads.Emitted> wanted = EmittedQuads.emit(vanilla, state, CULLS.get(c));
				List<String> gaps = EmittedQuads.compare(wanted, EmittedQuads.emit(models.get(state), state, CULLS.get(c)));
				if (!gaps.isEmpty()) {
					fail("chemin des chunks, " + state + " (faces cachées " + c + ")", gaps);
				}
				emittedQuads += wanted.size();
			}
		}
		check(emittedQuads > 0, "[L2] chemin des chunks : aucun quad émis");
		return "chemin des chunks : " + sample.size() + " couples × " + CULLS.size() + " jeux de faces cachées, " + emittedQuads
			+ " quads émis identiques ; " + forceOpaque(models, sample);
	}

	/**
	 * Branche {@code forceOpaque} d'{@code emitQuads} (feuilles opaques, {@code cutoutLeaves} faux) : pour les couples dont l'émission
	 * normale a au moins un quad hors de la couche opaque (sinon le premier couple), émission avec un état de feuilles, comparée à
	 * {@code SingleVariant} ; tous les quads doivent sortir en {@code SOLID}. L'option est rétablie ensuite.
	 */
	private static String forceOpaque(BlockStateModelSet models, Map<Couple, BlockState> sample) {
		BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
		List<Map.Entry<Couple, BlockState>> chosen = new ArrayList<>();
		for (Map.Entry<Couple, BlockState> entry : sample.entrySet()) {
			if (EmittedQuads.emit(models.get(entry.getValue()), entry.getValue(), side -> false).stream()
				.anyMatch(quad -> quad.refs()[1] != ChunkSectionLayer.SOLID)) {
				chosen.add(entry);
			}
		}
		boolean nonOpaque = !chosen.isEmpty();
		if (!nonOpaque) {
			chosen.add(sample.entrySet().iterator().next());
		}
		var option = Minecraft.getInstance().options.cutoutLeaves();
		boolean previous = option.get();
		// Changer cutoutLeaves fait passer le préréglage graphique à CUSTOM : relevé ici, rétabli après l'option.
		var options = Minecraft.getInstance().options;
		var preset = options.graphicsPreset();
		var presetBefore = preset.get();
		long quads = 0;
		try {
			option.set(false);
			for (Map.Entry<Couple, BlockState> entry : chosen) {
				SingleVariant vanilla = new SingleVariant(L2Reference.references.get(entry.getKey()));
				List<EmittedQuads.Emitted> wanted = EmittedQuads.emit(vanilla, leaves, side -> false);
				List<EmittedQuads.Emitted> actual = EmittedQuads.emit(models.get(entry.getValue()), leaves, side -> false);
				List<String> gaps = EmittedQuads.compare(wanted, actual);
				if (!gaps.isEmpty()) {
					fail("forceOpaque, " + entry.getValue(), gaps);
				}
				check(actual.stream().allMatch(quad -> quad.refs()[1] == ChunkSectionLayer.SOLID), "[L2] forceOpaque, " + entry.getValue()
					+ " : quad hors de la couche opaque");
				quads += actual.size();
			}
		} finally {
			option.set(previous);
			preset.set(presetBefore);
		}
		return "forceOpaque : " + chosen.size() + " couples (" + (nonOpaque ? "émission normale hors de la couche opaque" : "tous opaques")
			+ "), " + quads + " quads émis identiques, tous en SOLID";
	}

	/**
	 * Repli d'une rotation qui lève : copie {@code failing()} d'une géométrie L2 (une recette impossible à cuire) ; pour chacun des
	 * 24 groupes propres, {@code collectParts} puis {@code emitQuads} d'un {@link MultiCellPartModel} sur cette copie : aucune
	 * exception, la part manquante du baker publiée (l'identité pour le groupe identité), et une seule ligne « impossible à cuire » au
	 * journal pour la géométrie. L'appender est posé, le temps du test, sur la configuration de journal qui sert déjà le journal du mod
	 * (la racine), filtré par nom : {@code Logger#addAppender} créerait une configuration propre au journal du mod, qui reprend
	 * l'additivité de la racine (fausse) et le coupe de ses sorties pour toute la suite du lancement.
	 */
	private static String fallback(Set<MultiCellPartGeometry> lazyGeometries) {
		// Première géométrie cuite normalement (recettes et part manquante, donc pas rejetée par le contrôle d'atlas), par identifiant
		// de modèle : l'ordre d'une IdentityHashMap n'est pas stable d'une exécution à l'autre.
		MultiCellPartGeometry broken = lazyGeometries.stream()
			.filter(geometry -> geometry.lazy() && geometry.recipeCount() > 0 && geometry.missingPart() != null)
			.min(Comparator.comparing(geometry -> geometry.model().toString()))
			.map(MultiCellPartGeometry::failing)
			.orElseThrow(() -> new AssertionError("[L2] repli : aucune géométrie L2 cuite normalement"));
		String id = broken.model().toString();
		List<String> lines = new CopyOnWriteArrayList<>();
		String name = SpaceCraft.LOGGER.getName();
		Logger logger = (Logger) LogManager.getLogger(name);
		LoggerConfig config = logger.getContext().getConfiguration().getLoggerConfig(name);
		AbstractAppender appender = new AbstractAppender("spacecraft-l2-fallback", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String message = event.getMessage().getFormattedMessage();
				if (name.equals(event.getLoggerName()) && message.contains("impossible à cuire") && message.contains(id)) {
					lines.add(message);
				}
			}
		};
		appender.start();
		config.addAppender(appender, null, null);
		RandomSource random = RandomSource.create(42L);
		BlockState state = Blocks.STONE.defaultBlockState();
		int missing = 0;
		try {
			for (OctahedralGroup group : properGroups()) {
				MultiCellPartModel model = new MultiCellPartModel(broken, group);
				List<BlockStateModelPart> parts = new ArrayList<>();
				model.collectParts(random, parts);
				EmittedQuads.emit(model, state, side -> false);
				BlockStateModelPart expected = group == OctahedralGroup.IDENTITY ? broken.identity() : broken.missingPart();
				check(parts.size() == 1 && parts.getFirst() == expected, "[L2] repli, " + id + " / " + group.getSerializedName()
					+ " : la part rendue n'est pas " + (group == OctahedralGroup.IDENTITY ? "l'identité" : "la part manquante"));
				check(broken.cached(group) == expected, "[L2] repli, " + id + " / " + group.getSerializedName() + " : part publiée inattendue");
				if (expected == broken.missingPart()) {
					missing++;
				}
			}
		} finally {
			config.removeAppender(appender.getName());
			appender.stop();
		}
		check(lines.size() == 1, "[L2] repli, " + id + " : " + lines.size() + " lignes « impossible à cuire » au journal au lieu d'une");
		return "repli : " + id + ", " + missing + " rotations qui lèvent, part manquante publiée, aucune exception, 1 ligne au journal";
	}

	/**
	 * Auto-test des comparateurs par mutation d'une référence : chaque mutation doit être relevée par {@link QuadEquivalence} et, sauf
	 * l'instance égale de {@code MaterialInfo} (l'émission copie des valeurs), par {@link EmittedQuads}. La copie sans mutation doit être
	 * sans écart pour les deux (la reconstruction elle-même est fidèle).
	 */
	private static String mutations(Set<Couple> couples) {
		SimpleModelWrapper source = null;
		Direction bucket = null;
		search:
		for (Couple couple : couples) {
			if (L2Reference.references.get(couple) instanceof SimpleModelWrapper wrapper) {
				for (Direction side : SIDES) {
					List<BakedQuad> quads = wrapper.getQuads(side);
					if (quads.size() >= 2 && !quads.get(0).position0().equals(quads.get(1).position0())) {
						source = wrapper;
						bucket = side;
						break search;
					}
				}
			}
		}
		if (source == null) {
			throw new AssertionError("[L2] mutations : aucune référence avec deux quads distincts dans un seau");
		}
		Map<String, Function<List<BakedQuad>, List<BakedQuad>>> cases = new LinkedHashMap<>();
		cases.put("UV", quads -> replaceFirst(quads, q -> new BakedQuad(q.position0(), q.position1(), q.position2(), q.position3(),
			q.packedUV0() ^ 1L, q.packedUV1(), q.packedUV2(), q.packedUV3(), q.direction(), q.materialInfo())));
		cases.put("position", quads -> replaceFirst(quads, q -> new BakedQuad(nudge(q.position0()), q.position1(), q.position2(), q.position3(),
			q.packedUV0(), q.packedUV1(), q.packedUV2(), q.packedUV3(), q.direction(), q.materialInfo())));
		cases.put("direction", quads -> replaceFirst(quads, q -> new BakedQuad(q.position0(), q.position1(), q.position2(), q.position3(),
			q.packedUV0(), q.packedUV1(), q.packedUV2(), q.packedUV3(), q.direction().getOpposite(), q.materialInfo())));
		cases.put("MaterialInfo (teinte)", quads -> replaceFirst(quads, q -> new BakedQuad(q.position0(), q.position1(), q.position2(),
			q.position3(), q.packedUV0(), q.packedUV1(), q.packedUV2(), q.packedUV3(), q.direction(),
			material(q.materialInfo(), q.materialInfo().tintIndex() + 1))));
		cases.put(EQUAL_INSTANCE, quads -> replaceFirst(quads, q -> new BakedQuad(q.position0(), q.position1(), q.position2(), q.position3(),
			q.packedUV0(), q.packedUV1(), q.packedUV2(), q.packedUV3(), q.direction(), material(q.materialInfo(), q.materialInfo().tintIndex()))));
		cases.put("permutation", quads -> {
			List<BakedQuad> swapped = new ArrayList<>(quads);
			Collections.swap(swapped, 0, 1);
			return swapped;
		});
		BlockState state = Blocks.STONE.defaultBlockState();
		List<EmittedQuads.Emitted> wanted = EmittedQuads.emit(new SingleVariant(source), state, CULLS.getFirst());
		SimpleModelWrapper copy = rebuild(source, bucket, Function.identity());
		check(QuadEquivalence.compare(source, copy).isEmpty(), "[L2] mutations : copie non mutée avec écarts (QuadEquivalence)");
		check(EmittedQuads.compare(wanted, EmittedQuads.emit(new SingleVariant(copy), state, CULLS.getFirst())).isEmpty(),
			"[L2] mutations : copie non mutée avec écarts (EmittedQuads)");
		List<String> missed = new ArrayList<>();
		for (Map.Entry<String, Function<List<BakedQuad>, List<BakedQuad>>> mutation : cases.entrySet()) {
			SimpleModelWrapper mutated = rebuild(source, bucket, mutation.getValue());
			if (QuadEquivalence.compare(source, mutated).isEmpty()) {
				missed.add(mutation.getKey() + " : non relevée par QuadEquivalence");
			}
			boolean silent = EmittedQuads.compare(wanted, EmittedQuads.emit(new SingleVariant(mutated), state, CULLS.getFirst())).isEmpty();
			boolean expectSilent = mutation.getKey().equals(EQUAL_INSTANCE);
			if (silent != expectSilent) {
				missed.add(mutation.getKey() + (silent ? " : non relevée par EmittedQuads" : " : écart d'EmittedQuads sur des valeurs égales"));
			}
		}
		if (!missed.isEmpty()) {
			fail("mutations", missed);
		}
		return "mutations : " + cases.size() + " relevées (" + String.join(", ", cases.keySet()) + ")";
	}

	/** Copie de la part, le seau {@code bucket} passé par {@code mutation} (mêmes seaux dans le même ordre, donc même {@code getAll}). */
	private static SimpleModelWrapper rebuild(SimpleModelWrapper source, @Nullable Direction bucket,
		Function<List<BakedQuad>, List<BakedQuad>> mutation) {
		QuadCollection.Builder builder = new QuadCollection.Builder();
		for (Direction side : SIDES) {
			List<BakedQuad> quads = side == bucket ? mutation.apply(source.getQuads(side)) : source.getQuads(side);
			for (BakedQuad quad : quads) {
				if (side == null) {
					builder.addUnculledFace(quad);
				} else {
					builder.addCulledFace(side, quad);
				}
			}
		}
		return new SimpleModelWrapper(builder.build(), source.useAmbientOcclusion(), source.particleMaterial());
	}

	private static List<BakedQuad> replaceFirst(List<BakedQuad> quads, Function<BakedQuad, BakedQuad> change) {
		List<BakedQuad> changed = new ArrayList<>(quads);
		changed.set(0, change.apply(quads.getFirst()));
		return changed;
	}

	/** Position au dernier bit de x changé. */
	private static Vector3fc nudge(Vector3fc position) {
		return new Vector3f(Float.intBitsToFloat(Float.floatToRawIntBits(position.x()) ^ 1), position.y(), position.z());
	}

	private static BakedQuad.MaterialInfo material(BakedQuad.MaterialInfo base, int tintIndex) {
		return new BakedQuad.MaterialInfo(base.sprite(), base.layer(), base.itemRenderType(), tintIndex, base.shade(), base.lightEmission());
	}

	/** La référence d'un groupe comparée au candidat d'un autre doit différer : le comparateur n'est pas aveugle. */
	private static String negativeControl(Set<Couple> couples) {
		Map<MultiCellPartGeometry, List<OctahedralGroup>> groups = new IdentityHashMap<>();
		for (Couple couple : couples) {
			groups.computeIfAbsent(L2Reference.candidates.get(couple), g -> new ArrayList<>()).add(couple.group());
		}
		List<MultiCellPartGeometry> ordered = groups.keySet().stream().filter(g -> g.recipeCount() > 0 && groups.get(g).size() >= 2)
			.sorted(Comparator.comparingInt(MultiCellPartGeometry::recipeCount).reversed()).toList();
		check(!ordered.isEmpty(), "[L2] contrôle négatif : aucun modèle désigné dans deux groupes avec des quads");
		MultiCellPartGeometry geometry = ordered.getFirst();
		List<OctahedralGroup> designated = groups.get(geometry);
		OctahedralGroup referenceGroup = designated.getFirst();
		BlockStateModelPart reference = L2Reference.references.get(new Couple(geometry.model(), referenceGroup));
		for (OctahedralGroup other : designated) {
			if (other == referenceGroup) {
				continue;
			}
			List<String> gaps = QuadEquivalence.compare(reference, geometry.part(other));
			if (!gaps.isEmpty()) {
				return "contrôle négatif en échec comme attendu (" + geometry.model() + " " + referenceGroup.getSerializedName() + " contre "
					+ other.getSerializedName() + " : " + gaps.size() + " écarts)";
			}
		}
		throw new AssertionError("[L2] comparateur aveugle : " + geometry.model() + ", référence " + referenceGroup.getSerializedName()
			+ " égale aux candidats de tous les autres groupes " + designated);
	}

	/** Les 24 groupes propres (rotations sans réflexion) : ceux que désignent les variantes, angles x, y et z par quarts de tour. */
	private static Set<OctahedralGroup> properGroups() {
		Set<OctahedralGroup> own = new LinkedHashSet<>();
		for (Quadrant x : Quadrant.values()) {
			for (Quadrant y : Quadrant.values()) {
				for (Quadrant z : Quadrant.values()) {
					own.add(Quadrant.fromXYZAngles(x, y, z));
				}
			}
		}
		check(own.size() == 24, "[L2] " + own.size() + " groupes propres (24 attendus)");
		return own;
	}

	/** Matérialisation concurrente : une seule instance par groupe pour tous les fils, celle du cache, équivalente à la référence. */
	private static String race(Set<Couple> couples) {
		Set<OctahedralGroup> own = properGroups();
		OctahedralGroup[] groups = own.toArray(OctahedralGroup[]::new);
		Map<MultiCellPartGeometry, Integer> designated = new IdentityHashMap<>();
		for (Couple couple : couples) {
			designated.merge(L2Reference.candidates.get(couple), 1, Integer::sum);
		}
		List<MultiCellPartGeometry> picked = designated.keySet().stream()
			.filter(g -> g.recipeCount() > 0 && own.stream().allMatch(group -> L2Reference.references.containsKey(new Couple(g.model(), group))))
			.sorted(Comparator.comparingInt(MultiCellPartGeometry::recipeCount).reversed()).limit(RACE_GEOMETRIES).toList();
		check(picked.size() == RACE_GEOMETRIES, "[L2] course : " + picked.size() + " géométries désignées dans les 24 groupes (" + RACE_GEOMETRIES
			+ " attendues)");
		List<MultiCellPartGeometry> fresh = picked.stream().map(MultiCellPartGeometry::fresh).toList();
		BlockStateModelPart[][][] seen = new BlockStateModelPart[RACE_THREADS][fresh.size()][groups.length];
		List<String> errors = Collections.synchronizedList(new ArrayList<>());
		CyclicBarrier barrier = new CyclicBarrier(RACE_THREADS);
		List<Thread> threads = new ArrayList<>();
		for (int t = 0; t < RACE_THREADS; t++) {
			int thread = t;
			threads.add(new Thread(() -> {
				Random random = new Random(thread);
				List<int[]> pairs = new ArrayList<>();
				for (int g = 0; g < fresh.size(); g++) {
					for (int k = 0; k < groups.length; k++) {
						pairs.add(new int[] {g, k});
					}
				}
				try {
					for (int round = 0; round < RACE_ROUNDS; round++) {
						Collections.shuffle(pairs, random);
						barrier.await(60, TimeUnit.SECONDS);
						for (int[] pair : pairs) {
							BlockStateModelPart part = fresh.get(pair[0]).part(groups[pair[1]]);
							BlockStateModelPart before = seen[thread][pair[0]][pair[1]];
							if (before == null) {
								seen[thread][pair[0]][pair[1]] = part;
							} else if (before != part) {
								errors.add("fil " + thread + ", tour " + round + " : instance changée pour " + fresh.get(pair[0]).model() + " / "
									+ groups[pair[1]].getSerializedName());
							}
						}
					}
				} catch (Exception e) {
					errors.add("fil " + thread + " : " + e);
				}
			}, "spacecraft-l2-race-" + t));
		}
		threads.forEach(Thread::start);
		for (Thread thread : threads) {
			try {
				thread.join(TimeUnit.SECONDS.toMillis(120));
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError("[L2] course interrompue", e);
			}
			check(!thread.isAlive(), "[L2] course : " + thread.getName() + " ne termine pas");
		}
		if (!errors.isEmpty()) {
			fail("course", errors);
		}
		for (int g = 0; g < fresh.size(); g++) {
			MultiCellPartGeometry geometry = fresh.get(g);
			for (int k = 0; k < groups.length; k++) {
				BlockStateModelPart published = geometry.cached(groups[k]);
				for (int t = 0; t < RACE_THREADS; t++) {
					check(seen[t][g][k] == published, "[L2] course : " + geometry.model() + " / " + groups[k].getSerializedName() + ", fil " + t
						+ " : instance différente de celle du cache");
				}
				List<String> gaps = QuadEquivalence.compare(L2Reference.references.get(new Couple(geometry.model(), groups[k])), published);
				if (!gaps.isEmpty()) {
					fail("course, " + geometry.model() + " / " + groups[k].getSerializedName(), gaps);
				}
			}
		}
		return "course : " + fresh.size() + " géométries × " + groups.length + " groupes × " + RACE_THREADS + " fils × " + RACE_ROUNDS
			+ " tours, une instance par groupe";
	}

	private static void fail(String what, List<String> gaps) {
		List<String> first = gaps.subList(0, Math.min(MAX_GAPS, gaps.size()));
		throw new AssertionError("[L2] " + what + " : " + gaps.size() + " écarts, dont :\n  " + String.join("\n  ", first));
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
