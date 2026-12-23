package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Rattachement d'une tête libre déjà reliée à la grille de sa base (2026-12-02) : refusé ({@link JointHeads.Result#LOOP}).
 * Chemin inverse de {@link DockingMechanicalGroupGameTests} : la tête d'un piston, sortie de {@value #EXTENSION} blocs, est
 * détachée, puis son connecteur se verrouille par le vrai chemin (paire prête, clic sur le connecteur) sur ce qui la relie
 * à la base : le vaisseau de la base, un vaisseau amarré à lui (tiers), ou, les deux côtés étant fixes (base posée dans le
 * monde, vaisseau de la base amarré au monde ou ancré), un connecteur du monde ou une station ancrée. Tête automatique
 * rallumée : ni le tick de la base, ni l'appel direct, ni la demande d'un joueur à l'écran ne la rattachent ; aucune autre
 * tête n'apparaît (la case devant la base est libre et un composant attend au cargo de la base : sans la règle, elle serait
 * créée) ; rien ne bouge ; le joueur lit pourquoi. Lien libéré : la tête se rattache, sans conflit. Aussi : alerte de la base
 * revue sans tête automatique, tête d'autrui alignée en même temps qu'une tête bouclée ({@code LOOP} l'emporte). Contrôles
 * positifs : tête verrouillée sur un autre vaisseau sans lien avec la base, ou sur le monde alors que le vaisseau de la base
 * est libre : rattachée, et l'articulation bouge. Gravité des vaisseaux coupée (la tête libre reste en place).
 *
 * <p>Géométrie, repère du vaisseau de la base ({@link JointTests#shipWithBase}, base en (1, 1, 1) tournée vers le haut) :
 * tête apparue en (1, 2, 1), sortie en (1, 4, 1) ; son connecteur en (1, 5, 1), port à l'est ; en face, connecteur en
 * (2, 5, 1), port à l'ouest (faces confondues). Une base posée dans le monde l'est à la même place.
 */
public class JointHeadLoopGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Origine (relative) du vaisseau de la base. */
	private static final BlockPos ORIGIN = new BlockPos(1, 2, 2);
	/** Extension du piston au détachement : la case de la tête, devant la base, est libre. */
	private static final double EXTENSION = 2.0;
	/** Connecteur posé sur la tête (repère de la tête : bloc de tête en (0, 0, 0)), port à l'est. */
	private static final BlockPos HEAD_CONNECTOR = new BlockPos(0, 1, 0);
	/** En face du connecteur de la tête sortie, repère du vaisseau de la base : connecteur port à l'ouest. */
	private static final BlockPos FACING_HEAD = new BlockPos(2, 5, 1);
	/** Port d'amarrage du vaisseau de la base (au monde, ou au tiers), au bord est du pont, port à l'est. */
	private static final BlockPos DOCK_PORT = new BlockPos(3, 0, 1);
	/** Petit cargo de {@link JointTests#shipWithBase} (réseau de la base). */
	private static final BlockPos SHIP_CARGO = new BlockPos(2, 1, 1);
	/** Base posée dans le monde, à la place de celle du vaisseau (relatif). */
	private static final BlockPos WORLD_BASE = ORIGIN.offset(JointTests.SHIP_BASE);
	/** Connecteur du monde ou de la station ancrée en face de la tête sortie (relatif). */
	private static final BlockPos FIXED_FACING = ORIGIN.offset(FACING_HEAD);
	/** Tête d'autrui libre, alignée deux blocs au-delà de la tête sortie (relatif). */
	private static final BlockPos FOREIGN_HEAD = ORIGIN.offset(1, 6, 1);
	/** Tiers : origine dans le repère du vaisseau de la base (son port face à {@link #DOCK_PORT}), et son connecteur. */
	private static final BlockPos THIRD_OFFSET = new BlockPos(4, 0, 1);
	private static final BlockPos THIRD_CONNECTOR = new BlockPos(-2, 5, 0);
	private static final String LOOPED = "message.spacecraft.joint.head_looped";

	/** Côté de la base : posée dans le monde, à bord d'un vaisseau amarré au monde, ou à bord d'un vaisseau ancré. */
	private enum BaseSide {
		WORLD, DOCKED, ANCHORED
	}

	/** Ce sur quoi le connecteur de la tête se verrouille : un connecteur du monde, ou celui d'une station ancrée. */
	private enum HeadSide {
		WORLD, ANCHORED
	}

	/** Colonne d'armure de (3, 0, 1) à (3, 5, 1) qui porte un connecteur en {@link #FACING_HEAD} (sans toucher la tête). */
	private static void connectorColumn(ShipBlockStorage storage) {
		TopologyTests.box(storage, new BlockPos(3, 0, 1), new BlockPos(3, 5, 1), TopologyTests.armor());
		storage.setBlockState(FACING_HEAD, DockingTests.connector(Direction.WEST));
	}

	/**
	 * Tiers : port d'amarrage en (0, 0, 0) (ouest), colonne d'armure jusqu'en (0, 5, 0), bras en (−1, 5, 0) et connecteur en
	 * {@link #THIRD_CONNECTOR} (ouest), en face de celui de la tête sortie quand il est amarré à {@link #DOCK_PORT}.
	 */
	private static ShipBlockStorage thirdShip() {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), THIRD_CONNECTOR,
			DockingTests.connector(Direction.WEST), new BlockPos(-1, 5, 0), DockingTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 5, 0), DockingTests.armor());
		return storage;
	}

	/** Petit vaisseau : connecteur en (0, 0, 0) port à l'ouest, armure derrière. */
	private static ShipBlockStorage connectorShip() {
		return DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0), DockingTests.armor());
	}

	/** Tête aboutie et groupe formé avec son articulation. */
	private static boolean formed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.head(helper, base);
		return head != null && JointTests.clusterJoint(head) != null;
	}

	/** Piston arrêté à {@link #EXTENSION}. */
	private static void assertExtended(GameTestHelper helper, JointBaseBlockEntity base) {
		helper.assertTrue(Math.abs(base.value() - EXTENSION) < 1.0e-9 && base.rate() == 0.0, "piston sorti : " + base.value());
	}

	/** Tête libre : aucun lien, aucun groupe. */
	private static void assertFree(GameTestHelper helper, ShipEntity head) {
		helper.assertTrue(head.dock().links().isEmpty() && head.dock().cluster() == null, "tête libre : " + head.dock().links());
	}

	/** Articulation reformée, sans conflit. */
	private static void assertJointFree(GameTestHelper helper, ShipEntity head) {
		ClusterJoint joint = JointTests.clusterJoint(head);
		helper.assertTrue(joint != null && !joint.conflict(), "articulation reformée, sans conflit : " + joint);
	}

	/** Joueur sonde en survie avec une plaque d'acier : de quoi payer une tête s'il en était créé une. */
	private static PacketProbe playerWithPlate(GameTestHelper helper, String name) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), name);
		probe.player.getInventory().clearContent();
		ConstructionTests.give(probe.player, ModItems.STEEL_PLATE, 1);
		return probe;
	}

	/**
	 * Tête non rattachée et aucune autre créée : base sans tête ni lien d'articulation (vaisseau de la base ou monde), tête
	 * reliée par son seul connecteur, plaque restante au cargo de la base, plaque du joueur gardée.
	 */
	private static void assertNotReattached(GameTestHelper helper, JointBaseBlockEntity base, @Nullable ShipEntity baseShip, ShipEntity head,
			CargoContainerBlockEntity cargo, PacketProbe probe) {
		helper.assertTrue(!base.hasHead() && JointTests.head(helper, base) == null, "base sans tête");
		helper.assertTrue(baseShip != null ? baseShip.dock().linkAt(DockLink.Kind.JOINT, JointTests.SHIP_BASE) == null : base.worldLink() == null,
			"aucun lien d'articulation côté base");
		helper.assertTrue(head.dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) == null, "aucun lien d'articulation côté tête");
		helper.assertTrue(head.dock().links().size() == 1 && DockingTests.linked(head, HEAD_CONNECTOR, DockLink.Kind.CONNECTOR),
			"tête reliée par son seul connecteur : " + head.dock().links());
		helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune tête payée par le réseau de la base");
		helper.assertValueEqual(probe.player.getInventory().countItem(ModItems.STEEL_PLATE), 1, "aucune tête payée par le joueur");
	}

	/** Pose monde inchangée à 1e-6 près (écart des coins d'une boîte de ±6 blocs). */
	private static void assertUnmoved(GameTestHelper helper, ShipEntity ship, LocalTransform before, String label) {
		double deviation = before.maxDeviation(JointTests.worldOf(ship), new Vector3d(-6.0), new Vector3d(6.0));
		helper.assertTrue(deviation < 1.0e-6, label + " immobile : écart " + deviation);
	}

	/**
	 * Refus vu par tous les chemins, la tête automatique rallumée au préalable (essai du tick de la base déjà fait : état
	 * « tête déjà reliée », en alerte) : appel direct, action {@code attach}, tête automatique, demande du joueur à l'écran
	 * (« tête attachée ») et action « ajouter la tête » (même appel), un message à chaque demande ; rien n'est créé ni payé.
	 */
	private static void assertRefusedEverywhere(GameTestHelper helper, JointBaseBlockEntity base, @Nullable ShipEntity baseShip, ShipEntity head,
			CargoContainerBlockEntity cargo, PacketProbe probe) {
		helper.assertTrue(base.statusDetail().bad(), "alerte au terminal et à l'écran");
		assertNotReattached(helper, base, baseShip, head, cargo, probe);
		helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.LOOP, "rattachement refusé");
		helper.assertTrue(!JointHeads.attachAligned(base, base.gridContext()), "action attach refusée");
		helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.LOOP, "tête automatique : refus, rien de créé");
		base.setStatus(JointBaseBlockEntity.Status.NO_HEAD);
		helper.assertTrue(!base.configure(probe.player, JointBaseBlockEntity.FIELD_ATTACHED, new ConfigValue.Bool(true)), "écran : refusé");
		helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "état après la demande à l'écran");
		helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), probe.player), JointHeads.Result.LOOP, "ajouter la tête : refus");
		helper.assertValueEqual(probe.overlayMessages(LOOPED).size(), 2, "message « déjà reliée » à chaque demande du joueur");
		assertNotReattached(helper, base, baseShip, head, cargo, probe);
	}

	// --- Tête reliée au vaisseau de la base : jamais rattachée ------------------------------------------------

	/**
	 * Piston à bord d'un vaisseau A, tête détachée sortie de {@value #EXTENSION} blocs, son connecteur verrouillé ensuite sur
	 * un connecteur de A (paire prête, la tête n'étant plus dans le groupe mécanique de A) : la tête reste alignée sur l'axe,
	 * mais n'est jamais rattachée (voir la classe) ; A et la tête ne bougent pas. Tête automatique coupée : l'alerte reste
	 * tant que la tête bouclée est là (revue toutes les {@value JointBaseBlockEntity#HEAD_RETRY_TICKS} ticks), puis, le
	 * connecteur déverrouillé par un clic, retombe à « sans tête » sans rien rattacher. Rattachée ensuite à la demande
	 * (extension gardée), articulation sans conflit.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 700)
	public void pistonHeadLockedToOwnShipNotReattached(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 2, JointHeadLoopGameTests::connectorColumn);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, SHIP_CARGO, CargoContainerBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] poses = new LocalTransform[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
				base.setTarget(EXTENSION);
			})
			.thenWaitUntil(() -> assertExtended(helper, base))
			.thenExecute(() -> {
				// Tête automatique coupée le temps de verrouiller : sinon la base rattacherait aussitôt la tête libre.
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				probe[0] = playerWithPlate(helper, "loop-ship");
			})
			.thenWaitUntil(() -> {
				assertFree(helper, head[0]);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(ship, FACING_HEAD), "connecteurs prêts");
			})
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player))
			.thenWaitUntil(() -> {
				helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR), "connecteur de la tête verrouillé sur A");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]), "groupe A + tête par le connecteur");
			})
			.thenExecute(() -> {
				poses[0] = JointTests.worldOf(ship);
				poses[1] = JointTests.worldOf(head[0]);
				base.setAutoHead(true);
			})
			// Essai de la tête automatique au tick de la base (toutes les 100 ticks) : refus motivé, rien de créé.
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "état « tête déjà reliée »"))
			.thenExecute(() -> {
				assertRefusedEverywhere(helper, base, ship, head[0], cargo, probe[0]);
				base.setAutoHead(false);
			})
			// Sans tête automatique, une revue au moins : la tête bouclée est toujours là, l'alerte reste.
			.thenExecuteAfter(JointBaseBlockEntity.HEAD_RETRY_TICKS + 5, () -> {
				helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "alerte gardée, tête toujours bouclée");
				assertNotReattached(helper, base, ship, head[0], cargo, probe[0]);
				assertUnmoved(helper, ship, poses[0], "vaisseau de la base");
				assertUnmoved(helper, head[0], poses[1], "tête");
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player);
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			// Déverrouillée, tête automatique coupée : l'alerte retombe à la revue suivante, rien n'est rattaché.
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.NO_HEAD, "alerte retombée"))
			.thenExecute(() -> {
				helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty(), "rien de rattaché sans tête automatique");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED,
					"rattachée une fois déverrouillée");
			})
			.thenWaitUntil(() -> assertJointFree(helper, head[0]))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - EXTENSION) < 1.0e-6, "extension gardée : " + base.value());
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation : écart " + deviation);
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Par un tiers : piston à bord de A, vaisseau B amarré à A par connecteur, tête détachée sortie de {@value #EXTENSION}
	 * blocs, son connecteur verrouillé ensuite sur B. Le groupe de liens de la tête cite A (par B) : jamais rattachée, rien
	 * de créé, rien ne bouge. Déverrouillée : rattachée, sans conflit.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void pistonHeadLockedToShipDockedToBaseShipNotReattached(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 2,
			storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)));
		ShipEntity third = TopologyTests.spawn(helper, thirdShip(), ORIGIN.offset(THIRD_OFFSET));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, SHIP_CARGO, CargoContainerBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] poses = new LocalTransform[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				helper.assertValueEqual(docking.lockForTests(ship, DOCK_PORT, third, BlockPos.ZERO), DockingService.LockResult.LOCKED, "B amarré à A");
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
				base.setTarget(EXTENSION);
			})
			.thenWaitUntil(() -> assertExtended(helper, base))
			.thenExecute(() -> {
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				probe[0] = playerWithPlate(helper, "loop-third");
			})
			.thenWaitUntil(() -> {
				assertFree(helper, head[0]);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(third, THIRD_CONNECTOR), "connecteurs prêts");
			})
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player))
			.thenWaitUntil(() -> {
				helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR), "connecteur de la tête verrouillé sur B");
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && cluster.contains(third), "groupe A + B + tête");
			})
			.thenExecute(() -> {
				poses[0] = JointTests.worldOf(ship);
				poses[1] = JointTests.worldOf(head[0]);
				poses[2] = JointTests.worldOf(third);
				base.setAutoHead(true);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "état « tête déjà reliée »"))
			.thenExecute(() -> assertRefusedEverywhere(helper, base, ship, head[0], cargo, probe[0]))
			.thenExecuteAfter(5, () -> {
				assertNotReattached(helper, base, ship, head[0], cargo, probe[0]);
				helper.assertTrue(DockingTests.linked(third, BlockPos.ZERO, DockLink.Kind.CONNECTOR), "B toujours amarré à A");
				assertUnmoved(helper, ship, poses[0], "vaisseau de la base");
				assertUnmoved(helper, head[0], poses[1], "tête");
				assertUnmoved(helper, third, poses[2], "B");
				base.setAutoHead(false);
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player);
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			.thenExecute(() -> helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED,
				"rattachée une fois déverrouillée"))
			.thenWaitUntil(() -> assertJointFree(helper, head[0]))
			.thenExecute(() -> {
				probe[0].remove(helper);
				head[0].discard();
				third.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Deux côtés fixes (monde ou station ancrée) : jamais rattachée --------------------------------------------

	/** Base posée dans le monde, tête verrouillée sur un connecteur du monde (le monde est un seul nœud). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void worldPistonHeadLockedToWorldNotReattached(GameTestHelper helper) {
		fixedSides(helper, BaseSide.WORLD, HeadSide.WORLD, false, "loop-world");
	}

	/** Vaisseau de la base amarré au monde, tête verrouillée sur un autre connecteur du monde. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void pistonHeadLockedToWorldWithDockedBaseShipNotReattached(GameTestHelper helper) {
		fixedSides(helper, BaseSide.DOCKED, HeadSide.WORLD, false, "loop-docked");
	}

	/** Vaisseau de la base ancré (station), tête verrouillée sur un connecteur du monde. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void pistonHeadLockedToWorldWithAnchoredBaseShipNotReattached(GameTestHelper helper) {
		fixedSides(helper, BaseSide.ANCHORED, HeadSide.WORLD, false, "loop-anchored");
	}

	/** Base posée dans le monde, tête verrouillée sur une station ancrée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void worldPistonHeadLockedToAnchoredStationNotReattached(GameTestHelper helper) {
		fixedSides(helper, BaseSide.WORLD, HeadSide.ANCHORED, false, "loop-station");
	}

	/** Deux stations ancrées : celle de la base, et celle où la tête est verrouillée. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void anchoredBaseShipHeadLockedToAnchoredStationNotReattached(GameTestHelper helper) {
		fixedSides(helper, BaseSide.ANCHORED, HeadSide.ANCHORED, false, "loop-stations");
	}

	/**
	 * Cas mixte : comme {@link #pistonHeadLockedToWorldWithAnchoredBaseShipNotReattached}, avec en plus une tête d'autrui libre
	 * alignée plus loin sur l'axe. La tête à soi bouclée l'emporte ({@code LOOP}, pas {@code DENIED}) : aucune tête n'est
	 * créée dans la case libre devant la base ; la tête d'autrui n'est ni capturée ni déplacée.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void ownLoopedAndForeignHeadsAlignedStillLoop(GameTestHelper helper) {
		fixedSides(helper, BaseSide.ANCHORED, HeadSide.WORLD, true, "loop-mixed");
	}

	/**
	 * Base fixe ({@code baseSide}), tête sortie de {@value #EXTENSION} blocs, détachée, puis son connecteur verrouillé sur un
	 * point fixe ({@code headSide}) : les deux côtés sont fixes, la tête est donc reliée à la grille de la base par le monde ;
	 * jamais rattachée (voir la classe), rien ne bouge. {@code foreignHead} : une tête d'autrui alignée en plus. Lien libéré :
	 * la tête automatique la rattache, sans conflit.
	 */
	private static void fixedSides(GameTestHelper helper, BaseSide baseSide, HeadSide headSide, boolean foreignHead, String name) {
		ShipEntity ship = baseSide == BaseSide.WORLD ? null : JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 2,
			baseSide == BaseSide.DOCKED ? storage -> storage.setBlockState(DOCK_PORT, DockingTests.connector(Direction.EAST)) : storage -> {
			});
		if (baseSide == BaseSide.ANCHORED) {
			ship.setAnchored(true);
		}
		JointBaseBlockEntity base = ship == null ? JointTests.worldBase(helper, WORLD_BASE, ModBlocks.PISTON, Direction.UP, 2) : JointTests.shipBase(helper, ship);
		CargoContainerBlockEntity cargo = ship == null ? helper.getBlockEntity(WORLD_BASE.west(), CargoContainerBlockEntity.class)
			: TopologyTests.hosted(helper, ship, SHIP_CARGO, CargoContainerBlockEntity.class);
		BlockPos dockWorld = ORIGIN.offset(DOCK_PORT).east();
		if (baseSide == BaseSide.DOCKED) {
			helper.setBlock(dockWorld, DockingTests.connector(Direction.WEST));
		}
		ShipEntity station = null;
		ConnectorBlockEntity worldFacing = null;
		BlockPos facingAbsolute = helper.absolutePos(FIXED_FACING);
		if (headSide == HeadSide.WORLD) {
			helper.setBlock(FIXED_FACING, DockingTests.connector(Direction.WEST));
			worldFacing = helper.getBlockEntity(FIXED_FACING, ConnectorBlockEntity.class);
		} else {
			station = TopologyTests.spawn(helper, connectorShip(), FIXED_FACING);
			station.setAnchored(true);
		}
		ShipEntity fixedStation = station;
		ConnectorBlockEntity fixedWorld = worldFacing;
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		ShipEntity[] foreign = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] poses = new LocalTransform[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				if (baseSide == BaseSide.DOCKED) {
					helper.assertValueEqual(docking.lockForTests(ship, DOCK_PORT, null, helper.absolutePos(dockWorld)), DockingService.LockResult.LOCKED,
						"vaisseau de la base amarré au monde");
				}
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
				base.setTarget(EXTENSION);
			})
			.thenWaitUntil(() -> assertExtended(helper, base))
			.thenExecute(() -> {
				if (ship != null) {
					ShipCluster cluster = ship.dock().cluster();
					helper.assertTrue(cluster != null && !cluster.isDynamic(), "groupe du vaisseau de la base statique");
				}
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				probe[0] = playerWithPlate(helper, name);
			})
			.thenWaitUntil(() -> {
				assertFree(helper, head[0]);
				boolean facingReady = fixedStation != null ? docking.isReady(fixedStation, BlockPos.ZERO) : docking.isReady(null, facingAbsolute);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && facingReady, "connecteurs prêts");
			})
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player))
			.thenWaitUntil(() -> {
				boolean facingLocked = fixedStation != null ? DockingTests.linked(fixedStation, BlockPos.ZERO, DockLink.Kind.CONNECTOR)
					: fixedWorld.worldLink() != null;
				helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR) && facingLocked,
					"connecteur de la tête verrouillé sur le point fixe");
			})
			.thenExecute(() -> {
				poses[0] = JointTests.worldOf(head[0]);
				poses[1] = ship == null ? null : JointTests.worldOf(ship);
				if (foreignHead) {
					// Tête de piston d'autrui, libre, tournée vers le haut, alignée sur l'axe (extension 4).
					foreign[0] = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, ModBlocks.PISTON_HEAD.defaultBlockState()
						.setValue(SEBlock.FACING, Direction.UP)), FOREIGN_HEAD);
					foreign[0].setOwner(UUID.randomUUID(), "loop-stranger");
					poses[2] = JointTests.worldOf(foreign[0]);
				}
				base.setAutoHead(true);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "état « tête déjà reliée »"))
			.thenExecute(() -> assertRefusedEverywhere(helper, base, ship, head[0], cargo, probe[0]))
			.thenExecuteAfter(5, () -> {
				assertNotReattached(helper, base, ship, head[0], cargo, probe[0]);
				assertUnmoved(helper, head[0], poses[0], "tête");
				if (ship != null) {
					assertUnmoved(helper, ship, poses[1], "vaisseau de la base");
				}
				if (baseSide == BaseSide.DOCKED) {
					helper.assertTrue(DockingTests.linked(ship, DOCK_PORT, DockLink.Kind.CONNECTOR), "vaisseau de la base toujours amarré au monde");
				}
				if (foreignHead) {
					helper.assertTrue(!foreign[0].isRemoved() && foreign[0].dock().links().isEmpty(), "tête d'autrui ni capturée ni liée");
					assertUnmoved(helper, foreign[0], poses[2], "tête d'autrui");
					foreign[0].discard();
				}
				base.setAutoHead(false);
				docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player);
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			.thenExecute(() -> helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.ATTACHED,
				"tête automatique : rattachée une fois déverrouillée"))
			.thenWaitUntil(() -> assertJointFree(helper, head[0]))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(base.value() - EXTENSION) < 1.0e-6, "extension gardée : " + base.value());
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune tête payée");
				probe[0].remove(helper);
				head[0].discard();
				if (fixedStation != null) {
					fixedStation.discard();
				}
				if (ship != null) {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Contrôles positifs : rattachée, l'articulation bouge -------------------------------------------------------

	/**
	 * Piston à bord de A, tête détachée (non sortie), son connecteur verrouillé sur un vaisseau B qui n'est relié à rien
	 * d'autre : la demande du joueur (« ajouter la tête ») la rattache, sans message de boucle (le groupe tête + B est recalé
	 * avec elle), articulation sans conflit, groupe A + tête + B ; le piston sort alors d'un bloc en emportant B, toujours
	 * amarré à la tête, sans écart.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void pistonHeadLockedToOtherShipReattached(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, ORIGIN, ModBlocks.PISTON, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		// B : connecteur en (2, 3, 1) dans le repère de A, face à celui de la tête non sortie, en (1, 3, 1).
		ShipEntity other = TopologyTests.spawn(helper, connectorShip(), ORIGIN.offset(2, 3, 1));
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] docked = new LocalTransform[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
			})
			.thenExecuteAfter(2, () -> {
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				probe[0] = playerWithPlate(helper, "loop-other");
			})
			.thenWaitUntil(() -> {
				assertFree(helper, head[0]);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(other, BlockPos.ZERO), "connecteurs prêts");
			})
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player))
			.thenWaitUntil(() -> {
				helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR), "connecteur de la tête verrouillé sur B");
				ShipCluster cluster = head[0].dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(other) && !cluster.contains(ship), "groupe tête + B, sans A");
			})
			.thenExecute(() -> {
				docked[0] = DockingTests.relative(head[0], other);
				helper.assertValueEqual(JointHeads.attachOrAdd(base, base.gridContext(), probe[0].player), JointHeads.Result.ATTACHED,
					"demande du joueur : rattachée avec B");
				helper.assertValueEqual(probe[0].overlayMessages(LOOPED).size(), 0, "aucun message « déjà reliée »");
				helper.assertValueEqual(probe[0].player.getInventory().countItem(ModItems.STEEL_PLATE), 1, "rien de payé");
			})
			.thenWaitUntil(() -> {
				assertJointFree(helper, head[0]);
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && cluster.contains(other), "groupe A + tête + B");
			})
			.thenExecute(() -> base.setVelocity(1.0))
			.thenWaitUntil(() -> helper.assertTrue(base.value() >= 1.0, "le piston sort : " + base.value()))
			.thenExecute(() -> {
				base.setVelocity(0.0);
				assertJointFree(helper, head[0]);
				helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR), "B toujours amarré à la tête");
				double carried = DockingTests.deviation(docked[0], DockingTests.relative(head[0], other));
				helper.assertTrue(carried < 1.0e-6, "B emporté avec la tête : écart " + carried);
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation : écart " + deviation);
				probe[0].remove(helper);
				head[0].discard();
				other.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Un seul côté fixe : piston à bord d'un vaisseau A libre (ni ancré ni relié au monde), tête détachée (non sortie), son
	 * connecteur verrouillé sur un connecteur du monde. Pas de boucle : rattachée (côté de la tête fixe, rien n'est recalé),
	 * articulation sans conflit ; le piston sort d'un bloc, et c'est A qui se déplace, la tête restant en place.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void pistonHeadLockedToWorldWithFreeBaseShipReattached(GameTestHelper helper) {
		// A plus haut d'un bloc : il descend d'un bloc quand le piston sort.
		BlockPos origin = ORIGIN.above();
		ShipEntity ship = JointTests.shipWithBase(helper, origin, ModBlocks.PISTON, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		// Connecteur du monde en (2, 3, 1) du repère de A, face à celui de la tête non sortie, en (1, 3, 1).
		BlockPos worldConnector = origin.offset(2, 3, 1);
		helper.setBlock(worldConnector, DockingTests.connector(Direction.WEST));
		BlockPos worldAbsolute = helper.absolutePos(worldConnector);
		ConnectorBlockEntity worldEntity = helper.getBlockEntity(worldConnector, ConnectorBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		LocalTransform[] headPose = new LocalTransform[1];
		Vector3d[] shipPosition = new Vector3d[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(formed(helper, base), "tête apparue, groupe formé"))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(HEAD_CONNECTOR, DockingTests.connector(Direction.EAST));
			})
			.thenExecuteAfter(2, () -> {
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				probe[0] = playerWithPlate(helper, "loop-free");
			})
			.thenWaitUntil(() -> {
				assertFree(helper, head[0]);
				helper.assertTrue(docking.isReady(head[0], HEAD_CONNECTOR) && docking.isReady(null, worldAbsolute), "connecteurs prêts");
			})
			.thenExecute(() -> docking.requestToggle(head[0].gridContext(), HEAD_CONNECTOR, probe[0].player))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(head[0], HEAD_CONNECTOR, DockLink.Kind.CONNECTOR)
				&& worldEntity.worldLink() != null, "connecteur de la tête verrouillé sur le monde"))
			.thenExecute(() -> {
				helper.assertTrue(ship.dock().links().isEmpty() && !ship.isAnchored(), "vaisseau de la base libre");
				helper.assertValueEqual(JointHeads.attachAlignedResult(base, base.gridContext()), JointHeads.Result.ATTACHED, "rattachée");
			})
			.thenWaitUntil(() -> {
				assertJointFree(helper, head[0]);
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]) && !cluster.isDynamic(), "groupe A + tête, statique (tête au monde)");
			})
			.thenExecute(() -> {
				headPose[0] = JointTests.worldOf(head[0]);
				shipPosition[0] = new Vector3d(ship.getTransform().position());
				base.setVelocity(1.0);
			})
			.thenWaitUntil(() -> helper.assertTrue(base.value() >= 1.0, "le piston sort : " + base.value()))
			.thenExecute(() -> {
				base.setVelocity(0.0);
				assertJointFree(helper, head[0]);
				double value = base.value();
				assertUnmoved(helper, head[0], headPose[0], "tête au monde");
				Vector3d moved = new Vector3d(ship.getTransform().position()).sub(shipPosition[0]);
				helper.assertTrue(moved.distance(0.0, -value, 0.0) < 1.0e-6, "A descendu de θ = " + value + " : déplacement " + moved);
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation : écart " + deviation);
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}
}
