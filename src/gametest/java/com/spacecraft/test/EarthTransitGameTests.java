package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.gps.personal.EarthGps;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.earth.EarthFace;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.orbit.OrbitMapping;
import com.spacecraft.space.orbit.OrbitState;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.orbit.PlayerTransit;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.transit.TransitPlan;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Entrée dans la Terre et montée (P6C_DESIGN, étape 5), côté serveur. Le serveur de GameTest n'a pas l'espace :
 * l'environnement {@code earth_transit} fait jouer la tranche 0 par l'End, la Terre de test ({@link #TEST_EARTH}, h = 16,
 * k = 8, L = 256, ancre à l'origine) y est loin de l'île centrale et des structures, et l'Overworld d'arrivée d'une rentrée
 * est joué par le Nether (y = 1168 : au-dessus de son plafond, dans le vide). Les montées partent de l'overworld, près de
 * l'origine (chunks forcés par le test), là où la carte de test couvre l'Overworld.
 *
 * <p>Les états de départ et d'arrivée sont relevés dans le tick même du transfert ({@link TransitCapture}). Les points
 * d'entrée de chaque test sont sur des faces ou des zones différentes : les arrivées dans le Nether ne se recouvrent pas
 * (chunks forcés par test, sans compteur).
 */
public class EarthTransitGameTests {
	static final String EARTH_TRANSIT = "spacecraft-test:earth_transit";
	/** Terre de test : centre (600, 160, 600) dans l'End (vide entre l'île centrale et les îles extérieures), h = 16, k = 8. */
	public static final EarthLayout TEST_EARTH = new EarthLayout(600.0, 160.0, 600.0, 16.0, 8.0, 0.0, 0.0);
	/** Chunks de l'End forcés par l'environnement autour de la Terre de test (blocs 512 à 703 en x et z). */
	private static final int EARTH_CHUNK_MIN = 32;
	private static final int EARTH_CHUNK_MAX = 43;
	private static final double EPS = 1.0e-9;

	// --- Environnement ---------------------------------------------------------------------------

	/** Force (ou rend) les chunks de l'End autour de la Terre de test : arrivées des montées et approches des rentrées. */
	static void forceEarthChunks(MinecraftServer server, boolean force) {
		ServerLevel end = server.getLevel(Level.END);
		if (end == null) {
			return;
		}
		for (int x = EARTH_CHUNK_MIN; x <= EARTH_CHUNK_MAX; x++) {
			for (int z = EARTH_CHUNK_MIN; z <= EARTH_CHUNK_MAX; z++) {
				end.setChunkForced(x, z, force);
			}
		}
	}

	/** Chunks d'un niveau complets autour du point (±2), entités chargées, point simulé (sans les forcer). */
	static boolean areaReady(ServerLevel level, Vec3 point) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -2; dx <= 2; dx++) {
			for (int dz = -2; dz <= 2; dz++) {
				if (level.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null
					|| !level.areEntitiesLoaded(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz))) {
					OrbitGameTests.letLoadersWork();
					return false;
				}
			}
		}
		if (!level.isPositionEntityTicking(BlockPos.containing(point))) {
			OrbitGameTests.letLoadersWork();
			return false;
		}
		return true;
	}

	/** Force les chunks de l'overworld autour d'un point (montées près de l'origine, loin des structures). */
	static void forceOverworld(ServerLevel overworld, Vec3 point, boolean force) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				overworld.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
			}
		}
	}

	// --- Vaisseaux et joueurs -----------------------------------------------------------------------

	/** Bloc d'armure de {@code sx × sy × sz} créé dans {@code level}, centre de masse en {@code center}, orientation identité. */
	static ShipEntity box(GameTestHelper helper, ServerLevel level, Vec3 center, int sx, int sy, int sz) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sx - 1, sy - 1, sz - 1)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(center));
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		ship.setPose(new Vector3d(center.x, center.y, center.z), new Quaterniond());
		return ship;
	}

	/** Pont de 5 × 5 avec un poste de pilotage tourné au sud en (2, 1, 0), créé dans la structure de test. */
	static ShipEntity crewedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		Cockpits.put(storage, COCKPIT, Direction.SOUTH);
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(1, 3, 1)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Poste de pilotage du {@link #crewedShip} (local) et pieds du joueur attaché sur son pont. */
	static final BlockPos COCKPIT = new BlockPos(2, 1, 0);
	static final Vec3 WALKER_FEET = new Vec3(1.5, 1.0, 3.5);

	/** Joueur fictif (survie) téléporté dans {@code level} en {@code feet}, téléportation acquittée comme par un client. */
	static ServerPlayer playerIn(GameTestHelper helper, ServerLevel level, Vec3 feet, float yaw, float pitch) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer moved = player.teleport(new TeleportTransition(level, feet, Vec3.ZERO, yaw, pitch, TeleportTransition.DO_NOTHING));
		helper.assertTrue(moved != null && moved.level() == level, "joueur téléporté dans " + level.dimension().identifier());
		ShipAttachGameTests.acceptTeleport(moved);
		return moved;
	}

	static @Nullable ShipEntity shipIn(ServerLevel level, UUID uuid) {
		return level.getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	static void assertVec(GameTestHelper helper, Vec3 expected, Vec3 actual, double eps, String what) {
		helper.assertTrue(expected.distanceTo(actual) <= eps, what + " : " + actual + " ≠ " + expected + " (écart " + expected.distanceTo(actual) + ")");
	}

	/** Écart entre deux orientations (au signe du quaternion près). */
	static double quaternionError(Quaterniondc a, Quaterniondc b) {
		double same = Math.sqrt(sq(a.x() - b.x()) + sq(a.y() - b.y()) + sq(a.z() - b.z()) + sq(a.w() - b.w()));
		double opposite = Math.sqrt(sq(a.x() + b.x()) + sq(a.y() + b.y()) + sq(a.z() + b.z()) + sq(a.w() + b.w()));
		return Math.min(same, opposite);
	}

	private static double sq(double v) {
		return v * v;
	}

	private static Vec3 rotate(Quaterniondc rotation, Vec3 v) {
		Vector3d r = rotation.transform(new Vector3d(v.x, v.y, v.z));
		return new Vec3(r.x, r.y, r.z);
	}

	/** Point d'Overworld (Nether en test) d'un point d'entrée de la Terre de test, à la hauteur de rentrée prévue. */
	private static Vec3 overworldArrival(EarthMapping.SurfacePoint entry, double penetration) {
		EarthMapping.OverworldPoint point = EarthMapping.toOverworld(TEST_EARTH, entry);
		return new Vec3(point.x(), 1168.0 - Math.clamp(penetration, 0.0, EarthLayout.maxArrivalPenetration), point.z());
	}

	/** Pénétration d'une boîte par une face de la Terre de test. */
	private static double penetration(EarthFace face, AABB box) {
		return EarthMapping.penetration(TEST_EARTH, face, new Vec3(box.minX, box.minY, box.minZ), new Vec3(box.maxX, box.maxY, box.maxZ));
	}

	// --- 1. Dessus ---------------------------------------------------------------------------------

	/**
	 * Entrée par le dessus (rotation identité) : le point d'entrée est noté au premier déclenchement (2 blocs de
	 * pénétration), l'arrivée dans l'Overworld (Nether en test) est à son point correspondant ±1, à y = 1168 − pénétration,
	 * même vitesse à 1e-9.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void entryThroughTheTopFace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 start = new Vec3(596.5, 181.5, 595.5);
		Vec3 expected = new Vec3(-23.0, 1160.0, -34.0);
		OrbitGameTests.forceNether(nether, expected, true);
		ShipEntity[] ship = new ShipEntity[1];
		EarthMapping.SurfacePoint[] entry = new EarthMapping.SurfacePoint[1];
		TransitCapture[] capture = new TransitCapture[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, start) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = box(helper, end, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setVelocity(new Vector3d(1.0, -10.0, 0.5));
			})
			.thenWaitUntil(() -> {
				if (entry[0] == null && !ship[0].isRemoved()) {
					entry[0] = OrbitTransitions.entryPoint(ship[0]);
				}
				helper.assertTrue(shipIn(nether, ship[0].getUUID()) != null, "pas encore arrivé (état " + OrbitTransitions.state(ship[0]) + ")");
			})
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				ShipEntity arrived = shipIn(nether, uuid);
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null && entry[0] != null, "passage non relevé");
				helper.assertValueEqual(entry[0].face(), EarthFace.TOP, "face d'entrée");
				Vec3 target = overworldArrival(entry[0], penetration(EarthFace.TOP, departure.box()));
				// Position relevée au passage (le vaisseau a déjà avancé d'un tick dans le Nether quand le test la relit).
				Vec3 at = arrival.position();
				helper.assertTrue(Math.abs(at.x - target.x) <= 1.0 && Math.abs(at.z - target.z) <= 1.0, "point d'arrivée " + at + " ≠ " + target);
				helper.assertTrue(Math.abs(arrival.position().y - target.y) < EPS, "y = 1168 − pénétration : " + arrival.position().y + " ≠ " + target.y);
				assertVec(helper, departure.velocity(), arrival.velocity(), EPS, "vitesse");
				helper.assertTrue(quaternionError(departure.rotation(), arrival.rotation()) < EPS, "rotation identité par le dessus");
				SpaceCraft.LOGGER.info("[EarthTransitTest] dessus : entrée {}, arrivée {} (écart horizontal {})", entry[0].position(), at,
					String.format(Locale.ROOT, "%.2e", Math.hypot(at.x - target.x, at.z - target.z)));
				capture[0].close();
				arrived.discard();
				OrbitGameTests.forceNether(nether, expected, false);
			})
			.thenSucceed();
	}

	// --- 2. Face est ---------------------------------------------------------------------------------

	/**
	 * Entrée par la face est d'un vaisseau piloté, un second joueur attaché sur le pont : la vitesse vers la face devient
	 * une descente de même norme, orientation {@code R_f·q} et vitesse angulaire {@code R_f·ω} à 1e-9 ; le pilote est rassis
	 * au même poste, le joueur attaché aux mêmes pieds.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void entryThroughTheEastFaceRotatesTheFrame(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 start = new Vec3(622.0, 172.0, 603.0);
		Vec3 expected = new Vec3(160.0, 1160.0, 24.0);
		OrbitGameTests.forceNether(nether, expected, true);
		ShipEntity original = crewedShip(helper);
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		ShipEntity[] ship = new ShipEntity[1];
		EarthMapping.SurfacePoint[] entry = new EarthMapping.SurfacePoint[1];
		TransitCapture capture = TransitCapture.watch(original.getUUID());
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertTrue(original.trySeat(pilot, COCKPIT).consumesAction(), "pilote assis");
				helper.assertTrue(ServerShipAttachments.serverAttach(walker, original, WALKER_FEET, 90.0F, 0.0F), "joueur attaché");
			})
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, start) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				// Mise en place dans l'End (simple déplacement, équipage compris), orientation quelconque, lancé vers la face.
				ship[0] = ShipTransfer.transfer(original, end, start, null);
				helper.assertTrue(ship[0] != null, "mise en place dans l'End refusée");
				ship[0].setPose(new Vector3d(start.x, start.y, start.z), new Quaterniond().rotationY(0.4));
				ship[0].setVelocity(new Vector3d(-10.0, 0.0, 0.0));
				ship[0].setAngularVelocity(new Vector3d(0.0, 0.15, 0.0));
				capture.clear();
			})
			.thenWaitUntil(() -> {
				if (entry[0] == null && !ship[0].isRemoved()) {
					entry[0] = OrbitTransitions.entryPoint(ship[0]);
				}
				helper.assertTrue(shipIn(nether, ship[0].getUUID()) != null, "pas encore arrivé (état " + OrbitTransitions.state(ship[0]) + ")");
			})
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				ShipEntity arrived = shipIn(nether, uuid);
				TransitCapture.State departure = capture.departure(uuid);
				TransitCapture.State arrival = capture.arrival(uuid);
				helper.assertTrue(departure != null && arrival != null && entry[0] != null, "passage non relevé");
				helper.assertValueEqual(entry[0].face(), EarthFace.EAST, "face d'entrée");
				Quaterniondc rotation = EarthFace.EAST.rotationToOverworld();
				assertVec(helper, rotate(rotation, departure.velocity()), arrival.velocity(), EPS, "vitesse tournée");
				helper.assertTrue(arrival.velocity().y < -9.0 && Math.abs(arrival.velocity().length() - departure.velocity().length()) < EPS,
					"vers la face → descente de même norme : " + arrival.velocity());
				assertVec(helper, rotate(rotation, departure.angularVelocity()), arrival.angularVelocity(), EPS, "vitesse angulaire tournée");
				Quaterniond expectedRotation = new Quaterniond(rotation).mul(departure.rotation());
				helper.assertTrue(quaternionError(expectedRotation, arrival.rotation()) < EPS, "orientation R·q : " + arrival.rotation());
				Vec3 target = overworldArrival(entry[0], penetration(EarthFace.EAST, departure.box()));
				Vec3 at = arrival.position();
				helper.assertTrue(Math.abs(at.x - target.x) <= 1.0 && Math.abs(at.z - target.z) <= 1.0 && Math.abs(at.y - target.y) < EPS,
					"arrivée " + at + " ≠ " + target);
				ServerPlayer seated = nether.getServer().getPlayerList().getPlayer(pilot.getUUID());
				helper.assertTrue(seated != null && seated.level() == nether && seated.getVehicle() == arrived, "pilote rassis");
				helper.assertTrue(COCKPIT.equals(arrived.seats().seatOf(seated.getId())), "même poste");
				ServerPlayer onDeck = nether.getServer().getPlayerList().getPlayer(walker.getUUID());
				ShipAttachment attachment = onDeck == null ? null : ShipAttachable.of(onDeck);
				helper.assertTrue(attachment != null && attachment.shipId == arrived.getId(), "joueur ré-attaché");
				helper.assertTrue(attachment.feet.distanceTo(WALKER_FEET) < EPS, "mêmes pieds : " + attachment.feet);
				capture.close();
				nether.getServer().getPlayerList().remove(seated);
				nether.getServer().getPlayerList().remove(onDeck);
				arrived.discard();
				OrbitGameTests.forceNether(nether, expected, false);
			})
			.thenSucceed();
	}

	// --- 3. Groupe amarré ----------------------------------------------------------------------------

	/**
	 * Groupe amarré entré par la face sud : les deux membres arrivent, le groupe se reforme, la transformation relative est
	 * conservée à 1e-9 près (précision des coordonnées comprise), chaque membre tourné de {@code R_f}.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void dockedGroupEntersThroughASideFace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 start = new Vec3(603.0, 172.0, 623.0);
		Vec3 expected = new Vec3(28.0, 1160.0, 160.0);
		OrbitGameTests.forceNether(nether, expected, true);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 3, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		UUID a = pair.a().getUUID();
		UUID b = pair.b().getUUID();
		TransitCapture capture = TransitCapture.watch(a, b);
		LocalTransform[] before = new LocalTransform[1];
		ShipEntity[] frame = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, start) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe formé : " + cluster);
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), end, start, null) != null, "mise en place dans l'End refusée");
			})
			.thenWaitUntil(() -> {
				ShipEntity inEnd = shipIn(end, a);
				ShipCluster cluster = inEnd == null ? null : DockingTests.cluster(inEnd);
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe pas encore reformé dans l'End");
			})
			.thenExecute(() -> {
				ShipEntity inEnd = shipIn(end, a);
				ShipCluster cluster = DockingTests.cluster(inEnd);
				frame[0] = cluster.frame();
				before[0] = DockingTests.relative(shipIn(end, b), inEnd);
				capture.clear();
				frame[0].setVelocity(new Vector3d(0.0, 0.0, -8.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(shipIn(nether, a) != null && shipIn(nether, b) != null,
				"pas encore arrivés (état " + OrbitTransitions.state(frame[0]) + ")"))
			.thenExecute(() -> {
				ShipEntity arrivedA = shipIn(nether, a);
				ShipEntity arrivedB = shipIn(nether, b);
				ShipCluster reformed = DockingTests.cluster(arrivedA);
				helper.assertTrue(reformed != null && reformed.contains(arrivedB), "groupe reformé dans la destination : " + reformed);
				double deviation = DockingTests.deviation(DockingTests.relative(arrivedB, arrivedA), before[0]);
				helper.assertTrue(deviation < DockingTests.precision(arrivedA), "poses relatives conservées : écart " + deviation);
				Quaterniondc rotation = EarthFace.SOUTH.rotationToOverworld();
				for (UUID member : new UUID[] {a, b}) {
					TransitCapture.State departure = capture.departure(member);
					TransitCapture.State arrival = capture.arrival(member);
					helper.assertTrue(departure != null && arrival != null, "passage du membre " + member + " non relevé");
					helper.assertTrue(quaternionError(new Quaterniond(rotation).mul(departure.rotation()), arrival.rotation()) < EPS, "membre tourné de R_f");
				}
				TransitCapture.State frameArrival = capture.arrival(frame[0].getUUID());
				helper.assertTrue(frameArrival.velocity().y < -7.9, "vers la face sud → descente : " + frameArrival.velocity());
				SpaceCraft.LOGGER.info("[EarthTransitTest] groupe : écart des poses relatives {}", String.format(Locale.ROOT, "%.2e", deviation));
				capture.close();
				arrivedA.discard();
				arrivedB.discard();
				OrbitGameTests.forceNether(nether, expected, false);
			})
			.thenSucceed();
	}

	// --- 4. Joueur seul ------------------------------------------------------------------------------

	/**
	 * Joueur seul (jetpack) entré par la face ouest : même déclencheur sur sa boîte (2 blocs), arrivée au point
	 * correspondant à y = 1168 − pénétration, vitesse tournée vers le bas, regard tourné.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void playerAloneEntersTheEarth(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 feet = new Vec3(586.5, 172.0, 597.0);
		Vec3 expected = new Vec3(-160.0, 1160.0, -24.0);
		OrbitGameTests.forceNether(nether, expected, true);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, feet) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				// Pieds 2,5 blocs dans la face ouest (x = 584) : la boîte (±0,3) la pénètre de 2,8.
				player[0] = playerIn(helper, end, feet, -90.0F, 0.0F);
				player[0].setKnownMovement(new Vec3(0.4, 0.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == nether, "joueur pas encore passé (" + player[0].level().dimension().identifier() + ")"))
			.thenExecute(() -> {
				EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(TEST_EARTH, feet);
				helper.assertValueEqual(entry.face(), EarthFace.WEST, "face d'entrée");
				Vec3 target = overworldArrival(entry, 2.8);
				assertVec(helper, target, player[0].position(), 1.0e-6, "arrivée du joueur");
				// Compteurs propres à ce joueur : les compteurs globaux changent sous les tests qui tournent en parallèle.
				helper.assertValueEqual(PlayerTransit.transitsOf(player[0].getUUID()), 1, "passage compté pour ce joueur");
				helper.assertTrue(PlayerTransit.lastKindOf(player[0].getUUID()) == TransitPlan.Kind.ORBIT_DOWN,
					"genre du passage : " + PlayerTransit.lastKindOf(player[0].getUUID()));
				assertVec(helper, new Vec3(0.0, -0.4, 0.0), player[0].getDeltaMovement(), 1.0e-9, "vitesse tournée vers le bas");
				helper.assertTrue(Math.abs(player[0].getXRot() - 90.0F) < 0.01F, "regard tourné vers le bas : " + player[0].getXRot());
				nether.getServer().getPlayerList().remove(player[0]);
				OrbitGameTests.forceNether(nether, expected, false);
			})
			.thenSucceed();
	}

	// --- 5. Attente ----------------------------------------------------------------------------------

	/**
	 * Destination pas prête (retenue par le test) : le vaisseau continue son vol dans la Terre, le point d'entrée noté au
	 * premier déclenchement ne bouge pas ; une fois la destination prête, l'arrivée correspond à ce point, pas à la position
	 * courante. L'attente n'est levée qu'une fois les chunks de l'arrivée (celle du point noté) complets : sinon, la Terre de
	 * test ne faisant que 32 blocs, le vaisseau pourrait en ressortir avant leur génération (temps réel) et ne jamais
	 * descendre (point oublié en sortant de la Terre).
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void waitingKeepsTheEntryPointFrozen(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 start = new Vec3(606.5, 178.5, 603.5);
		// Arrivée prévue : entrée par le dessus vers z ≈ 610,5 (2,3 s à −1,5 m/s pour 2 blocs de pénétration, 3 m/s en z).
		Vec3 expected = new Vec3(52.0, 1160.0, 84.0);
		OrbitGameTests.forceNether(nether, expected, true);
		ShipEntity[] ship = new ShipEntity[1];
		EarthMapping.SurfacePoint[] entry = new EarthMapping.SurfacePoint[1];
		Vec3[] frozenArrival = new Vec3[1];
		double[] currentZ = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, start) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = box(helper, end, start, 3, 2, 3);
				TestHooks.holdTransit(ship[0].getUUID(), true);
				ship[0].setVelocity(new Vector3d(0.0, -1.5, 3.0));
			})
			.thenWaitUntil(() -> {
				EarthMapping.SurfacePoint now = OrbitTransitions.entryPoint(ship[0]);
				if (entry[0] == null) {
					entry[0] = now;
				}
				helper.assertTrue(entry[0] != null, "pas encore entré");
				helper.assertTrue(now == entry[0], "point d'entrée déplacé pendant l'attente : " + now + " ≠ " + entry[0]);
				helper.assertValueEqual(OrbitTransitions.state(ship[0]), OrbitState.WAITING, "état d'attente");
				helper.assertTrue(ship[0].getZ() - entry[0].position().z >= 3.0, "le vaisseau n'a pas encore assez avancé dans la Terre");
				EarthMapping.OverworldPoint frozen = EarthMapping.toOverworld(TEST_EARTH, entry[0]);
				frozenArrival[0] = new Vec3(frozen.x(), 1160.0, frozen.z());
				helper.assertTrue(OrbitGameTests.netherReady(nether, frozenArrival[0]), "destination du point noté pas encore générée");
			})
			.thenExecute(() -> {
				helper.assertTrue(ship[0].level() == end && !ship[0].isRemoved(), "passé malgré la destination retenue");
				currentZ[0] = ship[0].getZ();
				TestHooks.holdTransit(ship[0].getUUID(), false);
			})
			.thenWaitUntil(() -> helper.assertTrue(shipIn(nether, ship[0].getUUID()) != null, "pas encore arrivé après la levée de l'attente"))
			.thenExecute(() -> {
				ShipEntity arrived = shipIn(nether, ship[0].getUUID());
				EarthMapping.OverworldPoint frozen = EarthMapping.toOverworld(TEST_EARTH, entry[0]);
				EarthMapping.OverworldPoint current = EarthMapping.toOverworld(TEST_EARTH, EarthFace.TOP, ship[0].getX(), ship[0].getY(), currentZ[0]);
				helper.assertTrue(Math.abs(arrived.getX() - frozen.x()) <= 1.0 && Math.abs(arrived.getZ() - frozen.z()) <= 1.0,
					"arrivée " + arrived.position() + " ≠ point d'entrée noté (" + frozen.x() + ", " + frozen.z() + ")");
				helper.assertTrue(Math.abs(current.z() - frozen.z()) >= 20.0, "la position courante aurait donné une autre arrivée");
				arrived.discard();
				OrbitGameTests.forceNether(nether, expected, false);
				OrbitGameTests.forceNether(nether, frozenArrival[0], false);
			})
			.thenSucceed();
	}

	// --- 6. Montée -----------------------------------------------------------------------------------

	/**
	 * Montée depuis l'Overworld par la face est (a = 200 > L/2) : arrivée devant le point correspondant, la boîte à 48 +
	 * dépassement de la face (1e-9), orientation {@code R_fᵀ·q}, vitesse vers le haut devenue une vitesse qui s'éloigne de
	 * la face ; pas de retour (toujours dans l'End et plus loin de la Terre après le délai).
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void ascentArrivesAboveTheCorrespondingPoint(GameTestHelper helper) {
		ServerLevel overworld = helper.getLevel();
		ServerLevel end = OrbitGameTests.end(helper);
		Vec3 start = new Vec3(200.5, 1198.0, 0.5);
		Vec3 expected = new Vec3(665.0, 167.0, 600.0);
		forceOverworld(overworld, start, true);
		ShipEntity[] ship = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		double[] distance = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(overworld, start) && areaReady(end, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = box(helper, overworld, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setVelocity(new Vector3d(0.0, 10.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(shipIn(end, ship[0].getUUID()) != null, "pas encore monté (état " + OrbitTransitions.state(ship[0]) + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				EarthMapping.SurfacePoint surface = EarthMapping.toEarth(TEST_EARTH, departure.position().x, departure.position().z);
				helper.assertValueEqual(surface.face(), EarthFace.EAST, "face surplombée");
				helper.assertFalse(surface.outsideMap(), "dans la carte");
				double overshoot = OrbitMapping.overshoot(departure.position().y);
				double gap = arrival.box().minX - TEST_EARTH.maxX();
				helper.assertTrue(Math.abs(gap - (EarthLayout.spaceArrivalGap + overshoot)) < EPS, "écart à la face " + gap + " ≠ 48 + " + overshoot);
				helper.assertTrue(Math.abs(arrival.position().y - surface.position().y) < EPS
					&& Math.abs(arrival.position().z - surface.position().z) < EPS, "au droit du point correspondant : " + arrival.position());
				Quaterniondc rotation = EarthFace.EAST.rotationToSpace();
				helper.assertTrue(quaternionError(new Quaterniond(rotation).mul(departure.rotation()), arrival.rotation()) < EPS, "orientation R_fᵀ·q");
				assertVec(helper, rotate(rotation, departure.velocity()), arrival.velocity(), EPS, "vitesse tournée");
				helper.assertTrue(arrival.velocity().x > 9.9, "s'éloigne de la face : " + arrival.velocity());
				distance[0] = EarthMapping.distanceToSurface(TEST_EARTH, arrival.position());
				capture[0].close();
			})
			.thenExecuteAfter(60, () -> {
				ShipEntity inEnd = shipIn(end, ship[0].getUUID());
				helper.assertTrue(inEnd != null, "le vaisseau a quitté l'End (retour)");
				helper.assertTrue(EarthMapping.distanceToSurface(TEST_EARTH, inEnd.position()) > distance[0] + 10.0, "ne s'éloigne pas de la Terre");
				helper.assertValueEqual(OrbitTransitions.state(inEnd), OrbitState.NONE, "aucun passage en vue");
				inEnd.discard();
				forceOverworld(overworld, start, false);
			})
			.thenSucceed();
	}

	// --- 7. Hors carte -------------------------------------------------------------------------------

	/**
	 * Montée hors de la carte orbitale (x à 2 000 de l'ancre, carte ±384) : arrivée au-dessus du point de bord (face est,
	 * arête du bas), message « Hors de la carte orbitale ».
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void ascentOutsideTheMapIsClamped(GameTestHelper helper) {
		ServerLevel overworld = helper.getLevel();
		ServerLevel end = OrbitGameTests.end(helper);
		Vec3 start = new Vec3(2000.5, 1201.0, 0.5);
		Vec3 expected = new Vec3(665.0, 144.0, 600.0);
		forceOverworld(overworld, start, true);
		ShipEntity[] ship = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(overworld, start) && areaReady(end, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = box(helper, overworld, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				TransitPlan plan = OrbitTransitions.currentPlan(ship[0]);
				helper.assertTrue(plan != null && plan.kind() == TransitPlan.Kind.ORBIT_UP, "montée prévue : " + plan);
				helper.assertValueEqual(((TranslatableContents) plan.message().getContents()).getKey(), "message.spacecraft.orbit.outside_map", "message");
				helper.assertTrue(plan.surface() != null && plan.surface().outsideMap(), "drapeau hors carte");
			})
			.thenWaitUntil(() -> helper.assertTrue(shipIn(end, ship[0].getUUID()) != null, "pas encore monté (état " + OrbitTransitions.state(ship[0]) + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				EarthMapping.SurfacePoint surface = EarthMapping.toEarth(TEST_EARTH, departure.position().x, departure.position().z);
				helper.assertTrue(surface.outsideMap() && surface.face() == EarthFace.EAST, "bord est : " + surface);
				helper.assertTrue(Math.abs(surface.position().y - TEST_EARTH.minY()) < EPS, "arête du bas de la face est");
				double gap = arrival.box().minX - TEST_EARTH.maxX();
				helper.assertTrue(Math.abs(gap - (EarthLayout.spaceArrivalGap + OrbitMapping.overshoot(departure.position().y))) < EPS, "écart " + gap);
				helper.assertTrue(Math.abs(arrival.position().y - surface.position().y) < EPS, "au droit du point de bord");
				capture[0].close();
				shipIn(end, uuid).discard();
				forceOverworld(overworld, start, false);
			})
			.thenSucceed();
	}

	// --- 8. Points GPS personnels vus sur la Terre ---------------------------------------------------------------------

	/**
	 * Point GPS personnel de l'Overworld vu sur le dessus (docs/SOCIAL_DESIGN.md §13) : le serveur ne l'envoie pas dans l'espace
	 * (pas de double compte au HUD), sa pastille est sur le dessus ; un joueur qui se laisse tomber à son aplomb, pieds enfoncés
	 * de 2,5 blocs, arrive exactement en (x, z) du point, à y = 1168 − 2,5.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void personalPointOnTheTopIsReachedByDescent(GameTestHelper helper) {
		descendOntoPersonalPoint(helper, new Vec3(-72.5, 64.0, 88.25), EarthFace.TOP);
	}

	/**
	 * Point GPS personnel de l'Overworld vu dans un quadrant du dessous (coin nord-ouest de la carte, miroir nord-sud) : un joueur
	 * qui monte à son aplomb, la tête 2,5 blocs dans la Terre, arrive exactement en (x, z) du point.
	 */
	@GameTest(environment = EARTH_TRANSIT, maxTicks = 3000)
	public void personalPointUnderTheEarthIsReachedByDescent(GameTestHelper helper) {
		descendOntoPersonalPoint(helper, new Vec3(-200.5, 64.0, 230.75), EarthFace.BOTTOM);
	}

	/**
	 * Point ajouté au carnet d'un joueur fictif dans l'End (tranche 0 en test) : absent des marqueurs du serveur, projeté sur
	 * {@code face} par {@link EarthGps#select} ; le joueur est placé à l'aplomb de la pastille, sa boîte enfoncée de 2,5 blocs par
	 * cette face et lancé vers la Terre ; arrivée dans le Nether (l'Overworld en test) au point même. Arrivées choisies hors des
	 * chunks forcés par les autres tests de l'environnement.
	 */
	private static void descendOntoPersonalPoint(GameTestHelper helper, Vec3 at, EarthFace face) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		MinecraftServer server = helper.getLevel().getServer();
		PersonalGps point = new PersonalGps(UUID.randomUUID(), "Terre " + face, "", Level.OVERWORLD, at, GpsCoordinates.DEFAULT_COLOR, true, 0L,
			Optional.empty(), Optional.empty());
		List<EarthGps.EarthPoint> seen = EarthGps.select(List.of(point), TEST_EARTH, 0, Vec3.ZERO);
		helper.assertTrue(seen.size() == 1 && seen.getFirst().face() == face, "point projeté sur " + face + " : " + seen);
		Vec3 global = seen.getFirst().global();
		helper.assertTrue(seen.getFirst().position().equals(global), "tranche 0 : repère global");
		// Dessus : pieds 2,5 blocs sous le plan ; dessous : pieds 0,7 bloc au-dessus du plan, la boîte (1,8) le dépasse de 2,5.
		Vec3 feet = face == EarthFace.TOP ? global.subtract(face.normal().scale(2.5)) : global.add(0.0, 0.7, 0.0);
		Vec3 expected = new Vec3(at.x, 1168.0 - 2.5, at.z);
		OrbitGameTests.forceNether(nether, expected, true);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(areaReady(end, feet) && OrbitGameTests.netherReady(nether, expected), "chunks pas encore prêts"))
			.thenExecute(() -> {
				player[0] = playerIn(helper, end, feet, 0.0F, face == EarthFace.TOP ? 90.0F : -90.0F);
				helper.assertTrue(PersonalGpsData.get(server).add(player[0].getUUID(), point), "point ajouté au carnet");
				List<GpsMarkersPayload.Marker> markers = PersonalGpsService.markers(player[0]);
				helper.assertTrue(markers.isEmpty(), "le serveur ne montre pas le point de l'Overworld dans l'espace : " + markers);
				EarthMapping.SurfacePoint entry = EarthMapping.entryPoint(TEST_EARTH, feet);
				helper.assertValueEqual(entry.face(), face, "face d'entrée");
				helper.assertTrue(Math.abs(penetration(face, player[0].getBoundingBox()) - 2.5) < 1.0e-6, "boîte enfoncée de 2,5 blocs");
				Vec3 inward = face.normal().reverse().scale(0.4);
				player[0].setKnownMovement(inward);
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == nether, "joueur pas encore passé (" + player[0].level().dimension().identifier() + ")"))
			.thenExecute(() -> {
				Vec3 arrived = player[0].position();
				helper.assertTrue(Math.abs(arrived.x - at.x) <= 1.0e-6 && Math.abs(arrived.z - at.z) <= 1.0e-6,
					"arrivée " + arrived + " au lieu de (" + at.x + ", " + at.z + ")");
				helper.assertTrue(Math.abs(arrived.y - expected.y) <= 1.0e-6, "y = 1168 − 2,5 : " + arrived.y);
				SpaceCraft.LOGGER.info("[EarthTransitTest] point GPS {} : pastille {}, arrivée {}", face, global, arrived);
				helper.assertValueEqual(PersonalGpsData.get(server).remove(player[0].getUUID(), List.of(point.id())), 1, "point retiré du carnet");
				server.getPlayerList().remove(player[0]);
				OrbitGameTests.forceNether(nether, expected, false);
			})
			.thenSucceed();
	}
}
