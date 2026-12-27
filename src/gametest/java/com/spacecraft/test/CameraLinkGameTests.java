package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.ViewAnchor;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViewEnd;
import com.spacecraft.remote.camera.CameraViewTicket;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.RemoteViewGameTests.Hold;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Caméras liées par antenne (REMOTE_CONTROL_DESIGN, complément D13, lot 6B) : liste ({@link CameraDirectory}), règle de liaison (antenne
 * de la construction de la caméra mesurée depuis le corps, sans relais, même niveau, droits {@code mayCommand}, Q3, protections du
 * monde), vue déportée (suivi centré sur la caméra, chunks chargés sans simulation par {@link CameraViewTicket}, pilotage suspendu),
 * fins, verrouillage copié dans les deux constructions prévues, plafonds, débit et station hors zone jointe.
 *
 * <p>Station de test ({@link #station}) : batterie chargée, antenne au-dessus (2 km par défaut), caméra à l'est de la batterie (lentille à
 * l'est), posées au nom du joueur donné (poseur : propriétaire de la station). Le serveur de GameTest se déclare dédié : protection
 * active. Spectateur debout en {@link RemoteControlGameTests#FEET} sauf mention contraire.
 */
public class CameraLinkGameTests {
	/** Lot des caméras liées : gravité coupée, distance de vue du serveur 8, protection active. */
	static final String LINK = "spacecraft-test:camera_link";
	/**
	 * Vaisseau à côté de la station posée en (3, 1, 2), dans la structure du test : seuls les chunks qu'elle touche sont simulés à coup sûr.
	 * À x = 8, il tombait selon le tirage dans un chunk voisin, qu'aucun test ne simulait pour le dernier de la rangée, et restait éteint.
	 */
	static final BlockPos BESIDE_STATION = new BlockPos(5, 2, 4);
	/** Station réellement déchargée puis jointe : lot seul. */
	static final String LINK_PRELOAD = "spacecraft-test:camera_link_preload";
	/**
	 * Chunk regardé sans simulation : lot seul. Dans le lot commun, la zone lointaine tenue par un test voisin (même décalage, quelques
	 * blocs plus loin) peut garder les blocs de ce chunk dans son anneau de tick de blocs.
	 */
	static final String LINK_FROZEN = "spacecraft-test:camera_link_frozen";
	/**
	 * Origine de la station lointaine du test de jointure : 1 024 blocs à l'ouest, hors de la grille des tests (voie 0 de
	 * {@link #farLane}). Le serveur de test en pose 8 par rangée vers l'est, rangées vers le sud, sans rien nettoyer entre les lots : à 256
	 * blocs au nord ({@code RemoteViewGameTests#FAR}), une campagne complète tombe sur les rangées des lots précédents et sur leurs tickets.
	 */
	static final BlockPos LONE_FAR = farLane(0);

	/**
	 * Zone lointaine numéro {@code lane} : 1 024 blocs à l'ouest, hors de la grille des tests, décalée de {@value #LANE_STEP} blocs au
	 * nord ou au sud par voie (0, puis −1, +1, −2 pas…), à moins de 2 km du corps (portée d'une antenne). Chaque test lointain a sa voie
	 * (revue du lot 6B, M-g) : les origines d'un lot sont à quelques dizaines de blocs les unes des autres, et les lots se suivent depuis
	 * la même origine ; deux tests sur la même voie poseraient leurs stations et leurs tickets au même endroit, ou trouveraient la zone
	 * encore chargée par le lot d'avant.
	 */
	static BlockPos farLane(int lane) {
		int step = (lane + 1) / 2 * (lane % 2 == 1 ? -1 : 1);
		return new BlockPos(-1024, 40, LANE_STEP * step);
	}

	/**
	 * Écart entre deux voies lointaines (m) : plus que l'étendue d'un lot vers le sud (trois rangées) et que deux zones tenues (tickets
	 * de vue de 4 chunks) ; la voie la plus éloignée (±4 pas) reste à 1,65 km du corps, sous la portée d'une antenne.
	 */
	static final int LANE_STEP = 320;

	/** Voies lointaines, une par test (voie 0 : {@link #LONE_FAR}). */
	static final int LANE_CENTER = 1;
	static final int LANE_TICKET = 2;
	static final int LANE_SHIP = 3;
	static final int LANE_SETTINGS = 4;
	static final int LANE_FROZEN = 5;
	static final int LANE_REACTOR = 6;
	static final int LANE_FROZEN_GRID = 7;
	static final int LANE_REMOTE_PRELOAD = 8;
	/** Voie de {@code RemoteViewGameTests#unsimulatedDroneIsNeverControlLost} (±5 pas : 1,9 km du corps). */
	static final int LANE_REMOTE_UNSIMULATED = 9;

	/** « Mod de protection » de test : positions monde où {@code UseBlockCallback} refuse. */
	static final Set<BlockPos> DENIED_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENIED_USE.contains(hit.getBlockPos()) ? InteractionResult.FAIL
			: InteractionResult.PASS);
	}

	// --- Aides -------------------------------------------------------------------------------------------------------

	/** Station de test : positions relatives de sa batterie, de son antenne (ou null) et de sa caméra. */
	record Station(BlockPos battery, @Nullable BlockPos antenna, BlockPos camera) {
		CameraBlockEntity camera(GameTestHelper helper) {
			return helper.getBlockEntity(camera, CameraBlockEntity.class);
		}

		TransmitterBlockEntity transmitter(GameTestHelper helper) {
			return helper.getBlockEntity(antenna, TransmitterBlockEntity.class);
		}

		CameraRef ref(GameTestHelper helper) {
			return new CameraRef.World(helper.getLevel().dimension(), helper.absolutePos(camera));
		}

		CameraRef antennaRef(GameTestHelper helper) {
			return new CameraRef.World(helper.getLevel().dimension(), helper.absolutePos(antenna));
		}

		@Nullable GpsEntry entry(GameTestHelper helper) {
			return antenna == null ? null : GpsRegistry.get(helper.getLevel().getServer())
				.get(GpsEntry.Key.world(helper.getLevel().dimension(), helper.absolutePos(antenna)));
		}

		/** Caméra alimentée ; antenne active, et notée active au registre GPS. */
		boolean ready(GameTestHelper helper) {
			if (!camera(helper).isPowered()) {
				return false;
			}
			if (antenna == null) {
				return true;
			}
			GpsEntry entry = entry(helper);
			return transmitter(helper).isActive() && entry != null && entry.active();
		}

		/** Blocs de la station retirés (caméra, antenne, batterie). */
		void clear(GameTestHelper helper) {
			helper.setBlock(camera, Blocks.AIR);
			if (antenna != null) {
				helper.setBlock(antenna, Blocks.AIR);
			}
			helper.setBlock(battery, Blocks.AIR);
		}

		/** Œil de la caméra (monde). */
		Vec3 eye(GameTestHelper helper) {
			Vec3 eye = camera(helper).eyeWorld();
			if (eye == null) {
				throw helper.assertionException("caméra sans grille");
			}
			return eye;
		}
	}

	/**
	 * Station : batterie chargée en {@code base}, antenne au-dessus ({@code antenna}), caméra à l'est (lentille à l'est), toutes posées
	 * au nom de {@code owner} (null : sans poseur).
	 */
	static Station station(GameTestHelper helper, BlockPos base, @Nullable ServerPlayer owner, boolean antenna) {
		helper.setBlock(base, ModBlocks.BATTERY);
		helper.getBlockEntity(base, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		BlockPos antennaPos = antenna ? base.above() : null;
		if (antennaPos != null) {
			helper.setBlock(antennaPos, ModBlocks.ANTENNA);
		}
		BlockPos camera = base.east();
		Footprints.place(helper, ModBlocks.CAMERA, camera, ShapeOrientation.EAST_UP);
		Station station = new Station(base, antennaPos, camera);
		own(helper, owner, base, camera);
		if (antennaPos != null) {
			own(helper, owner, antennaPos);
		}
		// Blocs du monde, parfois hors de la structure du test (stations lointaines) : retirés quoi qu'il arrive.
		TestCleanups.always(helper, () -> station.clear(helper));
		return station;
	}

	/** Poseur des blocs aux positions relatives {@code positions} : {@code owner}, ou personne. */
	static void own(GameTestHelper helper, @Nullable ServerPlayer owner, BlockPos... positions) {
		for (BlockPos pos : positions) {
			SEBlockEntity blockEntity = helper.getBlockEntity(pos, SEBlockEntity.class);
			if (owner == null) {
				blockEntity.setPlacer(null);
			} else {
				blockEntity.setPlacer(owner.getUUID(), owner.getScoreboardName());
			}
		}
	}

	/** Nom et portée de l'antenne de la station. */
	static void tune(GameTestHelper helper, Station station, String name, int range) {
		station.transmitter(helper).configure(null, name, range, true);
	}

	static Probe viewer(GameTestHelper helper, String prefix) {
		return RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, prefix, false);
	}

	static boolean enter(ServerPlayer player, CameraRef ref) {
		RateLimits.forget(player);
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.enter(ref));
	}

	static boolean request(ServerPlayer player, CameraViewRequestPayload.Op op) {
		RateLimits.forget(player);
		return RemoteServerHandlers.onCameraRequest(player, CameraViewRequestPayload.of(op));
	}

	/** Entrée de la liste du joueur pour la caméra {@code ref}, ou null. */
	static CameraListPayload.@Nullable Entry listed(ServerPlayer player, CameraRef ref) {
		for (CameraListPayload.Entry entry : CameraDirectory.list(player)) {
			if (entry.ref().equals(ref)) {
				return entry;
			}
		}
		return null;
	}

	/** Le refus de clé {@code refusal} a été annoncé (messages oubliés ensuite). */
	static void assertRefused(GameTestHelper helper, Probe player, CameraViews.Refusal refusal, String what) {
		RemoteControlGameTests.assertTold(helper, player, refusal.messageKey(), what);
	}

	/** Spectateur créatif emmené {@code up} blocs au-dessus de ses pieds (corps loin d'une station du test, sans chute). */
	static Probe lifted(GameTestHelper helper, String prefix, double up) {
		Probe viewer = RemoteControlGameTests.pilot(helper, GameType.CREATIVE, prefix, false);
		viewer.snapTo(viewer.getX(), viewer.getY() + up, viewer.getZ(), 0.0F, 0.0F);
		return viewer;
	}

	/** Vue liée ouverte sur {@code ref} : genre, caméra, origine, ancre de la vue déportée. */
	static void assertLinked(GameTestHelper helper, ServerPlayer player, CameraRef ref, CameraViews.Origin origin) {
		helper.assertTrue(CameraViews.isViewing(player) && ref.equals(CameraViews.cameraOf(player)), "vue ouverte sur " + ref);
		helper.assertValueEqual(CameraViews.typeOf(player), CameraViews.Type.LINKED, "vue liée");
		helper.assertValueEqual(CameraViews.originOf(player), origin, "origine de la vue");
		helper.assertTrue(RemoteView.anchorOf(player, ViewAnchor.Kind.LINKED_CAMERA) instanceof ViewAnchor.Camera camera
			&& camera.pos().equals(ref.pos()), "ancre de la vue liée sur la caméra");
	}

	static void cleanup(GameTestHelper helper, List<? extends ServerPlayer> players, ShipEntity... ships) {
		for (ServerPlayer player : players) {
			CameraViews.exit(player);
		}
		RemoteControlGameTests.cleanup(helper, players, ships);
	}

	/** Vaisseau du banc de {@link CameraGameTests} (batterie, caméra, commande à distance, siège) avec une antenne en plus. */
	static CameraGameTests.Rig shipWithAntenna(GameTestHelper helper, BlockPos origin, @Nullable Probe owner) {
		ShipBlockStorage storage = CameraGameTests.rigStorage();
		storage.setBlockState(CameraGameTests.BATTERY.below(), ModBlocks.ANTENNA.defaultBlockState());
		return CameraGameTests.rig(helper, origin, owner, storage);
	}

	// --- Liste et règle de liaison -----------------------------------------------------------------------------------

	/**
	 * Une station de l'équipage dont l'antenne couvre le corps : sa caméra est listée (liée, chargée), avec le nom de l'antenne, la
	 * distance du corps à l'antenne et sa portée ; debout, la vue s'ouvre (origine : aucune), centrée sur la caméra, puis se ferme.
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void stationCameraListedWithAntennaInRange(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkList");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		tune(helper, station, "Station Alpha", 2000);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				try {
					CameraListPayload.Entry entry = listed(viewer, station.ref(helper));
					helper.assertTrue(entry != null, "caméra listée : " + CameraDirectory.list(viewer));
					helper.assertTrue(!entry.local() && entry.loaded(), "liée et chargée : " + entry);
					helper.assertValueEqual(entry.construction(), "Station Alpha", "nom de la station (son antenne)");
					helper.assertValueEqual(entry.name(), station.camera(helper).terminalName().getString(), "nom de la caméra");
					helper.assertValueEqual(entry.range(), 2000, "portée de l'antenne");
					double distance = Vec3.atCenterOf(helper.absolutePos(station.antenna())).distanceTo(viewer.position());
					helper.assertTrue(Math.abs(entry.distance() - distance) <= 1.0, "distance du corps à l'antenne : " + entry.distance() + " / "
						+ distance);
					helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée ouverte debout");
					assertLinked(helper, viewer, station.ref(helper), CameraViews.Origin.NONE);
					Vec3 view = RemoteView.viewPosition(viewer);
					helper.assertTrue(view != null && view.distanceTo(station.eye(helper)) < 1.0e-6, "œil de la vue : " + view);
					helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
					helper.assertTrue(!CameraViews.isViewing(viewer) && RemoteView.anchorOf(viewer, ViewAnchor.Kind.LINKED_CAMERA) == null,
						"vue et suivi rendus");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** Sans antenne, ou antenne éteinte : la caméra n'est pas listée, et la vue est refusée (pas de liaison). */
	@GameTest(environment = LINK, maxTicks = 200)
	public void noAntennaNoLinkedCameras(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkNone");
		Station bare = station(helper, new BlockPos(3, 1, 1), viewer, false);
		Station off = station(helper, new BlockPos(3, 1, 4), viewer, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(bare.ready(helper) && off.ready(helper), "stations prêtes"))
			.thenExecute(() -> off.transmitter(helper).setEnabled(false))
			.thenWaitUntil(() -> {
				GpsEntry entry = off.entry(helper);
				helper.assertTrue(!off.transmitter(helper).isActive() && (entry == null || !entry.active()), "antenne éteinte");
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(CameraDirectory.list(viewer).isEmpty(), "rien de listé : " + CameraDirectory.list(viewer));
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, bare.ref(helper)), "station sans antenne : refus");
					assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "pas de liaison");
					helper.assertTrue(!enter(viewer, off.ref(helper)), "antenne éteinte : refus");
					assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "pas de liaison");
					helper.assertTrue(!CameraViews.isViewing(viewer), "aucune vue");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** Antenne de 50 m à 80 m du corps (au-dessus) : rien de listé, vue refusée ; portée portée à 100 m, la caméra est listée. */
	@GameTest(environment = LINK, maxTicks = 300)
	public void antennaRangeTooShortRefused(GameTestHelper helper) {
		Probe viewer = lifted(helper, "lkShort", 80.0);
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		tune(helper, station, "", 50);
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = station.entry(helper);
				helper.assertTrue(station.ready(helper) && entry != null && entry.range() == 50, "station prête, portée 50 m");
			})
			.thenExecute(() -> {
				double distance = Vec3.atCenterOf(helper.absolutePos(station.antenna())).distanceTo(viewer.position());
				helper.assertTrue(distance > 60.0 && distance < 95.0, "corps à " + distance + " m de l'antenne");
				helper.assertTrue(listed(viewer, station.ref(helper)) == null, "hors de portée : pas listée");
				viewer.clearMessages();
				helper.assertTrue(!enter(viewer, station.ref(helper)), "hors de portée : refus");
				assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "pas de liaison");
				tune(helper, station, "", 100);
			})
			.thenWaitUntil(() -> {
				GpsEntry entry = station.entry(helper);
				helper.assertTrue(entry != null && entry.range() == 100, "portée 100 m au registre");
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(listed(viewer, station.ref(helper)) != null, "à portée : listée");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/**
	 * Aucun relais : la station A (antenne de 50 m, à 80 m du corps) est couverte par l'antenne de 2 km d'une station B voisine et par
	 * le drone que le joueur commande à distance, posé contre elle ; ni B ni le drone ne relient A : A n'est ni listée ni visible,
	 * même en session (la mesure part du corps). B, qui couvre le corps, est listée.
	 */
	@GameTest(environment = LINK, maxTicks = 300)
	public void noRelayChain(GameTestHelper helper) {
		Probe viewer = lifted(helper, "lkRelay", 80.0);
		Station a = station(helper, new BlockPos(3, 1, 2), viewer, true);
		tune(helper, a, "A", 50);
		Station b = station(helper, new BlockPos(3, 1, 6), viewer, true);
		Drone drone = RemoteControlGameTests.slab(helper, new BlockPos(7, 3, 1), viewer, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = a.entry(helper);
				helper.assertTrue(a.ready(helper) && b.ready(helper) && drone.ready(helper) && entry != null && entry.range() == 50,
					"stations et drone prêts");
			})
			.thenExecute(() -> {
				try {
					Vec3 antennaA = Vec3.atCenterOf(helper.absolutePos(a.antenna()));
					double body = antennaA.distanceTo(viewer.position());
					helper.assertTrue(body > 60.0 && body < 95.0, "corps à " + body + " m de A");
					helper.assertTrue(Vec3.atCenterOf(helper.absolutePos(b.antenna())).distanceTo(antennaA) < 50.0, "B près de A");
					helper.assertTrue(RemoteViewGameTests.eye(drone).distanceTo(antennaA) < 50.0, "le drone dans la portée de A");
					helper.assertTrue(listed(viewer, a.ref(helper)) == null, "A pas listée");
					helper.assertTrue(listed(viewer, b.ref(helper)) != null, "B listée");
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, a.ref(helper)), "A refusée debout");
					assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "pas de relais par B");
					helper.assertTrue(RemoteControlGameTests.take(viewer, drone), "prise en main du drone voisin de A");
					helper.assertTrue(listed(viewer, a.ref(helper)) == null, "en session : A toujours pas listée");
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, a.ref(helper)), "A refusée en session");
					assertRefused(helper, viewer, CameraViews.Refusal.NO_LINK, "pas de relais par le drone");
				} finally {
					cleanup(helper, List.of(viewer), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Une station de l'End, même à la verticale du corps : ni listée, ni visible (caméra introuvable dans le niveau du corps). */
	@GameTest(environment = LINK, maxTicks = 300)
	public void otherDimensionNotListed(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkDim");
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		helper.assertTrue(end != null, "le serveur de test a un End");
		BlockPos base = helper.absolutePos(new BlockPos(3, 1, 2)).atY(100);
		CameraGameTests.force(end, base, true);
		end.setBlockAndUpdate(base, ModBlocks.BATTERY.defaultBlockState());
		end.setBlockAndUpdate(base.above(), ModBlocks.ANTENNA.defaultBlockState());
		end.setBlockAndUpdate(base.east(), Footprints.mainState(ModBlocks.CAMERA, ShapeOrientation.EAST_UP,
			com.spacecraft.grid.construction.BuildStage.COMPLETE));
		BlockPos[] positions = {base, base.above(), base.east()};
		for (BlockPos pos : positions) {
			if (end.getBlockEntity(pos) instanceof SEBlockEntity blockEntity) {
				blockEntity.setPlacer(viewer.getUUID(), viewer.getScoreboardName());
			}
		}
		if (end.getBlockEntity(base) instanceof BatteryBlockEntity battery) {
			battery.setStored(BlockDefinitions.BATTERY.capacityMWh());
		}
		CameraRef ref = new CameraRef.World(Level.END, base.east());
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = GpsRegistry.get(helper.getLevel().getServer()).get(GpsEntry.Key.world(Level.END, base.above()));
				helper.assertTrue(entry != null && entry.active() && end.getBlockEntity(base.east()) instanceof CameraBlockEntity camera
					&& camera.isPowered(), "station de l'End prête");
			})
			.thenExecute(() -> {
				try {
					GpsEntry entry = GpsRegistry.get(helper.getLevel().getServer()).get(GpsEntry.Key.world(Level.END, base.above()));
					helper.assertTrue(entry.position().distanceTo(viewer.position()) < entry.range(), "à portée si l'on oubliait la dimension");
					helper.assertTrue(listed(viewer, ref) == null && CameraDirectory.list(viewer).isEmpty(), "pas listée : "
						+ CameraDirectory.list(viewer));
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, ref), "autre dimension : refus");
					assertRefused(helper, viewer, CameraViews.Refusal.NOT_FOUND, "introuvable dans ce niveau");
				} finally {
					for (BlockPos pos : positions) {
						end.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
					}
					CameraGameTests.force(end, base, false);
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/**
	 * Protection active : la station et le vaisseau d'un joueur d'un autre équipage ne sont ni listés (rien d'eux, pas même leur nom)
	 * ni visibles : refusés comme « introuvable » (revue du lot 6B, M-a), jamais « pas le droit » ; leur propriétaire, lui, voit les
	 * deux caméras.
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void otherCrewCameraRefused(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkSpy");
		Probe owner = viewer(helper, "lkOwner");
		Station station = station(helper, new BlockPos(3, 1, 2), owner, true);
		tune(helper, station, "Secrète", 2000);
		CameraGameTests.Rig ship = shipWithAntenna(helper, BESIDE_STATION, owner);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper) && ship.camera(helper).isPowered(), "station et vaisseau prêts"))
			.thenWaitUntil(() -> helper.assertTrue(listed(owner, ship.ref()) != null, "antenne du vaisseau au registre"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(listed(owner, station.ref(helper)) != null && listed(owner, ship.ref()) != null,
						"le propriétaire voit ses deux caméras");
					List<CameraListPayload.Entry> seen = CameraDirectory.list(viewer);
					helper.assertTrue(seen.isEmpty(), "rien d'autrui de listé : " + seen);
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, station.ref(helper)), "station d'autrui refusée");
					assertRefused(helper, viewer, CameraViews.Refusal.NOT_FOUND, "introuvable (station)");
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, ship.ref()), "vaisseau d'autrui refusé");
					assertRefused(helper, viewer, CameraViews.Refusal.NOT_FOUND, "introuvable (vaisseau)");
					helper.assertTrue(!viewer.told(CameraViews.Refusal.NO_RIGHTS.messageKey()), "jamais « pas le droit » hors de l'équipage");
				} finally {
					cleanup(helper, List.of(viewer, owner), ship.ship());
				}
			})
			.thenSucceed();
	}

	/** Protection active (Q3) : une station sans poseur et un vaisseau sans propriétaire ne sont ni listés ni visibles. */
	@GameTest(environment = LINK, maxTicks = 200)
	public void ownerlessCameraRefusedWhenProtectionActive(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkNobody");
		Station station = station(helper, new BlockPos(3, 1, 2), null, true);
		CameraGameTests.Rig ship = shipWithAntenna(helper, BESIDE_STATION, null);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper) && ship.camera(helper).isPowered(), "station et vaisseau prêts"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(CameraDirectory.list(viewer).isEmpty(), "rien de listé : " + CameraDirectory.list(viewer));
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, station.ref(helper)), "station sans propriétaire refusée");
					assertRefused(helper, viewer, CameraViews.Refusal.OWNERLESS, "sans propriétaire (station)");
					helper.assertTrue(!enter(viewer, ship.ref()), "vaisseau sans propriétaire refusé");
					assertRefused(helper, viewer, CameraViews.Refusal.OWNERLESS, "sans propriétaire (vaisseau)");
				} finally {
					cleanup(helper, List.of(viewer), ship.ship());
				}
			})
			.thenSucceed();
	}

	/** Un mod de protection refuse l'usage à la position de la caméra : ni listée, ni visible ; la zone libérée, elle est listée. */
	@GameTest(environment = LINK, maxTicks = 200)
	public void protectedZoneCameraRefused(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkClaim");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		BlockPos denied = helper.absolutePos(station.camera());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				DENIED_USE.add(denied);
				try {
					helper.assertTrue(listed(viewer, station.ref(helper)) == null, "zone protégée : pas listée");
					viewer.clearMessages();
					helper.assertTrue(!enter(viewer, station.ref(helper)), "zone protégée : refus");
					assertRefused(helper, viewer, CameraViews.Refusal.NO_RIGHTS, "protection du monde");
				} finally {
					DENIED_USE.remove(denied);
				}
				try {
					helper.assertTrue(listed(viewer, station.ref(helper)) != null, "zone libérée : listée");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	// --- Vue déportée ------------------------------------------------------------------------------------------------

	/**
	 * Station lointaine ({@link #farLane}, hors de la grille des tests : revue du lot 6B, M-g) : la vue liée recentre le suivi des
	 * chunks sur la caméra, l'y garde, puis le rend au corps à la sortie.
	 */
	@GameTest(environment = LINK, maxTicks = 500)
	public void linkedViewCentersTrackingOnCamera(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkCenter");
		Hold hold = new Hold(helper, farLane(LANE_CENTER).offset(2, 0, 2));
		Station[] station = new Station[1];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération (P8, lot B).
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> station[0] = station(helper, farLane(LANE_CENTER).offset(2, 0, 2), viewer, true))
			.thenWaitUntil(() -> helper.assertTrue(station[0].ready(helper), "station prête"))
			.thenExecute(() -> {
				ChunkPos camera = ChunkPos.containing(BlockPos.containing(station[0].eye(helper)));
				helper.assertTrue(!camera.equals(viewer.chunkPosition()), "station loin du corps");
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée");
				helper.assertValueEqual(RemoteViewGameTests.center(viewer), camera, "suivi centré sur la caméra dès l'ouverture");
			})
			.thenExecuteAfter(5, () -> helper.assertValueEqual(RemoteViewGameTests.center(viewer),
				ChunkPos.containing(BlockPos.containing(station[0].eye(helper))), "suivi toujours centré sur la caméra"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
					helper.assertTrue(!RemoteView.hasView(viewer), "vue fermée");
					helper.assertValueEqual(RemoteViewGameTests.center(viewer), viewer.chunkPosition(), "suivi revenu au corps");
				} finally {
					hold.release();
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/**
	 * Station lointaine (voie {@link #LANE_FROZEN}), la zone qui la simulait rendue : pendant la vue, le chunk regardé reste chargé (ticket
	 * de la vue) mais ne tique pas. Un entonnoir garde son objet, un support d'armure posé en l'air ne tombe pas ; la caméra et l'antenne
	 * restent en état de marche (état figé de la station, son réseau n'étant plus résolu : revue du lot 6B, BL-1) et la vue tient. Aucun ticket de simulation n'est posé par la vue.
	 */
	@GameTest(environment = LINK_FROZEN, maxTicks = 500)
	public void linkedViewLoadsWithoutTicking(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkFrozen");
		BlockPos far = farLane(LANE_FROZEN);
		Hold hold = new Hold(helper, far.offset(2, 0, 2));
		Station[] station = new Station[1];
		BlockPos hopper = far.offset(5, 1, 2);
		ArmorStand[] stand = new ArmorStand[1];
		double[] standY = new double[1];
		long[] frozenAt = new long[1];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération (P8, lot B).
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> station[0] = station(helper, far.offset(2, 0, 2), viewer, true))
			.thenWaitUntil(() -> helper.assertTrue(station[0].ready(helper), "station prête"))
			.thenExecute(() -> {
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée");
				hold.release();
			})
			// Simulation rendue : le chunk du centre perd le tick des entités, ses voisins celui des blocs ; on attend les deux (une vue qui
			// poserait un ticket de simulation ne les perdrait jamais).
			.thenWaitUntil(() -> helper.assertTrue(!helper.getLevel().isPositionEntityTicking(helper.absolutePos(station[0].camera()))
				&& !helper.getLevel().shouldTickBlocksAt(helper.absolutePos(station[0].camera())), "chunk regardé encore simulé"))
			.thenExecute(() -> {
				ServerLevel level = helper.getLevel();
				BlockPos camera = helper.absolutePos(station[0].camera());
				helper.assertTrue(level.getChunkSource().getChunkNow(camera.getX() >> 4, camera.getZ() >> 4) != null, "chunk regardé chargé");
				helper.assertTrue(!level.shouldTickBlocksAt(camera), "pas de tick de blocs");
				helper.assertTrue(CameraViews.isViewing(viewer), "la vue tient sans simulation");
				helper.setBlock(hopper.below(), Blocks.CHEST);
				helper.setBlock(hopper, Blocks.HOPPER);
				helper.getBlockEntity(hopper, HopperBlockEntity.class).setItem(0, new ItemStack(Items.COBBLESTONE));
				stand[0] = EntityTypes.ARMOR_STAND.create(level, EntitySpawnReason.COMMAND);
				Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(far.offset(6, 4, 2)));
				stand[0].snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
				level.addFreshEntity(stand[0]);
				standY[0] = stand[0].getY();
				frozenAt[0] = level.getGameTime();
			})
			.thenExecuteAfter(40, () -> {
				try {
					ServerLevel level = helper.getLevel();
					helper.assertTrue(!helper.getBlockEntity(hopper, HopperBlockEntity.class).getItem(0).isEmpty(), "entonnoir figé : objet gardé");
					helper.assertTrue(Math.abs(stand[0].getY() - standY[0]) < 1.0e-6, "support d'armure figé en l'air : " + stand[0].getY());
					helper.assertTrue(CameraViews.isViewing(viewer), "vue toujours ouverte après " + (level.getGameTime() - frozenAt[0]) + " ticks");
					helper.assertTrue(station[0].camera(helper).isPowered() && station[0].transmitter(helper).isActiveNow(),
						"caméra et antenne en état de marche");
					CameraViewTicket ticket = CameraViews.ticketOf(viewer);
					helper.assertTrue(ticket != null && SharedTickets.holders(level, CameraViewTicket.TICKET, ticket.chunk(), ticket.radius()) == 1,
						"ticket de chargement de la vue : " + ticket);
					helper.assertTrue(!CameraViewTicket.TICKET.doesSimulate() && CameraViewTicket.TICKET.doesLoad(), "chargement seul, sans simulation");
				} finally {
					if (stand[0] != null) {
						stand[0].discard();
					}
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/**
	 * Assis au poste de son vaisseau, le joueur regarde la caméra d'une station : son entrée de pilotage, tir compris, est ignorée (le
	 * vaisseau tient avec ses amortisseurs) ; la barre d'outils du poste reste utilisable. Vue fermée, l'entrée repasse.
	 */
	@GameTest(environment = LINK, maxTicks = 200)
	public void linkedViewSuspendsPiloting(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkPilot");
		CameraGameTests.Rig rig = CameraGameTests.rig(helper, CameraGameTests.ORIGIN, viewer, CameraGameTests.rigStorage());
		Station station = station(helper, new BlockPos(5, 1, 6), viewer, true);
		PilotInput forward = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper) && rig.camera(helper).isPowered(), "station et vaisseau prêts"))
			.thenExecute(() -> {
				ShipEntity ship = rig.ship();
				helper.assertValueEqual(ship.trySeat(viewer, CameraGameTests.SEAT), InteractionResult.SUCCESS, "assis au poste");
				long now = helper.getLevel().getGameTime();
				ShipServerHandlers.onPilotInput(viewer, new PilotInputPayload(ship.getId(), forward, PilotInputPayload.FLAG_FIRE));
				helper.assertTrue(ship.control().inputAt(now).forward() > 0.5F && ship.control().fireHeldAt(now), "sans vue : entrée appliquée");
				helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée depuis le poste");
				assertLinked(helper, viewer, station.ref(helper), CameraViews.Origin.SEAT);
				ShipServerHandlers.onPilotInput(viewer, new PilotInputPayload(ship.getId(), forward, PilotInputPayload.FLAG_FIRE));
				helper.assertTrue(ship.control().inputAt(now).isZero(), "vue liée : entrée ignorée " + ship.control().inputAt(now));
				helper.assertTrue(!ship.control().fireHeldAt(now), "vue liée : tir ignoré");
				ShipServerHandlers.onPilotInput(viewer, new PilotInputPayload(ship.getId(), forward, PilotInputPayload.FLAG_FIRE, 7));
				RateLimits.forget(viewer);
				ToolbarService.Trigger trigger = ToolbarService.onTrigger(viewer, new ToolbarTriggerPayload(ship.getId(), CameraGameTests.SEAT, 0));
				helper.assertTrue(trigger.outcome() != ToolbarService.Outcome.NOT_SEATED && trigger.outcome() != ToolbarService.Outcome.NO_COCKPIT
					&& trigger.outcome() != ToolbarService.Outcome.DENIED, "barre d'outils du poste utilisable : " + trigger.outcome());
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity ship = rig.ship();
				long now = helper.getLevel().getGameTime();
				helper.assertTrue(ship.control().inputAt(now).isZero(), "entrée numérotée ignorée : " + ship.control().inputAt(now));
				// Revue du lot 6B, M-c : le numéro est accusé quand même (le client n'a rien à rejouer à la sortie de la vue).
				helper.assertValueEqual(ship.control().ackAt(now), 7, "entrée numérotée ignorée mais accusée");
				helper.assertTrue(ship.control().dampeners(), "amortisseurs : le vaisseau tient");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				ShipServerHandlers.onPilotInput(viewer, new PilotInputPayload(ship.getId(), forward, 0));
				try {
					helper.assertTrue(ship.control().inputAt(now).forward() > 0.5F, "vue fermée : entrée de nouveau appliquée");
				} finally {
					cleanup(helper, List.of(viewer), ship);
				}
			})
			.thenSucceed();
	}

	// --- Fins --------------------------------------------------------------------------------------------------------

	/** L'antenne de la station éteinte, la vue liée finit au contrôle suivant (liaison perdue, annoncée). */
	@GameTest(environment = LINK, maxTicks = 200)
	public void antennaOffEndsLinkedView(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkAntOff");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		long[] off = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée");
				viewer.clearMessages();
				station.transmitter(helper).setEnabled(false);
				off[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte"))
			.thenExecute(() -> {
				try {
					long waited = helper.getLevel().getGameTime() - off[0];
					helper.assertTrue(waited <= CameraViews.CHECK_TICKS + 2, "fin au contrôle suivant : " + waited + " ticks");
					RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.LINK_LOST.messageKey(), "liaison perdue");
					helper.assertTrue(RemoteView.anchorOf(viewer, ViewAnchor.Kind.LINKED_CAMERA) == null, "suivi rendu au corps");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** La caméra cassée, la vue liée finit (caméra perdue, annoncée). */
	@GameTest(environment = LINK, maxTicks = 200)
	public void cameraBrokenEndsLinkedView(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkBroken");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée");
				viewer.clearMessages();
				helper.setBlock(station.camera(), Blocks.AIR);
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte"))
			.thenExecute(() -> {
				try {
					RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.CAMERA_LOST.messageKey(), "caméra perdue");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** Le corps blessé, la vue liée finit aussitôt (annoncée). */
	@GameTest(environment = LINK, maxTicks = 200)
	public void bodyHurtEndsLinkedView(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkHurt");
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée");
					viewer.clearMessages();
					helper.assertTrue(viewer.hurtServer(helper.getLevel(), helper.getLevel().damageSources().generic(), 1.0F), "corps blessé");
					helper.assertTrue(!CameraViews.isViewing(viewer), "vue finie aussitôt");
					RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.BODY_HURT.messageKey(), "corps blessé annoncé");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** Vue liée ouverte depuis une session distante : la main rendue, la vue finit avec elle (origine perdue). */
	@GameTest(environment = LINK, maxTicks = 200)
	public void remoteSessionEndEndsLinkedView(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkSession");
		Drone drone = RemoteControlGameTests.slab(helper, viewer);
		Station station = station(helper, new BlockPos(5, 1, 9), viewer, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper) && station.ready(helper), "drone et station prêts"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteControlGameTests.take(viewer, drone), "prise en main");
					helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée depuis la session");
					assertLinked(helper, viewer, station.ref(helper), CameraViews.Origin.REMOTE);
					viewer.clearMessages();
					helper.assertTrue(RemoteControlGameTests.release(viewer), "main rendue");
					helper.assertTrue(!CameraViews.isViewing(viewer), "vue finie avec la session");
					RemoteControlGameTests.assertTold(helper, viewer, CameraViewEnd.ORIGIN_LOST.messageKey(), "origine perdue");
					helper.assertTrue(RemoteView.anchorOf(viewer, ViewAnchor.Kind.LINKED_CAMERA) == null && !RemoteView.hasView(viewer),
						"suivi rendu au corps");
				} finally {
					cleanup(helper, List.of(viewer), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Verrouillage ------------------------------------------------------------------------------------------------

	/**
	 * Assis au poste de son vaisseau, le joueur verrouille un vaisseau par la caméra d'une station : la cible va à la commande à distance
	 * de la station et à celle de son vaisseau d'origine ; un autre vaisseau du joueur, hors de ces deux constructions, ne reçoit rien.
	 * Grande structure : station, cible et second vaisseau dans la zone du test, loin des blocs posés par les tests voisins.
	 */
	@GameTest(environment = LINK, structure = AutopilotSafetyGameTests.EAST_RUN, maxTicks = 300)
	public void linkedLockCopiesToCameraAndOriginConstructions(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkLock");
		CameraGameTests.Rig origin = CameraGameTests.rig(helper, CameraGameTests.ORIGIN, viewer, CameraGameTests.rigStorage());
		Station station = station(helper, new BlockPos(8, 1, 2), viewer, true);
		BlockPos stationRemote = new BlockPos(8, 1, 3);
		Footprints.place(helper, ModBlocks.REMOTE_CONTROL, stationRemote, ShapeOrientation.EAST_UP);
		own(helper, viewer, stationRemote);
		TestCleanups.always(helper, () -> helper.setBlock(stationRemote, Blocks.AIR));
		ShipEntity target = CameraGameTests.target(helper, new BlockPos(14, 1, 2));
		CameraGameTests.Rig other = CameraGameTests.rig(helper, new BlockPos(24, 2, 4), viewer, CameraGameTests.rigStorage());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper) && origin.camera(helper).isPowered() && other.camera(helper).isPowered(),
				"station et vaisseaux prêts : station " + station.ready(helper) + ", origine " + origin.camera(helper).isPowered() + ", autre "
					+ other.camera(helper).isPowered()))
			.thenExecute(() -> {
				try {
					station.camera(helper).setScanCharge(2000.0);
					helper.assertValueEqual(origin.ship().trySeat(viewer, CameraGameTests.SEAT), InteractionResult.SUCCESS, "assis au poste");
					helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée");
					viewer.clearMessages();
					helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.LOCK), "verrouillage");
					TargetLock lock = station.camera(helper).rawLock();
					helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.SHIP && lock.ship().equals(Optional.of(target.getUUID())),
						"verrou de la caméra de la station : " + lock);
					TargetLock atStation = helper.getBlockEntity(stationRemote, RemoteControlBlockEntity.class).rawTargetLock();
					helper.assertTrue(atStation != null && atStation.sameTarget(lock), "commande de la station : " + atStation);
					TargetLock atOrigin = origin.remote(helper).rawTargetLock();
					helper.assertTrue(atOrigin != null && atOrigin.sameTarget(lock), "commande du vaisseau d'origine : " + atOrigin);
					helper.assertTrue(other.remote(helper).rawTargetLock() == null, "autre construction : rien");
					RemoteControlGameTests.assertTold(helper, viewer, "message.spacecraft.camera.lock.locked", "verrou annoncé");
				} finally {
					cleanup(helper, List.of(viewer), origin.ship(), target, other.ship());
				}
			})
			.thenSucceed();
	}

	/** Station de 66 commandes à distance : le verrou en atteint 64, les plus proches de la caméra ; les deux plus lointaines, rien. */
	@GameTest(environment = LINK, maxTicks = 300)
	public void linkedLockCapsAt64(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkCap");
		Station station = station(helper, new BlockPos(1, 1, 2), viewer, true);
		List<BlockPos> remotes = new ArrayList<>();
		for (int y = 1; y <= 6; y++) {
			for (int z = 0; z <= 10; z++) {
				BlockPos pos = new BlockPos(0, y, z);
				Footprints.place(helper, ModBlocks.REMOTE_CONTROL, pos, ShapeOrientation.WEST_UP);
				own(helper, viewer, pos);
				remotes.add(pos);
			}
		}
		TestCleanups.always(helper, () -> remotes.forEach(pos -> helper.setBlock(pos, Blocks.AIR)));
		ShipEntity target = CameraGameTests.target(helper, new BlockPos(8, 1, 2));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(remotes.size(), 66, "66 commandes à distance");
					station.camera(helper).setScanCharge(2000.0);
					helper.assertTrue(enter(viewer, station.ref(helper)), "vue liée");
					CameraViews.LockOutcome outcome = CameraViews.lock(viewer);
					helper.assertTrue(outcome.act() && outcome.lock() != null, "verrou pris : " + outcome);
					helper.assertValueEqual(outcome.controls(), CameraViews.MAX_LOCK_CONTROLS, "plafond de 64 commandes");
					Vec3 eye = station.eye(helper);
					List<BlockPos> byDistance = new ArrayList<>(remotes);
					byDistance.sort(Comparator.comparingDouble(pos -> Vec3.atCenterOf(helper.absolutePos(pos)).distanceToSqr(eye)));
					for (int i = 0; i < byDistance.size(); i++) {
						TargetLock copy = helper.getBlockEntity(byDistance.get(i), RemoteControlBlockEntity.class).rawTargetLock();
						if (i < CameraViews.MAX_LOCK_CONTROLS) {
							helper.assertTrue(copy != null && copy.sameTarget(outcome.lock()), "commande " + i + " (proche) : " + copy);
						} else {
							helper.assertTrue(copy == null, "commande " + i + " (lointaine) : " + copy);
						}
					}
				} finally {
					cleanup(helper, List.of(viewer), target);
				}
			})
			.thenSucceed();
	}

	// --- Plafonds, débit, station hors zone, ticket ------------------------------------------------------------------

	/**
	 * Plafonds de la liste : 17 stations d'une caméra, 16 listées (les plus proches) ; une station de 70 caméras plus proche, 64 caméras
	 * au plus. Débit : une liste par seconde ({@code CAMERA_LIST}).
	 */
	@GameTest(environment = LINK, structure = AutopilotSafetyGameTests.EAST_RUN, maxTicks = 400)
	public void cameraListCappedAndRateLimited(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkCapList");
		List<Station> stations = new ArrayList<>();
		for (int i = 0; i < 17; i++) {
			stations.add(station(helper, new BlockPos(2 + 5 * (i % 9), 1, 1 + 4 * (i / 9)), viewer, true));
		}
		List<BlockPos> wall = new ArrayList<>();
		BlockPos battery = new BlockPos(4, 1, 3);
		helper.setBlock(battery, ModBlocks.BATTERY);
		helper.getBlockEntity(battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(battery.above(), ModBlocks.ANTENNA);
		own(helper, viewer, battery, battery.above());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(stations.stream().allMatch(station -> station.ready(helper)), "stations prêtes"))
			.thenExecute(() -> {
				List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
				helper.assertValueEqual(list.size(), 16, "16 constructions liées au plus : " + list.size());
				Station farthest = stations.stream().max(Comparator.comparingDouble(station -> Vec3.atCenterOf(helper.absolutePos(station.antenna()))
					.distanceToSqr(viewer.position()))).orElseThrow();
				helper.assertTrue(listed(viewer, farthest.ref(helper)) == null, "la plus lointaine n'est pas listée");
				// Mur de 70 caméras (lentilles à l'est) contre la batterie et l'antenne de la station proche : x = 5, z de 2 à 6, y de 1 à 14.
				for (int y = 1; y <= 14; y++) {
					for (int z = 2; z <= 6; z++) {
						BlockPos pos = new BlockPos(5, y, z);
						Footprints.place(helper, ModBlocks.CAMERA, pos, ShapeOrientation.EAST_UP);
						own(helper, viewer, pos);
						wall.add(pos);
					}
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(wall.stream().allMatch(pos -> helper.getBlockEntity(pos, CameraBlockEntity.class).isPowered()),
				"mur de caméras alimenté"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(wall.size(), 70, "70 caméras");
					List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
					helper.assertValueEqual(list.size(), CameraListPayload.MAX_ENTRIES, "64 caméras au plus");
					RateLimits.forget(viewer);
					helper.assertTrue(RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LIST)),
						"première liste");
					helper.assertTrue(!RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LIST)),
						"seconde liste dans la seconde : refusée");
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/**
	 * Station réellement déchargée, à cheval sur deux chunks (caméra dans le chunk voisin de l'antenne) : une seule ligne « hors zone »
	 * (son antenne, sans caméra) ; « Joindre » la charge par le ticket de préparation (chargement seul, rayon 2, au chunk de l'antenne),
	 * puis la liste revient avec ses caméras ; la vue s'ouvre ; le ticket est rendu au plus tard au bout de 100 ticks.
	 */
	@GameTest(environment = LINK_PRELOAD, maxTicks = 900)
	public void preloadUnloadedStationListsItsCameras(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkJoin");
		ServerLevel level = helper.getLevel();
		// Station à cheval sur deux chunks : batterie et antenne au bord est d'un chunk, caméra dans le suivant (la jointure attend la grille
		// complète dans la zone chargée).
		int originX = helper.absolutePos(BlockPos.ZERO).getX();
		BlockPos base = new BlockPos(LONE_FAR.getX() + Math.floorMod(15 - (originX + LONE_FAR.getX()), 16), LONE_FAR.getY(), LONE_FAR.getZ() + 2);
		Hold hold = new Hold(helper, base);
		Station[] station = new Station[1];
		ChunkPos[] chunk = new ChunkPos[1];
		int[] sent = new int[1];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération, comme pour le déchargement plus bas.
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> {
				station[0] = station(helper, base, viewer, true);
				helper.assertTrue(ChunkPos.containing(helper.absolutePos(station[0].camera())).x()
					== ChunkPos.containing(helper.absolutePos(base)).x() + 1, "caméra dans le chunk voisin");
				tune(helper, station[0], "Dépôt", 2000);
			})
			.thenWaitUntil(() -> helper.assertTrue(station[0].ready(helper) && "Dépôt".equals(station[0].entry(helper).label()), "station prête"))
			.thenExecute(() -> {
				chunk[0] = ChunkPos.containing(helper.absolutePos(station[0].antenna()));
				hold.release();
			})
			.thenWaitUntil(() -> {
				// Déchargement par les fils d'E/S (enregistrement du chunk) : sans pause, le serveur de test enchaîne ses ticks plus vite
				// qu'eux (P8, lot B).
				boolean unloaded = level.getChunkSource().getChunkNow(chunk[0].x(), chunk[0].z()) == null;
				if (!unloaded) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(unloaded, "station pas encore déchargée");
			})
			.thenExecute(() -> {
				List<CameraListPayload.Entry> list = CameraDirectory.list(viewer);
				helper.assertValueEqual(list.size(), 1, "une ligne : " + list);
				CameraListPayload.Entry far = list.getFirst();
				helper.assertTrue(!far.loaded() && !far.local() && far.ref().equals(station[0].antennaRef(helper)), "ligne hors zone de l'antenne : " + far);
				helper.assertValueEqual(far.construction(), "Dépôt", "libellé de l'antenne");
				helper.assertValueEqual(far.range(), 2000, "portée de l'antenne");
				sent[0] = CameraDirectory.sentTo(viewer);
				RateLimits.forget(viewer);
				viewer.clearMessages();
				helper.assertTrue(RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.join(far.ref())), "jointure lancée");
				helper.assertTrue(RemotePreload.isPending(viewer), "préparation en cours");
				helper.assertValueEqual(SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.STATION_RADIUS), 1,
					"ticket de préparation au chunk de l'antenne");
				RemoteControlGameTests.assertTold(helper, viewer, "message.spacecraft.remote.join.linking", "liaison annoncée");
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
				CameraListPayload.Entry entry = listed(viewer, station[0].ref(helper));
				if (entry == null || !entry.loaded()) {
					// Échec intermittent observé (liste vide après la jointure) : l'état de la station est donné pour l'enquête.
					TransmitterBlockEntity antenna = station[0].transmitter(helper);
					BlockPos antennaPos = helper.absolutePos(station[0].antenna());
					GpsRegistry registry = GpsRegistry.get(level.getServer());
					GpsEntry.Key key = GpsEntry.Key.world(level.dimension(), antennaPos);
					throw helper.assertionException("caméra de la station listée : " + CameraDirectory.list(viewer) + " ; antenne en marche "
						+ antenna.isWorking() + ", active " + antenna.isActiveNow() + ", hors simulation " + antenna.unsimulatedInWorld()
						+ ", registre " + registry.get(key) + ", poseur " + registry.stationOwner(key) + ", grille "
						+ (StaticGridManager.get(level).gridAt(antennaPos) != null) + ", caméra " + station[0].camera(helper).isPowered()
						+ ", envois " + CameraDirectory.sentTo(viewer) + "/" + sent[0]);
				}
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée de la station jointe");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				station[0].clear(helper);
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemotePreload.isPending(viewer)
				&& SharedTickets.holders(level, RemotePreload.TICKET, chunk[0], RemotePreload.STATION_RADIUS) == 0, "ticket de préparation rendu"))
			.thenExecute(() -> cleanup(helper, List.of(viewer)))
			.thenSucceed();
	}

	/**
	 * Revue du lot 7, B-1 : « Joindre » une station dont la grille attend sa reconstruction (block entities revenues avant la dissolution
	 * de l'ancienne grille, comme des chunks rechargés aussitôt déchargés ; ici, la caméra reposée moins de
	 * {@value StaticGridManager#REBUILD_COOLDOWN} ticks après la construction de la grille). La station n'est pas listée tout de suite,
	 * sans sa caméra : la jointure attend la grille refaite, puis la liste de ce joueur arrive, avec la caméra.
	 */
	@GameTest(environment = LINK, maxTicks = 300)
	public void joinWaitsForRebuiltStationGrid(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkRebuild");
		ServerLevel level = helper.getLevel();
		Station station = station(helper, new BlockPos(3, 1, 2), viewer, true);
		tune(helper, station, "Station B1", 2000);
		int[] sent = new int[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.ready(helper), "station prête"))
			// Première pose : grille refaite (tout de suite, ou à la fin de son délai) ; la seconde tombe dans le délai de la nouvelle.
			.thenExecute(() -> replaceCamera(helper, station, viewer))
			.thenExecuteAfter(2, () -> {
				replaceCamera(helper, station, viewer);
				StaticGridManager manager = StaticGridManager.get(level);
				var grid = manager.gridAt(helper.absolutePos(station.antenna()));
				helper.assertTrue(grid != null && manager.awaitsRebuild(grid) && station.camera(helper).gridContext() == null,
					"caméra reposée, en attente de la grille refaite");
				sent[0] = CameraDirectory.sentTo(viewer);
				RateLimits.forget(viewer);
				viewer.clearMessages();
				helper.assertTrue(RemoteServerHandlers.onCameraRequest(viewer, CameraViewRequestPayload.join(station.antennaRef(helper))),
					"jointure lancée");
				helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0], "aucune liste sans la caméra de la station");
				helper.assertTrue(RemotePreload.isPending(viewer), "jointure en attente de la grille refaite");
			})
			.thenWaitUntil(() -> helper.assertTrue(CameraDirectory.sentTo(viewer) > sent[0], "liste pas encore renvoyée"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(CameraDirectory.sentTo(viewer), sent[0] + 1, "une seule liste");
					List<CameraRef> sentList = CameraDirectory.lastListed(viewer, null);
					helper.assertTrue(sentList != null && sentList.contains(station.ref(helper)), "liste de la station jointe, avec sa caméra : "
						+ sentList);
				} finally {
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}

	/** Caméra de la station retirée puis reposée dans le même tick (block entity neuve, même poseur). */
	private static void replaceCamera(GameTestHelper helper, Station station, ServerPlayer owner) {
		helper.setBlock(station.camera(), Blocks.AIR);
		Footprints.place(helper, ModBlocks.CAMERA, station.camera(), ShapeOrientation.EAST_UP);
		own(helper, owner, station.camera());
	}

	/**
	 * Le ticket de la vue (chargement seul, au chunk de la caméra) est pris à l'ouverture et rendu à la sortie, comme à la perte de
	 * liaison. Station lointaine ({@link #farLane}, hors de la grille des tests : revue du lot 6B, M-g).
	 */
	@GameTest(environment = LINK, maxTicks = 500)
	public void ticketReleasedOnExit(GameTestHelper helper) {
		Probe viewer = viewer(helper, "lkTicket");
		Hold hold = new Hold(helper, farLane(LANE_TICKET).offset(2, 0, 2));
		Station[] station = new Station[1];
		CameraViewTicket[] ticket = new CameraViewTicket[1];
		helper.onEachTick(() -> {
			hold.tick();
			RemoteViewGameTests.client(viewer);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Chunks neufs, générés loin de la grille : pause des fils de génération (P8, lot B).
				boolean ready = hold.ready();
				if (!ready) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(ready, "zone de la station pas encore chargée");
			})
			.thenExecute(() -> station[0] = station(helper, farLane(LANE_TICKET).offset(2, 0, 2), viewer, true))
			.thenWaitUntil(() -> helper.assertTrue(station[0].ready(helper), "station prête"))
			.thenExecute(() -> {
				ServerLevel level = helper.getLevel();
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue liée");
				ticket[0] = CameraViews.ticketOf(viewer);
				ChunkPos camera = ChunkPos.containing(BlockPos.containing(station[0].eye(helper)));
				helper.assertTrue(ticket[0] != null && ticket[0].chunk().equals(camera), "ticket au chunk de la caméra : " + ticket[0]);
				helper.assertValueEqual(ticket[0].radius(), CameraViewTicket.radius(level), "rayon : min(distance de vue, réglage)");
				helper.assertValueEqual(SharedTickets.holders(level, CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 1, "ticket pris");
				helper.assertTrue(request(viewer, CameraViewRequestPayload.Op.EXIT), "sortie");
				helper.assertValueEqual(SharedTickets.holders(level, CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0, "ticket rendu");
				helper.assertTrue(CameraViews.ticketOf(viewer) == null, "plus de ticket");
				helper.assertTrue(enter(viewer, station[0].ref(helper)), "vue rouverte");
				station[0].transmitter(helper).setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(!CameraViews.isViewing(viewer), "vue encore ouverte"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(SharedTickets.holders(helper.getLevel(), CameraViewTicket.TICKET, ticket[0].chunk(), ticket[0].radius()), 0,
						"perte de liaison : ticket rendu");
				} finally {
					hold.release();
					cleanup(helper, List.of(viewer));
				}
			})
			.thenSucceed();
	}
}
