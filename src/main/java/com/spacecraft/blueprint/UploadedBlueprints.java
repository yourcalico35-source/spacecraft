package com.spacecraft.blueprint;

import com.spacecraft.SpaceCraft;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Util;
import net.minecraft.world.level.storage.LevelResource;
import org.jspecify.annotations.Nullable;

/**
 * Dépôt des plans reçus des clients (bibliothèque côté client, 2026-12-05, P9_DESIGN §9.7, D3 à D5). Sur un serveur distant, le
 * plan qu'un joueur envoie depuis son PC ({@code BlueprintTransfer}) est rangé ici, et l'objet écrit le référence comme un plan de
 * la bibliothèque : {@code <monde>/data/spacecraft/uploaded_blueprints/<uuid du joueur>/<id du plan>.nbt}. Distinct de la
 * bibliothèque globale ({@link BlueprintLibrary}) et de l'ancienne bibliothèque du monde ; l'identifiant d'un plan reçu est dérivé
 * par le serveur ({@link BlueprintIds#uploadId}), jamais celui du fichier envoyé.
 *
 * <p><b>Index</b> : identifiant → propriétaire, taille, dernier usage, nom ; reconstruit à l'ouverture (démarrage du serveur, ou
 * {@code /spacecraft blueprint uploads rescan}) en listant les fichiers sans les décoder (fichiers ordinaires seulement, noms
 * canoniques, au plus {@value #SCAN_FACTOR} fois le plafond du monde), temporaires laissés par un arrêt brutal supprimés ; les noms
 * des plans sont ensuite lus hors du fil du serveur, sans décoder leurs blocs. Le dernier usage (enregistrement, envoi du même
 * fichier, chargement dans un projecteur) est une horloge strictement croissante, tenue en mémoire et recopiée dans la date de
 * modification des fichiers à chaque sauvegarde du monde et à l'arrêt : l'ordre survit au redémarrage (au pire, celui de la
 * dernière sauvegarde après un arrêt brutal).
 *
 * <p><b>Lecture</b> : cache LRU de {@link BlueprintSettings#cacheSize} plans décodés, comme la bibliothèque ; un fichier illisible,
 * forgé ou qui porte un autre plan est oublié et supprimé ; un plan dont le fichier a disparu est réécrit au prochain envoi.
 *
 * <p><b>Quotas</b> ({@link Quota}, {@link BlueprintSettings}) : au-delà des plans ou des octets d'un joueur, ses plans les moins
 * récemment utilisés sont retirés et il en est prévenu ; au plafond du monde, un nouvel envoi est refusé sans rien retirer à
 * personne. Aucune expiration : un plan reste utilisable après le départ de son auteur (D5). Les copies des projecteurs ne
 * dépendent pas du dépôt. Écriture dans un temporaire du même dossier, puis publication sans jamais écraser un fichier. Fil du
 * serveur.
 *
 * <p><b>Politique sans éviction</b> (P9_DESIGN §9.9) : le même moteur porte le dépôt des copies protégées de l'hôtel des ventes
 * ({@link ProtectedBlueprints}), ouvert avec {@code evictOwnerLru = false} : au quota d'un propriétaire, un nouvel enregistrement
 * est refusé ({@link Refusal#OWNER_FULL}) et rien n'est retiré. Un fichier illisible, forgé, modifié ou qui porte un autre plan
 * n'y est pas supprimé mais mis de côté ({@code <uuid>.nbt}{@value #REJECTED}{@code <date>}, ignoré par l'index) : l'admin décide.
 * Le dépôt des envois ({@link #get}) garde l'éviction et la suppression.
 */
public final class UploadedBlueprints {
	/** Nom du dossier du dépôt dans {@code <monde>/data/spacecraft/}. */
	public static final String FOLDER = "uploaded_blueprints";
	/** Fichiers indexés au plus à l'ouverture, en multiple du plafond du monde (fichiers posés à la main, réglage abaissé). */
	static final int SCAN_FACTOR = 4;
	/** Suffixe d'un fichier mis de côté par un dépôt sans éviction, suivi de la date en millisecondes. */
	public static final String REJECTED = ".rejected-";

