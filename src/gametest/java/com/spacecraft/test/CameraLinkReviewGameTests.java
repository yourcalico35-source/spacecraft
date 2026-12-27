package com.spacecraft.test;

import static com.spacecraft.test.CameraLinkGameTests.LINK;
import static com.spacecraft.test.CameraLinkGameTests.assertLinked;
import static com.spacecraft.test.CameraLinkGameTests.assertRefused;
import static com.spacecraft.test.CameraLinkGameTests.cleanup;
import static com.spacecraft.test.CameraLinkGameTests.enter;
import static com.spacecraft.test.CameraLinkGameTests.listed;
import static com.spacecraft.test.CameraLinkGameTests.own;
import static com.spacecraft.test.CameraLinkGameTests.request;
import static com.spacecraft.test.CameraLinkGameTests.station;
import static com.spacecraft.test.CameraLinkGameTests.tune;
import static com.spacecraft.test.CameraLinkGameTests.viewer;

import com.mojang.serialization.Codec;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.GpsService;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.logic.ConstructExtensions;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraLinkRules;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraSettings;
import com.spacecraft.remote.camera.CameraViewEnd;
import com.spacecraft.remote.camera.CameraViewTicket;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.test.CameraLinkGameTests.Station;
import com.spacecraft.test.RemoteViewGameTests.Hold;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Revue du lot 6B, tests manquants des vues liées : caméra d'un vaisseau (ticket qui suit le vaisseau, dernier état d'un vaisseau
 * figé), attente entre deux constructions (contournement par la sortie compris), NEXT et PREV entre constructions liées, fins par les
 * réglages, débits réels de la liste et de la jointure, stations lointaines et poseur retenu (rechargement du registre compris),
 * tickets rendus au départ du joueur, antenne d'autrui qui ne relie pas et marqueurs GPS de la construction regardée.
 */
public final class CameraLinkReviewGameTests {
	/** Réglages des vues liées changés pendant une vue : lot seul, réglages rendus au démontage. */
	static final String LINK_SETTINGS = "spacecraft-test:camera_link_settings";
	/** Antenne du banc de caméra de {@link CameraLinkGameTests#shipWithAntenna} (sous la batterie). */
	private static final BlockPos SHIP_ANTENNA = CameraGameTests.BATTERY.below();

	// --- Caméra d'un vaisseau -----------------------------------------------------------------------------------------

