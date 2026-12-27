package com.spacecraft.blueprint;

import com.spacecraft.blueprint.BlueprintSettings.Limits;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;

/**
 * Lecture et écriture bornées des fichiers de plan (bibliothèque globale, 2026-10-29). Sans état : utilisable depuis le fil
 * d'entrées-sorties (parcours du dossier) comme depuis le fil du serveur.
 *
 * <p>Lecture : taille du fichier compressé bornée avant toute décompression ({@link #MAX_FILE_BYTES}), NBT décompressé borné
 * par un {@link NbtAccounter} à quota ({@link #READ_QUOTA}), plan décodé par {@link BlueprintData#CODEC} (états renormalisés,
 * plafonds absolus), puis nombre de blocs et de sections dans des bornes données : l'enveloppe ({@link Limits#CEILING}) pour un
 * fichier, quel que soit le réglage ; le réglage du serveur n'est vérifié qu'à l'usage ({@link BlueprintSettings}). Un
 * identifiant de bloc inconnu (mod retiré, fichier venu d'ailleurs) devient de l'air au lieu de rendre tout le plan illisible.
 *
 * <p>Écriture : fichier temporaire du même dossier, puis renommage sur un nom libre sans jamais écraser un fichier existant
 * ({@link Files#move} sans {@code REPLACE_EXISTING} : un renommage dans le même dossier, donc jamais de plan à moitié écrit).
 */
public final class BlueprintFiles {
	/** Taille maximale d'un fichier de plan compressé (4 Mio) ; un plan de 4 096 blocs en fait quelques dizaines de Kio. */
	public static final long MAX_FILE_BYTES = 4L << 20;
	/**
	 * Taille maximale du NBT décompressé (48 Mio, comme {@link #TRANSFER_READ_QUOTA}) : un plan enregistré à l'enveloppe
	 * ({@link Limits#CEILING}) doit se relire, sinon il serait illisible ({@link Problem#CORRUPT}).
	 */
	public static final long READ_QUOTA = 48L << 20;
	/**
	 * Taille maximale d'un plan échangé entre un client et un serveur (NBT compressé, {@link #encodeTransfer}), 512 Kio : au moins deux
	 * fois le pire plan valide à l'enveloppe ({@code BlueprintTransferTest#worstPlansFitTheTransferBounds}, mesure du 2026-12-09 :
	 * 205 Kio pour 16 384 états longs sur 1 024 sections ; 46 Kio aux réglages par défaut), un plan courant quelques Kio. Sous le
	 * seuil de 1 Mio des paquets vers le client ; au-delà de 32 Kio, le paquet vers le serveur est découpé par Fabric
	 * ({@code registerLarge}).
	 */
	public static final int TRANSFER_MAX_BYTES = 512 << 10;
	/**
	 * Plus grand quota du NBT décompressé d'un plan échangé, au sens du {@link NbtAccounter} (48 Mio, comme une lecture du disque) :
	 * celui de l'enveloppe ({@link Limits#CEILING}), au moins deux fois le pire plan valide à l'enveloppe (17,3 Mio mesurés le
	 * 2026-12-09). Le client, qui ne connaît pas les réglages du serveur, lit avec lui ; le serveur lit un envoi avec
	 * {@link #transferReadQuota(Limits)}. Une bombe de compression est arrêtée avant le codec.
	 */
	public static final long TRANSFER_READ_QUOTA = 48L << 20;
	/**
	 * Plus petit quota du NBT d'un plan échangé (16 Mio, comme avant les tailles réglables) : celui des réglages par défaut, plus de
	 * trois fois le pire plan valide à ces réglages (5,0 Mio mesurés le 2026-12-09).
	 */
	public static final long MIN_TRANSFER_READ_QUOTA = 16L << 20;
	/** Suffixe des fichiers temporaires ({@code ~<aléa>.nbt.tmp}), supprimés au démarrage s'ils traînent. */
	public static final String TEMPORARY = ".tmp";
	/** Copies au plus d'un même radical ({@code (2)} … {@code (n)}) avant de renoncer. */
	private static final int MAX_COPIES = 9_999;