	/** Bornes du dépôt (D4) ; celles de {@link BlueprintSettings}, sauf dans les tests sur un dépôt isolé. */
	public record Quota(int plansPerPlayer, long bytesPerPlayer, long bytesPerPlan, int plansPerWorld, long bytesPerWorld) {
		public static Quota fromSettings() {
			return new Quota(BlueprintSettings.uploadsPerPlayer, BlueprintSettings.uploadBytesPerPlayer, BlueprintSettings.uploadBytesPerPlan,
				BlueprintSettings.uploadsPerWorld, BlueprintSettings.uploadBytesPerWorld);
		}
	}

	/**
	 * Plan du dépôt. {@code name} : nom du plan s'il est connu (enregistré ou relu depuis l'ouverture), null sinon ; il n'est lu dans
	 * le fichier que pour prévenir le joueur d'un retrait.
	 */
	public record Entry(UUID id, UUID owner, long size, long lastUsed, @Nullable String name) {
	}

	/** Résultat d'un enregistrement. */
	public sealed interface StoreResult {
		/**
		 * Plan rangé ({@code existed} : déjà présent, seul son dernier usage a changé). {@code purged} : noms des plans du joueur
		 * retirés pour lui faire de la place, à lui annoncer.
		 */
		record Stored(Entry entry, boolean existed, List<String> purged) implements StoreResult {
		}

		record Refused(Refusal reason) implements StoreResult {
		}
	}

	public enum Refusal {
		/** Plus d'octets que {@link Quota#bytesPerPlan} ou que {@link Quota#bytesPerPlayer}. */
		TOO_BIG,
		/** Plafond du monde atteint, même après le retrait des plans du joueur. */
		WORLD_FULL,
		/**
		 * Quota du propriétaire atteint, dans un dépôt sans éviction ({@link ProtectedBlueprints}) : rien n'est retiré. Le dépôt des
		 * envois ne rend jamais ce refus.
		 */
		OWNER_FULL,
		IO_ERROR
	}

	private static @Nullable UploadedBlueprints current;

	private final @Nullable MinecraftServer server;
	private final Path root;
	private final Supplier<Quota> limits;
	/** Vrai : au quota d'un propriétaire, ses plans les moins récemment utilisés sont retirés ; faux : refus {@code OWNER_FULL}. */
	private final boolean evictOwnerLru;
	/** Début des lignes du journal (« Plans reçus », « Plans protégés »). */
	private final String logLabel;
	private final Map<UUID, Entry> entries = new HashMap<>();
	/** Plans décodés, du moins au plus récemment lu. */
	private final Map<UUID, BlueprintData> cache = new LinkedHashMap<>(16, 0.75F, true);
	/** Plans dont le dernier usage n'est pas encore recopié dans la date du fichier. */
	private final Set<UUID> unsavedUses = new HashSet<>();
	private long bytes;
	private long clock;
	private boolean truncated;
	/** Numéro de la lecture de l'index : les noms lus en arrière-plan pour une lecture remplacée depuis sont ignorés. */
	private int generation;

	/**
	 * Dépôt sur {@code root} ; {@code evictOwnerLru} : politique au quota d'un propriétaire (retrait des moins récemment utilisés,
	 * ou refus {@link Refusal#OWNER_FULL}) ; {@code logLabel} : début des lignes du journal. L'index n'est pas lu : {@link #open}.
	 */
	UploadedBlueprints(@Nullable MinecraftServer server, Path root, Supplier<Quota> limits, boolean evictOwnerLru, String logLabel) {
		this.server = server;
		this.root = root.toAbsolutePath().normalize();
		this.limits = limits;
		this.evictOwnerLru = evictOwnerLru;
		this.logLabel = logLabel;
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(UploadedBlueprints::get);
		ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> {
			if (current != null && current.server == server) {
				current.saveUses();
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			if (current != null && current.server == server) {
				current.saveUses();
				current = null;
			}
		});
	}