	/**
	 * Vue liée sur la caméra d'un vaisseau de l'équipage (antenne à bord, portée 2 km), sur sa voie lointaine ({@code CameraLinkGameTests#farLane}) :
	 * la vue s'ouvre ({@code CameraRef.Ship}), son ticket est au chunk de la caméra ; le vaisseau déplacé d'un chunk d'un coup (vers un
	 * chunk chargé mais pas simulé), la vue tient, le ticket le suit et l'ancien est rendu. Puis la zone ne simule plus : le vaisseau figé garde son dernier état d'alimentation
	 * ({@code CameraBlockEntity#wasPowered}), la vue tient deux contrôles, puis la sortie rend le ticket.
	 */
	@GameTest(environment = LINK, maxTicks = 900)
	public void shipCameraLinkedViewFollowsTheShip(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkShipCam");
		BlockPos center = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_SHIP).offset(2, 0, 2);
		Hold hold = new Hold(helper, center);
		// Vaisseau au milieu du chunk central de la zone tenue (seul simulé), puis un chunk plus à l'est (chargé). Au milieu sur les deux
		// axes (revue du build de la 0.3.0) : posé à l'altitude du centre de la zone en z, son centre de masse (quelques blocs au sud de
		// son origine) tombait dans le chunk voisin quand le test était placé à z ≡ 13 (mod 16) ; jamais simulé, jamais en marche.
		ChunkPos centerChunk = ChunkPos.containing(helper.absolutePos(center));
		BlockPos testOrigin = helper.absolutePos(BlockPos.ZERO);
		BlockPos shipOrigin = new BlockPos(centerChunk.getMinBlockX() + 8 - testOrigin.getX(), center.getY() + 2,
			centerChunk.getMinBlockZ() + 8 - testOrigin.getZ());
		CameraGameTests.Rig[] rig = new CameraGameTests.Rig[1];
		CameraViewTicket[] ticket = new CameraViewTicket[1];
		TestCleanups.always(helper, () -> {
			hold.release();
			cleanup(helper, List.of(viewer), rig[0] == null ? new ShipEntity[0] : new ShipEntity[] {rig[0].ship()});
		});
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
				helper.assertTrue(ready, "zone du vaisseau pas encore chargée");
			})
			.thenExecute(() -> {
				rig[0] = CameraLinkGameTests.shipWithAntenna(helper, shipOrigin, viewer);
				helper.assertValueEqual(rig[0].ship().chunkPosition(), centerChunk, "centre de masse du vaisseau dans le chunk simulé");
			})
			.thenWaitUntil(() -> helper.assertTrue(rig[0].camera(helper).isPowered() && antenna(helper, rig[0]).isActive(),
				"caméra et antenne du vaisseau pas encore en marche : caméra " + rig[0].camera(helper).isPowered() + ", antenne "
					+ antenna(helper, rig[0]).isActive() + ", vaisseau simulé " + RemotePreload.simulated(rig[0].ship())))
			.thenExecute(() -> antenna(helper, rig[0]).configure(null, "Éclaireur", 2000, true))
			.thenWaitUntil(() -> helper.assertTrue(antenna(helper, rig[0]).range() == 2000 && antenna(helper, rig[0]).isActive(),
				"portée de l'antenne du vaisseau"))
			.thenExecute(() -> {
				CameraRef ref = rig[0].ref();
				helper.assertTrue(ref instanceof CameraRef.Ship, "caméra de vaisseau : " + ref);
				helper.assertTrue(enter(viewer, ref), "vue liée sur la caméra du vaisseau");
				assertLinked(helper, viewer, ref, CameraViews.Origin.NONE);
				ticket[0] = CameraViews.ticketOf(viewer);
				ChunkPos before = eyeChunk(helper, rig[0]);
				helper.assertTrue(ticket[0] != null && ticket[0].chunk().equals(before), "ticket au chunk de la caméra : " + ticket[0]);
				ShipEntity ship = rig[0].ship();
				ship.setPose(new Vector3d(ship.getTransform().position()).add(16.0, 0.0, 0.0), ship.getTransform().rotation());
				helper.assertTrue(!eyeChunk(helper, rig[0]).equals(before), "vaisseau passé dans un autre chunk");
			})
			.thenWaitUntil(() -> {
				if (!CameraViews.isLinked(viewer)) {
					ShipEntity ship = rig[0].ship();
					throw helper.assertionException("vue fermée après le déplacement : vaisseau retiré " + ship.getRemovalReason() + ", trouvé "
						+ (helper.getLevel().getEntity(ship.getUUID()) != null) + ", en " + ship.blockPosition() + ", simulé "
						+ RemotePreload.simulated(ship) + ", chargé " + helper.getLevel().isLoaded(ship.blockPosition()));
				}
				CameraViewTicket moved = CameraViews.ticketOf(viewer);
				helper.assertTrue(moved != null && moved.chunk().equals(eyeChunk(helper, rig[0])), "ticket pas encore au nouveau chunk : " + moved);
			})
			.thenExecute(() -> {
				helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0,
					"ancien ticket rendu");
				ticket[0] = CameraViews.ticketOf(viewer);
				helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 1,
					"ticket au nouveau chunk");
				hold.releaseSimulation();
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.simulated(rig[0].ship()), "vaisseau encore simulé"))
			.thenExecuteAfter(2 * CameraViews.CHECK_TICKS + 2, () -> {
				CameraBlockEntity camera = rig[0].camera(helper);
				helper.assertTrue(!RemotePreload.simulated(rig[0].ship()), "vaisseau figé");
				helper.assertTrue(!camera.isPowered() && camera.wasPowered(), "vaisseau figé : dernier état d'alimentation, sans bilan du tick");
				helper.assertTrue(CameraViews.isLinked(viewer) && rig[0].ref().equals(CameraViews.cameraOf(viewer)), "la vue tient sur le vaisseau figé");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0,
					"ticket rendu à la sortie");
			})
			.thenSucceed();
	}

	private static TransmitterBlockEntity antenna(GameTestHelper helper, CameraGameTests.Rig rig) {
		return TopologyTests.hosted(helper, rig.ship(), SHIP_ANTENNA, TransmitterBlockEntity.class);
	}

	private static ChunkPos eyeChunk(GameTestHelper helper, CameraGameTests.Rig rig) {
		Vec3 eye = rig.camera(helper).eyeWorld();
		if (eye == null) {
			throw helper.assertionException("caméra du vaisseau sans grille");
		}
		return ChunkPos.containing(BlockPos.containing(eye));
	}

	// --- Attente entre constructions, NEXT et PREV --------------------------------------------------------------------

	/**
	 * Revue du lot 6B, I-1 et I-2 : deux stations de l'équipage. D'une construction liée à l'autre, une seconde d'attente
	 * ({@code SWITCH_WAIT}), même après une sortie (le contournement par EXIT puis ENTER est fermé) ; la même construction se rouvre sans
	 * attendre. NEXT et PREV parcourent la dernière liste envoyée (la plus proche d'abord), sous la même attente ; au-delà du bout de la
	 * liste, la vue se ferme.
	 */
	@GameTest(environment = LINK, maxTicks = 400)
	public void switchWaitAndCycleAcrossLinkedConstructions(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkSwitch");
		Station one = station(helper, new BlockPos(3, 1, 2), viewer, true);
		Station two = station(helper, new BlockPos(14, 1, 9), viewer, true);
		Station[] order = new Station[2];
		TestCleanups.always(helper, () -> cleanup(helper, List.of(viewer)));
		int pause = CameraLinkRules.SWITCH_PAUSE_TICKS;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(one.ready(helper) && two.ready(helper), "stations prêtes"))
			.thenExecute(() -> {
				// Rangées par la distance du corps à leur antenne.
				List<Station> sorted = Stream.of(one, two).sorted(Comparator.comparingDouble(station -> Vec3.atCenterOf(
					helper.absolutePos(station.antenna())).distanceToSqr(viewer.position()))).toList();
				order[0] = sorted.get(0);
				order[1] = sorted.get(1);
				helper.assertTrue(enter(viewer, order[0].ref(helper)), "première vue liée");
				viewer.clearMessages();
				helper.assertTrue(!enter(viewer, order[1].ref(helper)), "autre construction aussitôt : refusée");
				assertRefused(helper, viewer, CameraViews.Refusal.SWITCH_WAIT, "attente entre deux constructions");
				assertLinked(helper, viewer, order[0].ref(helper), CameraViews.Origin.NONE);
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				viewer.clearMessages();
				helper.assertTrue(!enter(viewer, order[1].ref(helper)), "sortie puis entrée sur l'autre : refusée");
				assertRefused(helper, viewer, CameraViews.Refusal.SWITCH_WAIT, "contournement par la sortie fermé");
				helper.assertTrue(!CameraViews.isViewing(viewer), "aucune vue ouverte par le contournement");
				helper.assertTrue(enter(viewer, order[0].ref(helper)), "même construction : rouverte sans attendre");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
			})
			.thenExecuteAfter(pause, () -> {
				helper.assertTrue(enter(viewer, order[1].ref(helper)), "une seconde plus tard : permise");
				assertLinked(helper, viewer, order[1].ref(helper), CameraViews.Origin.NONE);
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.LIST), "liste envoyée");
				helper.assertValueEqual(CameraDirectory.lastListed(viewer, null), List.of(order[0].ref(helper), order[1].ref(helper)),
					"dernière liste : la plus proche d'abord");
			})
			.thenExecuteAfter(pause, () -> {
				request(viewer, CameraViewRequestPayload.Op.NEXT);
				assertLinked(helper, viewer, order[0].ref(helper), CameraViews.Origin.NONE);
			})
			.thenExecuteAfter(pause, () -> {
				request(viewer, CameraViewRequestPayload.Op.NEXT);
				assertLinked(helper, viewer, order[1].ref(helper), CameraViews.Origin.NONE);
				viewer.clearMessages();
				request(viewer, CameraViewRequestPayload.Op.PREV);
				assertRefused(helper, viewer, CameraViews.Refusal.SWITCH_WAIT, "PREV aussitôt : attente");
				assertLinked(helper, viewer, order[1].ref(helper), CameraViews.Origin.NONE);
			})
			.thenExecuteAfter(pause, () -> {
				request(viewer, CameraViewRequestPayload.Op.PREV);
				assertLinked(helper, viewer, order[0].ref(helper), CameraViews.Origin.NONE);
				request(viewer, CameraViewRequestPayload.Op.PREV);
				helper.assertTrue(!CameraViews.isViewing(viewer), "avant le début de la liste : vue fermée");
			})
			.thenSucceed();
	}

	// --- Fins par les réglages ----------------------------------------------------------------------------------------

	/**
	 * Station lointaine (sa voie), hors de la vue du corps : vues liées coupées pendant la vue ({@code cameras.linked_view_radius = 0}), la
	 * vue finit au contrôle suivant (« vues liées coupées ») ; rouverte, la vue lointaine coupée ({@code remote.far_view = 0}) la
	 * termine (« hors de vue ») et une nouvelle ouverture est refusée. Tickets rendus.
	 */
	@GameTest(environment = LINK_SETTINGS, maxTicks = 700)
	public void settingsEndLinkedView(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkSettings");
		BlockPos far = CameraLinkGameTests.farLane(CameraLinkGameTests.LANE_SETTINGS);
		Hold hold = new Hold(helper, far.offset(2, 0, 2));
		Station[] station = new Station[1];
		CameraViewTicket[] ticket = new CameraViewTicket[1];
		TestCleanups.always(helper, () -> {
			CameraSettings.LINKED_VIEW_RADIUS.reset();
			RemoteSettings.FAR_VIEW.reset();
			hold.release();
			cleanup(helper, List.of(viewer));
		});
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
				station[0] = station(helper, far.offset(2, 0, 2), viewer, true);
				tune(helper, station[0], "Lointaine", 2000);
			})
			.thenWaitUntil(() -> helper.assertTrue(station[0].ready(helper) && station[0].entry(helper).range() == 2000, "station prête"))
			.thenExecute(() -> {
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée");
				ticket[0] = CameraViews.ticketOf(viewer);
				viewer.clearMessages();
				CameraSettings.LINKED_VIEW_RADIUS.set(0);
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte (vues liées coupées)"))
			.thenExecute(() -> {
				RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.LINKED_DISABLED.messageKey(), "fin : vues liées coupées");
				helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0,
					"ticket rendu");
				CameraSettings.LINKED_VIEW_RADIUS.reset();
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée rouverte");
				ticket[0] = CameraViews.ticketOf(viewer);
				viewer.clearMessages();
				RemoteSettings.FAR_VIEW.set(0);
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte (vue lointaine coupée)"))
			.thenExecute(() -> {
				RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.OUT_OF_VIEW.messageKey(), "fin : hors de la vue du corps");
				helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0,
					"ticket rendu");
				viewer.clearMessages();
				helper.assertTrue(!enter(viewer, station[0].ref(helper)), "vue lointaine coupée : refusée");
				assertRefused(helper, viewer, CameraViews.Refusal.OUT_OF_VIEW, "hors de la vue du corps");
				RemoteSettings.FAR_VIEW.reset();
			})
			.thenSucceed();
	}

	// --- Débits réels -------------------------------------------------------------------------------------------------

	/**
	 * Revue du lot 6B, I-1 : débits réels du joueur, sans {@code RateLimits.forget}. Une liste par seconde ; la jointure d'une station
	 * déjà chargée renvoie la liste par la même porte : refusée dans la seconde (message, rien d'envoyé), acceptée ensuite, et la liste
	 * qui suit aussitôt est refusée à son tour.
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void joinAndListShareTheListRate(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkRates");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		int[] sent = new int[1];
		TestCleanups.always(helper, () -> cleanup(helper, List.of(viewer)));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				sent[0] = CameraDirectory.sentTo(viewer);
				helper.assertTrue(list(viewer), "première liste");
				helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0] + 1, "liste envoyée");
				helper.assertTrue(!list(viewer), "seconde liste dans la seconde : refusée");
				viewer.clearMessages();
				join(viewer, station.antennaRef(helper));
				helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0] + 1, "jointure d'une station chargée dans la seconde : rien d'envoyé");
				RemoteControlGameTests.assertTold(helper, viewer, "message.spacecraft.camera.join.wait", "attente annoncée");
				helper.assertTrue(!RemotePreload.isPending(viewer), "aucune préparation pour une station chargée");
			})
			.thenExecuteAfter(21, () -> {
				sent[0] = CameraDirectory.sentTo(viewer);
				join(viewer, station.antennaRef(helper));
				helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0] + 1, "une seconde plus tard : la jointure renvoie la liste");
				helper.assertTrue(!list(viewer), "liste aussitôt après la jointure : refusée");
				helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0] + 1, "rien de plus d'envoyé");
			})
			.thenSucceed();
	}

	private static boolean list(ServerPlayer player) {
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LIST));
	}

	private static boolean join(ServerPlayer player, CameraRef antenna) {
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.join(antenna));
	}

	// --- Stations hors zone et poseur retenu --------------------------------------------------------------------------

	/**
	 * Revue du lot 6B, I-7 : trois antennes de stations hors zone (chunks jamais chargés, à plus de 1 000 m, portée 2 km), protection
	 * active. Poseur inconnu, ou d'un autre équipage : rien de listé, pas même le nom ; poseur de l'équipage : une ligne hors zone. Le
	 * registre enregistré puis relu garde les poseurs (même règle) ; relu depuis l'ancien format (sans poseurs), aucune station hors zone
	 * n'est montrée tant que son antenne n'a pas été rechargée.
	 */
	@GameTest(environment = LINK, maxTicks = 100)
	public void farStationNeedsCrewPlacerAcrossReloads(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkFarOwn");
		Probe stranger = viewer(helper, "lkFarStr");
		ServerLevel level = helper.getLevel();
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		long now = level.getGameTime();
		GpsEntry unknown = farAntenna(level, viewer.position(), 0, "Inconnue", now);
		GpsEntry foreign = farAntenna(level, viewer.position(), 1, "Etrangere", now);
		GpsEntry crew = farAntenna(level, viewer.position(), 2, "Avant-poste", now);
		List<GpsEntry> entries = List.of(unknown, foreign, crew);
		entries.forEach(registry::update);
		registry.noteStationOwner(foreign.key(), stranger.getUUID(), stranger.getScoreboardName(), null);
		registry.noteStationOwner(crew.key(), viewer.getUUID(), viewer.getScoreboardName(), null);
		TestCleanups.always(helper, () -> {
			entries.forEach(entry -> registry.remove(entry.key()));
			cleanup(helper, List.of(viewer, stranger));
		});
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(level.getServer()), "précondition : protection active");
				for (GpsEntry entry : entries) {
					helper.assertTrue(level.getChunkSource().getChunkNow(entry.pos().getX() >> 4, entry.pos().getZ() >> 4) == null,
						"antenne hors zone : " + entry.pos());
				}
				List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
				CameraListPayload.Entry line = listed(viewer, ref(crew));
				helper.assertTrue(line != null && !line.loaded() && "Avant-poste".equals(line.construction()), "station de l'équipage hors zone : "
					+ list);
				helper.assertTrue(listed(viewer, ref(unknown)) == null && listed(viewer, ref(foreign)) == null,
					"poseur inconnu ou d'un autre équipage : masquée : " + list);
				helper.assertTrue(list.stream().noneMatch(entry -> entry.construction().equals("Inconnue") || entry.construction().equals("Etrangere")),
					"aucun nom d'autrui : " + list);
				// Registre enregistré puis relu (codec du SavedData) : poseurs retenus.
				Codec<GpsRegistry> codec = GpsRegistry.TYPE.codec();
				Tag saved = codec.encodeStart(NbtOps.INSTANCE, registry).getOrThrow();
				GpsRegistry reloaded = codec.parse(NbtOps.INSTANCE, saved).getOrThrow();
				helper.assertValueEqual(reloaded.stationOwner(crew.key()), registry.stationOwner(crew.key()), "poseur de l'équipage relu");
				helper.assertValueEqual(reloaded.stationOwner(foreign.key()), registry.stationOwner(foreign.key()), "poseur d'autrui relu");
				helper.assertTrue(reloaded.stationOwner(unknown.key()) == null, "poseur inconnu : toujours inconnu");
				helper.assertTrue(CameraDirectory.farStationAllowed(viewer, level, reloaded.stationOwner(crew.key()), true), "relu : montrée");
				helper.assertTrue(!CameraDirectory.farStationAllowed(viewer, level, reloaded.stationOwner(foreign.key()), true),
					"relu : autrui masqué");
				helper.assertTrue(!CameraDirectory.farStationAllowed(viewer, level, reloaded.stationOwner(unknown.key()), true),
					"relu : inconnu masqué");
				// Ancien format : la liste des entrées seule.
				Tag legacy = GpsEntry.CODEC.listOf().encodeStart(NbtOps.INSTANCE, List.copyOf(registry.entries())).getOrThrow();
				GpsRegistry old = codec.parse(NbtOps.INSTANCE, legacy).getOrThrow();
				helper.assertTrue(old.get(crew.key()) != null && old.stationOwner(crew.key()) == null, "ancien format : entrées sans poseurs");
				helper.assertTrue(!CameraDirectory.farStationAllowed(viewer, level, old.stationOwner(crew.key()), true),
					"ancien format : masquée jusqu'au rechargement de l'antenne");
			})
			.thenSucceed();
	}

	/** Antenne active d'une station hors zone, à plus de 1 000 m du corps au nord-ouest ({@code index} : un peu plus loin chaque fois). */
	private static GpsEntry farAntenna(ServerLevel level, Vec3 body, int index, String label, long now) {
		BlockPos pos = BlockPos.containing(body.x - 800.0 - 48.0 * index, 100.0, body.z - 800.0);
		return new GpsEntry(Optional.empty(), level.dimension(), pos, TransmitterKind.ANTENNA, label, 2000, true, Vec3.atCenterOf(pos), now);
	}

	private static CameraRef ref(GpsEntry entry) {
		return new CameraRef.World(entry.dimension(), entry.pos());
	}

	// --- Tickets rendus au départ ---------------------------------------------------------------------------------------

	/**
	 * Trois joueurs regardent chacun la caméra de sa station : déconnexion, mort et changement de dimension ferment la vue et rendent
	 * son ticket (les autres tickets restent tenus).
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void ticketReleasedOnDisconnectDeathAndDimensionChange(GameTestHelper helper) {
		Probe leaving = viewer(helper, "lkQuit");
		Probe dying = viewer(helper, "lkDie");
		Probe travelling = RemoteControlGameTests.pilot(helper, GameType.CREATIVE, "lkTravel", false);
		List<Probe> viewers = List.of(leaving, dying, travelling);
		List<Station> stations = List.of(station(helper, new BlockPos(3, 1, 2), leaving, true), station(helper, new BlockPos(3, 1, 9), dying, true),
			station(helper, new BlockPos(14, 1, 2), travelling, true));
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		TestCleanups.always(helper, () -> cleanup(helper, viewers));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(stations.stream().allMatch(station -> station.ready(helper)), "stations prêtes"))
			.thenExecute(() -> {
				CameraViewTicket[] tickets = new CameraViewTicket[viewers.size()];
				for (int i = 0; i < viewers.size(); i++) {
					helper.assertTrue(enter(viewers.get(i), stations.get(i).ref(helper)), "vue liée " + i);
					tickets[i] = CameraViews.ticketOf(viewers.get(i));
					helper.assertTrue(tickets[i] != null, "ticket de la vue " + i);
				}
				int held = holders(helper, tickets[0]);
				TestPlayers.disconnect(helper, leaving);
				assertReleased(helper, leaving, tickets[0], held, "déconnexion");
				dying.clearMessages();
				held = holders(helper, tickets[1]);
				dying.kill(helper.getLevel());
				helper.assertTrue(!dying.isAlive(), "mort");
				helper.assertTrue(dying.told(CameraViewEnd.DEATH.messageKey()) || dying.told(CameraViewEnd.BODY_HURT.messageKey()),
					"fin annoncée à la mort");
				assertReleased(helper, dying, tickets[1], held, "mort");
				travelling.clearMessages();
				held = holders(helper, tickets[2]);
				travelling.teleport(new TeleportTransition(nether, new Vec3(travelling.getX(), 200.0, travelling.getZ()), Vec3.ZERO, 0.0F, 0.0F,
					TeleportTransition.DO_NOTHING));
				helper.assertTrue(travelling.level() == nether, "corps dans le Nether");
				RemoteControlGameTests.assertTold(helper, travelling, CameraViewEnd.DIMENSION_CHANGED.messageKey(), "fin : changement de dimension");
				assertReleased(helper, travelling, tickets[2], held, "changement de dimension");
			})
			.thenSucceed();
	}

	/** Vues qui tiennent le chunk du ticket {@code ticket} (celles des autres tests du lot comprises). */
	private static int holders(GameTestHelper helper, CameraViewTicket ticket) {
		return SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket.chunk(), ticket.radius());
	}

	/**
	 * Vue de {@code player} fermée, son ticket rendu : un détenteur de moins au chunk qu'avant ({@code held}, relevé dans le même tick).
	 * Compté avant et après plutôt qu'en absolu : un autre test du lot peut regarder une caméra du même chunk.
	 */
	private static void assertReleased(GameTestHelper helper, ServerPlayer player, CameraViewTicket ticket, int held, String what) {
		helper.assertTrue(!CameraViews.isViewing(player) && CameraViews.ticketOf(player) == null, what + " : vue fermée");
		helper.assertValueEqual(holders(helper, ticket), held - 1, what + " : ticket rendu");
	}

	// --- Antenne d'une grille voisine ------------------------------------------------------------------------------------

	/**
	 * Contrôle d'une vue liée dont l'antenne est sur la station où le vaisseau de la caméra est amarré : la relecture garde cette
	 * antenne tant que les deux grilles restent reliées directement ({@code AntennaLink#recheck}, {@code ConstructResolver#linkedDirectly}),
	 * sans résoudre la construction ; la vue tient plusieurs contrôles. Le connecteur de la station cassé, le vaisseau n'est plus relié :
	 * la vue finit au contrôle suivant, liaison perdue.
	 */
	@GameTest(environment = LINK, maxTicks = 300)
	public void undockedShipLosesStationAntenna(GameTestHelper helper) {
		losesStationAntenna(helper, false);
	}

	/**
	 * Revue du lot 7, I-b : même chose à deux pas. Le vaisseau de la caméra est amarré à un porteur sans antenne, lui-même amarré à la
	 * station qui porte l'antenne. La vue garde l'antenne tant que la table des liens du niveau ne change pas ; le connecteur de la
	 * station cassé, la table change, la construction est relue : plus d'antenne, la vue finit au contrôle suivant, liaison perdue.
	 */
	@GameTest(environment = LINK, structure = "spacecraft-test:empty_32x10x32", maxTicks = 300)
	public void relayedShipLosesStationAntenna(GameTestHelper helper) {
		losesStationAntenna(helper, true);
	}

	/** Vue liée par l'antenne d'une station, vaisseau de la caméra amarré directement ou ({@code relayed}) par un porteur. */
	private static void losesStationAntenna(GameTestHelper helper, boolean relayed) {
		Probe viewer = viewer(helper, relayed ? "lkRelay" : "lkUndock");
		BlockPos battery = new BlockPos(1, 1, 2);
		BlockPos antenna = new BlockPos(1, 2, 2);
		BlockPos connector = new BlockPos(2, 1, 2);
		BlockPos cameraLocal = new BlockPos(1, 0, 0);
		BlockPos carrierEast = new BlockPos(2, 0, 0);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, com.spacecraft.content.blockentity.BatteryBlockEntity.class)
			.setStored(com.spacecraft.core.definition.BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(antenna, ModBlocks.ANTENNA);
		helper.setBlock(connector, DockingTests.connector(net.minecraft.core.Direction.EAST));
		own(helper, viewer, battery, antenna);
		ShipEntity carrier = null;
		if (relayed) {
			// Porteur : connecteur vers l'ouest (station), armure, connecteur vers l'est (vaisseau de la caméra) ; aucune antenne.
			carrier = DockingTests.spawn(helper, DockingTests.blocks(DockingTests.CONNECTOR_B, DockingTests.connector(net.minecraft.core.Direction.WEST),
				new BlockPos(1, 0, 0), DockingTests.armor(), carrierEast, DockingTests.connector(net.minecraft.core.Direction.EAST)), new BlockPos(3, 1, 2));
			carrier.setOwner(viewer.getUUID(), viewer.getScoreboardName());
		}
		com.spacecraft.ship.storage.ShipBlockStorage storage = DockingTests.blocks(DockingTests.CONNECTOR_B,
			DockingTests.connector(net.minecraft.core.Direction.WEST));
		Footprints.put(storage, ModBlocks.CAMERA, cameraLocal, com.spacecraft.content.block.armor.shape.ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(2, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(relayed ? 6 : 3, 1, 2));
		ship.setOwner(viewer.getUUID(), viewer.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(2, 0, 0));
		ShipEntity carried = carrier;
		TestCleanups.always(helper, () -> {
			cleanup(helper, List.of(viewer));
			ship.discard();
			if (carried != null) {
				carried.discard();
			}
		});
		CameraRef ref = new CameraRef.Ship(ship.getUUID(), cameraLocal);
		long[] broken = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(antenna, TransmitterBlockEntity.class).isActive(), "antenne active"))
			.thenExecute(() -> {
				var docking = DockingTests.docking(helper);
				if (carried != null) {
					helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(connector), carried, DockingTests.CONNECTOR_B),
						com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "porteur amarré à la station");
					helper.assertValueEqual(docking.lockForTests(carried, carrierEast, ship, DockingTests.CONNECTOR_B),
						com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "vaisseau amarré au porteur");
				} else {
					helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(connector), ship, DockingTests.CONNECTOR_B),
						com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "vaisseau amarré");
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(TopologyTests.hosted(helper, ship, cameraLocal, CameraBlockEntity.class).isPowered(),
				"caméra du vaisseau alimentée"))
			.thenExecute(() -> {
				CameraBlockEntity camera = TopologyTests.hosted(helper, ship, cameraLocal, CameraBlockEntity.class);
				helper.assertValueEqual(com.spacecraft.logic.ConstructResolver.linkedDirectly(camera.gridContext(),
					helper.getBlockEntity(antenna, TransmitterBlockEntity.class).gridContext().grid()), !relayed,
					relayed ? "station à deux pas du vaisseau" : "station reliée directement au vaisseau");
				helper.assertTrue(enter(viewer, ref), "vue liée par l'antenne de la station");
				assertLinked(helper, viewer, ref, CameraViews.Origin.NONE);
			})
			.thenExecuteAfter(3 * CameraViews.CHECK_TICKS + 2, () -> {
				helper.assertTrue(CameraViews.isViewing(viewer), "vue tenue pendant trois contrôles, vaisseau amarré");
				viewer.clearMessages();
				helper.setBlock(connector, Blocks.AIR);
				broken[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte, connecteur cassé"))
			.thenExecute(() -> {
				long waited = helper.getLevel().getGameTime() - broken[0];
				helper.assertTrue(waited <= CameraViews.CHECK_TICKS + 2, "fin au contrôle suivant : " + waited + " ticks");
				RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.LINK_LOST.messageKey(), "liaison perdue");
			})
			.thenSucceed();
	}

	// --- Antenne d'autrui et marqueurs GPS -----------------------------------------------------------------------------

	/**
	 * Revue du lot 6B, I-6 et I-8. Une station du joueur sans antenne à lui, contre laquelle un autre joueur a posé une antenne
	 * (« Etrangere », portée 2 km) : pas listée, aucun nom d'autrui, vue refusée « sans liaison ». Puis, assis au poste de son vaisseau
	 * (antenne « Corps ») : les marqueurs montrent la station « Station Alpha » et cachent son vaisseau ; en vue liée sur cette station,
	 * l'antenne de la station regardée est cachée, celle du vaisseau du corps se montre ; vue fermée, comme avant.
	 */
	@GameTest(environment = LINK, maxTicks = 300)
	public void foreignAntennaNeverRelaysAndViewedMarkersHide(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkRelayOwn");
		Probe stranger = viewer(helper, "lkRelayStr");
		Station lone = station(helper, new BlockPos(3, 1, 3), viewer, false);
		BlockPos foreignAntenna = lone.battery().above();
		helper.setBlock(foreignAntenna, ModBlocks.ANTENNA);
		own(helper, stranger, foreignAntenna);
		TestCleanups.always(helper, () -> helper.setBlock(foreignAntenna, Blocks.AIR));
		Station alpha = station(helper, new BlockPos(14, 1, 9), viewer, true);
		CameraGameTests.Rig body = CameraLinkGameTests.shipWithAntenna(helper, CameraGameTests.ORIGIN, viewer);
		TestCleanups.always(helper, () -> cleanup(helper, List.of(viewer, stranger), body.ship()));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(foreignAntenna, TransmitterBlockEntity.class).isActive()
				&& lone.camera(helper).isPowered() && alpha.ready(helper) && body.camera(helper).isPowered() && antenna(helper, body).isActive(),
				"stations et vaisseau prêts"))
			.thenExecute(() -> {
				helper.getBlockEntity(foreignAntenna, TransmitterBlockEntity.class).configure(null, "Etrangere", 2000, true);
				tune(helper, alpha, "Station Alpha", 2000);
				antenna(helper, body).configure(null, "Corps", 500, true);
			})
			.thenWaitUntil(() -> {
				Set<String> labels = GpsRegistry.get(helper.getLevel().getServer()).entries().stream().map(GpsEntry::label)
					.collect(Collectors.toSet());
				helper.assertTrue(labels.containsAll(List.of("Etrangere", "Station Alpha", "Corps")), "noms pas encore au registre : " + labels);
			})
			.thenExecute(() -> {
				List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
				helper.assertTrue(listed(viewer, lone.ref(helper)) == null, "station reliée par la seule antenne d'autrui : pas listée : " + list);
				helper.assertTrue(list.stream().noneMatch(entry -> entry.construction().contains("Etrangere")), "aucun nom d'autrui : " + list);
				helper.assertTrue(listed(viewer, alpha.ref(helper)) != null, "station de l'équipage listée : " + list);
				viewer.clearMessages();
				helper.assertTrue(!enter(viewer, lone.ref(helper)), "vue par l'antenne d'autrui : refusée");
				assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "sans liaison");
				helper.assertValueEqual(body.ship().trySeat(viewer, CameraGameTests.SEAT), InteractionResult.SUCCESS, "assis au poste");
				Set<String> seated = markers(helper, viewer);
				helper.assertTrue(seated.contains("Station Alpha") && !seated.contains("Corps"), "assis : la station, pas son vaisseau : " + seated);
				helper.assertTrue(enter(viewer, alpha.ref(helper)), "vue liée sur la station");
				assertLinked(helper, viewer, alpha.ref(helper), CameraViews.Origin.SEAT);
				Set<String> linked = markers(helper, viewer);
				helper.assertTrue(!linked.contains("Station Alpha"), "vue liée : l'antenne de la station regardée est cachée : " + linked);
				helper.assertTrue(linked.contains("Corps"), "vue liée : le vaisseau du corps se montre : " + linked);
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				Set<String> after = markers(helper, viewer);
				helper.assertTrue(after.contains("Station Alpha") && !after.contains("Corps"), "vue fermée : comme avant : " + after);
			})
			.thenSucceed();
	}

	// --- Opérateurs et raccourci des vues liées (revue du lot 8) ---------------------------------------------------------

	/**
	 * Revue du lot 8, I-3 : un opérateur passe partout par la même règle ({@code AntennaLink#trustedOwner}), comme pour les droits.
	 * Station et vaisseau d'un autre joueur, liés chacun par l'antenne de cet autre joueur (« Secrète », « Navire ») : l'opérateur voit
	 * leurs caméras dans la liste, avec le nom de la liaison, et ouvre les deux vues ; un joueur qui n'est pas opérateur ne voit rien et
	 * reçoit « introuvable ».
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void operatorListsAndEntersForeignLinkedCameras(GameTestHelper helper) {
		Probe owner = viewer(helper, "lkOpOwner");
		Probe operator = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "lkOp", true);
		Probe spy = viewer(helper, "lkOpSpy");
		Station station = station(helper, new BlockPos(3, 1, 2), owner, true);
		tune(helper, station, "Secrète", 2000);
		CameraGameTests.Rig ship = CameraLinkGameTests.shipWithAntenna(helper, CameraLinkGameTests.BESIDE_STATION, owner);
		TestCleanups.always(helper, () -> cleanup(helper, List.of(owner, operator, spy), ship.ship()));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper) && ship.camera(helper).isPowered() && antenna(helper, ship).isActive(),
				"station et vaisseau prêts"))
			.thenExecute(() -> antenna(helper, ship).configure(null, "Navire", 2000, true))
			.thenWaitUntil(() -> helper.assertTrue(listed(owner, ship.ref()) != null && listed(owner, station.ref(helper)) != null,
				"antennes au registre"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.isOperator(operator) && !ShipOwnership.isOperator(spy), "un opérateur, un joueur");
				CameraListPayload.Entry stationLine = listed(operator, station.ref(helper));
				CameraListPayload.Entry shipLine = listed(operator, ship.ref());
				helper.assertTrue(stationLine != null && shipLine != null, "l'opérateur voit les deux caméras : " + CameraDirectory.list(operator));
				helper.assertValueEqual(stationLine.construction(), "Secrète", "nom de la liaison montré à l'opérateur");
				helper.assertTrue(enter(operator, station.ref(helper)), "vue de la station d'autrui pour l'opérateur");
				assertLinked(helper, operator, station.ref(helper), CameraViews.Origin.NONE);
				helper.assertTrue(request(operator, CameraViewRequestPayload.Op.EXIT), "sortie");
			})
			// Une seconde entre deux constructions liées (CameraLinkRules#SWITCH_PAUSE_TICKS), comptée depuis la sortie.
			.thenExecuteAfter(CameraLinkRules.SWITCH_PAUSE_TICKS + 1, () -> {
				helper.assertTrue(enter(operator, ship.ref()), "vue du vaisseau d'autrui pour l'opérateur");
				assertLinked(helper, operator, ship.ref(), CameraViews.Origin.NONE);
				helper.assertTrue(request(operator, CameraViewRequestPayload.Op.EXIT), "sortie");
				List<CameraListPayload.Entry> seen = CameraDirectory.list(spy);
				helper.assertTrue(seen.isEmpty(), "rien d'autrui pour un joueur : " + seen);
				spy.clearMessages();
				helper.assertTrue(!enter(spy, station.ref(helper)), "station d'autrui refusée au joueur");
				assertRefused(helper, spy, CameraViews.Refusal.NOT_FOUND, "introuvable (station)");
				spy.clearMessages();
				helper.assertTrue(!enter(spy, ship.ref()), "vaisseau d'autrui refusé au joueur");
				assertRefused(helper, spy, CameraViews.Refusal.NOT_FOUND, "introuvable (vaisseau)");
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 8 : le raccourci des vues liées ({@code CameraViews#linkFacts}, revue du lot 7, I-b : antenne gardée tant que la
	 * table des liens du niveau ne change pas) suppose que cette table est la seule extension des constructions
	 * ({@code ConstructResolver#connectorLinks}). Une extension de plus doit revoir ce raccourci avant tout.
	 */
	@GameTest(environment = LINK, maxTicks = 20)
	public void linkShortcutAssumesSingleConstructExtension(GameTestHelper helper) {
		helper.assertValueEqual(ConstructExtensions.count(), 1, "extensions des constructions : le raccourci de CameraViews#linkFacts (revue du "
			+ "lot 7, I-b) ne vaut qu'avec la seule table des liens ; le revoir avant d'en ajouter une");
		helper.succeed();
	}

	private static Set<String> markers(GameTestHelper helper, ServerPlayer player) {
		ServerLevel level = helper.getLevel();
		return GpsService.update(player, GpsRegistry.get(level.getServer()), level.getGameTime(), true).stream()
			.map(GpsMarkersPayload.Marker::label).collect(Collectors.toSet());
	}
}