	/** Signature d'un fichier : taille et date de modification ; un fichier dont la signature n'a pas changé n'est pas relu. */
	public record Stamp(long size, long modified) {
		static Stamp of(BasicFileAttributes attributes) {
			return new Stamp(attributes.size(), attributes.lastModifiedTime().toMillis());
		}

		static Stamp of(Path file) throws IOException {
			return of(Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
		}
	}

	/** Raison pour laquelle un fichier du dossier est ignoré. */
	public enum Problem {
		/** Fichier compressé plus gros que {@link #MAX_FILE_BYTES}. */
		TOO_BIG,
		/** Plus de blocs que les bornes de la lecture : l'enveloppe pour un fichier, les limites figées d'un envoi pour un plan reçu. */
		TOO_MANY_BLOCKS,
		/** Plus de sections de 16³ que les bornes de la lecture (comme {@link #TOO_MANY_BLOCKS}). */
		TOO_SPREAD,
		/** Pas un NBT compressé, NBT trop gros une fois décompressé, ou pas un plan. */
		CORRUPT,
		/** Même identifiant qu'un autre fichier déjà indexé (copie d'un fichier dans le dossier). */
		DUPLICATE_ID,
		/** Nom de fichier que la bibliothèque refuse d'utiliser comme chemin. */
		UNSAFE_NAME,
		/** Erreur d'entrée-sortie (fichier verrouillé, droits). */
		IO,
		/** Fichier disparu entre-temps (supprimé ou renommé à la main). */
		MISSING,
		/** Lien symbolique, dossier ou objet du système de fichiers qui n'est pas un fichier ordinaire. */
		NOT_REGULAR,
		/** Même nom qu'un autre fichier du dossier à la casse ou à la forme Unicode près (sans casse sous Windows). */
		NAME_COLLISION,
		/**
		 * Format de plan plus récent que ce jar ({@link BlueprintData#isKnownVersion}) : seulement pour un plan échangé
		 * ({@link #decodeTransfer}) ; un fichier du dossier dans ce cas reste {@link #CORRUPT}, comme avant.
		 */
		UNKNOWN_VERSION,
		/**
		 * Géométrie qu'aucune capture ne produit (fichier forgé) : cases ou ancre hors des bornes absolues
		 * ({@code BlueprintData#impossibleGeometry}) ou, pour un plan échangé, hors de l'enveloppe d'une capture d'au plus autant de
		 * blocs que ses bornes ({@link BlueprintData#captureGeometryProblem}).
		 */
		BAD_GEOMETRY;

		/** Clé de traduction de la raison. */
		public String translationKey() {
			return "command.spacecraft.blueprint.problem." + name().toLowerCase(Locale.ROOT);
		}
	}

	/** Fichier de plan refusé, avec sa raison. */
	public static final class PlanFileException extends IOException {
		private final Problem problem;

		PlanFileException(Problem problem, String message) {
			super(message);
			this.problem = problem;
		}

		PlanFileException(Problem problem, String message, Throwable cause) {
			super(message, cause);
			this.problem = problem;
		}

		public Problem problem() {
			return problem;
		}
	}

	/**
	 * Plan lu.
	 *
	 * @param repaired des identifiants de blocs inconnus ont été remplacés par de l'air, ou des parties mobiles incohérentes retirées
	 */
	public record Read(BlueprintData data, boolean repaired) {
	}

	/** Écrit le contenu d'un fichier temporaire. */
	@FunctionalInterface
	public interface Writer {
		void write(Path temporary) throws IOException;
	}

	private BlueprintFiles() {
	}

