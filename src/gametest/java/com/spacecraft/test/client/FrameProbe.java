package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.render.space.SpaceSkyState;
import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GcInfo;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import javax.management.MBeanServer;
import javax.management.NotificationEmitter;
import javax.management.ObjectName;
import javax.management.openmbean.CompositeData;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

/**
 * Sonde du rythme des images (P6C_DESIGN, « Micro-saccades (2026-10-17) ») : durée de chaque image côté client, découpée en
 * segments, temps des ticks du serveur intégré, pauses du ramasse-miettes et remplissages de chunks d'astéroïdes. Les segments
 * sont relevés par les mixins du mod de test ({@code com.spacecraft.test.mixin}, configuration {@code spacecraft-test.mixins.json}).
 *
 * <p><b>Harnais exclu</b> : pendant un test client, le thread de rendu attend à chaque tick le serveur intégré et le fil du test
 * (barrière {@code ThreadingImpl.enterPhase}, phases « test » puis « tick ») ; en jeu, rien de tel. Le temps passé entre
 * l'entrée dans la phase « test » et la sortie de la phase « tick » (attente du serveur, tâches du test exécutées sur le client)
 * est retiré de l'image : <b>temps net</b> = durée de {@code Minecraft#runTick} − harnais. Le temps brut est gardé dans le CSV.
 *
 * <p>Segments (thread de rendu, imbriqués comme dans le jeu) : tick client, lumière ({@code ClientLevel#update} : file des
 * mises à jour de lumière reçues avec les chunks), extraction, rendu ({@code GameRenderer#render}, dont le ciel de l'espace, lui-même
 * dont l'envoi de la Voie lactée au GPU), échange des tampons (fin de {@code Minecraft#renderFrame} ; {@code RenderSystem#flipFrame}
 * avant 26.2), tâches GPU en attente, paquets de chunks (réception et oubli, pris sur le thread de rendu). « Autre » = net −
 * (tick + lumière + extraction + rendu + échange + tâches GPU + paquets de chunks) : tâches du client, son, souris, etc.
 *
 * <p>Ramasse-miettes : notifications de chaque collecteur (début, fin, durée, cause), rapportées aux images par le temps depuis le
 * lancement de la JVM (même horloge que {@code GcInfo}) ; une image « touchée » recoupe une pause à 1 ms près. Les collecteurs
 * « Young » / « Old » de G1 sont des pauses ; « G1 Concurrent GC » rapporte les pauses Remark et Cleanup du cycle concurrent ; de
 * ZGC, seuls les « Pauses » comptent (les « Cycles » sont du travail concurrent).
 *
 * <p>Allocations : octets alloués par tous les fils, et par le serveur intégré et les fils de fond (génération, sauvegarde,
 * régions ; maillage des sections en vanilla), rapportés aux chunks d'astéroïdes remplis (≈ colonnes générées).
 *
 * <p>Tout est préalloué (aucune allocation par image pendant la mesure) ; armée par {@link #arm} et relevée par {@link #disarm}
 * sur le thread de rendu ; les ticks du serveur et les remplissages arrivent d'autres fils.
 */
public final class FrameProbe {
	public static final int TICK = 0;
	public static final int LIGHT = 1;
	public static final int EXTRACT = 2;
	public static final int RENDER = 3;
	public static final int FLIP = 4;
	public static final int PENDING = 5;
	public static final int CHUNKS = 6;
	public static final int SKY = 7;
	public static final int GALAXY_UPLOAD = 8;
	/** Recentrage des sections sur la caméra ({@code RotatingSectionStorage#repositionCenter}, M25), dans l'extraction et le rendu. */
	public static final int REPOSITION = 9;
	private static final int SEGMENTS = 10;
	private static final String[] SEGMENT_NAMES = {"tick", "lumière", "extraction", "rendu", "échange", "tâches GPU", "paquets de chunks", "ciel",
		"envoi Voie lactée", "recentrage des sections"};
	/** Segments disjoints dont la somme est retirée du net pour obtenir « autre » (ciel, envoi et recentrage sont dans les autres). */
	private static final int[] TOP_LEVEL = {TICK, LIGHT, EXTRACT, RENDER, FLIP, PENDING, CHUNKS};
	private static final int CAPACITY = 1 << 18;
	private static final int SERVER_CAPACITY = 1 << 14;
	private static final int FLAG_SPACE = 1;
	private static final int FLAG_GALAXY_PENDING = 2;
	private static final int FLAG_LOADING_SCREEN = 4;

