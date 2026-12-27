package com.spacecraft.client.render.space;

import com.spacecraft.space.sky.GalaxyCubemap;
import com.spacecraft.space.sky.GalaxyStars;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.CRC32C;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.jspecify.annotations.Nullable;

/**
 * Fichier d'une Voie lactée calculée (P6C_DESIGN, « Voie lactée gardée sur le disque (2026-12-25) »), relu aux entrées suivantes dans
 * l'espace au lieu d'être recalculé par {@link GalaxySky} : {@code galaxy-<palette>.bin}, un seul par palette. Lecture et écriture
 * pures (ni jeu, ni GPU, ni objets Java sérialisés : des octets bruts de tailles connues), sur des fils de fond.
 *
 * <p><b>Contenu</b> : un en-tête de taille fixe ({@value #HEADER_BYTES} octets, gros-boutiste : signature, version du format, empreinte
 * de la {@link Key clé}, nombre de halos, puis longueur et somme de contrôle de chaque section, et sa propre somme), puis les
 * {@value #SECTIONS} sections : sommets, bande du sprite (3 niveaux), 6 cases du fond, niveaux 1 et 2 du fond. Chacune est compressée
 * au niveau le plus rapide (trois fois moins de disque, deux fois plus de temps qu'une lecture brute), ou brute si elle n'y gagne rien.
 *
 * <p><b>Méfiance</b> : la taille de chaque section décompressée se déduit de la clé et du nombre de halos, borné ; le fichier ne peut
 * que la confirmer. Longueurs, somme de l'en-tête et taille du fichier sont vérifiées à l'ouverture, avant toute allocation ; la somme
 * d'une section, avant de la décompresser. Tout écart lève une {@link IOException} : l'appelant régénère. Un fichier sain mais d'une
 * autre version du mod compte comme absent.
 *
 * <p><b>Écriture</b> dans un fichier temporaire au nom unique, puis renommé d'un coup : deux jeux lancés sur le même dossier écrivent
 * chacun le leur, et un lecteur voit l'ancien fichier entier ou le nouveau. L'en-tête est écrit en dernier et rien n'est forcé sur le
 * disque : un arrêt brutal laisse au pire un fichier que les sommes refusent. Un renommage refusé est réessayé un court moment
 * ({@link #replace}). Les fichiers temporaires orphelins sont effacés à l'ouverture comme à l'écriture.
 */
final class GalaxyCacheFile implements AutoCloseable {
	/** À changer avec toute modification de la disposition du fichier ou de ses sections. */
	static final int FORMAT = 1;
	/** Première section des sommets, des niveaux de la bande du sprite, des cases du fond, des niveaux 1 et suivants du fond. */
	static final int VERTICES = 0;
	static final int STRIP = 1;
	static final int CELLS = STRIP + GalaxySky.MIP_LEVELS;
	static final int LEVELS = CELLS + GalaxyCubemap.FACES;
	static final int SECTIONS = LEVELS + GalaxySky.MIP_LEVELS - 1;
	/** Octets d'un sommet au format {@code POSITION_TEX_COLOR} : position (3 réels), UV (2 réels), couleur (4 octets). */
	static final int VERTEX_BYTES = 24;

	/** « SCGALAXY ». */
	private static final long MAGIC = 0x5343_4741_4C41_5859L;
	private static final int DIGEST_BYTES = 32;
	static final int HEADER_BYTES = Long.BYTES + Integer.BYTES + DIGEST_BYTES + Integer.BYTES + SECTIONS * 2 * Integer.BYTES + Integer.BYTES;
	/** Le fichier n'est pas écrit s'il reste moins que cela sur le disque : la sauvegarde du monde passe avant. */
	private static final long MIN_FREE_BYTES = 256L << 20;
	private static final Pattern TEMPORARY = Pattern.compile("galaxy-[a-z]{1,32}\\.[0-9a-f]{16}\\.tmp");
	/** Âge à partir duquel un fichier temporaire est celui d'un jeu arrêté en pleine écriture (une heure, ms). */
	private static final long ORPHAN_AGE_MS = 3_600_000L;
	/** Essais du renommage final, et pause après le premier refus (ms), doublée après chacun des suivants : 1,55 s en tout. */
	private static final int MOVE_TRIES = 6;
	private static final long FIRST_PAUSE_MS = 50L;

