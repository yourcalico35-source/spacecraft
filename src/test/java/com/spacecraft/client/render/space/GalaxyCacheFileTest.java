package com.spacecraft.client.render.space;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.sky.GalaxyCubemap;
import com.spacecraft.space.sky.GalaxyModel;
import com.spacecraft.space.sky.GalaxyPalette;
import com.spacecraft.space.sky.GalaxyStars;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import java.util.zip.Deflater;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Fichier de la Voie lactée gardée sur le disque ({@link GalaxyCacheFile}) : relu à l'octet près ; tout ce qui n'est pas exactement
 * le fichier attendu est refusé par une {@link IOException} ou compte comme absent, sans jamais rendre de contenu faux ni réserver de
 * mémoire sur la foi du fichier ; écritures simultanées ou impossibles.
 */
class GalaxyCacheFileTest {
	private static final int RESOLUTION = 32;
	private static final int HALOS = 79;
	private static final GalaxyCacheFile.Key KEY = new GalaxyCacheFile.Key("0.3.1 (test)", "classique", RESOLUTION);
	/** Place de la longueur puis de la somme de la section {@code i} dans l'en-tête, et de la somme de l'en-tête. */
	private static final int TABLE = 8 + 4 + 32 + 4;
	private static final int HEADER_SUM = GalaxyCacheFile.HEADER_BYTES - 4;

	@TempDir
	Path folder;

	// --- Aller-retour ---------------------------------------------------------------------------------------------------

	@Test
	void everySectionComesBackByteForByte() throws IOException {
		List<ByteBuffer> written = sections(KEY, HALOS, 1L);
		long size = GalaxyCacheFile.write(folder, KEY, HALOS, written);
		assertEquals(size, Files.size(file(KEY)));
		assertEquals(List.of("galaxy-classique.bin"), names(), "pas de fichier temporaire oublié");
		assertSameSections(written, readAll(KEY));
		for (ByteBuffer section : written) {
			assertEquals(section.capacity(), section.remaining(), "l'écriture ne consomme pas les sections");
		}
	}

