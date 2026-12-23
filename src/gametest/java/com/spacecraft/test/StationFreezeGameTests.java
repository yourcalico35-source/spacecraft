package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.SpaceCraft;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.test.RemoteViewGameTests.Hold;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.storage.TagValueInput;
import org.jspecify.annotations.Nullable;

/**
 * Station figée hors simulation (revue du lot 6B, BL-1). Une grille statique dont aucun chunk ne simule ses blocs ne résout plus son
 * réseau, comme vanilla ne fait plus rien tiquer : aucun combustible brûlé, aucune batterie qui se vide ou se charge, aucun
 * {@code setChanged} qui reposerait un ticket {@code unknown} à chaque tick (le chunk d'une station à réacteur jointe se décharge de
 * nouveau). Ses blocs gardent leur dernier état résolu (caméra alimentée, antenne active), relu sans rien consommer ; la résolution
 * reprend dès qu'un de ses chunks simule de nouveau.
 *
 * <p>Station à réacteur ({@link #reactorStation}) : petit réacteur (2 × 2 × 2) chargé d'uranium, batterie à moitié chargée (le réacteur
 * la recharge), antenne au-dessus, caméra à l'est (lentille à l'est), posés au nom du spectateur. Zone {@link CameraLinkGameTests#LONE_FAR},
 * hors de la grille des tests ; chaque test est seul dans son lot (une zone lointaine voisine garderait ses chunks).
 */
public class StationFreezeGameTests {
	static final String REACTOR = "spacecraft-test:camera_link_reactor";
	static final String FROZEN = "spacecraft-test:camera_link_frozen_grid";
	static final String POWER_RELOAD = "spacecraft-test:camera_link_power_reload";
	/** Ticks de station figée observés. */
	static final int FROZEN_TICKS = 60;

	/** Station à réacteur : positions relatives. */
	record ReactorStation(BlockPos reactor, BlockPos battery, BlockPos antenna, BlockPos camera) {
		ReactorBlockEntity reactor(GameTestHelper helper) {
			return helper.getBlockEntity(reactor, ReactorBlockEntity.class);
		}

		BatteryBlockEntity battery(GameTestHelper helper) {
			return helper.getBlockEntity(battery, BatteryBlockEntity.class);
		}

		TransmitterBlockEntity transmitter(GameTestHelper helper) {
			return helper.getBlockEntity(antenna, TransmitterBlockEntity.class);
		}

		CameraBlockEntity camera(GameTestHelper helper) {
			return helper.getBlockEntity(camera, CameraBlockEntity.class);
		}

		CameraRef ref(GameTestHelper helper) {
			return new CameraRef.World(helper.getLevel().dimension(), helper.absolutePos(camera));
		}

		CameraRef antennaRef(GameTestHelper helper) {
			return new CameraRef.World(helper.getLevel().dimension(), helper.absolutePos(antenna));
		}

		@Nullable GpsEntry entry(GameTestHelper helper) {
			return GpsRegistry.get(helper.getLevel().getServer()).get(GpsEntry.Key.world(helper.getLevel().dimension(), helper.absolutePos(antenna)));
		}

		/** Réacteur qui débite, batterie qui se recharge, caméra alimentée, antenne active et notée active au registre GPS. */
		boolean running(GameTestHelper helper) {
			GpsEntry entry = entry(helper);
			return reactor(helper).output() > 0.0 && battery(helper).lastFlow() > 0.0 && camera(helper).isPowered()
				&& transmitter(helper).isActive() && entry != null && entry.active();
		}

		/** Aucun bloc de la station ne simule (chunks chargés). */
		boolean frozen(GameTestHelper helper) {
			ServerLevel level = helper.getLevel();
			for (BlockPos pos : List.of(reactor, reactor.offset(1, 1, 1), battery, antenna, camera)) {
				BlockPos absolute = helper.absolutePos(pos);
				if (level.shouldTickBlocksAt(absolute) || level.getChunkSource().getChunkNow(absolute.getX() >> 4, absolute.getZ() >> 4) == null) {
					return false;
				}
			}
			return true;
		}

		/** Combustible et charge : lingots, combustible entamé (MWh), charge de la batterie (MWh). */
		double[] stock(GameTestHelper helper) {
			return new double[] {reactor(helper).ingots(), reactor(helper).fuelMWh(), battery(helper).stored()};
		}

