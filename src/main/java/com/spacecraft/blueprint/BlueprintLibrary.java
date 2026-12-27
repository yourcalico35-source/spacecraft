package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Util;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/**
 * Bibliothèque des plans (P9_DESIGN §9.2, bibliothèque globale du 2026-10-29, §9.6) : un dossier <b>commun à tous les mondes</b>,
 * {@code <dossier du jeu>/blueprints/} ({@link #root()} : en solo le dossier de l'instance du joueur, sur un serveur dédié celui
 * du serveur), résolu une fois en chemin réel (lien symbolique ou jonction suivis). Un fichier NBT compressé par plan, au nom
 * lisible tiré du nom du plan ({@code Mon vaisseau.nbt}, doublons {@code Mon vaisseau (2).nbt}, {@link BlueprintFileNames}) ;
 * l'identifiant, l'auteur et le reste sont dans le fichier, au même format qu'avant ({@link BlueprintData#CODEC}). Les plans sont
 * immuables : jamais réécrits, seulement supprimés (commande ou à la main). L'objet {@code blueprint} n'en porte que la référence ;
 * le projecteur en garde une copie.
 *
 * <p><b>Index</b> ({@link BlueprintIndex}) : reconstruit en parcourant le dossier à l'ouverture (repris de la bibliothèque
 * précédente du même dossier dans le même processus : en solo, un second monde ne relit que ce qui a changé), tenu à jour par
 * l'enregistrement et la suppression, et relu à chaque {@code /blueprint list} ({@link #refreshAsync}) : seuls les fichiers dont
 * la signature (taille, date de modification) a changé sont relus, sur le fil d'entrées-sorties, puis le résultat est appliqué
 * sur le fil du serveur. Un fichier ajouté, renommé ou supprimé à la main est ainsi pris en compte au plus tard à la liste
 * suivante. Un fichier illisible, trop gros, en double (même identifiant) ou en collision de nom est signalé ({@link #ignored()},
 * journal) et ignoré : il n'empêche jamais le démarrage ni la liste. Les doublons et les collisions sont recalculés à chaque
 * relecture, sans relire leurs fichiers : supprimer l'un des fichiers rend l'identifiant à l'autre.
 *
 * <p><b>Migration</b> ({@link #migrateFrom}) : au démarrage, les plans de l'ancienne bibliothèque du monde
 * ({@code <monde>/data/spacecraft/blueprints/<uuid>.nbt}) jamais migrés y sont copiés, une fois par identifiant
 * ({@link BlueprintMigration}) ; l'ancien dossier n'est jamais touché.
 *
 * <p>Quotas : {@link BlueprintSettings#perPlayer} plans par auteur (les fichiers sans auteur n'en font pas partie ; l'hôte d'une
 * partie solo et les opérateurs en sont exemptés, {@code BlueprintCapture}), {@link BlueprintSettings#total} au total,
 * {@link BlueprintSettings#MAX_BLOCKS} blocs par plan (côté serveur ; l'enveloppe {@link BlueprintSettings.Limits#CEILING} à la
 * lecture et sur le PC du joueur). Cache LRU de {@link BlueprintSettings#cacheSize} plans. Fil du serveur, sauf
 * le parcours asynchrone (sans état partagé).
 *
 * <p><b>Côté client</b> (bibliothèque côté client, 2026-12-05) : {@link #openLocal} ouvre la même bibliothèque sur le dossier du
 * PC du joueur, sans serveur ; son fil propriétaire est alors celui du client (tout ce qui est dit du « fil du serveur » vaut pour
 * lui), et tous ses plans sont à lui (règles du solo, aucun joueur connu).
 */
public final class BlueprintLibrary {
	/** Nom du dossier de la bibliothèque dans le dossier du jeu. */
	public static final String FOLDER = "blueprints";
	/** Fichiers de plan au plus pris en compte dans le dossier (au-delà : ignorés, une ligne au journal). */
	public static final int MAX_FILES = 8_192;
	/** Relecture synchrone du dossier (plan introuvable) au plus une fois par intervalle (ms). */
	private static final long SYNC_REFRESH_INTERVAL_MS = 2_000L;
	/** Au-delà de ce nombre de fichiers connus, la relecture d'un plan introuvable se fait en tâche de fond. */
	private static final int SYNC_REFRESH_MAX_FILES = 512;
	/** Fichiers relus au plus par une relecture synchrone (plan introuvable) ; les autres le sont en tâche de fond. */
	public static final int SYNC_READ_BUDGET = 16;
	/** Durée de validité d'un auteur « inconnu du serveur » (ms) : il devient connu dès qu'il rejoint. */
	private static final long UNKNOWN_AUTHOR_TTL_MS = 30_000L;
	private static final long KNOWN_FOREVER = Long.MAX_VALUE;
	/** Signature inconnue : le fichier sera relu au parcours suivant. */
	private static final BlueprintFiles.Stamp UNKNOWN_STAMP = new BlueprintFiles.Stamp(-1L, -1L);
	/** Âge minimal d'un fichier temporaire supprimé à l'ouverture (une heure, ms). */
	public static final long ORPHAN_AGE_MS = 3_600_000L;

	/** Résultat d'un enregistrement. */
	public sealed interface SaveResult {
		/** Enregistré dans le fichier {@code fileName} du dossier. */
		record Saved(BlueprintInfo info, String fileName) implements SaveResult {
		}

		/** Refusé ({@code limit} : la borne dépassée). */
		record Refused(Refusal reason, int limit) implements SaveResult {
		}
	}

	public enum Refusal {
		TOO_LARGE, PLAYER_QUOTA, TOTAL_QUOTA, IO_ERROR,
		/** Plus de {@link BlueprintSettings#MAX_SECTIONS} sections de 16³ (revue finale, I6). */
		TOO_SPREAD
	}

	/** Résultat d'une lecture de plan. */
	public sealed interface ReadResult {
		record Loaded(BlueprintData data, String fileName) implements ReadResult {
		}

		/** Aucun plan de cet identifiant (fichier supprimé, jamais connu). */
		record Missing() implements ReadResult {
		}

		/** Fichier présent mais refusé. */
		record Unreadable(String fileName, BlueprintFiles.Problem problem, String detail) implements ReadResult {
		}
	}