	/** Dossier du dépôt du monde : {@code <monde>/data/spacecraft/uploaded_blueprints/}. */
	public static Path directory(MinecraftServer server) {
		return server.getWorldPath(LevelResource.DATA).resolve(SpaceCraft.MOD_ID).resolve(FOLDER);
	}

	/** Dépôt du monde du serveur, ouvert au premier appel (démarrage du serveur) ; rien n'est créé sur le disque avant un envoi. */
	public static UploadedBlueprints get(MinecraftServer server) {
		UploadedBlueprints repository = current;
		if (repository == null || repository.server != server) {
			repository = open(server, directory(server), Quota::fromSettings, true, "Plans reçus");
			current = repository;
		}
		return repository;
	}

	/** Ouvre un dépôt sur {@code directory}, aux bornes {@code limits} : tests (dépôt isolé, réouverture). */
	public static UploadedBlueprints open(Path directory, Supplier<Quota> limits) {
		return open(directory, limits, true);
	}

	/** Comme {@link #open(Path, Supplier)}, avec la politique au quota d'un propriétaire : tests du dépôt sans éviction. */
	public static UploadedBlueprints open(Path directory, Supplier<Quota> limits, boolean evictOwnerLru) {
		return open(null, directory, limits, evictOwnerLru, evictOwnerLru ? "Plans reçus" : "Plans protégés");
	}

	/** Dépôt ouvert et son index lu. */
	static UploadedBlueprints open(@Nullable MinecraftServer server, Path root, Supplier<Quota> limits, boolean evictOwnerLru, String logLabel) {
		UploadedBlueprints repository = new UploadedBlueprints(server, root, limits, evictOwnerLru, logLabel);
		repository.scan();
		return repository;
	}

	/** Politique au quota d'un propriétaire : vrai, retrait des moins récemment utilisés ; faux, refus {@link Refusal#OWNER_FULL}. */
	public boolean evictsOwnerLru() {
		return evictOwnerLru;
	}

	public Path root() {
		return root;
	}

	// --- Index -----------------------------------------------------------------------------------------