	/**
	 * Ce dont dépend le résultat du générateur : {@code build} (version et commit du mod : un autre jar régénère toujours), palette et
	 * côté d'une face. Le format, l'ordre des octets de la machine et les constantes du ciel entrent aussi dans l'empreinte.
	 */
	record Key(String build, String palette, int resolution) {
		Key {
			if (!palette.matches("[a-z]{1,32}") || resolution < 4 || resolution > GalaxyCubemap.DEFAULT_RESOLUTION || resolution % 4 != 0) {
				throw new IllegalArgumentException("clé de Voie lactée invalide : " + palette + ", " + resolution);
			}
		}

		String fileName() {
			return "galaxy-" + palette + ".bin";
		}

		private byte[] digest() {
			String text = String.join("\n", build, palette, Integer.toString(resolution), Integer.toString(FORMAT), ByteOrder.nativeOrder().toString(),
				Integer.toString(GalaxyStars.DEFAULT_COUNT), Integer.toString(GalaxyCubemap.BORDER), Integer.toString(GalaxySky.STRIP_HEIGHT));
			try {
				return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
			} catch (NoSuchAlgorithmException e) {
				throw new IllegalStateException("SHA-256 absent de cette machine Java", e);
			}
		}

		/** Octets de la section {@code section} une fois décompressée, pour {@code halos} étoiles à halo. */
		int sectionBytes(int section, int halos) {
			int cell = resolution + 2 * GalaxyCubemap.BORDER;
			int width = GalaxyCubemap.COLUMNS * cell;
			if (section == VERTICES) {
				return (GalaxyCubemap.FACES + GalaxyStars.DEFAULT_COUNT + halos) * 4 * VERTEX_BYTES;
			}
			if (section < CELLS) {
				int level = section - STRIP;
				return 4 * (width >> level) * (GalaxySky.STRIP_HEIGHT >> level);
			}
			if (section < LEVELS) {
				return 4 * cell * cell;
			}
			int level = section - LEVELS + 1;
			return 4 * (width >> level) * (GalaxyCubemap.ROWS * cell >> level);
		}
	}

	private final FileChannel channel;
	private final Key key;
	private final int halos;
	private final int[] stored;
	private final int[] sums;
	private byte[] buffer = new byte[0];

	private GalaxyCacheFile(FileChannel channel, Key key, int halos, int[] stored, int[] sums) {
		this.channel = channel;
		this.key = key;
		this.halos = halos;
		this.stored = stored;
		this.sums = sums;
	}

	// --- Lecture --------------------------------------------------------------------------------------------------------

	/** Fichier de {@code key} dans {@code folder}, en-tête vérifié ; null s'il n'existe pas ou s'il a été écrit pour une autre clé. */
	static @Nullable GalaxyCacheFile open(Path folder, Key key) throws IOException {
		removeOrphans(folder);
		Path path = folder.resolve(key.fileName());
		if (Files.exists(path) && !Files.isRegularFile(path)) {
			throw new IOException("ce n'est pas un fichier");
		}
		FileChannel channel;
		try {
			channel = FileChannel.open(path, StandardOpenOption.READ);
		} catch (NoSuchFileException e) {
			return null;
		}
		GalaxyCacheFile file = null;
		try {
			file = readHeader(channel, key);
			return file;
		} finally {
			if (file == null) {
				channel.close();
			}
		}
	}

