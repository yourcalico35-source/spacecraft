package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.Asteroid;
import com.spacecraft.space.AsteroidChunkGenerator;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.ChunkPacking;
import com.spacecraft.space.sky.GalaxyPalette;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.test.Cockpits;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.InactivityFpsLimit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Micro-saccades (P6C_DESIGN, « Micro-saccades (2026-10-17) ») : rythme des images mesuré par {@link FrameProbe} (temps net de
 * chaque image, harnais exclu ; serveur intégré ; ramasse-miettes) dans les situations du retour de jeu, avec les réglages du
 * joueur (13 chunks de vue, 12 de simulation, sans limite d'images ni synchronisation verticale).
 *
 * <ul>
 *   <li><b>Entrée dans l'espace par la Terre</b> : vaisseau piloté qui monte à 75 m/s depuis y = 1 150 dans l'Overworld ; la
 *       fenêtre couvre l'écran de chargement, l'arrivée au-dessus de la Terre et la génération de la Voie lactée (première entrée
 *       du monde).</li>
 *   <li><b>Immobile</b> près de l'astéroïde de départ, regard sur le cœur de la Voie lactée : avec, puis sans elle.</li>
 *   <li><b>Régénération de la Voie lactée</b> sur place (changement de palette) : coût des fils de génération et de l'envoi au
 *       GPU, sans chargement de chunks.</li>
 *   <li><b>Vol</b> d'un vaisseau piloté à la vitesse relevée dans le journal du joueur (65 m/s en x, 75 m/s en y, ≈ 99 m/s), à
 *       travers des chunks neufs, sur un trajet dégagé qui longe le plus d'astéroïdes possible ; fenêtre « vol » puis fenêtre
 *       « passage » (frontière de tranche franchie au milieu).</li>
 *   <li><b>Campagne complète</b> ({@code -Dspacecraft.stutterFull=true}, mesures des docs) : fenêtres plus longues ; charge de type
 *       Distant Horizons (8 fils qui génèrent des colonnes neuves, immobile) ; le même vol dans des mondes neufs sans astéroïdes, à
 *       l'ancienne densité, et sans la Voie lactée ; l'entrée par la Terre sans la Voie lactée ; témoin de la hauteur des colonnes
 *       (joueur téléporté à 65 m/s dans l'espace puis dans l'Overworld plat).</li>
 * </ul>
 * Avant/après des deux allègements du 2026-12-25 : {@code -Dspacecraft.vanillaSectionReposition=true} (recentrage vanilla des sections)
 * et {@code -Dspacecraft.stutterGalaxyCache=true} (Voie lactée gardée dans {@code build/stutter/galaxy_cache}, d'un lancement à
 * l'autre ; sans elle, elle est calculée à chaque entrée).
 * Bilans dans le journal ({@code [StutterTest]}), CSV par image, ticks du serveur et pauses dans {@code build/stutter/}.
 * Non-régression (hors campagne avec le chemin vanilla de M15) : {@link #checkNonRegression}. Avec le tas du joueur :
 * {@code -PclientJvmArgs=-Xmx20000m,-Xms256m} ; campagne : {@code ...,-Dspacecraft.stutterFull=true}.
 */
public class StutterClientGameTest implements FabricClientGameTest {
	private static final boolean FULL = Boolean.getBoolean("spacecraft.stutterFull");
	/**
	 * Mise au point : parties à jouer ({@code -Dspacecraft.stutterOnly=entry:still:regen:dh:flight:compare:control}, ou séparées par
	 * des virgules, mais {@code -PclientJvmArgs} coupe à chaque virgule ; {@code dh},
	 * {@code compare} (vols sans astéroïdes, à l'ancienne densité, sans Voie lactée) et {@code control} en campagne complète
	 * seulement) ; toutes par défaut.
	 */
	private static final String ONLY = System.getProperty("spacecraft.stutterOnly", "");
	/** Mise au point : histogrammes des objets vivants avant et après le vol ({@code -Dspacecraft.stutterHisto=true}). */
	private static final boolean HISTOGRAMS = Boolean.getBoolean("spacecraft.stutterHisto");
	/** Mise au point : Voie lactée gardée sur le disque d'un lancement à l'autre ({@code -Dspacecraft.stutterGalaxyCache=true}). */
	private static final boolean GALAXY_CACHE = Boolean.getBoolean("spacecraft.stutterGalaxyCache");
	private static final double EYE = 1.62;
	private static final int VIEW_DISTANCE = 13;
	private static final int SIMULATION_DISTANCE = 12;
	/** Vitesse du vol du joueur (journal du 2026-10-16 : 3 504 blocs en x et une tranche de 4 064 en y toutes les 53,5 s). */
	private static final double FLIGHT_VX = 65.0;
	private static final double FLIGHT_VY = 75.0;
	/** Fenêtres du vol (s) : vol en régime établi, puis passage de tranche au milieu de la seconde fenêtre. */
	private static final int FLIGHT_SECONDS = FULL ? 30 : 12;
	private static final int CROSSING_SECONDS = FULL ? 10 : 8;
	private static final int STILL_SECONDS = FULL ? 30 : 10;
	private static final int ENTRY_SECONDS = FULL ? 15 : 12;
	/** Départ des trajets candidats : loin de la Terre (x de −3 072 à −1 024) et du départ (512 blocs autour de l'origine). */
	private static final int PATH_START_X = 1500;
	private static final int PATH_CANDIDATES = 48;
	private static final int PATH_SPACING_Z = 700;
	/** Marge (blocs) entre la boîte du vaisseau et la boîte englobante de tout astéroïde, tout au long du trajet. */
	private static final int PATH_MARGIN = 16;
	private static final BlockPos COCKPIT = new BlockPos(2, 1, 2);
	private static final double VIEW_X = 0.5;
	private static final double VIEW_Y = AsteroidField.START_CENTER_Y + 40.0;
	private static final double VIEW_Z = 0.5;
	private static final int GENERATION_TIMEOUT = 2400;
	/** Non-régression : Mo alloués par le serveur et les fils de fond par colonne générée pendant le vol. */
	private static final double MAX_BACKGROUND_MB_PER_COLUMN = 7.0;
	/** Non-régression : image la plus longue hors pauses du ramasse-miettes, immobile et pendant la régénération du ciel (ms). */
	private static final double MAX_FRAME_WITHOUT_GC_MS = 100.0;
	/** Non-régression : travail de la Voie lactée sur le thread de rendu en une image (ms). */
	private static final double MAX_GALAXY_FRAME_MS = 30.0;
	/** Fils de génération de Distant Horizons dans la configuration du joueur ({@code numberOfThreads}). */
	private static final int DH_THREADS = 8;
	/** Charge de type DH : durée sans frein (débit), puis débit visé pendant la mesure (colonnes par seconde, tous fils). */
	private static final int DH_BURST_SECONDS = 5;
	private static final int DH_PACED_COLUMNS_PER_SECOND = 1000;

	/** Trajet choisi dans le premier monde (même graine « 1 » ensuite) : départ et astéroïdes en vue. */
	private record Flight(int slice, double x, double y, double z, int asteroids, int large) {
	}

	private static Flight path;
	private static boolean levelHooked;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		FrameProbe.install();
		if (!levelHooked) {
			levelHooked = true;
			ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> FrameProbe.mark("changement de niveau"));
		}
		int[] savedInts = context.computeOnClient(minecraft -> new int[] {minecraft.options.renderDistance().get(),
			minecraft.options.simulationDistance().get(), minecraft.options.framerateLimit().get()});
		boolean savedVsync = context.computeOnClient(minecraft -> minecraft.options.enableVsync().get());
		InactivityFpsLimit savedInactivity = context.computeOnClient(minecraft -> minecraft.options.inactivityFpsLimit().get());
		context.runOnClient(minecraft -> {
			minecraft.options.renderDistance().set(VIEW_DISTANCE);
			minecraft.options.simulationDistance().set(SIMULATION_DISTANCE);
			minecraft.options.framerateLimit().set(260);
			minecraft.options.enableVsync().set(false);
			// Sans entrée, le jeu se limite à 30 images/s au bout d'une minute (« afk ») : pas pendant les mesures.
			minecraft.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		Path savedCache = context.computeOnClient(minecraft -> GalaxySky.cacheFolder());
		if (GALAXY_CACHE) {
			context.runOnClient(minecraft -> GalaxySky.keepIn(outputFolder().resolve("galaxy_cache")));
		}
		List<FrameProbe.Report> reports = new ArrayList<>();
		try {
			run(context, reports);
			if (ChunkPacking.ENABLED) {
				checkNonRegression(reports);
			}
		} finally {
			FrameProbe.densityFactor = 1.0;
			context.runOnClient(minecraft -> {
				GalaxySky.enabled = true;
				GalaxySky.select(GalaxySky.DEFAULT_PALETTE);
				GalaxySky.keepIn(savedCache);
				minecraft.options.renderDistance().set(savedInts[0]);
				minecraft.options.simulationDistance().set(savedInts[1]);
				minecraft.options.framerateLimit().set(savedInts[2]);
				minecraft.options.enableVsync().set(savedVsync);
				minecraft.options.inactivityFpsLimit().set(savedInactivity);
			});
			writeSummary(reports);
		}
	}

	private static void run(ClientGameTestContext context, List<FrameProbe.Report> reports) {
		// Monde A : densité du jeu, Voie lactée active.
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			setUp(context, server);
			if (only("entry")) {
				reports.add(earthEntry(context, server));
			} else {
				enterSpace(context, server);
			}
			if (only("still")) {
				reports.addAll(stationary(context, server));
			}
			if (only("regen")) {
				reports.addAll(regeneration(context));
			}
			if (FULL && only("dh")) {
				reports.add(distantGenerationLoad(context, server));
			}
			if (only("flight")) {
				choosePath(context, server);
				reports.addAll(flight(context, server, "vol, densité du jeu"));
			}
		}
		if (!FULL) {
			return;
		}
		if (only("compare")) {
			// Mondes B, C, D : même graine, même trajet, chunks neufs.
			FrameProbe.densityFactor = 0.0;
			reports.addAll(freshWorldFlight(context, "vol, sans astéroïdes"));
			FrameProbe.densityFactor = FrameProbe.OLD_DENSITY_FACTOR;
			reports.addAll(freshWorldFlight(context, "vol, ancienne densité"));
			FrameProbe.densityFactor = 1.0;
			context.runOnClient(minecraft -> GalaxySky.enabled = false);
			reports.addAll(freshWorldFlight(context, "vol, densité du jeu, sans Voie lactée"));
			context.runOnClient(minecraft -> GalaxySky.enabled = true);
		}
		if (only("compare")) {
			// Monde E : même entrée par la Terre, Voie lactée désactivée (part de sa génération dans les à-coups de l'entrée).
			context.runOnClient(minecraft -> GalaxySky.enabled = false);
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				TestServerContext server = world.getServer();
				setUp(context, server);
				reports.add(earthEntry(context, server, "entrée par la Terre, sans Voie lactée"));
			}
			context.runOnClient(minecraft -> GalaxySky.enabled = true);
		}
		if (only("control")) {
			// Monde F : témoin de la hauteur des colonnes, joueur téléporté à 65 m/s dans l'espace (248 sections) puis dans l'Overworld plat (24).
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				TestServerContext server = world.getServer();
				setUp(context, server);
				enterSpace(context, server);
				reports.add(teleportRun(context, server, SpaceSliceLevels.key(0), -40_000.5, 0.0, -40_000.5,
					"téléporté à 65 m/s, espace (248 sections)"));
				reports.add(teleportRun(context, server, Level.OVERWORLD, -40_000.5, 100.0, 40_000.5,
					"téléporté à 65 m/s, Overworld plat (24 sections)"));
			}
		}
	}

	private static void setUp(ClientGameTestContext context, TestServerContext server) {
		context.waitFor(minecraft -> ClientEarth.hasMap(), 2400);
		server.runCommand("gamemode creative @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		context.waitTicks(20);
	}

	private static List<FrameProbe.Report> freshWorldFlight(ClientGameTestContext context, String name) {
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			setUp(context, server);
			enterSpace(context, server);
			return flight(context, server, name);
		}
	}

	private static boolean only(String part) {
		return ONLY.isBlank() || List.of(ONLY.split("[,:]")).contains(part);
	}

	/** Entrée directe dans l'espace (commande), sur l'astéroïde de départ ; attend la Voie lactée. */
	private static void enterSpace(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(0) && minecraft.gui.screen() == null,
			600);
		awaitGalaxy(context);
	}

	// --- Entrée dans l'espace par la Terre -------------------------------------------------------------------------------

	/**
	 * Vaisseau piloté immobile à y = 1 150 dans l'Overworld, puis lancé à 75 m/s vers le haut : il franchit le seuil (1 200) et
	 * arrive au-dessus de la Terre ; la Voie lactée se génère (première entrée du monde). Fenêtre de {@value #ENTRY_SECONDS} s.
	 */
	private static FrameProbe.Report earthEntry(ClientGameTestContext context, TestServerContext server) {
		return earthEntry(context, server, "entrée par la Terre");
	}

	private static FrameProbe.Report earthEntry(ClientGameTestContext context, TestServerContext server, String name) {
		server.runCommand("tp @a 0.5 1153 0.5 90 0");
		UUID ship = spawnShip(server, Level.OVERWORLD, 0.5, 1150.5, 0.5);
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		context.waitTicks(40);
		context.runOnClient(minecraft -> FrameProbe.arm());
		setVelocity(server, ship, 0.0, FLIGHT_VY, 0.0);
		context.waitTicks(ENTRY_SECONDS * 20);
		FrameProbe.Report report = context.computeOnClient(minecraft -> FrameProbe.disarm(name)).log();
		boolean inSpace = context.computeOnClient(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceSliceLevels.key(0));
		check(inSpace, "entrée par la Terre : le joueur n'est pas arrivé dans la tranche 0");
		removeShip(context, server, ship);
		awaitGalaxy(context);
		return report;
	}

	// --- Immobile ------------------------------------------------------------------------------------------------------

	/** Spectateur au-dessus de l'astéroïde de départ, regard sur le cœur : Voie lactée active, puis désactivée. */
	private static List<FrameProbe.Report> stationary(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode spectator @a");
		teleport(context, server, SpaceSliceLevels.key(0), VIEW_X, VIEW_Y, VIEW_Z, 110.0F, -35.0F);
		settle(context);
		List<FrameProbe.Report> reports = new ArrayList<>();
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(STILL_SECONDS * 20);
		reports.add(context.computeOnClient(minecraft -> FrameProbe.disarm("immobile, Voie lactée active")).log());
		context.runOnClient(minecraft -> GalaxySky.enabled = false);
		context.waitTicks(5);
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(STILL_SECONDS * 20);
		reports.add(context.computeOnClient(minecraft -> FrameProbe.disarm("immobile, Voie lactée désactivée")).log());
		context.runOnClient(minecraft -> GalaxySky.enabled = true);
		context.waitTicks(5);
		return reports;
	}

	// --- Régénération de la Voie lactée ----------------------------------------------------------------------------------

	/**
	 * Sur place, chunks chargés : changement de palette (tout est libéré puis régénéré) ; la fenêtre va du lancement à deux
	 * secondes après la fin de l'envoi au GPU. Deux fois (autre palette, puis retour à la palette par défaut).
	 */
	private static List<FrameProbe.Report> regeneration(ClientGameTestContext context) {
		List<FrameProbe.Report> reports = new ArrayList<>();
		for (GalaxyPalette palette : new GalaxyPalette[] {GalaxyPalette.NEBULEUSE, GalaxySky.DEFAULT_PALETTE}) {
			context.runOnClient(minecraft -> {
				FrameProbe.arm();
				GalaxySky.select(palette);
			});
			context.waitFor(minecraft -> GalaxySky.skyReady(), GENERATION_TIMEOUT);
			context.waitTicks(40);
			GalaxySky.Stats stats = context.computeOnClient(minecraft -> GalaxySky.stats());
			FrameProbe.Report report = context.computeOnClient(minecraft -> FrameProbe.disarm("régénération de la Voie lactée (" + palette.id() + ")"))
				.log();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[StutterTest]   Voie lactée : étoiles %.0f ms, fond %.0f ms (fils de fond), envoi au GPU"
				+ " %.1f ms en tout", stats.starsMillis(), stats.skyMillis(), stats.uploadMillis()));
			reports.add(report);
		}
		return reports;
	}

	// --- Charge de type Distant Horizons ---------------------------------------------------------------------------------

	/**
	 * Estimation de la génération à distance de Distant Horizons (absent du harnais) : immobile, chunks chargés, 8 fils (réglage
	 * du joueur) génèrent des colonnes neuves de la tranche +1, loin du joueur, par les mêmes appels au générateur que DH en mode
	 * {@code FEATURES} ({@code createBiomes} puis {@code fillFromNoise}, qui passent par l'exécuteur de fond comme la génération du
	 * serveur) ; ni éclairage ni LOD (le travail propre de DH en plus). D'abord {@value #DH_BURST_SECONDS} s sans frein, hors mesure
	 * (débit et coût d'une colonne), puis la mesure à {@value #DH_PACED_COLUMNS_PER_SECOND} colonnes par seconde : effet sur les
	 * images et les pauses à travail égal, Mo alloués par colonne.
	 */
	private static FrameProbe.Report distantGenerationLoad(ClientGameTestContext context, TestServerContext server) {
		AtomicBoolean stop = new AtomicBoolean();
		AtomicLong columns = new AtomicLong();
		// Intervalle entre deux colonnes d'un fil : 0 sans frein, puis le débit visé réparti sur les fils.
		AtomicLong pace = new AtomicLong();
		List<Thread> threads = server.computeOnServer(minecraftServer -> {
			ServerLevel level = SpaceSliceLevels.level(minecraftServer, 1);
			AsteroidChunkGenerator generator = (AsteroidChunkGenerator) level.getChunkSource().getGenerator();
			RandomState randomState = level.getChunkSource().randomState();
			List<Thread> started = new ArrayList<>();
			for (int t = 0; t < DH_THREADS; t++) {
				int lane = t;
				Thread thread = new Thread(() -> {
					long next = System.nanoTime();
					// Colonnes jamais chargées par le serveur : x de 25 000 à 25 800 chunks, une rangée par fil.
					for (int i = 0; !stop.get(); i++) {
						ChunkPos pos = new ChunkPos(400_000 / 16 + (i % 800), 1_000 + lane * 500 + i / 800);
						ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level, level.palettedContainerFactory(), null);
						generator.createBiomes(randomState, Blender.empty(), level.structureManager(), chunk).join();
						generator.fillFromNoise(Blender.empty(), randomState, level.structureManager(), chunk).join();
						columns.incrementAndGet();
						long interval = pace.get();
						if (interval > 0L) {
							next += interval;
							long wait = next - System.nanoTime();
							if (wait > 0L) {
								LockSupport.parkNanos(wait);
							} else if (wait < -1_000_000_000L) {
								next = System.nanoTime();
							}
						} else {
							next = System.nanoTime();
						}
					}
				}, "SpaceCraft DH-like " + t);
				thread.setDaemon(true);
				started.add(thread);
			}
			return started;
		});
		long burstStart = System.nanoTime();
		threads.forEach(Thread::start);
		context.waitTicks(DH_BURST_SECONDS * 20);
		double burstSeconds = (System.nanoTime() - burstStart) / 1.0e9;
		long burstColumns = columns.get();
		pace.set(1_000_000_000L * DH_THREADS / DH_PACED_COLUMNS_PER_SECOND);
		context.waitTicks(20);
		long pacedStart = columns.get();
		long start = System.nanoTime();
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(STILL_SECONDS * 20);
		FrameProbe.Report report = context.computeOnClient(minecraft -> FrameProbe.disarm(String.format(Locale.ROOT,
			"charge de type Distant Horizons (8 fils, %d colonnes/s)", DH_PACED_COLUMNS_PER_SECOND))).log();
		long paced = columns.get() - pacedStart;
		double seconds = (System.nanoTime() - start) / 1.0e9;
		stop.set(true);
		for (Thread thread : threads) {
			try {
				thread.join(10_000L);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[StutterTest]   charge de type DH : sans frein %.0f colonnes par seconde (%.3f ms de"
			+ " génération par colonne et par fil) ; mesure : %d colonnes en %.1f s (%.0f par seconde), %.2f Mo alloués par colonne (serveur et"
			+ " fils de fond)", burstColumns / burstSeconds, DH_THREADS * burstSeconds * 1000.0 / Math.max(1L, burstColumns), paced, seconds,
			paced / seconds, report.backgroundAllocatedMb / Math.max(1L, paced)));
		return report;
	}

	// --- Témoin : joueur téléporté ---------------------------------------------------------------------------------------

	/**
	 * Joueur en créatif, en vol libre, déplacé de 3,25 blocs en x à chaque tick (65 m/s, la vitesse horizontale du vol) pendant
	 * {@value #FLIGHT_SECONDS} s à travers des chunks neufs de {@code level} : même rythme de chargement de colonnes que le vol, sans
	 * vaisseau ; seule la hauteur des colonnes change entre l'espace et l'Overworld. (En spectateur, aucun chunk d'astéroïdes n'était
	 * rempli pendant la mesure : créatif.)
	 */
	private static FrameProbe.Report teleportRun(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> level, double x,
		double eyeY, double z, String name) {
		server.runCommand("gamemode creative @a");
		teleport(context, server, level, x, eyeY, z, -90.0F, 0.0F);
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			player.getAbilities().flying = true;
			player.onUpdateAbilities();
		});
		settle(context);
		context.runOnClient(minecraft -> FrameProbe.arm());
		for (int tick = 0; tick < FLIGHT_SECONDS * 20; tick++) {
			server.runCommand("execute as @a at @s run tp @s ~3.25 ~ ~");
			context.waitTick();
		}
		return context.computeOnClient(minecraft -> FrameProbe.disarm(name)).log();
	}

	// --- Vol -----------------------------------------------------------------------------------------------------------

	/**
	 * Choisit, parmi {@value #PATH_CANDIDATES} départs alignés en z, le trajet dégagé (aucune boîte d'astéroïde à moins de
	 * {@value #PATH_MARGIN} blocs du vaisseau, dans les deux tranches traversées) qui a le plus d'astéroïdes dans la bande de
	 * 13 chunks de part et d'autre (toute la hauteur : les chunks sont générés et envoyés en colonnes entières).
	 */
	private static void choosePath(ClientGameTestContext context, TestServerContext server) {
		double seconds = FLIGHT_SECONDS + CROSSING_SECONDS + 4.0;
		// Passage de tranche au milieu de la fenêtre « passage » : départ à 2 s du vol + FLIGHT + CROSSING/2 avant le seuil.
		double startY = SpaceSlices.HALF_PITCH - FLIGHT_VY * (2.0 + FLIGHT_SECONDS + CROSSING_SECONDS / 2.0);
		path = server.computeOnServer(minecraftServer -> {
			Flight best = null;
			for (int k = 0; k < PATH_CANDIDATES; k++) {
				double z = 0.5 + k * PATH_SPACING_Z;
				Flight candidate = evaluate(minecraftServer, 0, PATH_START_X + 0.5, startY, z, seconds);
				if (candidate != null && (best == null || candidate.asteroids() > best.asteroids())) {
					best = candidate;
				}
			}
			return best;
		});
		check(path != null, "aucun trajet dégagé parmi " + PATH_CANDIDATES + " départs");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[StutterTest] trajet : tranche %d, départ (%.0f, %.0f, %.0f), %d astéroïdes dans la bande"
			+ " de 13 chunks (dont %d de rayon ≥ 20)", path.slice(), path.x(), path.y(), path.z(), path.asteroids(), path.large()));
	}

	/** Trajet depuis (x, y, z) dans la tranche {@code slice} pendant {@code seconds} : null s'il touche un astéroïde. */
	private static Flight evaluate(MinecraftServer server, int slice, double x, double y, double z, double seconds) {
		int asteroids = 0;
		int large = 0;
		int currentSlice = slice;
		double localY = y;
		double segmentStartX = x;
		double step = 0.25;
		for (double t = 0.0; t < seconds; t += step) {
			double x0 = x + FLIGHT_VX * t;
			double x1 = x0 + FLIGHT_VX * step;
			double y0 = localY + FLIGHT_VY * t;
			double y1 = y0 + FLIGHT_VY * step;
			if (y1 >= SpaceSlices.HALF_PITCH) {
				// Bande des astéroïdes de la tranche finie, puis passage : y local rebasé d'un pas.
				int[] counts = countInBand(server, currentSlice, segmentStartX, x1, z);
				asteroids += counts[0];
				large += counts[1];
				segmentStartX = x1;
				currentSlice++;
				localY -= SpaceSlices.PITCH;
				continue;
			}
			AsteroidField field = field(server, currentSlice);
			if (field == null) {
				return null;
			}
			List<Asteroid> hit = field.intersecting((int) Math.floor(x0) - PATH_MARGIN, (int) Math.floor(y0) - PATH_MARGIN, (int) Math.floor(z) - PATH_MARGIN,
				(int) Math.ceil(x1) + PATH_MARGIN, (int) Math.ceil(y1) + PATH_MARGIN, (int) Math.ceil(z) + PATH_MARGIN);
			if (!hit.isEmpty()) {
				return null;
			}
		}
		int[] counts = countInBand(server, currentSlice, segmentStartX, x + FLIGHT_VX * seconds, z);
		return new Flight(slice, x, y, z, asteroids + counts[0], large + counts[1]);
	}

	/** Astéroïdes (et ceux de rayon ≥ 20) dans la bande de 13 chunks autour du segment [x0 ; x1] en z, toute la hauteur. */
	private static int[] countInBand(MinecraftServer server, int slice, double x0, double x1, double z) {
		AsteroidField field = field(server, slice);
		if (field == null) {
			return new int[2];
		}
		int reach = VIEW_DISTANCE * 16;
		List<Asteroid> found = field.intersecting((int) Math.floor(x0) - reach, field.minY(), (int) Math.floor(z) - reach, (int) Math.ceil(x1) + reach,
			field.maxY(), (int) Math.ceil(z) + reach);
		int large = 0;
		for (Asteroid asteroid : found) {
			if (asteroid.radius() >= 20.0) {
				large++;
			}
		}
		return new int[] {found.size(), large};
	}

	private static AsteroidField field(MinecraftServer server, int slice) {
		ServerLevel level = SpaceSliceLevels.level(server, slice);
		if (level == null || !(level.getChunkSource().getGenerator() instanceof AsteroidChunkGenerator generator)) {
			return null;
		}
		return generator.field(level.getChunkSource().randomState());
	}

	/**
	 * Vol sur le trajet choisi : joueur au départ (chunks du départ chargés), vaisseau piloté lancé à (65, 75, 0) m/s ; fenêtre
	 * « vol » ({@value #FLIGHT_SECONDS} s) puis fenêtre « passage » ({@value #CROSSING_SECONDS} s, frontière au milieu).
	 */
	private static List<FrameProbe.Report> flight(ClientGameTestContext context, TestServerContext server, String name) {
		Flight flight = path;
		ResourceKey<Level> start = SpaceSliceLevels.key(flight.slice());
		ResourceKey<Level> next = SpaceSliceLevels.key(flight.slice() + 1);
		server.runCommand("gamemode creative @a");
		teleport(context, server, start, flight.x(), flight.y() + 3.0, flight.z(), 90.0F, 0.0F);
		UUID ship = spawnShip(server, start, flight.x(), flight.y(), flight.z());
		context.waitFor(minecraft -> PilotView.isPiloting(), 200);
		settle(context);
		if (HISTOGRAMS) {
			SpaceCraft.LOGGER.info("[StutterTest] objets vivants avant le vol :\n{}", FrameProbe.histogram(40));
		}
		setVelocity(server, ship, FLIGHT_VX, FLIGHT_VY, 0.0);
		context.waitTicks(40);
		List<FrameProbe.Report> reports = new ArrayList<>();
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(FLIGHT_SECONDS * 20);
		reports.add(context.computeOnClient(minecraft -> FrameProbe.disarm(name)).log());
		if (HISTOGRAMS) {
			SpaceCraft.LOGGER.info("[StutterTest] objets vivants pendant le vol :\n{}", FrameProbe.histogram(40));
		}
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(CROSSING_SECONDS * 20);
		FrameProbe.Report crossing = context.computeOnClient(minecraft -> FrameProbe.disarm(name + ", passage de tranche")).log();
		reports.add(crossing);
		boolean crossed = context.computeOnClient(minecraft -> minecraft.level != null && minecraft.level.dimension() == next);
		boolean piloting = context.computeOnClient(minecraft -> PilotView.isPiloting());
		check(crossed && piloting, name + " : passage de tranche manqué (niveau " + context.computeOnClient(minecraft -> String.valueOf(
			minecraft.level == null ? null : minecraft.level.dimension().identifier())) + ", pilote " + piloting + ")");
		removeShip(context, server, ship);
		return reports;
	}

	// --- Outils --------------------------------------------------------------------------------------------------------

	/** Vaisseau 5 × 5 d'armure légère et un poste de pilotage tourné vers l'est (+x), le joueur réel assis, amortisseurs coupés. */
	private static UUID spawnShip(TestServerContext server, ResourceKey<Level> dimension, double x, double y, double z) {
		return server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.getLevel(dimension);
			ShipBlockStorage storage = new ShipBlockStorage();
			for (int bx = 0; bx < 5; bx++) {
				for (int bz = 0; bz < 5; bz++) {
					storage.setBlockState(new BlockPos(bx, 0, bz), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
			Cockpits.put(storage, COCKPIT, Direction.EAST);
			ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(x - 2.0, y - 1.0, z - 2.0));
			level.addFreshEntity(ship);
			ship.setPose(new Vector3d(x, y, z), new Quaterniond());
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			ship.trySeat(player, COCKPIT);
			ship.control().setDampeners(false);
			return ship.getUUID();
		});
	}

	private static void setVelocity(TestServerContext server, UUID uuid, double vx, double vy, double vz) {
		server.runOnServer(minecraftServer -> {
			ShipEntity ship = findShip(minecraftServer, uuid);
			if (ship != null) {
				ship.setVelocity(new Vector3d(vx, vy, vz));
			}
		});
	}

	private static void removeShip(ClientGameTestContext context, TestServerContext server, UUID uuid) {
		server.runOnServer(minecraftServer -> {
			ShipEntity ship = findShip(minecraftServer, uuid);
			minecraftServer.getPlayerList().getPlayers().getFirst().stopRiding();
			if (ship != null) {
				ship.setVelocity(new Vector3d());
				ship.discard();
			}
		});
		context.waitTicks(5);
	}

	private static ShipEntity findShip(MinecraftServer server, UUID uuid) {
		for (ServerLevel level : server.getAllLevels()) {
			if (level.getEntity(uuid) instanceof ShipEntity ship) {
				return ship;
			}
		}
		return null;
	}

	/** Spectateur placé dans {@code level} pour que ses yeux soient en (x, y, z). */
	private static void teleport(ClientGameTestContext context, TestServerContext server, ResourceKey<Level> level, double x, double eyeY, double z,
		float yaw, float pitch) {
		server.runCommand(String.format(Locale.ROOT, "execute in %s run tp @a %.3f %.3f %.3f %.1f %.1f", level.identifier(), x, eyeY - EYE, z, yaw,
			pitch));
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == level && minecraft.gui.screen() == null, 600);
	}

	/**
	 * Laisse les chunks autour du joueur arriver et se mailler : attend deux secondes sans paquet de chunk, toutes les sections
	 * dessinées (au plus 60 s).
	 */
	private static void settle(ClientGameTestContext context) {
		long last = FrameProbe.chunkPacketsTotal();
		int quiet = 0;
		for (int i = 0; i < 1200 && quiet < 40; i += 10) {
			context.waitTicks(10);
			long now = FrameProbe.chunkPacketsTotal();
			boolean rendered = context.computeOnClient(minecraft -> minecraft.levelRenderer.hasRenderedAllSections());
			quiet = now == last && rendered ? quiet + 10 : 0;
			last = now;
		}
		context.waitTicks(20);
	}

	private static void awaitGalaxy(ClientGameTestContext context) {
		if (context.computeOnClient(minecraft -> GalaxySky.enabled)) {
			context.waitFor(minecraft -> GalaxySky.skyReady(), GENERATION_TIMEOUT);
		}
		context.waitTicks(20);
	}

	private static Path outputFolder() {
		return FabricLoader.getInstance().getGameDir().toAbsolutePath().getParent().getParent().resolve("stutter");
	}

	/** Bilan de toutes les mesures, une ligne par fenêtre, dans le journal et dans {@code build/stutter/bilan.txt}. */
	private static void writeSummary(List<FrameProbe.Report> reports) {
		StringBuilder text = new StringBuilder();
		text.append(FabricLoader.getInstance().isModLoaded("sodium") ? "Sodium et Iris" : "vanilla").append(FULL ? ", campagne complète\n" : "\n");
		for (FrameProbe.Report report : reports) {
			SpaceCraft.LOGGER.info("[StutterTest] bilan : {}", report.summary());
			text.append(report.summary()).append('\n');
			for (String line : report.worst) {
				text.append("    ").append(line).append('\n');
			}
		}
		try {
			Path dir = outputFolder();
			Files.createDirectories(dir);
			String name = (FabricLoader.getInstance().isModLoaded("sodium") ? "compat_" : "") + "bilan.txt";
			Files.writeString(dir.resolve(name), text.toString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Non-régression, seuils larges et indépendants de la charge de la machine autant que possible :
	 * <ul>
	 *   <li>vol : octets alloués par le serveur intégré et les fils de fond par colonne générée (une quantité, pas une durée) sous
	 *       {@value #MAX_BACKGROUND_MB_PER_COLUMN} Mo (M15 et biomes à valeur unique ; vanilla jetait ≈ 4 Mo par sauvegarde de
	 *       colonne) ;</li>
	 *   <li>immobile et régénération de la Voie lactée : aucune image de plus de {@value #MAX_FRAME_WITHOUT_GC_MS} ms hors pauses du
	 *       ramasse-miettes (travail du thread de rendu, ciel compris), et l'envoi de la Voie lactée au GPU sous
	 *       {@value #MAX_GALAXY_FRAME_MS} ms par image.</li>
	 * </ul>
	 */
	private static void checkNonRegression(List<FrameProbe.Report> reports) {
		for (FrameProbe.Report report : reports) {
			if (report.scenario.equals("vol, densité du jeu") && report.fills >= 100) {
				check(report.backgroundMbPerFill < MAX_BACKGROUND_MB_PER_COLUMN, String.format(Locale.ROOT, "%s : %.2f Mo alloués par colonne"
					+ " générée (au plus %.1f)", report.scenario, report.backgroundMbPerFill, MAX_BACKGROUND_MB_PER_COLUMN));
			}
			if (report.scenario.startsWith("immobile, Voie lactée active") || report.scenario.startsWith("régénération")) {
				check(report.maxWithoutGc < MAX_FRAME_WITHOUT_GC_MS, String.format(Locale.ROOT, "%s : image de %.1f ms hors pauses du"
					+ " ramasse-miettes (au plus %.0f)", report.scenario, report.maxWithoutGc, MAX_FRAME_WITHOUT_GC_MS));
				check(report.galaxyUploadMax < MAX_GALAXY_FRAME_MS, String.format(Locale.ROOT, "%s : Voie lactée %.1f ms sur une image (au plus"
					+ " %.0f)", report.scenario, report.galaxyUploadMax, MAX_GALAXY_FRAME_MS));
			}
		}
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
