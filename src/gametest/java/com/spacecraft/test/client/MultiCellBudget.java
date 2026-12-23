package com.spacecraft.test.client;

import com.mojang.math.OctahedralGroup;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.multicell.MultiCellPartGeometry;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.content.block.armor.shape.PolygonQuads;
import com.spacecraft.test.mixin.LoadingOverlayAccessor;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Mesures de budget des modèles (MULTICELL_DESIGN, étapes 0 et 7, critères 3 et 4 ; levier L2, docs/MULTICELL_L2_DESIGN.md §6.2) :
 * nombre d'états de bloc (total, du mod, par bloc suivi), quads distincts (identité des {@link BakedQuad}) des modèles d'états, et
 * temps de <b>cuisson</b> des ressources (médiane de trois) : du lancement de {@code reloadResourcePacks} à la fin du rechargement
 * lui-même ({@code ReloadInstance#done} de l'écran de chargement), <b>fondus de l'écran exclus</b> (au moins 1 s d'entrée et 2 s de
 * sortie, qui faisaient l'essentiel de l'ancienne mesure, environ 2,9 s quel que soit le contenu). Chaque mesure attend ensuite la
 * disparition de l'écran de chargement : tant qu'il est affiché, le jeu est en pause ({@code LoadingOverlay#isPauseScreen}) et le
 * serveur intégré ne fait tiquer ni les block entities ni les mondes ; une scène posée juste après tournerait à vide. Écrit dans le
 * journal et dans {@code multicell_budget.txt} du dossier du jeu.
 * <p>Comptage sous L2 ({@link #countNow}) : un état {@link MultiCellPartModel} n'est <b>pas</b> parcouru par {@code collectParts}
 * (ce serait matérialiser sa rotation, et la mesure mesurerait sa propre matérialisation, H6) ; chaque géométrie compte sa part
 * d'identité dans les quads cuits, ses rotations déjà publiées dans les quads matérialisés, et
 * {@code quads d'identité × groupes désignés hors identité} dans le <b>potentiel</b> (pire cas mémoire, indicatif, non borné). Un état à
 * textures connectées ({@link ConnectedModel}) compte sa part sans voisins dans les quads cuits, et tout ce qu'il garde d'autre dans
 * les quads matérialisés ({@link RetainedQuads} : tuiles et faces peintes cuites par le rendu), avec la table des
 * formes ({@link PolygonQuads}). Leur pire cas est borné par {@code ModelQuadBudgetTest}.
 * <ul>
 *   <li>{@link #measure} (après trois rechargements, cache vide) <b>échoue</b> au-delà de {@link #MAX_BAKED_QUADS} quads cuits
 *       (identité et hors L2), ou de {@link #MAX_DISTINCT_QUADS} sans aucun état L2 (bascule à {@code false}).</li>
 *   <li>{@link #sceneCheck} (sans rechargement, après une scène) <b>échoue</b> au-delà de {@link #MAX_SCENE_QUADS} quads cuits et
 *       matérialisés (ou de {@link #MAX_DISTINCT_QUADS} sans L2).</li>
 * </ul>
 * Repli silencieux : chaque mesure <b>échoue</b> si les états de bloc du mod déclarent des entrées {@code spacecraft:multicell_part} et
 * qu'un bloc qui en déclare n'a aucun état chargé en {@link MultiCellPartModel} (type d'état non enregistré à l'exécution : le budget
 * ne mesurerait plus le levier) ({@link #checkLazyLoaded}).
 * <p>Sans client, le même total est borné dans {@code ./gradlew build} par {@code ModelQuadBudgetTest}, qui reprend la part hors du mod
 * mesurée ici dans {@value #REFERENCE} : chaque mesure la compare à cette référence (vanilla, ou Sodium et Iris) et <b>échoue</b>
 * au-delà de la tolérance du fichier, pour que la borne du build ne parte pas d'une valeur périmée.
 */
final class MultiCellBudget {
	/** Plafond des quads distincts de tous les modèles d'états sans le levier L2 (bascule à {@code false}). */
	static final int MAX_DISTINCT_QUADS = 600_000;
	/** Plafond des quads cuits (identité des géométries L2 et modèles hors L2), juste après un rechargement. */
	static final int MAX_BAKED_QUADS = 300_000;
	/** Plafond des quads cuits et des rotations matérialisées, après une scène. */
	static final int MAX_SCENE_QUADS = 300_000;
	/** Référence des quads hors du mod, partagée avec {@code ModelQuadBudgetTest} (ressource du mod de test). */
	static final String REFERENCE = "/spacecraft_quad_budget.properties";

	/**
	 * Mesure : états (total, du mod) ; quads cuits (identité L2 et hors L2) et quads matérialisés (rotations L2 publiées), au total et
	 * pour le mod ; potentiel (quads d'identité × groupes désignés hors identité) ; géométries et états L2 ; cuisson médiane (NaN sans
	 * rechargement) ; détail des blocs suivis.
	 */
	record Report(int states, int modStates, int bakedQuads, int modBakedQuads, int cachedQuads, int modCachedQuads, long potentialQuads,
		int lazyGeometries, int lazyStates, double reloadMedianMs, List<String> tracked) {
		String format() {
			String reload = Double.isNaN(reloadMedianMs) ? "sans rechargement" : String.format(Locale.ROOT, "cuisson médiane des ressources %.0f ms",
				reloadMedianMs);
			return String.format(Locale.ROOT, "états de bloc %d (mod %d) ; quads cuits %d (mod %d) ; rotations matérialisées %d quads (mod %d) ; "
				+ "total %d ; potentiel %d ; géométries L2 %d (%d états) ; %s ; %s", states, modStates, bakedQuads, modBakedQuads, cachedQuads,
				modCachedQuads, bakedQuads + cachedQuads, potentialQuads, lazyGeometries, lazyStates, reload, String.join(", ", tracked));
		}
	}

	private MultiCellBudget() {
	}

	/** Mesure complète après trois rechargements (cache L2 vide), les blocs {@code tracked} (identifiants du mod) détaillés. */
	static Report measure(ClientGameTestContext context, String label, String... tracked) {
		double[] reloads = new double[3];
		for (int i = 0; i < reloads.length; i++) {
			reloads[i] = reload(context);
		}
		java.util.Arrays.sort(reloads);
		context.runOnClient(MultiCellBudget::checkLazyLoaded);
		Report report = context.computeOnClient(minecraft -> countNow(minecraft, reloads[1], tracked));
		write(context, "[MultiCell] " + label + " : " + report.format() + String.format(Locale.ROOT, " ; cuissons %.0f / %.0f / %.0f ms",
			reloads[0], reloads[1], reloads[2]));
		int max = report.lazyGeometries() == 0 ? MAX_DISTINCT_QUADS : MAX_BAKED_QUADS;
		if (report.bakedQuads() > max) {
			throw new AssertionError("[MultiCell] " + label + " : " + report.bakedQuads() + " quads cuits > " + max + (report.lazyGeometries() == 0
				? " (sans levier L2)" : " (identité et hors L2)") + " : budget des modèles (docs/MULTICELL_L2_DESIGN.md) avant tout nouveau bloc");
		}
		checkOutsideMod(label, report);
		return report;
	}

	/**
	 * Mesure sans rechargement, après une scène : quads cuits et rotations matérialisées par le rendu ; échec au-delà de
	 * {@link #MAX_SCENE_QUADS} (ou de {@link #MAX_DISTINCT_QUADS} sans L2).
	 */
	static Report sceneCheck(ClientGameTestContext context, String label, String... tracked) {
		context.runOnClient(MultiCellBudget::checkLazyLoaded);
		Report report = context.computeOnClient(minecraft -> countNow(minecraft, Double.NaN, tracked));
		write(context, "[MultiCell] " + label + " : " + report.format());
		int max = report.lazyGeometries() == 0 ? MAX_DISTINCT_QUADS : MAX_SCENE_QUADS;
		long total = (long) report.bakedQuads() + report.cachedQuads();
		if (total > max) {
			throw new AssertionError("[MultiCell] " + label + " : " + total + " quads cuits et matérialisés > " + max
				+ " : budget des modèles (docs/MULTICELL_L2_DESIGN.md)");
		}
		checkOutsideMod(label, report);
		return report;
	}

	/**
	 * Blocs du mod dont le fichier d'états de bloc chargé déclare au moins une entrée {@code spacecraft:multicell_part} (texte du JSON,
	 * indépendant du décodage). Fil du client.
	 */
	static Set<Identifier> declaredLazyBlocks(Minecraft minecraft) {
		String marker = "\"" + MultiCellPartModel.Unbaked.ID + "\"";
		Set<Identifier> declared = new TreeSet<>();
		Map<Identifier, Resource> files = minecraft.getResourceManager().listResources("blockstates",
			id -> id.getNamespace().equals(SpaceCraft.MOD_ID) && id.getPath().endsWith(".json"));
		for (Map.Entry<Identifier, Resource> file : files.entrySet()) {
			String text;
			try (BufferedReader reader = file.getValue().openAsReader()) {
				text = reader.lines().collect(Collectors.joining("\n"));
			} catch (IOException e) {
				throw new AssertionError("[MultiCell] états de bloc " + file.getKey() + " illisibles : " + e, e);
			}
			if (text.contains(marker)) {
				String path = file.getKey().getPath();
				declared.add(SpaceCraft.id(path.substring("blockstates/".length(), path.length() - ".json".length())));
			}
		}
		return declared;
	}

	/**
	 * Échoue si un bloc dont les états de bloc déclarent {@code spacecraft:multicell_part} n'a aucun état chargé en
	 * {@link MultiCellPartModel} : codec non enregistré à l'exécution, repli silencieux. Fil du client.
	 */
	static void checkLazyLoaded(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		List<String> silent = new ArrayList<>();
		for (Identifier id : declaredLazyBlocks(minecraft)) {
			Block block = BuiltInRegistries.BLOCK.getValue(id);
			if (block.getStateDefinition().getPossibleStates().stream().noneMatch(state -> models.get(state) instanceof MultiCellPartModel)) {
				silent.add(id.toString());
			}
		}
		if (!silent.isEmpty()) {
			throw new AssertionError("[MultiCell] états de bloc déclarant " + MultiCellPartModel.Unbaked.ID + " sans aucun état L2 chargé (type "
				+ "d'état non enregistré à l'exécution ?) : " + silent);
		}
	}

	private static void write(ClientGameTestContext context, String line) {
		SpaceCraft.LOGGER.info(line);
		context.runOnClient(minecraft -> {
			Path file = minecraft.gameDirectory.toPath().resolve("multicell_budget.txt");
			try {
				Files.writeString(file, line + System.lineSeparator(), java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
			} catch (IOException e) {
				SpaceCraft.LOGGER.warn("[MultiCell] écriture du budget impossible : {}", e.toString());
			}
		});
	}

	/**
	 * Quads hors du mod ({@code (cuits + matérialisés) − (part du mod)}) comparés à la référence de {@value #REFERENCE} pour le jeu de
	 * mods chargé : vanilla, ou Sodium et Iris (configuration mesurée en compat) ; un autre jeu n'a pas de référence (journalisé). Les
	 * états hors du mod ne sont jamais L2 : la référence vaut avec ou sans le levier.
	 */
	private static void checkOutsideMod(String label, Report report) {
		FabricLoader loader = FabricLoader.getInstance();
		boolean sodium = loader.isModLoaded("sodium");
		boolean iris = loader.isModLoaded("iris");
		boolean distantHorizons = loader.isModLoaded("distanthorizons");
		String key = !sodium && !iris && !distantHorizons ? "outside_mod.vanilla" : sodium && iris && !distantHorizons ? "outside_mod.compat" : null;
		int measured = report.bakedQuads() + report.cachedQuads() - report.modBakedQuads() - report.modCachedQuads();
		if (key == null) {
			SpaceCraft.LOGGER.info("[MultiCell] {} : {} quads hors du mod, sans référence pour ce jeu de mods de compatibilité", label, measured);
			return;
		}
		Properties reference = new Properties();
		try (InputStream stream = MultiCellBudget.class.getResourceAsStream(REFERENCE)) {
			if (stream == null) {
				throw new AssertionError("[MultiCell] référence " + REFERENCE + " introuvable");
			}
			reference.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
		} catch (IOException e) {
			throw new AssertionError("[MultiCell] référence " + REFERENCE + " illisible : " + e, e);
		}
		int expected = Integer.parseInt(reference.getProperty(key).trim());
		int tolerance = Integer.parseInt(reference.getProperty("tolerance").trim());
		SpaceCraft.LOGGER.info("[MultiCell] {} : {} quads hors du mod, référence {} ({}) à {} près", label, measured, expected, key, tolerance);
		if (Math.abs(measured - expected) > tolerance) {
			throw new AssertionError("[MultiCell] " + label + " : " + measured + " quads hors du mod, la référence " + key + " de " + REFERENCE
				+ " en donne " + expected + " (tolérance " + tolerance + ") : la borne de ModelQuadBudgetTest part d'une valeur périmée, "
				+ "reporter la mesure dans le fichier");
		}
	}

	/**
	 * Durée (ms) de la cuisson d'un rechargement complet des ressources : du lancement à {@code ReloadInstance#done} (fin du dernier
	 * écouteur de rechargement, cuisson des modèles comprise), relevée par le fil qui la termine ; puis attente de la fin du rechargement
	 * côté jeu (futur de {@code reloadResourcePacks}) et de la disparition de l'écran de chargement (jeu de nouveau en marche).
	 */
	static double reload(ClientGameTestContext context) {
		AtomicReference<CompletableFuture<Void>> future = new AtomicReference<>();
		long[] start = new long[1];
		AtomicLong done = new AtomicLong();
		context.waitFor(minecraft -> minecraft.gui.overlay() == null, 2400);
		context.runOnClient(minecraft -> {
			start[0] = System.nanoTime();
			future.set(minecraft.reloadResourcePacks());
			if (!(minecraft.gui.overlay() instanceof LoadingOverlayAccessor overlay)) {
				throw new AssertionError("rechargement sans écran de chargement : " + minecraft.gui.overlay());
			}
			overlay.spacecrafttest$reload().done().whenComplete((result, error) -> done.set(System.nanoTime()));
		});
		context.waitFor(minecraft -> future.get().isDone() && done.get() != 0L, 2400);
		context.waitFor(minecraft -> minecraft.gui.overlay() == null, 2400);
		return (done.get() - start[0]) / 1.0e6;
	}

	/** Quads d'un ensemble d'états : identité et rotations publiées des géométries L2 (sans matérialiser), {@code collectParts} sinon. */
	private static final class Tally {
		final Set<BakedQuad> baked = Collections.newSetFromMap(new IdentityHashMap<>());
		final Set<BakedQuad> cached = Collections.newSetFromMap(new IdentityHashMap<>());
		final Map<MultiCellPartGeometry, Set<OctahedralGroup>> geometries = new IdentityHashMap<>();
		/** Quads gardés par les modèles à textures connectées, peinture comprise. */
		private final RetainedQuads connected = new RetainedQuads();
		int lazyStates;
		private final List<BlockStateModelPart> parts = new ArrayList<>();
		private final RandomSource random = RandomSource.create(42L);

		/** Un état ; {@code mod} : ensembles du mod à remplir aussi (null hors du mod). */
		void add(BlockStateModel model, Tally mod) {
			if (model instanceof MultiCellPartModel lazy) {
				// H6 : pas de collectParts, qui matérialiserait la rotation.
				lazyStates++;
				geometries.computeIfAbsent(lazy.geometry(), g -> EnumSet.noneOf(OctahedralGroup.class)).add(lazy.group());
				if (mod != null) {
					mod.add(model, null);
				}
				return;
			}
			if (model instanceof ConnectedModel) {
				connected.collect(model, cached);
				if (mod != null) {
					mod.connected.collect(model, mod.cached);
				}
			}
			parts.clear();
			random.setSeed(42L);
			model.collectParts(random, parts);
			for (BlockStateModelPart part : parts) {
				collect(part, baked);
				if (mod != null) {
					collect(part, mod.baked);
				}
			}
		}

		/** Parts des géométries relevées : identité dans {@link #baked}, rotations publiées (hors identité) dans {@link #cached}. */
		long close() {
			long potential = 0;
			for (Map.Entry<MultiCellPartGeometry, Set<OctahedralGroup>> entry : geometries.entrySet()) {
				MultiCellPartGeometry geometry = entry.getKey();
				collect(geometry.identity(), baked);
				geometry.forEachCached((group, part) -> {
					if (group != OctahedralGroup.IDENTITY) {
						collect(part, cached);
					}
				});
				long rotations = entry.getValue().stream().filter(group -> group != OctahedralGroup.IDENTITY).count();
				potential += geometry.identityQuadCount() * rotations;
			}
			cached.removeAll(baked);
			return potential;
		}
	}

	/** Comptage sans rechargement ni matérialisation (H6). */
	static Report countNow(Minecraft minecraft, double reloadMs, String[] tracked) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		Tally all = new Tally();
		Tally mod = new Tally();
		int modStates = 0;
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			boolean ours = SpaceCraft.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
			modStates += ours ? 1 : 0;
			all.add(models.get(state), ours ? mod : null);
		}
		long potential = all.close();
		mod.close();
		List<String> details = new ArrayList<>();
		for (String id : tracked) {
			Block block = BuiltInRegistries.BLOCK.getValue(SpaceCraft.id(id));
			Tally quads = new Tally();
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				quads.add(models.get(state), null);
			}
			quads.close();
			details.add(id + " " + block.getStateDefinition().getPossibleStates().size() + " états / " + quads.baked.size() + " quads cuits + "
				+ quads.cached.size() + " matérialisés (" + quads.geometries.size() + " géométries L2)");
		}
		return new Report(Block.BLOCK_STATE_REGISTRY.size(), modStates, all.baked.size(), mod.baked.size(),
			all.cached.size() + PolygonQuads.count(), mod.cached.size() + PolygonQuads.count(),
			potential, all.geometries.size(), all.lazyStates, reloadMs, details);
	}

	private static void collect(BlockStateModelPart part, Set<BakedQuad> into) {
		into.addAll(part.getQuads(null));
		for (Direction direction : Direction.values()) {
			into.addAll(part.getQuads(direction));
		}
	}
}