	/**
	 * Attributs d'un fichier de plan, s'il en est un : fichier ordinaire, ou fichier à point d'analyse que Windows classe « autre »
	 * (fichiers OneDrive, déduplication) mais qui se lit comme un fichier ordinaire. Un lien symbolique (qui pourrait viser hors du
	 * dossier), un dossier ou un autre objet est refusé ({@link Problem#NOT_REGULAR}).
	 */
	public static BasicFileAttributes planFileAttributes(Path file) throws PlanFileException {
		try {
			BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (attributes.isRegularFile()) {
				return attributes;
			}
			if (attributes.isOther() && !attributes.isSymbolicLink() && !attributes.isDirectory()) {
				BasicFileAttributes followed = Files.readAttributes(file, BasicFileAttributes.class);
				if (followed.isRegularFile()) {
					return followed;
				}
			}
			throw new PlanFileException(Problem.NOT_REGULAR, attributes.isSymbolicLink() ? "lien symbolique" : attributes.isDirectory() ? "dossier"
				: "pas un fichier ordinaire");
		} catch (PlanFileException e) {
			throw e;
		} catch (NoSuchFileException e) {
			throw new PlanFileException(Problem.MISSING, "fichier absent", e);
		} catch (IOException e) {
			throw new PlanFileException(Problem.IO, "attributs illisibles : " + e.getMessage(), e);
		}
	}

	/**
	 * Lit le plan du fichier, toutes bornes vérifiées, dans l'enveloppe ({@link Limits#CEILING}, quel que soit le réglage) ;
	 * {@link PlanFileException} avec sa raison sinon.
	 */
	public static Read read(Path file) throws PlanFileException {
		long size = planFileAttributes(file).size();
		if (size > MAX_FILE_BYTES) {
			throw new PlanFileException(Problem.TOO_BIG, size + " octets (au plus " + MAX_FILE_BYTES + ")");
		}
		// Lecture des octets d'abord : une erreur à ce stade (fichier verrouillé par un antivirus, trop de fichiers ouverts, droits,
		// lecteur débranché) ne dit rien du contenu (IO) ; seule la suite, en mémoire, peut conclure qu'il est abîmé (CORRUPT).
		byte[] bytes;
		try (InputStream in = Files.newInputStream(file)) {
			bytes = in.readNBytes((int) MAX_FILE_BYTES + 1);
		} catch (NoSuchFileException e) {
			throw new PlanFileException(Problem.MISSING, "fichier absent", e);
		} catch (IOException e) {
			throw new PlanFileException(Problem.IO, "lecture impossible : " + e.getMessage(), e);
		}
		if (bytes.length > MAX_FILE_BYTES) {
			throw new PlanFileException(Problem.TOO_BIG, "plus de " + MAX_FILE_BYTES + " octets");
		}
		CompoundTag tag;
		try (InputStream in = new ByteArrayInputStream(bytes)) {
			tag = NbtIo.readCompressed(in, NbtAccounter.create(READ_QUOTA));
		} catch (IOException | RuntimeException e) {
			// Format seulement : GZIP invalide, fin de flux inattendue, type de tag inconnu ; RuntimeException : NBT au-delà du quota ou
			// trop profond (NbtAccounterException), contenu incohérent.
			throw new PlanFileException(Problem.CORRUPT, "NBT illisible : " + e.getMessage(), e);
		}
		return decode(tag, Limits.CEILING);
	}

	/**
	 * Décode un plan relu (NBT du fichier) ; au plus {@code limits} blocs et sections, parties mobiles comprises, forme et tailles contrôlées
	 * avant le codec ({@link BlueprintShape}).
	 */
	static Read decode(CompoundTag tag, Limits limits) throws PlanFileException {
		BlueprintShape.Defect defect = BlueprintShape.find(tag, limits);
		if (defect != null) {
			throw new PlanFileException(defect.problem(), defect.message());
		}
		StringBuilder problems = new StringBuilder();
		BlueprintData data;
		try {
			// Résultat partiel accepté : un bloc inconnu d'une palette devient de l'air (PalettedContainer#codec, orElsePartial).
			data = BlueprintData.CODEC.parse(NbtOps.INSTANCE, tag).resultOrPartial(message -> problems.append(message)).orElse(null);
		} catch (RuntimeException e) {
			throw new PlanFileException(Problem.CORRUPT, "plan illisible : " + e.getMessage(), e);
		}
		if (data == null) {
			boolean geometry = problems.indexOf(BlueprintData.IMPOSSIBLE_GEOMETRY) >= 0;
			throw new PlanFileException(geometry ? Problem.BAD_GEOMETRY : Problem.CORRUPT, "plan illisible : " + problems);
		}
		if (data.totalBlockCount() > limits.maxBlocks()) {
			throw new PlanFileException(Problem.TOO_MANY_BLOCKS, data.totalBlockCount() + " blocs (au plus " + limits.maxBlocks() + ")");
		}
		if (data.totalSectionCount() > limits.maxSections()) {
			throw new PlanFileException(Problem.TOO_SPREAD, data.totalSectionCount() + " sections (au plus " + limits.maxSections() + ")");
		}
		return new Read(data, !problems.isEmpty());
	}