	private static @Nullable GalaxyCacheFile readHeader(FileChannel channel, Key key) throws IOException {
		long size = channel.size();
		if (size < HEADER_BYTES) {
			throw new IOException("fichier tronqué (" + size + " octets)");
		}
		ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
		readFully(channel, header, 0L);
		header.flip();
		if (header.getLong() != MAGIC) {
			throw new IOException("signature inconnue");
		}
		if (header.getInt() != FORMAT) {
			return null;
		}
		if (header.getInt(HEADER_BYTES - Integer.BYTES) != sum(header.array(), HEADER_BYTES - Integer.BYTES)) {
			throw new IOException("en-tête abîmé");
		}
		byte[] digest = new byte[DIGEST_BYTES];
		header.get(digest);
		if (!Arrays.equals(digest, key.digest())) {
			return null;
		}
		int halos = header.getInt();
		if (halos < 0 || halos > GalaxyStars.DEFAULT_COUNT) {
			throw new IOException("nombre de halos impossible : " + halos);
		}
		int[] stored = new int[SECTIONS];
		int[] sums = new int[SECTIONS];
		long expected = HEADER_BYTES;
		for (int section = 0; section < SECTIONS; section++) {
			stored[section] = header.getInt();
			sums[section] = header.getInt();
			if (stored[section] <= 0 || stored[section] > key.sectionBytes(section, halos)) {
				throw new IOException("taille impossible de la section " + section + " : " + stored[section]);
			}
			expected += stored[section];
		}
		if (size != expected) {
			throw new IOException("fichier de " + size + " octets au lieu de " + expected);
		}
		return new GalaxyCacheFile(channel, key, halos, stored, sums);
	}

	int halos() {
		return halos;
	}

	/** Octets de la section une fois décompressée. */
	int sectionBytes(int section) {
		return key.sectionBytes(section, halos);
	}

	/** Remplit {@code target}, dont la place restante est exactement celle de la section, puis le laisse à sa position finale. */
	void read(int section, ByteBuffer target) throws IOException {
		if (target.remaining() != sectionBytes(section)) {
			throw new IllegalArgumentException("place de " + target.remaining() + " octets pour la section " + section);
		}
		long offset = HEADER_BYTES;
		for (int before = 0; before < section; before++) {
			offset += stored[before];
		}
		int length = stored[section];
		if (buffer.length < length) {
			buffer = new byte[length];
		}
		readFully(channel, ByteBuffer.wrap(buffer, 0, length), offset);
		if (sum(buffer, length) != sums[section]) {
			throw new IOException("section " + section + " abîmée");
		}
		if (length == target.remaining()) {
			target.put(buffer, 0, length);
		} else {
			inflate(section, length, target);
		}
	}