	/**
	 * Facteur de densité des astéroïdes pour les chunks générés ensuite (mixin {@code AsteroidDensityMixin} sur
	 * {@code AsteroidField#meanGroups}) : 1 en jeu ; 0 aucun groupe ; {@value #OLD_DENSITY_FACTOR} l'ancienne densité moyenne.
	 */
	public static volatile double densityFactor = 1.0;
	/** Ancienne densité moyenne (μ 0,045 au lieu de 0,174, avant le 2026-10-15), à modulation égale. */
	public static final double OLD_DENSITY_FACTOR = 0.045 / 0.174;

	// --- Thread de rendu --------------------------------------------------------------------------------------------------

	private static volatile boolean armed;
	private static volatile Thread renderThread;
	private static long nanoBase;
	private static double uptimeBase;
	private static long frameStart;
	private static long harnessStart;
	private static long harnessInFrame;
	private static final long[] SEGMENT_IN_FRAME = new long[SEGMENTS];
	private static int chunkPacketsInFrame;
	/** Recentrages des sections (la caméra a changé de section) : nombre, durée totale et la plus longue (ns). */
	private static int repositions;
	private static long repositionNanos;
	private static long repositionMax;
	/** Paquets de chunks traités depuis le lancement, sonde armée ou non (attente du calme avant une mesure). */
	private static volatile long chunkPacketsTotal;
	private static int frames;
	private static final long[] START = new long[CAPACITY];
	private static final int[] WALL = new int[CAPACITY];
	private static final int[] NET = new int[CAPACITY];
	private static final int[][] SEGMENT = new int[SEGMENTS][CAPACITY];
	private static final short[] CHUNK_PACKETS = new short[CAPACITY];
	private static final byte[] FLAGS = new byte[CAPACITY];
	/** Marques posées par le test (passage de tranche, début d'une phase), en nanosecondes de {@code System.nanoTime}. */
	private static final List<Mark> MARKS = new ArrayList<>();

	// --- Serveur intégré ------------------------------------------------------------------------------------------------

	private static boolean serverHooked;
	private static long serverTickStart;
	private static int serverTicks;
	private static final long[] SERVER_START = new long[SERVER_CAPACITY];
	private static final int[] SERVER_TICK = new int[SERVER_CAPACITY];
	private static final LongAdder FILLS = new LongAdder();
	private static final LongAdder FILL_NANOS = new LongAdder();
	private static final AtomicLong FILL_MAX = new AtomicLong();
	private static final LongAdder FILLS_NON_EMPTY = new LongAdder();
	private static final LongAdder FILL_SECTIONS = new LongAdder();

	// --- Ramasse-miettes ------------------------------------------------------------------------------------------------

	private static boolean gcHooked;
	private static final List<GcPause> GC_PAUSES = new ArrayList<>();
	private static final Map<String, long[]> GC_BEFORE = new LinkedHashMap<>();

	// --- Allocations ----------------------------------------------------------------------------------------------------

	private static final com.sun.management.ThreadMXBean THREADS = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
	private static final Map<Long, Long> ALLOCATED_BEFORE = new HashMap<>();
	private static long totalAllocatedBefore;

	private FrameProbe() {
	}

	/**
	 * Une pause du ramasse-miettes : collecteur, action, cause, début et fin en millisecondes depuis le lancement de la JVM ; Eden
	 * avant, survivants après, vieille génération avant et après (Mo).
	 */
	public record GcPause(String collector, String action, String cause, long startMillis, long endMillis, long durationMillis, double edenBefore,
		double survivorAfter, double oldBefore, double oldAfter) {
	}

	private record Mark(long nanos, String label) {
	}

	// --- Relevés (mixins) -----------------------------------------------------------------------------------------------

	/** {@code Minecraft#runTick}, début. */
	public static void frameBegin() {
		if (renderThread == null) {
			renderThread = Thread.currentThread();
		}
		if (!armed) {
			return;
		}
		frameStart = System.nanoTime();
		harnessInFrame = 0L;
		Arrays.fill(SEGMENT_IN_FRAME, 0L);
		chunkPacketsInFrame = 0;
	}

