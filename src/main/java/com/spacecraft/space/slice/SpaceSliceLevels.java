package com.spacecraft.space.slice;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.LevelStem;
import org.jspecify.annotations.Nullable;

/**
 * Tranches de l'espace à l'exécution (P6C_DESIGN §D.4, §E) : clés de niveau, indice d'une dimension, tranches présentes et
 * leurs niveaux. Partie Minecraft de {@link SpaceSlices} (qui reste en Java pur, sans autre classe Minecraft que
 * {@code Vec3}).
 *
 * <ul>
 *   <li><b>Indice d'une dimension</b> : déduit du nom de sa clé ({@link SpaceSlices#indexOf}), la règle commune au serveur
 *       et au client (qui ne connaît que son niveau courant, et pas le registre {@code LEVEL_STEM}). Le résultat est gardé
 *       par identité de clé (les clés sont internées, la table retient donc les siennes) : une lecture de table par appel,
 *       sans allocation, sur les chemins chauds (gravité de chaque entité, météo).</li>
 *   <li><b>Tranches présentes</b> : découvertes au démarrage du serveur ({@code SERVER_STARTING}, avant la création des
 *       niveaux) dans le registre {@code LEVEL_STEM} ; la plage retenue est la plage contiguë qui contient la tranche 0 (une
 *       tranche isolée au-delà d'un trou reste un niveau de l'espace, mais sans passage), refermée en boucle verticale
 *       ({@link SpaceSlices.Range}). Changer le nombre de tranches = régénérer les données
 *       ({@link SpaceSlices#SLICES_PER_SIDE}) ; la boucle suit.</li>
 *   <li><b>Surcharge de test</b> ({@link TestHooks#sliceLevels()}) : le serveur de GameTest n'a pas l'espace ; une
 *       correspondance imposée (End = tranche 0, Nether = tranche 1…) remplace alors entièrement la règle du nom et le
 *       registre, pour l'indice comme pour la plage et les niveaux.</li>
 * </ul>
 * Mesure (journal) : temps de création des niveaux de tranche au démarrage, entre deux événements {@code ServerLevelEvents.LOAD}
 * consécutifs (émis juste après chaque constructeur de {@code ServerLevel}, dans {@code MinecraftServer#createLevels}). Les
 * niveaux sont créés dans l'ordre du {@code HashMap} du registre (tranches, Nether et End mêlés) ; celui qui suit l'overworld
 * n'est pas mesuré (l'écart comprend la préparation du point d'apparition) : le journal donne le nombre de niveaux mesurés.
 */
public final class SpaceSliceLevels {
	/** Valeur de la table des noms pour une clé qui n'est pas une tranche. */
	private static final Integer NOT_A_SLICE = Integer.MIN_VALUE;
	/** Indice d'après le nom de clé, par identité de clé ; {@link #NOT_A_SLICE} si ce n'est pas un nom de tranche. */
	private static final Map<ResourceKey<Level>, Integer> BY_NAME = new ConcurrentHashMap<>();

	/** Tranches présentes du serveur en cours ; null hors serveur (client d'un serveur distant, tests unitaires). */
	private static volatile @Nullable Present present;

	/** Mesure du démarrage : instant du dernier {@code ServerLevelEvents.LOAD}, et s'il s'agissait de l'overworld. */
	private static long lastLevelLoadNanos;
	private static boolean lastLoadWasOverworld;
	private static long sliceCreationNanos;
	private static int slicesMeasured;
	private static long serverStartingNanos;

	private SpaceSliceLevels() {
	}

	/**
	 * Tranches présentes d'un serveur : plage contiguë autour de 0 et clé de niveau de chacune (par indice). {@code range}
	 * est null si la tranche 0 manque (pack de données retiré, serveur de GameTest).
	 */
	private record Present(SpaceSlices.@Nullable Range range, Map<Integer, ResourceKey<Level>> keys) {
		static final Present NONE = new Present(null, Map.of());

		static Present of(Map<Integer, ResourceKey<Level>> found) {
			if (!found.containsKey(0)) {
				return NONE;
			}
			int lowest = 0;
			while (found.containsKey(lowest - 1)) {
				lowest--;
			}
			int highest = 0;
			while (found.containsKey(highest + 1)) {
				highest++;
			}
			Map<Integer, ResourceKey<Level>> keys = new TreeMap<>();
			for (int slice = lowest; slice <= highest; slice++) {
				keys.put(slice, found.get(slice));
			}
			return new Present(new SpaceSlices.Range(lowest, highest), Map.copyOf(keys));
		}
	}

