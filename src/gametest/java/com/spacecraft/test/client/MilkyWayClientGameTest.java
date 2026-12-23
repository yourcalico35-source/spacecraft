package com.spacecraft.test.client;

import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.space.EarthDepthMask;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.render.space.SpaceSkyRenderer;
import com.spacecraft.client.render.space.SpaceSkyStats;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.sky.GalaxyModel;
import com.spacecraft.space.sky.GalaxyPalette;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Voie lactée de l'espace (P6C_DESIGN, « Voie lactée (2026-10-15) »), dans un vrai monde solo au préréglage normal (carte de la
 * Terre réelle) :
 * <ul>
 *   <li>génération en tâche de fond au premier passage dans l'espace, puis fond et étoiles affichés, étoiles vanilla remplacées ;</li>
 *   <li>état OpenGL après le ciel : masque de couleur entier (15), masque de profondeur de la Terre toujours dessiné ;</li>
 *   <li>ordre : la Voie lactée est cachée par la Terre (vue depuis l'arrivée au-dessus du dessus : aucun pixel de la Terre ne
 *       change quand on retire la Voie lactée) et par le Soleil (centre du Soleil inchangé) ;</li>
 *   <li>à l'infini : la même vue du cœur depuis la tranche 0 et la tranche +1 (pixels du ciel identiques, astéroïdes près) ;</li>
 *   <li>coût CPU du ciel complet (médiane sous 0,1 ms par image) ;</li>
 *   <li>pas de fuite : après la fermeture du monde, plus rien d'alloué ;</li>
 *   <li>captures pour chacune des 3 palettes : (a) le cœur, (b) la bande et la Terre depuis le départ, (b2) la bande au-dessus de
 *       l'horizon de la Terre depuis l'arrivée de la montée, (c) le Soleil et la bande, (d) l'astéroïde de départ devant le cœur.
 *       Copiées dans {@code build/sky_previews/captures/} (le dossier des captures est vidé à chaque lancement).</li>
 * </ul>
 */