		void clear(GameTestHelper helper) {
			helper.setBlock(camera, Blocks.AIR);
			helper.setBlock(antenna, Blocks.AIR);
			helper.setBlock(battery, Blocks.AIR);
			helper.setBlock(reactor, Blocks.AIR);
		}
	}

	static ReactorStation reactorStation(GameTestHelper helper, BlockPos base, ServerPlayer owner) {
		Footprints.place(helper, ModBlocks.SMALL_REACTOR, base, ShapeOrientation.NORTH_UP);
		helper.getBlockEntity(base, ReactorBlockEntity.class).setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 4));
		BlockPos battery = base.offset(0, 0, 2);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh() / 2.0);
		BlockPos antenna = base.offset(0, 2, 0);
		helper.setBlock(antenna, ModBlocks.ANTENNA);
		BlockPos camera = base.offset(2, 0, 0);
		Footprints.place(helper, ModBlocks.CAMERA, camera, ShapeOrientation.EAST_UP);
		ReactorStation station = new ReactorStation(base, battery, antenna, camera);
		CameraLinkGameTests.own(helper, owner, base, battery, antenna, camera);
		// Blocs du monde hors de la structure du test : retirés quoi qu'il arrive.
		TestCleanups.always(helper, () -> station.clear(helper));
		return station;
	}

	private static String stock(double[] stock) {
		return String.format(Locale.ROOT, "%d lingots, %.9f MWh entamés, batterie %.9f MWh", (int) stock[0], stock[1], stock[2]);
	}

	/**
	 * BL-1 : station à réacteur réellement déchargée, jointe (ticket de préparation : chargement seul), sa caméra regardée puis la vue
	 * fermée : pendant la jointure, la station est figée (uranium et batterie intacts) ; une fois le ticket rendu, son chunk se décharge
	 * de nouveau (avant la correction, le réacteur reposait un ticket {@code unknown} à chaque tick et le chunk restait chargé).
	 */
	@GameTest(environment = REACTOR, maxTicks = 1200)
	public void joinedReactorStationUnloads(GameTestHelper helper) {
		Probe viewer = CameraLinkGameTests.viewer(helper, "frzJoin");
		ServerLevel level = helper.getLevel();
		BlockPos base = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_REACTOR).offset(2, 0, 2);
		Hold hold = new Hold(helper, base);
		ReactorStation[] station = new ReactorStation[1];
		ChunkPos[] chunk = new ChunkPos[1];
		int[] sent = new int[1];
		double[][] joined = new double[1][];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> {
				station[0] = reactorStation(helper, base, viewer);
				station[0].transmitter(helper).configure(null, "Réacteur", 2000, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(station[0].running(helper) && "Réacteur".equals(station[0].entry(helper).label()),
				"station pas encore en marche"))
			.thenExecute(() -> {
				chunk[0] = ChunkPos.containing(helper.absolutePos(station[0].antenna()));
				hold.release();
			})
			.thenWaitUntil(() -> {
				boolean unloaded = level.getChunkSource().getChunkNow(chunk[0].x(), chunk[0].z()) == null;
				if (!unloaded) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(unloaded, "station pas encore déchargée");
			})
			.thenExecute(() -> {
				List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
				helper.assertTrue(list.size() == 1 && list.getFirst().ref().equals(station[0].antennaRef(helper)) && !list.getFirst().loaded(),
					"une ligne hors zone, celle de l'antenne : " + list);
				sent[0] = CameraDirectory.sentTo(viewer);
				RateLimits.forget(viewer);
				helper.assertTrue(RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.join(list.getFirst().ref())), "jointure lancée");
			})
			.thenWaitUntil(() -> {
				// Liste de ce joueur (revue du lot 7, B-1), pas le compteur de tout le serveur.
				boolean sentAgain = CameraDirectory.sentTo(viewer) > sent[0];
				if (!sentAgain) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(sentAgain, "liste pas encore renvoyée");
			})
			.thenExecute(() -> {
				List<CameraRef> sentList = CameraDirectory.lastListed(viewer, null);
				helper.assertTrue(sentList != null && sentList.contains(station[0].ref(helper)), "liste renvoyée avec la caméra de la station : "
					+ sentList);
				CameraListPayload.Entry entry = CameraLinkGameTests.listed(viewer, station[0].ref(helper));
				helper.assertTrue(entry != null && entry.loaded(), "caméra de la station jointe listée : " + CameraDirectory.list(viewer));
				helper.assertTrue(station[0].frozen(helper), "station jointe chargée sans simulation");
				helper.assertTrue(station[0].transmitter(helper).isActiveNow() && station[0].camera(helper).isPowered(),
					"état figé relu : antenne active, caméra alimentée (enregistrés avec les blocs)");
				helper.assertTrue(CameraLinkGameTests.enter(viewer, station[0].ref(helper)), "vue liée de la station jointe");
				joined[0] = station[0].stock(helper);
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(CameraLinkGameTests.request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				double[] now = station[0].stock(helper);
				helper.assertTrue(Arrays.equals(now, joined[0]), "station figée pendant la vue : " + stock(joined[0]) + " → " + stock(now));
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.isPending(viewer)
				&& SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.STATION_RADIUS) == 0, "ticket de préparation rendu"))
			.thenWaitUntil(() -> {
				boolean unloaded = level.getChunkSource().getChunkNow(chunk[0].x(), chunk[0].z()) == null;
				if (!unloaded) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(unloaded, "chunk de la station à réacteur encore chargé après la jointure");
			})
			.thenExecute(() -> CameraLinkGameTests.cleanup(helper, List.of(viewer)))
			.thenSucceed();
	}

	/**
	 * BL-1 : station à réacteur en marche, puis chargée sans simulation (ticket de chargement seul) : pendant {@value #FROZEN_TICKS}
	 * ticks, ni l'uranium ni la batterie ne bougent, aucune résolution n'a lieu ; la caméra reste alimentée et l'antenne active (état
	 * figé, relu sans rien consommer). La simulation revenue, le réacteur brûle et la batterie se recharge de nouveau.
	 */
	@GameTest(environment = FROZEN, maxTicks = 900)
	public void unsimulatedStationStaysFrozen(GameTestHelper helper) {
		Probe owner = CameraLinkGameTests.viewer(helper, "frzGrid");
		ServerLevel level = helper.getLevel();
		BlockPos base = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_FROZEN_GRID).offset(2, 0, 2);
		Hold hold = new Hold(helper, base);
		ReactorStation[] station = new ReactorStation[1];
		double[][] frozen = new double[1][];
		long[] skips = new long[1];
		helper.onEachTick(hold::tick);
		helper.startSequence()
			.thenWaitUntil(() -> {
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> station[0] = reactorStation(helper, base, owner))
			.thenWaitUntil(() -> helper.assertTrue(station[0].running(helper), "station pas encore en marche"))
			.thenExecute(hold::releaseSimulation)
			.thenWaitUntil(() -> helper.assertTrue(station[0].frozen(helper), "station encore simulée"))
			.thenExecute(() -> {
				frozen[0] = station[0].stock(helper);
				skips[0] = StaticGridManager.get(level).frozenSkips();
			})
			.thenExecuteAfter(FROZEN_TICKS, () -> {
				helper.assertTrue(station[0].frozen(helper), "station restée sans simulation");
				double[] now = station[0].stock(helper);
				helper.assertTrue(Arrays.equals(now, frozen[0]), "uranium et batterie figés : " + stock(frozen[0]) + " → " + stock(now));
				helper.assertTrue(StaticGridManager.get(level).frozenSkips() - skips[0] >= FROZEN_TICKS, "résolutions sautées : "
					+ (StaticGridManager.get(level).frozenSkips() - skips[0]));
				TransmitterBlockEntity transmitter = station[0].transmitter(helper);
				for (int i = 0; i < 100; i++) {
					helper.assertTrue(transmitter.isActiveNow() && station[0].camera(helper).isPowered(), "état figé : antenne active, caméra alimentée");
				}
				helper.assertTrue(Arrays.equals(station[0].stock(helper), frozen[0]), "relire l'état figé ne consomme rien");
				helper.assertTrue(transmitter.isActive() && station[0].entry(helper).active(), "antenne toujours active au registre GPS");
				hold.resumeSimulation();
			})
			.thenWaitUntil(() -> helper.assertTrue(level.shouldTickBlocksAt(helper.absolutePos(station[0].reactor())), "simulation pas encore revenue"))
			.thenWaitUntil(() -> {
				double[] now = station[0].stock(helper);
				boolean burnt = now[0] < frozen[0][0] || now[1] != frozen[0][1];
				helper.assertTrue(burnt && now[2] > frozen[0][2], "la station ne repart pas : " + stock(frozen[0]) + " → " + stock(now));
			})
			.thenExecute(() -> CameraLinkGameTests.cleanup(helper, List.of(owner)))
			.thenSucceed();
	}

	/**
	 * Revue du lot 8, tests manquants : station à réacteur figée, déchargée puis rechargée par une jointure, dans les deux formats de
	 * sauvegarde.
	 * <ol>
	 *   <li>Avec {@code last_powered} (format du lot 6B) : la station revient avec son dernier état (antenne active, caméra alimentée),
	 *       listée avec sa caméra, sans aucune résolution (uranium, combustible entamé et batterie identiques à ceux d'avant le
	 *       déchargement).</li>
	 *   <li>Sans la clé (format de la 0.2.0, reproduit en relisant l'antenne et la caméra sans elle, puis le chunk enregistré au
	 *       déchargement) : état inconnu, l'antenne ne relie pas ; à la jointure, le réseau est résolu une fois
	 *       ({@code RemotePreload#resolveUnknownPower}), qui l'apprend aux deux blocs : la liste renvoyée montre la caméra.</li>
	 * </ol>
	 */
	@GameTest(environment = POWER_RELOAD, maxTicks = 2400)
	public void unsimulatedStationReloadedWithAndWithoutLastPowered(GameTestHelper helper) {
		Probe viewer = CameraLinkGameTests.viewer(helper, "frzReload");
		ServerLevel level = helper.getLevel();
		BlockPos base = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_REACTOR).offset(2, 0, 2);
		Hold hold = new Hold(helper, base);
		ReactorStation[] station = new ReactorStation[1];
		ChunkPos[] chunk = new ChunkPos[1];
		int[] sent = new int[1];
		double[][] unloaded = new double[1][];
		long[] joinedAt = new long[1];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> {
				station[0] = reactorStation(helper, base, viewer);
				station[0].transmitter(helper).configure(null, "Réacteur", 2000, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(station[0].running(helper), "station pas encore en marche"))
			.thenExecute(() -> {
				chunk[0] = ChunkPos.containing(helper.absolutePos(station[0].antenna()));
				hold.releaseSimulation();
			})
			.thenWaitUntil(() -> helper.assertTrue(station[0].frozen(helper), "station encore simulée"))
			.thenExecute(() -> {
				helper.assertTrue(station[0].camera(helper).lastPoweredKnown() && station[0].transmitter(helper).lastPoweredKnown(),
					"dernier état connu (format du lot 6B)");
				unloaded[0] = station[0].stock(helper);
				hold.release();
			})
			.thenWaitUntil(() -> awaitUnloaded(helper, chunk[0], "station pas encore déchargée"))
			// 1. Avec last_powered : listée telle quelle, rien de résolu.
			.thenExecute(() -> join(helper, viewer, station[0], sent))
			.thenWaitUntil(() -> awaitListSent(helper, viewer, sent[0]))
			.thenExecute(() -> {
				helper.assertTrue(CameraLinkGameTests.listed(viewer, station[0].ref(helper)) != null, "caméra de la station listée (état relu) : "
					+ CameraDirectory.list(viewer));
				helper.assertTrue(station[0].frozen(helper), "station jointe chargée sans simulation");
				double[] now = station[0].stock(helper);
				helper.assertTrue(Arrays.equals(now, unloaded[0]), "état connu : aucune résolution à la jointure (" + stock(unloaded[0]) + " → "
					+ stock(now) + ")");
				// 2. Format de la 0.2.0 : la clé retirée de l'antenne et de la caméra, le chunk enregistré tel quel au déchargement.
				withoutLastPowered(helper, station[0].transmitter(helper));
				withoutLastPowered(helper, station[0].camera(helper));
				level.getChunk(chunk[0].x(), chunk[0].z()).markUnsaved();
				helper.assertTrue(!station[0].camera(helper).lastPoweredKnown() && !station[0].transmitter(helper).lastPoweredKnown(),
					"état inconnu (format de la 0.2.0)");
				helper.assertTrue(!station[0].transmitter(helper).isActiveNow() && !station[0].camera(helper).isPowered(),
					"état inconnu : antenne et caméra comptées éteintes");
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.isPending(viewer)
				&& SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.STATION_RADIUS) == 0, "ticket de préparation rendu"))
			.thenExecute(() -> joinedAt[0] = level.getServer().getTickCount())
			.thenWaitUntil(() -> awaitUnloaded(helper, chunk[0], "station pas encore déchargée (format de la 0.2.0)"))
			// Délai entre deux jointures du même joueur (RemotePreload#COOLDOWN_TICKS, compté depuis la fin de la première).
			.thenWaitUntil(() -> helper.assertTrue(level.getServer().getTickCount() > joinedAt[0] + RemotePreload.COOLDOWN_TICKS,
				"délai entre deux jointures"))
			.thenExecute(() -> join(helper, viewer, station[0], sent))
			.thenWaitUntil(() -> awaitListSent(helper, viewer, sent[0]))
			.thenExecute(() -> {
				helper.assertTrue(station[0].camera(helper).lastPoweredKnown() && station[0].transmitter(helper).lastPoweredKnown(),
					"état appris à la jointure (une résolution)");
				helper.assertTrue(station[0].transmitter(helper).isActiveNow() && station[0].camera(helper).isPowered(),
					"antenne active et caméra alimentée après la résolution");
				helper.assertTrue(station[0].frozen(helper), "station jointe chargée sans simulation");
				List<CameraRef> sentList = CameraDirectory.lastListed(viewer, null);
				helper.assertTrue(sentList != null && sentList.contains(station[0].ref(helper)), "liste renvoyée avec la caméra de la station : "
					+ sentList);
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.isPending(viewer)
				&& SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.STATION_RADIUS) == 0, "ticket de préparation rendu"))
			.thenExecute(() -> CameraLinkGameTests.cleanup(helper, List.of(viewer)))
			.thenSucceed();
	}

	/** Chunk {@code chunk} déchargé, sinon les chargeurs avancent et l'attente continue. */
	private static void awaitUnloaded(GameTestHelper helper, ChunkPos chunk, String message) {
		boolean unloaded = helper.getLevel().getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null;
		if (!unloaded) {
			OrbitGameTests.letLoadersWork();
		}
		helper.assertTrue(unloaded, message);
	}

	/** Une ligne hors zone, celle de l'antenne de la station ; jointure lancée ({@code sent} : listes envoyées à ce joueur avant). */
	private static void join(GameTestHelper helper, Probe viewer, ReactorStation station, int[] sent) {
		List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
		helper.assertTrue(list.size() == 1 && list.getFirst().ref().equals(station.antennaRef(helper)) && !list.getFirst().loaded(),
			"une ligne hors zone, celle de l'antenne : " + list);
		sent[0] = CameraDirectory.sentTo(viewer);
		RateLimits.forget(viewer);
		viewer.clearMessages();
		helper.assertTrue(RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.join(list.getFirst().ref())), "jointure lancée ("
			+ viewer.messages + ")");
	}

	/** Liste renvoyée à ce joueur depuis la jointure (revue du lot 7, B-1), sinon les chargeurs avancent et l'attente continue. */
	private static void awaitListSent(GameTestHelper helper, ServerPlayer viewer, int before) {
		boolean sentAgain = CameraDirectory.sentTo(viewer) > before;
		if (!sentAgain) {
			OrbitGameTests.letLoadersWork();
		}
		helper.assertTrue(sentAgain, "liste pas encore renvoyée");
	}

	/** Relit {@code blockEntity} depuis son propre enregistrement sans {@code last_powered} : sauvegarde de la 0.2.0. */
	private static void withoutLastPowered(GameTestHelper helper, BlockEntity blockEntity) {
		CompoundTag tag = blockEntity.saveCustomOnly(helper.getLevel().registryAccess());
		helper.assertTrue(tag.contains(CameraBlockEntity.LAST_POWERED_KEY), "clé last_powered enregistrée : " + tag);
		tag.remove(CameraBlockEntity.LAST_POWERED_KEY);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			blockEntity.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
		}
	}
}