	/**
	 * Fichier du dossier ignoré (illisible, trop gros, identifiant en double, collision de nom…), avec la signature qui l'a fait
	 * ignorer. {@code info} : métadonnées d'un fichier lisible écarté (doublon, collision), qui reprend la place sans être relu si
	 * l'autre fichier disparaît ; null pour un fichier refusé.
	 */
	public record Ignored(String fileName, BlueprintFiles.Problem problem, String detail, BlueprintFiles.Stamp stamp,
		@Nullable BlueprintInfo info) {
		String key() {
			return BlueprintFileNames.key(fileName);
		}
	}

	/** Bilan d'une relecture du dossier ({@code deferred} : fichiers laissés à une relecture suivante). */
	public record RefreshReport(int added, int changed, int removed, int ignored, int deferred, long micros) {
	}

	/** Relation d'un joueur à un plan. */
	public enum Relation {
		/** Son plan (il en est l'auteur). */
		OWN,
		/** Plan sans auteur connu (déposé à la main, partagé) : visible et chargeable par tous. */
		SHARED,
		/** Plan d'un autre joueur. */
		OTHER
	}

	/** Fichier valide candidat à l'index pendant une relecture. */
	private record Candidate(String name, BlueprintInfo info, BlueprintFiles.Stamp stamp, boolean indexed) {
		String key() {
			return BlueprintFileNames.key(name);
		}

		/** Nom de fichier tiré du nom du plan (sans suffixe de copie) : il garde l'identifiant face à ses copies. */
		boolean canonical() {
			String stem = BlueprintFileNames.stemOf(name);
			return BlueprintFileNames.key(stem).equals(BlueprintFileNames.key(BlueprintFileNames.stem(info.name())));
		}
	}

	/**
	 * Gagnant d'un identifiant porté par plusieurs fichiers, indépendant de l'ordre de lecture : le nom tiré du nom du plan, puis
	 * le fichier le plus ancien, puis le nom le plus court, puis l'ordre des noms.
	 */
	private static final Comparator<Candidate> DUPLICATE_RANK = Comparator.comparing((Candidate candidate) -> !candidate.canonical())
		.thenComparingLong(candidate -> candidate.stamp().modified() < 0 ? Long.MAX_VALUE : candidate.stamp().modified())
		.thenComparingInt(candidate -> candidate.name().length())
		.thenComparing(Candidate::key)
		.thenComparing(Candidate::name);

	/** Index laissé par la dernière bibliothèque fermée de chaque dossier (même processus : mondes successifs en solo). */
	private record Snapshot(List<BlueprintIndex.Entry> entries, List<Ignored> ignored) {
	}

	private static final Map<Path, Snapshot> SNAPSHOTS = new ConcurrentHashMap<>();
	private static @Nullable BlueprintLibrary current;

	/** Serveur propriétaire, ou null (bibliothèque du client, {@link #openLocal}). */
	private final @Nullable MinecraftServer server;
	/** Fil propriétaire : celui qui tient l'index (serveur, ou client). */
	private final Executor owner;
	private final BooleanSupplier onOwnerThread;
	private final Path directory;
	/** Règles du serveur dédié : un plan n'est partagé que s'il est sans auteur. */
	private final boolean dedicatedRules;
	private final BlueprintIndex index = new BlueprintIndex();
	/** Fichiers ignorés, par nom exact. */
	private final Map<String, Ignored> ignored = new TreeMap<>();
	private final Map<UUID, BlueprintData> cache = new LinkedHashMap<>(16, 0.75F, true);
	/** Auteur → {@link #KNOWN_FOREVER} s'il est connu du serveur, sinon échéance de la réponse « inconnu ». */
	private final Map<UUID, Long> knownAuthors = new HashMap<>();
	/**
	 * Génération de la dernière modification de chaque clé de nom de fichier, pendant qu'un parcours asynchrone est en cours :
	 * son résultat, plus ancien, ne défait pas ce qui a été fait depuis son départ (enregistrement, suppression, relecture
	 * synchrone).
	 */
	private final Map<String, Long> touched = new HashMap<>();
	private long generation;
	private @Nullable CompletableFuture<RefreshReport> running;
	private @Nullable CompletableFuture<RefreshReport> queued;
	private long lastSyncRefresh = Long.MIN_VALUE / 2;
	private boolean truncatedReported;
	/** Plans en cours d'écriture sur le fil d'entrées-sorties ({@link #saveAsync}). */
	private final Set<UUID> saving = new HashSet<>();
	/**
	 * Une écriture de plan à la fois dans ce dossier ({@link #save} et {@link #saveAsync}) : deux écritures du même nom ne se
	 * croisent jamais, même là où la publication se replie sur un renommage (FAT, exFAT, sans liens durs).
	 */
	private final Object writeLock = new Object();
	private RefreshReport openingReport = new RefreshReport(0, 0, 0, 0, 0, 0L);
	private CompletableFuture<RefreshReport> opening = CompletableFuture.completedFuture(openingReport);
	private volatile boolean closed;