	/** {@code Minecraft#runTick}, fin. */
	public static void frameEnd() {
		if (!armed || frameStart == 0L || frames >= CAPACITY) {
			return;
		}
		long now = System.nanoTime();
		long wall = now - frameStart;
		int i = frames++;
		START[i] = frameStart;
		WALL[i] = micros(wall);
		NET[i] = micros(Math.max(0L, wall - harnessInFrame));
		for (int s = 0; s < SEGMENTS; s++) {
			SEGMENT[s][i] = micros(SEGMENT_IN_FRAME[s]);
		}
		CHUNK_PACKETS[i] = (short) Math.min(Short.MAX_VALUE, chunkPacketsInFrame);
		int flags = 0;
		if (SpaceSkyState.active()) {
			flags |= FLAG_SPACE;
			if (GalaxySky.enabled && !GalaxySky.skyReady()) {
				flags |= FLAG_GALAXY_PENDING;
			}
		}
		if (Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen) {
			flags |= FLAG_LOADING_SCREEN;
		}
		FLAGS[i] = (byte) flags;
		frameStart = 0L;
	}

	/** Harnais : entrée dans une phase ({@code ThreadingImpl.enterPhase}) ; la phase « test » (3) ouvre l'attente. */
	public static void harnessEnter(int phase) {
		if (armed && phase == 3 && Thread.currentThread() == renderThread) {
			harnessStart = System.nanoTime();
		}
	}

	/** Harnais : sortie d'une phase ; la phase « tick » (0) ferme l'attente ouverte par la phase « test ». */
	public static void harnessExit(int phase) {
		if (armed && phase == 0 && harnessStart != 0L && Thread.currentThread() == renderThread) {
			harnessInFrame += System.nanoTime() - harnessStart;
			harnessStart = 0L;
		}
	}

	/** Un segment du thread de rendu ({@link #TICK}…), durée en nanosecondes. */
	public static void segment(int which, long nanos) {
		if (armed && frameStart != 0L && Thread.currentThread() == renderThread) {
			SEGMENT_IN_FRAME[which] += nanos;
		}
	}

	/** Un paquet de chunk (réception ou oubli) traité sur le thread de rendu. */
	public static void chunkPacket(long nanos) {
		chunkPacketsTotal++;
		if (armed && frameStart != 0L && Thread.currentThread() == renderThread) {
			SEGMENT_IN_FRAME[CHUNKS] += nanos;
			chunkPacketsInFrame++;
		}
	}

	/** Un recentrage d'un stockage de sections, la caméra ayant changé de section (deux par changement en vanilla, un avec Sodium). */
	public static void reposition(long nanos) {
		if (armed && frameStart != 0L && Thread.currentThread() == renderThread) {
			SEGMENT_IN_FRAME[REPOSITION] += nanos;
			repositions++;
			repositionNanos += nanos;
			repositionMax = Math.max(repositionMax, nanos);
		}
	}

	/** Paquets de chunks traités sur le thread de rendu depuis le lancement. */
	public static long chunkPacketsTotal() {
		return chunkPacketsTotal;
	}

	public static boolean onRenderThread() {
		return Thread.currentThread() == renderThread;
	}

	/** Remplissage d'un chunk d'astéroïdes (fil de fond du serveur), durée et chunk rempli. */
	public static void asteroidFill(long nanos, ChunkAccess chunk) {
		if (!armed) {
			return;
		}
		FILLS.increment();
		FILL_NANOS.add(nanos);
		FILL_MAX.accumulateAndGet(nanos, Math::max);
		int sections = 0;
		for (LevelChunkSection section : chunk.getSections()) {
			if (!section.hasOnlyAir()) {
				sections++;
			}
		}
		if (sections > 0) {
			FILLS_NON_EMPTY.increment();
			FILL_SECTIONS.add(sections);
		}
	}

	/** Marque datée (passage de tranche, changement de phase) reportée dans le CSV et le bilan. */
	public static void mark(String label) {
		synchronized (MARKS) {
			MARKS.add(new Mark(System.nanoTime(), label));
		}
	}

