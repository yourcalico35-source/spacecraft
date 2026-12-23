package com.spacecraft.test;

import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterVisuals;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.network.ShipSync;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Effets de poussée côté serveur (THRUSTER_EFFECTS_DESIGN §11, critères 2 et 3) : chaque bloc porte la constante de visuel de sa taille
 * et de sa famille ({@code ThrusterVisuals}) ; poussée de la pose v4 (commande par direction de
 * poussée, facteurs par famille) en vol stationnaire, dans le vide, au niveau de la mer, batterie vide ; propulseurs muets (réservoirs
 * vides, propulseur arrêté ou sous son seuil critique) calculés et envoyés aux joueurs qui suivent ; rien pour une station, un vaisseau
 * ancré, endormi ou garé ; une pose à chaque changement quantifié d'un vaisseau qui pousse contre un mur sans bouger, aucune de plus en
 * vol libre.
 *
 * <p>Vaisseau d'essai (repère local), propulseurs à empreinte de 1×1×2 désignés par leur case principale (le dos,
 * {@link FootprintThrusters}) : poste au centre, batterie, gyroscope, propulseur ionique à l'arrière (tuyère au sud, pousse au nord)
 * et dessous (tuyère en bas, pousse vers le haut), réservoir d'H2 et propulseur à hydrogène contre lui (port du dos, tuyère au sud),
 * propulseur atmosphérique à l'arrière. Poste de 6 cases (nez en z = 1, masse arrière en z = 3), ionique arrière derrière lui.
 * Blocs en x 1 à 3, y −1 à 2, z 1 à 5. Il apparaît au-dessus des murs de barrières de la zone (x, z = −1 et 8, jusqu'en y = 8) :
 * aucun contact. Dans les deux tests du mur, il pousse contre un mur de pierre posé dans la zone (z = 0, entre lui et les
 * barrières), origine (1, 2, 0) : blocs en x 2 à 4, y 1 à 4, z 1 à 5, au-dessus du sol de barrières (y = −1) et loin des murs.
 */
public class ThrusterEffectsGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String GRAVITY = "spacecraft-test:ship_gravity";
	private static final String VACUUM = "spacecraft-test:thruster_vacuum";

	/** Seuil du coût serveur médian par vaisseau et par tick (µs) : cinq fois la mesure, bien sous les 5 µs de la conception. */
	static final double SERVER_COST_LIMIT_MICROS = 1.5;
	/** Tremblement maximal (bloc) d'un vaisseau pressé contre un mur pendant la mesure (mesuré : 0,03 à 0,04). */
	static final double MAX_WALL_DRIFT = 0.1;
	/** Ticks d'observation d'un vaisseau endormi après la pose forcée (au moins un battement d'une seconde). */
	static final int SLEEP_WATCH_TICKS = 30;

	static final BlockPos SEAT = new BlockPos(2, 1, 2);
	static final BlockPos BATTERY = new BlockPos(1, 1, 2);
	static final BlockPos GYROSCOPE = new BlockPos(3, 1, 2);
	/** Derrière la masse arrière du poste (2, 1, 3). */
	static final BlockPos ION_BACK = new BlockPos(2, 1, 4);
	static final BlockPos ION_DOWN = new BlockPos(2, 0, 2);
	static final BlockPos TANK = new BlockPos(1, 2, 2);
	static final BlockPos HYDROGEN = new BlockPos(1, 2, 3);
	static final BlockPos ATMOSPHERIC = new BlockPos(3, 2, 3);
	/** Origine relative du vaisseau en vol libre : blocs en x 2 à 4, y 10 à 13, z 2 à 6, au-dessus des murs de barrières. */
	static final BlockPos FREE = new BlockPos(1, 11, 1);

	/** Stockage du vaisseau d'essai. */
	static ShipBlockStorage testShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		Cockpits.put(storage, SEAT, Direction.NORTH);
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(GYROSCOPE, ModBlocks.GYROSCOPE.defaultBlockState());
		FootprintThrusters.put(storage, ModBlocks.ION_THRUSTER, ION_BACK, Direction.SOUTH);
		FootprintThrusters.put(storage, ModBlocks.ION_THRUSTER, ION_DOWN, Direction.DOWN);
		storage.setBlockState(TANK, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		FootprintThrusters.put(storage, ModBlocks.HYDROGEN_THRUSTER, HYDROGEN, Direction.SOUTH);
		AtmoThrusters.put(storage, ATMOSPHERIC, Direction.SOUTH);
		return storage;
	}

	/**
	 * Vaisseau d'essai apparu en {@code origin}, batterie pleine et réservoir d'H2 rempli de {@code litres}, réveillé (un vaisseau
	 * créé au repos dort : son contrôleur ne travaille pas avant une entrée, et il se rendort après 20 ticks de repos).
	 */
	static ShipEntity spawn(GameTestHelper helper, BlockPos origin, double litres) {
		ShipEntity ship = DockingTests.spawn(helper, testShip(), origin);
		hosted(ship, BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		hosted(ship, TANK, GasTankBlockEntity.class).setGasAmount(GasType.HYDROGEN, litres);
		ship.wakeUp();
		return ship;
	}

	/** Une infime commande vers le haut à chaque tick : le vaisseau reste éveillé, son contrôleur travaille (muets recalculés). */
	private static void keepAwake(GameTestHelper helper, ShipEntity ship) {
		PilotInput nudge = new PilotInput(0, 0.01F, 0, 0, 0, 0);
		helper.onEachTick(() -> {
			if (!ship.isRemoved()) {
				ship.applyPilotInput(nudge, false);
			}
		});
	}

	static <T extends SEBlockEntity> T hosted(ShipEntity ship, BlockPos local, Class<T> type) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		SEBlockEntity blockEntity = host == null ? null : host.get(local);
		if (!type.isInstance(blockEntity)) {
			throw new AssertionError("block entity " + type.getSimpleName() + " absente à bord en " + local.toShortString() + " : " + blockEntity);
		}
		return type.cast(blockEntity);
	}

	/** Poussée de la pose du tick courant (post-tick fait : la physique du tick est passée). */
	private static @Nullable ShipThrust thrust(GameTestHelper helper, ShipEntity ship) {
		return ship.control().thrustAt(helper.getLevel().getGameTime());
	}

	private static ShipThrust requireThrust(GameTestHelper helper, ShipEntity ship, String what) {
		ShipThrust thrust = thrust(helper, ship);
		helper.assertTrue(thrust != null, what + " : poussée absente de la pose (état " + ship.getMotionState() + ")");
		return thrust;
	}

	private static boolean muted(ShipEntity ship, BlockPos local) {
		return Arrays.binarySearch(ship.control().thrusterMutes(), local.asLong()) >= 0;
	}

	// --- Visuels des blocs ------------------------------------------------------------------------------------------

	/**
	 * Chaque bloc enregistré porte la constante de {@link ThrusterVisuals} de sa taille et de sa famille (THRUSTER_EFFECTS_DESIGN §5.5) :
	 * même instance (la validation rend le visuel tel quel), avec la définition d'empreinte et la famille attendues ; le contrôle de
	 * {@code ThrusterAnchorsTest} sur ces constantes vaut donc pour les blocs eux-mêmes.
	 */
	@GameTest(maxTicks = 20)
	public void eachThrusterBlockCarriesItsVisual(GameTestHelper helper) {
		record Expected(net.minecraft.world.level.block.Block block, com.spacecraft.content.block.ship.ThrusterVisual visual, ThrusterType type,
			com.spacecraft.content.block.multicell.MultiCellSpec spec) {
		}
		List<Expected> expected = List.of(
			new Expected(ModBlocks.ATMOSPHERIC_THRUSTER, ThrusterVisuals.SMALL_ATMOSPHERIC, ThrusterType.ATMOSPHERIC, MultiCellSpecs.ATMOSPHERIC_THRUSTER),
			new Expected(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ThrusterVisuals.LARGE_ATMOSPHERIC, ThrusterType.ATMOSPHERIC,
				MultiCellSpecs.LARGE_ATMOSPHERIC_THRUSTER),
			new Expected(ModBlocks.ION_THRUSTER, ThrusterVisuals.SMALL_ION, ThrusterType.ION, MultiCellSpecs.ION_THRUSTER),
			new Expected(ModBlocks.LARGE_ION_THRUSTER, ThrusterVisuals.LARGE_ION, ThrusterType.ION, MultiCellSpecs.LARGE_ION_THRUSTER),
			new Expected(ModBlocks.HYDROGEN_THRUSTER, ThrusterVisuals.SMALL_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.HYDROGEN_THRUSTER),
			new Expected(ModBlocks.LARGE_HYDROGEN_THRUSTER, ThrusterVisuals.LARGE_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.LARGE_HYDROGEN_THRUSTER));
		for (Expected entry : expected) {
			var thruster = FootprintThrusters.block(entry.block());
			String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(entry.block()).getPath();
			helper.assertTrue(thruster.visual() == entry.visual(), name + " : visuel " + thruster.visual() + ", attendu " + entry.visual());
			helper.assertTrue(thruster.spec() == entry.spec(), name + " : définition d'empreinte");
			helper.assertValueEqual(thruster.type(), entry.type(), name + " : famille");
		}
		helper.succeed();
	}

	// --- Facteurs et commandes ------------------------------------------------------------------------------------

	/**
	 * Vol stationnaire au niveau de la mer (gravité active, amortisseurs) : la commande vers le haut porte le poids ; atmosphérique à
	 * plein, ionique à 30 % (± 1/255), hydrogène plein ; la pose v4 porte exactement cette poussée, et sur le fil elle revient
	 * identique. Mesuré en vol libre, sans contact.
	 */
	@GameTest(environment = GRAVITY, maxTicks = 80)
	public void hoverAtSeaLevel(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		helper.runAfterDelay(50, () -> {
			try {
				helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
				ShipThrust thrust = requireThrust(helper, ship, "vol stationnaire");
				helper.assertTrue(thrust.throttle(Direction.UP.ordinal()) > 0, "commande vers le haut en vol stationnaire : " + thrust);
				helper.assertTrue(Math.abs(ship.getVelocity().y()) < 0.05, "vol stationnaire : " + ship.getVelocity());
				helper.assertValueEqual(thrust.factor(ThrusterType.ATMOSPHERIC), 255, "atmosphérique au niveau de la mer");
				helper.assertTrue(Math.abs(thrust.factor(ThrusterType.ION) - 0.3 * 255) <= 1.0, "ionique au niveau de la mer : "
					+ thrust.factor(ThrusterType.ION));
				helper.assertValueEqual(thrust.factor(ThrusterType.HYDROGEN), 255, "hydrogène servi");
				ShipPosePayload pose = ShipSync.posePayload(ship, helper.getLevel().getGameTime());
				helper.assertTrue(thrust.equals(pose.thrust()), "pose v4 : " + pose.thrust());
				helper.assertTrue((pose.wheelFlags() & ShipPosePayload.HAS_THRUST) != 0, "drapeau HAS_THRUST");
				helper.assertTrue(ship.control().thrusterMutes().length == 0, "aucun muet : " + Arrays.toString(ship.control().thrusterMutes()));
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Dans le vide (lot isolé, atmosphère supprimée) : au repos, atmosphérique nul et ionique à plein (énergie entière) ; puis la
	 * commande vers l'avant est entière (sous charge, la batterie bride l'énergie : le facteur ionique le suit, ce n'est plus mesuré ici).
	 */
	@GameTest(environment = VACUUM, maxTicks = 40)
	public void vacuumFactors(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		PilotInput forward = new PilotInput(0, 0, 1, 0, 0, 0);
		helper.startSequence()
			.thenIdle(4)
			.thenExecute(() -> {
				helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
				ShipThrust thrust = requireThrust(helper, ship, "vide");
				helper.assertTrue(thrust.idle(), "au repos : " + thrust);
				helper.assertValueEqual(thrust.factor(ThrusterType.ATMOSPHERIC), 0, "atmosphérique dans le vide");
				helper.assertValueEqual(thrust.factor(ThrusterType.ION), 255, "ionique dans le vide");
				helper.assertValueEqual(thrust.factor(ThrusterType.HYDROGEN), 255, "hydrogène");
				ship.applyPilotInput(forward, false);
			})
			.thenIdle(3)
			.thenExecute(() -> {
				ShipThrust thrust = requireThrust(helper, ship, "vide, avant");
				helper.assertValueEqual(thrust.throttle(Direction.NORTH.ordinal()), 255, "commande entière vers l'avant (nord)");
				helper.assertValueEqual(thrust.throttle(Direction.SOUTH.ordinal()), 0, "rien vers l'arrière");
				helper.assertValueEqual(thrust.factor(ThrusterType.ATMOSPHERIC), 0, "atmosphérique toujours nul");
				helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "vol libre, sans contact");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Batterie vide : facteurs électriques nuls ; l'hydrogène, qui n'en dépend pas, reste servi. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void emptyBatteryZeroesElectricFactors(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		hosted(ship, BATTERY, BatteryBlockEntity.class).setStored(0.0);
		keepAwake(helper, ship);
		helper.runAfterDelay(8, () -> {
			try {
				ShipThrust thrust = requireThrust(helper, ship, "batterie vide");
				helper.assertValueEqual(ship.control().powerFactor(), 0.0, "facteur d'énergie");
				helper.assertValueEqual(thrust.factor(ThrusterType.ATMOSPHERIC), 0, "atmosphérique sans énergie");
				helper.assertValueEqual(thrust.factor(ThrusterType.ION), 0, "ionique sans énergie");
				helper.assertValueEqual(thrust.factor(ThrusterType.HYDROGEN), 255, "hydrogène sans électricité");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Muets ---------------------------------------------------------------------------------------------------

	/**
	 * Réservoir vide : le propulseur à hydrogène devient muet (au plus 10 ticks) ; le contenu envoyé au début du suivi
	 * ({@link ShipSync#mutesPayload}, envoyé par {@link ShipSync#sendTrackingState} à un client qui sait le lire) porte la liste. Réservoir
	 * rempli : il ne l'est plus, et rien n'est envoyé au début du suivi. Les autres propulseurs ne sont jamais muets. (Le joueur fictif
	 * du serveur de test ne suit aucune entité et ne déclare aucun canal : l'envoi aux joueurs qui suivent est vérifié de bout en bout
	 * par le test client.)
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void emptyTanksMuteHydrogenThrusters(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 0.0);
		keepAwake(helper, ship);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(muted(ship, HYDROGEN), "propulseur H2 sans carburant : muet"))
			.thenExecute(() -> {
				helper.assertFalse(muted(ship, ION_BACK) || muted(ship, ION_DOWN) || muted(ship, ATMOSPHERIC), "les autres ne sont pas muets");
				ShipThrusterMutesPayload sent = ShipSync.mutesPayload(ship);
				helper.assertTrue(sent != null && sent.valid() && sent.shipId() == ship.getId()
					&& Arrays.equals(sent.positions(), new long[] {HYDROGEN.asLong()}),
					"liste du début du suivi : " + (sent == null ? null : Arrays.toString(sent.positions())));
				hosted(ship, TANK, GasTankBlockEntity.class).setGasAmount(GasType.HYDROGEN, 5_000.0);
			})
			.thenWaitUntil(() -> helper.assertFalse(muted(ship, HYDROGEN), "réservoir rempli : plus muet"))
			.thenExecute(() -> {
				helper.assertTrue(ShipSync.mutesPayload(ship) == null, "aucun muet : pas de liste au début du suivi");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Propulseur arrêté au terminal, propulseur sous son seuil critique : muets ; remis en marche, plus muet. Le vaisseau tourne
	 * (contrôleur actif), même au repos.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void stoppedAndDamagedThrustersAreMuted(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		keepAwake(helper, ship);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				hosted(ship, ION_BACK, ThrusterBlockEntity.class).setEnabled(false);
				ConstructionService.set(ship.gridContext(), ION_DOWN, new ConstructionState(1, 1.0F));
				helper.assertFalse(hosted(ship, ION_DOWN, ThrusterBlockEntity.class).isFunctional(), "propulseur du bas sous son seuil");
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(muted(ship, ION_BACK), "propulseur arrêté : muet");
				helper.assertTrue(muted(ship, ION_DOWN), "propulseur sous son seuil : muet");
				helper.assertFalse(muted(ship, HYDROGEN) || muted(ship, ATMOSPHERIC), "les autres ne sont pas muets");
			})
			.thenExecute(() -> hosted(ship, ION_BACK, ThrusterBlockEntity.class).setEnabled(true))
			.thenWaitUntil(() -> helper.assertFalse(muted(ship, ION_BACK), "remis en marche : plus muet"))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	// --- Rien hors simulation --------------------------------------------------------------------------------------

	/**
	 * Rien de figé : un vaisseau ancré, endormi ou garé n'envoie pas de poussée (même après avoir poussé) ; une station ne pousse pas
	 * (commande de sa block entity nulle). Un vaisseau simulé au repos envoie des commandes nulles.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void restingShipsSendNoThrust(GameTestHelper helper) {
		// Vaisseaux d'essai de 4 blocs de haut, empilés avec un bloc d'écart : aucun contact entre eux (un contact réveille et pousse).
		ShipEntity anchored = spawn(helper, FREE, 1_000.0);
		ShipEntity parked = spawn(helper, FREE.above(5), 1_000.0);
		ShipEntity sleeper = spawn(helper, FREE.above(10), 1_000.0);
		// Station : propulseur ionique (dos en (5, 1, 5), tuyère au sud) et batterie contre son dos, dans le monde, sous le vaisseau.
		helper.setBlock(new BlockPos(5, 1, 5), FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.SOUTH));
		helper.setBlock(new BlockPos(5, 1, 4), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(5, 1, 4), BatteryBlockEntity.class).setStored(1.0);
		PilotInput forward = new PilotInput(0, 0, 1, 0, 0, 0);
		long[] start = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				start[0] = helper.getLevel().getGameTime();
				for (ShipEntity ship : List.of(anchored, parked)) {
					ship.applyPilotInput(forward, false);
				}
			})
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(requireThrust(helper, anchored, "avant l'ancrage").throttle(Direction.NORTH.ordinal()) > 0, "poussée avant l'ancrage");
				helper.assertTrue(requireThrust(helper, parked, "avant le garage").throttle(Direction.NORTH.ordinal()) > 0, "poussée avant le garage");
				ShipThrust idle = requireThrust(helper, sleeper, "vaisseau simulé au repos");
				helper.assertTrue(idle.idle(), "au repos : commandes nulles " + idle);
				// Ancré, il reçoit encore l'entrée du pilote ; garé, plus aucune (une entrée le ferait repartir).
				anchored.applyPilotInput(forward, false);
				anchored.setAnchored(true);
				parked.applyPilotInput(PilotInput.ZERO, false);
				parked.setVelocity(new Vector3d());
				parked.setAngularVelocity(new Vector3d());
				parked.setParked(true);
			})
			.thenIdle(2)
			.thenExecute(() -> {
				long now = helper.getLevel().getGameTime();
				anchored.applyPilotInput(forward, false);
				helper.assertTrue(anchored.isAnchored(), "ancré");
				helper.assertTrue(ShipSync.posePayload(anchored, now).thrust() == null, "vaisseau ancré : pose sans poussée");
				helper.assertTrue(parked.isParked(), "garé (état " + parked.getMotionState() + ")");
				helper.assertTrue(ShipSync.posePayload(parked, now).thrust() == null, "vaisseau garé : pose sans poussée");
			})
			.thenWaitUntil(() -> helper.assertTrue(sleeper.isAsleep(), "le vaisseau au repos s'endort (état " + sleeper.getMotionState() + ")"))
			.thenExecute(() -> {
				// Tick où il s'endort : simulé, commandes nulles ; ensuite, plus de poussée du tout.
				ShipThrust last = thrust(helper, sleeper);
				helper.assertTrue(last == null || last.idle(), "vaisseau qui s'endort : commandes nulles " + last);
			})
			.thenIdle(1)
			.thenExecute(() -> {
				long now = helper.getLevel().getGameTime();
				helper.assertTrue(ShipSync.posePayload(sleeper, now).thrust() == null, "vaisseau endormi : pose sans poussée");
				ThrusterBlockEntity station = helper.getBlockEntity(new BlockPos(5, 1, 5), ThrusterBlockEntity.class);
				helper.assertValueEqual(station.command(), 0.0, "station : aucune commande");
				anchored.discard();
				parked.discard();
				sleeper.discard();
			})
			.thenSucceed();
	}

	// --- Diffusion ------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau qui pousse contre un mur de pierre sans bouger (mur dans la zone, entre lui et les barrières) : à chaque tick où la
	 * poussée quantifiée change, une pose est diffusée à ce tick ; le vaisseau ne traverse pas le mur.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void pushingAgainstAWallBroadcastsEveryChange(GameTestHelper helper) {
		for (int x = 0; x <= 7; x++) {
			for (int y = 0; y <= 5; y++) {
				helper.setBlock(new BlockPos(x, y, 0), Blocks.STONE);
			}
		}
		// Blocs du vaisseau en x 2 à 4, y 1 à 4, z 1 à 5 : l'avant (le nez du poste de 6 cases, z = 1) touche le mur (z = 0), loin des
		// barrières (sol en y = −1).
		ShipEntity ship = spawn(helper, new BlockPos(1, 2, 0), 1_000.0);
		float[] inputs = {0.2F, 0.2F, 0.6F, 1.0F, 0.0F, 0.45F, 0.45F, 1.0F, 0.3F, 0.0F};
		int[] tick = {0};
		int[] changes = {0};
		ShipThrust[] previous = {null};
		Vector3d start = new Vector3d(ship.getTransform().position());
		helper.onEachTick(() -> {
			if (ship.isRemoved()) {
				return;
			}
			int index = Math.min(inputs.length - 1, tick[0]++ / 6);
			ship.applyPilotInput(new PilotInput(0, 0, inputs[index], 0, 0, 0), false);
			ShipThrust thrust = thrust(helper, ship);
			long now = helper.getLevel().getGameTime();
			if (previous[0] != null && thrust != null && !thrust.equals(previous[0])) {
				changes[0]++;
				helper.assertValueEqual(ship.control().lastPoseTick(), now, "pose diffusée au changement de poussée (tick " + now + ")");
			}
			if (thrust != null) {
				previous[0] = thrust;
			}
		});
		helper.runAfterDelay(66, () -> {
			try {
				helper.assertTrue(changes[0] >= 6, "changements de poussée observés : " + changes[0]);
				double moved = new Vector3d(ship.getTransform().position()).distance(start);
				helper.assertTrue(moved < 0.2, String.format(Locale.ROOT, "le vaisseau pousse contre le mur sans bouger : %.3f bloc", moved));
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Borne de la diffusion : vaisseau pressé contre un mur de pierre (dans la zone, loin des barrières) dont la poussée quantifiée
	 * change à chaque tick (commande alternée 0,3 / 0,7) : au plus une pose par tick, donc par observateur, mesurée en nombre de poses
	 * diffusées, et une pose à chacun de ces ticks. Le vaisseau n'est pas immobile au sens strict : le contact du mur le fait trembler
	 * (mesuré : 0,001 bloc depuis que le rebond se tire de la vitesse d'arrivée, 2026-12-21 ; 0,03 à 0,04 bloc et jusqu'à 0,8 bloc/s
	 * avant) et un vaisseau simulé diffuse de toute façon une pose à chaque tick (tout tick
	 * simulé compte comme un mouvement, {@code ShipPhysicsWorld}) : ce test borne le cumul mouvement + changement de poussée (une pose,
	 * jamais deux) et vérifie qu'il reste au mur ; la diffusion forcée seule, sur un vaisseau vraiment immobile, est
	 * {@link #sleepingShipGetsOneForcedPose}.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void oscillatingThrustSendsAtMostOnePosePerTick(GameTestHelper helper) {
		for (int x = 0; x <= 7; x++) {
			for (int y = 0; y <= 5; y++) {
				helper.setBlock(new BlockPos(x, y, 0), Blocks.STONE);
			}
		}
		// Comme le test précédent : blocs en x 2 à 4, y 1 à 4, z 1 à 5, au-dessus du sol de barrières.
		ShipEntity ship = spawn(helper, new BlockPos(1, 2, 0), 1_000.0);
		int[] tick = {0};
		int[] measured = {0};
		int[] changes = {0};
		int[] poses = {-1};
		int[] lastPoses = {-1};
		ShipThrust[] previous = {null};
		Vector3d settled = new Vector3d();
		double[] drift = {0.0};
		helper.onEachTick(() -> {
			if (ship.isRemoved()) {
				return;
			}
			int t = tick[0]++;
			ship.applyPilotInput(new PilotInput(0, 0, t % 2 == 0 ? 0.3F : 0.7F, 0, 0, 0), false);
			if (t == 10) {
				poses[0] = ship.control().posesBroadcast();
				settled.set(ship.getTransform().position());
			}
			if (t > 10) {
				drift[0] = Math.max(drift[0], new Vector3d(ship.getTransform().position()).distance(settled));
				// Compté au même endroit que les ticks : poses diffusées par les post-ticks des ticks mesurés, ni plus ni moins.
				lastPoses[0] = ship.control().posesBroadcast();
				measured[0]++;
				ShipThrust thrust = thrust(helper, ship);
				if (thrust != null && previous[0] != null && !thrust.equals(previous[0])) {
					changes[0]++;
				}
				previous[0] = thrust;
			}
		});
		helper.runAfterDelay(80, () -> {
			try {
				int sent = lastPoses[0] - poses[0];
				com.spacecraft.SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterEffects] poussée alternée contre le mur : %d poses pour %d ticks,"
					+ " %d changements ; tremblement au contact %.3f bloc", sent, measured[0], changes[0], drift[0]));
				helper.assertTrue(drift[0] < MAX_WALL_DRIFT, String.format(Locale.ROOT, "le vaisseau reste au mur pendant la mesure : %.3f bloc",
					drift[0]));
				helper.assertTrue(changes[0] >= measured[0] - 3, "poussée quantifiée qui change à chaque tick : " + changes[0] + " sur "
					+ measured[0]);
				helper.assertTrue(sent <= measured[0], "poses diffusées : " + sent + " pour " + measured[0] + " ticks (au plus une par tick)");
				helper.assertTrue(sent >= changes[0], "une pose à chaque changement : " + sent + " pour " + changes[0] + " changements");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Diffusion forcée seule (THRUSTER_EFFECTS_DESIGN §3.3), sur un vaisseau vraiment immobile : simulé, un vaisseau diffuse sa pose à
	 * chaque tick ; la poussée ne force donc une pose qu'au tick où le contrôleur cesse de travailler sans que rien ne bouge,
	 * l'endormissement. Vaisseau libre au repos, sans commande : au tick où il s'endort, pose aux commandes nulles ; au tick suivant,
	 * position identique au bit près et poussée absente, une pose forcée (hors battement d'une seconde) ; ensuite, pendant
	 * {@value #SLEEP_WATCH_TICKS} ticks, aucun mouvement et plus aucune pose que les battements.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 160)
	public void sleepingShipGetsOneForcedPose(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		long[] asleepAt = {Long.MIN_VALUE};
		Vector3d still = new Vector3d();
		int[] previousPoses = {ship.control().posesBroadcast()};
		int[] watched = {0};
		boolean[] forced = {false};
		StringBuilder errors = new StringBuilder();
		helper.onEachTick(() -> {
			if (ship.isRemoved()) {
				return;
			}
			long now = helper.getLevel().getGameTime();
			int poses = ship.control().posesBroadcast();
			int sent = poses - previousPoses[0];
			previousPoses[0] = poses;
			if (asleepAt[0] == Long.MIN_VALUE) {
				if (ship.isAsleep()) {
					asleepAt[0] = now;
					still.set(ship.getTransform().position());
					ShipThrust last = ship.control().sentThrust();
					if (sent != 1 || last == null || !last.idle()) {
						errors.append("tick d'endormissement : ").append(sent).append(" pose(s), poussée ").append(last).append("; ");
					}
				}
				return;
			}
			if (watched[0] >= SLEEP_WATCH_TICKS) {
				return;
			}
			watched[0]++;
			// Battement d'une seconde d'un vaisseau qui ne bouge pas (ShipEntity#afterPhysics, tickCount % 20).
			boolean heartbeat = ship.tickCount % 20 == 0;
			if (!new Vector3d(ship.getTransform().position()).equals(still) || !ship.isAsleep()) {
				errors.append("endormi, il bouge ou se réveille au tick +").append(now - asleepAt[0]).append("; ");
			}
			if (now == asleepAt[0] + 1) {
				forced[0] = !heartbeat;
				if (sent != 1 || ship.control().sentThrust() != null || ship.control().lastPoseTick() != now) {
					errors.append("premier tick endormi : ").append(sent).append(" pose(s), poussée diffusée ").append(ship.control().sentThrust())
						.append("; ");
				}
			} else if (sent != (heartbeat ? 1 : 0)) {
				errors.append("tick +").append(now - asleepAt[0]).append(" : ").append(sent).append(" pose(s), battement ").append(heartbeat)
					.append("; ");
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(watched[0] >= SLEEP_WATCH_TICKS, "endormi et observé " + watched[0] + " ticks (état "
				+ ship.getMotionState() + ")"))
			.thenExecute(() -> {
				try {
					com.spacecraft.SpaceCraft.LOGGER.info("[ThrusterEffects] endormissement : pose forcée au premier tick endormi {}, {} ticks immobiles",
						forced[0] ? "(hors battement)" : "(confondue avec le battement)", watched[0]);
					helper.assertTrue(errors.isEmpty(), errors.toString());
					helper.assertTrue(forced[0], "premier tick endormi confondu avec le battement : la pose forcée n'est pas isolée");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Coût serveur des effets de poussée (critère 8 : ≤ 5 µs par vaisseau et par tick, médiane ; seuil du test resserré à
	 * {@value #SERVER_COST_LIMIT_MICROS} µs, mesuré vers 0,3 µs, pour détecter une vraie régression) : ce que le post-tick ajoute, la
	 * poussée de la pose (deux fois : comparaison et pose) à chaque tick et le recalcul des muets tous les 10 ticks (forcé ici pour le
	 * mesurer). Vaisseau éveillé qui pousse ; chaque tick simulé rejoue la mesure 25 fois (code compilé, comme sur un serveur qui tourne
	 * depuis un moment) ; médiane sur 150 ticks au moins.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 310)
	public void serverCostIsSmall(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, FREE, 1_000.0);
		int repeats = 25;
		double[] perTick = new double[200];
		double[] refreshes = new double[200];
		int[] count = {0};
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (ship.isRemoved()) {
				return;
			}
			ship.applyPilotInput(new PilotInput(0, 0.02F, tick[0]++ % 7 == 0 ? 0.01F : 0.0F, 0, 0, 0), false);
			if (tick[0] <= 10 || count[0] >= perTick.length || !ship.wasSimulatedLastTick()) {
				// Tick sans physique (le serveur de test peut sauter un vaisseau) : rien à mesurer.
				return;
			}
			long now = helper.getLevel().getGameTime();
			long thrustNanos = 0L;
			long refreshNanos = 0L;
			for (int i = 0; i < repeats; i++) {
				long start = System.nanoTime();
				ShipThrust compared = ship.control().thrustAt(now);
				ShipThrust sent = ship.control().thrustAt(now);
				long middle = System.nanoTime();
				ShipController.forceThrusterMutesRefresh(ship);
				ShipController.refreshThrusterMutes(ship, now);
				long end = System.nanoTime();
				thrustNanos += middle - start;
				refreshNanos += end - middle;
				if (compared == null || !compared.equals(sent)) {
					throw helper.assertionException("poussée absente ou instable : " + compared);
				}
			}
			double refresh = refreshNanos / 1000.0 / repeats;
			refreshes[count[0]] = refresh;
			perTick[count[0]++] = thrustNanos / 1000.0 / repeats + refresh / ShipController.MUTES_INTERVAL_TICKS;
		});
		helper.runAfterDelay(290, () -> {
			try {
				helper.assertTrue(count[0] >= 150, "ticks simulés mesurés : " + count[0]);
				double[] sorted = Arrays.copyOf(perTick, count[0]);
				Arrays.sort(sorted);
				double[] refreshSorted = Arrays.copyOf(refreshes, count[0]);
				Arrays.sort(refreshSorted);
				double median = sorted[sorted.length / 2];
				com.spacecraft.SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterEffects] coût serveur par tick : médiane %.3f µs (90 %% %.3f µs) ; "
					+ "recalcul des muets %.3f µs (tous les %d ticks)", median, sorted[sorted.length * 9 / 10], refreshSorted[refreshSorted.length / 2],
					ShipController.MUTES_INTERVAL_TICKS));
				helper.assertTrue(median <= SERVER_COST_LIMIT_MICROS, String.format(Locale.ROOT, "coût serveur médian %.3f µs > %.1f µs", median,
					SERVER_COST_LIMIT_MICROS));
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Ancres des six propulseurs réels, dans leurs 24 orientations : celles de {@link FootprintBlock#toGrid} pour le point déclaré
	 * ({@code ThrusterVisuals}, px de la maquette), axe = {@link FootprintBlock#front}, haut = {@link FootprintBlock#up} ; des bouches
	 * pour tous (flamme blanche des atmosphériques retournés), une hélice si et seulement si atmosphérique, derrière ses bouches (plus
	 * loin de l'avant, dans la case principale, contre la coque) ; un bloc qui n'est pas un propulseur n'a pas d'ancre.
	 */
	@GameTest(maxTicks = 5)
	public void anchorsMatchTheFootprint(GameTestHelper helper) {
		BlockPos main = new BlockPos(10, 64, -3);
		for (net.minecraft.world.level.block.Block block : List.of(ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER,
			ModBlocks.ION_THRUSTER, ModBlocks.LARGE_ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER, ModBlocks.LARGE_HYDROGEN_THRUSTER)) {
			var thruster = FootprintThrusters.block(block);
			var visual = thruster.visual();
			boolean atmospheric = thruster.type() == ThrusterType.ATMOSPHERIC;
			for (com.spacecraft.content.block.armor.shape.ShapeOrientation orientation : com.spacecraft.content.block.armor.shape.ShapeOrientation.values()) {
				String what = block.getDescriptionId() + " " + orientation;
				BlockState state = thruster.mainState(orientation);
				ThrusterAnchors.Resolved resolved = ThrusterAnchors.resolve(state, main);
				helper.assertTrue(resolved != null, what + " : aucune ancre");
				helper.assertTrue(resolved.mouths().size() == visual.nozzles().size() && !resolved.mouths().isEmpty(), what + " : bouches, "
					+ resolved);
				helper.assertTrue((resolved.rotor() != null) == atmospheric, what + " : hélice si et seulement si atmosphérique, " + resolved);
				Direction axis = FootprintBlock.front(state);
				Vec3 front = new Vec3(axis.getStepX(), axis.getStepY(), axis.getStepZ());
				for (int i = 0; i < resolved.mouths().size(); i++) {
					ThrusterAnchors.Mouth mouth = resolved.mouths().get(i);
					var declared = visual.nozzles().get(i);
					Vec3 expected = FootprintBlock.toGrid(state, main, new Vec3(declared.x() / 16.0, declared.y() / 16.0, declared.z() / 16.0));
					helper.assertTrue(expected.distanceTo(new Vec3(mouth.x(), mouth.y(), mouth.z())) < 1.0e-6, what + " : " + expected + " ≠ "
						+ mouth);
					helper.assertValueEqual(mouth.axis(), FootprintBlock.front(state), what + " : axe");
					helper.assertValueEqual(mouth.up(), FootprintBlock.up(state), what + " : haut");
					helper.assertTrue(Math.abs(mouth.radius() - declared.radius() / 16.0) < 1.0e-6, what + " : rayon de bouche");
				}
				if (atmospheric) {
					ThrusterAnchors.RotorAnchor rotor = resolved.rotor();
					var declared = visual.rotor();
					Vec3 expected = FootprintBlock.toGrid(state, main, new Vec3(declared.x() / 16.0, declared.y() / 16.0, declared.z() / 16.0));
					Vec3 hub = new Vec3(rotor.x(), rotor.y(), rotor.z());
					helper.assertTrue(expected.distanceTo(hub) < 1.0e-6, what + " : " + expected + " ≠ " + rotor);
					helper.assertValueEqual(rotor.axis(), FootprintBlock.front(state), what + " : axe");
					helper.assertTrue(Math.abs(rotor.radius() - declared.radius() / 16.0) < 1.0e-6, what + " : rayon");
					helper.assertTrue(rotor.maxOmega() < com.spacecraft.content.block.ship.ThrusterVisual.maxOmega(declared.blades()), what
						+ " : repliement");
					// Hélice derrière la bouche (plus loin de l'avant), dans la tranche de la case principale, contre la coque.
					for (ThrusterAnchors.Mouth mouth : resolved.mouths()) {
						helper.assertTrue(hub.subtract(mouth.x(), mouth.y(), mouth.z()).dot(front) < 0.0, what + " : hélice devant la bouche");
					}
					double depth = hub.subtract(Vec3.atCenterOf(main)).dot(front);
					helper.assertTrue(Math.abs(depth) < 0.5, what + " : hélice hors de la tranche de la case principale (" + depth + ")");
				}
			}
		}
		helper.assertTrue(ThrusterAnchors.resolve(ModBlocks.COCKPIT.defaultBlockState(), main) == null, "pas un propulseur");
		helper.succeed();
	}
}
