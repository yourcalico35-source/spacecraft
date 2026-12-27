package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipTopologyHooks;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ExtractedBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.core.TestHooks;
import com.spacecraft.space.orbit.ShipTransfer;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Socle P8 (lot 0, P8_DESIGN §15) : physique des vaisseaux en fin de tick du niveau ({@link ShipPhysicsWorld}), pose
 * diffusée = pose de fin de tick, passagers placés à la pose finale, {@code /tick freeze}, crochet de transit orbital,
 * blocs en masse (copie, retrait relocalisé, import), et mesures de coût de la physique d'un vaisseau de 5 000 blocs (§16,
 * journal {@code [ShipPerf]}).
 */
public class ShipPhysicsWorldGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String TICK_FREEZE = "spacecraft-test:tick_freeze";
	private static final String SHIP_PERF = "spacecraft-test:ship_perf";

	/** Vaisseaux tenus éveillés sans force (mesure de la physique au contact du sol). */
	private static final Set<ShipEntity> KEEP_AWAKE = Collections.newSetFromMap(new WeakHashMap<>());
	/**
	 * Passages de la phase par défaut de fin de tick du niveau pour un vaisseau observé : {@code [0]} après sa physique
	 * (attendu), {@code [1]} alors qu'il était encore inscrit (physique pas encore faite : ordre des phases faux).
	 */
	private static final Map<ShipEntity, int[]> DEFAULT_PHASE_CHECKS = new WeakHashMap<>();
	/** Retraits de blocs vus par le crochet de topologie, par vaisseau observé. */
	private static final Map<ShipEntity, int[]> REMOVED_HOOK_CALLS = new WeakHashMap<>();
	/** Appels du participant de transit de test, par UUID de vaisseau observé ({@link #transitParticipantsFollowTheTransfer}). */
	private static final Map<UUID, List<String>> TRANSIT_CALLS = new HashMap<>();
	/** Gel du serveur en cours ({@link #tickFreezeStopsShips}, seul dans son lot) ; null sinon. */
	private static volatile FreezeProbe freezeProbe;

	static {
		ShipForces.register(new ShipForceProvider() {
			@Override
			public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
			}

			@Override
			public boolean keepsAwake(ShipEntity ship) {
				return KEEP_AWAKE.contains(ship);
			}
		});
		ShipTransfer.registerParticipant(new ShipTransfer.TransitParticipant<UUID>() {
			@Override
			public UUID snapshot(ShipEntity ship) {
				return record(ship.getUUID(), "instantané", ship);
			}

			@Override
			public void release(ShipEntity ship, UUID snapshot) {
				record(snapshot, "libération", ship);
			}

			@Override
			public void restore(ShipEntity newShip, UUID snapshot) {
				record(snapshot, "restauration", newShip);
			}

			@Override
			public void rollback(ShipEntity ship, UUID snapshot) {
				record(snapshot, "retour", ship);
			}

			private UUID record(UUID uuid, String step, ShipEntity ship) {
				List<String> calls = TRANSIT_CALLS.get(uuid);
				if (calls == null) {
					return null;
				}
				calls.add(step + " " + ship.level().dimension().identifier().getPath() + " #" + ship.getId());
				return uuid;
			}
		});
		ShipTopologyHooks.registerBlockRemoved((ship, local) -> {
			int[] calls = REMOVED_HOOK_CALLS.get(ship);
			if (calls != null) {
				calls[0]++;
			}
		});
		// Phase par défaut de fin de tick du niveau (dégâts, joueurs attachés, combinaisons) : la physique des vaisseaux
		// observés doit déjà avoir eu lieu (phase spacecraft:ship_physics placée avant).
		ServerTickEvents.END_LEVEL_TICK.register(level -> {
			for (Map.Entry<ShipEntity, int[]> entry : DEFAULT_PHASE_CHECKS.entrySet()) {
				ShipEntity ship = entry.getKey();
				if (ship.level() == level && !ship.isRemoved()) {
					entry.getValue()[ShipPhysicsWorld.get(level).isRegistered(ship) ? 1 : 0]++;
				}
			}
		});
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			FreezeProbe probe = freezeProbe;
			if (probe != null && probe.remaining > 0) {
				probe.observe();
				if (--probe.remaining == 0) {
					server.tickRateManager().setFrozen(false);
				}
			}
		});
	}

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos relativeOrigin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(relativeOrigin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	private static ShipBlockStorage single(BlockState state) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, state);
		return storage;
	}

	// --- Ordre du tick ------------------------------------------------------------------------

	/**
	 * Vaisseau en vol libre (20 m/s, 0,5 rad/s) : à chaque fin de tick, la pose notée dans l'historique (et diffusée) est
	 * celle du tick courant et vaut exactement la pose finale ; le vaisseau avance de v·dt par tick ; il n'est plus inscrit
	 * au monde physique (étape faite), y compris quand la phase par défaut de fin de tick du niveau s'exécute (ordre des
	 * phases Fabric vérifié à l'exécution, P8_DESIGN §18.4).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void poseFinalAtEndOfTick(GameTestHelper helper) {
		// Vers le haut (colonne du test, sans plafond) : aucun autre test sur la trajectoire.
		ShipEntity ship = spawn(helper, single(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()), new BlockPos(3, 2, 3));
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
		DEFAULT_PHASE_CHECKS.put(ship, new int[2]);
		ServerLevel level = helper.getLevel();
		Vector3d[] last = new Vector3d[1];
		int[] checked = new int[1];
		helper.onEachTick(() -> {
			if (ship.isRemoved()) {
				return;
			}
			ShipPoseHistory.Entry newest = ship.poseHistory().newest();
			if (newest == null) {
				return;
			}
			helper.assertValueEqual(newest.tick(), level.getGameTime(), "tick de la dernière pose notée");
			ShipTransform pose = ship.getTransform();
			helper.assertTrue(newest.pose().position().equals(pose.position()) && newest.pose().rotation().equals(pose.rotation()),
				"pose diffusée " + newest.pose().position() + " au lieu de la pose finale " + pose.position());
			helper.assertTrue(newest.velocity().equals(ship.getVelocity()), "vitesse diffusée");
			helper.assertTrue(!ShipPhysicsWorld.get(level).isRegistered(ship), "étape de physique déjà faite en fin de tick");
			Vector3d position = new Vector3d(pose.position());
			if (last[0] != null) {
				double step = position.distance(last[0]);
				helper.assertTrue(Math.abs(step - 1.0) < 1.0e-6, "avance par tick à 20 m/s : " + step);
				checked[0]++;
			}
			last[0] = position;
		});
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(checked[0] >= 15, "ticks vérifiés : " + checked[0]);
			int[] phases = DEFAULT_PHASE_CHECKS.remove(ship);
			helper.assertTrue(phases[0] >= 15 && phases[1] == 0, "phase par défaut : " + phases[0] + " fois après la physique, " + phases[1]
				+ " fois avant");
			ship.discard();
			helper.succeed();
		});
	}

	/**
	 * Passager assis (joueur de test) dans un vaisseau en vol à 20 m/s qui tourne à 0,5 rad/s : à chaque fin de tick, son
	 * œil est l'œil du poste transformé par la pose finale, à 1e-9 près (vanilla le place avant la physique ; le post-tick
	 * le replace).
	 */
	@SuppressWarnings("removal")
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void seatedPassengerFollowsPose(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Cockpits.put(storage, BlockPos.ZERO, Direction.NORTH);
		// Derrière la masse arrière du poste de 6 cases.
		storage.setBlockState(new BlockPos(0, 0, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = spawn(helper, storage, new BlockPos(3, 2, 3));
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		helper.assertTrue(ship.trySeat(pilot, BlockPos.ZERO) == InteractionResult.SUCCESS, "le joueur doit pouvoir s'asseoir");
		// Vers le haut (colonne du test, sans plafond) en tournant autour de la verticale.
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		ship.setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
		int[] checked = new int[1];
		double[] worst = new double[1];
		helper.onEachTick(() -> {
			if (ship.isRemoved() || pilot.getVehicle() != ship || ship.poseHistory().newest() == null) {
				return;
			}
			Vector3d eye = ship.getTransform().localToWorld(SeatFrame.eyeLocal(BlockPos.ZERO, ship.getBlockState(BlockPos.ZERO), new Vector3d()), new Vector3d());
			double error = pilot.getEyePosition().distanceTo(new Vec3(eye.x, eye.y, eye.z));
			worst[0] = Math.max(worst[0], error);
			helper.assertTrue(error < 1.0e-9, "œil du passager à " + error + " bloc de l'œil du poste (tick " + checked[0] + ")");
			checked[0]++;
		});
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertTrue(checked[0] >= 15, "ticks vérifiés : " + checked[0]);
				helper.assertTrue(ship.getVelocity().length() > 19.0 && ship.getAngularVelocity().length() > 0.49,
					"le vaisseau doit encore voler et tourner : " + ship.getVelocity() + " / " + ship.getAngularVelocity());
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPhysicsWorld] passager : écart maximal %.3e bloc sur %d ticks",
					worst[0], checked[0]));
			} finally {
				pilot.stopRiding();
				helper.getLevel().getServer().getPlayerList().remove(pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Mesures pendant le gel du serveur ({@code /tick freeze}), relevées en fin de tick serveur. */
	private static final class FreezeProbe {
		final ShipEntity ship;
		final Vector3d start;
		final long historyTick;
		final long steps;
		int remaining;
		int frozenTicks;
		double maxDrift;
		boolean historyMoved;
		boolean stepped;

		FreezeProbe(ShipEntity ship, int ticks) {
			this.ship = ship;
			this.start = new Vector3d(ship.getTransform().position());
			ShipPoseHistory.Entry newest = ship.poseHistory().newest();
			this.historyTick = newest == null ? Long.MIN_VALUE : newest.tick();
			this.steps = ShipPhysicsWorld.get((ServerLevel) ship.level()).steps();
			this.remaining = ticks;
		}

		void observe() {
			frozenTicks++;
			maxDrift = Math.max(maxDrift, start.distance(ship.getTransform().position()));
			ShipPoseHistory.Entry newest = ship.poseHistory().newest();
			historyMoved |= newest != null && newest.tick() != historyTick;
			stepped |= ShipPhysicsWorld.get((ServerLevel) ship.level()).steps() != steps;
		}
	}

	/**
	 * {@code /tick freeze} : un vaisseau sans passager ne tique plus, donc ne s'inscrit plus au monde physique et n'est
	 * pas simulé (pose figée, aucun post-tick) ; au dégel, il reprend son vol. Lot isolé : le gel arrête tous les tests.
	 */
	@GameTest(environment = TICK_FREEZE, maxTicks = 60)
	public void tickFreezeStopsShips(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, single(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()), new BlockPos(3, 3, 1));
		ship.setVelocity(new Vector3d(0.0, 0.0, 2.0));
		int frozenTicks = 10;
		FreezeProbe[] probe = new FreezeProbe[1];
		Vector3d[] resumed = new Vector3d[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!ship.isAsleep() && ship.wasSimulatedLastTick(), "vaisseau simulé avant le gel");
				// Vanilla ne gèle pas un véhicule occupé par un joueur : resté d'un autre test, il ferait avancer la physique du niveau.
				helper.assertTrue(helper.getLevel().getEntities(ModEntities.SHIP, other -> other.countPlayerPassengers() > 0).isEmpty(),
					"aucun vaisseau occupé dans le niveau avant le gel");
				probe[0] = new FreezeProbe(ship, frozenTicks);
				freezeProbe = probe[0];
				helper.getLevel().getServer().tickRateManager().setFrozen(true);
			})
			// Les tests ne tiquent pas pendant le gel : cette étape suit le dégel.
			.thenExecuteAfter(1, () -> {
				freezeProbe = null;
				FreezeProbe p = probe[0];
				helper.assertValueEqual(p.frozenTicks, frozenTicks, "ticks serveur gelés observés");
				helper.assertTrue(p.maxDrift == 0.0, "le vaisseau a bougé pendant le gel : " + p.maxDrift);
				helper.assertTrue(!p.historyMoved, "post-tick exécuté pendant le gel");
				helper.assertTrue(!p.stepped, "étape de physique exécutée pendant le gel");
				resumed[0] = new Vector3d(ship.getTransform().position());
			})
			.thenExecuteAfter(5, () -> {
				double moved = resumed[0].distance(ship.getTransform().position());
				helper.assertTrue(Math.abs(moved - 0.5) < 1.0e-6, "le vaisseau doit reprendre son vol (5 ticks à 2 m/s) : " + moved);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Crochet de transit ---------------------------------------------------------------------

	/**
	 * Participant de transit ({@code ShipTransfer.TransitParticipant}, lot D) : échec simulé (instantané, libération, retour
	 * sur l'ancien vaisseau), puis passage réel vers le Nether (instantané, libération, restauration sur la nouvelle
	 * instance, dans la destination).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void transitParticipantsFollowTheTransfer(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = spawn(helper, single(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState()), new BlockPos(3, 3, 3));
		List<String> calls = new ArrayList<>();
		TRANSIT_CALLS.put(ship.getUUID(), calls);
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		String before = "overworld #" + ship.getId();
		OrbitGameTests.forceNether(nether, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				TestHooks.failNextTransfer();
				helper.assertTrue(ShipTransfer.transfer(ship, nether, destination, null) == null, "le transfert aurait dû échouer");
				helper.assertValueEqual(List.copyOf(calls), List.of("instantané " + before, "libération " + before, "retour " + before),
					"appels du participant après un échec");
				calls.clear();
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved != null && moved != ship && moved.level() == nether, "transfert refusé");
				helper.assertValueEqual(List.copyOf(calls), List.of("instantané " + before, "libération " + before,
					"restauration the_nether #" + moved.getId()), "appels du participant après le passage");
				TRANSIT_CALLS.remove(ship.getUUID());
				moved.discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	// --- Blocs en masse -------------------------------------------------------------------------

	/**
	 * Copie, retrait relocalisé puis import dans un autre vaisseau : cargo de 640 objets avec son contenu, entrée de
	 * construction « endommagé » conservée, aucun {@code onBlockRemoved} ni crochet de topologie, block entity de départ
	 * retirée ; masses et centres de masse des deux vaisseaux égaux à ceux d'un assemblage des mêmes blocs (1e-9).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void bulkBlocksRoundTrip(GameTestHelper helper) {
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState damaged = armor.setValue(BuildStage.PROPERTY, BuildStage.DAMAGED);
		ConstructionState damage = new ConstructionState(5, 180.0F);
		BlockPos damagedPos = new BlockPos(4, 0, 0);
		BlockPos cargoPos = new BlockPos(6, 0, 0);
		ShipBlockStorage storageA = new ShipBlockStorage();
		for (int x = 0; x <= 5; x++) {
			storageA.setBlockState(new BlockPos(x, 0, 0), x == damagedPos.getX() ? damaged : armor);
		}
		storageA.setConstructionState(damagedPos, damage);
		storageA.setBlockState(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity shipA = spawn(helper, storageA, new BlockPos(0, 2, 1));
		ShipEntity shipB = spawn(helper, single(armor), new BlockPos(0, 5, 5));
		REMOVED_HOOK_CALLS.put(shipA, new int[1]);
		REMOVED_HOOK_CALLS.put(shipB, new int[1]);

		CargoContainerBlockEntity cargoA = hosted(helper, shipA, cargoPos, CargoContainerBlockEntity.class);
		for (int slot = 0; slot < 10; slot++) {
			cargoA.setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		}
		helper.assertValueEqual(count(cargoA), 640, "objets chargés dans le cargo");

		LongArrayList piece = new LongArrayList(new long[] {damagedPos.asLong(), new BlockPos(5, 0, 0).asLong(), cargoPos.asLong()});
		ExtractedBlocks extracted = shipA.copyBlocks(piece);
		helper.assertValueEqual(extracted.blockCount(), 3, "blocs copiés");
		helper.assertValueEqual(shipA.getStorage().blockCount(), 7, "la copie ne retire rien");
		int removedNotificationsA = shipA.blockEntityHost().blockRemovedNotifications();
		helper.assertValueEqual(shipA.removeBlocksRelocated(piece), 3, "blocs retirés");
		helper.assertTrue(shipB.importBlocks(extracted.blocks()), "import refusé");

		helper.assertValueEqual(REMOVED_HOOK_CALLS.get(shipA)[0], 0, "crochet de topologie appelé par le retrait relocalisé");
		helper.assertValueEqual(REMOVED_HOOK_CALLS.get(shipB)[0], 0, "crochet de topologie appelé par l'import");
		helper.assertValueEqual(shipA.blockEntityHost().blockRemovedNotifications(), removedNotificationsA,
			"onBlockRemoved appelé par le retrait relocalisé");
		helper.assertTrue(cargoA.isRemoved(), "la block entity de départ doit être retirée");
		helper.assertTrue(shipA.blockEntityHost().get(cargoPos) == null, "plus de block entity en " + cargoPos.toShortString() + " à bord de A");

		CargoContainerBlockEntity cargoB = hosted(helper, shipB, cargoPos, CargoContainerBlockEntity.class);
		helper.assertValueEqual(count(cargoB), 640, "objets du cargo importé");
		helper.assertValueEqual(shipB.getConstructionState(damagedPos), damage, "entrée de construction importée");
		helper.assertValueEqual(BuildStage.of(shipB.getBlockState(damagedPos)), BuildStage.DAMAGED, "palier importé");
		helper.assertTrue(shipA.getConstructionState(damagedPos) == null && shipA.getBlockState(damagedPos).isAir(), "rien ne reste dans A");
		helper.assertValueEqual(shipA.getStorage().blockCount(), 4, "blocs restants dans A");
		helper.assertValueEqual(shipB.getStorage().blockCount(), 4, "blocs de B");

		ShipBlockStorage expectedA = new ShipBlockStorage();
		for (int x = 0; x <= 3; x++) {
			expectedA.setBlockState(new BlockPos(x, 0, 0), armor);
		}
		ShipBlockStorage expectedB = single(armor);
		expectedB.setBlockState(damagedPos, damaged);
		expectedB.setBlockState(new BlockPos(5, 0, 0), armor);
		expectedB.setBlockState(cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		assertSameMass(helper, shipA, expectedA, "A");
		assertSameMass(helper, shipB, expectedB, "B");

		helper.runAfterDelay(2, () -> {
			// Les deux vaisseaux tiquent normalement après l'opération (block entity importée tickée, pas d'exception).
			helper.assertValueEqual(count(hosted(helper, shipB, cargoPos, CargoContainerBlockEntity.class)), 640, "contenu après deux ticks");
			REMOVED_HOOK_CALLS.remove(shipA);
			REMOVED_HOOK_CALLS.remove(shipB);
			shipA.discard();
			shipB.discard();
			helper.succeed();
		});
	}

	private static void assertSameMass(GameTestHelper helper, ShipEntity ship, ShipBlockStorage blocks, String label) {
		ShipEntity reference = ShipEntity.create(helper.getLevel(), blocks, BlockPos.ZERO);
		helper.assertTrue(Math.abs(ship.getMass() - reference.getMass()) <= 1.0e-9 * reference.getMass(),
			"masse de " + label + " : " + ship.getMass() + " au lieu de " + reference.getMass());
		double offset = new Vector3d(ship.getCenterOfMass()).distance(reference.getCenterOfMass());
		helper.assertTrue(offset < 1.0e-9, "centre de masse de " + label + " : " + ship.getCenterOfMass() + " au lieu de "
			+ reference.getCenterOfMass());
		reference.discard();
	}

	private static <T extends SEBlockEntity> T hosted(GameTestHelper helper, ShipEntity ship, BlockPos local, Class<T> type) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		SEBlockEntity blockEntity = host == null ? null : host.get(local);
		if (!type.isInstance(blockEntity)) {
			throw new AssertionError("block entity " + type.getSimpleName() + " absente à bord en " + local.toShortString() + " : "
				+ blockEntity);
		}
		return type.cast(blockEntity);
	}

	private static int count(CargoContainerBlockEntity container) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			total += container.getItem(slot).getCount();
		}
		return total;
	}

	// --- Mesures (P8_DESIGN §16, base F0) ---------------------------------------------------------

	/**
	 * Coût de la physique d'un vaisseau de 5 000 blocs (20 × 10 × 25, armure légère) : en vol libre dans le vide (orbite,
	 * gravité nulle) puis posé au contact d'une dalle de barrières sous gravité pleine (tenu éveillé). Journalisé
	 * {@code [ShipPerf]} (cibles : 0,3 ms et 1 ms par tick) ; seule une régression grossière (× 10) fait échouer le test.
	 */
	@GameTest(environment = SHIP_PERF, maxTicks = 400)
	public void largeShipPhysicsCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage blocks = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
			blocks.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		// Vol libre : à 1 400 de haut, ni gravité ni bloc du monde.
		// Centre de masse au-dessus de l'emprise de la structure (P8 lot A) : chunks du test, donc tickés et disponibles.
		ShipEntity flying = ShipEntity.create(level, blocks, helper.absolutePos(new BlockPos(-6, 0, -8)).atY(1400));
		helper.assertTrue(level.addFreshEntity(flying), "ajout du vaisseau en vol");
		flying.setVelocity(new Vector3d(0.5, 0.0, 0.25));
		flying.setAngularVelocity(new Vector3d(0.0, 0.02, 0.0));
		double flightMs = measurePhysics(flying, 200);
		helper.assertTrue(flying.wasSimulatedLastTick() && !flying.isFrozen(), "vaisseau en vol simulé");
		flying.discard();

		// Posé : dalle de barrières 24 × 29 à 220 blocs au-dessus de la structure (gravité pleine), vaisseau juste au-dessus.
		// Dalle centrée sur l'emprise de la structure (lot A) et chunks forcés (lot B) : le vaisseau (20 × 25 blocs) déborde de la
		// structure du test ; selon l'origine (aléatoire) du test, son centre de masse pouvait tomber dans un chunk sans tick
		// d'entités (il ne tombait alors jamais).
		BlockPos floor = helper.absolutePos(new BlockPos(-8, 220, -10));
		LongSet forcedHere = forceChunks(level, floor, floor.offset(23, 0, 28));
		for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(23, 0, 28))) {
			level.setBlockAndUpdate(pos, Blocks.BARRIER.defaultBlockState());
		}
		ShipBlockStorage resting = new ShipBlockStorage();
		blocks.forEachBlock((x, y, z, state) -> resting.setBlockState(x, y, z, state));
		ShipEntity grounded = ShipEntity.create(level, resting, floor.offset(2, 1, 2));
		KEEP_AWAKE.add(grounded);
		helper.assertTrue(level.addFreshEntity(grounded), "ajout du vaisseau posé");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(grounded.isSupported() && grounded.getVelocity().length() < 0.01,
				"vaisseau posé sur la dalle : " + grounded.getVelocity()))
			.thenExecute(() -> {
				double restingMs = measurePhysics(grounded, 100);
				int contacts = grounded.getCollisionBody().lastContactCount();
				helper.assertTrue(grounded.wasSimulatedLastTick() && contacts > 0, "vaisseau posé simulé au contact : " + contacts);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] physique, %d blocs : vol libre %.3f ms/tick (cible 0,3), posé %.3f "
					+ "ms/tick (cible 1, %d contacts au dernier sous-pas)", blocks.blockCount(), flightMs, restingMs, contacts));
				helper.assertTrue(flightMs < 3.0, "physique en vol libre : " + flightMs + " ms/tick");
				helper.assertTrue(restingMs < 10.0, "physique au contact du sol : " + restingMs + " ms/tick");
				KEEP_AWAKE.remove(grounded);
				grounded.discard();
				for (BlockPos pos : BlockPos.betweenClosed(floor, floor.offset(23, 0, 28))) {
					level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
				}
				releaseChunks(level, forcedHere);
			})
			.thenSucceed();
	}

	/**
	 * Force les chunks qui couvrent la boîte {@code [from, to]} ; renvoie ceux qui ne l'étaient pas encore, seuls à libérer
	 * ensuite ({@link #releaseChunks}) : les chunks d'une structure de test sont forcés par le cadre de test (drapeau, pas de
	 * compte) et peuvent être partagés avec un test voisin du même lot, qui ne serait plus tické s'ils étaient libérés.
	 */
	private static LongSet forceChunks(ServerLevel level, BlockPos from, BlockPos to) {
		LongSet added = new LongOpenHashSet();
		for (int cx = from.getX() >> 4; cx <= to.getX() >> 4; cx++) {
			for (int cz = from.getZ() >> 4; cz <= to.getZ() >> 4; cz++) {
				if (level.setChunkForced(cx, cz, true)) {
					added.add(ChunkPos.pack(cx, cz));
				}
			}
		}
		return added;
	}

	/** Libère les chunks forcés par {@link #forceChunks}. */
	private static void releaseChunks(ServerLevel level, LongSet chunks) {
		for (long chunk : chunks) {
			level.setChunkForced(ChunkPos.getX(chunk), ChunkPos.getZ(chunk), false);
		}
	}

	/** Durée moyenne (ms) de la physique seule ({@code simulateRegistered}) sur {@code runs} ticks, après 5 ticks de chauffe. */
	private static double measurePhysics(ShipEntity ship, int runs) {
		for (int i = 0; i < 5; i++) {
			ship.simulateRegistered();
		}
		long start = System.nanoTime();
		for (int i = 0; i < runs; i++) {
			ship.simulateRegistered();
		}
		return (System.nanoTime() - start) / 1.0e6 / runs;
	}
}