	/** Nom de fichier tiré d'un libellé : sans accents, minuscules, tirets bas. */
	static String slug(String label) {
		String plain = java.text.Normalizer.normalize(label, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		return plain.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
	}

	private static int micros(long nanos) {
		return (int) Math.min(Integer.MAX_VALUE, nanos / 1000L);
	}

	// --- Armement -------------------------------------------------------------------------------------------------------

	/** Branche les relevés du serveur et du ramasse-miettes (une fois) ; appelé par le fil du test. */
	public static synchronized void install() {
		if (!serverHooked) {
			serverHooked = true;
			ServerTickEvents.START_SERVER_TICK.register(server -> {
				if (armed) {
					serverTickStart = System.nanoTime();
				}
			});
			ServerTickEvents.END_SERVER_TICK.register(server -> {
				if (armed && serverTickStart != 0L && serverTicks < SERVER_CAPACITY) {
					long now = System.nanoTime();
					SERVER_START[serverTicks] = serverTickStart;
					SERVER_TICK[serverTicks] = micros(now - serverTickStart);
					serverTicks++;
					serverTickStart = 0L;
				}
			});
		}
		if (!gcHooked) {
			gcHooked = true;
			for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
				if (bean instanceof NotificationEmitter emitter) {
					emitter.addNotificationListener((notification, handback) -> {
						if (!armed || !GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())) {
							return;
						}
						GarbageCollectionNotificationInfo info = GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
						if (info.getGcName().contains("Cycles")) {
							// ZGC : « Minor/Major Cycles » mesurent le travail concurrent, pas un arrêt ; seuls les « Pauses » arrêtent le jeu.
							return;
						}
						GcInfo gc = info.getGcInfo();
						synchronized (GC_PAUSES) {
							GC_PAUSES.add(new GcPause(info.getGcName(), info.getGcAction(), info.getGcCause(), gc.getStartTime(), gc.getEndTime(),
								gc.getDuration(), pool(gc.getMemoryUsageBeforeGc(), "Eden"), pool(gc.getMemoryUsageAfterGc(), "Survivor"),
								pool(gc.getMemoryUsageBeforeGc(), "Old"), pool(gc.getMemoryUsageAfterGc(), "Old")));
						}
					}, null, null);
				}
			}
		}
	}

	/** Mémoire utilisée (Mo) du premier pool dont le nom contient {@code part} (« Eden », « Survivor », « Old »). */
	private static double pool(Map<String, MemoryUsage> usage, String part) {
		for (Map.Entry<String, MemoryUsage> entry : usage.entrySet()) {
			if (entry.getKey().contains(part)) {
				return entry.getValue().getUsed() / 1048576.0;
			}
		}
		return 0.0;
	}

	/**
	 * Histogramme des objets vivants (commande de diagnostic {@code GC.class_histogram} : ramasse-miettes complet), les
	 * {@code top} premières classes ; mise au point seulement, jamais pendant une mesure.
	 */
	public static String histogram(int top) {
		try {
			MBeanServer server = ManagementFactory.getPlatformMBeanServer();
			String result = (String) server.invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
				new Object[] {new String[0]}, new String[] {String[].class.getName()});
			String[] lines = result.split("\\R");
			return String.join("\n", Arrays.copyOf(lines, Math.min(lines.length, top + 3)));
		} catch (Exception e) {
			return "histogramme impossible : " + e;
		}
	}

	/** Remet tout à zéro et arme la sonde (thread de rendu). */
	public static void arm() {
		frames = 0;
		frameStart = 0L;
		harnessStart = 0L;
		serverTicks = 0;
		serverTickStart = 0L;
		repositions = 0;
		repositionNanos = 0L;
		repositionMax = 0L;
		FILLS.reset();
		FILL_NANOS.reset();
		FILL_MAX.set(0L);
		FILLS_NON_EMPTY.reset();
		FILL_SECTIONS.reset();
		synchronized (GC_PAUSES) {
			GC_PAUSES.clear();
		}
		synchronized (MARKS) {
			MARKS.clear();
		}
		GC_BEFORE.clear();
		for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
			GC_BEFORE.put(bean.getName(), new long[] {bean.getCollectionCount(), bean.getCollectionTime()});
		}
		ALLOCATED_BEFORE.clear();
		ALLOCATED_BEFORE.putAll(backgroundAllocations());
		totalAllocatedBefore = THREADS.getTotalThreadAllocatedBytes();
		long before = System.nanoTime();
		long uptime = ManagementFactory.getRuntimeMXBean().getUptime();
		long after = System.nanoTime();
		nanoBase = (before + after) / 2;
		uptimeBase = uptime + 0.5;
		armed = true;
	}

	/**
	 * Octets alloués depuis leur création par les fils du serveur intégré et de fond ({@code Server thread}, {@code Worker-Main-*} :
	 * génération, sauvegarde des chunks et, en vanilla, maillage des sections ; {@code IO-Worker-*} : écriture des régions), par
	 * identifiant de fil.
	 */
	private static Map<Long, Long> backgroundAllocations() {
		Map<Long, Long> result = new HashMap<>();
		for (Thread thread : Thread.getAllStackTraces().keySet()) {
			String name = thread.getName();
			if (name.equals("Server thread") || name.startsWith("Worker-Main") || name.startsWith("IO-Worker")) {
				long bytes = THREADS.getThreadAllocatedBytes(thread.threadId());
				if (bytes >= 0) {
					result.put(thread.threadId(), bytes);
				}
			}
		}
		return result;
	}

	/** Désarme la sonde (thread de rendu) et calcule le bilan ; écrit les CSV dans {@code build/stutter/}. */
	public static Report disarm(String scenario) {
		armed = false;
		Report report = new Report(scenario);
		report.compute();
		report.writeCsv();
		return report;
	}

	private static double uptimeMillis(long nanos) {
		return uptimeBase + (nanos - nanoBase) / 1.0e6;
	}

	// --- Bilan ----------------------------------------------------------------------------------------------------------

	/** Bilan d'une mesure : statistiques des images (net), du serveur, du ramasse-miettes, pires images détaillées. */
	public static final class Report {
		public final String scenario;
		public int frames;
		public double seconds;
		public double p50;
		public double p99;
		public double p999;
		public double max;
		public int over33;
		public int over50;
		public double wallMax;
		public int gcPauses;
		public double gcTotalMillis;
		public double gcMaxMillis;
		/** Images de plus de 33 ms qui recoupent une pause du ramasse-miettes. */
		public int over33WithGc;
		/** Images de plus de 33 ms pendant la génération ou l'envoi de la Voie lactée. */
		public int over33GalaxyPending;
		/** Images de plus de 33 ms pendant l'écran de chargement. */
		public int over33Loading;
		/** Image la plus longue hors de l'écran de chargement. */
		public double maxOutsideLoading;
		/** Image la plus longue hors de l'écran de chargement qui ne recoupe aucune pause du ramasse-miettes (travail du jeu seul). */
		public double maxWithoutGc;
		public int serverTicks;
		public double msptAverage;
		public double msptP99;
		public double msptMax;
		public int serverTicksOver50;
		public long fills;
		public long fillsNonEmpty;
		public double fillAverageMillis;
		public double fillMaxMillis;
		public int chunkPackets;
		public double galaxyUploadMax;
		/** Recentrages des sections de rendu : nombre, durée moyenne et la plus longue (ms). */
		public int repositions;
		public double repositionAverageMillis;
		public double repositionMaxMillis;
		/** Mo alloués par tous les fils pendant la mesure. */
		public double allocatedMb;
		/** Mo alloués par le serveur intégré et les fils de fond (génération, sauvegarde, régions ; maillage en vanilla). */
		public double backgroundAllocatedMb;
		/** Mo alloués par le serveur et les fils de fond par chunk d'astéroïdes rempli (≈ par colonne générée), ou NaN. */
		public double backgroundMbPerFill = Double.NaN;
		public final List<String> worst = new ArrayList<>();
		public final Map<String, String> gcByCollector = new LinkedHashMap<>();
		private List<GcPause> pauses = List.of();
		private List<Mark> marks = List.of();
		private int frameCount;

		Report(String scenario) {
			this.scenario = scenario;
		}

		private void compute() {
			frameCount = FrameProbe.frames;
			frames = frameCount;
			synchronized (GC_PAUSES) {
				pauses = List.copyOf(GC_PAUSES);
			}
			synchronized (MARKS) {
				marks = List.copyOf(MARKS);
			}
			if (frameCount == 0) {
				return;
			}
			seconds = (START[frameCount - 1] - START[0]) / 1.0e9 + WALL[frameCount - 1] / 1.0e6;
			int[] sorted = Arrays.copyOf(NET, frameCount);
			Arrays.sort(sorted);
			p50 = sorted[frameCount / 2] / 1000.0;
			p99 = sorted[Math.min(frameCount - 1, (int) Math.ceil(frameCount * 0.99) - 1)] / 1000.0;
			p999 = sorted[Math.min(frameCount - 1, (int) Math.ceil(frameCount * 0.999) - 1)] / 1000.0;
			max = sorted[frameCount - 1] / 1000.0;
			for (int i = 0; i < frameCount; i++) {
				double net = NET[i] / 1000.0;
				wallMax = Math.max(wallMax, WALL[i] / 1000.0);
				chunkPackets += CHUNK_PACKETS[i];
				galaxyUploadMax = Math.max(galaxyUploadMax, SEGMENT[GALAXY_UPLOAD][i] / 1000.0);
				if ((FLAGS[i] & FLAG_LOADING_SCREEN) == 0) {
					maxOutsideLoading = Math.max(maxOutsideLoading, net);
					if (net > maxWithoutGc && gcOverlap(i) == 0.0) {
						maxWithoutGc = net;
					}
				}
				if (net > 33.3) {
					over33++;
					if (gcOverlap(i) > 0.0) {
						over33WithGc++;
					}
					if ((FLAGS[i] & FLAG_GALAXY_PENDING) != 0) {
						over33GalaxyPending++;
					}
					if ((FLAGS[i] & FLAG_LOADING_SCREEN) != 0) {
						over33Loading++;
					}
				}
				if (net > 50.0) {
					over50++;
				}
			}
			for (GcPause pause : pauses) {
				gcPauses++;
				gcTotalMillis += pause.durationMillis();
				gcMaxMillis = Math.max(gcMaxMillis, pause.durationMillis());
			}
			for (GarbageCollectorMXBean bean : ManagementFactory.getGarbageCollectorMXBeans()) {
				long[] before = GC_BEFORE.getOrDefault(bean.getName(), new long[2]);
				long count = bean.getCollectionCount() - before[0];
				long time = bean.getCollectionTime() - before[1];
				long maxPause = pauses.stream().filter(p -> p.collector().equals(bean.getName())).mapToLong(GcPause::durationMillis).max().orElse(0L);
				gcByCollector.put(bean.getName(), String.format(Locale.ROOT, "%d (%d ms, au plus %d ms)", count, time, maxPause));
			}
			// Serveur.
			serverTicks = FrameProbe.serverTicks;
			if (serverTicks > 0) {
				int[] ticks = Arrays.copyOf(SERVER_TICK, serverTicks);
				long total = 0L;
				for (int tick : ticks) {
					total += tick;
					if (tick > 50_000) {
						serverTicksOver50++;
					}
				}
				Arrays.sort(ticks);
				msptAverage = total / 1000.0 / serverTicks;
				msptP99 = ticks[Math.min(serverTicks - 1, (int) Math.ceil(serverTicks * 0.99) - 1)] / 1000.0;
				msptMax = ticks[serverTicks - 1] / 1000.0;
			}
			fills = FILLS.sum();
			fillsNonEmpty = FILLS_NON_EMPTY.sum();
			fillAverageMillis = fills == 0 ? 0.0 : FILL_NANOS.sum() / 1.0e6 / fills;
			fillMaxMillis = FILL_MAX.get() / 1.0e6;
			repositions = FrameProbe.repositions;
			repositionAverageMillis = repositions == 0 ? 0.0 : repositionNanos / 1.0e6 / repositions;
			repositionMaxMillis = repositionMax / 1.0e6;
			allocatedMb = (THREADS.getTotalThreadAllocatedBytes() - totalAllocatedBefore) / 1048576.0;
			long background = 0L;
			for (Map.Entry<Long, Long> entry : backgroundAllocations().entrySet()) {
				background += Math.max(0L, entry.getValue() - ALLOCATED_BEFORE.getOrDefault(entry.getKey(), 0L));
			}
			backgroundAllocatedMb = background / 1048576.0;
			if (fills > 0) {
				backgroundMbPerFill = backgroundAllocatedMb / fills;
			}
			// Pires images, détaillées.
			Integer[] order = new Integer[frameCount];
			for (int i = 0; i < frameCount; i++) {
				order[i] = i;
			}
			Arrays.sort(order, (a, b) -> Integer.compare(NET[b], NET[a]));
			for (int k = 0; k < Math.min(8, frameCount); k++) {
				worst.add(describe(order[k]));
			}
		}

		/** Durée (ms) de recoupement de l'image {@code i} avec les pauses du ramasse-miettes (à 1 ms près). */
		private double gcOverlap(int i) {
			double start = uptimeMillis(START[i]) - 1.0;
			double end = uptimeMillis(START[i]) + WALL[i] / 1000.0 + 1.0;
			double overlap = 0.0;
			for (GcPause pause : pauses) {
				double from = Math.max(start, pause.startMillis());
				double to = Math.min(end, pause.endMillis() + (pause.durationMillis() == 0 ? 1.0 : 0.0));
				if (to > from) {
					overlap += Math.max(pause.durationMillis(), 0.5);
				}
			}
			return overlap;
		}

		private String describe(int i) {
			StringBuilder text = new StringBuilder(String.format(Locale.ROOT, "t=%+.2f s, net %.1f ms (brut %.1f) :", (START[i] - START[0]) / 1.0e9,
				NET[i] / 1000.0, WALL[i] / 1000.0));
			long sum = 0L;
			for (int s = 0; s < SEGMENTS; s++) {
				if (SEGMENT[s][i] >= 100) {
					text.append(String.format(Locale.ROOT, " %s %.1f", SEGMENT_NAMES[s], SEGMENT[s][i] / 1000.0));
				}
			}
			for (int s : TOP_LEVEL) {
				sum += SEGMENT[s][i];
			}
			text.append(String.format(Locale.ROOT, " ; autre %.1f ; %d paquets de chunks", Math.max(0L, NET[i] - sum) / 1000.0, CHUNK_PACKETS[i]));
			double gc = gcOverlap(i);
			if (gc > 0.0) {
				text.append(String.format(Locale.ROOT, " ; pause GC %.0f ms (%s)", gc, gcNames(i)));
			}
			if ((FLAGS[i] & FLAG_GALAXY_PENDING) != 0) {
				text.append(" ; Voie lactée en génération");
			}
			if ((FLAGS[i] & FLAG_LOADING_SCREEN) != 0) {
				text.append(" ; écran de chargement");
			}
			return text.toString();
		}

		private String gcNames(int i) {
			double start = uptimeMillis(START[i]) - 1.0;
			double end = uptimeMillis(START[i]) + WALL[i] / 1000.0 + 1.0;
			List<String> names = new ArrayList<>();
			for (GcPause pause : pauses) {
				if (Math.min(end, pause.endMillis() + 1.0) > Math.max(start, pause.startMillis())) {
					names.add(pause.collector() + " " + pause.durationMillis() + " ms, " + pause.cause());
				}
			}
			return String.join(" ; ", names);
		}

		/** Résumé d'une ligne pour le journal et le tableau des docs. */
		public String summary() {
			return String.format(Locale.ROOT, "%s : %d images en %.1f s (%.0f i/s) ; net p50 %.2f, p99 %.2f, p99,9 %.2f, max %.1f ms (hors écran de"
					+ " chargement %.1f, hors GC %.1f) ; > 33 ms : %d (dont GC %d, Voie lactée en génération %d, écran de chargement %d), > 50 ms : %d ; GC : %d pauses,"
					+ " %.0f ms, au plus %.0f ms %s ; serveur : %d ticks, MSPT moy %.2f, p99 %.2f, max %.1f ms, > 50 ms : %d ; chunks d'astéroïdes remplis"
					+ " %d (non vides %d), moy %.2f ms, max %.1f ms ; %d paquets de chunks ; envoi Voie lactée au plus %.2f ms par image ; %d recentrages"
					+ " des sections, moy %.3f ms, max %.2f ms ; alloué %.0f Mo"
					+ " (%.2f Go/s), dont serveur et fils de fond %.0f Mo (%.2f Mo par chunk rempli)",
				scenario, frames, seconds, frames / Math.max(1.0e-9, seconds), p50, p99, p999, max, maxOutsideLoading, maxWithoutGc, over33, over33WithGc,
				over33GalaxyPending, over33Loading, over50, gcPauses, gcTotalMillis, gcMaxMillis, gcByCollector, serverTicks, msptAverage, msptP99,
				msptMax, serverTicksOver50, fills, fillsNonEmpty, fillAverageMillis, fillMaxMillis, chunkPackets, galaxyUploadMax, repositions,
				repositionAverageMillis, repositionMaxMillis, allocatedMb,
				allocatedMb / 1024.0 / Math.max(1.0e-9, seconds), backgroundAllocatedMb, backgroundMbPerFill);
		}

		/** Journalise le résumé et les pires images. */
		public Report log() {
			SpaceCraft.LOGGER.info("[StutterTest] {}", summary());
			for (String line : worst) {
				SpaceCraft.LOGGER.info("[StutterTest]   {}", line);
			}
			for (Mark mark : marks) {
				SpaceCraft.LOGGER.info("[StutterTest]   marque {} à t=+{} s", mark.label(),
					String.format(Locale.ROOT, "%.2f", frameCount == 0 ? 0.0 : (mark.nanos() - START[0]) / 1.0e9));
			}
			return this;
		}

		/** Image la plus longue (net, ms) dans la fenêtre [from ; to] secondes après le début de la mesure. */
		public double maxBetween(double fromSeconds, double toSeconds) {
			double result = 0.0;
			for (int i = 0; i < frameCount; i++) {
				double t = (START[i] - START[0]) / 1.0e9;
				if (t >= fromSeconds && t <= toSeconds) {
					result = Math.max(result, NET[i] / 1000.0);
				}
			}
			return result;
		}

		/** Secondes entre le début de la mesure et la première marque {@code label}, ou NaN. */
		public double markSeconds(String label) {
			for (Mark mark : marks) {
				if (mark.label().equals(label) && frameCount > 0) {
					return (mark.nanos() - START[0]) / 1.0e9;
				}
			}
			return Double.NaN;
		}

		private void writeCsv() {
			try {
				Path dir = FabricLoader.getInstance().getGameDir().toAbsolutePath().getParent().getParent().resolve("stutter");
				Files.createDirectories(dir);
				String prefix = FabricLoader.getInstance().isModLoaded("sodium") ? "compat_" : "";
				String name = prefix + slug(scenario);
				try (Writer out = Files.newBufferedWriter(dir.resolve(name + "_images.csv"), StandardCharsets.UTF_8)) {
					out.write("t_ms;net_ms;brut_ms;tick;lumiere;extraction;rendu;echange;taches_gpu;paquets_chunks;ciel;envoi_voie_lactee;recentrage;nb_paquets;gc_ms;"
						+ "espace;voie_lactee_en_generation;ecran_chargement\n");
					for (int i = 0; i < frameCount; i++) {
						StringBuilder line = new StringBuilder(String.format(Locale.ROOT, "%.3f;%.3f;%.3f", (START[i] - START[0]) / 1.0e6, NET[i] / 1000.0,
							WALL[i] / 1000.0));
						for (int s = 0; s < SEGMENTS; s++) {
							line.append(String.format(Locale.ROOT, ";%.3f", SEGMENT[s][i] / 1000.0));
						}
						line.append(String.format(Locale.ROOT, ";%d;%.1f;%d;%d;%d\n", CHUNK_PACKETS[i], gcOverlap(i), FLAGS[i] & FLAG_SPACE,
							(FLAGS[i] & FLAG_GALAXY_PENDING) >> 1, (FLAGS[i] & FLAG_LOADING_SCREEN) >> 2));
						out.write(line.toString());
					}
				}
				try (Writer out = Files.newBufferedWriter(dir.resolve(name + "_serveur.csv"), StandardCharsets.UTF_8)) {
					out.write("t_ms;tick_ms\n");
					long origin = frameCount > 0 ? START[0] : (serverTicks > 0 ? SERVER_START[0] : 0L);
					for (int i = 0; i < serverTicks; i++) {
						out.write(String.format(Locale.ROOT, "%.3f;%.3f\n", (SERVER_START[i] - origin) / 1.0e6, SERVER_TICK[i] / 1000.0));
					}
				}
				try (Writer out = Files.newBufferedWriter(dir.resolve(name + "_gc.csv"), StandardCharsets.UTF_8)) {
					out.write("t_ms;duree_ms;collecteur;action;cause;eden_avant_mo;survivants_apres_mo;vieille_avant_mo;vieille_apres_mo\n");
					double origin = frameCount > 0 ? uptimeMillis(START[0]) : uptimeBase;
					for (GcPause pause : pauses) {
						out.write(String.format(Locale.ROOT, "%.1f;%d;%s;%s;%s;%.0f;%.0f;%.0f;%.0f\n", pause.startMillis() - origin, pause.durationMillis(),
							pause.collector(), pause.action(), pause.cause(), pause.edenBefore(), pause.survivorAfter(), pause.oldBefore(), pause.oldAfter()));
					}
					for (Mark mark : marks) {
						out.write(String.format(Locale.ROOT, "%.1f;0;marque;%s;;;;;\n", frameCount > 0 ? (mark.nanos() - START[0]) / 1.0e6 : 0.0,
							mark.label()));
					}
				}
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		}
	}
}