	private void inflate(int section, int length, ByteBuffer target) throws IOException {
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(buffer, 0, length);
			while (target.hasRemaining()) {
				if (inflater.inflate(target) == 0) {
					throw new IOException("section " + section + " trop courte");
				}
			}
			// Une place de plus : la fin du flux doit être là, et rien après.
			if (inflater.inflate(new byte[1]) != 0 || !inflater.finished()) {
				throw new IOException("section " + section + " trop longue");
			}
		} catch (DataFormatException e) {
			throw new IOException("section " + section + " illisible", e);
		} finally {
			inflater.end();
		}
	}

	private static void readFully(FileChannel channel, ByteBuffer target, long offset) throws IOException {
		while (target.hasRemaining()) {
			int read = channel.read(target, offset);
			if (read < 0) {
				throw new EOFException("fichier tronqué");
			}
			offset += read;
		}
	}

	@Override
	public void close() throws IOException {
		channel.close();
	}

	// --- Écriture -------------------------------------------------------------------------------------------------------

	/**
	 * Écrit le fichier de {@code key} dans {@code folder} (créé s'il manque), à la place du précédent : {@code sections} dans l'ordre
	 * des sections, chacune de sa taille exacte (positions inchangées). Renvoie la taille du fichier.
	 */
	static long write(Path folder, Key key, int halos, List<ByteBuffer> sections) throws IOException {
		if (sections.size() != SECTIONS) {
			throw new IllegalArgumentException(sections.size() + " sections au lieu de " + SECTIONS);
		}
		for (int section = 0; section < SECTIONS; section++) {
			if (sections.get(section).remaining() != key.sectionBytes(section, halos)) {
				throw new IllegalArgumentException("section " + section + " de " + sections.get(section).remaining() + " octets");
			}
		}
		Files.createDirectories(folder);
		removeOrphans(folder);
		long free = Files.getFileStore(folder).getUsableSpace();
		if (free < MIN_FREE_BYTES) {
			throw new IOException("disque presque plein (" + (free >> 20) + " Mo libres)");
		}
		String unique = HexFormat.of().toHexDigits(UUID.randomUUID().getLeastSignificantBits());
		Path temporary = folder.resolve("galaxy-" + key.palette() + "." + unique + ".tmp");
		boolean placed = false;
		try {
			long size = writeTo(temporary, key, halos, sections);
			replace(temporary, folder.resolve(key.fileName()));
			placed = true;
			return size;
		} finally {
			if (!placed) {
				try {
					Files.deleteIfExists(temporary);
				} catch (IOException e) {
					// Repris comme orphelin par une lecture ou une écriture suivante.
				}
			}
		}
	}

	/**
	 * Met {@code temporary} à la place de {@code target}. Windows le refuse tant qu'un autre programme (second jeu, antivirus) tient l'un
	 * des deux ouvert, d'ordinaire un court instant : {@value #MOVE_TRIES} essais avant d'abandonner.
	 */
	private static void replace(Path temporary, Path target) throws IOException {
		long pause = FIRST_PAUSE_MS;
		for (int attempt = 1; ; attempt++) {
			try {
				move(temporary, target);
				return;
			} catch (FileSystemException e) {
				if (attempt == MOVE_TRIES) {
					throw e;
				}
			}
			try {
				Thread.sleep(pause);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new InterruptedIOException("interrompu avant d'avoir remplacé " + target.getFileName());
			}
			pause *= 2;
		}
	}

	private static void move(Path temporary, Path target) throws IOException {
		try {
			Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static long writeTo(Path file, Key key, int halos, List<ByteBuffer> sections) throws IOException {
		ByteBuffer header = ByteBuffer.allocate(HEADER_BYTES);
		header.putLong(MAGIC).putInt(FORMAT).put(key.digest()).putInt(halos);
		int largest = 0;
		for (int section = 0; section < SECTIONS; section++) {
			largest = Math.max(largest, key.sectionBytes(section, halos));
		}
		byte[] buffer = new byte[largest];
		Deflater deflater = new Deflater(Deflater.BEST_SPEED);
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			long offset = HEADER_BYTES;
			for (ByteBuffer section : sections) {
				int raw = section.remaining();
				deflater.reset();
				deflater.setInput(section.duplicate());
				deflater.finish();
				// Au plus raw − 1 octets : une longueur égale à la taille brute dit que la section n'est pas compressée.
				int length = 0;
				while (!deflater.finished() && length < raw - 1) {
					length += deflater.deflate(buffer, length, raw - 1 - length);
				}
				if (!deflater.finished()) {
					section.duplicate().get(buffer, 0, raw);
					length = raw;
				}
				header.putInt(length).putInt(sum(buffer, length));
				writeFully(channel, ByteBuffer.wrap(buffer, 0, length), offset);
				offset += length;
			}
			header.putInt(sum(header.array(), HEADER_BYTES - Integer.BYTES)).flip();
			writeFully(channel, header, 0L);
			return offset;
		} finally {
			deflater.end();
		}
	}

	private static void writeFully(FileChannel channel, ByteBuffer source, long offset) throws IOException {
		while (source.hasRemaining()) {
			offset += channel.write(source, offset);
		}
	}

	/** Fichiers temporaires laissés par un jeu arrêté en pleine écriture : seulement ceux au nom exact des nôtres, et vieux. */
	private static void removeOrphans(Path folder) {
		try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "galaxy-*.tmp")) {
			for (Path file : files) {
				if (TEMPORARY.matcher(file.getFileName().toString()).matches() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
					&& System.currentTimeMillis() - Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis() > ORPHAN_AGE_MS) {
					Files.deleteIfExists(file);
				}
			}
		} catch (IOException | DirectoryIteratorException e) {
			// Sans conséquence (dossier absent compris) : ils seront repris la fois suivante.
		}
	}

	private static int sum(byte[] bytes, int length) {
		CRC32C sum = new CRC32C();
		sum.update(bytes, 0, length);
		return (int) sum.getValue();
	}
}