	private BlueprintLibrary(@Nullable MinecraftServer server, Executor owner, BooleanSupplier onOwnerThread, Path directory, boolean dedicatedRules) {
		this.server = server;
		this.owner = owner;
		this.onOwnerThread = onOwnerThread;
		this.directory = directory;
		this.dedicatedRules = dedicatedRules;
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(server -> get(server).migrateFrom(legacyDirectory(server), BlueprintMigration.get(server)));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			BlueprintLibrary library = current;
			if (library != null && library.server == server) {
				library.close();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			if (current != null && current.server == server) {
				current = null;
			}
		});
	}

	/**
	 * Dossier de la bibliothèque : {@code <dossier du jeu>/blueprints/}, sauf dans l'environnement de test, où le mod de test
	 * impose un dossier isolé ({@link TestHooks#blueprintRoot()}) : les tests n'écrivent jamais dans le vrai dossier.
	 */
	public static Path root() {
		Path hook = TestHooks.blueprintRoot();
		Path root = hook != null ? hook : FabricLoader.getInstance().getGameDir().resolve(FOLDER);
		return root.toAbsolutePath().normalize();
	}

	/** Ancienne bibliothèque du monde (avant le 2026-10-29) : {@code <monde>/data/spacecraft/blueprints/}. */
	public static Path legacyDirectory(MinecraftServer server) {
		return server.getWorldPath(LevelResource.DATA).resolve(SpaceCraft.MOD_ID).resolve("blueprints");
	}

	/** Bibliothèque du serveur (dossier {@link #root()}), ouverte et parcourue au premier appel. */
	public static BlueprintLibrary get(MinecraftServer server) {
		BlueprintLibrary library = current;
		if (library == null || library.server != server) {
			library = open(root(), server);
			current = library;
		}
		return library;
	}

	/**
	 * Ouvre une bibliothèque sur {@code directory}, aux règles de partage du serveur (dédié : partagé = sans auteur ; solo et
	 * réseau local : aussi les auteurs jamais venus). Le serveur en a une ({@link #get}) ; les tests en ouvrent d'autres sur des
	 * dossiers isolés.
	 */
	public static BlueprintLibrary open(Path directory, MinecraftServer server) {
		return open(directory, server, server.isDedicatedServer());
	}

	/**
	 * Ouvre une bibliothèque : dossier créé et résolu en chemin réel (lien ou jonction suivis), index repris de la dernière
	 * bibliothèque fermée du même dossier, temporaires orphelins supprimés, dossier parcouru. {@code dedicatedRules} différent du
	 * serveur : tests seulement (le serveur de GameTest se déclare dédié).
	 */
	public static BlueprintLibrary open(Path directory, MinecraftServer server, boolean dedicatedRules) {
		if (dedicatedRules != server.isDedicatedServer() && !TestHooks.available()) {
			throw new IllegalStateException("Règles de partage imposées hors de l'environnement de test");
		}
		Path folder = prepareFolder(directory);
		BlueprintLibrary library = new BlueprintLibrary(server, server, server::isSameThread, folder, dedicatedRules);
		library.start(SNAPSHOTS.get(folder));
		return library;
	}

	/**
	 * Ouvre une bibliothèque sans serveur (dossier du PC du joueur, côté client) : même index, mêmes bornes, mêmes écritures sans
	 * écrasement ; {@code owner} et {@code onOwnerThread} désignent son fil propriétaire (celui du client), où se terminent les
	 * relectures asynchrones. Règles du solo : aucun joueur n'y est connu, tous les plans sont visibles. Aucun accès au disque sur
	 * le fil appelant : le dossier est pris tel quel (chemin absolu normalisé ; un lien ou une jonction est suivi par le système),
	 * et le premier parcours, sur le fil d'entrées-sorties, le crée s'il manque, supprime les temporaires orphelins puis le relit
	 * (futur renvoyé par {@link #opening()}).
	 */
	public static BlueprintLibrary openLocal(Path directory, Executor owner, BooleanSupplier onOwnerThread) {
		Path folder = directory.toAbsolutePath().normalize();
		BlueprintLibrary library = new BlueprintLibrary(null, owner, onOwnerThread, folder, false);
		library.restore(SNAPSHOTS.get(folder));
		library.opening = library.launch(true);
		return library;
	}

	/** Dossier créé s'il manque, puis résolu en chemin réel (lien ou jonction suivis). */
	private static Path prepareFolder(Path directory) {
		Path folder = directory.toAbsolutePath().normalize();
		try {
			Files.createDirectories(folder);
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Plans : création du dossier {} impossible", folder, e);
		}
		try {
			folder = folder.toRealPath();
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("Plans : chemin réel du dossier {} introuvable", folder, e);
		}
		return folder;
	}

	private void start(@Nullable Snapshot snapshot) {
		restore(snapshot);
		removeOrphanTemporaries();
		RefreshReport report = refresh();
		openingReport = report;
		opening = CompletableFuture.completedFuture(report);
		SpaceCraft.LOGGER.info("Plans : bibliothèque {} : {} plan(s), {} fichier(s) ignoré(s), {} relu(s){}, parcourue en {} ms", directory,
			index.size(), ignored.size(), report.added() + report.changed(), snapshot != null ? " (index repris)" : "", report.micros() / 1000);
	}

	/** Index repris de la dernière bibliothèque fermée du même dossier (null : aucune). */
	private void restore(@Nullable Snapshot snapshot) {
		if (snapshot != null) {
			for (BlueprintIndex.Entry entry : snapshot.entries()) {
				index.put(entry);
			}
			for (Ignored file : snapshot.ignored()) {
				ignored.put(file.fileName(), file);
			}
		}
	}

	/**
	 * Premier parcours du dossier d'une bibliothèque côté client ({@link #openLocal}), terminé sur son fil propriétaire ; déjà
	 * terminé pour celle d'un serveur, parcourue à l'ouverture.
	 */
	public CompletableFuture<RefreshReport> opening() {
		return opening;
	}

	/**
	 * Ferme la bibliothèque (arrêt du serveur) : plus de relecture asynchrone ; l'index est gardé pour la prochaine bibliothèque du
	 * même dossier dans ce processus.
	 */
	public void close() {
		closed = true;
		SNAPSHOTS.put(directory, new Snapshot(index.entries(), List.copyOf(ignored.values())));
	}

	/** Fermée ({@link #close}) : plus de relecture asynchrone. */
	public boolean isClosed() {
		return closed;
	}

	/** Bilan du parcours de l'ouverture (avec un index repris, seuls les fichiers changés sont relus). */
	public RefreshReport openingReport() {
		return openingReport;
	}

	/** Dossier des plans (chemin réel). */
	public Path directory() {
		return directory;
	}

	public BlueprintIndex index() {
		return index;
	}

	/** Fichier du plan {@code id} d'après l'index, s'il est connu. */
	public Optional<Path> file(UUID id) {
		BlueprintIndex.Entry entry = index.entry(id);
		if (entry == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(BlueprintFileNames.resolveInside(directory, entry.fileName()));
		} catch (IOException e) {
			return Optional.empty();
		}
	}

	/** Fichiers du dossier ignorés (par nom). */
	public List<Ignored> ignored() {
		return List.copyOf(ignored.values());
	}

	/** Copies écartées du plan {@code id} (fichiers en double du même identifiant). */
	public List<String> duplicatesOf(UUID id) {
		List<String> names = new ArrayList<>();
		for (Ignored file : ignored.values()) {
			if (file.problem() == BlueprintFiles.Problem.DUPLICATE_ID && file.info() != null && file.info().id().equals(id)) {
				names.add(file.fileName());
			}
		}
		return names;
	}

	/** Vrai si le nom de fichier (clé {@link BlueprintFileNames#key}) est déjà pris par un fichier connu du dossier. */
	private boolean isTaken(String key) {
		if (index.hasFileKey(key)) {
			return true;
		}
		for (Ignored file : ignored.values()) {
			if (file.key().equals(key)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Octets des fichiers connus du dossier (plans indexés et fichiers ignorés), d'après leurs signatures : borne du dossier du client
	 * (un serveur ne peut pas le remplir sans fin).
	 */
	public long totalBytes() {
		long total = 0L;
		for (BlueprintIndex.Entry entry : index.entries()) {
			total += Math.max(0L, entry.stamp().size());
		}
		for (Ignored file : ignored.values()) {
			total += Math.max(0L, file.stamp().size());
		}
		return total;
	}

	/**
	 * Supprime les fichiers temporaires ({@code *.nbt.tmp}) laissés par une écriture interrompue (arrêt brutal) ; revue finale.
	 * Appelé à l'ouverture, avant toute écriture. Seulement ceux de plus de {@value #ORPHAN_AGE_MS} ms : en solo, la bibliothèque
	 * du client et celle du serveur intégré peuvent vivre sur le même dossier, et l'une ne doit pas retirer le temporaire que
	 * l'autre est en train d'écrire. Renvoie leur nombre.
	 */
	public int removeOrphanTemporaries() {
		return removeOrphanTemporaries(directory);
	}

	/** {@link #removeOrphanTemporaries()} sur {@code directory}, sans état : sûr depuis le fil d'entrées-sorties. */
	private static int removeOrphanTemporaries(Path directory) {
		if (!Files.isDirectory(directory)) {
			return 0;
		}
		int removed = 0;
		long before = System.currentTimeMillis() - ORPHAN_AGE_MS;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
			for (Path file : files) {
				String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
				if (!name.endsWith(BlueprintFileNames.EXTENSION + BlueprintFiles.TEMPORARY) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
					continue;
				}
				try {
					FileTime modified = Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS);
					if (modified.toMillis() <= before && Files.deleteIfExists(file)) {
						removed++;
					}
				} catch (IOException e) {
					SpaceCraft.LOGGER.warn("Plan : fichier temporaire {} impossible à supprimer", file, e);
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			SpaceCraft.LOGGER.warn("Plans : lecture du dossier {} impossible", directory, e);
		}
		if (removed > 0) {
			SpaceCraft.LOGGER.info("Plans : {} fichier(s) temporaire(s) orphelin(s) supprimé(s)", removed);
		}
		return removed;
	}

	// --- Écriture --------------------------------------------------------------------------------------

	/** Enregistre un nouveau plan, tous quotas vérifiés (blocs, sections, auteur, total), sous un nom de fichier libre. */
	public SaveResult save(BlueprintData data) {
		return save(data, false);
	}

	/**
	 * Enregistre un nouveau plan sous un nom de fichier libre ; quotas vérifiés : blocs, sections, total, et plans par auteur sauf
	 * si {@code exemptFromPlayerQuota} (hôte d'une partie solo, opérateur).
	 */
	public SaveResult save(BlueprintData data, boolean exemptFromPlayerQuota) {
		SaveResult.Refused refused = checkSave(data, exemptFromPlayerQuota);
		if (refused != null) {
			return refused;
		}
		String fileName;
		try {
			CompoundTag tag = BlueprintFiles.encode(data);
			synchronized (writeLock) {
				fileName = BlueprintFiles.writeNew(directory, BlueprintFileNames.stem(data.name()), temporary -> BlueprintFiles.writeCompressed(tag,
					temporary), this::isTaken);
			}
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.error("Plan {} : écriture impossible dans {}", data.id(), directory, e);
			return new SaveResult.Refused(Refusal.IO_ERROR, 0);
		}
		// Le fichier est écrit : il est indexé quoi qu'il arrive (jamais de fichier orphelin hors de l'index).
		index(data.info(), fileName);
		remember(data);
		return new SaveResult.Saved(data.info(), fileName);
	}

	/**
	 * Quotas et identifiant d'un plan à enregistrer ; le refus, ou null. Tailles : réglages du moment côté serveur ; sur le PC du
	 * joueur (aucun serveur), l'enveloppe, puisque le client ne connaît pas les réglages (le serveur les vérifie à l'envoi).
	 */
	private SaveResult.@Nullable Refused checkSave(BlueprintData data, boolean exemptFromPlayerQuota) {
		BlueprintSettings.Limits limits = server != null ? BlueprintSettings.Limits.current() : BlueprintSettings.Limits.CEILING;
		if (data.totalBlockCount() > limits.maxBlocks()) {
			return new SaveResult.Refused(Refusal.TOO_LARGE, limits.maxBlocks());
		}
		if (data.totalSectionCount() > limits.maxSections()) {
			return new SaveResult.Refused(Refusal.TOO_SPREAD, limits.maxSections());
		}
		if (!exemptFromPlayerQuota && data.author() != null && index.countBy(data.author()) >= BlueprintSettings.perPlayer) {
			return new SaveResult.Refused(Refusal.PLAYER_QUOTA, BlueprintSettings.perPlayer);
		}
		if (index.size() + saving.size() >= BlueprintSettings.total) {
			return new SaveResult.Refused(Refusal.TOTAL_QUOTA, BlueprintSettings.total);
		}
		BlueprintIndex.Entry existing = index.entry(data.id());
		if (existing != null || saving.contains(data.id())) {
			// Plans immuables : un identifiant déjà présent n'est jamais réécrit (revue finale).
			SpaceCraft.LOGGER.error("Plan {} : identifiant déjà utilisé par {}", data.id(), existing != null ? existing.fileName() : "une écriture en cours");
			return new SaveResult.Refused(Refusal.IO_ERROR, 0);
		}
		return null;
	}

	/**
	 * Comme {@link #save(BlueprintData, boolean)}, mais l'encodage, l'écriture du fichier et la lecture de ses attributs se font
	 * sur le fil d'entrées-sorties (bibliothèque côté client : un plan reçu du serveur n'est pas écrit sur le fil de rendu), une
	 * écriture à la fois ({@link #writeLock}). Quotas et identifiant vérifiés sur le fil propriétaire, noms de fichiers déjà connus
	 * relevés à ce moment ({@link BlueprintFiles#writeNew} n'écrase de toute façon jamais un fichier : un nom pris entre-temps passe
	 * au suivant) ; le fichier écrit est indexé au retour sur le fil propriétaire, où le futur se termine. Fil propriétaire.
	 */
	public CompletableFuture<SaveResult> saveAsync(BlueprintData data, boolean exemptFromPlayerQuota) {
		SaveResult.Refused refused = checkSave(data, exemptFromPlayerQuota);
		if (refused != null) {
			return CompletableFuture.completedFuture(refused);
		}
		Set<String> taken = new HashSet<>();
		for (BlueprintIndex.Entry entry : index.entries()) {
			taken.add(entry.key());
		}
		for (Ignored file : ignored.values()) {
			taken.add(file.key());
		}
		Path folder = directory;
		Object lock = writeLock;
		CompletableFuture<Written> writing;
		try {
			writing = CompletableFuture.supplyAsync(() -> {
				try {
					CompoundTag tag = BlueprintFiles.encode(data);
					String fileName;
					synchronized (lock) {
						fileName = BlueprintFiles.writeNew(folder, BlueprintFileNames.stem(data.name()), temporary -> BlueprintFiles.writeCompressed(tag,
							temporary), taken::contains);
					}
					return new Written(fileName, stampOf(folder, data.id(), fileName));
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}, Util.ioPool());
		} catch (RejectedExecutionException e) {
			return CompletableFuture.completedFuture(new SaveResult.Refused(Refusal.IO_ERROR, 0));
		}
		saving.add(data.id());
		return writing.handleAsync((written, error) -> {
			saving.remove(data.id());
			if (error != null || written == null) {
				SpaceCraft.LOGGER.error("Plan {} : écriture impossible dans {}", data.id(), folder, error);
				return new SaveResult.Refused(Refusal.IO_ERROR, 0);
			}
			// Le fichier est écrit : il est indexé quoi qu'il arrive (jamais de fichier orphelin hors de l'index).
			index(data.info(), written.fileName(), written.stamp());
			remember(data);
			return new SaveResult.Saved(data.info(), written.fileName());
		}, owner);
	}

	/** Fichier écrit par {@link #saveAsync}, et sa signature lue sur le fil d'entrées-sorties. */
	private record Written(String fileName, BlueprintFiles.Stamp stamp) {
	}

	/** Un plan de cet identifiant est en cours d'écriture ({@link #saveAsync}). */
	public boolean isSaving(UUID id) {
		return saving.contains(id);
	}

	/** Indexe un fichier que la bibliothèque vient d'écrire ; ne lève jamais (signature inconnue : relu au parcours suivant). */
	private void index(BlueprintInfo info, String fileName) {
		index(info, fileName, stampOf(directory, info.id(), fileName));
	}

	/** Signature du fichier qui vient d'être écrit ; inconnue (relu au parcours suivant) si elle est illisible. Ne lève jamais. */
	private static BlueprintFiles.Stamp stampOf(Path directory, UUID id, String fileName) {
		try {
			return BlueprintFiles.Stamp.of(BlueprintFileNames.resolveInside(directory, fileName));
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.warn("Plan {} : signature du fichier {} illisible, il sera relu", id, fileName, e);
			return UNKNOWN_STAMP;
		}
	}

	private void index(BlueprintInfo info, String fileName, BlueprintFiles.Stamp stamp) {
		String key = BlueprintFileNames.key(fileName);
		index.put(new BlueprintIndex.Entry(info, fileName, stamp));
		ignored.values().removeIf(file -> file.key().equals(key));
		touch(key);
	}

	// --- Lecture ---------------------------------------------------------------------------------------

	/** Plan {@code id} : cache, sinon fichier ; vide s'il n'existe pas ou est illisible. */
	public Optional<BlueprintData> load(UUID id) {
		return read(id) instanceof ReadResult.Loaded loaded ? Optional.of(loaded.data()) : Optional.empty();
	}

	/**
	 * Plan {@code id} : cache, sinon fichier de l'index. Plan inconnu, fichier disparu ou remplacé (renommé, supprimé à la main) :
	 * le dossier est relu ({@link #refreshForMiss}, au plus une fois toutes les {@value #SYNC_REFRESH_INTERVAL_MS} ms), puis la
	 * lecture est retentée.
	 */
	public ReadResult read(UUID id) {
		BlueprintData cached = cache.get(id);
		BlueprintIndex.Entry known = index.entry(id);
		if (cached != null && known != null) {
			return new ReadResult.Loaded(cached, known.fileName());
		}
		for (int attempt = 0; attempt < 2; attempt++) {
			boolean mayRefresh = attempt == 0 && refreshAllowed();
			BlueprintIndex.Entry entry = index.entry(id);
			if (entry == null) {
				if (mayRefresh && refreshForMiss()) {
					continue;
				}
				return new ReadResult.Missing();
			}
			Path file;
			try {
				file = BlueprintFileNames.resolveInside(directory, entry.fileName());
			} catch (IOException e) {
				return new ReadResult.Unreadable(entry.fileName(), BlueprintFiles.Problem.UNSAFE_NAME, e.getMessage());
			}
			try {
				BlueprintFiles.Read read = BlueprintFiles.read(file);
				if (!read.data().id().equals(id)) {
					// Fichier remplacé à la main par un autre plan.
					if (mayRefresh && refreshForMiss()) {
						continue;
					}
					return new ReadResult.Missing();
				}
				return new ReadResult.Loaded(remember(read.data()), entry.fileName());
			} catch (BlueprintFiles.PlanFileException e) {
				if (e.problem() == BlueprintFiles.Problem.MISSING) {
					if (mayRefresh && refreshForMiss()) {
						continue;
					}
					return new ReadResult.Missing();
				}
				SpaceCraft.LOGGER.warn("Plan {} : lecture impossible de {} : {}", id, file, e.getMessage());
				return new ReadResult.Unreadable(entry.fileName(), e.problem(), e.getMessage());
			}
		}
		return new ReadResult.Missing();
	}

	private boolean refreshAllowed() {
		return System.currentTimeMillis() - lastSyncRefresh >= SYNC_REFRESH_INTERVAL_MS;
	}

	/**
	 * Tests seulement : la prochaine relecture d'un plan introuvable est permise tout de suite (le serveur de GameTest enchaîne les
	 * ticks sans attendre : 2 s de jeu n'y sont pas 2 s réelles).
	 */
	public void allowMissRefreshNow() {
		if (!TestHooks.available()) {
			throw new IllegalStateException("Crochet de test appelé hors de l'environnement de test");
		}
		lastSyncRefresh = Long.MIN_VALUE / 2;
	}

	/**
	 * Plan introuvable : relit le dossier. Petit dossier (au plus {@value #SYNC_REFRESH_MAX_FILES} fichiers connus) : tout de
	 * suite sur le fil du serveur, au plus {@value #SYNC_READ_BUDGET} fichiers relus, le reste en tâche de fond (vrai : la lecture
	 * peut être retentée) ; sinon tout en tâche de fond, pour la prochaine demande.
	 */
	private boolean refreshForMiss() {
		if (index.size() + ignored.size() <= SYNC_REFRESH_MAX_FILES) {
			RefreshReport report = refresh(SYNC_READ_BUDGET);
			if (report.deferred() > 0 && !closed) {
				refreshAsync();
			}
			return true;
		}
		lastSyncRefresh = System.currentTimeMillis();
		if (!closed) {
			refreshAsync();
		}
		return false;
	}

	/** Oublie le cache (tests : la lecture suivante relit le fichier). */
	public void clearCache() {
		cache.clear();
	}

	/** Garde le plan dans le cache, sous son instance partagée ({@link SharedPlans}) ; la renvoie. */
	private BlueprintData remember(BlueprintData data) {
		BlueprintData shared = SharedPlans.intern(data);
		cache.put(shared.id(), shared);
		while (cache.size() > Math.max(1, BlueprintSettings.cacheSize)) {
			cache.remove(cache.keySet().iterator().next());
		}
		return shared;
	}

	// --- Index, droits et suppression ------------------------------------------------------------------

	public Optional<BlueprintInfo> info(UUID id) {
		return Optional.ofNullable(index.get(id));
	}

	/**
	 * Relation du joueur {@code viewer} (null : console) au plan : le sien, partagé, ou celui d'un autre joueur. Partagé : fichier
	 * sans auteur ; en solo et en réseau local, aussi un auteur jamais venu sur ce serveur (fichier déposé par l'hôte). Sur un
	 * serveur dédié, l'auteur d'un plan reste son propriétaire même absent du monde (le dossier survit aux mondes : nouveau monde,
	 * données des joueurs purgées).
	 */
	public Relation relation(@Nullable UUID viewer, BlueprintInfo info) {
		UUID author = info.author();
		if (author == null) {
			return Relation.SHARED;
		}
		if (author.equals(viewer)) {
			return Relation.OWN;
		}
		if (dedicatedRules) {
			return Relation.OTHER;
		}
		return isKnownPlayer(author) ? Relation.OTHER : Relation.SHARED;
	}

	/**
	 * Joueur connu du serveur : connecté, ou dont le monde garde les données ({@code players/data/<uuid>.dat}). Réponse
	 * positive gardée ; négative gardée {@value #UNKNOWN_AUTHOR_TTL_MS} ms.
	 */
	public boolean isKnownPlayer(UUID id) {
		MinecraftServer server = this.server;
		if (server == null) {
			// Bibliothèque du client : aucun joueur connu, tous les plans sont à lui.
			return false;
		}
		if (server.getPlayerList().getPlayer(id) != null) {
			knownAuthors.put(id, KNOWN_FOREVER);
			return true;
		}
		long now = System.currentTimeMillis();
		Long until = knownAuthors.get(id);
		if (until != null && (until == KNOWN_FOREVER || until > now)) {
			return until == KNOWN_FOREVER;
		}
		boolean known = Files.isRegularFile(server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat"));
		knownAuthors.put(id, known ? KNOWN_FOREVER : now + UNKNOWN_AUTHOR_TTL_MS);
		return known;
	}

	/**
	 * Supprime le plan : son fichier et ses copies écartées (même identifiant), index, cache. Faux s'il n'était pas indexé ou si son
	 * fichier n'a pas pu être supprimé (verrouillé, droits : le plan reste alors indexé). Les projecteurs qui l'ont chargé gardent
	 * leur copie.
	 */
	public boolean delete(UUID id) {
		BlueprintIndex.Entry entry = index.entry(id);
		if (entry == null) {
			cache.remove(id);
			return false;
		}
		try {
			Files.deleteIfExists(BlueprintFileNames.resolveInside(directory, entry.fileName()));
		} catch (IOException e) {
			SpaceCraft.LOGGER.error("Plan {} : suppression impossible de {}", id, entry.fileName(), e);
			return false;
		}
		forget(entry);
		for (String copy : duplicatesOf(id)) {
			try {
				Files.deleteIfExists(BlueprintFileNames.resolveInside(directory, copy));
				ignored.remove(copy);
				touch(BlueprintFileNames.key(copy));
			} catch (IOException e) {
				SpaceCraft.LOGGER.warn("Plan {} : copie {} impossible à supprimer", id, copy, e);
			}
		}
		return true;
	}

	private void forget(BlueprintIndex.Entry entry) {
		index.remove(entry.id());
		cache.remove(entry.id());
		touch(entry.key());
	}

	private void touch(String key) {
		generation++;
		if (running != null) {
			touched.put(key, generation);
		}
	}

	private boolean touchedAfter(String key, long start) {
		Long at = touched.get(key);
		return at != null && at > start;
	}

	// --- Relecture du dossier --------------------------------------------------------------------------

	/** Relit le dossier maintenant, sur le fil appelant (ouverture, tests), sans borne de lectures. */
	public RefreshReport refresh() {
		return refresh(BlueprintScan.UNBOUNDED);
	}

	/** Relit le dossier maintenant, au plus {@code maxReads} fichiers relus (les autres restent pour une relecture suivante). */
	public RefreshReport refresh(int maxReads) {
		long begin = System.nanoTime();
		long start = generation;
		BlueprintScan.Result result = BlueprintScan.scan(directory, knownStamps(), MAX_FILES, maxReads);
		lastSyncRefresh = System.currentTimeMillis();
		return apply(result, start, begin);
	}

	/**
	 * Relit le dossier sur le fil d'entrées-sorties, puis applique le résultat sur le fil du serveur ; le futur se termine sur le
	 * fil du serveur, l'index à jour (en échec si la bibliothèque est fermée). Une demande pendant un parcours en programme un
	 * seul autre, lancé à sa fin (un fichier ajouté après le début du parcours en cours est vu).
	 */
	public CompletableFuture<RefreshReport> refreshAsync() {
		if (closed) {
			return CompletableFuture.failedFuture(new CancellationException("bibliothèque fermée"));
		}
		CompletableFuture<RefreshReport> inFlight = running;
		if (inFlight == null) {
			return launch(false);
		}
		if (queued == null) {
			queued = inFlight.handle((report, error) -> null).thenComposeAsync(ignoredValue -> {
				if (closed || !onOwnerThread.getAsBoolean()) {
					// Serveur arrêté : la tâche ne passe plus par son fil, rien n'est lancé.
					return CompletableFuture.failedFuture(new CancellationException("bibliothèque fermée"));
				}
				queued = null;
				return launch(false);
			}, owner);
		}
		return queued;
	}

	/**
	 * Lance un parcours du dossier sur le fil d'entrées-sorties ; {@code opening} : premier parcours d'une bibliothèque côté client,
	 * qui supprime d'abord les temporaires orphelins (le parcours crée le dossier s'il manque).
	 */
	private CompletableFuture<RefreshReport> launch(boolean opening) {
		CompletableFuture<RefreshReport> promise = new CompletableFuture<>();
		running = promise;
		long start = generation;
		long begin = System.nanoTime();
		Map<String, BlueprintFiles.Stamp> known = knownStamps();
		Path folder = directory;
		CompletableFuture<BlueprintScan.Result> scan;
		try {
			scan = CompletableFuture.supplyAsync(() -> {
				if (opening) {
					removeOrphanTemporaries(folder);
				}
				return BlueprintScan.scan(folder, known, MAX_FILES, BlueprintScan.UNBOUNDED);
			}, Util.ioPool());
		} catch (RejectedExecutionException e) {
			running = null;
			promise.completeExceptionally(e);
			return promise;
		}
		scan.whenCompleteAsync((result, error) -> {
			if (closed || !onOwnerThread.getAsBoolean()) {
				// Serveur arrêté (les tâches ne passent plus par son fil) : rien n'est appliqué.
				promise.completeExceptionally(new CancellationException("bibliothèque fermée"));
				return;
			}
			boolean failed = error != null || result.failed();
			RefreshReport report = null;
			Throwable problem = error;
			try {
				if (error != null) {
					SpaceCraft.LOGGER.warn("Plans : relecture du dossier {} impossible", folder, error);
				} else {
					report = apply(result, start, begin);
				}
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Plans : relecture du dossier {} : échec de la mise à jour de l'index", folder, e);
				failed = true;
				problem = e;
			} finally {
				if (running == promise) {
					running = null;
				}
				if (running == null) {
					touched.clear();
				}
			}
			if (failed) {
				// Index gardé tel quel ; l'appelant le sait (liste affichée avec un avertissement).
				promise.completeExceptionally(problem != null ? problem : new IOException("dossier " + folder + " illisible"));
			} else {
				promise.complete(report);
			}
		}, owner);
		return promise;
	}

	/** Signatures connues (index et fichiers ignorés), par nom exact : ces fichiers ne sont pas relus s'ils n'ont pas changé. */
	private Map<String, BlueprintFiles.Stamp> knownStamps() {
		Map<String, BlueprintFiles.Stamp> known = new HashMap<>();
		for (BlueprintIndex.Entry entry : index.entries()) {
			known.put(entry.fileName(), entry.stamp());
		}
		for (Ignored file : ignored.values()) {
			known.put(file.fileName(), file.stamp());
		}
		return known;
	}

	/**
	 * Applique un parcours commencé à la génération {@code start} : l'état d'un nom est gardé tel quel s'il a été modifié depuis
	 * le départ du parcours, reporté, ou non vu (liste tronquée) ; sinon il est tiré du parcours (relu, ou inchangé). Puis, parmi
	 * les fichiers lisibles : une clé de nom par fichier (collision : le nom déjà indexé, sinon le premier par nom exact), un
	 * fichier par identifiant ({@link #DUPLICATE_RANK} ; un nom modifié depuis le départ garde le sien) ; les autres sont ignorés
	 * avec leurs métadonnées. Parcours en échec : rien n'est appliqué.
	 */
	private RefreshReport apply(BlueprintScan.Result result, long start, long beginNanos) {
		if (result.failed()) {
			return new RefreshReport(0, 0, 0, ignored.size(), 0, (System.nanoTime() - beginNanos) / 1000);
		}
		Map<String, BlueprintFiles.Stamp> listing = result.listing();
		Map<String, Candidate> candidates = new TreeMap<>();
		for (BlueprintIndex.Entry entry : index.entries()) {
			if (keepsState(entry.fileName(), entry.key(), result, start)) {
				candidates.put(entry.fileName(), new Candidate(entry.fileName(), entry.info(), entry.stamp(), true));
			}
		}
		Map<String, Ignored> nextIgnored = new TreeMap<>();
		for (Ignored file : ignored.values()) {
			if (keepsState(file.fileName(), file.key(), result, start)) {
				if (file.info() != null) {
					candidates.put(file.fileName(), new Candidate(file.fileName(), file.info(), file.stamp(), false));
				} else {
					nextIgnored.put(file.fileName(), file);
				}
			}
		}
		for (Map.Entry<String, BlueprintScan.Outcome> read : result.read().entrySet()) {
			String name = read.getKey();
			if (touchedAfter(BlueprintFileNames.key(name), start)) {
				continue;
			}
			BlueprintFiles.Stamp stamp = listing.get(name);
			switch (read.getValue()) {
				case BlueprintScan.Outcome.Ok ok -> {
					candidates.put(name, new Candidate(name, ok.info(), stamp, false));
					if (ok.repaired()) {
						SpaceCraft.LOGGER.warn("Plan {} : identifiants de blocs inconnus remplacés par de l'air", name);
					}
				}
				case BlueprintScan.Outcome.Failed failed -> nextIgnored.put(name, new Ignored(name, failed.problem(), failed.detail(), stamp, null));
			}
		}

		// Collisions de clé (casse sous Linux, formes Unicode, signe kelvin…) : jamais de remplacement silencieux.
		List<Candidate> ordered = new ArrayList<>(candidates.values());
		ordered.sort(Comparator.comparing((Candidate candidate) -> !candidate.indexed()).thenComparing(Candidate::name));
		Map<String, Candidate> byKey = new LinkedHashMap<>();
		for (Candidate candidate : ordered) {
			Candidate holder = byKey.putIfAbsent(candidate.key(), candidate);
			if (holder != null) {
				nextIgnored.put(candidate.name(), new Ignored(candidate.name(), BlueprintFiles.Problem.NAME_COLLISION,
					"même nom que " + holder.name(), candidate.stamp(), candidate.info()));
			}
		}
		// Doublons d'identifiant : un gagnant stable par identifiant.
		Map<UUID, List<Candidate>> byId = new LinkedHashMap<>();
		for (Candidate candidate : byKey.values()) {
			byId.computeIfAbsent(candidate.info().id(), id -> new ArrayList<>()).add(candidate);
		}
		Map<UUID, Candidate> winners = new LinkedHashMap<>();
		for (Map.Entry<UUID, List<Candidate>> group : byId.entrySet()) {
			List<Candidate> files = group.getValue();
			Candidate winner = files.stream().filter(candidate -> touchedAfter(candidate.key(), start)).findFirst()
				.orElseGet(() -> files.stream().min(DUPLICATE_RANK).orElseThrow());
			winners.put(group.getKey(), winner);
			for (Candidate other : files) {
				if (other != winner) {
					nextIgnored.put(other.name(), new Ignored(other.name(), BlueprintFiles.Problem.DUPLICATE_ID, "même identifiant que " + winner.name(),
						other.stamp(), other.info()));
				}
			}
		}

		int added = 0;
		int changed = 0;
		int removed = 0;
		for (BlueprintIndex.Entry entry : index.entries()) {
			Candidate winner = winners.get(entry.id());
			if (winner == null) {
				forget(entry);
				removed++;
			}
		}
		for (Candidate winner : winners.values()) {
			BlueprintIndex.Entry old = index.entry(winner.info().id());
			BlueprintIndex.Entry next = new BlueprintIndex.Entry(winner.info(), winner.name(), winner.stamp());
			if (old == null) {
				added++;
			} else if (old.equals(next)) {
				continue;
			} else {
				changed++;
			}
			cache.remove(winner.info().id());
			index.put(next);
			touch(next.key());
		}
		for (Ignored file : nextIgnored.values()) {
			Ignored before = ignored.get(file.fileName());
			if (before == null || !before.stamp().equals(file.stamp()) || before.problem() != file.problem()) {
				SpaceCraft.LOGGER.warn("Plans : fichier « {} » ignoré ({}) : {}", file.fileName(), file.problem(), file.detail());
				touch(file.key());
			}
		}
		for (Ignored file : ignored.values()) {
			if (!nextIgnored.containsKey(file.fileName())) {
				touch(file.key());
			}
		}
		ignored.clear();
		ignored.putAll(nextIgnored);
		if (result.truncated() && !truncatedReported) {
			truncatedReported = true;
			SpaceCraft.LOGGER.warn("Plans : plus de {} fichiers dans {} : les suivants sont ignorés", MAX_FILES, directory);
		}
		return new RefreshReport(added, changed, removed, ignored.size(), result.deferred().size(), (System.nanoTime() - beginNanos) / 1000);
	}

	/**
	 * L'état actuel de ce nom (entrée de l'index ou fichier ignoré) est-il gardé par ce parcours ? Oui s'il a été modifié depuis
	 * le départ du parcours, s'il est reporté, s'il n'a pas été vu (liste tronquée) ou s'il est listé sans avoir été relu
	 * (inchangé).
	 */
	private boolean keepsState(String name, String key, BlueprintScan.Result result, long start) {
		if (touchedAfter(key, start) || result.deferred().contains(name)) {
			return true;
		}
		boolean listed = result.listing().containsKey(name);
		return listed ? !result.read().containsKey(name) : result.truncated();
	}

	// --- Migration de l'ancienne bibliothèque du monde -------------------------------------------------

	/**
	 * Copie dans le dossier les plans de l'ancienne bibliothèque d'un monde ({@code <uuid>.nbt}) jamais migrés de ce monde
	 * ({@code record}) et absents du dossier (même identifiant : objets écrits et projecteurs restent valides), sans quota ; chaque
	 * identifiant copié ou trouvé présent est noté dans {@code record} : un plan migré puis supprimé ne revient pas. L'ancien
	 * dossier n'est jamais modifié (il reste une sauvegarde). Un fichier dont le nom est un identifiant déjà noté ou indexé n'est
	 * pas relu. Renvoie le nombre de plans copiés.
	 */
	public int migrateFrom(Path legacy, BlueprintMigration record) {
		if (!Files.isDirectory(legacy)) {
			return 0;
		}
		int copied = 0;
		int present = 0;
		int failed = 0;
		int listed = 0;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(legacy)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				if (!BlueprintFileNames.isPlanFile(name)) {
					continue;
				}
				if (++listed > MAX_FILES) {
					SpaceCraft.LOGGER.warn("Plans : plus de {} fichiers dans l'ancienne bibliothèque {} : les suivants ne sont pas copiés", MAX_FILES, legacy);
					break;
				}
				UUID named = parseUuid(BlueprintFileNames.stemOf(name));
				if (named != null && (record.contains(named) || index.entry(named) != null)) {
					record.add(named);
					present++;
					continue;
				}
				try {
					BlueprintData data = BlueprintFiles.read(file).data();
					if (record.contains(data.id()) || index.entry(data.id()) != null) {
						record.add(data.id());
						present++;
						continue;
					}
					String fileName;
					synchronized (writeLock) {
						fileName = BlueprintFiles.writeNew(directory, BlueprintFileNames.stem(data.name()), temporary -> Files.copy(file, temporary),
							this::isTaken);
					}
					index(data.info(), fileName);
					record.add(data.id());
					copied++;
				} catch (IOException | RuntimeException e) {
					failed++;
					SpaceCraft.LOGGER.warn("Plans : ancien plan {} non copié : {}", file, e.getMessage());
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			SpaceCraft.LOGGER.warn("Plans : lecture de l'ancienne bibliothèque {} impossible", legacy, e);
		}
		if (copied > 0 || failed > 0) {
			SpaceCraft.LOGGER.info("Plans : {} plan(s) copié(s) de l'ancienne bibliothèque du monde {} vers {} ({} déjà migré(s) ou présent(s), "
				+ "{} illisible(s) ; rien n'a été supprimé)", copied, legacy, directory, present, failed);
		}
		return copied;
	}

	private static @Nullable UUID parseUuid(String text) {
		try {
			return text.length() == 36 ? UUID.fromString(text) : null;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** Plans de l'index, du plus récent au plus ancien (listes, autocomplétion). */
	public List<BlueprintIndex.Entry> entries() {
		return new ArrayList<>(index.sorted());
	}
}
