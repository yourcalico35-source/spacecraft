package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;

/**
 * Collisions des groupes amarrés (P8 B5, P8_DESIGN §5.13 « Raccordement au lot A », §15 B5) : coque composée (corps à
 * parties du lot A, une partie par membre), groupe posé par la coque ou les patins d'un membre non-repère, chocs adressés au
 * membre touché (dégâts P4 dans son repère), réveil d'un vaisseau posé sur un membre non-repère quand le groupe décolle,
 * aucune collision entre membres d'un même groupe.
 *
 * <p>Membre-repère = le plus lourd (armure lourde) ; le membre non-repère (armure légère) est celui qui touche. Structure de
 * test : 8×8×8 d'air, sol de barrières en y = −1 (surface en y = 0) ; {@code skyAccess} retire le plafond. Les vaisseaux
 * restent au-dessus de l'emprise de la structure (chunks tickés).
 */
public class DockingCollisionGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	/** Poussée de test (émule un pilote) : force monde par vaisseau ; tient le vaisseau (et son groupe) éveillé. */
	private static final Map<ShipEntity, Vector3d> THRUST = new WeakHashMap<>();

	static {
		ShipForces.register(new ShipForceProvider() {
			@Override
			public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
				Vector3d thrust = THRUST.get(ship);
				if (thrust != null) {
					force.add(thrust);
				}
			}

			@Override
			public boolean keepsAwake(ShipEntity ship) {
				return THRUST.containsKey(ship);
			}
		});
	}

	// --- Groupe posé par un membre non-repère ---------------------------------------------------

	/**
	 * Critère B5 {@code childHullTouchesGround} : groupe vertical, membre lourd (repère) en haut, membre léger dessous, relié
	 * par deux connecteurs. Lâché sous gravité, le groupe se pose par la coque du membre du dessous (aucune pénétration), le
	 * repère reste un étage au-dessus du sol, et le groupe s'endort (appui = celui du corps composé).
	 */
	@GameTest(skyAccess = true, maxTicks = 300)
	public void childHullTouchesGround(GameTestHelper helper) {
		ShipEntity child = DockingTests.spawn(helper, lowerStorage(false), new BlockPos(2, 2, 2));
		ShipEntity frame = DockingTests.spawn(helper, upperStorage(), new BlockPos(2, 4, 2));
		double[] deepest = {0.0};
		Vector3d[] rest = new Vector3d[2];
		helper.onEachTick(() -> deepest[0] = Math.max(deepest[0], -Math.min(0.0, hullMinY(helper, child))));
		helper.startSequence()
			.thenExecuteAfter(3, () -> lockVertical(helper, frame, child))
			.thenWaitUntil(() -> helper.assertTrue(frame.isAsleep() && child.isAsleep() && hullMinY(helper, child) < 0.5,
				"le groupe doit se poser sur le membre du dessous et s'endormir : repère " + frame.getMotionState() + ", y = "
					+ hullMinY(helper, child)))
			.thenExecute(() -> {
				assertComposite(helper, frame, child);
				helper.assertTrue(Math.abs(hullMinY(helper, child)) < 0.05, "le membre du dessous repose sur le sol (y = 0) : " + hullMinY(helper, child));
				helper.assertTrue(Math.abs(hullMinY(helper, frame) - 2.0) < 0.05, "le repère reste au-dessus (y = 2) : " + hullMinY(helper, frame));
				helper.assertTrue(deepest[0] < 0.05, "pénétration du sol par le membre du dessous : " + deepest[0]);
				helper.assertTrue(frame.isSupported(), "appui du groupe porté par la coque du membre");
				rest[0] = new Vector3d(frame.getTransform().position());
				rest[1] = new Vector3d(child.getTransform().position());
			})
			.thenIdle(20)
			.thenExecute(() -> {
				helper.assertTrue(frame.isAsleep() && child.isAsleep(), "toujours endormis");
				helper.assertTrue(frame.getTransform().position().distance(rest[0]) < 1.0e-4
					&& child.getTransform().position().distance(rest[1]) < 1.0e-4, "poses immobiles");
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DockCollision] groupe posé par le membre du dessous : y membre %.4f, y repère "
					+ "%.4f, pénétration max %.4f", hullMinY(helper, child), hullMinY(helper, frame), deepest[0]));
				frame.discard();
				child.discard();
			})
			.thenSucceed();
	}

	/**
	 * Groupe posé sur les patins de son membre non-repère : quatre trains d'atterrissage sous le membre du dessous, aucun
	 * sous le repère. Le groupe se pose sur eux et se gare (patins de toutes les parties, garage de tout le groupe), sans
	 * pénétration ; le repère ne touche jamais le sol.
	 */
	@GameTest(skyAccess = true, maxTicks = 300)
	public void childGearsParkCluster(GameTestHelper helper) {
		ShipEntity child = DockingTests.spawn(helper, lowerStorage(true), new BlockPos(2, 3, 2));
		ShipEntity frame = DockingTests.spawn(helper, upperStorage(), new BlockPos(2, 5, 2));
		double[] deepest = {0.0};
		helper.onEachTick(() -> deepest[0] = Math.max(deepest[0], -Math.min(0.0, hullMinY(helper, child))));
		helper.startSequence()
			.thenExecuteAfter(3, () -> lockVertical(helper, frame, child))
			.thenWaitUntil(() -> helper.assertTrue(frame.isParked(), "le groupe doit se garer sur les patins du membre du dessous : repère "
				+ frame.getMotionState() + ", patins " + frame.getCollisionBody().gearsTouching() + ", y = " + hullMinY(helper, child)))
			.thenExecute(() -> {
				assertComposite(helper, frame, child);
				helper.assertTrue(child.isParked(), "le membre suit l'état du repère : " + child.getMotionState());
				helper.assertTrue(frame.getCollisionBody().gearsTouching(), "patins du membre au sol, vus par le corps du groupe");
				helper.assertTrue(deepest[0] < 0.05, "pénétration du sol par les patins : " + deepest[0]);
				helper.assertTrue(hullMinY(helper, frame) > 2.5, "le repère ne touche pas le sol : y = " + hullMinY(helper, frame));
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DockCollision] groupe garé sur les patins du membre : y patins %.4f, y repère "
					+ "%.4f", hullMinY(helper, child), hullMinY(helper, frame)));
				frame.discard();
				child.discard();
			})
			.thenSucceed();
	}

	// --- Chocs ----------------------------------------------------------------------------------

	/**
	 * Chocs adressés au membre touché : un groupe (repère d'armure lourde à l'arrière, membre d'armure légère à l'avant) lancé
	 * à 20 m/s en orbite percute un vaisseau d'armure légère. Les armures de la face avant du membre et celles du vaisseau
	 * heurté sont endommagées ; le repère, qui n'a rien touché, est intact (un choc rapporté au repère avec le point local du
	 * membre abîmerait ses blocs aux mêmes coordonnées).
	 *
	 * <p>Dégâts de collision v2 (COLLISION_DAMAGE.md §5.4) : le groupe a un propriétaire, car le vaisseau heurté, à l'arrêt, est
	 * « éperonné » et ses dégâts suivent les règles des armes (un éperonneur sans propriétaire ni pilote n'abîme rien chez les
	 * tiers sur un serveur multijoueur, et le serveur de GameTest en est un).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void clusterImpactDamagesTouchedMember(GameTestHelper helper) {
		ShipBlockStorage rear = new ShipBlockStorage();
		fill(rear, 0, 0, 0, 1, 2, 2, ModBlocks.HEAVY_ARMOR_BLOCK);
		rear.setBlockState(new BlockPos(2, 1, 1), DockingTests.connector(Direction.EAST));
		ShipBlockStorage front = new ShipBlockStorage();
		front.setBlockState(new BlockPos(0, 1, 1), DockingTests.connector(Direction.WEST));
		fill(front, 1, 0, 0, 1, 2, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipBlockStorage targetBlocks = new ShipBlockStorage();
		fill(targetBlocks, 0, 0, 0, 1, 2, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity frame = DockingTests.spawn(helper, rear, new BlockPos(0, 4, 2));
		ShipEntity member = DockingTests.spawn(helper, front, new BlockPos(3, 4, 2));
		ShipEntity target = DockingTests.spawn(helper, targetBlocks, new BlockPos(6, 4, 2));
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				lock(helper, frame, new BlockPos(2, 1, 1), member, new BlockPos(0, 1, 1));
				helper.assertTrue(DockingTests.cluster(member).frame() == frame, "repère = le membre lourd");
				frame.setOwner(java.util.UUID.randomUUID(), "dock-rammer");
				frame.setVelocity(new Vector3d(20.0, 0.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(damaged(member, 1, 0, 0, 1, 2, 2) > 0 && damaged(target, 0, 0, 0, 0, 2, 2) > 0,
				"armures endommagées attendues sur le membre avant et le vaisseau heurté : membre " + damaged(member, 1, 0, 0, 1, 2, 2) + ", cible "
					+ damaged(target, 0, 0, 0, 0, 2, 2)))
			.thenExecute(() -> {
				helper.assertValueEqual(damaged(frame, 0, 0, 0, 1, 2, 2) + damaged(frame, 2, 1, 1, 2, 1, 1), 0,
					"blocs abîmés sur le repère (aucun contact)");
				helper.assertTrue(DockingTests.cluster(member) != null, "groupe toujours formé");
				SpaceCraft.LOGGER.info("[DockCollision] choc d'un groupe à 20 m/s : {} armure(s) touchée(s) sur le membre avant, {} sur la cible, 0 sur "
					+ "le repère", damaged(member, 1, 0, 0, 1, 2, 2), damaged(target, 0, 0, 0, 0, 2, 2));
				frame.discard();
				member.discard();
				target.discard();
			})
			.thenSucceed();
	}

	// --- Réveil ---------------------------------------------------------------------------------

	/**
	 * Réveil d'un vaisseau posé sur un membre non-repère quand le groupe décolle : groupe horizontal posé au sol (repère lourd
	 * à gauche, membre léger à droite), petit vaisseau endormi sur le membre, à plus d'un bloc du repère. Une poussée verticale
	 * soulève le groupe : le petit vaisseau se réveille aussitôt et monte avec lui, sans pénétrer la coque du membre. Zone large (le
	 * groupe fait 7 blocs de long), groupe posé sur un sol de pierre (y = 0) : il ne touche ni les murs ni le sol de barrières.
	 */
	@GameTest(structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 300)
	public void restingShipWokenWhenClusterLifts(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 15, 0, 15)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		ShipBlockStorage left = new ShipBlockStorage();
		fill(left, 0, 0, 0, 1, 0, 2, ModBlocks.HEAVY_ARMOR_BLOCK);
		left.setBlockState(new BlockPos(2, 0, 1), DockingTests.connector(Direction.EAST));
		ShipBlockStorage right = new ShipBlockStorage();
		right.setBlockState(new BlockPos(0, 0, 1), DockingTests.connector(Direction.WEST));
		fill(right, 1, 0, 0, 3, 0, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipBlockStorage cargo = new ShipBlockStorage();
		cargo.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity frame = DockingTests.spawn(helper, left, new BlockPos(1, 1, 2));
		ShipEntity member = DockingTests.spawn(helper, right, new BlockPos(4, 1, 2));
		ShipEntity resting = DockingTests.spawn(helper, cargo, new BlockPos(6, 2, 3));
		double[] deepest = {0.0};
		boolean[] lifting = {false};
		helper.onEachTick(() -> {
			if (lifting[0]) {
				deepest[0] = Math.max(deepest[0], Math.max(ShipShipCollisionGameTests.overlapDepth(resting, member),
					ShipShipCollisionGameTests.overlapDepth(member, resting)));
			}
		});
		helper.startSequence()
			.thenExecuteAfter(3, () -> lock(helper, frame, new BlockPos(2, 0, 1), member, new BlockPos(0, 0, 1)))
			.thenWaitUntil(() -> helper.assertTrue(frame.isAsleep() && resting.isAsleep() && Math.abs(hullMinY(helper, resting) - 2.0) < 0.05,
				"groupe et petit vaisseau endormis, le petit sur le membre : repère " + frame.getMotionState() + ", petit "
					+ resting.getMotionState() + ", y = " + hullMinY(helper, resting)))
			.thenExecute(() -> {
				assertComposite(helper, frame, member);
				helper.assertTrue(!resting.getWorldBounds().intersects(frame.getWorldBounds().inflate(1.0)),
					"le petit vaisseau doit être hors de la boîte du repère élargie d'un bloc");
				double mass = DockingTests.cluster(frame).totalMass();
				THRUST.put(frame, new Vector3d(0.0, mass * (9.81 + 10.0), 0.0));
				lifting[0] = true;
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(!resting.isAsleep(), "le vaisseau posé sur le membre doit se réveiller quand le "
				+ "groupe décolle : " + resting.getMotionState()))
			.thenWaitUntil(() -> helper.assertTrue(hullMinY(helper, frame) > 2.0, "le groupe doit décoller : y = " + hullMinY(helper, frame)))
			.thenExecute(() -> {
				THRUST.remove(frame);
				lifting[0] = false;
				helper.assertTrue(hullMinY(helper, resting) > 2.5, "le petit vaisseau monte avec le membre : y = " + hullMinY(helper, resting));
				helper.assertTrue(deepest[0] < 0.05, "pénétration du petit vaisseau dans le membre : " + deepest[0]);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DockCollision] décollage : petit vaisseau à y %.3f (groupe %.3f), pénétration max %.4f",
					hullMinY(helper, resting), hullMinY(helper, frame), deepest[0]));
				frame.discard();
				member.discard();
				resting.discard();
			})
			.thenSucceed();
	}

	// --- Aucune collision interne ---------------------------------------------------------------

	/**
	 * Aucune collision entre membres d'un même groupe : deux vaisseaux verrouillés par des connecteurs face à face (faces
	 * confondues : leurs coques se touchent partout sur cette face) volent en tournant en orbite. Aucun contact entre vaisseaux
	 * n'est relevé, le groupe est simulé seul (aucun îlot de plusieurs corps, aucun contact de paire, à l'étape de test) et la
	 * transformation relative reste celle du lien.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void clusterMembersNeverCollide(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 4, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		LocalTransform[] link = new LocalTransform[1];
		double[] worst = {0.0};
		int[] checked = {0};
		boolean[] shipContact = {false};
		helper.onEachTick(() -> {
			if (link[0] == null) {
				return;
			}
			shipContact[0] |= pair.a().getCollisionBody().hasShipContact() || pair.b().getCollisionBody().hasShipContact();
			worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(pair.b(), pair.a()), link[0]));
			checked[0]++;
		});
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				lock(helper, pair.a(), DockingTests.CONNECTOR_A, pair.b(), DockingTests.CONNECTOR_B);
				link[0] = pair.b().dock().linkAt(DockLink.Kind.CONNECTOR, DockingTests.CONNECTOR_B).transform();
				ShipEntity frame = DockingTests.cluster(pair.a()).frame();
				frame.setVelocity(new Vector3d(0.0, 0.5, 0.0));
				frame.setAngularVelocity(new Vector3d(0.3, 0.6, 0.0));
			})
			.thenExecuteAfter(20, () -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.isDynamic(), "groupe dynamique");
				ShipEntity frame = cluster.frame();
				ShipEntity other = frame == pair.a() ? pair.b() : pair.a();
				assertComposite(helper, frame, other);
				// Étape de test : le groupe seul (plus aucun autre vaisseau dans sa boîte), contacts de paire relus juste après.
				ShipPhysicsWorld world = ShipPhysicsWorld.get(helper.getLevel());
				frame.tick();
				other.tick();
				world.stepForTests(frame, other);
				helper.assertValueEqual(world.lastMultiBodyIslands(), 0, "îlots de plusieurs corps (membres du groupe)");
				helper.assertValueEqual(world.lastPairContacts(), 0, "contacts entre les membres du groupe");
				helper.assertTrue(frame.wasSimulatedLastTick(), "groupe simulé à l'étape de test");
			})
			.thenExecute(() -> {
				helper.assertTrue(checked[0] >= 20, "ticks vérifiés : " + checked[0]);
				helper.assertTrue(!shipContact[0], "contact entre vaisseaux relevé à l'intérieur du groupe");
				double tolerance = DockingTests.precision(pair.a());
				helper.assertTrue(worst[0] < tolerance, "transformation relative constante : écart " + worst[0] + " (tolérance " + tolerance + ")");
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	// --- Outils ---------------------------------------------------------------------------------

	/** Membre du dessous : plaque 3 × 1 × 3 d'armure légère, connecteur vers le haut au centre, trains dessous si demandé. */
	private static ShipBlockStorage lowerStorage(boolean gears) {
		ShipBlockStorage storage = new ShipBlockStorage();
		fill(storage, 0, 0, 0, 2, 0, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		storage.setBlockState(new BlockPos(1, 1, 1), DockingTests.connector(Direction.UP));
		if (gears) {
			BlockState gear = ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN);
			for (int[] corner : new int[][] {{0, 0}, {2, 0}, {0, 2}, {2, 2}}) {
				storage.setBlockState(new BlockPos(corner[0], -1, corner[1]), gear);
			}
		}
		return storage;
	}

	/** Membre du dessus (repère : le plus lourd) : connecteur vers le bas, plaque 3 × 1 × 3 d'armure lourde par-dessus. */
	private static ShipBlockStorage upperStorage() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(1, 0, 1), DockingTests.connector(Direction.DOWN));
		fill(storage, 0, 1, 0, 2, 1, 2, ModBlocks.HEAVY_ARMOR_BLOCK);
		return storage;
	}

	/** Verrouille les connecteurs du groupe vertical ({@link #upperStorage} sur {@link #lowerStorage}). */
	private static void lockVertical(GameTestHelper helper, ShipEntity upper, ShipEntity lower) {
		lock(helper, upper, new BlockPos(1, 0, 1), lower, new BlockPos(1, 1, 1));
		helper.assertTrue(DockingTests.cluster(lower).frame() == upper, "repère = le membre lourd du dessus");
	}

	private static void lock(GameTestHelper helper, ShipEntity a, BlockPos posA, ShipEntity b, BlockPos posB) {
		helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, posA, b, posB), DockingService.LockResult.LOCKED, "verrouillage");
		ShipCluster cluster = DockingTests.cluster(a);
		helper.assertTrue(cluster != null && cluster.contains(b) && cluster.isDynamic(), "groupe dynamique formé : " + cluster);
	}

	/** Corps composé du repère : sa coque (partie 0, identité) puis celle du membre. */
	private static void assertComposite(GameTestHelper helper, ShipEntity frame, ShipEntity member) {
		List<CollisionBody.Part> parts = frame.getCollisionBody().parts();
		helper.assertValueEqual(parts.size(), 2, "parties du corps du groupe");
		helper.assertTrue(parts.get(0).owner() == frame && parts.get(0).isIdentity(), "partie 0 = repère à l'identité");
		helper.assertTrue(parts.get(1).owner() == member && parts.get(1).hull() == member.getCollisionBody().shipHull(),
			"partie 1 = coque du membre");
	}

	private static void fill(ShipBlockStorage storage, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			storage.setBlockState(pos, block.defaultBlockState());
		}
	}

	/** Blocs endommagés (entrée de construction, palier incomplet) ou détruits dans la boîte locale donnée. */
	private static int damaged(ShipEntity ship, int x0, int y0, int z0, int x1, int y1, int z1) {
		int count = 0;
		for (BlockPos local : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			BlockState state = ship.getBlockState(local);
			if (state.isAir() || ship.getConstructionState(local) != null || BuildStage.of(state) != BuildStage.COMPLETE) {
				count++;
			}
		}
		return count;
	}

	/** Plus bas point monde de la coque propre du vaisseau, relatif au test. */
	private static double hullMinY(GameTestHelper helper, ShipEntity ship) {
		HullSamples hull = ship.getCollisionBody().hull();
		ShipTransform pose = ship.getTransform();
		double originY = helper.absolutePos(BlockPos.ZERO).getY();
		Vector3d p = new Vector3d();
		double best = Double.MAX_VALUE;
		for (int i = 0; i < hull.size(); i++) {
			pose.localToWorld(hull.x(i), hull.y(i), hull.z(i), p);
			best = Math.min(best, p.y - originY);
		}
		return best;
	}
}
