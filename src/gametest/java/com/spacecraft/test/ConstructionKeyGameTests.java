package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Touche P sur la construction articulée (2026-12-02), suite de {@link RetractablePlugGameTests} : portée de l'action de
 * grille {@code lock_toggle} (la seule grille du bloc), plusieurs paires prêtes en un seul appui (et une seconde paire
 * écartée par le premier recalage), touche P et HUD vus de la tête, droits des propriétaires avec la protection active,
 * vaisseaux amarrés à la tête d'un rotor libérés depuis la station.
 *
 * <p>Géométrie des quatre premiers cas : A ({@link JointTests#shipWithBase}, piston tourné vers le bas, tête dans le trou
 * du pont) porte un port d'amarrage au bord est du pont ; au-dessous, une station ancrée en L : une prise sous le
 * connecteur de la tête (s'il y en a un), port vers le haut, une rangée d'armure, une colonne, et une prise face au port de
 * A, port à l'ouest. Faces confondues : le plug de la tête et le port de A sont prêts sur la même station. Gravité des
 * vaisseaux coupée, sauf pour les droits (environnement de protection, vaisseaux ancrés).
 */
public class ConstructionKeyGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	/** Origine (relative) du vaisseau A. */
	private static final BlockPos ORIGIN = new BlockPos(2, 4, 2);
	/** Connecteur sous la tête du piston de A (repère de la tête), port vers le bas. */
	private static final BlockPos HEAD_CONNECTOR = new BlockPos(0, -1, 0);
	/** Port d'amarrage de A (et de la station du rotor), au bord est du pont, port à l'est. */
	private static final BlockPos DOCK_PORT = new BlockPos(3, 0, 1);
	/** Batterie de {@link JointTests#shipWithBase} : bloc d'où part l'action de grille. */
	private static final BlockPos BATTERY = new BlockPos(0, 1, 1);
	/** Station en L : origine (relative), sous le connecteur de la tête ; ses deux prises (locales). */
	private static final BlockPos STATION_ORIGIN = ORIGIN.offset(1, -2, 1);
	private static final BlockPos PLUG_SOCKET = BlockPos.ZERO;
	private static final BlockPos PORT_SOCKET = new BlockPos(3, 2, 0);
	/** Désalignement du cas à deux paires : angle de chaque rotation (degrés), écart des faces le long des normales (bloc). */
	private static final double TILT_DEG = 8.0;
	private static final double CLEARANCE = 0.15;
	/** Variante au port haut (seconde paire écartée) : port de A en haut d'une colonne, prise de la station en face. */
	private static final BlockPos HIGH_PORT = new BlockPos(3, 2, 1);
	private static final BlockPos HIGH_SOCKET = new BlockPos(3, 4, 0);
	/** Roulis autour de l'axe est-ouest (degrés) : au-delà de l'arrondi du roulis, sous le seuil d'angle des paires prêtes. */
	private static final double ROLL_DEG = 10.0;
	/** Station du rotor (tourné vers le haut) : origine (relative) ; connecteur sur la tête (repère de la tête), port vers le haut. */
	private static final BlockPos ROTOR_ORIGIN = new BlockPos(1, 1, 1);
	private static final BlockPos ROTOR_HEAD_CONNECTOR = new BlockPos(0, 1, 0);
	/** Vaisseau amarré à la tête du rotor (connecteur vers le bas en (0, 0, 0)) : origine (relative). */
	private static final BlockPos ROTOR_DOCKED = ROTOR_ORIGIN.offset(1, 4, 1);
	/** Vaisseau amarré à la coque de la station du rotor (connecteur à l'ouest en (0, 0, 0)) : origine (relative). */
	private static final BlockPos HULL_DOCKED = ROTOR_ORIGIN.offset(DOCK_PORT).east();
	private static final String NOTHING = "message.spacecraft.dock.nothing";
	private static final String LOCKED = "message.spacecraft.dock.locked";
	private static final String UNLOCKED = "message.spacecraft.dock.unlocked";
	private static final String DENIED = "message.spacecraft.dock.denied";

	// --- Géométrie --------------------------------------------------------------------------------------------

	/** A : piston tourné vers le bas, port d'amarrage à l'est. */
	private static ShipEntity shipWithPort(GameTestHelper helper) {
		return JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
	}

	/** Station en L ancrée sous A (voir la classe), faces de ses prises confondues avec celles de A. */
	private static ShipEntity station(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(PLUG_SOCKET, DockingTests.connector(Direction.UP));
		TopologyTests.box(storage, new BlockPos(1, 0, 0), new BlockPos(3, 0, 0), TopologyTests.armor());
		storage.setBlockState(new BlockPos(3, 1, 0), TopologyTests.armor());
		storage.setBlockState(PORT_SOCKET, DockingTests.connector(Direction.WEST));
		ShipEntity station = TopologyTests.spawn(helper, storage, STATION_ORIGIN);
		station.setAnchored(true);
		return station;
	}

	/** Station du rotor, ancrée : rotor tourné vers le haut, port d'amarrage à l'est. */
	private static ShipEntity rotorStation(GameTestHelper helper) {
		ShipEntity station = JointTests.shipWithBase(helper, ROTOR_ORIGIN, ModBlocks.ROTOR, Direction.UP, 1,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
		station.setAnchored(true);
		return station;
	}

	/** A au port haut : piston tourné vers le bas, colonne d'armure au bord est du pont, port à l'est en haut de la colonne. */
	private static ShipEntity shipWithHighPort(GameTestHelper helper) {
		return JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1, storage -> {
			storage.setBlockState(DOCK_PORT, TopologyTests.armor());
			storage.setBlockState(DOCK_PORT.above(), TopologyTests.armor());
			storage.setBlockState(HIGH_PORT, DockingTests.connector(Direction.EAST));
		});
	}

	/** Station en L du port haut : prise du plug, rangée d'armure, colonne plus haute, prise face au port haut de A. */
	private static ShipEntity highStation(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(PLUG_SOCKET, DockingTests.connector(Direction.UP));
		TopologyTests.box(storage, new BlockPos(1, 0, 0), new BlockPos(3, 0, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 1, 0), new BlockPos(3, 3, 0), TopologyTests.armor());
		storage.setBlockState(HIGH_SOCKET, DockingTests.connector(Direction.WEST));
		ShipEntity station = TopologyTests.spawn(helper, storage, STATION_ORIGIN);
		station.setAnchored(true);
		return station;
	}

	/** Vaisseau amarrable sur la tête du rotor : connecteur vers le bas, armure au-dessus. */
	private static ShipEntity onRotorHead(GameTestHelper helper) {
		return TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.DOWN), BlockPos.ZERO.above(),
			DockingTests.armor()), ROTOR_DOCKED);
	}

	// --- Aides --------------------------------------------------------------------------------------------------

	/** Tête apparue et groupe formé avec son articulation. */
	private static boolean formed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		return head != null && JointTests.clusterJoint(head) != null;
	}

	/**
	 * Action de grille {@code lock_toggle} lancée depuis la batterie de A (logique : bouton, minuterie, programme, barre d'un
	 * siège qui ne pilote pas). La barre du pilote aux commandes, elle, la change en touche P ({@code ClientToolbar#trigger}).
	 */
	private static void gridLockToggle(GameTestHelper helper, ShipEntity ship) {
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BATTERY, BatteryBlockEntity.class);
		ActionService.Result result = ActionService.perform(battery.gridContext(), new Agent.BlockAgent(battery),
			new ActionSlot(ActionTarget.GridRef.INSTANCE, "lock_toggle", ActionArg.NONE));
		helper.assertValueEqual(result, ActionService.Result.OK, "action de grille « lock_toggle »");
	}

	private static boolean plugLocked(ShipEntity head, ShipEntity station) {
		return DockingTests.linked(head, HEAD_CONNECTOR, DockLink.Kind.CONNECTOR) && DockingTests.linked(station, PLUG_SOCKET, DockLink.Kind.CONNECTOR);
	}

	private static boolean portLocked(ShipEntity ship, ShipEntity station) {
		return DockingTests.linked(ship, DOCK_PORT, DockLink.Kind.CONNECTOR) && DockingTests.linked(station, PORT_SOCKET, DockLink.Kind.CONNECTOR);
	}

	/** Le plug de la tête et le port de A sont prêts face à leur prise. */
	private static void assertBothReady(GameTestHelper helper, DockingService docking, ShipEntity ship, ShipEntity head, ShipEntity station) {
		helper.assertTrue(docking.isReady(head, HEAD_CONNECTOR) && docking.isReady(station, PLUG_SOCKET), "plug de la tête prêt");
		helper.assertTrue(docking.isReady(ship, DOCK_PORT) && docking.isReady(station, PORT_SOCKET), "port de A prêt");
	}

	/** HUD du pilote de {@code ship} : drapeaux {@code present} levés, {@code absent} baissés. */
	private static void assertHud(GameTestHelper helper, ShipEntity ship, int present, int absent, String label) {
		int flags = DockingService.hudFlags(ship);
		helper.assertTrue((flags & present) == present && (flags & absent) == 0, label + " : drapeaux " + Integer.toBinaryString(flags));
	}

	/** Pose monde inchangée, à 1e-6 près (coins d'une boîte de ±6 blocs). */
	private static void assertUnmoved(GameTestHelper helper, ShipEntity ship, LocalTransform before, String label) {
		double deviation = before.maxDeviation(JointTests.worldOf(ship), new Vector3d(-6.0), new Vector3d(6.0));
		helper.assertTrue(deviation < 1.0e-6, label + " immobile : écart " + deviation);
	}

	/**
	 * Désalignement du cas à deux paires : A et sa tête tournés de {@value #TILT_DEG}° autour de la verticale puis de l'axe
	 * est-ouest, autour du milieu des faces du plug et du port, puis écartés de {@value #CLEARANCE} bloc de chaque prise
	 * (vers le haut, vers l'ouest), sans recouvrement.
	 */
	private static void misalign(ShipEntity ship, ShipEntity head) {
		misalign(ship, head, DOCK_PORT, new Quaterniond().rotateY(Math.toRadians(TILT_DEG)).rotateX(Math.toRadians(TILT_DEG)));
	}

	/** A et sa tête tournés de {@code delta} autour du milieu des faces du plug et du port {@code port}, puis écartés comme ci-dessus. */
	private static void misalign(ShipEntity ship, ShipEntity head, BlockPos port, Quaterniond delta) {
		Vector3d pivot = DockingTests.faceCenter(head, HEAD_CONNECTOR).add(DockingTests.faceCenter(ship, port)).mul(0.5);
		Vector3d shift = new Vector3d(-CLEARANCE, CLEARANCE, 0.0);
		for (ShipEntity member : List.of(ship, head)) {
			ShipTransform pose = member.getTransform();
			Vector3d position = delta.transform(new Vector3d(pose.position()).sub(pivot)).add(pivot).add(shift);
			member.setPose(position, new Quaterniond(delta).mul(pose.rotation()).normalize());
		}
	}

	/** Angle (degrés) entre la normale du connecteur {@code posA} de {@code a} et l'opposée de celle de {@code posB} de {@code b}. */
	private static double tilt(ShipEntity a, BlockPos posA, ShipEntity b, BlockPos posB) {
		Vector3d na = a.getTransform().rotation().transform(normal(a, posA));
		Vector3d nb = b.getTransform().rotation().transform(normal(b, posB));
		return Math.toDegrees(na.angle(nb.negate()));
	}

	private static Vector3d normal(ShipEntity ship, BlockPos pos) {
		Direction facing = SEBlock.facing(ship.getBlockState(pos));
		return new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ());
	}

	// --- Portée de lock_toggle ------------------------------------------------------------------------------------

	/**
	 * Portée de l'action de grille {@code lock_toggle} (2026-12-02) : la seule grille du bloc, alors que la touche P du pilote
	 * vaut pour toute sa construction articulée. Le plug de la tête et le port de A sont prêts : {@code lock_toggle} depuis
	 * A verrouille son port, pas le plug ; la touche P de A verrouille le plug ; {@code lock_toggle} déverrouille le port de
	 * A, pas le plug ; le port de nouveau prêt, la touche P le verrouille, puis, rien de prêt, déverrouille les deux.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void gridLockToggleStaysOnItsGrid(GameTestHelper helper) {
		ShipEntity ship = shipWithPort(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity station = station(helper);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.DOWN));
			})
			.thenWaitUntil(() -> assertBothReady(helper, docking, ship, head[0], station))
			.thenExecute(() -> {
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "grid-lock-toggle");
				gridLockToggle(helper, ship);
			})
			.thenWaitUntil(() -> helper.assertTrue(portLocked(ship, station), "port de A verrouillé par lock_toggle"))
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!plugLocked(head[0], station), "lock_toggle de A : plug de la tête pas verrouillé");
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR), "plug de la tête toujours prêt");
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(plugLocked(head[0], station), "plug de la tête verrouillé par la touche P de A"))
			.thenExecute(() -> {
				helper.assertTrue(portLocked(ship, station), "port de A toujours verrouillé");
				gridLockToggle(helper, ship);
			})
			.thenWaitUntil(() -> helper.assertTrue(!portLocked(ship, station), "port de A déverrouillé par lock_toggle"))
			.thenExecuteAfter(2, () -> helper.assertTrue(plugLocked(head[0], station), "lock_toggle de A : plug de la tête toujours verrouillé"))
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(ship, DOCK_PORT), "port de A de nouveau prêt"))
			.thenExecute(() -> docking.requestLockKey(ship, probe[0].player))
			.thenWaitUntil(() -> helper.assertTrue(portLocked(ship, station), "port de A verrouillé par la touche P de A"))
			.thenExecute(() -> {
				helper.assertTrue(plugLocked(head[0], station), "plug toujours verrouillé");
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!portLocked(ship, station) && !plugLocked(head[0], station),
				"port et plug déverrouillés par la touche P de A"))
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 2, "touche P : « verrouillé » à chaque verrouillage");
				helper.assertValueEqual(probe[0].overlayMessages(UNLOCKED).size(), 1, "touche P : « déverrouillé »");
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
				station.discard();
			})
			.thenSucceed();
	}

	// --- Plusieurs paires prêtes en un appui ------------------------------------------------------------------------

	/**
	 * Plusieurs paires prêtes en un appui (2026-12-02) : le plug de la tête et le port de A, prêts sur la même station ancrée,
	 * A et sa tête désalignés ({@link #misalign}). Chaque recalage ne redresse que l'inclinaison de sa paire ; l'autre
	 * rotation, roulis au-delà de l'arrondi ({@code connectorRollSnapDeg}), reste. Un seul appui de la touche P de A
	 * verrouille les deux : le premier verrouillage recale A et sa tête ; le second, entre deux groupes déjà verrouillés dans
	 * le même appui, se fait sans recalage (encore prête sur les poses courantes : à 0,21 bloc, 8°). Rien ne bouge ensuite, les
	 * deux liens tiennent, un seul « verrouillé ». Avant, le second recalage déplaçait de {@value #TILT_DEG}° le groupe que le
	 * premier venait de lier, et ce premier lien était rompu à la validation suivante (« Lien perdu »).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void plugAndPortLockInOnePress(GameTestHelper helper) {
		ShipEntity ship = shipWithPort(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity station = station(helper);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] poses = new LocalTransform[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.DOWN));
			})
			.thenWaitUntil(() -> assertBothReady(helper, docking, ship, head[0], station))
			.thenExecute(() -> misalign(ship, head[0]))
			.thenExecuteAfter(2, () -> {
				assertBothReady(helper, docking, ship, head[0], station);
				double plugTilt = tilt(head[0], HEAD_CONNECTOR, station, PLUG_SOCKET);
				double portTilt = tilt(ship, DOCK_PORT, station, PORT_SOCKET);
				helper.assertTrue(plugTilt > TILT_DEG - 1.0 && portTilt > TILT_DEG - 1.0, "deux paires prêtes mais inclinées : plug " + plugTilt
					+ "°, port " + portTilt + "°");
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "one-press");
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(plugLocked(head[0], station) && portLocked(ship, station), "plug et port verrouillés par un seul appui"))
			.thenExecute(() -> {
				poses[0] = JointTests.worldOf(ship);
				poses[1] = JointTests.worldOf(head[0]);
			})
			.thenExecuteFor(5, () -> {
				helper.assertTrue(plugLocked(head[0], station) && portLocked(ship, station), "les deux liens tiennent, aucun lien perdu");
				assertUnmoved(helper, ship, poses[0], "A");
				assertUnmoved(helper, head[0], poses[1], "tête");
			})
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 1, "un seul « verrouillé »");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.frame() == station && cluster.contains(head[0]),
					"groupe statique station + A + tête : " + cluster);
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
				station.discard();
			})
			.thenSucceed();
	}

	/**
	 * Seconde paire écartée par le premier recalage (2026-12-02) : port de A en haut d'une colonne, 3,5 blocs au-dessus du
	 * plug. A et sa tête roulés de {@value #ROLL_DEG}° autour de l'axe est-ouest (autour du milieu des deux faces), écartés de
	 * {@value #CLEARANCE} bloc : les deux paires sont prêtes. Le port, relevé le premier (A est inscrit avant sa tête), est
	 * verrouillé et recalé : roulis gardé (au-delà de l'arrondi), face du port ramenée sur sa prise, ce qui écarte le plug de
	 * plus de {@code connectorCaptureDistance}. Le plug n'est plus prêt sur les poses courantes : il n'est pas verrouillé
	 * (avant, il l'était tel quel, hors des seuils), et le pilote lit « verrouillé ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void secondPairOutOfReachAfterFirstLock(GameTestHelper helper) {
		ShipEntity ship = shipWithHighPort(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity station = highStation(helper);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		Runnable bothReady = () -> {
			helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(station, PLUG_SOCKET), "plug de la tête prêt");
			helper.assertTrue(docking.isReady(ship, HIGH_PORT) && docking.isReady(station, HIGH_SOCKET), "port haut de A prêt");
		};
		Runnable onlyPort = () -> {
			helper.assertTrue(DockingTests.linked(ship, HIGH_PORT, DockLink.Kind.CONNECTOR) && DockingTests.linked(station, HIGH_SOCKET,
				DockLink.Kind.CONNECTOR), "port haut de A verrouillé");
			helper.assertTrue(!plugLocked(head[0], station), "plug écarté par le recalage du port : pas verrouillé");
			double reach = DockingTests.faceCenter(head[0], HEAD_CONNECTOR).distance(DockingTests.faceCenter(station, PLUG_SOCKET));
			helper.assertTrue(reach > ShipSettings.connectorCaptureDistance && !docking.isReady(head[0], HEAD_CONNECTOR),
				"plug hors de portée et pas prêt : faces à " + reach + " bloc");
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.DOWN));
			})
			.thenWaitUntil(bothReady)
			.thenExecute(() -> misalign(ship, head[0], HIGH_PORT, new Quaterniond().rotateX(Math.toRadians(ROLL_DEG))))
			.thenExecuteAfter(2, () -> {
				bothReady.run();
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "second-pair");
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(ship, HIGH_PORT, DockLink.Kind.CONNECTOR), "port haut verrouillé par la touche P"))
			.thenExecuteFor(5, onlyPort)
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 1, "« verrouillé » malgré le plug écarté");
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
				station.discard();
			})
			.thenSucceed();
	}

	// --- Vu de la tête -----------------------------------------------------------------------------------------------

	/**
	 * Touche P et HUD de la tête (2026-12-02) : ils valent aussi pour la construction articulée vue de la tête. Pas de
	 * connecteur sur la tête ; le port de A est prêt face à la station : le HUD de la tête affiche « connecteur prêt » ; la
	 * touche P de la tête verrouille le port de A, et son HUD passe à « verrouillé » ; de nouveau, elle le déverrouille.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void headKeyAndHudCoverShipPort(GameTestHelper helper) {
		ShipEntity ship = shipWithPort(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity station = station(helper);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenWaitUntil(() -> {
				helper.assertTrue(docking.isReady(ship, DOCK_PORT) && docking.isReady(station, PORT_SOCKET), "port de A prêt");
				assertHud(helper, JointTests.requireHead(helper, base), PilotStatusPayload.CONNECTOR_READY, PilotStatusPayload.CONNECTOR_LOCKED,
					"HUD de la tête : port de A prêt");
			})
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				helper.assertTrue(!docking.isReady(station, PLUG_SOCKET), "rien face à la prise du plug");
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "head-key");
				docking.requestLockKey(head[0], probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(portLocked(ship, station), "port de A verrouillé par la touche P de la tête"))
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 1, "touche P de la tête : « verrouillé »");
				assertHud(helper, head[0], PilotStatusPayload.CONNECTOR_LOCKED, PilotStatusPayload.CONNECTOR_READY, "HUD de la tête : port de A verrouillé");
				docking.requestLockKey(head[0], probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!portLocked(ship, station), "port de A déverrouillé par la touche P de la tête"))
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(UNLOCKED).size(), 1, "touche P de la tête : « déverrouillé »");
				helper.assertValueEqual(probe[0].overlayMessages(NOTHING).size(), 0, "jamais « rien à verrouiller »");
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
				station.discard();
			})
			.thenSucceed();
	}

	// --- Station du rotor ----------------------------------------------------------------------------------------------

	/**
	 * Touche P du poste d'une station ancrée (2026-12-02) : elle libère aussi les vaisseaux amarrés aux têtes de ses
	 * articulations, comme ceux amarrés à sa coque. Rotor tourné vers le haut, C amarré au connecteur de sa tête, D au port
	 * de la coque : un seul appui les libère tous les deux, un seul « déverrouillé » ; la tête garde son articulation.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void stationKeyFreesShipsDockedToRotorHead(GameTestHelper helper) {
		ShipEntity station = rotorStation(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, station);
		ShipEntity onHead = onRotorHead(helper);
		ShipEntity onHull = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), BlockPos.ZERO.east(),
			DockingTests.armor()), HULL_DOCKED);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(ROTOR_HEAD_CONNECTOR, DockingTests.connector(Direction.UP));
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(docking.lockForTests(head[0], ROTOR_HEAD_CONNECTOR, onHead, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"C amarré à la tête du rotor");
				helper.assertValueEqual(docking.lockForTests(station, DOCK_PORT, onHull, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"D amarré à la coque");
			})
			.thenExecuteAfter(2, () -> {
				ShipCluster cluster = station.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && cluster.contains(onHead) && cluster.contains(onHull),
					"groupe station + tête + C + D : " + cluster);
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "rotor-station-key");
				// Touche P du poste de la station.
				docking.requestLockKey(station, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!onHead.dock().hasLinks() && !onHull.dock().hasLinks(), "C et D libérés par la touche P de la station"))
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(UNLOCKED).size(), 1, "un seul « déverrouillé »");
				helper.assertTrue(!DockingTests.linked(head[0], ROTOR_HEAD_CONNECTOR, DockLink.Kind.CONNECTOR)
					&& !DockingTests.linked(station, DOCK_PORT, DockLink.Kind.CONNECTOR), "liens retirés des deux côtés");
				helper.assertTrue(head[0].dock().links().size() == 1
					&& head[0].dock().links().stream().allMatch(link -> link.kind() == DockLink.Kind.JOINT),
					"la tête garde son articulation");
				probe[0].remove(helper);
				head[0].discard();
				onHead.discard();
				onHull.discard();
				station.discard();
			})
			.thenSucceed();
	}

	// --- Droits ------------------------------------------------------------------------------------------------------

	/**
	 * Protection active (2026-12-02) : la touche P sur la construction articulée vérifie les droits à chaque paire et à chaque
	 * lien. Station du rotor (propriétaire a), C ancré face au connecteur de la tête. Tête à a, C à b : la touche P de a est
	 * refusée, rien n'est verrouillé. Tête à b, C à a : refusée aussi. Tête et C à b, verrouillés : la touche P de a ne les
	 * libère pas (« rien à verrouiller ») ; celle de b les libère.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void keyRespectsOwnersOfHeadAndPartner(GameTestHelper helper) {
		ShipEntity station = rotorStation(helper);
		JointBaseBlockEntity base = JointTests.shipBase(helper, station);
		ShipEntity onHead = onRotorHead(helper);
		onHead.setAnchored(true);
		PacketProbe ownerA = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "key-owner-a");
		PacketProbe ownerB = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 1), "key-owner-b");
		station.setOwner(ownerA.player.getUUID(), ownerA.player.getScoreboardName());
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		Runnable notLocked = () -> helper.assertTrue(!DockingTests.linked(head[0], ROTOR_HEAD_CONNECTOR, DockLink.Kind.CONNECTOR)
			&& !onHead.dock().hasLinks(), "tête et C pas verrouillés");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(ROTOR_HEAD_CONNECTOR, DockingTests.connector(Direction.UP));
				head[0].setOwner(ownerA.player.getUUID(), ownerA.player.getScoreboardName());
				onHead.setOwner(ownerB.player.getUUID(), ownerB.player.getScoreboardName());
			})
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(head[0], ROTOR_HEAD_CONNECTOR) && docking.isReady(onHead, BlockPos.ZERO), "tête et C prêts"))
			.thenExecute(() -> docking.requestLockKey(station, ownerA.player))
			.thenExecuteAfter(2, () -> {
				notLocked.run();
				helper.assertValueEqual(ownerA.overlayMessages(DENIED).size(), 1, "partenaire d'un autre joueur : refusé");
				helper.assertValueEqual(ownerA.overlayMessages(LOCKED).size(), 0, "jamais « verrouillé »");
				head[0].setOwner(ownerB.player.getUUID(), ownerB.player.getScoreboardName());
				onHead.setOwner(ownerA.player.getUUID(), ownerA.player.getScoreboardName());
				docking.requestLockKey(station, ownerA.player);
			})
			.thenExecuteAfter(2, () -> {
				notLocked.run();
				helper.assertValueEqual(ownerA.overlayMessages(DENIED).size(), 2, "tête d'un autre joueur : refusé");
				helper.assertValueEqual(ownerA.overlayMessages(LOCKED).size(), 0, "jamais « verrouillé »");
				onHead.setOwner(ownerB.player.getUUID(), ownerB.player.getScoreboardName());
				helper.assertValueEqual(docking.lockForTests(head[0], ROTOR_HEAD_CONNECTOR, onHead, BlockPos.ZERO), DockingService.LockResult.LOCKED,
					"tête et C de b, verrouillés");
			})
			.thenExecuteAfter(2, () -> docking.requestLockKey(station, ownerA.player))
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(DockingTests.linked(head[0], ROTOR_HEAD_CONNECTOR, DockLink.Kind.CONNECTOR)
					&& DockingTests.linked(onHead, BlockPos.ZERO, DockLink.Kind.CONNECTOR), "la touche P de a ne libère pas la tête ni C de b");
				helper.assertValueEqual(ownerA.overlayMessages(UNLOCKED).size(), 0, "jamais « déverrouillé » pour a");
				helper.assertValueEqual(ownerA.overlayMessages(NOTHING).size(), 1, "a : « rien à verrouiller »");
				docking.requestLockKey(station, ownerB.player);
			})
			.thenWaitUntil(notLocked)
			.thenExecute(() -> {
				helper.assertValueEqual(ownerB.overlayMessages(UNLOCKED).size(), 1, "b libère sa tête et C");
				ownerA.remove(helper);
				ownerB.remove(helper);
				head[0].discard();
				onHead.discard();
				station.discard();
			})
			.thenSucceed();
	}
}