	/** Branche la découverte des tranches et la mesure du démarrage sur le cycle de vie du serveur. */
	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTING.register(SpaceSliceLevels::onServerStarting);
		ServerLevelEvents.LOAD.register(SpaceSliceLevels::onLevelLoad);
		ServerLifecycleEvents.SERVER_STARTED.register(SpaceSliceLevels::onServerStarted);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> present = null);
	}

	// --- Clés --------------------------------------------------------------------------------------------------------

	/** Identifiant canonique de la tranche ({@code spacecraft:space}, {@code spacecraft:space_up3}…). */
	public static Identifier id(int slice) {
		return Identifier.fromNamespaceAndPath(SpaceSlices.NAMESPACE, SpaceSlices.path(slice));
	}

	/** Clé de niveau canonique de la tranche, sans regarder si elle est présente ni la surcharge de test. */
	public static ResourceKey<Level> key(int slice) {
		return ResourceKey.create(Registries.DIMENSION, id(slice));
	}

	/** Clé de {@code LevelStem} canonique de la tranche (datagen). */
	public static ResourceKey<LevelStem> stemKey(int slice) {
		return ResourceKey.create(Registries.LEVEL_STEM, id(slice));
	}

	// --- Indice d'une dimension ----------------------------------------------------------------------------------------

	/** La dimension est une tranche de l'espace (surcharge de test, sinon nom de la clé). Chemin chaud : sans allocation. */
	public static boolean isSlice(ResourceKey<Level> dimension) {
		Map<ResourceKey<Level>, Integer> forced = TestHooks.sliceLevels();
		if (forced != null) {
			return forced.containsKey(dimension);
		}
		return !NOT_A_SLICE.equals(byName(dimension));
	}

	/** Indice de tranche de la dimension, ou vide si ce n'en est pas une. */
	public static OptionalInt indexOf(ResourceKey<Level> dimension) {
		Map<ResourceKey<Level>, Integer> forced = TestHooks.sliceLevels();
		Integer index = forced != null ? forced.get(dimension) : byName(dimension);
		return index == null || NOT_A_SLICE.equals(index) ? OptionalInt.empty() : OptionalInt.of(index);
	}

	/** Indice de tranche du niveau, ou vide si ce n'en est pas une. */
	public static OptionalInt indexOf(Level level) {
		return indexOf(level.dimension());
	}

	private static Integer byName(ResourceKey<Level> dimension) {
		Integer cached = BY_NAME.get(dimension);
		if (cached != null) {
			return cached;
		}
		Identifier id = dimension.identifier();
		OptionalInt parsed = SpaceSlices.indexOf(id.getNamespace(), id.getPath());
		Integer index = parsed.isPresent() ? Integer.valueOf(parsed.getAsInt()) : NOT_A_SLICE;
		BY_NAME.putIfAbsent(dimension, index);
		return index;
	}

	// --- Tranches présentes ------------------------------------------------------------------------------------------

	/**
	 * Plage des tranches présentes : celle de la surcharge de test, sinon celle découverte au démarrage du serveur. Null si
	 * la tranche 0 manque ou hors serveur (client d'un serveur distant).
	 */
	public static SpaceSlices.@Nullable Range range() {
		Map<ResourceKey<Level>, Integer> forced = TestHooks.sliceLevels();
		if (forced != null) {
			return forcedPresent(forced).range();
		}
		Present current = present;
		return current == null ? null : current.range();
	}

	/**
	 * Plage des tranches d'un ensemble de clés de niveau, d'après leurs noms ({@link SpaceSlices#indexOf}, sans la surcharge de
	 * test) : la plage contiguë qui contient la tranche 0, comme la découverte du serveur ; null si la tranche 0 manque. Sert au
	 * client (boucle verticale des fantômes), qui reçoit à la connexion la liste des niveaux du serveur mais pas son registre.
	 */
	public static SpaceSlices.@Nullable Range rangeOf(Iterable<ResourceKey<Level>> keys) {
		Map<Integer, ResourceKey<Level>> found = new TreeMap<>();
		for (ResourceKey<Level> key : keys) {
			Identifier id = key.identifier();
			OptionalInt slice = SpaceSlices.indexOf(id.getNamespace(), id.getPath());
			if (slice.isPresent()) {
				found.put(slice.getAsInt(), key);
			}
		}
		return Present.of(found).range();
	}

	/** Clé de niveau de la tranche présente {@code slice} (surcharge de test comprise), ou null si elle est absente. */
	public static @Nullable ResourceKey<Level> dimension(int slice) {
		Map<ResourceKey<Level>, Integer> forced = TestHooks.sliceLevels();
		Present current = forced != null ? forcedPresent(forced) : present;
		return current == null ? null : current.keys().get(slice);
	}

	/** Niveau de la tranche présente {@code slice}, ou null si elle est absente (ou son niveau pas encore créé). */
	public static @Nullable ServerLevel level(MinecraftServer server, int slice) {
		ResourceKey<Level> dimension = dimension(slice);
		return dimension == null ? null : server.getLevel(dimension);
	}

	/** Correspondance de test (validée par {@link TestHooks#setSliceLevels}, contiguë autour de 0), au plus 15 entrées. */
	private static Present forcedPresent(Map<ResourceKey<Level>, Integer> forced) {
		Map<Integer, ResourceKey<Level>> keys = new TreeMap<>();
		forced.forEach((dimension, slice) -> keys.put(slice, dimension));
		return Present.of(keys);
	}

	// --- Découverte et mesure ----------------------------------------------------------------------------------------

	private static void onServerStarting(MinecraftServer server) {
		serverStartingNanos = System.nanoTime();
		lastLevelLoadNanos = 0L;
		sliceCreationNanos = 0L;
		slicesMeasured = 0;
		Registry<LevelStem> stems = server.registryAccess().lookupOrThrow(Registries.LEVEL_STEM);
		Map<Integer, ResourceKey<Level>> found = new TreeMap<>();
		for (ResourceKey<LevelStem> stem : stems.registryKeySet()) {
			Identifier id = stem.identifier();
			OptionalInt slice = SpaceSlices.indexOf(id.getNamespace(), id.getPath());
			if (slice.isPresent()) {
				found.put(slice.getAsInt(), ResourceKey.create(Registries.DIMENSION, id));
			}
		}
		Present discovered = Present.of(found);
		present = discovered;
		if (discovered.range() == null) {
			if (!found.isEmpty()) {
				SpaceCraft.LOGGER.warn("Tranches de l'espace sans la tranche 0 ({}) : aucune n'est utilisée comme pile", found.keySet());
			}
			return;
		}
		if (discovered.keys().size() < found.size()) {
			SpaceCraft.LOGGER.warn("Tranches de l'espace hors de la plage contiguë {} : {} (sans passage)", discovered.range(), found.keySet());
		}
	}

	private static void onLevelLoad(MinecraftServer server, ServerLevel level) {
		long now = System.nanoTime();
		// L'écart après l'overworld comprend la préparation du point d'apparition : non représentatif, ignoré.
		if (lastLevelLoadNanos != 0L && !lastLoadWasOverworld && !NOT_A_SLICE.equals(byName(level.dimension()))) {
			sliceCreationNanos += now - lastLevelLoadNanos;
			slicesMeasured++;
		}
		lastLevelLoadNanos = now;
		lastLoadWasOverworld = level.dimension() == Level.OVERWORLD;
	}

	private static void onServerStarted(MinecraftServer server) {
		Present current = present;
		if (current == null || current.range() == null) {
			return;
		}
		int loaded = 0;
		for (ResourceKey<Level> dimension : current.keys().values()) {
			loaded += server.getLevel(dimension) != null ? 1 : 0;
		}
		SpaceCraft.LOGGER.info("Espace : {} tranches présentes ({} à {}), {} niveaux créés ; création de {} niveaux de tranche en {} ms"
				+ " ({} ms par niveau) ; démarrage du serveur en {} ms", current.keys().size(), current.range().lowest(),
			current.range().highest(), loaded, slicesMeasured, String.format(Locale.ROOT, "%.1f", sliceCreationNanos / 1.0e6),
			String.format(Locale.ROOT, "%.2f", slicesMeasured == 0 ? 0.0 : sliceCreationNanos / 1.0e6 / slicesMeasured),
			String.format(Locale.ROOT, "%.0f", (System.nanoTime() - serverStartingNanos) / 1.0e6));
	}

	/** Temps total (ns) de création des niveaux de tranche mesurés au dernier démarrage, et leur nombre (tests, journal). */
	public static long lastSliceCreationNanos() {
		return sliceCreationNanos;
	}

	public static int lastSlicesMeasured() {
		return slicesMeasured;
	}
}
