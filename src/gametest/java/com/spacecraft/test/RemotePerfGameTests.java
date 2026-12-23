package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.mixin.ChunkMapAccessor;
import com.spacecraft.mixin.ChunkMapTrackedEntityAccessor;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemoteRules;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Coût des sessions distantes (REMOTE_CONTROL_DESIGN, lot 2 : {@link RemoteSessions#lastCost}) : relevé de chaque tick et
 * contrôle de portée et de droits toutes les {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks. Lot seul ({@code remote_perf}) : les
 * sessions et les compteurs sont ceux de ce test.
 *
 * <p>Fiabilité des mesures (2026-12-22). Le serveur de test enchaîne ses ticks sans attendre (moins d'une milliseconde chacun) et tire
 * au hasard l'ordre des lots : une chauffe comptée en ticks finit avant la compilation du code par la JVM, faite en tâche de fond, et
 * le premier banc à passer mesurait du code à demi compilé (vues liées : 113 µs à froid, 5 à 27 µs après 1 000 ticks selon le
 * lancement, avec des rebonds à chaque recompilation, 1,3 à 2,5 µs une fois compilé). Les bancs les plus proches de leur borne
 * relèvent donc plusieurs lots de mesures ({@link CostLots}), chacun seul dans son lot de tests ; les attentes de chunks laissent
 * travailler les fils de chargement ({@link #whileLoading}).
 */
public class RemotePerfGameTests {
	static final String PERF = "spacecraft-test:remote_perf";
	/** Lot seul du drone en chantier (revue du lot 2, M-3) : ni ses sessions ni son coût ne se mêlent à ceux de {@link #PERF}. */
	static final String CHURN = "spacecraft-test:remote_churn";
	private static final int DRONES = 10;
	/** Ticks de chauffe (JIT) avant la mesure. */
	private static final int WARMUP = 60;
	/** Fenêtres de {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks mesurées (contrôle périodique amorti dans chacune). */
	private static final int WINDOWS = 20;
	/** Borne par session et par tick, contrôle amorti : 20 µs. */
	private static final long BOUND_NANOS = 20_000L;
	private static final int NO_SESSION_TICKS = 20;

	/**
	 * Attente d'un chargement de chunks loin de la zone : tant que {@code ready} échoue, courte pause du fil du serveur
	 * ({@link OrbitGameTests#letLoadersWork}). Sans elle, l'attente mange les ticks du test au rythme du serveur, pas à celui des fils de
	 * chargement : 4 à 779 ticks relevés pour le même banc.
	 */
	private static Runnable whileLoading(Runnable ready) {
		return () -> {
			try {
				ready.run();
			} catch (GameTestAssertException notYet) {
				OrbitGameTests.letLoadersWork();
				throw notYet;
			}
		};
	}

	/** Petit drone : dalle 2 × 2, commande à distance (avant à l'est), batterie, antenne. */
	private static ShipEntity drone(GameTestHelper helper, BlockPos origin, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 0, 1), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, new BlockPos(0, 1, 0), ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.ANTENNA.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return ship;
	}

	private static boolean ready(GameTestHelper helper, ShipEntity ship) {
		return TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 0), RemoteControlBlockEntity.class).isPowered()
			&& TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), TransmitterBlockEntity.class).isActive();
	}

	/**
	 * Sans session : chaque tick sort par le chemin rapide (une table vide) et rien n'est mesuré. Puis dix drones commandés à
	 * distance par dix joueurs : coût par session et par tick, sommé sur des fenêtres de {@value RemoteRules#CHECK_INTERVAL_TICKS}
	 * ticks (contrôle périodique compris), médiane des {@value #WINDOWS} fenêtres après {@value #WARMUP} ticks de chauffe : borne
	 * 20 µs. Les sessions durent toute la mesure ; rendues, le chemin rapide reprend.
	 */
	@GameTest(environment = PERF, maxTicks = 600)
	public void tenSessionsUnderBudget(GameTestHelper helper) {
		List<Probe> players = new ArrayList<>();
		List<ShipEntity> ships = new ArrayList<>();
		long[] noSession = new long[2];
		long[] lastTick = {Long.MIN_VALUE};
		int[] seen = new int[1];
		List<long[]> samples = new ArrayList<>();
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertValueEqual(RemoteSessions.count(), 0, "précondition : aucune session");
				noSession[0] = RemoteSessions.noSessionTicks();
				noSession[1] = RemoteSessions.lastCost().tick();
			})
			.thenExecuteAfter(NO_SESSION_TICKS, () -> {
				long fast = RemoteSessions.noSessionTicks() - noSession[0];
				helper.assertTrue(fast >= NO_SESSION_TICKS - 1 && fast <= NO_SESSION_TICKS + 1, "sans session : chemin rapide à chaque tick (" + fast
					+ " sur " + NO_SESSION_TICKS + ")");
				helper.assertValueEqual(RemoteSessions.lastCost().tick(), noSession[1], "sans session : rien de mesuré");
				for (int i = 0; i < DRONES; i++) {
					Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(i % 8, 1, 1 + i / 8), TestPlayers.uniqueName("perf"), false);
					players.add(player);
					// Au-dessus du plafond, dans l'emprise de la zone (8 × 8, chunks forcés par le harnais : au-delà, un drone peut tomber
					// dans un chunk qui ne tique pas) : neuf par étage en 3 × 3, un bloc entre deux drones, étages tous les 3 blocs.
					int slot = i % 9;
					ships.add(drone(helper, new BlockPos(3 * (slot % 3), 10 + 3 * (i / 9), 3 * (slot / 3)), player));
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(ships.stream().allMatch(ship -> ready(helper, ship)), "drones prêts"))
			.thenExecute(() -> {
				for (int i = 0; i < DRONES; i++) {
					RateLimits.forget(players.get(i));
					helper.assertTrue(RemoteServerHandlers.onRequest(players.get(i), RemoteRequestPayload.take(ships.get(i).getId(), new BlockPos(0, 1, 0))),
						"prise en main " + i);
				}
				helper.assertValueEqual(RemoteSessions.count(), DRONES, "sessions");
				helper.onEachTick(() -> {
					RemoteSessions.Cost cost = RemoteSessions.lastCost();
					if (cost.tick() == lastTick[0] || cost.sessions() == 0) {
						return;
					}
					lastTick[0] = cost.tick();
					if (++seen[0] > WARMUP && samples.size() < WINDOWS * RemoteRules.CHECK_INTERVAL_TICKS) {
						samples.add(new long[] {cost.tick(), cost.nanos(), cost.sessions()});
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= WINDOWS * RemoteRules.CHECK_INTERVAL_TICKS, "mesure en cours : " + samples.size()
				+ " ticks"))
			.thenExecute(() -> {
				try {
					List<Long> perTick = new ArrayList<>();
					List<Long> windows = new ArrayList<>();
					long window = 0L;
					for (int i = 0; i < samples.size(); i++) {
						long[] sample = samples.get(i);
						helper.assertValueEqual((int) sample[2], DRONES, "sessions vues au tick " + sample[0]);
						long perSession = sample[1] / sample[2];
						perTick.add(perSession);
						window += perSession;
						if ((i + 1) % RemoteRules.CHECK_INTERVAL_TICKS == 0) {
							windows.add(window / RemoteRules.CHECK_INTERVAL_TICKS);
							window = 0L;
						}
					}
					List<Long> sortedTicks = perTick.stream().sorted().toList();
					List<Long> sortedWindows = windows.stream().sorted().toList();
					long median = sortedWindows.get(sortedWindows.size() / 2);
					SpaceCraft.LOGGER.info("[Remote] {} sessions : {} µs par session et par tick (médiane de {} fenêtres de {} ticks, contrôle amorti), "
							+ "tick médian {} µs, meilleur {} µs, pire {} µs par session (borne 20 µs)", DRONES, micros(median), sortedWindows.size(),
						RemoteRules.CHECK_INTERVAL_TICKS, micros(sortedTicks.get(sortedTicks.size() / 2)), micros(sortedTicks.getFirst()),
						micros(sortedTicks.getLast()));
					helper.assertTrue(median <= BOUND_NANOS, "coût des sessions : " + micros(median) + " µs par session et par tick (borne 20 µs)");
					for (Probe player : players) {
						helper.assertTrue(RemoteSessions.release(player), "session encore ouverte à la fin de la mesure");
					}
					helper.assertValueEqual(RemoteSessions.count(), 0, "sessions rendues");
				} finally {
					players.forEach(player -> {
						RemoteSessions.release(player);
						ConstructionTests.remove(helper, player);
					});
					ships.forEach(ShipEntity::discard);
				}
				noSession[0] = RemoteSessions.noSessionTicks();
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(RemoteSessions.noSessionTicks() > noSession[0], "chemin rapide repris sans session"))
			.thenSucceed();
	}

	/** Bloc de conteneurs du drone en chantier (revue du lot 2, M-3) : 20 × 10 × 10 = 2000 block entities, au-dessus d'un plancher. */
	private static final int CHURN_X = 20;
	private static final int CHURN_Y = 10;
	private static final int CHURN_Z = 10;
	/** Case du drone en chantier où un conteneur est posé puis retiré à chaque tick. */
	private static final BlockPos CHURN_CELL = new BlockPos(2, 1, 0);
	/** Ticks de chauffe du drone en chantier : à 60, la liste des block entities refaite à chaque tick n'était pas encore compilée. */
	private static final int CHURN_WARMUP = 600;
	/** Ticks de session d'un lot de mesures sur le drone en chantier : deux délais de la liste des antennes. */
	private static final int CHURN_TICKS = 2 * AntennaLink.REFRESH_TICKS;
	/** Lots de {@value #CHURN_TICKS} ticks mesurés ({@link CostLots}). */
	private static final int CHURN_LOTS = 8;
	/** Borne du coût d'une session sur le drone en chantier, par tick, contrôle amorti : 20 µs (celle des petits drones). */
	private static final long CHURN_BOUND_NANOS = BOUND_NANOS;

	/**
	 * Revue du lot 2 (M-3) : drone d'environ 2000 block entities (bloc de petits conteneurs) en chantier, un conteneur posé ou
	 * retiré à chaque tick (index de blocs refait à chaque fois). La liste des antennes de sa construction n'est refaite qu'au délai
	 * ({@value AntennaLink#REFRESH_TICKS} ticks), pas à chaque contrôle ; coût de la session, contrôle amorti : fenêtres de
	 * {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks en {@value #CHURN_LOTS} lots de {@value #CHURN_TICKS} ticks après
	 * {@value #CHURN_WARMUP} de chauffe, coût retenu ({@link CostLots#cost}) sous 20 µs. Main rendue, sans autre session (lot seul), le cache des listes
	 * d'antennes est vidé au tick (M-4).
	 */
	@GameTest(environment = CHURN, maxTicks = 3000)
	public void constructionChurnKeepsAntennaList(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("churn"), false);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(CHURN_X - 1, 0, CHURN_Z + 1), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, new BlockPos(0, 1, 0), ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.ANTENNA.defaultBlockState());
		TopologyTests.box(storage, new BlockPos(0, 1, 2), new BlockPos(CHURN_X - 1, CHURN_Y, CHURN_Z + 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		// Au-dessus du plafond de la zone, centré sur elle (chunks de la zone, qui tiquent) ; il la déborde (lot seul).
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(-6, 10, -3));
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		int[] churn = {0};
		long[] rebuilds = new long[CHURN_LOTS + 1];
		long[] lastTick = {Long.MIN_VALUE};
		List<Long> samples = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(helper, ship), "drone en chantier prêt"))
			.thenExecute(() -> {
				helper.assertTrue(ship.blockEntityHost().context().grid().blockEntities().size() >= CHURN_X * CHURN_Y * CHURN_Z,
					"block entities du drone : " + ship.blockEntityHost().context().grid().blockEntities().size());
				RateLimits.forget(player);
				helper.assertTrue(RemoteServerHandlers.onRequest(player, RemoteRequestPayload.take(ship.getId(), new BlockPos(0, 1, 0))), "prise en main");
				helper.onEachTick(() -> {
					if (!RemoteSessions.hasSession(player)) {
						return;
					}
					// Chantier : un conteneur posé puis retiré, un tick sur deux.
					ship.setBlockState(CHURN_CELL, churn[0]++ % 2 == 0 ? ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState() : Blocks.AIR.defaultBlockState());
					RemoteSessions.Cost cost = RemoteSessions.lastCost();
					if (cost.tick() != lastTick[0] && cost.sessions() > 0) {
						lastTick[0] = cost.tick();
						if (churn[0] == CHURN_WARMUP) {
							rebuilds[0] = AntennaLink.rebuilds();
						} else if (churn[0] > CHURN_WARMUP && samples.size() < CHURN_LOTS * CHURN_TICKS) {
							samples.add(cost.nanos() / cost.sessions());
							if (samples.size() % CHURN_TICKS == 0) {
								rebuilds[samples.size() / CHURN_TICKS] = AntennaLink.rebuilds();
							}
						}
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= CHURN_LOTS * CHURN_TICKS, "mesure en cours : " + samples.size() + " ticks"))
			.thenExecute(() -> {
				boolean measured = false;
				try {
					long rebuilt = 0L;
					for (int lot = 0; lot < CHURN_LOTS; lot++) {
						rebuilt = Math.max(rebuilt, rebuilds[lot + 1] - rebuilds[lot]);
					}
					List<Long> windows = new ArrayList<>();
					for (int i = 0; i + RemoteRules.CHECK_INTERVAL_TICKS <= samples.size(); i += RemoteRules.CHECK_INTERVAL_TICKS) {
						long window = 0L;
						for (int j = i; j < i + RemoteRules.CHECK_INTERVAL_TICKS; j++) {
							window += samples.get(j);
						}
						windows.add(window / RemoteRules.CHECK_INTERVAL_TICKS);
					}
					CostLots lots = CostLots.of(windows, CHURN_TICKS / RemoteRules.CHECK_INTERVAL_TICKS);
					long cost = lots.cost();
					SpaceCraft.LOGGER.info("[Remote] drone en chantier ({} block entities, un changement par tick) : au plus {} liste(s) d'antennes "
							+ "refaite(s) en {} ticks, {} µs par tick (contrôle amorti ; médianes des lots de {} ticks : {}), pire fenêtre {} µs (borne {} µs)",
						ship.blockEntityHost().context().grid().blockEntities().size(), rebuilt, CHURN_TICKS, micros(cost), CHURN_TICKS, lots.medians(),
						micros(windows.stream().max(Long::compare).orElseThrow()), micros(CHURN_BOUND_NANOS));
					helper.assertTrue(rebuilt <= 3, "liste des antennes refaite " + rebuilt + " fois en " + CHURN_TICKS
						+ " ticks de chantier (au délai seulement : 3 au plus)");
					helper.assertTrue(cost <= CHURN_BOUND_NANOS, "coût de la session : " + micros(cost) + " µs par tick (borne " + micros(CHURN_BOUND_NANOS)
						+ " µs ; médianes des lots : " + lots.medians() + ")");
					helper.assertTrue(AntennaLink.cached() > 0, "liste des antennes du drone en cache pendant la session");
					measured = true;
				} finally {
					RemoteSessions.release(player);
					if (!measured) {
						ConstructionTests.remove(helper, player);
						ship.discard();
					}
				}
			})
			// Fin de tick sans session : cache vidé (M-4).
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(AntennaLink.cached() == 0, "listes d'antennes gardées sans session : " + AntennaLink.cached());
				} finally {
					ConstructionTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Lot 3 : vue déportée --------------------------------------------------------------------------------------------------

	/** Lot seul de la vue déportée (mesure). */
	private static final String VIEW_PERF = "spacecraft-test:remote_view_perf";
	/** Entités suivies posées pour la mesure : au moins 1 000 dans le niveau. */
	private static final int VIEW_ENTITIES = 1000;
	/**
	 * Surcoût d'un changement de section de la vue (revue du lot 3, I-C) : médiane des différences appariées « passe avec vue − passe
	 * vanilla », pour 1 000 entités suivies, au plus 20 µs (resserrée à la revue du lot 4 : 40 µs au lot 3 ; la borne était de 0,3 ms
	 * au total, passe vanilla comprise).
	 */
	private static final long VIEW_OVERHEAD_NANOS = 20_000L;
	/** Rapport des médianes « avec vue / vanilla » au plus. */
	private static final double VIEW_RATIO = 1.25;
	/** Surcoût, pour un joueur sans vue, d'une vue ouverte ailleurs ({@code ACTIVE} vrai, vue cherchée à chaque entité) : 15 µs. */
	private static final long BYSTANDER_OVERHEAD_NANOS = 15_000L;
	/**
	 * Paires mesurées après l'échauffement. Le verdict est une différence : la médiane de toutes les paires, jamais le coût retenu
	 * de plusieurs lots ({@link CostLots}).
	 */
	private static final int VIEW_PAIRS = 600;
	/** Passes non mesurées avant la mesure : le code de suivi des entités, chaud sur un serveur réel, compilé par la JVM. */
	private static final int VIEW_WARMUP = 300;

	/**
	 * Lot 3 : sans vue ouverte, les crochets de la vue (appelés à chaque tick pour chaque joueur) se réduisent à la garde : aucune
	 * recherche de vue en 20 ticks. Puis, en session, avec au moins 1 000 entités suivies, mesure appariée (revue du lot 3, I-C) au même
	 * tick, sur les mêmes entités, ordre alterné d'une paire à l'autre, après {@value #VIEW_WARMUP} passes de chauffe :
	 * <ul>
	 *   <li>passe avec vue : chaque entité réévaluée pour le pilote ({@code RemoteView#reevaluateNow}, changement de section de l'œil) ;</li>
	 *   <li>passe vanilla : la même boucle pour un témoin sans vue au même endroit, garde de la vue baissée (crochets réduits à elle) ;</li>
	 *   <li>passe du témoin, vue ouverte ailleurs : garde levée, vue cherchée pour lui à chaque entité.</li>
	 * </ul>
	 * Bornes, toutes exigées sur {@value #VIEW_PAIRS} paires : médiane des différences « avec vue − vanilla » ≤ 20 µs, rapport des
	 * médianes ≤ {@value #VIEW_RATIO}, médiane des différences « témoin − vanilla » ≤ 15 µs. Totaux journalisés.
	 */
	@GameTest(environment = VIEW_PERF, maxTicks = 400)
	public void viewSectionChangeCost(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "viewcost", false);
		Probe bystander = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "bystand", false);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, pilot);
		List<Display.BlockDisplay> displays = new ArrayList<>();
		long[] lookups = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				for (int i = 0; i < VIEW_ENTITIES; i++) {
					Display.BlockDisplay display = EntityTypes.BLOCK_DISPLAY.create(helper.getLevel(), EntitySpawnReason.COMMAND);
					helper.assertTrue(display != null, "entité créée");
					Vec3 at = Vec3.atLowerCornerOf(helper.absolutePos(new BlockPos(i % 10, 1 + i / 100, (i / 10) % 10))).add(0.5, 0.0, 0.5);
					display.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
					helper.getLevel().addFreshEntity(display);
					displays.add(display);
				}
				helper.assertTrue(!RemoteView.ACTIVE, "aucune vue ouverte (lot seul)");
				lookups[0] = RemoteView.lookups();
			})
			.thenExecuteAfter(20, () -> helper.assertValueEqual(RemoteView.lookups(), lookups[0], "aucune recherche de vue sans vue ouverte"))
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main");
					Int2ObjectMap<?> tracked = ((ChunkMapAccessor) helper.getLevel().getChunkSource().chunkMap).spacecraft$entityMap();
					long[] view = new long[VIEW_PAIRS];
					long[] vanilla = new long[VIEW_PAIRS];
					long[] watched = new long[VIEW_PAIRS];
					int entities = 0;
					for (int i = -VIEW_WARMUP; i < VIEW_PAIRS; i++) {
						long viewPass;
						long vanillaPass;
						long watchedPass;
						if ((i & 1) == 0) {
							viewPass = viewPass(pilot);
							vanillaPass = vanillaPass(tracked, bystander);
							watchedPass = pass(tracked, bystander);
						} else {
							watchedPass = pass(tracked, bystander);
							vanillaPass = vanillaPass(tracked, bystander);
							viewPass = viewPass(pilot);
						}
						if (i >= 0) {
							view[i] = viewPass;
							vanilla[i] = vanillaPass;
							watched[i] = watchedPass;
						}
					}
					entities = tracked.size();
					long[] overhead = new long[VIEW_PAIRS];
					long[] bystanderOverhead = new long[VIEW_PAIRS];
					for (int i = 0; i < VIEW_PAIRS; i++) {
						overhead[i] = view[i] - vanilla[i];
						bystanderOverhead[i] = watched[i] - vanilla[i];
					}
					long overheadMedian = median(overhead);
					long bystanderMedian = median(bystanderOverhead);
					long viewMedian = median(view);
					long vanillaMedian = median(vanilla);
					double ratio = vanillaMedian <= 0 ? Double.POSITIVE_INFINITY : (double) viewMedian / vanillaMedian;
					SpaceCraft.LOGGER.info("[Remote] changement de section de la vue : {} entités suivies, {} paires ; avec vue {} µs, vanilla {} µs "
						+ "(médianes, rapport {}), surcoût {} µs (borne {} µs) ; témoin sans vue, vue ouverte ailleurs : surcoût {} µs (borne {} µs)",
						entities, VIEW_PAIRS, micros(viewMedian), micros(vanillaMedian), String.format(Locale.ROOT, "%.3f", ratio),
						micros(overheadMedian), micros(VIEW_OVERHEAD_NANOS), micros(bystanderMedian), micros(BYSTANDER_OVERHEAD_NANOS));
					helper.assertTrue(entities >= VIEW_ENTITIES, "entités suivies : " + entities);
					helper.assertTrue(overheadMedian <= VIEW_OVERHEAD_NANOS, "surcoût du changement de section : " + micros(overheadMedian)
						+ " µs (borne " + micros(VIEW_OVERHEAD_NANOS) + " µs)");
					helper.assertTrue(ratio <= VIEW_RATIO, "rapport avec vue / vanilla : " + ratio + " (borne " + VIEW_RATIO + ")");
					helper.assertTrue(bystanderMedian <= BYSTANDER_OVERHEAD_NANOS, "surcoût pour un joueur sans vue : " + micros(bystanderMedian)
						+ " µs (borne " + micros(BYSTANDER_OVERHEAD_NANOS) + " µs)");
				} finally {
					displays.forEach(display -> display.discard());
					RemoteControlGameTests.cleanup(helper, List.of(pilot, bystander), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Passe avec vue pour le pilote (temps mesuré autour de l'appel). */
	private static long viewPass(Probe pilot) {
		long started = System.nanoTime();
		if (RemoteView.reevaluateNow(pilot) == null) {
			throw new AssertionError("vue fermée pendant la mesure");
		}
		return System.nanoTime() - started;
	}

	/** Passe vanilla pour le joueur : garde de la vue baissée le temps de la boucle (crochets réduits à elle), puis relevée. */
	private static long vanillaPass(Int2ObjectMap<?> tracked, Probe player) {
		boolean active = RemoteView.ACTIVE;
		RemoteView.ACTIVE = false;
		try {
			return pass(tracked, player);
		} finally {
			RemoteView.ACTIVE = active;
		}
	}

	/** Chaque entité suivie du niveau réévaluée pour le joueur ({@code TrackedEntity#updatePlayer}), garde telle quelle. */
	private static long pass(Int2ObjectMap<?> tracked, Probe player) {
		long started = System.nanoTime();
		for (Object entity : tracked.values()) {
			((ChunkMapTrackedEntityAccessor) entity).spacecraft$updatePlayer(player);
		}
		return System.nanoTime() - started;
	}

	private static long median(long[] values) {
		long[] sorted = values.clone();
		Arrays.sort(sorted);
		return sorted[sorted.length / 2];
	}

	/** Lot seul du vol mesuré : sa vue ne se mêle pas au relevé sans vue de {@link #viewSectionChangeCost}. */
	private static final String VIEW_FLIGHT = "spacecraft-test:remote_view_flight";
	/** Durée d'un tick d'un vrai serveur : 50 ms. */
	private static final long REAL_TICK_NANOS = 50_000_000L;
	/** Durée du vol mesuré (ticks). */
	private static final int FLIGHT_TICKS = 100;
	/**
	 * Vitesse du drone (m/s) : en montée vers l'est, 0,5 bloc par tick vers l'est et 0,6 vers le haut ; il passe au-dessus des zones
	 * voisines avant de les atteindre (aucun choc avec leurs barrières ni leurs vaisseaux) et traverse chunks et sections.
	 */
	private static final Vector3d FLIGHT_VELOCITY = new Vector3d(10.0, 12.0, 0.0);

	/**
	 * Revue du lot 3, I-C : passes de réévaluation ajoutées par la vue pendant un vol de {@value #FLIGHT_TICKS} ticks (16 m/s en
	 * montée vers l'est), client simulé qui reçoit ses chunks : au plus une par section traversée par l'œil, plus 4 par seconde
	 * (chunks reçus), plus celle de l'ouverture. Passes comptées pour la seule vue du pilote ({@code RemoteView#reevaluationsOf}).
	 * Tant que le chunk du drone n'est pas simulé, le test avance au rythme d'un vrai serveur ({@link #REAL_TICK_NANOS}) : les ticks
	 * enchaînés sans attendre épuisaient les {@value RemoteRules#UNSIMULATED_TICKS} ticks de tolérance avant la fin du chargement, et la
	 * session finissait « hors de vue ».
	 */
	@GameTest(environment = VIEW_FLIGHT, maxTicks = 400)
	public void viewFlightPassCount(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "flight", false);
		RemoteControlGameTests.Drone drone = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, pilot, storage -> { });
		boolean[] flying = new boolean[1];
		long[] counts = new long[3];
		helper.onEachTick(() -> {
			RemoteViewGameTests.client(pilot);
			if (flying[0]) {
				if (!helper.getLevel().isPositionEntityTicking(drone.ship().blockPosition())) {
					java.util.concurrent.locks.LockSupport.parkNanos(REAL_TICK_NANOS);
				}
				drone.ship().setVelocity(new Vector3d(FLIGHT_VELOCITY));
				long section = SectionPos.asLong(BlockPos.containing(RemoteViewGameTests.eye(drone)));
				if (section != counts[2]) {
					counts[1]++;
					counts[2] = section;
				}
			}
		});
		int[] ticks = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main");
				counts[2] = SectionPos.asLong(BlockPos.containing(RemoteViewGameTests.eye(drone)));
				flying[0] = true;
			})
			.thenWaitUntil(() -> {
				ticks[0]++;
				helper.assertTrue(ticks[0] >= FLIGHT_TICKS, "vol en cours");
			})
			.thenExecute(() -> {
				try {
					flying[0] = false;
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "session gardée pendant tout le vol");
					long passes = RemoteView.reevaluationsOf(pilot);
					long sections = counts[1];
					long bound = sections + 4L * FLIGHT_TICKS / 20L + 1L;
					SpaceCraft.LOGGER.info("[Remote] vol de {} ticks : {} passes de réévaluation pour {} sections traversées (borne {})", FLIGHT_TICKS,
						passes, sections, bound);
					helper.assertTrue(sections >= 3, "le drone doit traverser des sections : " + sections);
					helper.assertTrue(passes <= bound, "passes ajoutées pendant le vol : " + passes + " (borne " + bound + ")");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Lot 5 : pilote automatique -----------------------------------------------------------------------------------------

	/** Lot seul du pilote automatique (mesure) : ses compteurs ne voient que les drones de ce test. */
	private static final String AUTOPILOT_PERF = "spacecraft-test:autopilot_perf";
	private static final int AUTOPILOT_DRONES = 50;
	/** Ticks mesurés après la chauffe. */
	private static final int AUTOPILOT_TICKS = 200;
	/** Borne par vaisseau et par tick (médiane) : 10 µs. */
	private static final long AUTOPILOT_BOUND_NANOS = 10_000L;

	/**
	 * Drone volant : la dalle de {@link #drone}, un propulseur atmosphérique qui pousse vers le haut (tuyère en bas, sous la dalle)
	 * et un qui pousse vers le bas (tuyère en haut, sur la dalle) ; 5 blocs de haut, de {@code y − 2} à {@code y + 2}.
	 */
	private static ShipEntity flyingDrone(GameTestHelper helper, BlockPos origin, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 0, 1), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, new BlockPos(0, 1, 0), ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.ANTENNA.defaultBlockState());
		AtmoThrusters.put(storage, new BlockPos(1, -1, 1), Direction.DOWN);
		AtmoThrusters.put(storage, new BlockPos(1, 1, 1), Direction.UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return ship;
	}

	/**
	 * Lot 5 : {@value #AUTOPILOT_DRONES} drones sous pilote automatique (point à 400 m au-dessus, 10 m/s), d'un même propriétaire
	 * tout près (chunks gardés, {@code AutopilotTickets} compris). Coût du pilote automatique (pré-tick, physique, chunks) par vaisseau
	 * et par tick, après {@value #WARMUP} ticks de chauffe, sur {@value #AUTOPILOT_TICKS} ticks : médiane au plus 10 µs. Les drones
	 * volent vraiment (vitesse de croisière atteinte) et restent engagés pendant toute la mesure.
	 */
	@GameTest(environment = AUTOPILOT_PERF, maxTicks = 600)
	public void autopilotTickCost(GameTestHelper helper) {
		Probe owner = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("autoperf"), false);
		List<ShipEntity> ships = new ArrayList<>();
		for (int i = 0; i < AUTOPILOT_DRONES; i++) {
			// Au-dessus du plafond, dans l'emprise de la zone (chunks forcés par le harnais), neuf par étage en 3 × 3, étages tous les
			// 6 blocs (drones de 5 blocs de haut) ; ils montent tous à la même vitesse.
			int slot = i % 9;
			ships.add(flyingDrone(helper, new BlockPos(3 * (slot % 3), 12 + 6 * (i / 9), 3 * (slot / 3)), owner));
		}
		BlockPos control = new BlockPos(0, 1, 0);
		long[] last = new long[2];
		int[] seen = new int[1];
		List<Long> samples = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ships.stream().allMatch(ship -> TopologyTests.hosted(helper, ship, control,
				RemoteControlBlockEntity.class).isPowered()), "drones alimentés"))
			.thenExecute(() -> {
				for (ShipEntity ship : ships) {
					RemoteControlBlockEntity remote = TopologyTests.hosted(helper, ship, control, RemoteControlBlockEntity.class);
					Vec3 goal = ship.getTransform().toWorld(Vec3.atCenterOf(control)).add(0.0, 400.0, 0.0);
					helper.assertTrue(BlockConfigService.apply(owner, remote, RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(10.0))
						== BlockConfigService.Outcome.CHANGED, "vitesse");
					helper.assertTrue(BlockConfigService.apply(owner, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(
						String.format(Locale.ROOT, "%.2f %.2f %.2f", goal.x, goal.y, goal.z))) == BlockConfigService.Outcome.CHANGED, "point");
					helper.assertTrue(BlockConfigService.apply(owner, remote, RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(true))
						== BlockConfigService.Outcome.CHANGED, "engagé");
				}
				AutopilotController.resetCost();
				helper.onEachTick(() -> {
					long spent = AutopilotController.spentNanos();
					long ticked = AutopilotController.ticked();
					long engaged = ticked - last[1];
					if (engaged > 0 && ++seen[0] > WARMUP && samples.size() < AUTOPILOT_TICKS) {
						helper.assertValueEqual((int) engaged, AUTOPILOT_DRONES, "drones sous pilote automatique au tick");
						samples.add((spent - last[0]) / engaged);
					}
					last[0] = spent;
					last[1] = ticked;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= AUTOPILOT_TICKS, "mesure en cours : " + samples.size() + " ticks"))
			.thenExecute(() -> {
				try {
					List<Long> sorted = samples.stream().sorted().toList();
					long median = sorted.get(sorted.size() / 2);
					double slowest = ships.stream().mapToDouble(ship -> ship.getVelocity().y()).min().orElse(0.0);
					SpaceCraft.LOGGER.info("[Remote] pilote automatique, {} drones : {} µs par vaisseau et par tick (médiane de {} ticks), meilleur {} µs, "
							+ "pire {} µs (borne {} µs) ; montée la plus lente {} m/s", AUTOPILOT_DRONES, micros(median), sorted.size(), micros(sorted.getFirst()),
						micros(sorted.getLast()), micros(AUTOPILOT_BOUND_NANOS), String.format(Locale.ROOT, "%.2f", slowest));
					for (ShipEntity ship : ships) {
						helper.assertTrue(TopologyTests.hosted(helper, ship, control, RemoteControlBlockEntity.class).autopilot().engaged(),
							"engagé pendant toute la mesure");
					}
					helper.assertTrue(slowest > 9.0, "les drones volent à la vitesse réglée : " + slowest + " m/s");
					helper.assertTrue(median <= AUTOPILOT_BOUND_NANOS, "coût du pilote automatique : " + micros(median)
						+ " µs par vaisseau et par tick (borne 10 µs)");
				} finally {
					ConstructionTests.remove(helper, owner);
					ships.forEach(ShipEntity::discard);
				}
			})
			.thenSucceed();
	}

	// --- Lot 7 : mode cible -----------------------------------------------------------------------------------------------

	/** Lot seul du mode cible (mesure) : ses compteurs ne voient que les drones de ce test. */
	private static final String AUTOPILOT_TARGET_PERF = "spacecraft-test:autopilot_target_perf";
	/** Hauteur des cibles au-dessus de leur drone (m) : aucun drone ne les atteint pendant la mesure. */
	private static final int TARGET_RISE = 250;
	/**
	 * Vitesse des cibles (revue du lot 7, I-d : des cibles immobiles ne font jamais calculer le point d'interception) : 2 m/s vers le
	 * haut, et 0,05 m/s vers l'extérieur de la zone, chacune du côté de son coin (moins d'un mètre pendant le test : elles restent dans
	 * l'emprise de la zone, sans se rapprocher l'une de l'autre).
	 */
	private static final double TARGET_CLIMB = 2.0;
	private static final double TARGET_DRIFT = 0.05;

	/**
	 * Croix de {@link RemoteControlGameTests#cross} dont la commande regarde vers le haut (avant +Y) : tournée d'emblée vers sa cible,
	 * au-dessus d'elle, elle monte sans pivoter (une croix qui pivote balaie une sphère plus large que sa boîte et heurte ses voisines).
	 */
	private static RemoteControlGameTests.Drone upwardCross(GameTestHelper helper, BlockPos origin, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos center = new BlockPos(1, 1, 1);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, center, ShapeOrientation.UP_NORTH);
		for (Direction direction : Direction.values()) {
			AtmoThrusters.put(storage, center.relative(direction), direction);
		}
		storage.setBlockState(center.above().north(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(center.above().south(), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(center.below().south(), ModBlocks.ANTENNA.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, center.above().south());
		return new RemoteControlGameTests.Drone(ship, center, center.below().south());
	}

	/**
	 * Lot 7 : {@value #AUTOPILOT_DRONES} drones ({@link #upwardCross}, tournés vers leur cible) en mode
	 * cible, chacun sur son vaisseau d'un bloc d'un autre équipage, {@value #TARGET_RISE} m au-dessus de lui (verrou de vaisseau : le
	 * chemin le plus cher, cible relue par son UUID, centre de masse, vitesse et point d'interception à chaque tick), plafonnés à
	 * 10 m/s, propriétaire tout près. Cibles mobiles ({@value #TARGET_CLIMB} m/s vers le haut, en biais : vitesse remise à chaque tick) :
	 * le point d'interception est calculé à chaque tick (revue du lot 7, I-d). Même mesure que {@link #autopilotTickCost} (pré-tick et
	 * vol, par vaisseau et par tick, médiane de {@value #AUTOPILOT_TICKS} ticks après {@value #WARMUP} de chauffe), borne 10 µs. Les
	 * drones restent engagés en mode cible et montent vraiment vers leur cible.
	 */
	@GameTest(environment = AUTOPILOT_TARGET_PERF, maxTicks = 700)
	public void autopilotTargetTickCost(GameTestHelper helper) {
		Probe owner = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("targetperf"), false);
		List<RemoteControlGameTests.Drone> drones = new ArrayList<>();
		List<ShipEntity> targets = new ArrayList<>();
		for (int i = 0; i < AUTOPILOT_DRONES; i++) {
			// Au-dessus du plafond, dans l'emprise de la zone (chunks forcés par le harnais) : quatre croix de 3 × 3 × 3 par étage en
			// 2 × 2, à 2 blocs l'une de l'autre, étages tous les 5 blocs ; chacune monte tout droit vers la cible au-dessus d'elle.
			int slot = i % 4;
			BlockPos origin = new BlockPos(5 * (slot % 2), 12 + 5 * (i / 4), 5 * (slot / 2));
			drones.add(upwardCross(helper, origin, owner));
			targets.add(AutopilotTargetGameTests.box(helper, origin.offset(1, TARGET_RISE, 1), 1, null));
		}
		long[] last = new long[2];
		int[] seen = new int[1];
		List<Long> samples = new ArrayList<>();
		List<Vector3d> velocities = new ArrayList<>();
		for (int i = 0; i < AUTOPILOT_DRONES; i++) {
			int slot = i % 4;
			velocities.add(new Vector3d(slot % 2 == 0 ? -TARGET_DRIFT : TARGET_DRIFT, TARGET_CLIMB, slot / 2 == 0 ? -TARGET_DRIFT : TARGET_DRIFT));
		}
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drones.stream().allMatch(drone -> drone.remote(helper).isPowered()), "drones alimentés"))
			.thenExecute(() -> {
				for (int i = 0; i < AUTOPILOT_DRONES; i++) {
					targets.get(i).setVelocity(new Vector3d(velocities.get(i)));
					RemoteControlBlockEntity remote = drones.get(i).remote(helper);
					helper.assertTrue(BlockConfigService.apply(owner, remote, RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(10.0))
						== BlockConfigService.Outcome.CHANGED, "vitesse");
					remote.setTargetLock(AutopilotTargetGameTests.shipLock(helper, targets.get(i)));
					helper.assertTrue(BlockConfigService.apply(owner, remote, RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(true))
						== BlockConfigService.Outcome.CHANGED, "attaque engagée");
				}
				AutopilotController.resetCost();
				helper.onEachTick(() -> {
					// Cibles pilotées : elles gardent leur vitesse (remise à chaque tick).
					for (int i = 0; i < AUTOPILOT_DRONES; i++) {
						targets.get(i).setVelocity(new Vector3d(velocities.get(i)));
					}
					long spent = AutopilotController.spentNanos();
					long ticked = AutopilotController.ticked();
					long engaged = ticked - last[1];
					if (engaged > 0 && ++seen[0] > WARMUP && samples.size() < AUTOPILOT_TICKS) {
						helper.assertValueEqual((int) engaged, AUTOPILOT_DRONES, "drones en mode cible au tick");
						samples.add((spent - last[0]) / engaged);
					}
					last[0] = spent;
					last[1] = ticked;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(samples.size() >= AUTOPILOT_TICKS, "mesure en cours : " + samples.size() + " ticks"))
			.thenExecute(() -> {
				try {
					List<Long> sorted = samples.stream().sorted().toList();
					long median = sorted.get(sorted.size() / 2);
					double slowest = drones.stream().mapToDouble(drone -> drone.ship().getVelocity().y()).min().orElse(0.0);
					SpaceCraft.LOGGER.info("[Remote] mode cible, {} drones : {} µs par vaisseau et par tick (médiane de {} ticks), meilleur {} µs, "
							+ "pire {} µs (borne {} µs) ; montée la plus lente {} m/s", AUTOPILOT_DRONES, micros(median), sorted.size(), micros(sorted.getFirst()),
						micros(sorted.getLast()), micros(AUTOPILOT_BOUND_NANOS), String.format(Locale.ROOT, "%.2f", slowest));
					for (RemoteControlGameTests.Drone drone : drones) {
						RemoteControlBlockEntity remote = drone.remote(helper);
						helper.assertTrue(remote.autopilot().engaged() && remote.attacking(), "en mode cible pendant toute la mesure : "
							+ remote.autopilot().stop().orElse(null));
					}
					helper.assertTrue(slowest > 9.0, "les drones montent vers leur cible à la vitesse réglée : " + slowest + " m/s");
					for (ShipEntity target : targets) {
						helper.assertTrue(target.getVelocity().y() > 0.5 * TARGET_CLIMB, "cible mobile pendant la mesure : " + target.getVelocity());
					}
					helper.assertTrue(median <= AUTOPILOT_BOUND_NANOS, "coût du mode cible : " + micros(median)
						+ " µs par vaisseau et par tick (borne 10 µs)");
				} finally {
					ConstructionTests.remove(helper, owner);
					drones.forEach(drone -> drone.ship().discard());
					targets.forEach(ShipEntity::discard);
				}
			})
			.thenSucceed();
	}

	// --- Lot 6 : balayage d'une caméra -------------------------------------------------------------------------------

	/** Lot seul du balayage mesuré : End en tranche (le rayon de 2 km traverse le vide non chargé, Q2). */
	private static final String CAMERA_PERF = "spacecraft-test:camera_perf";
	/** Mêmes réglages, lot à part pour le balayage dans l'overworld : un banc ne tourne pas pendant la mesure de l'autre. */
	private static final String CAMERA_PERF_OVERWORLD = "spacecraft-test:camera_perf_overworld";
	/** Balayages de chauffe (JIT), puis mesurés. */
	private static final int SCAN_WARMUP = 300;
	private static final int SCAN_SAMPLES = 301;
	/** Lots de {@value #SCAN_SAMPLES} balayages mesurés dans l'overworld ({@link CostLots}). */
	private static final int SCAN_LOTS = 8;
	/**
	 * Ticks de chauffe du balayage dans l'overworld avant celui de la mesure, {@value #SCAN_WARMUP} balayages chacun (revue du build
	 * de la 0.3.0) : la compilation du rayon se fait en tâche de fond, pas dans le tick des {@value #SCAN_WARMUP} balayages de chauffe.
	 * Lancé tôt dans une campagne, avant les autres tests de caméra, le banc mesurait du code pas encore compilé : médiane de 36 à
	 * 38 µs, meilleur 21 à 22 µs (19 à 22 µs plus tard dans la campagne).
	 */
	private static final int SCAN_WARMUP_TICKS = 20;
	/** Borne d'un balayage de 2 km (médiane) : 0,3 ms. */
	private static final long SCAN_BOUND_NANOS = 300_000L;
	/** Vaisseaux et créatures voisins du rayon (candidats lus, jamais touchés). */
	private static final int SCAN_SHIPS = 12;
	private static final int SCAN_STANDS = 40;

	/**
	 * Lot 6 : coût d'un balayage de 2 km ({@code CameraScan#cast}, sans charge ni plafond : le même rayon que {@code CameraScan#scan})
	 * dans une tranche de l'espace, avec {@value #SCAN_SHIPS} vaisseaux et {@value #SCAN_STANDS} porte-armures près du rayon (candidats
	 * des recherches de vaisseaux et des tranches d'entités, jamais touchés) : médiane de {@value #SCAN_SAMPLES} balayages après
	 * {@value #SCAN_WARMUP} de chauffe, borne 0,3 ms. Le vrai balayage de la caméra rend le même résultat (rien, toute la longueur).
	 */
	@GameTest(environment = CAMERA_PERF, maxTicks = 1500)
	public void scanCost(GameTestHelper helper) {
		net.minecraft.server.level.ServerLevel end = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
		helper.assertTrue(end != null && com.spacecraft.space.SpaceRules.isSpaceLike(end), "End en tranche");
		BlockPos column = new BlockPos(-6000, 200, -6000);
		CameraGameTests.force(end, column, true);
		ShipEntity ship = ShipEntity.create(end, CameraGameTests.rigStorage(), column);
		helper.assertTrue(end.addFreshEntity(ship), "vaisseau de la caméra ajouté");
		RemoteControlGameTests.charge(helper, ship, CameraGameTests.BATTERY);
		List<ShipEntity> others = new ArrayList<>();
		List<net.minecraft.world.entity.Entity> stands = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(whileLoading(() -> helper.assertTrue(TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS,
				com.spacecraft.content.blockentity.ship.CameraBlockEntity.class).isPowered(), "caméra alimentée")))
			.thenExecute(() -> {
				var camera = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
				Vec3 eye = camera.eyeWorld();
				Vec3 forward = camera.forwardWorld();
				helper.assertTrue(eye != null && forward != null && forward.x > 0.99, "caméra vers l'est : " + forward);
				// Voisins dans les chunks forcés : vaisseaux 6 m sous le rayon, porte-armures 3 m au-dessus, le long des 20 premiers mètres.
				for (int i = 0; i < SCAN_SHIPS; i++) {
					ShipBlockStorage storage = new ShipBlockStorage();
					storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					ShipEntity other = ShipEntity.create(end, storage, BlockPos.containing(eye.add(2.0 + 1.5 * i, -6.0, (i % 3) - 1.0)));
					helper.assertTrue(end.addFreshEntity(other), "vaisseau voisin ajouté");
					others.add(other);
				}
				for (int i = 0; i < SCAN_STANDS; i++) {
					net.minecraft.world.entity.decoration.ArmorStand stand = EntityTypes.ARMOR_STAND.create(end, EntitySpawnReason.COMMAND);
					helper.assertTrue(stand != null, "porte-armure créé");
					stand.setNoGravity(true);
					stand.snapTo(eye.x + 1.0 + 0.5 * i, eye.y + 3.0, eye.z + (i % 5) - 2.0, 0.0F, 0.0F);
					helper.assertTrue(end.addFreshEntity(stand), "porte-armure ajouté");
					stands.add(stand);
				}
			})
			.thenExecuteAfter(2, () -> {
				try {
					var camera = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
					var context = camera.gridContext();
					helper.assertTrue(context != null, "caméra dans sa grille");
					Vec3 eye = camera.eyeWorld();
					Vec3 forward = camera.forwardWorld();
					long gameTime = end.getGameTime();
					com.spacecraft.remote.camera.ScanResult first = null;
					for (int i = 0; i < SCAN_WARMUP; i++) {
						first = com.spacecraft.remote.camera.CameraScan.cast(end, context, camera, eye, forward, 2000.0, null, gameTime);
					}
					helper.assertTrue(first != null && first.kind() == com.spacecraft.remote.camera.ScanResult.Kind.NONE && !first.unloaded()
						&& Math.abs(first.distance() - 2000.0) < 1.0e-6, "rien sur 2 km : " + first);
					long[] samples = new long[SCAN_SAMPLES];
					for (int i = 0; i < SCAN_SAMPLES; i++) {
						long started = System.nanoTime();
						com.spacecraft.remote.camera.CameraScan.cast(end, context, camera, eye, forward, 2000.0, null, gameTime);
						samples[i] = System.nanoTime() - started;
					}
					long median = median(samples);
					long[] sorted = samples.clone();
					Arrays.sort(sorted);
					int sections = com.spacecraft.remote.camera.WorldClip.lastSections();
					camera.setScanCharge(2000.0);
					var outcome = com.spacecraft.remote.camera.CameraScan.scan(camera, 2000.0, null);
					helper.assertTrue(outcome.act() && outcome.result().kind() == com.spacecraft.remote.camera.ScanResult.Kind.NONE
						&& Math.abs(outcome.result().range() - 2000.0) < 1.0e-6, "balayage de la caméra : " + outcome);
					SpaceCraft.LOGGER.info("[Remote] balayage de 2 km dans l'espace ({} vaisseaux et {} porte-armures voisins, {} sections lues) : {} µs "
							+ "(médiane de {} balayages), meilleur {} µs, pire {} µs (borne {} µs)", SCAN_SHIPS, SCAN_STANDS, sections, micros(median),
						SCAN_SAMPLES, micros(sorted[0]), micros(sorted[sorted.length - 1]), micros(SCAN_BOUND_NANOS));
					helper.assertTrue(median <= SCAN_BOUND_NANOS, "coût d'un balayage de 2 km : " + micros(median) + " µs (borne "
						+ micros(SCAN_BOUND_NANOS) + " µs)");
				} finally {
					others.forEach(ShipEntity::discard);
					stands.forEach(net.minecraft.world.entity.Entity::discard);
					ship.discard();
					CameraGameTests.force(end, column, false);
				}
			})
			.thenSucceed();
	}

	/** Ligne de blocs sans collision (lumière de niveau 0) le long du rayon dans l'overworld (m). */
	private static final int LINE_LENGTH = 320;
	/** Distance de la cible, au-delà de la ligne (m). */
	private static final int LINE_TARGET = 340;
	/** Longueur balayée dans l'overworld (m) : la cible est touchée avant le bout. */
	private static final double LINE_SCAN = 360.0;
	/** Bloc de petits conteneurs derrière la caméra : 20 × 10 × 15 = 3 000 block entities dans la construction. */
	private static final int LINE_X = 20;
	private static final int LINE_Y = 10;
	private static final int LINE_Z = 15;

	/**
	 * Revue du lot 6 (I-2) : coût d'un balayage de {@value #LINE_SCAN} m dans l'overworld, chunks forcés, le long d'une ligne de
	 * {@value #LINE_LENGTH} blocs sans collision (lumière de niveau 0 : chaque bloc du rayon est lu), jusqu'à un vaisseau verrouillé à
	 * {@value #LINE_TARGET} m, depuis une construction de {@value #LINE_X} × {@value #LINE_Y} × {@value #LINE_Z} conteneurs (3 000 block
	 * entities). Mesuré : construction résolue ({@code ConstructResolver#contexts}, revue du lot 6B, M-i), rayon ({@code CameraScan#cast})
	 * et prolongation des verrous ({@code CameraScan#refreshLocks} : caméra et commande à distance), ensemble. Borne : {@value CameraScan#MAX_PER_TICK} balayages par tick (plafond du serveur, extrapolation
	 * linéaire du coût retenu sur {@value #SCAN_LOTS} lots, {@link CostLots#cost}) sous la même borne de 0,3 ms que le balayage de 2 km
	 * dans l'espace.
	 */
	@GameTest(environment = CAMERA_PERF_OVERWORLD, maxTicks = 1500)
	public void overworldScanCost(GameTestHelper helper) {
		net.minecraft.server.level.ServerLevel level = helper.getLevel();
		helper.assertTrue(!com.spacecraft.space.SpaceRules.isSpaceLike(level), "overworld hors tranche");
		BlockPos column = new BlockPos(8000, 100, -8000);
		net.minecraft.world.level.ChunkPos home = net.minecraft.world.level.ChunkPos.containing(column);
		int lastChunk = net.minecraft.world.level.ChunkPos.containing(column.offset(LINE_TARGET + 24, 0, 0)).x();
		forceRow(level, home, lastChunk, true);
		ShipBlockStorage storage = CameraGameTests.rigStorage();
		TopologyTests.box(storage, new BlockPos(-LINE_X, 0, -5), new BlockPos(-1, LINE_Y - 1, LINE_Z - 6),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, column);
		helper.assertTrue(level.addFreshEntity(ship), "vaisseau de la caméra ajouté");
		RemoteControlGameTests.charge(helper, ship, CameraGameTests.BATTERY);
		// Ligne sur l'axe du rayon (œil au centre des cases y + 1, z + 1), de x + 3 à x + 3 + LINE_LENGTH − 1.
		List<BlockPos> line = new ArrayList<>();
		net.minecraft.world.level.block.state.BlockState light = Blocks.LIGHT.defaultBlockState()
			.setValue(net.minecraft.world.level.block.LightBlock.LEVEL, 0);
		for (int i = 0; i < LINE_LENGTH; i++) {
			BlockPos pos = column.offset(3 + i, 1, 1);
			level.setBlock(pos, light, net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
			line.add(pos);
		}
		ShipBlockStorage targetStorage = new ShipBlockStorage();
		TopologyTests.box(targetStorage, BlockPos.ZERO, new BlockPos(1, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity target = ShipEntity.create(level, targetStorage, column.offset(LINE_TARGET, 0, 0));
		helper.assertTrue(level.addFreshEntity(target), "vaisseau cible ajouté");
		// Rendu quoi qu'il arrive (attente échouée comprise) : vaisseaux, ligne, chunks forcés.
		TestCleanups.always(helper, () -> {
			target.discard();
			ship.discard();
			for (BlockPos pos : line) {
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
			}
			forceRow(level, home, lastChunk, false);
		});
		helper.startSequence()
			.thenWaitUntil(whileLoading(() -> helper.assertTrue(TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS,
				com.spacecraft.content.blockentity.ship.CameraBlockEntity.class).isPowered(), "caméra alimentée")))
			// Cible connue des recherches de vaisseaux (ajoutée dans un chunk tout juste forcé) : le rayon la touche.
			.thenWaitUntil(whileLoading(() -> {
				var camera = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
				var seen = com.spacecraft.remote.camera.CameraScan.cast(level, camera.gridContext(), camera, camera.eyeWorld(), camera.forwardWorld(),
					LINE_SCAN, null, level.getGameTime());
				helper.assertTrue(seen.kind() == com.spacecraft.remote.camera.ScanResult.Kind.SHIP, "cible pas encore vue : " + seen);
			}))
			// Chauffe sur plusieurs ticks : construction résolue et rayon, comme mesurés (sans verrou : posés au tick de la mesure).
			.thenExecuteFor(SCAN_WARMUP_TICKS, () -> {
				var camera = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
				var context = camera.gridContext();
				helper.assertTrue(context != null, "caméra dans sa grille");
				for (int i = 0; i < SCAN_WARMUP; i++) {
					com.spacecraft.remote.camera.CameraScan.cast(level, com.spacecraft.logic.ConstructResolver.contexts(context), context, camera,
						camera.eyeWorld(), camera.forwardWorld(), LINE_SCAN, null, level.getGameTime());
				}
			})
			.thenExecute(() -> {
				var camera = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
				var remote = TopologyTests.hosted(helper, ship, CameraGameTests.REMOTE, RemoteControlBlockEntity.class);
				var context = camera.gridContext();
				helper.assertTrue(context != null, "caméra dans sa grille");
				int blockEntities = context.grid().blockEntities().size();
				helper.assertTrue(blockEntities >= LINE_X * LINE_Y * LINE_Z, "block entities de la construction : " + blockEntities);
				Vec3 eye = camera.eyeWorld();
				Vec3 forward = camera.forwardWorld();
				helper.assertTrue(eye != null && forward != null && forward.x > 0.99, "caméra vers l'est : " + forward);
				long gameTime = level.getGameTime();
				com.spacecraft.remote.camera.TargetLock lock = com.spacecraft.remote.camera.TargetLock.ship(target.getUUID(),
					target.getWorldBounds().getCenter(), level.dimension(), gameTime);
				camera.setLock(lock);
				remote.setTargetLock(lock);
				long rebuilds = com.spacecraft.remote.camera.CameraScan.controlRebuilds();
				com.spacecraft.remote.camera.ScanResult first = null;
				for (int i = 0; i < SCAN_WARMUP; i++) {
					List<com.spacecraft.grid.GridContext> members = com.spacecraft.logic.ConstructResolver.contexts(context);
					first = com.spacecraft.remote.camera.CameraScan.cast(level, members, context, camera, eye, forward, LINE_SCAN, null, gameTime);
					com.spacecraft.remote.camera.CameraScan.refreshLocks(level, members, camera, first, gameTime);
				}
				helper.assertTrue(first != null && first.kind() == com.spacecraft.remote.camera.ScanResult.Kind.SHIP
					&& first.target().equals(java.util.Optional.of(target.getUUID())) && !first.unloaded(),
					"cible touchée au bout de la ligne : " + first);
				helper.assertTrue(first.distance() > LINE_LENGTH, "ligne traversée : " + first);
				long[] samples = new long[SCAN_LOTS * SCAN_SAMPLES];
				long[] rays = new long[SCAN_LOTS * SCAN_SAMPLES];
				CostLots lots = new CostLots(SCAN_LOTS, SCAN_SAMPLES);
				for (int i = 0; i < samples.length; i++) {
					long started = System.nanoTime();
					// Construction de la caméra résolue dans la mesure, comme à chaque balayage (revue du lot 6B, M-i).
					List<com.spacecraft.grid.GridContext> members = com.spacecraft.logic.ConstructResolver.contexts(context);
					var result = com.spacecraft.remote.camera.CameraScan.cast(level, members, context, camera, eye, forward, LINE_SCAN, null,
						gameTime);
					long cast = System.nanoTime();
					com.spacecraft.remote.camera.CameraScan.refreshLocks(level, members, camera, result, gameTime);
					samples[i] = System.nanoTime() - started;
					rays[i] = cast - started;
					lots.add(samples[i]);
				}
				long cost = lots.cost();
				long rayMedian = median(rays);
				long[] sorted = samples.clone();
				Arrays.sort(sorted);
				int sections = com.spacecraft.remote.camera.WorldClip.lastSections();
				long rebuilt = com.spacecraft.remote.camera.CameraScan.controlRebuilds() - rebuilds;
				helper.assertTrue(rebuilt <= 1, "liste des commandes refaite " + rebuilt + " fois dans le tick");
				helper.assertTrue(camera.rawLock() != null && remote.rawTargetLock() != null && remote.rawTargetLock().sameTarget(lock),
					"verrous prolongés : " + camera.rawLock() + ", " + remote.rawTargetLock());
				long perTick = cost * com.spacecraft.remote.camera.CameraScan.MAX_PER_TICK;
				SpaceCraft.LOGGER.info("[Remote] balayage de {} m dans l'overworld ({} blocs sans collision, {} block entities, {} sections lues) : "
						+ "{} µs rayon et verrous (médianes des lots de {} balayages : {}), {} µs de rayon en médiane, meilleur {} µs, pire {} µs ; "
						+ "{} par tick : {} µs (borne {} µs)",
					(int) LINE_SCAN, LINE_LENGTH, blockEntities, sections, micros(cost), SCAN_SAMPLES, lots.medians(), micros(rayMedian),
					micros(sorted[0]), micros(sorted[sorted.length - 1]), com.spacecraft.remote.camera.CameraScan.MAX_PER_TICK, micros(perTick),
					micros(SCAN_BOUND_NANOS));
				helper.assertTrue(perTick <= SCAN_BOUND_NANOS, com.spacecraft.remote.camera.CameraScan.MAX_PER_TICK
					+ " balayages de " + (int) LINE_SCAN + " m dans l'overworld : " + micros(perTick) + " µs (borne " + micros(SCAN_BOUND_NANOS) + " µs)");
			})
			.thenSucceed();
	}

	/** Force (ou rend) les chunks de {@code home.x − 2} à {@code lastX}, sur trois rangées autour de {@code home.z} (générés tout de suite). */
	// --- Lot 8 : balayages et verrouillages en GS ---------------------------------------------------------------------

	/**
	 * Lot seul des balayages lancés en GS : End en tranche, gravité coupée, programmateur sans garde-fou temps réel ; les balayages du
	 * serveur pris à chaque tick mesuré.
	 */
	private static final String CAMERA_GS_PERF = "spacecraft-test:camera_gs_perf";
	/**
	 * Programmes de chaque vaisseau du banc (un tick sur deux balayage, l'autre verrouillage) : plus que la part d'un propriétaire
	 * d'automatismes ({@value com.spacecraft.remote.camera.CameraScan#MAX_AUTOMATED_PER_OWNER} par tick).
	 */
	private static final int GS_PROGRAMS = 5;
	/** Vaisseaux du banc, chacun d'un propriétaire : ensemble, la part de tous les automatismes. */
	private static final int GS_SHIPS = 2;
	/** Ticks de chauffe du chemin réel (programmes, actions, rayons), puis ticks mesurés (moitié balayages, moitié verrouillages). */
	private static final int GS_WARMUP_TICKS = 300;
	private static final int GS_SAMPLE_TICKS = 200;
	/** Colonne du banc dans l'End (chunks forcés autour), à l'écart de celle de {@link #scanCost}. */
	private static final BlockPos GS_COLUMN = new BlockPos(-6200, 200, -6000);
	/** Écart entre les vaisseaux du banc (z). */
	private static final int GS_SHIP_GAP = 3;
	/** Cible des verrouillages : pilier d'armure à 20 m à l'est des caméras qui verrouillent. */
	private static final int GS_PILLAR_GAP = 20;

	/**
	 * Lot 8 : coût d'un balayage et d'un verrouillage lancés en GS, tout le chemin réel compris (programmateur, interprète, refus du
	 * moment, action, rayon, verrou copié dans la commande). {@value #GS_SHIPS} vaisseaux de l'End, chacun d'un propriétaire, portent
	 * chacun {@value #GS_PROGRAMS} blocs programmables lancés à chaque tick ({@code TICK_1}) et deux caméras par programme : à l'ouest,
	 * vers 2 km de vide non chargé (balayage {@code scan}, les ticks pairs) ; à l'est, vers un pilier d'un autre propriétaire à
	 * {@value #GS_PILLAR_GAP} m (verrouillage {@code lock} de 2 km, les ticks impairs, copié dans la commande à distance du vaisseau). La
	 * charge des caméras est remise à 2 km à chaque tick (chaque action est un balayage de 2 km). Places du plafond (revue du lot 8, I-1) :
	 * exactement {@value com.spacecraft.remote.camera.CameraScan#MAX_AUTOMATED_PER_OWNER} actions faites par vaisseau et par tick, soit
	 * {@value com.spacecraft.remote.camera.CameraScan#MAX_AUTOMATED_PER_TICK} pour tous les automatismes, les autres refusées. Coût par
	 * action : tick du programmateur ({@code ProgramScheduler#lastTickNanos}, les refusées comprises) divisé par les actions faites ;
	 * médianes de {@value #GS_SAMPLE_TICKS} / 2 ticks de chaque sorte après {@value #GS_WARMUP_TICKS} ticks de chauffe, sous la borne
	 * d'un balayage de 2 km de {@link #scanCost} (0,3 ms).
	 */
	@GameTest(environment = CAMERA_GS_PERF, maxTicks = 1500)
	public void gsScanAndLockCost(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
		helper.assertTrue(end != null && com.spacecraft.space.SpaceRules.isSpaceLike(end), "End en tranche");
		CameraGameTests.force(end, GS_COLUMN, true);
		long started = end.getGameTime();
		List<ShipEntity> ships = new ArrayList<>();
		for (int s = 0; s < GS_SHIPS; s++) {
			ShipEntity ship = gsBenchShip(helper, end, GS_COLUMN.offset(0, 0, s * GS_SHIP_GAP), "gs-bench-" + s);
			ships.add(ship);
		}
		ShipBlockStorage pillarBlocks = new ShipBlockStorage();
		TopologyTests.box(pillarBlocks, BlockPos.ZERO, new BlockPos(0, GS_PROGRAMS - 1, GS_SHIPS * GS_SHIP_GAP), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity pillar = ShipEntity.create(end, pillarBlocks, GS_COLUMN.offset(1 + GS_PILLAR_GAP, 1, -1));
		pillar.setOwner(UUID.randomUUID(), "gs-target");
		helper.assertTrue(end.addFreshEntity(pillar), "pilier ajouté");
		TestCleanups.always(helper, () -> {
			for (ShipEntity ship : ships) {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
			if (!pillar.isRemoved()) {
				pillar.discard();
			}
			CameraGameTests.force(end, GS_COLUMN, false);
		});
		// Caméras de chaque vaisseau (ouest puis est, par programme), et programmes.
		List<List<com.spacecraft.content.blockentity.ship.CameraBlockEntity>> cameras = new ArrayList<>();
		List<com.spacecraft.logic.program.ProgrammableBlockEntity> programs = new ArrayList<>();
		long[] scanTicks = new long[GS_SAMPLE_TICKS];
		long[] lockTicks = new long[GS_SAMPLE_TICKS];
		int[] counts = new int[2];
		int[] seen = {0};
		int[] runsBefore = {0};
		long[] lastSeen = {Long.MIN_VALUE};
		String[] badCap = {null};
		helper.startSequence()
			.thenWaitUntil(whileLoading(() -> {
				for (ShipEntity ship : ships) {
					for (int i = 0; i < GS_PROGRAMS; i++) {
						int y = i + 1;
						helper.assertTrue(TopologyTests.hosted(helper, ship, new BlockPos(-1, y, 0),
							com.spacecraft.content.blockentity.ship.CameraBlockEntity.class).isPowered()
							&& TopologyTests.hosted(helper, ship, new BlockPos(1, y, 0), com.spacecraft.content.blockentity.ship.CameraBlockEntity.class).isPowered()
							&& TopologyTests.hosted(helper, ship, new BlockPos(0, y, 1), com.spacecraft.logic.program.ProgrammableBlockEntity.class).isPowered(),
							"banc alimenté (vaisseau " + ship.getName().getString() + ", rang " + y + ", " + ship.position() + ", retiré "
								+ ship.isRemoved() + ")");
					}
				}
			}))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[Remote] banc GS alimenté après {} ticks", end.getGameTime() - started);
				for (ShipEntity ship : ships) {
					List<com.spacecraft.content.blockentity.ship.CameraBlockEntity> own = new ArrayList<>();
					for (int i = 0; i < GS_PROGRAMS; i++) {
						int y = i + 1;
						var west = TopologyTests.hosted(helper, ship, new BlockPos(-1, y, 0), com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
						var east = TopologyTests.hosted(helper, ship, new BlockPos(1, y, 0), com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
						west.setCustomName("Ouest" + i);
						east.setCustomName("Est" + i);
						own.add(west);
						own.add(east);
						var program = TopologyTests.hosted(helper, ship, new BlockPos(0, y, 1), com.spacecraft.logic.program.ProgrammableBlockEntity.class);
						var error = program.setSource("""
							if tick() %% 2 == 0 then
							  act(block("Ouest%d"), "scan", 2000)
							else
							  act(block("Est%d"), "lock", 2000)
							end
							""".formatted(i, i));
						helper.assertTrue(error == null, "programme du banc refusé : " + error);
						program.setFrequency(com.spacecraft.logic.program.ProgrammableBlockEntity.Frequency.TICK_1);
						programs.add(program);
					}
					cameras.add(own);
				}
				helper.onEachTick(() -> {
					// Chaque action est un balayage de 2 km : charge remise avant le passage du programmateur (fin du tick).
					long latest = Long.MIN_VALUE;
					for (var own : cameras) {
						for (var camera : own) {
							camera.setScanCharge(2000.0);
							latest = Math.max(latest, camera.lastScanTick());
						}
					}
					// Programmes du banc lancés au tick précédent (ceux d'un autre lot ne comptent pas).
					int launched = -runsBefore[0];
					for (var program : programs) {
						launched += program.runs();
					}
					runsBefore[0] += launched;
					if (latest == Long.MIN_VALUE || latest < 0 || latest == lastSeen[0]) {
						return;
					}
					lastSeen[0] = latest;
					int done = 0;
					int[] perShip = new int[GS_SHIPS];
					for (int s = 0; s < GS_SHIPS; s++) {
						for (var camera : cameras.get(s)) {
							if (camera.lastScanTick() == latest) {
								perShip[s]++;
								done++;
							}
						}
					}
					seen[0]++;
					if (seen[0] <= GS_WARMUP_TICKS) {
						return;
					}
					// Programmateur sans garde-fou temps réel (coupé par le lot : une pause de la JVM de plus de 5 ms reporterait la fin des
					// programmes au tick suivant), programmes de quelques instructions : les dix passent à chaque tick ; deux actions faites
					// par propriétaire (sa part), quatre en tout (celle des automatismes), les autres refusées.
					if (launched != GS_SHIPS * GS_PROGRAMS && badCap[0] == null) {
						badCap[0] = launched + " programmes lancés sur " + GS_SHIPS * GS_PROGRAMS + " au tick " + latest + ", actions par vaisseau "
							+ Arrays.toString(perShip);
					}
					for (int s = 0; s < GS_SHIPS && badCap[0] == null; s++) {
						if (perShip[s] != com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_OWNER) {
							badCap[0] = "vaisseau " + s + " : " + perShip[s] + " actions au tick " + latest;
						}
					}
					int kind = Math.floorMod(latest, 2L) == 0L ? 0 : 1;
					long[] target = kind == 0 ? scanTicks : lockTicks;
					if (counts[kind] < target.length && done > 0) {
						target[counts[kind]++] = com.spacecraft.logic.program.ProgramScheduler.lastTickNanos / done;
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(counts[0] >= GS_SAMPLE_TICKS / 2 && counts[1] >= GS_SAMPLE_TICKS / 2,
				"ticks mesurés : " + counts[0] + " balayages, " + counts[1] + " verrouillages (" + seen[0] + " vus)"))
			.thenExecute(() -> {
				for (var program : programs) {
					program.setFrequency(com.spacecraft.logic.program.ProgrammableBlockEntity.Frequency.NONE);
				}
				helper.assertTrue(badCap[0] == null, "part du plafond par propriétaire (attendu "
					+ com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_OWNER + " par vaisseau) : " + badCap[0]);
				helper.assertValueEqual(GS_SHIPS * com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_OWNER,
					com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_TICK, "le banc remplit la part des automatismes");
				for (var program : programs) {
					helper.assertTrue(program.error() == null, "erreur d'un programme du banc : " + program.error());
				}
				for (int s = 0; s < GS_SHIPS; s++) {
					// Caméras dans la part du vaisseau (l'ordre des programmes n'est pas fixé) : les balayages à l'ouest n'ont rien touché sur
					// 2 km, les verrous à l'est sont le pilier, copié dans la commande.
					var remote = TopologyTests.hosted(helper, ships.get(s), BlockPos.ZERO, RemoteControlBlockEntity.class);
					int westScanned = 0;
					int eastLocked = 0;
					for (int i = 0; i < cameras.get(s).size(); i += 2) {
						var west = cameras.get(s).get(i);
						var east = cameras.get(s).get(i + 1);
						if (west.lastScan().tick() >= 0L) {
							westScanned++;
							helper.assertTrue(west.lastScan().kind() == com.spacecraft.remote.camera.ScanResult.Kind.NONE, "rien à l'ouest : "
								+ west.lastScan());
							helper.assertTrue(Math.abs(west.lastScan().range() - 2000.0) < 1.0e-6, "balayage de 2 km : " + west.lastScan().range());
						}
						if (east.rawLock() != null) {
							eastLocked++;
							helper.assertTrue(east.rawLock().ship().equals(Optional.of(pillar.getUUID())), "pilier verrouillé par le vaisseau " + s
								+ " : " + east.rawLock());
						}
					}
					helper.assertTrue(westScanned > 0 && eastLocked > 0, "vaisseau " + s + " : " + westScanned + " balayages, " + eastLocked
						+ " verrous");
					helper.assertTrue(remote.rawTargetLock() != null && remote.rawTargetLock().ship().equals(Optional.of(pillar.getUUID())),
						"verrou copié dans la commande du vaisseau " + s + " : " + remote.rawTargetLock());
				}
				long[] scans = Arrays.copyOf(scanTicks, counts[0]);
				long[] locks = Arrays.copyOf(lockTicks, counts[1]);
				long scanMedian = median(scans);
				long lockMedian = median(locks);
				Arrays.sort(scans);
				Arrays.sort(locks);
				SpaceCraft.LOGGER.info("[Remote] GS : {} actions par tick ({} par propriétaire) sur {} programmes ; balayage de 2 km {} µs par action "
						+ "(médiane de {} ticks, meilleur {} µs, pire {} µs) ; verrouillage {} µs (médiane de {} ticks, meilleur {} µs, pire {} µs) ; "
						+ "borne {} µs", com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_TICK,
					com.spacecraft.remote.camera.CameraScan.MAX_AUTOMATED_PER_OWNER, GS_SHIPS * GS_PROGRAMS, micros(scanMedian), scans.length,
					micros(scans[0]), micros(scans[scans.length - 1]), micros(lockMedian), locks.length, micros(locks[0]),
					micros(locks[locks.length - 1]), micros(SCAN_BOUND_NANOS));
				helper.assertTrue(scanMedian <= SCAN_BOUND_NANOS, "balayage GS de 2 km : " + micros(scanMedian) + " µs (borne "
					+ micros(SCAN_BOUND_NANOS) + " µs)");
				helper.assertTrue(lockMedian <= SCAN_BOUND_NANOS, "verrouillage GS : " + micros(lockMedian) + " µs (borne "
					+ micros(SCAN_BOUND_NANOS) + " µs)");
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau du banc GS, de propriétaire {@code ownerName} : commande à distance à l'origine, colonne d'armure, {@value #GS_PROGRAMS}
	 * caméras à l'ouest et autant à l'est, un bloc programmable par étage, deux batteries chargées.
	 */
	private static ShipEntity gsBenchShip(GameTestHelper helper, ServerLevel end, BlockPos at, String ownerName) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, BlockPos.ZERO, ShapeOrientation.EAST_UP);
		for (int i = 0; i < GS_PROGRAMS; i++) {
			int y = i + 1;
			storage.setBlockState(new BlockPos(0, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			Footprints.put(storage, ModBlocks.CAMERA, new BlockPos(-1, y, 0), ShapeOrientation.WEST_UP);
			Footprints.put(storage, ModBlocks.CAMERA, new BlockPos(1, y, 0), ShapeOrientation.EAST_UP);
			storage.setBlockState(new BlockPos(0, y, 1), ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState()
				.setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		}
		BlockPos batteryA = new BlockPos(0, GS_PROGRAMS + 1, 0);
		BlockPos batteryB = new BlockPos(0, GS_PROGRAMS + 2, 0);
		storage.setBlockState(batteryA, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(batteryB, ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = ShipEntity.create(end, storage, at);
		ship.setOwner(UUID.randomUUID(), ownerName);
		helper.assertTrue(end.addFreshEntity(ship), "vaisseau du banc ajouté");
		RemoteControlGameTests.charge(helper, ship, batteryA);
		RemoteControlGameTests.charge(helper, ship, batteryB);
		return ship;
	}

	// --- Revue du lot 8, I-2 : « attack » répétée sur une grosse station ------------------------------------------------

	/** Lot seul du banc des attaques répétées : tir ami coupé (la station est lue), gravité coupée. */
	private static final String ATTACK_GS_PERF = "spacecraft-test:attack_gs_perf";
	/** Côté du cube de batteries de la station visée : {@value #ATTACK_STATION_SIDE}³ block entities. */
	private static final int ATTACK_STATION_SIDE = 16;
	/** « attack » par lancement : tout le quota d'actions d'un lancement ({@code ProgramSettings#actionsPerRun}). */
	private static final int ATTACK_REPEATS = 64;
	private static final int ATTACK_WARMUP_TICKS = 200;
	private static final int ATTACK_SAMPLE_TICKS = 200;
	/** Coin de la station, au coin d'un chunk de l'End (chunks forcés autour). */
	private static final BlockPos ATTACK_COLUMN = new BlockPos(-6400, 200, -6400);
	/**
	 * Borne d'un lancement de {@value #ATTACK_REPEATS} « attack » (médiane du tick du programmateur), fixée avant la mesure : 0,5 ms,
	 * 1 % d'un tick. Sans verdict gardé, chaque « attack » relirait toute la station (64 lectures de 4 096 block entities, plusieurs
	 * millisecondes) ; avec, une lecture au plus, et les « attack » d'un drone qui attaque déjà rendent faux sans rien relire.
	 */
	private static final long ATTACK_BOUND_NANOS = 500_000L;
	/** Commandes à distance du drone du banc (revue finale, IMP-1) : un cube de 4 × 4 × 4, toutes dans le groupe « RCS ». */
	private static final int ATTACK_CONTROLS = 64;

	/**
	 * Revue du lot 8, I-2, et revue finale, IMP-1 : un programme lance {@value #ATTACK_REPEATS} « attack » par lancement, à chaque tick,
	 * contre une station de {@value #ATTACK_STATION_SIDE}³ batteries posées par un autre joueur (tir ami coupé : son équipage est jugé).
	 * Drone sans propulseur : {@value #ATTACK_CONTROLS} commandes à distance (groupe « RCS », la première nommée « RC »), une batterie,
	 * un bloc programmable ; chaque commande a un verrou fixe sur la station, reposé à chaque phase. Trois phases, l'une après l'autre
	 * (le lot est seul : le programmateur ne mesure que ce programme) :
	 * <ol>
	 *   <li>la même commande, {@value #ATTACK_REPEATS} actions ;</li>
	 *   <li>les {@value #ATTACK_CONTROLS} commandes, une action séparée chacune (le contournement d'IMP-1 : avant, chaque commande
	 *       gardait son propre verdict et relisait la station) ;</li>
	 *   <li>les {@value #ATTACK_CONTROLS} commandes par une seule action de groupe ({@code act(group("RCS"), "attack")}).</li>
	 * </ol>
	 * Le test coupe l'attaque entre deux lancements. Dans chaque phase, chaque lancement engage l'attaque, lit la station une fois au
	 * plus ({@code AutopilotTarget#stationReads}), et le tick du programmateur ({@code ProgramScheduler#lastTickNanos}) reste sous la
	 * même borne {@link #ATTACK_BOUND_NANOS} (médiane de {@value #ATTACK_SAMPLE_TICKS} lancements après {@value #ATTACK_WARMUP_TICKS}
	 * de chauffe). Le coût d'une lecture de la station est relevé à part, pour le journal.
	 */
	@GameTest(environment = ATTACK_GS_PERF, maxTicks = 2400)
	public void attackRepeatedOnLargeStationCost(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
		helper.assertTrue(end != null, "End");
		CameraGameTests.force(end, ATTACK_COLUMN.offset(ATTACK_STATION_SIDE / 2, 0, ATTACK_STATION_SIDE / 2), true);
		UUID stranger = UUID.randomUUID();
		List<BlockPos> placed = new ArrayList<>();
		for (int x = 0; x < ATTACK_STATION_SIDE; x++) {
			for (int y = 0; y < ATTACK_STATION_SIDE; y++) {
				for (int z = 0; z < ATTACK_STATION_SIDE; z++) {
					BlockPos pos = ATTACK_COLUMN.offset(x, y, z);
					end.setBlock(pos, ModBlocks.BATTERY.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
					placed.add(pos);
					if (end.getBlockEntity(pos) instanceof com.spacecraft.content.blockentity.SEBlockEntity battery) {
						battery.setPlacer(stranger, "attack-target");
					}
				}
			}
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		List<BlockPos> controlPositions = new ArrayList<>();
		for (int x = 0; x < 4; x++) {
			for (int y = 0; y < 4; y++) {
				for (int z = 0; z < 4; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					Footprints.put(storage, ModBlocks.REMOTE_CONTROL, pos, ShapeOrientation.EAST_UP);
					controlPositions.add(pos);
				}
			}
		}
		helper.assertValueEqual(controlPositions.size(), ATTACK_CONTROLS, "commandes du drone");
		BlockPos batteryPos = new BlockPos(0, 4, 0);
		BlockPos programPos = new BlockPos(0, 5, 0);
		storage.setBlockState(batteryPos, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(programPos, ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState()
			.setValue(com.spacecraft.content.block.SEBlock.FACING, Direction.NORTH));
		ShipEntity drone = ShipEntity.create(end, storage, ATTACK_COLUMN.offset(-12, 5, 8));
		drone.setOwner(UUID.randomUUID(), "attack-bench");
		helper.assertTrue(end.addFreshEntity(drone), "drone ajouté");
		RemoteControlGameTests.charge(helper, drone, batteryPos);
		TestCleanups.always(helper, () -> {
			if (!drone.isRemoved()) {
				drone.discard();
			}
			for (BlockPos pos : placed) {
				end.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
			}
			CameraGameTests.force(end, ATTACK_COLUMN.offset(ATTACK_STATION_SIDE / 2, 0, ATTACK_STATION_SIDE / 2), false);
		});
		BlockPos aimed = ATTACK_COLUMN.offset(0, 5, 8);
		List<String> labels = List.of("une commande, " + ATTACK_REPEATS + " actions", ATTACK_CONTROLS + " commandes, actions séparées",
			ATTACK_CONTROLS + " commandes, une action de groupe");
		List<String> sources = List.of("""
			var rc = block("RC")
			for i = 1, %d do
			  act(rc, "attack")
			end
			""".formatted(ATTACK_REPEATS), """
			for rc in group("RCS") do
			  act(rc, "attack")
			end
			""", """
			act(group("RCS"), "attack")
			""");
		long[] runTicks = new long[ATTACK_SAMPLE_TICKS];
		long[] medians = new long[labels.size()];
		int[] phase = {-1};
		int[] count = {0};
		int[] seen = {0};
		int[] lastRuns = {-1};
		long[] lastReads = {-1L};
		String[] bad = {null};
		var program = new com.spacecraft.logic.program.ProgrammableBlockEntity[1];
		List<RemoteControlBlockEntity> remotes = new ArrayList<>();
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(whileLoading(() -> {
				var grid = com.spacecraft.grid.staticgrid.StaticGridManager.get(end).gridAt(aimed);
				helper.assertTrue(grid != null && grid.blockEntities().size() == placed.size(), "station pas encore formée");
				remotes.clear();
				for (BlockPos pos : controlPositions) {
					RemoteControlBlockEntity remote = TopologyTests.hosted(helper, drone, pos, RemoteControlBlockEntity.class);
					helper.assertTrue(remote.isPowered(), "commande alimentée");
					remotes.add(remote);
				}
				program[0] = TopologyTests.hosted(helper, drone, programPos, com.spacecraft.logic.program.ProgrammableBlockEntity.class);
				helper.assertTrue(program[0].isPowered(), "programme alimenté");
			}))
			.thenExecute(() -> {
				helper.assertTrue(!com.spacecraft.combat.WeaponSettings.friendlyFire, "tir ami coupé dans ce lot");
				remotes.getFirst().setCustomName("RC");
				for (RemoteControlBlockEntity remote : remotes) {
					helper.assertTrue(remote.addGroup("RCS"), "groupe des commandes");
				}
				helper.onEachTick(() -> {
					if (phase[0] < 0) {
						return;
					}
					// Tick du niveau, avant le programmateur (fin du tick serveur) : relevé du lancement précédent, puis attaque coupée.
					int runs = program[0].runs();
					long reads = com.spacecraft.remote.autopilot.AutopilotTarget.stationReads();
					boolean ran = lastRuns[0] >= 0 && runs == lastRuns[0] + 1;
					if (ran && ++seen[0] > ATTACK_WARMUP_TICKS && count[0] < runTicks.length) {
						if (bad[0] == null && !com.spacecraft.remote.autopilot.AutopilotTarget.attacking(drone)) {
							bad[0] = labels.get(phase[0]) + " : lancement sans attaque engagée au tick " + end.getGameTime();
						}
						if (bad[0] == null && reads - lastReads[0] > 1) {
							bad[0] = labels.get(phase[0]) + " : " + (reads - lastReads[0]) + " lectures de la station pour un lancement";
						}
						runTicks[count[0]++] = com.spacecraft.logic.program.ProgramScheduler.lastTickNanos;
					}
					lastRuns[0] = runs;
					lastReads[0] = reads;
					for (RemoteControlBlockEntity remote : remotes) {
						if (remote.attacking()) {
							remote.stopAutopilot(com.spacecraft.remote.autopilot.AutopilotStop.MANUAL);
						}
					}
				});
			});
		for (int p = 0; p < labels.size(); p++) {
			int index = p;
			sequence = sequence
				.thenExecute(() -> {
					// Verrous reposés à chaque phase (ils durent une minute), compteurs remis à zéro, programme de la phase.
					Vec3 face = new Vec3(aimed.getX(), aimed.getY() + 0.5, aimed.getZ() + 0.5);
					for (RemoteControlBlockEntity remote : remotes) {
						remote.setTargetLock(com.spacecraft.remote.camera.TargetLock.point(face, aimed, end.dimension(), end.getGameTime()));
					}
					var error = program[0].setSource(sources.get(index));
					helper.assertTrue(error == null, "programme du banc refusé (" + labels.get(index) + ") : " + error);
					count[0] = 0;
					seen[0] = 0;
					lastRuns[0] = -1;
					lastReads[0] = -1L;
					phase[0] = index;
					program[0].setFrequency(com.spacecraft.logic.program.ProgrammableBlockEntity.Frequency.TICK_1);
				})
				.thenWaitUntil(() -> helper.assertTrue(count[0] >= ATTACK_SAMPLE_TICKS,
					labels.get(index) + " : lancements mesurés : " + count[0] + " (" + seen[0] + " vus)"))
				.thenExecute(() -> {
					program[0].setFrequency(com.spacecraft.logic.program.ProgrammableBlockEntity.Frequency.NONE);
					phase[0] = -1;
					helper.assertTrue(program[0].error() == null, "erreur du programme du banc (" + labels.get(index) + ") : " + program[0].error());
					helper.assertTrue(bad[0] == null, String.valueOf(bad[0]));
					medians[index] = median(runTicks);
					long[] sorted = runTicks.clone();
					Arrays.sort(sorted);
					SpaceCraft.LOGGER.info("[Remote] « attack » sur une station de {} block entities, {} : {} µs par lancement (médiane de {}, "
							+ "meilleur {} µs, pire {} µs ; borne {} µs)", placed.size(), labels.get(index), micros(medians[index]), sorted.length,
						micros(sorted[0]), micros(sorted[sorted.length - 1]), micros(ATTACK_BOUND_NANOS));
				});
		}
		sequence
			.thenExecute(() -> {
				// Une lecture de la station, à part (ce que chaque « attack » coûterait sans verdict gardé) : poseurs oubliés avant chacune.
				RemoteControlBlockEntity first = remotes.getFirst();
				var lock = first.rawTargetLock();
				helper.assertTrue(lock != null, "verrou de la station");
				long readsBefore = com.spacecraft.remote.autopilot.AutopilotTarget.stationReads();
				long[] vets = new long[200];
				for (int i = 0; i < vets.length; i++) {
					com.spacecraft.remote.autopilot.AutopilotTarget.clear();
					long started = System.nanoTime();
					var verdict = com.spacecraft.remote.autopilot.AutopilotTarget.vet(end, drone, first, lock, drone.owner());
					vets[i] = System.nanoTime() - started;
					helper.assertTrue(verdict == null, "station d'un autre équipage : permise (" + verdict + ")");
				}
				helper.assertValueEqual(com.spacecraft.remote.autopilot.AutopilotTarget.stationReads() - readsBefore, (long) vets.length,
					"une lecture de la station par jugement après oubli");
				long vetMedian = median(vets);
				SpaceCraft.LOGGER.info("[Remote] une lecture de la station de {} block entities : {} µs, soit {} µs pour {} lectures sans verdict gardé",
					placed.size(), micros(vetMedian), micros(vetMedian * ATTACK_REPEATS), ATTACK_REPEATS);
				for (int p = 0; p < labels.size(); p++) {
					helper.assertTrue(medians[p] <= ATTACK_BOUND_NANOS, labels.get(p) + " : " + micros(medians[p]) + " µs par lancement (borne "
						+ micros(ATTACK_BOUND_NANOS) + " µs)");
				}
			})
			.thenSucceed();
	}

	// --- Lot 6B : caméras liées par antenne ------------------------------------------------------------------------

	/** Lot seul du contrôle des vues liées : réglages de {@code camera_link} (gravité coupée, distance de vue 8, protection active). */
	private static final String LINK_PERF = "spacecraft-test:camera_link_perf";
	/**
	 * Mêmes réglages, lot à part pour le banc des vues amarrées : les vues liées sont comptées pour tout le serveur
	 * ({@link CameraViews#lastLinkedCost}), deux bancs de vues dans le même lot mesureraient les vues l'un de l'autre.
	 */
	private static final String LINK_PERF_DOCKED = "spacecraft-test:camera_link_perf_docked";
	/** Mêmes réglages, lots à part pour la liste des caméras et pour l'ouverture : aucun banc ne tourne pendant la mesure d'un autre. */
	private static final String LINK_PERF_LIST = "spacecraft-test:camera_link_perf_list";
	private static final String LINK_PERF_ENTER = "spacecraft-test:camera_link_perf_enter";
	/** Mêmes réglages, lot à part pour le banc des vues amarrées par un porteur (revue du lot 7, I-b). */
	private static final String LINK_PERF_RELAY = "spacecraft-test:camera_link_perf_relay";
	/** Constructions listées et caméras de chacune : 16 × 4 = 64, les deux plafonds de la liste atteints. */
	private static final int LIST_CONSTRUCTIONS = 16;
	private static final int LIST_CAMERAS = 4;
	/** Bloc de petits conteneurs de chaque construction : 10 × 5 × 10 = 500 block entities. */
	private static final int LIST_BOX_X = 10;
	private static final int LIST_BOX_Y = 5;
	private static final int LIST_BOX_Z = 10;
	/** Écart entre deux constructions de la grille 4 × 4 (blocs). */
	private static final int LIST_SPACING = 16;
	/** Listes de chauffe de la série « antennes d'autrui » avant chacun de ses lots. */
	private static final int LIST_WARMUP = 60;
	/** Listes d'un lot, pour chaque série. */
	private static final int LIST_SAMPLES = 101;
	/** Ticks de chauffe (JIT) : un lot de chaque série par tick, comme mesuré, non retenu. */
	private static final int LIST_WARMUP_LOTS = 6;
	/** Lots mesurés, un par tick ({@link CostLots}). */
	private static final int LIST_LOTS = 8;
	/** Borne d'une liste (médiane) : 0,5 ms, constructions inchangées comme avec une construction changée entre deux listes. */
	private static final long LIST_BOUND_NANOS = 500_000L;
	/** Case libre de chaque construction où un conteneur est posé puis retiré (construction changée entre deux listes). */
	private static final BlockPos LIST_TOGGLE = new BlockPos(1, 0, 1);

	/** Construction listée : banc de la caméra, antenne, trois caméras de plus et 500 conteneurs. */
	private static ShipBlockStorage listedStorage() {
		ShipBlockStorage storage = CameraGameTests.rigStorage();
		storage.setBlockState(CameraGameTests.BATTERY.below(), ModBlocks.ANTENNA.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, CameraGameTests.CAMERA_POS.above(), ShapeOrientation.EAST_UP);
		Footprints.put(storage, ModBlocks.CAMERA, CameraGameTests.CAMERA_POS.south(), ShapeOrientation.EAST_UP);
		Footprints.put(storage, ModBlocks.CAMERA, CameraGameTests.CAMERA_POS.south().above(), ShapeOrientation.EAST_UP);
		TopologyTests.box(storage, new BlockPos(-LIST_BOX_X, 0, -4), new BlockPos(-1, LIST_BOX_Y - 1, LIST_BOX_Z - 5),
			ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		return storage;
	}

	/** Antennes d'autrui à portée du corps pour le banc de la liste (revue du lot 6B, I-3). */
	private static final int FOREIGN_ANTENNAS = 240;

	/**
	 * {@value #FOREIGN_ANTENNAS} antennes d'autrui actives dont la portée atteint {@code body}, notées au registre GPS : moitié stations
	 * hors zone d'un autre joueur (poseur retenu), moitié vaisseaux d'autrui non chargés. Leurs clés, à retirer.
	 */
	private static List<GpsEntry.Key> foreignAntennas(ServerLevel level, Vec3 body) {
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		UUID stranger = UUID.randomUUID();
		List<GpsEntry.Key> keys = new ArrayList<>();
		long now = level.getGameTime();
		for (int i = 0; i < FOREIGN_ANTENNAS; i++) {
			double angle = i * 2.0 * Math.PI / FOREIGN_ANTENNAS;
			// Entre 600 et 1 400 m du corps : chunks non chargés, portée de 2 km.
			double distance = 600.0 + (i % 9) * 100.0;
			BlockPos pos = BlockPos.containing(body.x + Math.cos(angle) * distance, 100, body.z + Math.sin(angle) * distance);
			GpsEntry entry = i % 2 == 0
				? new GpsEntry(Optional.empty(), level.dimension(), pos, TransmitterKind.ANTENNA, "Autrui " + i, 2000, true, Vec3.atCenterOf(pos), now)
				: new GpsEntry(Optional.of(UUID.randomUUID()), level.dimension(), new BlockPos(0, 0, i), TransmitterKind.ANTENNA, "Autrui " + i,
					2000, true, Vec3.atCenterOf(pos), now);
			registry.update(entry);
			if (!entry.onShip()) {
				registry.noteStationOwner(entry.key(), stranger, "stranger", null);
			}
			keys.add(entry.key());
		}
		return keys;
	}

	/** Chunks de {@code from} à {@code to} (inclus) forcés, ou rendus. */
	private static void forceRect(ServerLevel level, ChunkPos from, ChunkPos to, boolean force) {
		for (int x = from.x(); x <= to.x(); x++) {
			for (int z = from.z(); z <= to.z(); z++) {
				level.setChunkForced(x, z, force);
				if (force) {
					level.getChunk(x, z);
				}
			}
		}
	}

	/**
	 * Lot 6B : coût d'une liste des caméras ({@link CameraDirectory#list}) pour un corps debout couvert par {@value #LIST_CONSTRUCTIONS}
	 * vaisseaux de l'équipage d'environ 500 block entities chacun, {@value #LIST_CAMERAS} caméras par vaisseau ({@value #LIST_CONSTRUCTIONS}
	 * constructions liées et 64 caméras : les deux plafonds). Mesuré : la liste entière (registre GPS, liaison relue, droits, état),
	 * coût retenu de {@value #LIST_LOTS} lots de {@value #LIST_SAMPLES} listes ({@link CostLots#cost}), un lot de chaque série par tick,
	 * après {@value #LIST_WARMUP_LOTS} ticks de chauffe par le même chemin, borne 0,5 ms, dans tous les cas d'une requête :
	 * constructions inchangées (caméras gardées par grille) ; production (revue du lot 8, I-5 : le cache des antennes des constructions,
	 * vidé à chaque tick sans session ni vue liée, vidé avant chaque liste, qui relit les antennes de toutes les constructions ; les
	 * antennes de chaque grille inchangée sont reprises sans parcourir ses block entities) ; une construction changée
	 * entre deux listes (un conteneur posé ou retiré : seules ses caméras sont refaites) ; toutes refaites (cache des caméras vidé, après
	 * un redémarrage) ; beaucoup d'antennes d'autrui à portée.
	 */
	@GameTest(environment = LINK_PERF_LIST, maxTicks = 600)
	public void cameraListCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Probe viewer = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 6, 1), TestPlayers.uniqueName("lkList"), false);
		BlockPos column = new BlockPos(-8000, 100, 8000);
		ChunkPos from = ChunkPos.containing(column.offset(-LIST_BOX_X - 2, 0, -6));
		ChunkPos to = ChunkPos.containing(column.offset(3 * LIST_SPACING + 4, 0, 3 * LIST_SPACING + LIST_BOX_Z));
		forceRect(level, from, to, true);
		List<ShipEntity> ships = new ArrayList<>();
		Vec3 home = viewer.position();
		// Corps au milieu des vaisseaux, le temps d'une lecture (rendu à sa place dans le même tick : rien n'est chargé autour de lui).
		Vec3 center = Vec3.atCenterOf(column.offset(3 * LIST_SPACING / 2, 8, 3 * LIST_SPACING / 2));
		TestCleanups.always(helper, () -> {
			viewer.snapTo(home.x, home.y, home.z, 0.0F, 0.0F);
			ships.forEach(ShipEntity::discard);
			forceRect(level, from, to, false);
			CameraDirectory.forgetCache();
			ConstructionTests.remove(helper, viewer);
		});
		for (int i = 0; i < LIST_CONSTRUCTIONS; i++) {
			ShipEntity ship = ShipEntity.create(level, listedStorage(), column.offset(LIST_SPACING * (i % 4), 0, LIST_SPACING * (i / 4)));
			ship.setOwner(viewer.getUUID(), viewer.getScoreboardName());
			helper.assertTrue(level.addFreshEntity(ship), "construction " + i + " ajoutée");
			RemoteControlGameTests.charge(helper, ship, CameraGameTests.BATTERY);
			ships.add(ship);
		}
		ListCosts costs = new ListCosts();
		int[] ticks = new int[1];
		helper.startSequence()
			.thenWaitUntil(whileLoading(() -> {
				viewer.snapTo(center.x, center.y, center.z, 0.0F, 0.0F);
				int listed;
				try {
					listed = CameraDirectory.list(viewer).size();
				} finally {
					viewer.snapTo(home.x, home.y, home.z, 0.0F, 0.0F);
				}
				helper.assertValueEqual(listed, LIST_CONSTRUCTIONS * LIST_CAMERAS, "caméras listées (antennes et caméras en marche)");
			}))
			.thenExecuteFor(LIST_WARMUP_LOTS + LIST_LOTS, () -> {
				viewer.snapTo(center.x, center.y, center.z, 0.0F, 0.0F);
				try {
					measureLists(helper, viewer, center, ships, ticks[0]++ < LIST_WARMUP_LOTS ? null : costs);
				} finally {
					viewer.snapTo(home.x, home.y, home.z, 0.0F, 0.0F);
				}
				// Verdict au tick du dernier lot : après un échec, la suite du test passe encore une fois, avec des lots incomplets.
				if (ticks[0] == LIST_WARMUP_LOTS + LIST_LOTS) {
					judgeLists(helper, ships.getFirst(), costs);
				}
			})
			.thenExecute(() -> helper.assertValueEqual(ticks[0], LIST_WARMUP_LOTS + LIST_LOTS, "ticks de mesure de la liste"))
			.thenSucceed();
	}

	/** Verdict de {@link #cameraListCost} : chaque série journalisée, puis chacune sous sa borne. */
	private static void judgeLists(GameTestHelper helper, ShipEntity ship, ListCosts costs) {
		int blockEntities = TopologyTests.hosted(helper, ship, CameraGameTests.CAMERA_POS,
			com.spacecraft.content.blockentity.ship.CameraBlockEntity.class).gridContext().grid().blockEntities().size();
		helper.assertTrue(blockEntities >= LIST_BOX_X * LIST_BOX_Y * LIST_BOX_Z, "block entities d'une construction : " + blockEntities);
		SpaceCraft.LOGGER.info("[Remote] liste des caméras ({} constructions de {} block entities, {} caméras), {} lots de {} listes (borne {} µs pour "
			+ "chacune) :", LIST_CONSTRUCTIONS, blockEntities, LIST_CONSTRUCTIONS * LIST_CAMERAS, LIST_LOTS, LIST_SAMPLES, micros(LIST_BOUND_NANOS));
		costs.series().forEach((name, lots) -> SpaceCraft.LOGGER.info("[Remote] liste des caméras, {} : {} µs (médianes des lots : {})", name,
			micros(lots.cost()), lots.medians()));
		costs.series().forEach((name, lots) -> helper.assertTrue(lots.cost() <= LIST_BOUND_NANOS, "coût d'une liste des caméras, " + name + " : "
			+ micros(lots.cost()) + " µs (borne " + micros(LIST_BOUND_NANOS) + " µs ; médianes des lots : " + lots.medians() + ")"));
	}

	/**
	 * Lots de chaque série de {@link #cameraListCost}.
	 */
	private record ListCosts(CostLots warm, CostLots production, CostLots changed, CostLots cold, CostLots crowded) {
		ListCosts() {
			this(new CostLots(LIST_LOTS, LIST_SAMPLES), new CostLots(LIST_LOTS, LIST_SAMPLES), new CostLots(LIST_LOTS, LIST_SAMPLES),
				new CostLots(LIST_LOTS, LIST_SAMPLES), new CostLots(LIST_LOTS, LIST_SAMPLES));
		}

		/** Séries par nom, dans l'ordre des mesures. */
		java.util.Map<String, CostLots> series() {
			java.util.Map<String, CostLots> series = new java.util.LinkedHashMap<>();
			series.put("constructions inchangées", warm);
			series.put("en production (antennes relues, cache des antennes vidé avant chaque liste)", production);
			series.put("une construction changée", changed);
			// Revue du lot 6B, I-5 : le cas froid (après un redémarrage, toutes les constructions refaites) est vérifié lui aussi.
			series.put("toutes les constructions refaites", cold);
			series.put("avec " + FOREIGN_ANTENNAS + " antennes d'autrui", crowded);
			return series;
		}
	}

	/**
	 * Un lot de {@value #LIST_SAMPLES} listes de chaque série, corps {@code viewer} en place ; les vérifications (listes justes, caches
	 * repris ou refaits) sont faites à chaque lot. {@code costs} reçoit les mesures ; null : chauffe, rien n'est retenu.
	 */
	private static void measureLists(GameTestHelper helper, Probe viewer, Vec3 center, List<ShipEntity> ships, @Nullable ListCosts costs) {
		ServerLevel level = helper.getLevel();
		CameraDirectory.forgetCache();
		List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
		Set<UUID> constructions = new HashSet<>();
		for (CameraListPayload.Entry entry : list) {
			helper.assertTrue(entry.loaded() && !entry.local() && entry.ref() instanceof CameraRef.Ship, "caméra liée d'un vaisseau : " + entry);
			constructions.add(((CameraRef.Ship) entry.ref()).ship());
		}
		helper.assertValueEqual(list.size(), LIST_CONSTRUCTIONS * LIST_CAMERAS, "caméras listées");
		helper.assertValueEqual(constructions.size(), LIST_CONSTRUCTIONS, "constructions liées");
		long rebuilds = CameraDirectory.rebuilds();
		for (int i = 0; i < LIST_SAMPLES; i++) {
			long nanos = timedList(viewer);
			if (costs != null) {
				costs.warm().add(nanos);
			}
		}
		helper.assertValueEqual(CameraDirectory.rebuilds() - rebuilds, 0L, "constructions inchangées : rien de refait");
		// Production (revue du lot 8, I-5) : sans session ni vue liée, le cache des antennes est vidé à chaque tick (RemoteSessions, revue
		// du lot 2, M-4) ; une liste demandée relit donc les antennes de toutes les constructions.
		long antennaRebuilds = AntennaLink.rebuilds();
		long gridScans = AntennaLink.gridScans();
		for (int i = 0; i < LIST_SAMPLES; i++) {
			AntennaLink.clearIfAny();
			long nanos = timedList(viewer);
			if (costs != null) {
				costs.production().add(nanos);
			}
		}
		helper.assertTrue(AntennaLink.rebuilds() - antennaRebuilds >= (long) LIST_SAMPLES * LIST_CONSTRUCTIONS,
			"production : antennes relues à chaque liste (" + (AntennaLink.rebuilds() - antennaRebuilds) + ")");
		// Grilles inchangées : leurs antennes, gardées par empreinte, sont reprises sans parcourir leurs block entities.
		helper.assertValueEqual(AntennaLink.gridScans() - gridScans, 0L, "production : aucune grille parcourue");
		for (int i = 0; i < LIST_SAMPLES; i++) {
			// Un conteneur posé ou retiré dans une construction (hors mesure) : l'empreinte de sa grille change.
			ShipEntity ship = ships.get(i % LIST_CONSTRUCTIONS);
			ship.setBlockState(LIST_TOGGLE, ship.getBlockState(LIST_TOGGLE).isAir() ? ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()
				: Blocks.AIR.defaultBlockState());
			long before = CameraDirectory.rebuilds();
			long nanos = timedList(viewer);
			if (costs != null) {
				costs.changed().add(nanos);
			}
			helper.assertValueEqual(CameraDirectory.rebuilds() - before, 1L, "une construction changée : ses caméras seules refaites");
		}
		for (int i = 0; i < LIST_SAMPLES; i++) {
			CameraDirectory.forgetCache();
			long nanos = timedList(viewer);
			if (costs != null) {
				costs.cold().add(nanos);
			}
		}
		// Revue du lot 6B, I-3 : beaucoup d'antennes d'autrui à portée (stations hors zone d'un autre joueur, poseur retenu ; vaisseaux
		// d'autrui) : écartées d'emblée, la liste reste sous la même borne.
		List<GpsEntry.Key> foreign = foreignAntennas(level, center);
		List<CameraListPayload.Entry> crowdedList;
		try {
			for (int i = 0; i < LIST_WARMUP; i++) {
				CameraDirectory.list(viewer);
			}
			for (int i = 0; i < LIST_SAMPLES; i++) {
				long nanos = timedList(viewer);
				if (costs != null) {
					costs.crowded().add(nanos);
				}
			}
			crowdedList = CameraDirectory.list(viewer);
		} finally {
			GpsRegistry registry = GpsRegistry.get(level.getServer());
			foreign.forEach(registry::remove);
		}
		helper.assertValueEqual(crowdedList, list, "antennes d'autrui : même liste, rien d'autrui");
	}

	/** Temps (ns) d'une liste entière des caméras de {@code viewer}. */
	private static long timedList(Probe viewer) {
		long started = System.nanoTime();
		CameraDirectory.list(viewer);
		return System.nanoTime() - started;
	}

	/** Vues liées tenues pendant la mesure du contrôle. */
	private static final int CHECK_VIEWS = 10;
	/** Bases des stations regardées (relatives), séparées par un bloc d'air : une construction chacune. */
	private static final BlockPos[] CHECK_STATIONS = {
		new BlockPos(0, 1, 0), new BlockPos(0, 1, 3), new BlockPos(0, 1, 6), new BlockPos(3, 1, 0), new BlockPos(3, 1, 3),
		new BlockPos(3, 1, 6), new BlockPos(6, 1, 0), new BlockPos(6, 1, 3), new BlockPos(6, 1, 6), new BlockPos(0, 4, 0)
	};
	/** Borne par vue liée et par contrôle de {@value CameraViews#CHECK_TICKS} ticks (ticket tenu à chaque tick compris) : 10 µs. */
	private static final long CHECK_BOUND_NANOS = 10_000L;
	/**
	 * Ticks de chauffe par le chemin réel (revue du lot 6B, M-f : plus de contrôle appelé à part) : les vues tenues tick après tick, le
	 * contrôle entier toutes les {@value CameraViews#CHECK_TICKS} ticks, avant la mesure. Allongée par la revue du lot 7 (I-c), puis à
	 * 3 000 ticks, soit 300 contrôles par vue, dont 75 relectures des droits : le contrôle n'est appelé qu'une fois par vue tous les
	 * {@value CameraViews#CHECK_TICKS} ticks, et le premier banc à passer mesurait encore 19 à 27 µs entre 1 000 et 2 000 ticks, 5 µs
	 * vers 3 000.
	 */
	private static final int CHECK_WARMUP_TICKS = 3000;
	/** Lots de {@value #WINDOWS} fenêtres mesurés ({@link CostLots}) : la JVM recompile encore le contrôle, de loin en loin, après la chauffe. */
	private static final int CHECK_LOTS = 10;
	/** Ticks mesurés. */
	private static final int CHECK_SAMPLES = CHECK_LOTS * WINDOWS * CameraViews.CHECK_TICKS;

	/**
	 * Lot 6B : coût des vues liées ({@link CameraViews#lastLinkedCost}). Sans vue liée, rien n'est mesuré (le tick sort sans vue).
	 * Puis {@value #CHECK_VIEWS} spectateurs debout regardent chacun la caméra de sa station ; coût par vue sommé sur des fenêtres de
	 * {@value CameraViews#CHECK_TICKS} ticks : tout le passage d'une vue liée (revue du lot 6B, I-4 : origine relue, caméra résolue, ticket
	 * tenu à chaque tick, contrôle entier une fois : réglage, droits gardés, propriétaire, liaison, vue, état, état envoyé), coût
	 * retenu de {@value #CHECK_LOTS} lots de {@value #WINDOWS} fenêtres ({@link CostLots#cost}) après {@value #CHECK_WARMUP_TICKS} ticks de
	 * chauffe par le même chemin : borne 10 µs. Vues fermées, la
	 * mesure s'arrête.
	 */
	@GameTest(environment = LINK_PERF, maxTicks = 7000)
	public void linkedViewCheckCost(GameTestHelper helper) {
		List<Probe> viewers = new ArrayList<>();
		List<CameraLinkGameTests.Station> stations = new ArrayList<>();
		long[] idle = new long[1];
		boolean[] done = new boolean[1];
		TestCleanups.always(helper, () -> CameraLinkGameTests.cleanup(helper, viewers));
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertTrue(!CameraViews.hasLinkedViews(), "précondition : aucune vue liée");
				idle[0] = CameraViews.lastLinkedCost().tick();
			})
			.thenExecuteAfter(NO_SESSION_TICKS, () -> {
				helper.assertValueEqual(CameraViews.lastLinkedCost().tick(), idle[0], "sans vue liée : rien de mesuré");
				for (int i = 0; i < CHECK_VIEWS; i++) {
					Probe viewer = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(i % 8, 7, i / 8), TestPlayers.uniqueName("lkChk"), false);
					viewers.add(viewer);
					stations.add(CameraLinkGameTests.station(helper, CHECK_STATIONS[i], viewer, true));
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(stations.stream().allMatch(station -> station.ready(helper)), "stations prêtes"))
			.thenExecute(() -> measureLinkedChecks(helper, viewers, i -> stations.get(i).ref(helper), "caméra de la station, antenne sur sa grille",
				idle, done))
			.thenWaitUntil(() -> helper.assertTrue(done[0] && !CameraViews.hasLinkedViews(), "mesure en cours"))
			.thenExecuteAfter(5, () -> helper.assertValueEqual(CameraViews.lastLinkedCost().tick(), idle[0], "vues fermées : plus rien de mesuré"))
			.thenSucceed();
	}

	/**
	 * Revue du lot 6B, I-4 : même mesure quand l'antenne qui reliait n'est pas sur la grille de la caméra : {@value #CHECK_VIEWS}
	 * vaisseaux, chacun une caméra et une batterie, amarrés par connecteur à une station qui porte l'antenne. L'antenne qui reliait est
	 * relue seule, sans relire la construction : table des liens du niveau inchangée depuis la dernière relecture entière, ou station
	 * reliée directement à la grille de la caméra ({@code ConstructResolver#linkedDirectly}). Aucune relecture entière pendant la mesure
	 * ({@link CameraViews#constructionReads}). Même borne de 10 µs.
	 */
	@GameTest(environment = LINK_PERF_DOCKED, structure = "spacecraft-test:empty_32x10x32", maxTicks = 7000)
	public void linkedViewCheckCostDocked(GameTestHelper helper) {
		measureDockedChecks(helper, false);
	}

	/**
	 * Revue du lot 7, I-b : antenne à deux pas de la caméra, où {@code AntennaLink#linksStill} échoue. {@value #CHECK_VIEWS} chaînes
	 * vaisseau → porteur → station : le vaisseau de la caméra est amarré à un porteur (sans antenne), lui-même amarré à la station qui
	 * porte l'antenne. Relue entière à chaque contrôle, la construction coûtait 19,5 µs par vue (au-dessus de la borne) : la vue garde
	 * la table des liens du niveau de sa dernière relecture entière, et tant qu'elle ne change pas l'antenne reste membre
	 * ({@code AntennaLink#stillActive}) ; la construction n'est relue qu'au premier contrôle et quand un lien change (aucune relecture
	 * entière pendant la mesure, {@link CameraViews#constructionReads}). Même borne de 10 µs.
	 * Lot à part : les vues liées sont comptées pour tout le serveur.
	 */
	@GameTest(environment = LINK_PERF_RELAY, structure = "spacecraft-test:empty_32x10x32", maxTicks = 7000)
	public void linkedViewCheckCostRelayed(GameTestHelper helper) {
		measureDockedChecks(helper, true);
	}

	/**
	 * Bancs des vues liées amarrées : {@value #CHECK_VIEWS} stations (batterie, antenne, connecteur vers l'est), chacune avec le vaisseau
	 * de sa caméra amarré, directement ou ({@code relayed}) par un porteur de deux connecteurs ; puis {@link #measureLinkedChecks}.
	 */
	private static void measureDockedChecks(GameTestHelper helper, boolean relayed) {
		List<Probe> viewers = new ArrayList<>();
		List<ShipEntity> ships = new ArrayList<>();
		List<ShipEntity> carriers = new ArrayList<>();
		List<BlockPos> stationBlocks = new ArrayList<>();
		long[] idle = {CameraViews.lastLinkedCost().tick()};
		ServerLevel level = helper.getLevel();
		BlockPos cameraLocal = new BlockPos(1, 0, 0);
		BlockPos carrierEast = new BlockPos(2, 0, 0);
		TestCleanups.always(helper, () -> {
			CameraLinkGameTests.cleanup(helper, viewers);
			ships.forEach(ShipEntity::discard);
			carriers.forEach(ShipEntity::discard);
			stationBlocks.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_CLIENTS));
		});
		for (int i = 0; i < CHECK_VIEWS; i++) {
			Probe viewer = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(20 + i % 4, 2, 2 + i), TestPlayers.uniqueName(relayed ? "lkRel"
				: "lkDock"), false);
			viewers.add(viewer);
			int z = 1 + 3 * i;
			BlockPos battery = new BlockPos(1, 1, z);
			BlockPos antenna = new BlockPos(1, 2, z);
			BlockPos connector = new BlockPos(2, 1, z);
			helper.setBlock(battery, ModBlocks.BATTERY);
			helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(com.spacecraft.core.definition.BlockDefinitions.BATTERY.capacityMWh());
			helper.setBlock(antenna, ModBlocks.ANTENNA);
			helper.setBlock(connector, DockingTests.connector(Direction.EAST));
			CameraLinkGameTests.own(helper, viewer, battery, antenna);
			stationBlocks.addAll(List.of(helper.absolutePos(battery), helper.absolutePos(antenna), helper.absolutePos(connector)));
			if (relayed) {
				// Porteur : connecteur vers l'ouest (station), armure, connecteur vers l'est (vaisseau de la caméra) ; aucune antenne.
				ShipBlockStorage carrier = DockingTests.blocks(DockingTests.CONNECTOR_B, DockingTests.connector(Direction.WEST),
					new BlockPos(1, 0, 0), DockingTests.armor(), carrierEast, DockingTests.connector(Direction.EAST));
				ShipEntity carrierShip = DockingTests.spawn(helper, carrier, new BlockPos(3, 1, z));
				carrierShip.setOwner(viewer.getUUID(), viewer.getScoreboardName());
				carriers.add(carrierShip);
			}
			ShipBlockStorage storage = DockingTests.blocks(DockingTests.CONNECTOR_B, DockingTests.connector(Direction.WEST));
			Footprints.put(storage, ModBlocks.CAMERA, cameraLocal, ShapeOrientation.EAST_UP);
			storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
			ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(relayed ? 6 : 3, 1, z));
			ship.setOwner(viewer.getUUID(), viewer.getScoreboardName());
			RemoteControlGameTests.charge(helper, ship, new BlockPos(2, 0, 0));
			ships.add(ship);
		}
		boolean[] docked = new boolean[1];
		boolean[] done = new boolean[1];
		String scenario = relayed ? "caméra d'un vaisseau amarré à un porteur, antenne sur la station du porteur"
			: "caméra d'un vaisseau amarré, antenne sur la station";
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (int i = 0; i < CHECK_VIEWS; i++) {
					TransmitterBlockEntity antenna = helper.getBlockEntity(new BlockPos(1, 2, 1 + 3 * i), TransmitterBlockEntity.class);
					helper.assertTrue(antenna.isActive(), "antenne de la station " + i + " pas encore active");
				}
			})
			.thenExecute(() -> {
				com.spacecraft.ship.dock.DockingService docking = DockingTests.docking(helper);
				for (int i = 0; i < CHECK_VIEWS; i++) {
					BlockPos stationConnector = helper.absolutePos(new BlockPos(2, 1, 1 + 3 * i));
					if (relayed) {
						helper.assertValueEqual(docking.lockForTests(null, stationConnector, carriers.get(i), DockingTests.CONNECTOR_B),
							com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "porteur " + i + " amarré à la station");
						helper.assertValueEqual(docking.lockForTests(carriers.get(i), carrierEast, ships.get(i), DockingTests.CONNECTOR_B),
							com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "vaisseau " + i + " amarré au porteur");
					} else {
						helper.assertValueEqual(docking.lockForTests(null, stationConnector, ships.get(i), DockingTests.CONNECTOR_B),
							com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "vaisseau " + i + " amarré");
					}
				}
				docked[0] = true;
			})
			.thenWaitUntil(() -> {
				for (ShipEntity ship : ships) {
					helper.assertTrue(TopologyTests.hosted(helper, ship, cameraLocal, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class)
						.isPowered(), "caméra du vaisseau pas encore alimentée");
				}
			})
			.thenExecute(() -> {
				for (int i = 0; i < CHECK_VIEWS; i++) {
					var camera = TopologyTests.hosted(helper, ships.get(i), cameraLocal, com.spacecraft.content.blockentity.ship.CameraBlockEntity.class);
					AntennaLink.Covering covering = AntennaLink.covering(com.spacecraft.logic.ConstructResolver.contexts(camera.gridContext()),
						viewers.get(i).position(), viewers.get(i));
					helper.assertTrue(covering != null && covering.context().grid() != camera.gridContext().grid(),
						"vaisseau " + i + " relié par l'antenne de la station : " + covering);
					// Amarré directement : l'antenne est à un pas ; par un porteur, à deux (relue seule tant que les liens ne changent pas).
					helper.assertValueEqual(AntennaLink.linksStill(covering, camera.gridContext()), !relayed, "vaisseau " + i + " : antenne à "
						+ (relayed ? "deux pas" : "un pas"));
				}
				measureLinkedChecks(helper, viewers, i -> new CameraRef.Ship(ships.get(i).getUUID(), cameraLocal), scenario, idle, done);
			})
			.thenWaitUntil(() -> helper.assertTrue(docked[0] && done[0] && !CameraViews.hasLinkedViews(), "mesure en cours"))
			.thenExecuteAfter(5, () -> helper.assertValueEqual(CameraViews.lastLinkedCost().tick(), idle[0], "vues fermées : plus rien de mesuré"))
			.thenSucceed();
	}

	/**
	 * Ouvre les vues liées de {@code viewers} (caméra {@code refs.apply(i)}), une par tick (revue du lot 7, I-c : contrôles étalés,
	 * chaque tick en porte, relectures des droits comprises), puis mesure leur coût sur les ticks qui suivent la chauffe
	 * ({@value #CHECK_WARMUP_TICKS} ticks, toutes les vues ouvertes) ; à la fin, vues fermées et borne vérifiée (journal
	 * {@code scenario}). {@code idle} reçoit le dernier tick mesuré à la fermeture, {@code done} passe à vrai. Temps mural ({@code System.nanoTime}) : le temps
	 * processeur du fil ({@code ThreadMXBean#getCurrentThreadCpuTime}) n'avance ici que par pas de 15,625 ms (Windows), il ne mesure
	 * pas des microsecondes.
	 */
	private static void measureLinkedChecks(GameTestHelper helper, List<Probe> viewers, java.util.function.IntFunction<CameraRef> refs,
		String scenario, long[] idle, boolean[] done) {
		int[] opened = new int[1];
		long[] lastTick = {Long.MIN_VALUE};
		int[] seen = new int[1];
		List<long[]> samples = new ArrayList<>();
		long[] readsBefore = {-1L};
		helper.onEachTick(() -> {
			if (done[0]) {
				return;
			}
			if (opened[0] < viewers.size()) {
				int i = opened[0]++;
				CameraRef ref = refs.apply(i);
				helper.assertTrue(CameraLinkGameTests.enter(viewers.get(i), ref), "vue liée " + i + " (" + scenario + ")");
				CameraLinkGameTests.assertLinked(helper, viewers.get(i), ref, CameraViews.Origin.NONE);
				return;
			}
			CameraViews.LinkedCost cost = CameraViews.lastLinkedCost();
			if (cost.tick() == lastTick[0] || cost.views() < viewers.size()) {
				return;
			}
			lastTick[0] = cost.tick();
			if (++seen[0] > CHECK_WARMUP_TICKS && samples.size() < CHECK_SAMPLES) {
				if (samples.isEmpty()) {
					readsBefore[0] = CameraViews.constructionReads();
				}
				samples.add(new long[] {cost.tick(), cost.nanos(), cost.views()});
			}
			if (samples.size() < CHECK_SAMPLES) {
				return;
			}
			done[0] = true;
			// Revue du lot 7, I-b : l'antenne qui reliait est relue seule à chaque contrôle, la construction n'est jamais relue entière
			// pendant la mesure (liens du niveau inchangés), quel que soit le nombre de pas entre la caméra et l'antenne.
			long reads = CameraViews.constructionReads() - readsBefore[0];
			List<Long> perTick = new ArrayList<>();
			List<Long> windows = new ArrayList<>();
			long window = 0L;
			for (int i = 0; i < samples.size(); i++) {
				long[] sample = samples.get(i);
				helper.assertValueEqual((int) sample[2], viewers.size(), "vues liées tenues au tick " + sample[0]);
				long perView = sample[1] / sample[2];
				perTick.add(perView);
				window += perView;
				if ((i + 1) % CameraViews.CHECK_TICKS == 0) {
					windows.add(window);
					window = 0L;
				}
			}
			List<Long> sortedTicks = perTick.stream().sorted().toList();
			CostLots lots = CostLots.of(windows, WINDOWS);
			long retained = lots.cost();
			SpaceCraft.LOGGER.info("[Remote] {} vues liées ({}) : {} µs par vue et par contrôle de {} ticks (tout le passage de la vue à chaque tick ; "
					+ "médianes des lots de {} fenêtres : {}), tick médian {} µs, meilleur {} µs, pire {} µs par vue (borne {} µs)", viewers.size(), scenario,
				micros(retained), CameraViews.CHECK_TICKS, WINDOWS, lots.medians(), micros(sortedTicks.get(sortedTicks.size() / 2)),
				micros(sortedTicks.getFirst()), micros(sortedTicks.getLast()), micros(CHECK_BOUND_NANOS));
			helper.assertValueEqual(reads, 0L, "construction relue entière pendant la mesure (" + scenario + ")");
			for (Probe viewer : viewers) {
				helper.assertTrue(CameraViews.exit(viewer), "vue liée encore ouverte à la fin de la mesure (" + scenario + ")");
			}
			helper.assertTrue(!CameraViews.hasLinkedViews(), "vues liées fermées");
			idle[0] = CameraViews.lastLinkedCost().tick();
			helper.assertTrue(retained <= CHECK_BOUND_NANOS, "coût des vues liées (" + scenario + ") : " + micros(retained)
				+ " µs par vue et par contrôle (borne " + micros(CHECK_BOUND_NANOS) + " µs ; médianes des lots : " + lots.medians() + ")");
		});
	}

	/** Ouvertures de chauffe (JIT), puis mesurées. */
	private static final int ENTER_WARMUP = 40;
	private static final int ENTER_SAMPLES = 51;
	/** Borne d'une ouverture de vue liée côté serveur (médiane, chunks déjà générés) : 1 ms. */
	private static final long ENTER_BOUND_NANOS = 1_000_000L;

	/**
	 * Lot 6B : coût de l'ouverture d'une vue liée côté serveur ({@link CameraViews#enter} : règle de liaison entière, ticket de la vue,
	 * ancre de la vue déportée, état envoyé), chunks déjà générés (station dans la zone du test) ; chaque vue est refermée hors mesure.
	 * Médiane de {@value #ENTER_SAMPLES} ouvertures après {@value #ENTER_WARMUP} de chauffe, borne 1 ms.
	 */
	@GameTest(environment = LINK_PERF_ENTER, maxTicks = 300)
	public void linkedViewEnterCost(GameTestHelper helper) {
		Probe viewer = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(5, 6, 5), TestPlayers.uniqueName("lkEnter"), false);
		CameraLinkGameTests.Station station = CameraLinkGameTests.station(helper, new BlockPos(3, 1, 3), viewer, true);
		TestCleanups.always(helper, () -> CameraLinkGameTests.cleanup(helper, List.of(viewer)));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				CameraRef ref = station.ref(helper);
				for (int i = 0; i < ENTER_WARMUP; i++) {
					CameraViews.Outcome outcome = CameraViews.enter(viewer, ref);
					helper.assertTrue(outcome.act(), "vue liée ouverte : " + outcome);
					helper.assertTrue(CameraViews.exit(viewer), "vue liée fermée");
				}
				long[] samples = new long[ENTER_SAMPLES];
				for (int i = 0; i < ENTER_SAMPLES; i++) {
					long started = System.nanoTime();
					CameraViews.Outcome outcome = CameraViews.enter(viewer, ref);
					samples[i] = System.nanoTime() - started;
					helper.assertTrue(outcome.act() && CameraViews.isLinked(viewer), "vue liée ouverte : " + outcome);
					CameraViews.exit(viewer);
				}
				long median = median(samples);
				long[] sorted = samples.clone();
				Arrays.sort(sorted);
				SpaceCraft.LOGGER.info("[Remote] ouverture d'une vue liée : {} µs (médiane de {} ouvertures), meilleur {} µs, pire {} µs (borne {} µs)",
					micros(median), ENTER_SAMPLES, micros(sorted[0]), micros(sorted[sorted.length - 1]), micros(ENTER_BOUND_NANOS));
				helper.assertTrue(median <= ENTER_BOUND_NANOS, "coût de l'ouverture d'une vue liée : " + micros(median) + " µs (borne "
					+ micros(ENTER_BOUND_NANOS) + " µs)");
				helper.assertTrue(!CameraViews.isViewing(viewer), "vue fermée");
			})
			.thenSucceed();
	}

	private static void forceRow(net.minecraft.server.level.ServerLevel level, net.minecraft.world.level.ChunkPos home, int lastX, boolean force) {
		for (int x = home.x() - 2; x <= lastX; x++) {
			for (int z = home.z() - 1; z <= home.z() + 1; z++) {
				level.setChunkForced(x, z, force);
				if (force) {
					level.getChunk(x, z);
				}
			}
		}
	}

	private static String micros(long nanos) {
		return String.format(Locale.ROOT, "%.2f", nanos / 1000.0);
	}
}