	/**
	 * Reconstruit l'index en listant {@code <uuid>/<uuid>.nbt}, sans rien décoder ; supprime les temporaires. Les noms des plans sont
	 * lus ensuite ({@link #readNamesLater}).
	 */
	private void scan() {
		generation++;
		if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
			return;
		}
		int max = Math.max(64, limits.get().plansPerWorld() * SCAN_FACTOR);
		try (DirectoryStream<Path> owners = Files.newDirectoryStream(root)) {
			for (Path ownerDirectory : owners) {
				UUID owner = parseUuid(ownerDirectory.getFileName().toString());
				if (owner == null || !Files.isDirectory(ownerDirectory, LinkOption.NOFOLLOW_LINKS)) {
					continue;
				}
				if (!scanOwner(owner, ownerDirectory, max)) {
					break;
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			SpaceCraft.LOGGER.warn("{} : lecture du dossier {} impossible", logLabel, root, e);
		}
		if (truncated) {
			SpaceCraft.LOGGER.warn("{} : plus de {} fichiers dans {}, les suivants sont ignorés", logLabel, max, root);
		}
		if (!entries.isEmpty()) {
			SpaceCraft.LOGGER.info("{} : {} plan(s), {} octets, dans {}", logLabel, entries.size(), bytes, root);
		}
		readNamesLater();
	}

	/**
	 * Relit l'index depuis le disque ({@code /spacecraft blueprint uploads rescan}) : les fichiers supprimés à la main sont oubliés,
	 * ceux posés à la main indexés. Les derniers usages en attente sont d'abord recopiés dans les dates des fichiers. Renvoie le
	 * nombre de plans indexés.
	 */
	public int rescan() {
		saveUses();
		entries.clear();
		cache.clear();
		bytes = 0;
		truncated = false;
		scan();
		return entries.size();
	}

	/**
	 * Lit le nom des plans de l'index qui n'en ont pas, sans décoder leurs blocs ({@link #readName}) : hors du fil du serveur, puis
	 * appliqué sur celui-ci (sauf si l'index a été relu entre-temps) ; tout de suite pour un dépôt de test, sans serveur. Sert à
	 * nommer un plan retiré au quota sans le relire.
	 */
	private void readNamesLater() {
		Map<UUID, Path> unnamed = new HashMap<>();
		for (Entry entry : entries.values()) {
			if (entry.name() == null) {
				unnamed.put(entry.id(), file(entry.owner(), entry.id()));
			}
		}
		if (unnamed.isEmpty()) {
			return;
		}
		int scanned = generation;
		if (server == null) {
			unnamed.forEach((id, path) -> applyName(scanned, id, readName(path)));
			return;
		}
		MinecraftServer owner = server;
		CompletableFuture.supplyAsync(() -> {
			Map<UUID, String> names = new HashMap<>();
			unnamed.forEach((id, path) -> {
				String name = readName(path);
				if (name != null) {
					names.put(id, name);
				}
			});
			return names;
		}, Util.ioPool()).whenCompleteAsync((names, error) -> {
			if (error != null) {
				SpaceCraft.LOGGER.warn("{} : lecture des noms impossible", logLabel, error);
			} else {
				names.forEach((id, name) -> applyName(scanned, id, name));
			}
		}, owner);
	}

	private void applyName(int scanned, UUID id, @Nullable String name) {
		Entry entry = entries.get(id);
		if (name != null && scanned == generation && entry != null && entry.name() == null) {
			remember(entry, name);
		}
	}

	/**
	 * Nom du plan, lu dans son fichier sans décoder ses blocs (seul le champ {@code name} est gardé du NBT parcouru, quota du disque) ;
	 * null si le fichier est illisible ou n'en a pas.
	 */
	static @Nullable String readName(Path file) {
		try {
			if (BlueprintFiles.planFileAttributes(file).size() > BlueprintFiles.MAX_FILE_BYTES) {
				return null;
			}
			CollectFields visitor = new CollectFields(new FieldSelector(StringTag.TYPE, "name"));
			NbtIo.parseCompressed(file, visitor, NbtAccounter.create(BlueprintFiles.READ_QUOTA));
			return visitor.getResult() instanceof CompoundTag tag ? tag.getString("name").orElse(null) : null;
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	/** Indexe les plans d'un joueur ; faux quand l'index est plein. */
	private boolean scanOwner(UUID owner, Path directory, int max) {
		try (DirectoryStream<Path> files = Files.newDirectoryStream(directory)) {
			for (Path file : files) {
				String name = file.getFileName().toString();
				String lower = name.toLowerCase(Locale.ROOT);
				if (lower.endsWith(BlueprintFileNames.EXTENSION + BlueprintFiles.TEMPORARY)) {
					// Un seul serveur écrit dans le dossier du monde : à l'ouverture, tout temporaire est orphelin.
					deleteTemporary(file);
					continue;
				}
				if (!name.endsWith(BlueprintFileNames.EXTENSION)) {
					continue;
				}
				UUID id = parseUuid(name.substring(0, name.length() - BlueprintFileNames.EXTENSION.length()));
				if (id == null) {
					continue;
				}
				BasicFileAttributes attributes;
				try {
					attributes = BlueprintFiles.planFileAttributes(file);
				} catch (BlueprintFiles.PlanFileException e) {
					SpaceCraft.LOGGER.warn("{} : {} ignoré ({})", logLabel, file, e.getMessage());
					continue;
				}
				Entry known = entries.get(id);
				if (known != null) {
					SpaceCraft.LOGGER.warn("{} : {} ignoré, même identifiant qu'un plan de {}", logLabel, file, known.owner());
					continue;
				}
				if (entries.size() >= max) {
					truncated = true;
					return false;
				}
				Entry entry = new Entry(id, owner, attributes.size(), attributes.lastModifiedTime().toMillis(), null);
				entries.put(id, entry);
				bytes += entry.size();
				clock = Math.max(clock, entry.lastUsed());
			}
		} catch (IOException | DirectoryIteratorException e) {
			SpaceCraft.LOGGER.warn("{} : lecture du dossier {} impossible", logLabel, directory, e);
		}
		return true;
	}

	private void deleteTemporary(Path file) {
		try {
			if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
				Files.deleteIfExists(file);
			}
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("{} : fichier temporaire {} impossible à supprimer", logLabel, file, e);
		}
	}

	/** Identifiant au format canonique (minuscules), le seul que le dépôt écrit ; null sinon. */
	private static @Nullable UUID parseUuid(String text) {
		if (text.length() != 36) {
			return null;
		}
		try {
			UUID id = UUID.fromString(text);
			return id.toString().equals(text) ? id : null;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	public boolean contains(UUID id) {
		return entries.containsKey(id);
	}

	public Optional<Entry> entry(UUID id) {
		return Optional.ofNullable(entries.get(id));
	}

	/** Tous les plans du dépôt, du moins au plus récemment utilisé (copie). */
	public List<Entry> entries() {
		List<Entry> list = new ArrayList<>(entries.values());
		list.sort(Comparator.comparingLong(Entry::lastUsed));
		return list;
	}

	/** Plans du joueur, du moins au plus récemment utilisé. */
	public List<Entry> entriesOf(UUID owner) {
		List<Entry> list = new ArrayList<>();
		for (Entry entry : entries.values()) {
			if (entry.owner().equals(owner)) {
				list.add(entry);
			}
		}
		list.sort(Comparator.comparingLong(Entry::lastUsed));
		return list;
	}

	public int size() {
		return entries.size();
	}

	public long totalBytes() {
		return bytes;
	}

	private Path file(UUID owner, UUID id) {
		return root.resolve(owner.toString()).resolve(id + BlueprintFileNames.EXTENSION);
	}

	/** Horloge des usages : strictement croissante, même dans la même milliseconde ou si l'heure du système recule. */
	private long nextUse() {
		clock = Math.max(System.currentTimeMillis(), clock + 1);
		return clock;
	}

	// --- Écriture --------------------------------------------------------------------------------------

	/**
	 * Range le plan {@code data} reçu de {@code owner} ; {@code encoded} : ses octets réencodés ({@link BlueprintFiles#encodeTransfer}),
	 * écrits tels quels. Déjà présent, son fichier en place et de la bonne taille : seul son dernier usage change ; fichier disparu
	 * ou modifié à la main : il est oublié (supprimé s'il est là) puis réécrit comme un nouveau plan. Sinon, les plans du joueur les
	 * moins récemment utilisés qu'il faut retirer pour tenir son quota sont choisis, le plafond du monde est vérifié (refus sans rien
	 * retirer), le fichier est publié sans écraser, puis les plans choisis sont supprimés et leurs noms renvoyés. Sans éviction
	 * ({@link #evictsOwnerLru} faux) : au quota du propriétaire, refus {@link Refusal#OWNER_FULL} sans rien retirer.
	 */
	public StoreResult store(UUID owner, BlueprintData data, byte[] encoded) {
		Entry existing = entries.get(data.id());
		if (existing != null) {
			Path file = file(existing.owner(), existing.id());
			if (intact(file, existing.size())) {
				Entry used = touch(existing);
				return new StoreResult.Stored(used.name() != null ? used : remember(used, data.name()), true, List.of());
			}
			SpaceCraft.LOGGER.warn("{} : fichier {} disparu ou modifié, réécrit", logLabel, file);
			reject(existing);
		}
		Quota bounds = limits.get();
		long size = encoded.length;
		if (size > bounds.bytesPerPlan() || size > bounds.bytesPerPlayer()) {
			return new StoreResult.Refused(Refusal.TOO_BIG);
		}
		List<Entry> purge = new ArrayList<>();
		List<Entry> mine = entriesOf(owner);
		int count = mine.size();
		long ownBytes = 0;
		for (Entry entry : mine) {
			ownBytes += entry.size();
		}
		if (!evictOwnerLru && (count + 1 > bounds.plansPerPlayer() || ownBytes + size > bounds.bytesPerPlayer())) {
			return new StoreResult.Refused(Refusal.OWNER_FULL);
		}
		for (Entry entry : mine) {
			if (count + 1 <= bounds.plansPerPlayer() && ownBytes + size <= bounds.bytesPerPlayer()) {
				break;
			}
			purge.add(entry);
			count--;
			ownBytes -= entry.size();
		}
		long freed = 0;
		for (Entry entry : purge) {
			freed += entry.size();
		}
		if (entries.size() - purge.size() + 1 > bounds.plansPerWorld() || bytes - freed + size > bounds.bytesPerWorld()) {
			return new StoreResult.Refused(Refusal.WORLD_FULL);
		}
		Path target = file(owner, data.id());
		long used = nextUse();
		try {
			publish(target, encoded);
		} catch (IOException | RuntimeException e) {
			SpaceCraft.LOGGER.error("{} : écriture de {} impossible", logLabel, target, e);
			return new StoreResult.Refused(Refusal.IO_ERROR);
		}
		setModified(target, used);
		Entry entry = new Entry(data.id(), owner, size, used, data.name());
		entries.put(entry.id(), entry);
		bytes += size;
		List<String> purged = new ArrayList<>(purge.size());
		for (Entry old : purge) {
			purged.add(evict(old));
		}
		return new StoreResult.Stored(entry, false, purged);
	}

	/** Le fichier du plan est là, ordinaire, de la taille indexée. */
	/**
	 * Le fichier d'un plan est toujours là, avec la taille rangée. Une erreur passagère de lecture des attributs ({@code IO} :
	 * fichier verrouillé, trop de fichiers ouverts) ne conclut rien : le fichier est tenu pour intact, jamais supprimé sur ce motif.
	 */
	private static boolean intact(Path file, long size) {
		try {
			return BlueprintFiles.planFileAttributes(file).size() == size;
		} catch (BlueprintFiles.PlanFileException e) {
			return e.problem() == BlueprintFiles.Problem.IO;
		}
	}

	/**
	 * Écrit {@code content} dans un temporaire du même dossier, forcé sur le disque, puis le publie sous {@code target} sans jamais
	 * écraser : lien dur (création atomique qui échoue si le nom existe), sinon renommage sans {@code REPLACE_EXISTING}. Le
	 * temporaire est toujours supprimé.
	 */
	private static void publish(Path target, byte[] content) throws IOException {
		Path directory = target.getParent();
		Files.createDirectories(directory);
		Path temporary = directory.resolve("~" + UUID.randomUUID() + BlueprintFileNames.EXTENSION + BlueprintFiles.TEMPORARY);
		try {
			try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				ByteBuffer buffer = ByteBuffer.wrap(content);
				while (buffer.hasRemaining()) {
					channel.write(buffer);
				}
				// Au plus 256 Kio : forcer le contenu sur le disque avant de le publier coûte peu, et une coupure de courant ne laisse
				// pas un plan publié vide.
				channel.force(true);
			}
			try {
				Files.createLink(target, temporary);
			} catch (FileAlreadyExistsException e) {
				throw e;
			} catch (UnsupportedOperationException | IOException e) {
				// Liens durs refusés (FAT32, certains partages réseau) : renommage.
				Files.move(temporary, target);
			}
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/**
	 * Retire un plan du dépôt (quota du joueur) ; renvoie son nom, celui de l'index (connu depuis l'enregistrement, la lecture des
	 * noms à l'ouverture ou un chargement), sinon lu dans le fichier sans décoder ses blocs ({@link #readName}).
	 */
	private String evict(Entry entry) {
		String name = entry.name();
		if (name == null) {
			name = readName(file(entry.owner(), entry.id()));
		}
		discard(entry);
		return name == null ? "?" : name;
	}

	/** Oublie le plan et supprime son fichier. */
	private void discard(Entry entry) {
		forget(entry);
		Path file = file(entry.owner(), entry.id());
		try {
			Files.deleteIfExists(file);
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("{} : {} impossible à supprimer", logLabel, file, e);
		}
	}

	/**
	 * Fichier inutilisable : oublié, puis supprimé (dépôt des envois) ou mis de côté sous {@code <nom>}{@value #REJECTED}{@code <date>}
	 * (dépôt sans éviction : les copies protégées ne disparaissent jamais d'elles-mêmes). Rien à mettre de côté si le fichier a
	 * disparu ; un renommage impossible le laisse en place, et la prochaine ouverture le réindexe.
	 */
	private void reject(Entry entry) {
		if (evictOwnerLru) {
			discard(entry);
			return;
		}
		forget(entry);
		Path file = file(entry.owner(), entry.id());
		Path aside = file.resolveSibling(file.getFileName() + REJECTED + System.currentTimeMillis());
		try {
			if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
				Files.move(file, aside);
				SpaceCraft.LOGGER.warn("{} : {} mis de côté sous {}", logLabel, file, aside.getFileName());
			}
		} catch (IOException e) {
			SpaceCraft.LOGGER.warn("{} : {} impossible à mettre de côté", logLabel, file, e);
		}
	}

	private void forget(Entry entry) {
		if (entries.remove(entry.id()) != null) {
			bytes -= entry.size();
		}
		cache.remove(entry.id());
		unsavedUses.remove(entry.id());
	}

	/**
	 * Retire le plan {@code id} : fichier supprimé, puis dossier du propriétaire s'il est vide. Faux si le plan n'est pas dans
	 * l'index. Les copies déjà chargées dans des projecteurs restent.
	 */
	public boolean remove(UUID id) {
		Entry entry = entries.get(id);
		if (entry == null) {
			return false;
		}
		discard(entry);
		try {
			Files.deleteIfExists(root.resolve(entry.owner().toString()));
		} catch (IOException e) {
			// Dossier pas vide : il reste.
		}
		return true;
	}

	/**
	 * Retire tous les plans de {@code owner} ({@code /spacecraft blueprint uploads purge}) : fichiers supprimés, dossier du joueur
	 * aussi s'il est vide. Renvoie le nombre de plans retirés. Les copies déjà chargées dans des projecteurs restent.
	 */
	public int purge(UUID owner) {
		List<Entry> mine = entriesOf(owner);
		for (Entry entry : mine) {
			discard(entry);
		}
		try {
			Files.deleteIfExists(root.resolve(owner.toString()));
		} catch (IOException e) {
			// Dossier pas vide (fichier posé à la main) : il reste.
		}
		return mine.size();
	}

	/** Joueurs qui ont des plans dans le dépôt, avec le nombre de leurs plans et leurs octets ({@code {plans, octets}}). */
	public Map<UUID, long[]> owners() {
		Map<UUID, long[]> owners = new TreeMap<>();
		for (Entry entry : entries.values()) {
			long[] totals = owners.computeIfAbsent(entry.owner(), key -> new long[2]);
			totals[0]++;
			totals[1] += entry.size();
		}
		return owners;
	}

	private Entry remember(Entry entry, String name) {
		Entry named = new Entry(entry.id(), entry.owner(), entry.size(), entry.lastUsed(), name);
		entries.put(named.id(), named);
		return named;
	}

	/**
	 * Le plan vient de servir (chargé dans un projecteur, renvoyé) : il passe en dernier dans l'ordre des retraits. En mémoire
	 * seulement ; la date du fichier suit à la prochaine sauvegarde ({@link #saveUses}).
	 */
	public void touch(UUID id) {
		Entry entry = entries.get(id);
		if (entry != null) {
			touch(entry);
		}
	}

	private Entry touch(Entry entry) {
		Entry touched = new Entry(entry.id(), entry.owner(), entry.size(), nextUse(), entry.name());
		entries.put(touched.id(), touched);
		unsavedUses.add(touched.id());
		return touched;
	}

	/**
	 * Recopie les derniers usages tenus en mémoire dans les dates des fichiers (sauvegarde du monde, arrêt du serveur, relecture de
	 * l'index) : l'ordre des retraits survit au redémarrage.
	 */
	public void saveUses() {
		for (UUID id : unsavedUses) {
			Entry entry = entries.get(id);
			if (entry != null) {
				setModified(file(entry.owner(), entry.id()), entry.lastUsed());
			}
		}
		unsavedUses.clear();
	}

	private void setModified(Path file, long millis) {
		try {
			Files.setLastModifiedTime(file, FileTime.fromMillis(millis));
		} catch (IOException e) {
			SpaceCraft.LOGGER.debug("{} : date de {} non mise à jour", logLabel, file, e);
		}
	}

	// --- Lecture ---------------------------------------------------------------------------------------

	/**
	 * Plan {@code id} du dépôt : cache, sinon fichier relu avec les bornes du disque ; partagé ({@link SharedPlans}), son dernier usage
	 * mis à jour. Vide s'il n'y est pas ou si son fichier est inutilisable : disparu (il quitte l'index), illisible, de géométrie
	 * forgée ou porteur d'un autre plan (oublié et supprimé : le dépôt n'écrit que des plans qu'il a validés ; mis de côté dans un
	 * dépôt sans éviction, {@link #reject}). Un plan devenu trop
	 * grand pour les réglages, ou une erreur de lecture passagère, reste.
	 */
	public Optional<BlueprintData> load(UUID id) {
		Entry entry = entries.get(id);
		if (entry == null) {
			return Optional.empty();
		}
		BlueprintData cached = cache.get(id);
		if (cached != null) {
			touch(entry);
			return Optional.of(cached);
		}
		Path file = file(entry.owner(), id);
		BlueprintData data;
		try {
			data = BlueprintFiles.read(file).data();
		} catch (BlueprintFiles.PlanFileException e) {
			SpaceCraft.LOGGER.warn("{} : lecture impossible de {} : {}", logLabel, file, e.getMessage());
			switch (e.problem()) {
				case MISSING -> forget(entry);
				case CORRUPT, BAD_GEOMETRY, NOT_REGULAR, TOO_BIG -> reject(entry);
				// IO (fichier verrouillé, trop de fichiers ouverts), format plus récent, réglages plus serrés : le fichier reste.
				default -> {
				}
			}
			return Optional.empty();
		}
		if (!data.id().equals(id)) {
			SpaceCraft.LOGGER.warn("{} : {} porte le plan {}", logLabel, file, data.id());
			reject(entry);
			return Optional.empty();
		}
		remember(touch(entry), data.name());
		BlueprintData shared = SharedPlans.intern(data);
		cache.put(id, shared);
		while (cache.size() > Math.max(1, BlueprintSettings.cacheSize)) {
			cache.remove(cache.keySet().iterator().next());
		}
		return Optional.of(shared);
	}

	/** Oublie le cache (tests : la lecture suivante relit le fichier). */
	public void clearCache() {
		cache.clear();
	}
}
