package com.spacecraft.space.sky;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * Aperçus de la Voie lactée hors du jeu (P6C_DESIGN, « Voie lactée (2026-10-15) »), dans {@code build/sky_previews/} (propriété
 * {@code spacecraft.buildDir} posée par Gradle ; sinon {@code ../sky_previews} depuis le répertoire de travail des tests), pour
 * chaque palette ({@code <id>} : {@code classique}, {@code nebuleuse}, {@code braise}) :
 * <ul>
 *   <li>{@code panorama_<id>.png} : panoramique équirectangulaire 4 096 × 2 048 en coordonnées galactiques (cœur au centre,
 *   bande à l'horizontale), étoiles comprises (points) ;</li>
 *   <li>{@code panorama_monde_<id>.png} : la même dans le repère du monde (2 048 × 1 024 ; azimut 0 = nord à gauche, hauteur +90°
 *   en haut) : la bande inclinée de 60° telle qu'elle traverse le ciel du jeu ;</li>
 *   <li>{@code coeur_<id>.png} : vue en perspective 1 920 × 1 080, champ vertical de 70° (FOV du jeu), centrée sur le cœur
 *   galactique ; {@code coeur_gros_plan_<id>.png} : champ de 35° (détail des bandes de poussière).</li>
 * </ul>
 * Fond lu dans le cubemap comme le GPU (pleine résolution, 1 024² par face), étoiles ajoutées comme le mélange additif du jeu.
 * Quelques secondes par palette.
 */
class GalaxyPreviewTest {
	@Test
	void writePreviews() throws IOException {
		System.setProperty("java.awt.headless", "true");
		Path dir = outputDir();
		Files.createDirectories(dir);
		int threads = Math.clamp(Runtime.getRuntime().availableProcessors() - 1, 1, 8);
		StringBuilder report = new StringBuilder("Aperçus de la Voie lactée (fond 1024² par face, " + threads + " fils)\n");
		for (GalaxyPalette palette : GalaxyPalette.values()) {
			GalaxyModel model = new GalaxyModel(palette);
			long start = System.nanoTime();
			GalaxyCubemap cubemap = GalaxyCubemap.generate(model, GalaxyCubemap.DEFAULT_RESOLUTION, threads, () -> false);
			double skySeconds = (System.nanoTime() - start) / 1.0e9;
			GalaxyStars stars = GalaxyStars.generate(model, GalaxyStars.DEFAULT_COUNT);
			write(SkyPreviews.galacticPanorama(cubemap, stars, 4096, 2048), dir.resolve("panorama_" + palette.id() + ".png"));
			write(SkyPreviews.worldPanorama(cubemap, stars, 2048, 1024), dir.resolve("panorama_monde_" + palette.id() + ".png"));
			double[] core = GalaxyModel.galacticToWorld(0.0, 0.0);
			write(SkyPreviews.perspective(cubemap, stars, core, 70.0, 1920, 1080), dir.resolve("coeur_" + palette.id() + ".png"));
			write(SkyPreviews.perspective(cubemap, stars, GalaxyModel.galacticToWorld(-8.0, 3.0), 35.0, 1920, 1080),
				dir.resolve("coeur_gros_plan_" + palette.id() + ".png"));
			report.append(String.format(Locale.ROOT, "%s : fond en %.2f s, %d étoiles (%d halos)%n", palette.id(), skySeconds, stars.count(),
				stars.haloCount()));
		}
		Files.writeString(dir.resolve("apercus.txt"), report.toString(), StandardCharsets.UTF_8);
		System.out.print(report);
		assertTrue(Files.size(dir.resolve("panorama_classique.png")) > 100_000, "panoramique écrite");
	}

	private static void write(BufferedImage image, Path file) throws IOException {
		ImageIO.write(image, "png", file.toFile());
	}

	private static Path outputDir() {
		String build = System.getProperty("spacecraft.buildDir");
		return build != null ? Path.of(build, "sky_previews") : Path.of("..", "sky_previews");
	}
}