public class MilkyWayClientGameTest implements FabricClientGameTest {
	private static final ResourceKey<Level> SLICE0 = SpaceSliceLevels.key(0);
	private static final double EYE = 1.62;
	private static final double COST_BUDGET_MS = 0.1;
	/** Œil au-dessus de l'astéroïde de départ (son sommet est vers y = 1 115). */
	private static final double VIEW_X = 0.5;
	private static final double VIEW_Y = AsteroidField.START_CENTER_Y + 40.0;
	private static final double VIEW_Z = 0.5;
	/** Arrivée de la montée au-dessus du centre du dessus de la Terre (yeux). */
	private static final double ARRIVAL_X = EarthLayout.CENTER_X + 0.5;
	private static final double ARRIVAL_EYE_Y = EarthLayout.CENTER_Y + EarthLayout.HALF_SIZE + EarthLayout.spaceArrivalGap + EYE;
	private static final double ARRIVAL_Z = EarthLayout.CENTER_Z + 0.5;
	/** Attente de la génération (ticks) : quelques secondes sur 6 fils, plus sur une machine chargée. */
	private static final int GENERATION_TIMEOUT = 2400;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		double defaultFadeIn = context.computeOnClient(minecraft -> minecraft.options.chunkSectionFadeInTime().get());
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			minecraft.options.chunkSectionFadeInTime().set(0.0);
		});
		try {
			run(context);
		} finally {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.chunkSectionFadeInTime().set(defaultFadeIn);
				GalaxySky.enabled = true;
				GalaxySky.select(GalaxySky.DEFAULT_PALETTE);
				SpaceSkyRenderer.probeGlState = false;
			});
		}
	}

	private static void run(ClientGameTestContext context) {
		try (TestSingleplayerContext world = context.worldBuilder()
			.adjustSettings(creator -> creator.setWorldType(new WorldCreationUiState.WorldTypeEntry(
				creator.getSettings().worldgenLoadContext().lookupOrThrow(Registries.WORLD_PRESET).getOrThrow(WorldPresets.NORMAL))))
			.create()) {
			TestServerContext server = world.getServer();
			context.waitFor(minecraft -> ClientEarth.hasMap(), 2400);
			context.runOnClient(minecraft -> GalaxySky.select(GalaxySky.DEFAULT_PALETTE));
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SLICE0, 600);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(20);

			teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, 110.0F, -35.0F);
			awaitGalaxy(context);
			boolean vanillaReplaced = context.computeOnClient(minecraft -> SpaceSkyRenderer.replacesVanillaStars());
			check(vanillaReplaced, "étoiles vanilla non remplacées");

			glState(context);
			hiddenByEarthAndSun(context, server);
			sameFromAnotherSlice(context, server);
			cost(context, server);
			for (GalaxyPalette palette : GalaxyPalette.values()) {
				captures(context, server, palette);
			}
		}
		// Pas de fuite : hors de tout monde, la texture, les tampons et le sprite sont rendus.
		context.waitTicks(5);
		GalaxySky.Stats after = context.computeOnClient(minecraft -> GalaxySky.stats());
		SpaceCraft.LOGGER.info("[MilkyWayTest] après la fermeture du monde : {}", after);
		check(!after.starsReady() && !after.skyReady() && after.gpuBytes() == 0L, "Voie lactée non libérée hors du monde : " + after);
	}

	/** Attend le fond (fil de fond puis envoi au GPU) et journalise le bilan de la génération. */
	private static void awaitGalaxy(ClientGameTestContext context) {
		context.waitFor(minecraft -> GalaxySky.skyReady(), GENERATION_TIMEOUT);
		context.waitTicks(2);
		GalaxySky.Stats stats = context.computeOnClient(minecraft -> GalaxySky.stats());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[MilkyWayTest] %s : %d étoiles (%d halos) en %.0f ms, fond %d² par face en %.0f ms (fil de"
			+ " fond), envoi au GPU %.1f ms au total, mémoire GPU du fond %.1f Mo", stats.palette().id(), stats.stars(), stats.halos(), stats.starsMillis(),
			stats.resolution(), stats.skyMillis(), stats.uploadMillis(), stats.gpuBytes() / 1048576.0));
		check(stats.starsReady() && stats.skyReady() && stats.stars() > 5000, "Voie lactée incomplète : " + stats);
	}

	/**
	 * Après la passe du ciel (Voie lactée comprise) : masque de couleur OpenGL réel entier (Distant Horizons rend en OpenGL
	 * direct) et masque de profondeur de la Terre dessiné.
	 */
	private static void glState(ClientGameTestContext context) {
		context.runOnClient(minecraft -> SpaceSkyRenderer.probeGlState = true);
		context.waitTicks(3);
		int colorMask = context.computeOnClient(minecraft -> SpaceSkyRenderer.colorMaskAfterSky);
		boolean mask = context.computeOnClient(minecraft -> EarthDepthMask.lastFrame);
		context.runOnClient(minecraft -> SpaceSkyRenderer.probeGlState = false);
		SpaceCraft.LOGGER.info("[MilkyWayTest] masque de couleur OpenGL après le ciel : {}, masque de profondeur de la Terre : {}", colorMask, mask);
		check(colorMask == ColorTargetState.WRITE_ALL, "masque de couleur OpenGL après le ciel : " + colorMask + " au lieu de 15");
		check(mask, "masque de profondeur de la Terre non dessiné");
	}

	/**
	 * La Voie lactée est dessinée avant la Terre et le Soleil. Depuis l'arrivée de la montée, regard 20° sous l'horizontale vers
	 * le cœur : la moitié basse de l'image est le dessus de la Terre ; avec et sans la Voie lactée, aucun de ses pixels ne change,
	 * alors que le ciel au-dessus de l'horizon change. Regard sur le Soleil : son centre ne change pas.
	 */
	private static void hiddenByEarthAndSun(ClientGameTestContext context, TestServerContext server) {
		teleport(context, server, SLICE0, ARRIVAL_X, ARRIVAL_EYE_Y, ARRIVAL_Z, 110.0F, 20.0F);
		Path with = Shots.take(context, "voie_lactee_terre_devant");
		context.runOnClient(minecraft -> GalaxySky.enabled = false);
		context.waitTicks(3);
		Path without = Shots.take(context, "voie_lactee_terre_devant_sans");
		Region earth = diff(with, without, 0.0, 0.55, 1.0, 1.0);
		Region sky = diff(with, without, 0.0, 0.0, 1.0, 0.2);
		SpaceCraft.LOGGER.info("[MilkyWayTest] Terre devant la Voie lactée : bas de l'image (Terre) {}, haut (ciel) {}", earth, sky);
		check(earth.changed() <= 8, "la Voie lactée passe devant la Terre : " + earth);
		check(sky.changed() > sky.pixels() / 20, "la Voie lactée n'est pas dessinée au-dessus de l'horizon : " + sky);

		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, -90.0F, -50.0F);
		Path sunWithout = Shots.take(context, "voie_lactee_soleil_sans");
		context.runOnClient(minecraft -> GalaxySky.enabled = true);
		context.waitTicks(3);
		Path sunWith = Shots.take(context, "voie_lactee_soleil");
		Region sun = diff(sunWith, sunWithout, 0.49, 0.49, 0.51, 0.51);
		SpaceCraft.LOGGER.info("[MilkyWayTest] Soleil devant la Voie lactée : centre {}", sun);
		check(sun.changed() == 0, "la Voie lactée passe devant le Soleil : " + sun);
	}

	/**
	 * À l'infini : la même vue du cœur depuis la tranche 0 et la tranche +1 (le cœur est 35° au-dessus de l'horizon, la Terre
	 * hors champ) ; au plus 3 % des pixels du haut de l'image diffèrent (astéroïdes).
	 */
	private static void sameFromAnotherSlice(ClientGameTestContext context, TestServerContext server) {
		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, 110.0F, -60.0F);
		Path zero = Shots.take(context, "voie_lactee_tranche0");
		teleport(context, server, SpaceSliceLevels.key(1), VIEW_X, 0.5, VIEW_Z, 110.0F, -60.0F);
		Path plusOne = Shots.take(context, "voie_lactee_tranche1");
		Region top = diff(zero, plusOne, 0.0, 0.0, 1.0, 0.5);
		SpaceCraft.LOGGER.info("[MilkyWayTest] même vue depuis les tranches 0 et +1 : {}", top);
		check(top.changed() <= top.pixels() * 3 / 100, "Voie lactée différente d'une tranche à l'autre : " + top);
	}

	/**
	 * Coût CPU du ciel complet (Voie lactée, Soleil, Terre, masque) sur 120 images, puis, pour comparaison, le même ciel sans la
	 * Voie lactée (étoiles vanilla), au même endroit et dans la même session.
	 */
	private static void cost(ClientGameTestContext context, TestServerContext server) {
		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, 135.0F, 10.0F);
		SpaceSkyStats.Snapshot with = measure(context);
		context.runOnClient(minecraft -> GalaxySky.enabled = false);
		SpaceSkyStats.Snapshot without = measure(context);
		context.runOnClient(minecraft -> GalaxySky.enabled = true);
		context.waitTicks(3);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[MilkyWayTest] coût du ciel avec la Voie lactée : médiane %.4f ms, moyenne %.4f ms, 95e"
			+ " centile %.4f ms, au plus %.4f ms, sur %d images ; sans elle : médiane %.4f ms, moyenne %.4f ms ; écart des médianes %.4f ms",
			with.medianMillis(), with.averageMillis(), with.p95Millis(), with.maxMillis(), with.frames(), without.medianMillis(), without.averageMillis(),
			with.medianMillis() - without.medianMillis()));
		check(with.frames() >= 60, "images dessinées : " + with.frames());
		check(with.medianMillis() < COST_BUDGET_MS, String.format(Locale.ROOT, "ciel trop coûteux : %.4f ms par image (médiane)",
			with.medianMillis()));
	}

	private static SpaceSkyStats.Snapshot measure(ClientGameTestContext context) {
		context.waitTicks(3);
		context.runOnClient(minecraft -> SpaceSkyStats.reset());
		context.waitTicks(120);
		return context.computeOnClient(minecraft -> SpaceSkyStats.snapshot());
	}

	/** Les captures d'une palette (régénérée si besoin), copiées dans {@code build/sky_previews/captures/}. */
	private static void captures(ClientGameTestContext context, TestServerContext server, GalaxyPalette palette) {
		context.runOnClient(minecraft -> GalaxySky.select(palette));
		context.waitTicks(2);
		awaitGalaxy(context);
		String prefix = "voie_lactee_" + palette.id() + "_";
		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, 110.0F, -35.0F);
		keep(Shots.take(context, prefix + "a_coeur"));
		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, 105.0F, -8.0F);
		keep(Shots.take(context, prefix + "b_bande_et_terre"));
		teleport(context, server, SLICE0, ARRIVAL_X, ARRIVAL_EYE_Y, ARRIVAL_Z, 110.0F, -12.0F);
		keep(Shots.take(context, prefix + "b2_horizon_de_la_terre"));
		teleport(context, server, SLICE0, VIEW_X, VIEW_Y, VIEW_Z, -105.0F, -45.0F);
		keep(Shots.take(context, prefix + "c_soleil_et_bande"));
		// L'astéroïde de départ entre l'œil et le cœur : œil à 60 blocs de son centre, à l'opposé du cœur.
		double[] core = GalaxyModel.center();
		double x = AsteroidField.START_X - 60.0 * core[0];
		double y = AsteroidField.START_Y - 60.0 * core[1];
		double z = AsteroidField.START_Z - 60.0 * core[2];
		float yaw = (float) Math.toDegrees(Math.atan2(-core[0], core[2]));
		float pitch = (float) -Math.toDegrees(Math.asin(core[1]));
		teleport(context, server, SLICE0, x, y, z, yaw, pitch);
		context.waitFor(minecraft -> minecraft.levelRenderer.hasRenderedAllSections(), 400);
		keep(Shots.take(context, prefix + "d_asteroide_devant"));
	}

	/** Copie d'une capture hors du dossier vidé à chaque lancement. */
	private static void keep(Path shot) {
		try {
			Path build = FabricLoader.getInstance().getGameDir().toAbsolutePath().getParent().getParent();
			Path dir = build.resolve("sky_previews").resolve("captures");
			Files.createDirectories(dir);
			Files.copy(shot, dir.resolve(shot.getFileName()), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Pixels comparés et pixels changés (écart de plus de 24 sur une composante) dans un rectangle (fractions de l'image). */
	record Region(int pixels, int changed, int maxDelta) {
	}

	private static Region diff(Path first, Path second, double x0, double y0, double x1, double y1) {
		try {
			BufferedImage a = ImageIO.read(first.toFile());
			BufferedImage b = ImageIO.read(second.toFile());
			int width = Math.min(a.getWidth(), b.getWidth());
			int height = Math.min(a.getHeight(), b.getHeight());
			int pixels = 0;
			int changed = 0;
			int maxDelta = 0;
			for (int y = (int) (y0 * height); y < Math.max((int) (y0 * height) + 1, (int) (y1 * height)); y++) {
				for (int x = (int) (x0 * width); x < Math.max((int) (x0 * width) + 1, (int) (x1 * width)); x++) {
					int pa = a.getRGB(x, y);
					int pb = b.getRGB(x, y);
					int delta = Math.max(Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF)), Math.max(Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF)),
						Math.abs((pa & 0xFF) - (pb & 0xFF))));
					maxDelta = Math.max(maxDelta, delta);
					changed += delta > 24 ? 1 : 0;
					pixels++;
				}
			}
			return new Region(pixels, changed, maxDelta);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Spectateur placé dans la tranche {@code level} pour que ses yeux soient en (x, y, z). */
	private static void teleport(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> level, double x, double eyeY, double z,
		float yaw, float pitch) {
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.3f %.3f %.3f %.1f %.1f", level.identifier(), x, eyeY - EYE, z, yaw,
			pitch));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == level && minecraft.gui.screen() == null, 600);
		// Chunks d'arrivée absents : biome des plaines et ciel bleu en fondu ; on attend le retour au ciel noir.
		context.waitTicks(40);
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
