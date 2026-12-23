package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Connecteurs d'une même construction (2026-12-02) : deux connecteurs de grilles reliées de proche en proche par des
 * articulations (groupe mécanique, monde compris) ne passent jamais à « prêt », donc ni le clic, ni la touche P, ni le
 * verrouillage automatique ne les verrouillent (cas d'origine : connecteur sur la tête d'un piston, face au vaisseau qui
 * porte le piston). Pendant l'observation, le test recalcule toutes les autres conditions de « prêt » et les trouve réunies :
 * seule la règle de la même construction empêche la paire d'être prête. Contrôles : la même géométrie face à un autre
 * vaisseau, libre puis amarré par connecteur au vaisseau de la base (un connecteur n'unit pas de groupe mécanique), est
 * prête, et son verrouillage, qui ferme une boucle par ce tiers, met l'articulation en conflit ; l'articulation rompue (base
 * cassée), la paire redevient prête. Gravité des vaisseaux coupée (la tête libérée reste où elle est).
 *
 * <p>Géométrie, repère du vaisseau de la base ({@link JointTests#shipWithBase}, base en (1, 1, 1) tournée vers le haut) :
 * tête en (1, 2, 1) ; connecteur de la tête en (1, 3, 1), port à l'est ; en face, connecteur en (2, 3, 1), port à l'ouest
 * (faces confondues).
 */
public class DockingMechanicalGroupGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Origine (relative) du vaisseau de la base. */
	private static final BlockPos ORIGIN = new BlockPos(1, 2, 2);
	/** Connecteur posé sur la tête (repère de la tête : bloc de tête en (0, 0, 0)), port à l'est. */
	private static final BlockPos HEAD_CONNECTOR = new BlockPos(0, 1, 0);
	/** Connecteur du vaisseau de la base face à celui de la tête, port à l'ouest, porté par une colonne en x = 3. */
	private static final BlockPos SHIP_CONNECTOR = new BlockPos(2, 3, 1);
	/** Port d'amarrage du vaisseau de la base (contrôle positif), au bord est du pont, port à l'est. */
	private static final BlockPos DOCK_PORT = new BlockPos(3, 0, 1);
	/** Vaisseau B du contrôle positif : origine dans le repère du vaisseau de la base, son port d'amarrage et son connecteur. */
	private static final BlockPos OTHER_OFFSET = new BlockPos(4, 0, 1);
	private static final BlockPos OTHER_DOCK = BlockPos.ZERO;
	private static final BlockPos OTHER_CONNECTOR = new BlockPos(-2, 3, 0);
	/** Ticks d'observation : jamais prêts, demandes des joueurs à chaque tick. */
	private static final int WATCH_TICKS = 20;
	/** Sortie du piston avant d'amarrer B (paire tête ↔ B décalée d'autant, dans le même groupe). */
	private static final double INNER_OFFSET = 0.2;

	/** Colonne d'armure de (3, 0, 1) à (3, 3, 1) qui porte {@link #SHIP_CONNECTOR} (sans toucher la tête). */
	private static void shipConnectorColumn(ShipBlockStorage storage) {
		TopologyTests.box(storage, new BlockPos(3, 0, 1), new BlockPos(3, 3, 1), TopologyTests.armor());
		storage.setBlockState(SHIP_CONNECTOR, DockingTests.connector(Direction.WEST));
	}

	/**
	 * Vaisseau B : port d'amarrage en (0, 0, 0) (ouest), colonne d'armure jusqu'en (0, 3, 0), bras en (−1, 3, 0) et connecteur
	 * en (−2, 3, 0) (ouest), juste en face de celui de la tête quand B est à {@link #OTHER_OFFSET}.
	 */
	private static ShipBlockStorage otherShip() {
		ShipBlockStorage storage = DockingTests.blocks(OTHER_DOCK, DockingTests.connector(Direction.WEST), OTHER_CONNECTOR,
			DockingTests.connector(Direction.WEST), new BlockPos(-1, 3, 0), DockingTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 3, 0), DockingTests.armor());
		return storage;
	}

	/** Tête apparue et groupe formé avec son articulation. */
	private static boolean formed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		return head != null && JointTests.clusterJoint(head) != null;
	}

	private static ConnectorBlockEntity connector(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		return TopologyTests.hosted(helper, ship, local, ConnectorBlockEntity.class);
	}

	private static ConnectorBlock.LinkState linkState(ShipEntity ship, BlockPos local) {
		return ship.getBlockState(local).getValue(ConnectorBlock.LINK);
	}

	/** Faces des deux connecteurs confondues (la paire serait prête sans la règle de la même construction). */
	private static void assertFacing(GameTestHelper helper, ShipEntity a, BlockPos posA, ShipEntity b, BlockPos posB) {
		double gap = DockingTests.faceCenter(a, posA).distance(DockingTests.faceCenter(b, posB));
		helper.assertTrue(gap < 1.0e-6, "faces des connecteurs confondues : écart " + gap);
	}

	/** Connecteur de vaisseau ni prêt ni verrouillé : état, état visible « libre », aucun lien, HUD sans « connecteur prêt ». */
	private static void assertIdle(GameTestHelper helper, DockingService docking, ShipEntity ship, BlockPos local, String label) {
		helper.assertTrue(!docking.isReady(ship, local), label + " : jamais prêt");
		helper.assertValueEqual(linkState(ship, local), ConnectorBlock.LinkState.UNLINKED, label + " : état visible");
		helper.assertTrue(ship.dock().linkAt(DockLink.Kind.CONNECTOR, local) == null, label + " : jamais verrouillé");
		helper.assertTrue((DockingService.hudFlags(ship) & PilotStatusPayload.CONNECTOR_READY) == 0, label + " : HUD sans « connecteur prêt »");
	}

	/** Connecteur de vaisseau prêt, état visible « prêt ». */
	private static void assertReady(GameTestHelper helper, DockingService docking, ShipEntity ship, BlockPos local, String label) {
		helper.assertTrue(docking.isReady(ship, local), label + " : prêt");
		helper.assertValueEqual(linkState(ship, local), ConnectorBlock.LinkState.READY, label + " : état visible");
	}

	/** Connecteur vu par le test : d'un vaisseau (position locale), ou du monde ({@code ship} null, position absolue). */
	private record End(@Nullable ShipEntity ship, BlockPos pos) {
		BlockState state(GameTestHelper helper) {
			return ship != null ? ship.getBlockState(pos) : helper.getLevel().getBlockState(pos);
		}

		boolean functional(GameTestHelper helper) {
			return (ship != null ? connector(helper, ship, pos) : helper.getLevel().getBlockEntity(pos)) instanceof ConnectorBlockEntity connector
				&& connector.isFunctional();
		}

		/** Centre de la face avant, repère monde. */
		Vector3d faceCenter(GameTestHelper helper) {
			Direction facing = SEBlock.facing(state(helper));
			Vector3d center = new Vector3d(pos.getX() + 0.5 + 0.5 * facing.getStepX(), pos.getY() + 0.5 + 0.5 * facing.getStepY(),
				pos.getZ() + 0.5 + 0.5 * facing.getStepZ());
			return ship == null ? center : ship.getTransform().localToWorld(center, center);
		}

		/** Normale sortante de la face avant, repère monde. */
		Vector3d normal(GameTestHelper helper) {
			Direction facing = SEBlock.facing(state(helper));
			Vector3d normal = new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ());
			return ship == null ? normal : ship.getTransform().rotation().transform(normal);
		}

		/** Vitesse du point monde {@code point} de la grille (nulle pour le monde). */
		Vector3d pointVelocity(Vector3dc point) {
			if (ship == null) {
				return new Vector3d();
			}
			Vector3d lever = new Vector3d(point).sub(ship.getTransform().position());
			return new Vector3d(ship.getAngularVelocity()).cross(lever).add(ship.getVelocity());
		}

		Vector3dc angularVelocity() {
			return ship == null ? new Vector3d() : ship.getAngularVelocity();
		}
	}

	/**
	 * Toutes les autres conditions de « prêt » (P8_DESIGN §5.5) réunies, recalculées par le test : deux connecteurs
	 * fonctionnels, proches (boîtes des vaisseaux : 1 bloc entre vaisseaux, 1,5 bloc pour un connecteur du monde), faces à au
	 * plus {@code connectorCaptureDistance}, normales opposées à {@code connectorCaptureAngleDeg} près, vitesse relative du
	 * point de contact sous {@code dockMaxRelativeSpeed} et vitesse angulaire relative sous {@code dockMaxRelativeAngular}.
	 * {@code a} est un connecteur de vaisseau.
	 */
	private static void assertOtherConditionsMet(GameTestHelper helper, End a, End b) {
		helper.assertTrue(a.functional(helper) && b.functional(helper), "connecteurs fonctionnels");
		boolean near = b.ship() != null ? a.ship().getWorldBounds().inflate(1.0).intersects(b.ship().getWorldBounds())
			: a.ship().getWorldBounds().inflate(1.5).contains(b.pos().getX() + 0.5, b.pos().getY() + 0.5, b.pos().getZ() + 0.5);
		helper.assertTrue(near, "connecteurs proches");
		Vector3d centerA = a.faceCenter(helper);
		double distance = centerA.distance(b.faceCenter(helper));
		helper.assertTrue(distance <= ShipSettings.connectorCaptureDistance, "faces à " + distance + " bloc");
		double dot = a.normal(helper).dot(b.normal(helper));
		helper.assertTrue(dot <= -Math.cos(Math.toRadians(ShipSettings.connectorCaptureAngleDeg)), "normales opposées : produit scalaire " + dot);
		double speed = a.pointVelocity(centerA).distance(b.pointVelocity(centerA));
		helper.assertTrue(speed <= ShipSettings.dockMaxRelativeSpeed, "vitesse relative " + speed + " m/s");
		double angular = new Vector3d(a.angularVelocity()).sub(b.angularVelocity()).length();
		helper.assertTrue(angular <= ShipSettings.dockMaxRelativeAngular, "vitesse angulaire relative " + angular + " rad/s");
	}

	// --- Même construction : jamais prêts ------------------------------------------------------------------------

	/** Piston à bord du vaisseau A, connecteur de sa tête face à un connecteur de A : voir {@link #headFacingOwnShip}. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void pistonHeadFacingOwnShipNeverReady(GameTestHelper helper) {
		headFacingOwnShip(helper, ModBlocks.PISTON, "same-piston");
	}

	/** Même scénario avec un rotor. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void rotorHeadFacingOwnShipNeverReady(GameTestHelper helper) {
		headFacingOwnShip(helper, ModBlocks.ROTOR, "same-rotor");
	}

	/** Même scénario avec une charnière. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void hingeHeadFacingOwnShipNeverReady(GameTestHelper helper) {
		headFacingOwnShip(helper, ModBlocks.HINGE, "same-hinge");
	}

	/**
	 * Articulation {@code block} à bord d'un vaisseau A, connecteur posé sur sa tête face à un connecteur de A, alignés
	 * (faces confondues) et immobiles : pendant {@value #WATCH_TICKS} ticks, toutes les autres conditions de « prêt » sont
	 * réunies, mais ils ne sont jamais prêts ni verrouillés des deux côtés, malgré le verrouillage automatique des deux
	 * connecteurs et, à chaque tick, la touche P (A et tête) et un clic sur chaque connecteur. Puis base cassée : l'articulation est rompue, la tête libre reste en place et la paire passe à
	 * « prêt » (même géométrie, deux constructions).
	 */
	private static void headFacingOwnShip(GameTestHelper helper, Block block, String playerName) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, block, Direction.UP, 1, DockingMechanicalGroupGameTests::shipConnectorColumn);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
			})
			.thenExecuteAfter(2, () -> {
				assertFacing(helper, head[0], HEAD_CONNECTOR, ship, SHIP_CONNECTOR);
				// Verrouillage automatique des deux côtés : une paire prête serait verrouillée sans demande.
				connector(helper, head[0], HEAD_CONNECTOR).setAutoLock(true);
				connector(helper, ship, SHIP_CONNECTOR).setAutoLock(true);
				player[0] = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), playerName);
			})
			.thenExecuteFor(WATCH_TICKS, () -> {
				assertOtherConditionsMet(helper, new End(head[0], HEAD_CONNECTOR), new End(ship, SHIP_CONNECTOR));
				assertIdle(helper, docking, head[0], HEAD_CONNECTOR, "connecteur de la tête");
				assertIdle(helper, docking, ship, SHIP_CONNECTOR, "connecteur du vaisseau de la base");
				// Demandes traitées à la phase d'amarrage du tick suivant, contrôlées aux ticks suivants.
				docking.requestLockKey(ship, player[0]);
				docking.requestLockKey(head[0], player[0]);
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, player[0]);
				docking.requestToggle(ship.gridContext(), SHIP_CONNECTOR, player[0]);
			})
			.thenExecuteAfter(1, () -> {
				assertIdle(helper, docking, head[0], HEAD_CONNECTOR, "connecteur de la tête");
				assertIdle(helper, docking, ship, SHIP_CONNECTOR, "connecteur du vaisseau de la base");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && head[0].dock().links().size() == 1,
					"seule l'articulation relie la tête : " + head[0].dock().links());
				connector(helper, head[0], HEAD_CONNECTOR).setAutoLock(false);
				connector(helper, ship, SHIP_CONNECTOR).setAutoLock(false);
				ship.setBlockState(JointTests.SHIP_BASE, Blocks.AIR.defaultBlockState());
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(head[0].dock().links().isEmpty() && head[0].dock().cluster() == null, "articulation rompue");
				assertReady(helper, docking, head[0], HEAD_CONNECTOR, "tête libre");
				assertReady(helper, docking, ship, SHIP_CONNECTOR, "vaisseau de l'ancienne base");
			})
			.thenExecute(() -> {
				ConstructionTests.remove(helper, player[0]);
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Piston posé dans le monde : sa tête fait partie de la construction du monde. Connecteur de la tête face à un connecteur
	 * du monde, faces confondues : pendant {@value #WATCH_TICKS} ticks, toutes les autres conditions de « prêt » sont réunies,
	 * mais ils ne sont jamais prêts ni verrouillés (verrouillage automatique des deux côtés, touche P et clic sur la tête à
	 * chaque tick). Base cassée, la tête libre reste en place et la paire passe
	 * à « prêt ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void worldPistonHeadFacingWorldConnectorNeverReady(GameTestHelper helper) {
		BlockPos basePos = new BlockPos(2, 1, 2);
		JointBaseBlockEntity base = JointTests.worldBase(helper, basePos, ModBlocks.PISTON, Direction.UP, 1);
		// Tête en (2, 2, 2), son connecteur en (2, 3, 2) port à l'est ; en face, connecteur du monde en (3, 3, 2) port à l'ouest.
		BlockPos worldConnector = basePos.offset(1, 2, 0);
		helper.setBlock(worldConnector, DockingTests.connector(Direction.WEST));
		BlockPos worldAbsolute = helper.absolutePos(worldConnector);
		ConnectorBlockEntity worldEntity = helper.getBlockEntity(worldConnector, ConnectorBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		ServerPlayer[] player = new ServerPlayer[1];
		Runnable worldIdle = () -> {
			helper.assertTrue(!docking.isReady(null, worldAbsolute), "connecteur du monde : jamais prêt");
			helper.assertValueEqual(helper.getBlockState(worldConnector).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.UNLINKED,
				"connecteur du monde : état visible");
			helper.assertTrue(worldEntity.worldLink() == null, "connecteur du monde : jamais verrouillé");
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
			})
			.thenExecuteAfter(2, () -> {
				double gap = DockingTests.faceCenter(head[0], HEAD_CONNECTOR).distance(worldAbsolute.getX(), worldAbsolute.getY() + 0.5,
					worldAbsolute.getZ() + 0.5);
				helper.assertTrue(gap < 1.0e-6, "faces des connecteurs confondues : écart " + gap);
				connector(helper, head[0], HEAD_CONNECTOR).setAutoLock(true);
				worldEntity.setAutoLock(true);
				player[0] = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "same-world");
			})
			.thenExecuteFor(WATCH_TICKS, () -> {
				assertOtherConditionsMet(helper, new End(head[0], HEAD_CONNECTOR), new End(null, worldAbsolute));
				assertIdle(helper, docking, head[0], HEAD_CONNECTOR, "connecteur de la tête");
				worldIdle.run();
				docking.requestLockKey(head[0], player[0]);
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, player[0]);
			})
			.thenExecuteAfter(1, () -> {
				assertIdle(helper, docking, head[0], HEAD_CONNECTOR, "connecteur de la tête");
				worldIdle.run();
				helper.assertTrue(base.worldLink() != null && head[0].dock().links().size() == 1, "seule l'articulation relie la tête au monde");
				connector(helper, head[0], HEAD_CONNECTOR).setAutoLock(false);
				worldEntity.setAutoLock(false);
				helper.setBlock(basePos, Blocks.AIR);
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(head[0].dock().links().isEmpty() && head[0].dock().cluster() == null, "articulation rompue");
				assertReady(helper, docking, head[0], HEAD_CONNECTOR, "tête libre");
				helper.assertTrue(docking.isReady(null, worldAbsolute), "connecteur du monde : prêt");
				helper.assertValueEqual(helper.getBlockState(worldConnector).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.READY,
					"connecteur du monde : état visible");
			})
			.thenExecute(() -> {
				ConstructionTests.remove(helper, player[0]);
				head[0].discard();
			})
			.thenSucceed();
	}

	// --- Autre construction : prêts ---------------------------------------------------------------------------

	/**
	 * Contrôle positif : piston à bord du vaisseau A, connecteur de sa tête face à un connecteur d'un autre vaisseau B (même
	 * géométrie). B libre : la paire est prête. B amarré à A par connecteur (port du pont de A, lien qui n'unit pas de groupe
	 * mécanique) : A, la tête et B forment un seul groupe rigide, et la paire tête ↔ B est toujours prête. Comportement figé :
	 * la verrouiller ferme une boucle par ce tiers (A–piston–tête, A–connecteur–B, tête–connecteur–B), l'articulation du
	 * piston passe en conflit (état « conflit » de la base) et reste immobile malgré une vitesse commandée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void pistonHeadFacingDockedShipReady(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 1,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
		ShipEntity other = TopologyTests.spawn(helper, otherShip(), ORIGIN.offset(OTHER_OFFSET));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
			})
			.thenWaitUntil(() -> {
				assertReady(helper, docking, head[0], HEAD_CONNECTOR, "tête face à B libre");
				assertReady(helper, docking, other, OTHER_CONNECTOR, "B libre face à la tête");
				helper.assertTrue(docking.isReady(ship, DOCK_PORT) && docking.isReady(other, OTHER_DOCK), "ports d'amarrage A ↔ B prêts");
			})
			.thenExecute(() -> {
				assertFacing(helper, head[0], HEAD_CONNECTOR, other, OTHER_CONNECTOR);
				helper.assertValueEqual(docking.lockForTests(ship, DOCK_PORT, other, OTHER_DOCK), DockingService.LockResult.LOCKED, "amarrage de B à A");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && cluster.contains(other), "groupe A + tête + B : " + cluster);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(DockingTests.linked(other, OTHER_DOCK, DockLink.Kind.CONNECTOR), "B toujours amarré à A");
				assertReady(helper, docking, head[0], HEAD_CONNECTOR, "tête face à B amarré");
				assertReady(helper, docking, other, OTHER_CONNECTOR, "B amarré face à la tête");
				helper.assertTrue(!DockingTests.linked(other, OTHER_CONNECTOR, DockLink.Kind.CONNECTOR), "prêt, pas verrouillé (sans demande)");
				// Boucle par un tiers : permise, l'articulation passe en conflit.
				helper.assertValueEqual(docking.lockForTests(head[0], HEAD_CONNECTOR, other, OTHER_CONNECTOR), DockingService.LockResult.LOCKED,
					"verrouillage tête ↔ B");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.frame() == ship && cluster.contains(head[0]) && cluster.contains(other),
					"groupe A + tête + B, repère A : " + cluster);
				ClusterJoint joint = JointTests.clusterJoint(head[0]);
				helper.assertTrue(joint != null && joint.conflict(), "articulation du piston en conflit : " + joint);
				base.setVelocity(2.0);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.CONFLICT, "état de la base");
				helper.assertTrue(base.value() == 0.0 && base.rate() == 0.0, "piston commandé mais immobile : θ = " + base.value() + ", vitesse "
					+ base.rate());
				ClusterJoint joint = JointTests.clusterJoint(head[0]);
				helper.assertTrue(joint != null && joint.conflict(), "toujours en conflit : " + joint);
				head[0].discard();
				other.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Paire prête entre deux membres du même groupe (2026-12-02) : même montage, piston sorti de {@value #INNER_OFFSET} bloc
	 * avant d'amarrer B à A ; la paire tête ↔ B, prête, est décalée d'autant. Verrouillée par un clic sur le connecteur de la
	 * tête, elle l'est telle quelle : ni A, ni la tête, ni B ne bougent, et le lien n'est pas axial. Avant, le recalage
	 * déplaçait le groupe entier (les deux côtés avec) et rendait axial un lien sur une pose qui ne l'était pas.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void pairInsideOneGroupLocksWithoutSnap(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 1,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
		ShipEntity other = TopologyTests.spawn(helper, otherShip(), ORIGIN.offset(OTHER_OFFSET));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		ServerPlayer[] player = new ServerPlayer[1];
		LocalTransform[] poses = new LocalTransform[3];
		LocalTransform[] relative = new LocalTransform[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
				helper.assertTrue(base.setTarget(INNER_OFFSET), "piston commandé");
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - INNER_OFFSET) < 1.0e-9 && base.rate() == 0.0, "piston sorti : θ = "
				+ base.value()))
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(ship, DOCK_PORT) && docking.isReady(other, OTHER_DOCK), "ports d'amarrage A ↔ B prêts"))
			.thenExecute(() -> helper.assertValueEqual(docking.lockForTests(ship, DOCK_PORT, other, OTHER_DOCK), DockingService.LockResult.LOCKED,
				"amarrage de B à A"))
			.thenWaitUntil(() -> {
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.contains(head[0]) && cluster.contains(other),
					"groupe libre A + tête + B : " + cluster);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(other, OTHER_CONNECTOR), "paire tête ↔ B prête");
			})
			.thenExecute(() -> {
				double offset = DockingTests.faceCenter(head[0], HEAD_CONNECTOR).distance(DockingTests.faceCenter(other, OTHER_CONNECTOR));
				helper.assertTrue(Math.abs(offset - INNER_OFFSET) < 1.0e-6, "paire décalée de la sortie du piston : " + offset);
				poses[0] = JointTests.worldOf(ship);
				poses[1] = JointTests.worldOf(head[0]);
				poses[2] = JointTests.worldOf(other);
				relative[0] = DockingTests.relative(ship, head[0]);
				relative[1] = DockingTests.relative(ship, other);
				player[0] = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "inner-pair");
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, player[0]);
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR), "tête ↔ B verrouillé par le clic"))
			.thenExecuteAfter(2, () -> {
				DockLink link = head[0].dock().linkAt(DockLink.Kind.CONNECTOR, HEAD_CONNECTOR);
				helper.assertTrue(link != null && !link.axial(), "lien tel quel, non axial : " + link);
				// Groupe libre : il garde la petite dérive laissée par l'amarrage de B (1e-4 bloc par tick au plus) ; un recalage
				// l'aurait déplacé de la sortie du piston, 0,2 bloc.
				ShipEntity[] members = {ship, head[0], other};
				for (int i = 0; i < members.length; i++) {
					double deviation = poses[i].maxDeviation(JointTests.worldOf(members[i]), new Vector3d(-6.0), new Vector3d(6.0));
					helper.assertTrue(deviation < 1.0e-3, "pas de recalage du groupe (membre " + i + ") : écart " + deviation);
				}
				double headDeviation = DockingTests.deviation(relative[0], DockingTests.relative(ship, head[0]));
				double dockedDeviation = DockingTests.deviation(relative[1], DockingTests.relative(ship, other));
				helper.assertTrue(headDeviation < 1.0e-6 && dockedDeviation < 1.0e-6, "A, la tête et B immobiles l'un par rapport à l'autre : écarts "
					+ headDeviation + " / " + dockedDeviation);
				ConstructionTests.remove(helper, player[0]);
				head[0].discard();
				other.discard();
				ship.discard();
			})
			.thenSucceed();
	}
}