	/** NBT du plan, au format du fichier (et de la copie du projecteur). */
	public static CompoundTag encode(BlueprintData data) throws IOException {
		Tag encoded = BlueprintData.CODEC.encodeStart(NbtOps.INSTANCE, data).getOrThrow(IOException::new);
		if (!(encoded instanceof CompoundTag tag)) {
			throw new IOException("plan encodé sans objet NBT");
		}
		return tag;
	}

	// --- Échange entre client et serveur (bibliothèque côté client, 2026-12-05) ---------------------------------

	/**
	 * Octets d'un plan pour l'échange entre un client et un serveur : le NBT compressé du fichier, toujours réencodé depuis un plan
	 * validé (jamais les octets reçus tels quels), coordonnées et ancre telles quelles. {@link PlanFileException}
	 * {@link Problem#TOO_BIG} au-delà de {@link #TRANSFER_MAX_BYTES}.
	 */
	public static byte[] encodeTransfer(BlueprintData data) throws IOException {
		CompoundTag tag = encode(data);
		ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
		NbtIo.writeCompressed(tag, out);
		byte[] bytes = out.toByteArray();
		if (bytes.length > TRANSFER_MAX_BYTES) {
			throw new PlanFileException(Problem.TOO_BIG, bytes.length + " octets (au plus " + TRANSFER_MAX_BYTES + ")");
		}
		return bytes;
	}

	/**
	 * Plan reçu par le client (envoi du serveur), dans l'enveloppe ({@link Limits#CEILING}) : voir {@link #decodeTransfer(byte[], Limits)}.
	 * Le client ne connaît pas les réglages du serveur. Sans état : sûr depuis le fil d'entrées-sorties.
	 */
	public static Read decodeTransfer(byte[] bytes) throws PlanFileException {
		return decodeTransfer(bytes, Limits.CEILING);
	}

	/**
	 * Plan reçu d'un client ou d'un serveur, avec les bornes du disque, la taille plus serrée : ≤ {@link #TRANSFER_MAX_BYTES},
	 * NBT décompressé ≤ {@link #transferReadQuota(Limits) transferReadQuota(limits)}, format connu ({@link #checkTransferVersion}), puis
	 * {@link #decode} (forme et tailles du NBT, codec, bornes), puis l'enveloppe d'une capture
	 * ({@link BlueprintData#captureGeometryProblem} : cases dans [0, {@code limits.maxBlocks()}[ et ancre dans
	 * [−1, {@code limits.maxBlocks()}] par axe ; refus {@link Problem#BAD_GEOMETRY}, jamais recalé). {@code limits} : lues une fois par
	 * l'appelant (le serveur fige ses réglages sur son fil avant de décoder un envoi). Sans état : sûr depuis le fil
	 * d'entrées-sorties.
	 */
	public static Read decodeTransfer(byte[] bytes, Limits limits) throws PlanFileException {
		if (bytes.length > TRANSFER_MAX_BYTES) {
			throw new PlanFileException(Problem.TOO_BIG, bytes.length + " octets (au plus " + TRANSFER_MAX_BYTES + ")");
		}
		CompoundTag tag;
		try (InputStream in = new ByteArrayInputStream(bytes)) {
			tag = NbtIo.readCompressed(in, NbtAccounter.create(transferReadQuota(limits)));
		} catch (IOException | RuntimeException e) {
			// RuntimeException : NBT au-delà du quota ou trop profond (NbtAccounterException), contenu incohérent.
			throw new PlanFileException(Problem.CORRUPT, "NBT illisible : " + e.getMessage(), e);
		}
		checkTransferVersion(tag);
		Read read = decode(tag, limits);
		String geometry = read.data().captureGeometryProblem(Math.max(1, limits.maxBlocks()));
		if (geometry != null) {
			throw new PlanFileException(Problem.BAD_GEOMETRY, geometry);
		}
		return read;
	}