	/** La palette par défaut à la vraie taille : le vrai fond, relu à l'octet près ; taille et durées dans la sortie du test. */
	@Test
	void fullSizeBackgroundComesBackByteForByte() throws IOException {
		int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 2);
		GalaxyPalette palette = GalaxyPalette.CLASSIQUE;
		GalaxyCacheFile.Key key = new GalaxyCacheFile.Key(KEY.build(), palette.id(), GalaxyCubemap.DEFAULT_RESOLUTION);
		List<ByteBuffer> written = sections(key, HALOS, 2L);
		int[] pixels = GalaxyCubemap.generate(new GalaxyModel(palette), key.resolution(), threads, () -> false).pixels();
		int cell = key.resolution() + 2 * GalaxyCubemap.BORDER;
		for (int face = 0; face < GalaxyCubemap.FACES; face++) {
			ByteBuffer target = written.get(GalaxyCacheFile.CELLS + face).clear();
			int start = GalaxyCubemap.row(face) * cell * GalaxyCubemap.COLUMNS * cell + GalaxyCubemap.column(face) * cell;
			for (int y = 0; y < cell; y++) {
				for (int x = 0; x < cell; x++) {
					target.putInt(pixels[start + y * GalaxyCubemap.COLUMNS * cell + x]);
				}
			}
			target.flip();
		}
		long start = System.nanoTime();
		long size = GalaxyCacheFile.write(folder, key, HALOS, written);
		long between = System.nanoTime();
		List<ByteBuffer> read = readAll(key);
		long end = System.nanoTime();
		assertSameSections(written, read);
		System.out.printf("Voie lactée gardée (%s, %d²) : %.1f Mo, écrite en %.0f ms, relue en %.0f ms%n", palette.id(), key.resolution(),
			size / 1048576.0, (between - start) / 1.0e6, (end - between) / 1.0e6);
	}

	@Test
	void anotherVersionPaletteOrResolutionCountsAsAbsent() throws IOException {
		assertNull(GalaxyCacheFile.open(folder, KEY), "dossier vide");
		assertNull(GalaxyCacheFile.open(folder.resolve("absent"), KEY), "dossier absent");
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		assertNull(GalaxyCacheFile.open(folder, new GalaxyCacheFile.Key("0.3.2 (test)", "classique", RESOLUTION)));
		assertNull(GalaxyCacheFile.open(folder, new GalaxyCacheFile.Key("0.3.1 (test)", "classique", RESOLUTION * 2)));
		assertNull(GalaxyCacheFile.open(folder, new GalaxyCacheFile.Key("0.3.1 (test)", "braise", RESOLUTION)), "autre palette, autre fichier");
		// Fichier d'une palette copié sous le nom d'une autre.
		Files.copy(file(KEY), folder.resolve("galaxy-braise.bin"));
		assertNull(GalaxyCacheFile.open(folder, new GalaxyCacheFile.Key("0.3.1 (test)", "braise", RESOLUTION)));
		// Autre version du format : absente, quelle que soit la suite du fichier.
		byte[] bytes = Files.readAllBytes(file(KEY));
		ByteBuffer.wrap(bytes).putInt(8, GalaxyCacheFile.FORMAT + 1);
		Files.write(file(KEY), bytes);
		assertNull(GalaxyCacheFile.open(folder, KEY));
	}

	// --- Fichiers abîmés -------------------------------------------------------------------------------------------------

	@Test
	void truncatedOrExtendedFilesAreRefused() throws IOException {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		byte[] whole = Files.readAllBytes(file(KEY));
		for (int length : new int[] {0, 1, 7, GalaxyCacheFile.HEADER_BYTES - 1, GalaxyCacheFile.HEADER_BYTES, GalaxyCacheFile.HEADER_BYTES + 1,
			whole.length / 2, whole.length - 1, whole.length + 1}) {
			Files.write(file(KEY), java.util.Arrays.copyOf(whole, length));
			assertThrows(IOException.class, () -> GalaxyCacheFile.open(folder, KEY).close(), "fichier de " + length + " octets");
		}
	}

	/** Un bit changé n'importe où : jamais de contenu faux. Chaque octet de l'en-tête, puis des octets au hasard. */
	@Test
	void aSingleChangedBitNeverGivesWrongContent() throws IOException {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		byte[] whole = Files.readAllBytes(file(KEY));
		SplittableRandom random = new SplittableRandom(6);
		for (int i = 0; i < GalaxyCacheFile.HEADER_BYTES + 300; i++) {
			int at = i < GalaxyCacheFile.HEADER_BYTES ? i : random.nextInt(GalaxyCacheFile.HEADER_BYTES, whole.length);
			byte[] damaged = whole.clone();
			damaged[at] ^= (byte) (1 << random.nextInt(8));
			Files.write(file(KEY), damaged);
			// Seule la version du format rend le fichier « absent » ; tout le reste est refusé.
			if (at >= 8 && at < 12) {
				assertNull(GalaxyCacheFile.open(folder, KEY), "octet " + at);
			} else {
				assertThrows(IOException.class, () -> readAll(KEY), "octet " + at);
			}
		}
	}

	/** En-tête aux sommes justes mais aux tailles absurdes : refusé à l'ouverture, avant de réserver quoi que ce soit. */
	@Test
	void absurdSizesAreRefusedOnOpening() throws IOException {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		byte[] whole = Files.readAllBytes(file(KEY));
		int cellBytes = KEY.sectionBytes(GalaxyCacheFile.CELLS, HALOS);
		for (int length : new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, -1, 0, cellBytes + 1}) {
			assertRefusedOnOpening(forged(whole, TABLE + 8 * GalaxyCacheFile.CELLS, length), "longueur de section " + length);
		}
		for (int halos : new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE, -1, GalaxyStars.DEFAULT_COUNT + 1}) {
			assertRefusedOnOpening(forged(whole, TABLE - 4, halos), "nombre de halos " + halos);
		}
	}

	/** Section aux sommes justes dont le flux se décompresse en trop ou en trop peu d'octets : refusée, la place n'est pas dépassée. */
	@Test
	void sectionsOfTheWrongLengthAreRefused() throws IOException {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		byte[] whole = Files.readAllBytes(file(KEY));
		int expected = KEY.sectionBytes(GalaxyCacheFile.VERTICES, HALOS);
		for (int raw : new int[] {1, expected - 1, expected + 1, 40 * expected}) {
			byte[] stream = deflate(new byte[raw]);
			ByteBuffer header = ByteBuffer.wrap(whole);
			int old = header.getInt(TABLE);
			byte[] file = new byte[whole.length - old + stream.length];
			System.arraycopy(whole, 0, file, 0, GalaxyCacheFile.HEADER_BYTES);
			System.arraycopy(stream, 0, file, GalaxyCacheFile.HEADER_BYTES, stream.length);
			System.arraycopy(whole, GalaxyCacheFile.HEADER_BYTES + old, file, GalaxyCacheFile.HEADER_BYTES + stream.length,
				whole.length - GalaxyCacheFile.HEADER_BYTES - old);
			ByteBuffer.wrap(file).putInt(TABLE, stream.length).putInt(TABLE + 4, sum(stream, stream.length));
			Files.write(file(KEY), forged(file, TABLE, stream.length));
			try (GalaxyCacheFile open = GalaxyCacheFile.open(folder, KEY)) {
				assertNotNull(open);
				assertThrows(IOException.class, () -> open.read(GalaxyCacheFile.VERTICES, ByteBuffer.allocate(expected)), raw + " octets au lieu de " + expected);
				ByteBuffer strip = ByteBuffer.allocate(open.sectionBytes(GalaxyCacheFile.STRIP));
				open.read(GalaxyCacheFile.STRIP, strip);
				assertFalse(strip.hasRemaining(), "les autres sections restent lisibles");
			}
		}
	}

	// --- Dossier ----------------------------------------------------------------------------------------------------------

	@Test
	void oneFilePerPaletteAndOnlyOurOwnOrphansAreRemoved() throws IOException {
		String orphan = "galaxy-classique.0123456789abcdef.tmp";
		List<String> kept = List.of("galaxy-braise.00000000000000ff.tmp", "galaxy-classique.tmp", "galaxy-classique.0123456789abcdeg.tmp",
			"galaxy-notes.txt", "photo.png");
		FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 7_200_000L);
		for (String name : Stream.concat(Stream.of(orphan), kept.stream()).toList()) {
			Files.writeString(folder.resolve(name), name);
			// Le premier de la liste gardée est récent : un autre jeu est peut-être en train de l'écrire.
			if (!name.equals(kept.getFirst())) {
				Files.setLastModifiedTime(folder.resolve(name), old);
			}
		}
		Files.createDirectory(folder.resolve("galaxy-classique.1123456789abcdef.tmp"));
		for (String build : new String[] {"0.3.1 (a)", "0.3.1 (b)", "0.3.2 (c)"}) {
			for (String palette : new String[] {"classique", "braise"}) {
				GalaxyCacheFile.Key key = new GalaxyCacheFile.Key(build, palette, RESOLUTION);
				GalaxyCacheFile.write(folder, key, HALOS, sections(key, HALOS, 1L));
			}
		}
		List<String> expected = new ArrayList<>(kept);
		expected.addAll(List.of("galaxy-classique.bin", "galaxy-braise.bin", "galaxy-classique.1123456789abcdef.tmp"));
		assertEquals(expected.stream().sorted().toList(), names());
	}

	/** Un orphelin s'en va aussi à la lecture : un fichier déjà bon n'est plus jamais réécrit. */
	@Test
	void readingRemovesOurOwnOrphans() throws IOException {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		FileTime old = FileTime.fromMillis(System.currentTimeMillis() - 7_200_000L);
		for (String name : List.of("galaxy-classique.0123456789abcdef.tmp", "galaxy-classique.0123.tmp")) {
			Files.setLastModifiedTime(Files.writeString(folder.resolve(name), name), old);
		}
		Files.writeString(folder.resolve("galaxy-braise.fedcba9876543210.tmp"), "en cours d'écriture par un autre jeu");
		readAll(KEY);
		assertEquals(List.of("galaxy-braise.fedcba9876543210.tmp", "galaxy-classique.0123.tmp", "galaxy-classique.bin"), names());
	}

	/** Mémoire pleine en pleine écriture : l'erreur remonte, sans fichier temporaire oublié. */
	@Test
	void anErrorWhileWritingLeavesNothingBehind() throws IOException {
		List<ByteBuffer> sections = sections(KEY, HALOS, 1L);
		// Un premier parcours vérifie les tailles ; l'erreur vient au second, une fois quelques sections écrites.
		List<ByteBuffer> failing = new AbstractList<>() {
			private int reads;

			@Override
			public ByteBuffer get(int index) {
				if (++reads > sections.size() + GalaxyCacheFile.CELLS) {
					throw new OutOfMemoryError("test");
				}
				return sections.get(index);
			}

			@Override
			public int size() {
				return sections.size();
			}
		};
		assertThrows(OutOfMemoryError.class, () -> GalaxyCacheFile.write(folder, KEY, HALOS, failing));
		assertEquals(List.of(), names());
	}

	/** Le fichier en place est tenu un instant par un autre programme (Windows refuse de le remplacer) : l'écriture insiste. */
	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aRefusedRenameIsTriedAgain() throws Exception {
		GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L));
		List<ByteBuffer> second = sections(KEY, HALOS, 2L);
		RandomAccessFile held = new RandomAccessFile(file(KEY).toFile(), "r");
		Thread holder = new Thread(() -> {
			try (held) {
				Thread.sleep(300L);
			} catch (IOException | InterruptedException e) {
				throw new IllegalStateException(e);
			}
		});
		holder.start();
		try {
			GalaxyCacheFile.write(folder, KEY, HALOS, second);
		} finally {
			holder.join();
		}
		assertSameSections(second, readAll(KEY));
		assertEquals(List.of("galaxy-classique.bin"), names());
	}

	/** Tenu jusqu'au bout : l'écriture est abandonnée sans rien laisser, et le fichier en place se relit, même encore tenu. */
	@Test
	@EnabledOnOs(OS.WINDOWS)
	void aRenameRefusedToTheEndLeavesTheFileInPlace() throws IOException {
		List<ByteBuffer> first = sections(KEY, HALOS, 1L);
		GalaxyCacheFile.write(folder, KEY, HALOS, first);
		try (RandomAccessFile held = new RandomAccessFile(file(KEY).toFile(), "r")) {
			assertThrows(IOException.class, () -> GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 2L)));
			assertEquals(List.of("galaxy-classique.bin"), names());
			assertSameSections(first, readAll(KEY));
		}
	}

	/** Dossier impossible à créer, fichier remplacé par un dossier : une {@link IOException}, et rien ne traîne. */
	@Test
	void unusableFoldersFailCleanly() throws IOException {
		Path notAFolder = Files.writeString(folder.resolve("fichier"), "x");
		assertThrows(IOException.class, () -> GalaxyCacheFile.write(notAFolder, KEY, HALOS, sections(KEY, HALOS, 1L)));
		assertNull(openQuietly(notAFolder));
		Files.delete(notAFolder);
		Files.createDirectory(file(KEY));
		Files.writeString(file(KEY).resolve("dedans"), "x");
		assertThrows(IOException.class, () -> GalaxyCacheFile.write(folder, KEY, HALOS, sections(KEY, HALOS, 1L)));
		assertThrows(IOException.class, () -> GalaxyCacheFile.open(folder, KEY));
		assertEquals(List.of("galaxy-classique.bin"), names(), "fichier temporaire effacé après l'échec");
	}

	/** Plusieurs jeux sur le même dossier : un lecteur ne voit jamais qu'un fichier entier, le sien ou aucun. */
	@Test
	void concurrentWritersNeverShowAHalfFile() throws Exception {
		List<ByteBuffer> mine = sections(KEY, HALOS, 1L);
		GalaxyCacheFile.Key other = new GalaxyCacheFile.Key("0.3.2 (autre)", "classique", RESOLUTION);
		List<ByteBuffer> theirs = sections(other, HALOS + 3, 2L);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		AtomicInteger written = new AtomicInteger();
		List<Thread> writers = new ArrayList<>();
		for (int w = 0; w < 4; w++) {
			boolean first = w % 2 == 0;
			Thread writer = new Thread(() -> {
				for (int i = 0; i < 25; i++) {
					try {
						GalaxyCacheFile.write(folder, first ? KEY : other, first ? HALOS : HALOS + 3, first ? mine : theirs);
						written.incrementAndGet();
					} catch (IOException e) {
						// Windows peut refuser jusqu'au bout de remplacer un fichier ouvert par un autre : l'écriture est abandonnée.
					} catch (Throwable t) {
						failure.compareAndSet(null, t);
					}
				}
			});
			writers.add(writer);
			writer.start();
		}
		int read = 0;
		while (writers.stream().anyMatch(Thread::isAlive)) {
			try (GalaxyCacheFile file = GalaxyCacheFile.open(folder, KEY)) {
				if (file != null) {
					assertSameSections(mine, readAll(file));
					read++;
				}
			} catch (java.nio.file.FileSystemException e) {
				// Accès refusé pendant le remplacement (Windows) : le jeu recalculerait.
			}
			// Lu sans répit, le fichier ne serait presque jamais remplaçable : chaque écriture irait au bout de ses essais.
			Thread.sleep(2L);
		}
		assertNull(failure.get());
		assertTrue(written.get() > 0 && read > 0, written.get() + " écritures, " + read + " lectures");
		assertEquals(List.of("galaxy-classique.bin"), names());
	}

	// --- Outils -----------------------------------------------------------------------------------------------------------

	private GalaxyCacheFile openQuietly(Path where) {
		try {
			return GalaxyCacheFile.open(where, KEY);
		} catch (IOException e) {
			return null;
		}
	}

	private void assertRefusedOnOpening(byte[] file, String what) throws IOException {
		Files.write(file(KEY), file);
		assertThrows(IOException.class, () -> GalaxyCacheFile.open(folder, KEY).close(), what);
	}

	/** Copie du fichier où l'entier en {@code at} vaut {@code value}, somme de l'en-tête refaite. */
	private static byte[] forged(byte[] file, int at, int value) {
		byte[] copy = file.clone();
		ByteBuffer.wrap(copy).putInt(at, value);
		ByteBuffer.wrap(copy).putInt(HEADER_SUM, sum(copy, HEADER_SUM));
		return copy;
	}

	private static int sum(byte[] bytes, int length) {
		CRC32C sum = new CRC32C();
		sum.update(bytes, 0, length);
		return (int) sum.getValue();
	}

	private static byte[] deflate(byte[] raw) {
		Deflater deflater = new Deflater(Deflater.BEST_SPEED);
		deflater.setInput(raw);
		deflater.finish();
		byte[] out = new byte[raw.length + 64];
		int length = deflater.deflate(out);
		assertTrue(deflater.finished());
		deflater.end();
		return java.util.Arrays.copyOf(out, length);
	}

	private Path file(GalaxyCacheFile.Key key) {
		return folder.resolve(key.fileName());
	}

	private List<String> names() throws IOException {
		try (Stream<Path> files = Files.list(folder)) {
			return files.map(path -> path.getFileName().toString()).sorted().toList();
		}
	}

	/** Sections des tailles attendues : l'une incompressible (gardée brute), les autres d'octets répétitifs. */
	private static List<ByteBuffer> sections(GalaxyCacheFile.Key key, int halos, long seed) {
		SplittableRandom random = new SplittableRandom(seed);
		List<ByteBuffer> sections = new ArrayList<>();
		for (int section = 0; section < GalaxyCacheFile.SECTIONS; section++) {
			byte[] bytes = new byte[key.sectionBytes(section, halos)];
			if (section == GalaxyCacheFile.CELLS + 1) {
				random.nextBytes(bytes);
			} else {
				for (int i = 0; i < bytes.length; i++) {
					bytes[i] = (byte) (random.nextInt(4) * (section + 1));
				}
			}
			ByteBuffer direct = ByteBuffer.allocateDirect(bytes.length);
			sections.add(direct.put(bytes).flip());
		}
		return sections;
	}

	private List<ByteBuffer> readAll(GalaxyCacheFile.Key key) throws IOException {
		try (GalaxyCacheFile file = GalaxyCacheFile.open(folder, key)) {
			assertNotNull(file);
			assertEquals(HALOS, file.halos());
			return readAll(file);
		}
	}

	private static List<ByteBuffer> readAll(GalaxyCacheFile file) throws IOException {
		List<ByteBuffer> sections = new ArrayList<>();
		for (int section = 0; section < GalaxyCacheFile.SECTIONS; section++) {
			ByteBuffer target = ByteBuffer.allocateDirect(file.sectionBytes(section));
			file.read(section, target);
			sections.add(target.flip());
		}
		return sections;
	}

	private static void assertSameSections(List<ByteBuffer> expected, List<ByteBuffer> actual) {
		assertEquals(expected.size(), actual.size());
		for (int section = 0; section < expected.size(); section++) {
			byte[] a = new byte[expected.get(section).remaining()];
			byte[] b = new byte[actual.get(section).remaining()];
			expected.get(section).duplicate().get(a);
			actual.get(section).duplicate().get(b);
			assertArrayEquals(a, b, "section " + section);
		}
	}
}
