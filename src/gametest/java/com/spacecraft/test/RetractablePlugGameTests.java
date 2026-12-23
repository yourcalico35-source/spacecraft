package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.joint.JointSweep;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Montage « plug rétractable » (2026-12-02), de bout en bout par les vrais chemins : un vaisseau A porte un piston tourné vers
 * le bas, un connecteur sous la tête ; A attend, immobile, au-dessus du connecteur de sa base. On sort le piston (action
 * « Régler la cible » d'un bloc de A, comme un bouton ou la barre d'outils du poste) : les ports se rejoignent, la paire passe
 * à « prêt » (la base n'est pas dans le groupe mécanique de A, {@code DockingService#findReadyPairs}) ; touche P, la tête se
 * verrouille sur la base. La tête, fixée, devient le repère du groupe ({@code ClusterGraph} : ancré, puis tête d'une
 * articulation du monde, puis relié au monde) ou, sur une station ancrée, la station ; l'enfant de l'articulation est A, ni
 * ancré ni relié au monde : pas de conflit ({@code DockingService#withJoints}). Rentrer le piston tire alors A vers la base,
 * la tête et la base ne bougeant pas. Déverrouillé, A et la tête repartent ensemble, libres, sans saut. Gravité des
 * vaisseaux coupée.
 *
 * <p>Géométrie, repère de A ({@link JointTests#shipWithBase} tourné vers le bas : base en (1, 1, 1), trou du pont en
 * (1, 0, 1)) : tête en (1, −θ, 1), son connecteur en (1, −1 − θ, 1), port vers le bas. Connecteur de la base sur l'axe, port
 * vers le haut, sa face {@value #GAP} blocs sous celle de la tête piston rentré. A est libre pendant la sortie : le centre de
 * masse du groupe A + tête est gardé (mouvement interne conservatif, P9 D2), A recule de {@code θ·m_tête/M} et la tête ne
 * descend que de {@code θ·M_A/M}. La cible est donc {@code θ* = GAP·M/M_A}, qui amène exactement les faces au contact (centre
 * de masse de A sur l'axe : batterie et cargo de même masse, aucune rotation). Une fois verrouillé, rentrer de θ* tire A de
 * θ* exactement : son pont finit {@value #GAP} blocs plus bas qu'au départ.
 *
 * <p>Touche P et HUD du poste de A : ils valent pour toute la construction articulée de A (A et la tête, reliés par le
 * piston ; {@code DockingService#processKey}, {@code DockingService#hudFlags}). La touche P de A verrouille puis
 * déverrouille le connecteur de la tête, et le HUD de A affiche « connecteur prêt » puis « verrouillé » (cas 1 et 2) ; la
 * touche P de la tête agit de même (cas 3). Contrôle : un vaisseau simplement amarré à A par connecteur n'est pas de sa
 * construction ({@link #dockedShipOutsideConstruction}).
 *
 * <p>Trains d'atterrissage de A posés sur la base pendant la manœuvre (comportements constatés) : au sol, A garé, pas de
 * conflit (le garage n'est pas un lien), mais rentrer le piston est « Bloquée » par le sol ({@link #groundPlugWithParkedGears}) ;
 * sur la station, trains verrouillés, boucle fermée par l'articulation elle-même : piston immobile, « En conflit (boucle) »
 * ({@link #stationPlugWithLockedGears}). Base posée au sol et tête verrouillée sur une station ancrée : « En conflit », la tête
 * étant tenue entre deux points fixes ({@link #worldPlugLockedToStationInConflict}). Un vrai partenaire absent reste
 * « Retenue » ({@link #absentHeadStillHeld}). Portée de l'action de grille {@code lock_toggle}, plusieurs paires en un appui,
 * droits : {@link ConstructionKeyGameTests}.
 */
public class RetractablePlugGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Origine (relative) du vaisseau A. */
	private static final BlockPos ORIGIN = new BlockPos(2, 4, 2);
	/** Connecteur posé sous la tête (repère de la tête : bloc de tête en (0, 0, 0)), port vers le bas. */
	private static final BlockPos HEAD_CONNECTOR = new BlockPos(0, -1, 0);
	/** Connecteur de la base (relatif), port vers le haut, sur l'axe du piston. */
	private static final BlockPos BASE_CONNECTOR = new BlockPos(3, 0, 3);
	/** Écart des faces des deux connecteurs, piston rentré (blocs). */
	private static final double GAP = 2.0;
	/** Batterie de {@link JointTests#shipWithBase} : bloc de A d'où part l'action de la logique. */
	private static final BlockPos BATTERY = new BlockPos(0, 1, 1);
	/** Station plate (cas 2) : origine (relative), et son connecteur (local) à la place de celui du sol. */
	private static final BlockPos FLAT_STATION_ORIGIN = BASE_CONNECTOR.offset(-1, 0, -1);
	private static final BlockPos FLAT_STATION_CONNECTOR = new BlockPos(1, 0, 1);
	/** Trains d'atterrissage de A (cas 3), sous le pont de part et d'autre de l'axe, patins vers le bas. */
	private static final BlockPos GEAR_WEST = new BlockPos(0, -1, 1);
	private static final BlockPos GEAR_EAST = new BlockPos(2, -1, 1);
	/** Station en U (cas 3) : origine (relative), son connecteur (local) entre les deux colonnes qui portent les trains. */
	private static final BlockPos U_STATION_ORIGIN = BASE_CONNECTOR.offset(-1, 0, 0);
	private static final BlockPos U_STATION_CONNECTOR = new BlockPos(1, 0, 0);
	/** Ticks d'observation d'un piston commandé mais immobile (cas 3). */
	private static final int WATCH_TICKS = 40;
	/** Contrôle de portée : port d'amarrage de A, au bord est du pont, port à l'est. */
	private static final BlockPos DOCK_PORT = new BlockPos(3, 0, 1);
	/** Vaisseau B du contrôle : origine (relative), port d'amarrage (ouest) face à celui de A, connecteur (bas) face au monde. */
	private static final BlockPos DOCKED_ORIGIN = ORIGIN.offset(DOCK_PORT).east();
	private static final BlockPos DOCKED_PORT = BlockPos.ZERO;
	private static final BlockPos DOCKED_CONNECTOR = new BlockPos(1, -1, 0);
	/** Connecteur du monde (relatif) sous celui de B, port vers le haut (faces confondues). */
	private static final BlockPos DOCKED_WORLD = DOCKED_ORIGIN.offset(DOCKED_CONNECTOR).below();
	/** Plug du sol (articulation du monde) : base du piston (relative), connecteur de la tête (repère de la tête), station au-dessus. */
	private static final BlockPos WORLD_PLUG_BASE = new BlockPos(2, 1, 2);
	private static final BlockPos WORLD_PLUG_CONNECTOR = new BlockPos(0, 1, 0);
	private static final BlockPos WORLD_PLUG_STATION = WORLD_PLUG_BASE.above(3);
	private static final String NOTHING = "message.spacecraft.dock.nothing";
	private static final String LOCKED = "message.spacecraft.dock.locked";
	private static final String UNLOCKED = "message.spacecraft.dock.unlocked";

	/**
	 * Connecteur de la base vu par le test : posé au sol ({@code station} null, position absolue, block entity du monde), ou à
	 * bord d'une station ancrée (position locale).
	 */
	private record BaseEnd(@Nullable ShipEntity station, BlockPos pos, @Nullable ConnectorBlockEntity world) {
		boolean ready(DockingService docking) {
			return docking.isReady(station, pos);
		}

		ConnectorBlock.LinkState linkState(GameTestHelper helper) {
			BlockState state = station != null ? station.getBlockState(pos) : helper.getLevel().getBlockState(pos);
			return state.getValue(ConnectorBlock.LINK);
		}

		boolean locked() {
			return station != null ? DockingTests.linked(station, pos, DockLink.Kind.CONNECTOR) : world.worldLink() != null;
		}

		/** Centre de la face avant (port vers le haut), repère monde. */
		Vector3d faceCenter() {
			return station != null ? DockingTests.faceCenter(station, pos) : new Vector3d(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
		}
	}

	// --- Géométrie --------------------------------------------------------------------------------------------

	/** Sol de la base : dalle de pierre 3 × 3 et, au milieu, le connecteur du monde, port vers le haut. */
	private static BaseEnd groundConnector(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(BASE_CONNECTOR.offset(-1, 0, -1), BASE_CONNECTOR.offset(1, 0, 1))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		helper.setBlock(BASE_CONNECTOR, DockingTests.connector(Direction.UP));
		return new BaseEnd(null, helper.absolutePos(BASE_CONNECTOR), helper.getBlockEntity(BASE_CONNECTOR, ConnectorBlockEntity.class));
	}

	/** Station plate ancrée (cas 2) : pont d'armure 3 × 1 × 3, connecteur au milieu (port vers le haut), à la place du sol. */
	private static BaseEnd flatStation(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(FLAT_STATION_CONNECTOR, DockingTests.connector(Direction.UP));
		ShipEntity station = TopologyTests.spawn(helper, storage, FLAT_STATION_ORIGIN);
		station.setAnchored(true);
		return new BaseEnd(station, FLAT_STATION_CONNECTOR, null);
	}

	/** Trains de A (cas 3), de part et d'autre de l'axe : la masse de A reste équilibrée sur l'axe. */
	private static void gears(ShipBlockStorage storage) {
		BlockState gear = ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN);
		storage.setBlockState(GEAR_WEST, gear);
		storage.setBlockState(GEAR_EAST, gear);
	}

	/** Sol du cas 3a : celui du cas 1, plus deux colonnes de pierre dont le sommet affleure les patins de A. */
	private static BaseEnd groundWithPads(GameTestHelper helper) {
		BaseEnd end = groundConnector(helper);
		for (BlockPos gear : new BlockPos[] {GEAR_WEST, GEAR_EAST}) {
			BlockPos top = ORIGIN.offset(gear).below();
			for (int y = 0; y <= top.getY(); y++) {
				helper.setBlock(new BlockPos(top.getX(), y, top.getZ()), Blocks.STONE);
			}
		}
		return end;
	}

	/**
	 * Station en U ancrée (cas 3b) : deux colonnes d'armure dont le sommet affleure les patins de A, reliées en bas par le
	 * connecteur, port vers le haut, sur l'axe du piston.
	 */
	private static BaseEnd uStation(GameTestHelper helper) {
		int height = ORIGIN.offset(GEAR_WEST).below().getY() - U_STATION_ORIGIN.getY();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, height, 0), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(2, 0, 0), new BlockPos(2, height, 0), TopologyTests.armor());
		storage.setBlockState(U_STATION_CONNECTOR, DockingTests.connector(Direction.UP));
		ShipEntity station = TopologyTests.spawn(helper, storage, U_STATION_ORIGIN);
		station.setAnchored(true);
		return new BaseEnd(station, U_STATION_CONNECTOR, null);
	}

	// --- Aides --------------------------------------------------------------------------------------------------

	/** Tête apparue et groupe formé avec son articulation. */
	private static boolean formed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		return head != null && JointTests.clusterJoint(head) != null;
	}

	/** Commande du piston par la logique : action « Régler la cible » (blocs) lancée depuis la batterie de A. */
	private static void target(GameTestHelper helper, ShipEntity ship, JointBaseBlockEntity base, double blocks) {
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BATTERY, BatteryBlockEntity.class);
		ActionService.Result result = ActionService.perform(battery.gridContext(), new Agent.BlockAgent(battery),
			new ActionSlot(new ActionTarget.BlockRef(base.blockId()), "set_target", new ActionArg.Num(blocks)));
		helper.assertValueEqual(result, ActionService.Result.OK, "action « Régler la cible » " + blocks);
	}

	/** Piston arrêté à {@code value}. */
	private static void assertStopped(GameTestHelper helper, JointBaseBlockEntity base, double value) {
		helper.assertTrue(Math.abs(base.value() - value) < 1.0e-9 && base.rate() == 0.0, "piston arrêté à " + value + " : θ = " + base.value()
			+ ", vitesse " + base.rate());
	}

	/** Face du connecteur de la tête à {@code gap} blocs au-dessus de celle de la base, sur l'axe, à 1e-6 près. */
	private static void assertGap(GameTestHelper helper, ShipEntity head, BaseEnd end, double gap, String label) {
		Vector3d offset = DockingTests.faceCenter(head, HEAD_CONNECTOR).sub(end.faceCenter());
		helper.assertTrue(offset.distance(0.0, gap, 0.0) < 1.0e-6, label + " : faces à " + gap + " bloc sur l'axe, écart " + offset);
	}

	/** Pose monde de {@code ship} = {@code before} translatée de {@code offset}, à 1e-6 près (coins d'une boîte de ±6 blocs). */
	private static double assertTranslated(GameTestHelper helper, ShipEntity ship, LocalTransform before, Vector3d offset, String label) {
		LocalTransform expected = new LocalTransform(before.rotation(), new Vector3d(before.translation()).add(offset));
		double deviation = expected.maxDeviation(JointTests.worldOf(ship), new Vector3d(-6.0), new Vector3d(6.0));
		helper.assertTrue(deviation < 1.0e-6, label + " : déplacement attendu " + offset + ", écart " + deviation);
		return deviation;
	}

	private static double assertUnmoved(GameTestHelper helper, ShipEntity ship, LocalTransform before, String label) {
		return assertTranslated(helper, ship, before, new Vector3d(), label + " immobile");
	}

	/** HUD du pilote de {@code ship} : drapeaux {@code present} levés, {@code absent} baissés. */
	private static void assertHud(GameTestHelper helper, ShipEntity ship, int present, int absent, String label) {
		int flags = DockingService.hudFlags(ship);
		helper.assertTrue((flags & present) == present && (flags & absent) == 0, label + " : drapeaux " + Integer.toBinaryString(flags));
	}

	private static boolean headLocked(ShipEntity head) {
		return DockingTests.linked(head, HEAD_CONNECTOR, DockLink.Kind.CONNECTOR);
	}

	/** Ni la tête ni la base ne sont prêtes, état visible « libre » des deux côtés. */
	private static void assertNotReady(GameTestHelper helper, DockingService docking, ShipEntity head, BaseEnd end, String label) {
		helper.assertTrue(!docking.isReady(head, HEAD_CONNECTOR) && !end.ready(docking), label + " : pas prêt");
		helper.assertValueEqual(head.getBlockState(HEAD_CONNECTOR).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.UNLINKED,
			label + " : état visible de la tête");
		helper.assertValueEqual(end.linkState(helper), ConnectorBlock.LinkState.UNLINKED, label + " : état visible de la base");
	}

	/** La tête et la base sont prêtes l'une pour l'autre, état visible « prêt » des deux côtés, rien de verrouillé. */
	private static void assertReady(GameTestHelper helper, DockingService docking, ShipEntity head, BaseEnd end) {
		helper.assertTrue(docking.isReady(head, HEAD_CONNECTOR) && end.ready(docking), "connecteurs prêts");
		helper.assertValueEqual(head.getBlockState(HEAD_CONNECTOR).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.READY,
			"état visible de la tête");
		helper.assertValueEqual(end.linkState(helper), ConnectorBlock.LinkState.READY, "état visible de la base");
		helper.assertTrue(!headLocked(head) && !end.locked(), "prêt, pas verrouillé");
	}

	/** Lien {@code CONNECTOR} des deux côtés, état visible « verrouillé ». */
	private static void assertLocked(GameTestHelper helper, ShipEntity head, BaseEnd end) {
		helper.assertTrue(headLocked(head) && end.locked(), "lien CONNECTOR des deux côtés");
		helper.assertValueEqual(head.getBlockState(HEAD_CONNECTOR).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
			"état visible de la tête");
		helper.assertValueEqual(end.linkState(helper), ConnectorBlock.LinkState.LOCKED, "état visible de la base");
	}

	// --- Cas 1 et 2 : le montage ------------------------------------------------------------------------------

	/** Cas 1 : connecteur de la base posé au sol (bloc du monde). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void groundPlugLocksAndRetracts(GameTestHelper helper) {
		plug(helper, groundConnector(helper), "plug-ground");
	}

	/** Cas 2 : connecteur de la base à bord d'une station ancrée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void stationPlugLocksAndRetracts(GameTestHelper helper) {
		plug(helper, flatStation(helper), "plug-station");
	}

	/**
	 * Le montage (voir la classe) : piston rentré, pas prêt ; sorti de θ*, faces confondues, A reculé de θ*·m_tête/M, prêt
	 * des deux côtés (HUD « connecteur prêt » de la tête et de A) ; touche P du poste de A : verrouillé (HUD « verrouillé » de
	 * A), groupe statique de repère la tête (ou la station), articulation sans conflit, d'enfant A ; rentré à 0, la tête et la
	 * base immobiles à 1e-6 près, A tiré de θ* le long de l'axe, toujours verrouillé ; touche P de A : déverrouillé, A et la
	 * tête libres sans saut, de nouveau prêts (faces toujours confondues).
	 */
	private static void plug(GameTestHelper helper, BaseEnd end, String name) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity station = end.station();
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		double[] extension = new double[1];
		// A, tête, station : au départ, puis verrouillés avant de rentrer, puis rentrés.
		LocalTransform[] start = new LocalTransform[3];
		LocalTransform[] locked = new LocalTransform[3];
		LocalTransform[] retracted = new LocalTransform[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.DOWN));
			})
			.thenExecuteAfter(2, () -> {
				assertGap(helper, head[0], end, GAP, "piston rentré");
				assertNotReady(helper, docking, head[0], end, "piston rentré");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.frame() == ship && cluster.contains(head[0])
					&& (station == null || !cluster.contains(station)), "A et sa tête seuls, libres : " + cluster);
				start[0] = JointTests.worldOf(ship);
				start[1] = JointTests.worldOf(head[0]);
				start[2] = station == null ? null : JointTests.worldOf(station);
				// A libre recule pendant la sortie : la tête ne descend que de θ·M_A/M.
				extension[0] = GAP * (ship.getMass() + head[0].getMass()) / ship.getMass();
				target(helper, ship, base, extension[0]);
			})
			.thenWaitUntil(() -> assertStopped(helper, base, extension[0]))
			.thenWaitUntil(() -> assertReady(helper, docking, head[0], end))
			.thenExecute(() -> {
				assertGap(helper, head[0], end, 0.0, "piston sorti");
				double recoil = extension[0] * head[0].getMass() / (ship.getMass() + head[0].getMass());
				double shipDeviation = assertTranslated(helper, ship, start[0], new Vector3d(0.0, recoil, 0.0), "A reculé");
				double headDeviation = assertTranslated(helper, head[0], start[1], new Vector3d(0.0, -GAP, 0.0), "tête descendue");
				if (station != null) {
					assertUnmoved(helper, station, start[2], "station");
				}
				assertHud(helper, head[0], PilotStatusPayload.CONNECTOR_READY, PilotStatusPayload.CONNECTOR_LOCKED, "HUD de la tête");
				// A n'a pas de connecteur : c'est celui de sa tête, de sa construction articulée, qui est prêt.
				assertHud(helper, ship, PilotStatusPayload.CONNECTOR_READY, PilotStatusPayload.CONNECTOR_LOCKED, "HUD de A");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Plug] %s : sortie θ* = %.6f bloc, recul de A %.6f bloc (écarts A %.2e, tête %.2e)",
					name, extension[0], recoil, shipDeviation, headDeviation));
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), name);
				// Touche P du poste de A (ce que transmet ShipServerHandlers#onPilotInput pour le pilote de A).
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(headLocked(head[0]), "verrouillé par la touche P de A"))
			.thenExecute(() -> {
				assertLocked(helper, head[0], end);
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 1, "touche P de A : « verrouillé »");
				helper.assertTrue((DockingService.hudFlags(ship) & PilotStatusPayload.CONNECTOR_LOCKED) != 0, "HUD de A : verrouillé");
				ShipCluster cluster = ship.dock().cluster();
				ShipEntity frame = station != null ? station : head[0];
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.frame() == frame && cluster.contains(head[0])
					&& (station == null || cluster.contains(station)), "groupe statique, repère " + (station != null ? "la station" : "la tête") + " : "
					+ cluster);
				ClusterJoint joint = JointTests.clusterJoint(head[0]);
				helper.assertTrue(joint != null && !joint.conflict() && joint.child() == ship, "articulation sans conflit, d'enfant A : " + joint);
				// Recalage du verrouillage : les faces étaient déjà confondues, rien ne bouge.
				assertTranslated(helper, ship, start[0], new Vector3d(0.0, extension[0] - GAP, 0.0), "A au verrouillage");
				assertTranslated(helper, head[0], start[1], new Vector3d(0.0, -GAP, 0.0), "tête au verrouillage");
				locked[0] = JointTests.worldOf(ship);
				locked[1] = JointTests.worldOf(head[0]);
				locked[2] = station == null ? null : JointTests.worldOf(station);
				target(helper, ship, base, 0.0);
			})
			.thenWaitUntil(() -> assertStopped(helper, base, 0.0))
			.thenExecute(() -> {
				double headDeviation = assertUnmoved(helper, head[0], locked[1], "tête verrouillée");
				if (station != null) {
					assertUnmoved(helper, station, locked[2], "station");
				}
				double shipDeviation = assertTranslated(helper, ship, locked[0], new Vector3d(0.0, -extension[0], 0.0), "A tiré vers la base");
				assertLocked(helper, head[0], end);
				ClusterJoint joint = JointTests.clusterJoint(head[0]);
				helper.assertTrue(joint != null && !joint.conflict(), "toujours sans conflit : " + joint);
				helper.assertTrue(base.status() == JointBaseBlockEntity.Status.IDLE || base.status() == JointBaseBlockEntity.Status.AT_LIMIT,
					"état de la base : " + base.status());
				assertHud(helper, ship, PilotStatusPayload.CONNECTOR_LOCKED, PilotStatusPayload.CONNECTOR_READY, "HUD de A, rentré");
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation : écart " + deviation);
				// Pont de A : GAP blocs sous sa place de départ (il avait reculé de θ* − GAP).
				assertTranslated(helper, ship, start[0], new Vector3d(0.0, -GAP, 0.0), "A rentré");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Plug] %s : rentré de %.6f bloc, A tiré de %.6f bloc (écart %.2e), tête %.2e",
					name, extension[0], extension[0], shipDeviation, headDeviation));
				retracted[0] = JointTests.worldOf(ship);
				retracted[1] = JointTests.worldOf(head[0]);
				// Rien de prêt : la touche P de A déverrouille ce que sa construction a de verrouillé.
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!headLocked(head[0]) && !end.locked(), "déverrouillé par la touche P de A"))
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(UNLOCKED).size(), 1, "touche P de A : « déverrouillé »");
				helper.assertValueEqual(probe[0].overlayMessages(NOTHING).size(), 0, "jamais « rien à verrouiller »");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.frame() == ship && cluster.contains(head[0])
					&& head[0].dock().links().size() == 1 && (station == null || !cluster.contains(station)), "A et sa tête libres : " + cluster);
				assertUnmoved(helper, ship, retracted[0], "A déverrouillé, sans saut");
				assertUnmoved(helper, head[0], retracted[1], "tête déverrouillée, sans saut");
			})
			.thenExecuteAfter(5, () -> {
				assertUnmoved(helper, ship, retracted[0], "A libre, au repos");
				assertUnmoved(helper, head[0], retracted[1], "tête libre, au repos");
				helper.assertTrue(ship.getVelocity().length() < 1.0e-9 && ship.getAngularVelocity().length() < 1.0e-9,
					"A sans vitesse : " + ship.getVelocity());
				if (station != null) {
					assertUnmoved(helper, station, locked[2], "station");
				}
				assertReady(helper, docking, head[0], end);
				assertHud(helper, ship, PilotStatusPayload.CONNECTOR_READY, PilotStatusPayload.CONNECTOR_LOCKED, "HUD de A, déverrouillé : de nouveau prêt");
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
				if (station != null) {
					station.discard();
				}
			})
			.thenSucceed();
	}

	// --- Cas 3 : train d'atterrissage de A posé sur la base ---------------------------------------------------------

	/** Montage du cas 3 : A (trains sous le pont), sa base et le connecteur d'en face ; la tête et la sonde du joueur, une fois là. */
	private static final class GearPlug {
		final BaseEnd end;
		final ShipEntity ship;
		final JointBaseBlockEntity base;
		ShipEntity head;
		PacketProbe probe;
		LocalTransform shipPose;
		LocalTransform headPose;

		GearPlug(GameTestHelper helper, BaseEnd end) {
			this.end = end;
			this.ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1, RetractablePlugGameTests::gears);
			this.base = JointTests.shipBase(helper, ship);
		}

		void recordPoses() {
			shipPose = JointTests.worldOf(ship);
			headPose = JointTests.worldOf(head);
		}

		void discard(GameTestHelper helper) {
			probe.remove(helper);
			head.discard();
			ship.discard();
			if (end.station() != null) {
				end.station().discard();
			}
		}
	}

	/**
	 * Cas 3a, comportement constaté : base au sol, A garé sur ses deux trains (patins sur deux colonnes de pierre). Le garage
	 * n'est pas un lien : A n'est ni ancré ni relié au monde, donc la tête verrouillée devient le repère, A l'enfant, sans
	 * conflit, comme au cas 1. Mais A repose déjà sur le sol de la base : rentrer le piston le plaque contre les colonnes et
	 * l'articulation s'arrête (« Bloquée ») après au plus {@link JointSweep#TOLERANCE} bloc. A reste garé tout du long.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void groundPlugWithParkedGears(GameTestHelper helper) {
		GearPlug plug = new GearPlug(helper, groundWithPads(helper));
		DockingService docking = DockingTests.docking(helper);
		lockedWithGears(helper, plug, () -> helper.assertTrue(plug.ship.isParked(), "A garé sur ses trains"), "plug-gear-ground")
			.thenExecute(() -> {
				ShipCluster cluster = plug.ship.dock().cluster();
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.frame() == plug.head, "groupe statique, repère la tête : " + cluster);
				ClusterJoint joint = JointTests.clusterJoint(plug.head);
				helper.assertTrue(joint != null && !joint.conflict() && joint.child() == plug.ship,
					"A garé, pas relié au monde : articulation sans conflit, d'enfant A : " + joint);
				helper.assertTrue(plug.ship.isParked(), "A toujours garé");
				plug.recordPoses();
				target(helper, plug.ship, plug.base, 0.0);
			})
			.thenWaitUntil(() -> assertPressed(helper, plug, "contre le sol"))
			.thenExecuteAfter(WATCH_TICKS, () -> {
				assertPressed(helper, plug, "toujours contre le sol");
				assertUnmoved(helper, plug.head, plug.headPose, "tête verrouillée");
				helper.assertTrue(headLocked(plug.head) && plug.end.locked() && plug.ship.isParked(), "toujours verrouillé, A toujours garé");
				ClusterJoint joint = JointTests.clusterJoint(plug.head);
				helper.assertTrue(joint != null && !joint.conflict(), "toujours sans conflit : " + joint);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Plug] plug-gear-ground : rentrer le piston, bloqué à θ = %.6f (%s), A tiré de %.6f bloc",
					plug.base.value(), plug.base.status(), GAP - plug.base.value()));
				docking.requestLockKey(plug.head, plug.probe.player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!headLocked(plug.head) && !plug.end.locked(), "déverrouillé"))
			.thenExecute(() -> plug.discard(helper))
			.thenSucceed();
	}

	/**
	 * Cas 3b : base sur une station ancrée, trains de A verrouillés sur la station (liens GEAR, verrouillage automatique). Le
	 * connecteur de la tête verrouillé, l'articulation ferme une boucle (station–A par les trains, A–tête par le piston,
	 * tête–station par le connecteur) : piston commandé mais immobile, A et la tête aussi. L'arbre couvrant part de la station,
	 * voisine de A et de la tête : c'est l'arête de l'articulation elle-même qui est en trop. Elle n'a pas de
	 * {@link ClusterJoint} ({@link ShipCluster#conflictsOutsideTree()}), et la base affiche bien « En conflit (boucle) », en alerte. Puis
	 * touche P de A : toute sa construction est déverrouillée, ses trains et le connecteur de la tête ; A et la tête quittent
	 * le groupe de la station, l'articulation revient, sans conflit, et la paire de connecteurs redevient prête (HUD de A).
	 * Trains toujours au contact de la station : ils ne se reverrouillent pas pendant {@code 3 × parkTicks} ticks, et A et la
	 * tête restent hors du groupe de la station. La cible est remise à {@value #GAP} avant : sinon le piston, libéré,
	 * rentrerait et la tête quitterait la station.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void stationPlugWithLockedGears(GameTestHelper helper) {
		GearPlug plug = new GearPlug(helper, uStation(helper));
		ShipEntity station = plug.end.station();
		DockingService docking = DockingTests.docking(helper);
		LocalTransform[] stationPose = new LocalTransform[1];
		Runnable gearsLocked = () -> {
			helper.assertTrue(DockingTests.linked(plug.ship, GEAR_WEST, DockLink.Kind.GEAR) && DockingTests.linked(plug.ship, GEAR_EAST, DockLink.Kind.GEAR),
				"trains de A verrouillés sur la station");
			ShipCluster cluster = plug.ship.dock().cluster();
			helper.assertTrue(cluster != null && cluster.frame() == station && cluster.contains(plug.head), "groupe station + A + tête : " + cluster);
		};
		lockedWithGears(helper, plug, gearsLocked, "plug-gear-station")
			.thenExecute(() -> {
				ShipCluster cluster = plug.ship.dock().cluster();
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.frame() == station && cluster.size() == 3,
					"groupe statique, repère la station : " + cluster);
				helper.assertTrue(JointTests.clusterJoint(plug.head) == null && cluster.joints().isEmpty(),
					"articulation hors de l'arbre couvrant (elle ferme la boucle) : " + cluster.joints());
				helper.assertTrue(cluster.conflictsOutsideTree().contains(new JointKey(plug.ship.getUUID(), JointTests.SHIP_BASE)), "articulation bouclée hors de l'arbre : " + cluster.conflictsOutsideTree());
				plug.recordPoses();
				stationPose[0] = JointTests.worldOf(station);
				target(helper, plug.ship, plug.base, 0.0);
			})
			.thenExecuteAfter(WATCH_TICKS, () -> {
				helper.assertValueEqual(plug.base.status(), JointBaseBlockEntity.Status.CONFLICT, "état affiché « En conflit (boucle) »");
				helper.assertTrue(plug.base.statusDetail().bad(), "en alerte");
				helper.assertTrue(plug.base.value() == GAP && plug.base.rate() == 0.0, "piston commandé mais immobile : θ = " + plug.base.value());
				assertUnmoved(helper, plug.ship, plug.shipPose, "A");
				assertUnmoved(helper, plug.head, plug.headPose, "tête");
				assertUnmoved(helper, station, stationPose[0], "station");
				assertHud(helper, plug.ship, PilotStatusPayload.CONNECTOR_LOCKED | PilotStatusPayload.GEAR_LOCKED, 0, "HUD de A, tout verrouillé");
				// Cible remise à θ = GAP : libérée, l'articulation ne rentre pas, la tête reste face à la station.
				target(helper, plug.ship, plug.base, GAP);
				// Rien de prêt : la touche P de A déverrouille toute sa construction (ses trains, le connecteur de la tête).
				docking.requestLockKey(plug.ship, plug.probe.player);
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(!DockingTests.linked(plug.ship, GEAR_WEST, DockLink.Kind.GEAR) && !DockingTests.linked(plug.ship, GEAR_EAST, DockLink.Kind.GEAR),
					"trains déverrouillés par la touche P de A");
				helper.assertTrue(!headLocked(plug.head) && !plug.end.locked(), "connecteur de la tête déverrouillé par la touche P de A");
			})
			.thenExecute(() -> {
				helper.assertValueEqual(plug.probe.overlayMessages(UNLOCKED).size(), 1, "touche P de A : « déverrouillé »");
				ShipCluster cluster = plug.ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(plug.head) && !cluster.contains(station), "A et la tête, sans la station : " + cluster);
				ClusterJoint joint = JointTests.clusterJoint(plug.head);
				helper.assertTrue(joint != null && !joint.conflict(), "articulation de retour, sans conflit : " + joint);
				assertUnmoved(helper, station, stationPose[0], "station");
			})
			.thenExecuteFor(3 * ShipSettings.parkTicks + 5, () -> {
				helper.assertTrue(!DockingTests.linked(plug.ship, GEAR_WEST, DockLink.Kind.GEAR) && !DockingTests.linked(plug.ship, GEAR_EAST, DockLink.Kind.GEAR)
					&& !station.dock().hasLinks(), "trains reverrouillés sur la station après la touche P");
				ShipCluster cluster = plug.ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(plug.head) && !cluster.contains(station) && station.dock().cluster() == null,
					"A et la tête hors du groupe de la station : " + cluster);
				assertUnmoved(helper, station, stationPose[0], "station");
			})
			.thenWaitUntil(() -> {
				assertReady(helper, docking, plug.head, plug.end);
				assertHud(helper, plug.ship, PilotStatusPayload.CONNECTOR_READY, PilotStatusPayload.CONNECTOR_LOCKED, "HUD de A : connecteur de la tête prêt");
			})
			.thenExecute(() -> plug.discard(helper))
			.thenSucceed();
	}

	// --- Portée de la touche P, vrai partenaire absent -------------------------------------------------------------

	/**
	 * Contrôle de portée : A (piston et tête, sa construction articulée) et B, en face de son port d'amarrage ; l'autre
	 * connecteur de B est prêt face à un connecteur du monde. Touche P de A : son port est verrouillé avec B, jamais la paire
	 * prête de B. B amarré n'est pas de la construction de A (un connecteur n'unit pas de groupe mécanique) : le HUD de A
	 * n'affiche pas « connecteur prêt » pour lui. B verrouillé au monde, la touche P de A ne déverrouille que le lien de A,
	 * pas celui de B (comportement d'avant inchangé sur un groupe amarré).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void dockedShipOutsideConstruction(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity docked = TopologyTests.spawn(helper, DockingTests.blocks(DOCKED_PORT, DockingTests.connector(Direction.WEST), DOCKED_PORT.east(),
			DockingTests.armor(), DOCKED_CONNECTOR, DockingTests.connector(Direction.DOWN)), DOCKED_ORIGIN);
		helper.setBlock(DOCKED_WORLD, DockingTests.connector(Direction.UP));
		BlockPos world = helper.absolutePos(DOCKED_WORLD);
		ConnectorBlockEntity worldEntity = helper.getBlockEntity(DOCKED_WORLD, ConnectorBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		Runnable dockedPairReady = () -> {
			helper.assertTrue(docking.isReady(docked, DOCKED_CONNECTOR) && docking.isReady(null, world), "B prêt face au monde");
			helper.assertTrue(!DockingTests.linked(docked, DOCKED_CONNECTOR, DockLink.Kind.CONNECTOR) && worldEntity.worldLink() == null,
				"B ↔ monde : pas verrouillé");
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenWaitUntil(() -> {
				helper.assertTrue(docking.isReady(ship, DOCK_PORT) && docking.isReady(docked, DOCKED_PORT), "ports A ↔ B prêts");
				dockedPairReady.run();
			})
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				probe[0] = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "plug-docked");
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(ship, DOCK_PORT, DockLink.Kind.CONNECTOR), "A ↔ B verrouillé par la touche P de A"))
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(probe[0].overlayMessages(LOCKED).size(), 1, "touche P de A : « verrouillé »");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && cluster.contains(docked), "groupe A + tête + B : " + cluster);
				dockedPairReady.run();
				assertHud(helper, ship, PilotStatusPayload.CONNECTOR_LOCKED, PilotStatusPayload.CONNECTOR_READY, "HUD de A : son port verrouillé, rien de prêt");
				helper.assertValueEqual(docking.lockForTests(docked, DOCKED_CONNECTOR, null, world), DockingService.LockResult.LOCKED, "B ↔ monde");
			})
			.thenExecuteAfter(2, () -> {
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.contains(docked), "groupe A + tête + B relié au monde : " + cluster);
				docking.requestLockKey(ship, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(!DockingTests.linked(ship, DOCK_PORT, DockLink.Kind.CONNECTOR), "A ↔ B déverrouillé par la touche P de A"))
			.thenExecute(() -> {
				helper.assertValueEqual(probe[0].overlayMessages(UNLOCKED).size(), 1, "touche P de A : « déverrouillé »");
				helper.assertValueEqual(probe[0].overlayMessages(NOTHING).size(), 0, "jamais « rien à verrouiller »");
				helper.assertTrue(!DockingTests.linked(docked, DOCKED_PORT, DockLink.Kind.CONNECTOR), "lien de A retiré des deux côtés");
				helper.assertTrue(DockingTests.linked(docked, DOCKED_CONNECTOR, DockLink.Kind.CONNECTOR) && worldEntity.worldLink() != null,
					"B toujours verrouillé au monde");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && !cluster.contains(docked), "A et sa tête, sans B : " + cluster);
				// Nettoyage : B déverrouillé du monde (clic sur son connecteur).
				docking.requestToggle(docked.gridContext(), DOCKED_CONNECTOR, probe[0].player);
			})
			.thenWaitUntil(() -> helper.assertTrue(worldEntity.worldLink() == null, "B ↔ monde déverrouillé"))
			.thenExecute(() -> {
				probe[0].remove(helper);
				head[0].discard();
				docked.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Articulation du monde d'une tête qui n'est pas le repère (2026-12-02) : base du piston posée au sol, connecteur de la
	 * tête verrouillé sur une station ancrée. La station, ancrée, est le repère du groupe ; la tête est tenue entre deux points
	 * fixes, la base du monde et la station : son articulation du monde est en conflit, hors de l'arbre
	 * ({@link ShipCluster#conflictsOutsideTree()}). La base affiche « En conflit », en alerte, et non « Retenue » ; piston
	 * commandé mais immobile, la tête et la station aussi.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void worldPlugLockedToStationInConflict(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, WORLD_PLUG_BASE, ModBlocks.PISTON, Direction.UP, 1);
		ShipEntity station = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.DOWN), BlockPos.ZERO.above(),
			DockingTests.armor()), WORLD_PLUG_STATION);
		station.setAnchored(true);
		DockingService docking = DockingTests.docking(helper);
		JointKey key = new JointKey(null, helper.absolutePos(WORLD_PLUG_BASE));
		ShipEntity[] head = new ShipEntity[1];
		LocalTransform[] poses = new LocalTransform[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(WORLD_PLUG_CONNECTOR, DockingTests.connector(Direction.UP));
			})
			.thenExecuteAfter(2, () -> helper.assertValueEqual(docking.lockForTests(head[0], WORLD_PLUG_CONNECTOR, station, BlockPos.ZERO),
				DockingService.LockResult.LOCKED, "connecteur de la tête verrouillé sur la station"))
			.thenWaitUntil(() -> {
				ShipCluster cluster = head[0].dock().cluster();
				helper.assertTrue(cluster != null && !cluster.isDynamic() && cluster.frame() == station && cluster.contains(head[0]),
					"groupe statique tête + station, repère la station : " + cluster);
				helper.assertTrue(cluster.conflictsOutsideTree().contains(key) && JointTests.clusterJoint(head[0]) == null,
					"articulation du monde en conflit hors de l'arbre : " + cluster.conflictsOutsideTree());
			})
			.thenExecute(() -> {
				poses[0] = JointTests.worldOf(head[0]);
				poses[1] = JointTests.worldOf(station);
				helper.assertTrue(base.setTarget(1.0), "piston commandé");
			})
			.thenExecuteAfter(WATCH_TICKS, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.CONFLICT, "état affiché « En conflit »");
				helper.assertTrue(base.statusDetail().bad(), "en alerte");
				helper.assertTrue(base.value() == 0.0 && base.rate() == 0.0, "piston commandé mais immobile : θ = " + base.value());
				assertUnmoved(helper, head[0], poses[0], "tête");
				assertUnmoved(helper, station, poses[1], "station");
				helper.setBlock(WORLD_PLUG_BASE, Blocks.AIR);
				head[0].discard();
				station.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vrai partenaire absent : la tête du piston de A est déchargée avec son chunk, et le registre la dit loin, dans un chunk
	 * non chargé. Le groupe de A est retenu, sans articulation ni boucle ; la base, tickée, affiche « Retenue (partenaire
	 * absent) », sans alerte, et non le conflit du cas 3b.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void absentHeadStillHeld(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.DOWN, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		UUID[] headId = new UUID[1];
		Runnable held = () -> {
			ShipCluster cluster = ship.dock().cluster();
			helper.assertTrue(cluster != null && cluster.isHeld() && cluster.joints().isEmpty() && cluster.conflictsOutsideTree().isEmpty(),
				"A retenu, sans articulation ni boucle : " + cluster);
			helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HELD, "état de la base");
			helper.assertTrue(!base.statusDetail().bad(), "« Retenue (partenaire absent) », sans alerte");
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				headId[0] = head.getUUID();
				CompoundTag saved = TopologyTests.save(helper, head);
				head.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				// Registre : la tête est loin, dans un chunk non chargé.
				ShipEntity far = TopologyTests.read(helper, saved);
				far.setPos(far.getX() + 50_000.0, far.getY(), far.getZ());
				ShipRegistry.get(helper.getLevel().getServer()).update(far);
			})
			.thenWaitUntil(held)
			.thenExecuteAfter(WATCH_TICKS, () -> {
				held.run();
				helper.assertTrue(ship.dock().links().stream().anyMatch(link -> link.kind() == DockLink.Kind.JOINT), "lien gardé pendant l'attente");
				ShipRegistry.get(helper.getLevel().getServer()).remove(headId[0]);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Trains de A posés sur la base, jusqu'au verrouillage de la tête : A tenu par ses trains ({@code held}) avant la sortie,
	 * piston libre (d'enfant la tête) ; sorti de {@value #GAP} blocs (A tenu ne recule pas), faces confondues, A immobile, prêt
	 * des deux côtés ; touche P de la tête : verrouillé.
	 */
	private static GameTestSequence lockedWithGears(GameTestHelper helper, GearPlug plug, Runnable held, String name) {
		DockingService docking = DockingTests.docking(helper);
		return helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, plug.base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				plug.head = JointTests.requireHead(helper, plug.base);
				plug.head.setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.DOWN));
			})
			.thenWaitUntil(held)
			.thenExecute(() -> {
				ClusterJoint joint = JointTests.clusterJoint(plug.head);
				helper.assertTrue(joint != null && !joint.conflict() && joint.child() == plug.head, "piston libre, d'enfant la tête : " + joint);
				assertGap(helper, plug.head, plug.end, GAP, "piston rentré");
				assertNotReady(helper, docking, plug.head, plug.end, "piston rentré");
				plug.recordPoses();
				target(helper, plug.ship, plug.base, GAP);
			})
			.thenWaitUntil(() -> assertStopped(helper, plug.base, GAP))
			.thenWaitUntil(() -> assertReady(helper, docking, plug.head, plug.end))
			.thenExecute(() -> {
				assertGap(helper, plug.head, plug.end, 0.0, "piston sorti");
				assertUnmoved(helper, plug.ship, plug.shipPose, "A tenu par ses trains");
				assertTranslated(helper, plug.head, plug.headPose, new Vector3d(0.0, -GAP, 0.0), "tête descendue");
				plug.probe = PacketProbe.spawn(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), name);
				docking.requestLockKey(plug.head, plug.probe.player);
			})
			.thenWaitUntil(() -> helper.assertTrue(headLocked(plug.head), "verrouillé par la touche P de la tête"))
			.thenExecute(() -> assertLocked(helper, plug.head, plug.end));
	}

	/**
	 * Articulation arrêtée par le contact des patins de A (« Bloquée ») : rentrée d'au plus {@link JointSweep#TOLERANCE} bloc
	 * (pénétration tolérée du balayage) depuis {@value #GAP}, A tiré d'autant le long de l'axe.
	 */
	private static void assertPressed(GameTestHelper helper, GearPlug plug, String label) {
		double pulled = GAP - plug.base.value();
		helper.assertValueEqual(plug.base.status(), JointBaseBlockEntity.Status.BLOCKED, label + " : état de la base");
		helper.assertTrue(plug.base.rate() == 0.0 && pulled >= 0.0 && pulled <= JointSweep.TOLERANCE,
			label + " : rentré de " + pulled + " bloc seulement, vitesse " + plug.base.rate());
		assertTranslated(helper, plug.ship, plug.shipPose, new Vector3d(0.0, -pulled, 0.0), label + " : A tiré d'autant");
	}
}
