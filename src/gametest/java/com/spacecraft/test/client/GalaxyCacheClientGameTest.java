package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Voie lactée gardée sur le disque (P6C_DESIGN, « Voie lactée gardée sur le disque (2026-12-25) »), en jeu ; le format du fichier est
 * testé par {@code GalaxyCacheFileTest}.
 * <ul>
 *   <li>coupée par défaut en développement : ni lecture ni fichier ;</li>
 *   <li>calculée puis écrite à la première entrée dans l'espace, relue à la suivante (autre monde) : mêmes envois au GPU, à l'octet
 *       près ({@link GalaxyUploads}) ;</li>
 *   <li>joueur parti pendant la lecture (à divers instants) ou pendant l'écriture : aucune image oubliée en mémoire native, fichier
 *       écrit quand même, et bon ;</li>
 *   <li>fichier abîmé (étoiles ou fond) : recalculée à l'identique et fichier refait ;</li>
 *   <li>fichier valide tenu par un autre programme : l'écriture est abandonnée, la lecture suivante a lieu quand même ; dossier
 *       inutilisable : recalculée, sans plantage.</li>
 * </ul>
 */
public class GalaxyCacheClientGameTest implements FabricClientGameTest {
	private static final int TIMEOUT = 2400;
	/** Instants du départ pendant la lecture (ms après le début de l'image qui la suit) ; la lecture dure de l'ordre de 100 ms. */
	private static final int[] DEPARTURES = {0, 1, 3, 8, 20, 40, 60, 80, 120};
	/** Seul système qui refuse de remplacer un fichier ouvert par un autre programme. */
	private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		Path before = context.computeOnClient(minecraft -> GalaxySky.cacheFolder());
		check(before == null || System.getProperty(GalaxySky.CACHE_PROPERTY) != null, "cache actif en développement sans être demandé : " + before);
		String identity = LocalVersion.get().build();
		check(VersionCheck.identifiesJar(identity), "cache toujours coupé pour ce build, qui n'identifie pas son jar : " + identity);
		Path build = FabricLoader.getInstance().getGameDir().toAbsolutePath().getParent().getParent();
		Path folder = build.resolve("galaxy_cache_test");
		clear(folder);
		try {
			run(context, folder);
		} finally {
			context.runOnClient(minecraft -> {
				GalaxySky.enabled = true;
				GalaxySky.release();
				GalaxySky.keepIn(before);
			});
		}
	}

	private static void run(ClientGameTestContext context, Path folder) {
		Path file = folder.resolve("galaxy-" + GalaxySky.DEFAULT_PALETTE.id() + ".bin");
		List<String> computed;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			enterSpace(context, world.getServer());
			check(!load(context, "cache coupé").fromDisk() && !Files.exists(folder), "cache coupé : rien ne doit être écrit");
			context.runOnClient(minecraft -> GalaxySky.keepIn(folder));
			context.runOnClient(minecraft -> GalaxyUploads.record());
			GalaxySky.Stats stats = load(context, "première entrée");
			computed = context.computeOnClient(minecraft -> GalaxyUploads.stop());
			check(!stats.fromDisk(), "première entrée : " + stats);
			// Bande du sprite (3 niveaux), sommets, 6 cases, niveaux 1 et 2.
			check(computed.size() == 12, "envois au GPU relevés : " + computed);
			awaitWritten(context, file);
		}
		awaitNoNativeImage(context, "sortie du premier monde");
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(minecraft -> GalaxyUploads.record());
			enterSpace(context, world.getServer());
			sameAsComputed(context, computed, true, "autre monde");
			departuresWhileReading(context, computed);
			departureWhileWriting(context, file, computed);
			damaged(context, file, computed);
			refusedWrite(context, file, computed);
			unusableFolder(context, folder, computed);
		}
		context.waitTicks(5);
		awaitNoNativeImage(context, "sortie du second monde");
		GalaxySky.Stats after = context.computeOnClient(minecraft -> GalaxySky.stats());
		check(!after.starsReady() && after.gpuBytes() == 0L, "Voie lactée non libérée hors du monde : " + after);
	}

	/** Le joueur quitte (tout est libéré) pendant la lecture : aucune image native ne reste, et la lecture suivante est bonne. */
	private static void departuresWhileReading(ClientGameTestContext context, List<String> computed) {
		int early = 0;
		int mostImages = 0;
		for (int delay : DEPARTURES) {
			context.runOnClient(minecraft -> {
				GalaxySky.release();
				GalaxySky.enabled = true;
			});
			// Au moins une image : la lecture est lancée.
			context.waitTick();
			int images = context.computeOnClient(minecraft -> {
				pause(delay);
				int held = GalaxySky.skyReady() ? -1 : GalaxySky.stats().nativeImages();
				GalaxySky.release();
				GalaxySky.enabled = false;
				return held;
			});
			early += images >= 0 ? 1 : 0;
			mostImages = Math.max(mostImages, images);
			awaitNoNativeImage(context, "départ " + delay + " ms après le début de la lecture");
		}
		// Plus que la bande du sprite (3 images) : le fond était en cours de lecture ou lu, pas encore envoyé.
		check(early > 0 && mostImages > 3, "aucun départ n'est tombé pendant la lecture : " + early + " départs, " + mostImages + " images au plus");
		SpaceCraft.LOGGER.info("[GalaxyCacheTest] départs avant l'affichage : {} sur {} ({} images natives au plus), aucune oubliée", early,
			DEPARTURES.length, mostImages);
		reload(context);
		sameAsComputed(context, computed, true, "après les départs");
	}

	/** Le joueur quitte dès que la Voie lactée calculée est affichée : son écriture se termine, le fichier est bon. */
	private static void departureWhileWriting(ClientGameTestContext context, Path file, List<String> computed) {
		delete(file);
		context.runOnClient(minecraft -> GalaxySky.release());
		context.waitFor(minecraft -> {
			if (!GalaxySky.skyReady()) {
				return false;
			}
			// L'écriture vient d'être lancée, dans cette image ou la précédente.
			GalaxySky.release();
			GalaxySky.enabled = false;
			return true;
		}, TIMEOUT);
		awaitWritten(context, file);
		reload(context);
		sameAsComputed(context, computed, true, "fichier écrit pendant un départ");
	}

	/** Un octet changé dans les étoiles, puis dans le fond : recalculée à l'identique, fichier refait. */
	private static void damaged(ClientGameTestContext context, Path file, List<String> computed) {
		for (double place : new double[] {0.01, 0.6}) {
			byte[] bytes = read(file);
			bytes[(int) (bytes.length * place)] ^= 0x10;
			write(file, bytes);
			reload(context);
			sameAsComputed(context, computed, false, "fichier abîmé à " + place);
			context.waitFor(minecraft -> GalaxySky.stats().nativeImages() == 0, TIMEOUT);
			reload(context);
			sameAsComputed(context, computed, true, "fichier refait");
		}
	}

	/**
	 * Un second jeu écrit le fichier pendant que celui-ci calcule, puis quelqu'un le tient ouvert : Windows refuse de le remplacer.
	 * L'écriture est abandonnée, mais le fichier est valide et l'entrée suivante le relit.
	 */
	private static void refusedWrite(ClientGameTestContext context, Path file, List<String> computed) {
		byte[] valid = read(file);
		delete(file);
		reload(context);
		// Étoiles calculées : ce jeu n'ouvrira plus de fichier, il calcule le fond.
		context.waitFor(minecraft -> GalaxySky.starsReady(), TIMEOUT);
		write(file, valid);
		FileTime placed = FileTime.fromMillis((System.currentTimeMillis() / 1000L - 60L) * 1000L);
		try {
			Files.setLastModifiedTime(file, placed);
			try (RandomAccessFile held = new RandomAccessFile(file.toFile(), "r")) {
				sameAsComputed(context, computed, false, "fichier tenu par un autre");
				awaitWritten(context, file);
				check(!WINDOWS || Files.getLastModifiedTime(file).equals(placed), "le fichier tenu a été remplacé : l'essai ne prouve rien");
				reload(context);
				sameAsComputed(context, computed, true, "après une écriture refusée");
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Le « dossier » est un fichier : ni lecture ni écriture possibles, la Voie lactée est là quand même. */
	private static void unusableFolder(ClientGameTestContext context, Path folder, List<String> computed) {
		Path wrong = folder.resolve("pas_un_dossier");
		write(wrong, new byte[] {1});
		context.runOnClient(minecraft -> GalaxySky.keepIn(wrong));
		reload(context);
		sameAsComputed(context, computed, false, "dossier inutilisable");
		context.waitFor(minecraft -> GalaxySky.stats().nativeImages() == 0, TIMEOUT);
	}

	// --- Outils -----------------------------------------------------------------------------------------------------------

	private static void enterSpace(ClientGameTestContext context, TestServerContext server) {
		context.waitFor(minecraft -> ClientEarth.hasMap(), TIMEOUT);
		server.runCommand("gamemode spectator @a");
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(0) && minecraft.gui.screen() == null,
			600);
	}

	/** Tout est libéré, relevé remis à zéro ; la prochaine image relance la lecture ou le calcul. */
	private static void reload(ClientGameTestContext context) {
		context.runOnClient(minecraft -> {
			GalaxySky.release();
			GalaxyUploads.record();
			GalaxySky.enabled = true;
		});
	}

	private static GalaxySky.Stats load(ClientGameTestContext context, String step) {
		context.runOnClient(minecraft -> GalaxySky.release());
		return awaitSky(context, step);
	}

	private static GalaxySky.Stats awaitSky(ClientGameTestContext context, String step) {
		context.waitFor(minecraft -> GalaxySky.skyReady(), TIMEOUT);
		GalaxySky.Stats stats = context.computeOnClient(minecraft -> GalaxySky.stats());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[GalaxyCacheTest] %s : %s, étoiles %.0f ms, fond %.0f ms", step,
			stats.fromDisk() ? "relue du disque" : "calculée", stats.starsMillis(), stats.skyMillis()));
		return stats;
	}

	private static void sameAsComputed(ClientGameTestContext context, List<String> computed, boolean fromDisk, String step) {
		GalaxySky.Stats stats = awaitSky(context, step);
		List<String> uploads = context.computeOnClient(minecraft -> GalaxyUploads.stop());
		check(stats.fromDisk() == fromDisk, step + " : " + (fromDisk ? "relue" : "calculée") + " attendue, " + stats);
		check(uploads.equals(computed), step + " : envois au GPU différents : " + uploads + " au lieu de " + computed);
	}

	/** Fichier en place, écriture finie (images rendues), sans fichier temporaire. */
	private static void awaitWritten(ClientGameTestContext context, Path file) {
		context.waitFor(minecraft -> Files.isRegularFile(file) && GalaxySky.stats().nativeImages() == 0, TIMEOUT);
		try (Stream<Path> files = Files.list(file.getParent())) {
			check(files.noneMatch(path -> path.toString().endsWith(".tmp")), "fichier temporaire oublié à côté de " + file);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[GalaxyCacheTest] fichier de %.1f Mo", Files.size(file) / 1048576.0));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void awaitNoNativeImage(ClientGameTestContext context, String step) {
		for (int tick = 0; tick < 400; tick++) {
			if (context.computeOnClient(minecraft -> GalaxySky.stats().nativeImages()) == 0) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(step + " : " + context.computeOnClient(minecraft -> GalaxySky.stats().nativeImages()) + " images en mémoire native");
	}

	private static void pause(int millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private static void clear(Path folder) {
		if (!Files.isDirectory(folder)) {
			return;
		}
		try (Stream<Path> files = Files.list(folder)) {
			for (Path file : files.toList()) {
				Files.delete(file);
			}
			Files.delete(folder);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void delete(Path file) {
		try {
			Files.delete(file);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static byte[] read(Path file) {
		try {
			return Files.readAllBytes(file);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void write(Path file, byte[] bytes) {
		try {
			Files.write(file, bytes);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