	/**
	 * Quota du NBT décompressé d'un plan échangé dans les bornes {@code limits} : {@link #MIN_TRANSFER_READ_QUOTA} aux réglages par
	 * défaut (4 096 blocs, 256 sections), proportionnel au plus grand des deux rapports au-delà, borné par
	 * {@link #TRANSFER_READ_QUOTA} (atteint à l'enveloppe). Sur un serveur aux réglages par défaut, plusieurs envois décodés en même
	 * temps (fil d'entrées-sorties) ne comptent donc pas chacun 48 Mio.
	 */
	public static long transferReadQuota(Limits limits) {
		double scale = Math.max((double) limits.maxBlocks() / BlueprintSettings.MAX_BLOCKS.defaultValue(),
			(double) limits.maxSections() / BlueprintSettings.MAX_SECTIONS.defaultValue());
		return Math.clamp((long) Math.ceil(MIN_TRANSFER_READ_QUOTA * scale), MIN_TRANSFER_READ_QUOTA, TRANSFER_READ_QUOTA);
	}

	/**
	 * Un plan échangé doit être d'un format connu ({@link Problem#UNKNOWN_VERSION}). Le reste de son NBT est contrôlé par
	 * {@link #decode}, comme pour un fichier.
	 */
	private static void checkTransferVersion(CompoundTag tag) throws PlanFileException {
		Optional<Integer> version = tag.getInt("version");
		if (version.isPresent() && !BlueprintData.isKnownVersion(version.get())) {
			throw new PlanFileException(Problem.UNKNOWN_VERSION, "format de plan " + version.get() + " inconnu");
		}
	}

	/**
	 * Crée un nouveau fichier de plan dans {@code directory} sous le premier nom libre tiré de {@code stem} ({@code stem.nbt},
	 * puis {@code stem (2).nbt}…) : {@code writer} remplit un fichier temporaire, publié ensuite sous le nom définitif sans jamais
	 * écraser un fichier existant — lien dur ({@link Files#createLink}, création atomique qui échoue si le nom existe), puis
	 * suppression du temporaire ; si le système de fichiers refuse les liens durs, renommage sans {@code REPLACE_EXISTING} (sous
	 * POSIX, vérification puis {@code rename} : fenêtre minime). {@code taken} écarte en plus les noms déjà connus (clés
	 * {@link BlueprintFileNames#key}). Renvoie le nom du fichier créé ; le temporaire est toujours supprimé.
	 */
	public static String writeNew(Path directory, String stem, Writer writer, Predicate<String> taken) throws IOException {
		Files.createDirectories(directory);
		Path temporary = BlueprintFileNames.resolveInside(directory, "~" + UUID.randomUUID() + BlueprintFileNames.EXTENSION + TEMPORARY);
		try {
			writer.write(temporary);
			boolean hardLinks = true;
			for (int copy = 1; copy <= MAX_COPIES; copy++) {
				String name = BlueprintFileNames.fileName(stem, copy);
				if (taken.test(BlueprintFileNames.key(name))) {
					continue;
				}
				Path target = BlueprintFileNames.resolveInside(directory, name);
				if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
					continue;
				}
				try {
					if (hardLinks) {
						try {
							Files.createLink(target, temporary);
							return name;
						} catch (FileAlreadyExistsException e) {
							throw e;
						} catch (UnsupportedOperationException | IOException e) {
							// Liens durs refusés (FAT32, certains partages réseau) : renommage.
							hardLinks = false;
						}
					}
					Files.move(temporary, target);
					return name;
				} catch (FileAlreadyExistsException e) {
					// Créé entre-temps (à la main) : nom suivant.
				}
			}
			throw new IOException("aucun nom de fichier libre pour « " + stem + " »");
		} finally {
			Files.deleteIfExists(temporary);
		}
	}

	/** Écrit le NBT compressé dans un fichier (temporaire). */
	public static void writeCompressed(CompoundTag tag, Path file) throws IOException {
		NbtIo.writeCompressed(tag, file);
	}
}
