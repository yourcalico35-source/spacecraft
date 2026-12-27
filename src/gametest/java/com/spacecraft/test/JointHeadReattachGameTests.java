package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointHeads;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Rattachement d'une tête libre de charnière, comparé à celui d'un rotor (P9_DESIGN §5.3) : à 0,35 bloc et à 5° près. L'axe de
 * rotation d'une charnière est perpendiculaire à sa face avant : une tête pliée est reconnue sur toute la course (±90°) si elle est
 * dans son plan de rotation, et reprise à son angle, sans saut. Une tête mal placée reste libre et la base n'en crée pas une
 * seconde (sa case est prise). Gravité des vaisseaux coupée : une tête libre reste en place.
 */
public class JointHeadReattachGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Bases vers les six faces (relatif) : leurs têtes tournent sans se gêner ni toucher les barrières qui entourent la zone. */
	private static final BlockPos[] SPOTS = {new BlockPos(2, 5, 2), new BlockPos(5, 5, 5), new BlockPos(2, 1, 5), new BlockPos(5, 1, 2),
		new BlockPos(2, 1, 2), new BlockPos(5, 1, 5)};
	private static final Direction[] FACINGS = {Direction.DOWN, Direction.UP, Direction.SOUTH, Direction.NORTH, Direction.WEST, Direction.EAST};
	/** Petit cargo de {@link JointTests#shipWithBase} (réseau de la base). */
	private static final BlockPos SHIP_CARGO = new BlockPos(2, 1, 1);

	/** Tête aboutie et groupe formé avec son articulation, sans conflit. */
	private static void assertFormed(GameTestHelper helper, JointBaseBlockEntity base) {
		ShipEntity head = JointTests.requireHead(helper, base);
		ClusterJoint joint = JointTests.clusterJoint(head);
		helper.assertTrue(joint != null && !joint.conflict(), "groupe formé, sans conflit : " + joint);
	}

	private static void assertFree(GameTestHelper helper, ShipEntity head) {
		helper.assertTrue(head.dock().links().isEmpty() && head.dock().cluster() == null, "tête libre : " + head.dock().links());
	}

	/** Têtes d'articulation présentes dans la zone du test. */
	private static int heads(GameTestHelper helper) {
		int count = 0;
		for (ShipEntity ship : ShipManager.get(helper.getLevel()).intersecting(helper.getBounds())) {
			if (!ship.isRemoved() && ship.getBlockState(BlockPos.ZERO).getBlock() instanceof JointHeadBlock) {
				count++;
			}
		}
		return count;
	}

	/** Pose d'une tête d'un bloc : décalée de {@code offset} (monde) et tournée de {@code degrees} autour de {@code axis}, depuis {@code rest}. */
	private static void place(ShipEntity head, LocalTransform rest, Vector3dc offset, Vector3dc axis, double degrees) {
		Vector3d center = rest.apply(0.5, 0.5, 0.5, new Vector3d()).add(offset);
		Quaterniond turn = new Quaterniond().fromAxisAngleDeg(new Vector3d(axis).normalize(), degrees);
		head.setPose(center, turn.mul(rest.rotation()));
		head.stopMotion();
	}

	private static JointHeads.Result attach(JointBaseBlockEntity base) {
		return JointHeads.attachAlignedResult(base, base.gridContext());
	}

	// --- Rattachement -------------------------------------------------------------------------------------------

	/** Témoin : têtes de rotor vers les six faces, à plusieurs roulis, un peu décalées et penchées : toutes rattachées. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void rotorHeadsReattachOnEveryFace(GameTestHelper helper) {
		reattachOnEveryFace(helper, ModBlocks.ROTOR);
	}

	/** Comme {@link #rotorHeadsReattachOnEveryFace}, pour la charnière. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void hingeHeadsReattachOnEveryFace(GameTestHelper helper) {
		reattachOnEveryFace(helper, ModBlocks.HINGE);
	}

	/**
	 * Six bases posées dans le monde, une par face, roulis 0 à 3 : tête détachée, décalée de 0,22 bloc et penchée de 3° de biais,
	 * puis rattachée, sur l'axe de la base. Rotor : même avant que la base, valeur gardée. Charnière : la part de l'inclinaison
	 * autour de son axe est gardée comme angle, l'autre redressée ; centre exactement au centre de sa case.
	 */
	private static void reattachOnEveryFace(GameTestHelper helper, Block block) {
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (int i = 0; i < SPOTS.length; i++) {
			helper.setBlock(SPOTS[i], block.defaultBlockState().setValue(SEBlock.FACING, FACINGS[i]).setValue(SEBlock.ROLL, i % 4));
			JointBaseBlockEntity base = helper.getBlockEntity(SPOTS[i], JointBaseBlockEntity.class);
			base.setAutoHead(false);
			bases.add(base);
		}
		List<ShipEntity> heads = new ArrayList<>();
		double[] angles = new double[SPOTS.length];
		helper.startSequence()
			.thenWaitUntil(() -> bases.forEach(base -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "grille de la base")))
			.thenExecute(() -> bases.forEach(base -> helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()),
				JointHeads.Result.SPAWNED, "tête " + base.getBlockState())))
			.thenWaitUntil(() -> bases.forEach(base -> assertFormed(helper, base)))
			.thenExecute(() -> bases.forEach(base -> {
				heads.add(JointTests.requireHead(helper, base));
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			}))
			.thenWaitUntil(() -> heads.forEach(head -> assertFree(helper, head)))
			.thenExecute(() -> {
				for (int i = 0; i < bases.size(); i++) {
					ShipEntity head = heads.get(i);
					place(head, JointTests.worldOf(head), new Vector3d(0.15, -0.1, 0.12), new Vector3d(1.0, 2.0, -1.5), 3.0);
					angles[i] = block == ModBlocks.HINGE ? observedAngle(head, bases.get(i), i) : 0.0;
					helper.assertValueEqual(attach(bases.get(i)), JointHeads.Result.ATTACHED, "rattachement vers " + FACINGS[i] + ", roulis " + i % 4);
				}
			})
			.thenWaitUntil(() -> bases.forEach(base -> assertFormed(helper, base)))
			.thenExecute(() -> {
				for (int i = 0; i < bases.size(); i++) {
					JointBaseBlockEntity base = bases.get(i);
					ShipEntity head = heads.get(i);
					String label = FACINGS[i] + ", roulis " + i % 4;
					helper.assertTrue(JointTests.requireHead(helper, base) == head, "la même tête, " + label);
					helper.assertTrue(Math.abs(base.value() - angles[i]) < 1.0e-9, "θ, " + label + " : " + base.value() + ", attendu " + angles[i]);
					JointAxis expected = JointAxis.spawn(base.kind(), base.gridPos(), FACINGS[i], i % 4);
					helper.assertTrue(base.worldLink().axis().axis().distance(expected.axis()) < 1.0e-9, "axe de la base, " + label);
					LocalTransform pose = JointTests.worldOf(head);
					Vector3d front = pose.applyDirection(unit(SEBlock.facing(head.getBlockState(BlockPos.ZERO))), new Vector3d());
					Vector3d wanted = unit(FACINGS[i]).mul(Math.cos(angles[i])).add(new Vector3d(expected.axis()).cross(unit(FACINGS[i])).mul(Math.sin(angles[i])));
					helper.assertTrue(front.distance(wanted) < 1.0e-6, "avant de la tête, " + label + " : " + front + ", attendu " + wanted);
					BlockPos cell = base.gridPos().relative(FACINGS[i]);
					double shift = pose.apply(0.5, 0.5, 0.5, new Vector3d()).distance(cell.getX() + 0.5, cell.getY() + 0.5, cell.getZ() + 0.5);
					helper.assertTrue(shift < 1.0e-6, "tête au centre de sa case, " + label + " : écart " + shift);
					helper.assertTrue(JointTests.worldHeadDeviation(head, base) < 1.0e-6, "tête sur l'articulation, " + label);
				}
				if (block == ModBlocks.HINGE) {
					// L'inclinaison de biais a bien une part autour de l'axe d'au moins une charnière.
					helper.assertTrue(java.util.Arrays.stream(angles).anyMatch(angle -> Math.abs(angle) > Math.toRadians(1.0)), "angles observés non nuls");
				}
				bases.forEach(base -> JointTests.discardHead(helper, base));
			})
			.thenSucceed();
	}

	/** Angle (radians) de l'avant de la tête autour de l'axe de la charnière {@code index}, depuis l'avant de sa base. */
	private static double observedAngle(ShipEntity head, JointBaseBlockEntity base, int index) {
		Vector3dc axis = JointAxis.spawn(base.kind(), base.gridPos(), FACINGS[index], index % 4).axis();
		Vector3d front = JointTests.worldOf(head).applyDirection(unit(SEBlock.facing(head.getBlockState(BlockPos.ZERO))), new Vector3d());
		Vector3d side = new Vector3d(axis).cross(unit(FACINGS[index]));
		return Math.atan2(front.dot(side), front.dot(unit(FACINGS[index])));
	}

	private static Vector3d unit(Direction direction) {
		return new Vector3d(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}

	/**
	 * Six charnières du monde, une par face, roulis 0 à 3 : tête détachée, puis tournée autour de l'axe à un angle de la course
	 * (jusqu'à ±90°), décalée de 0,2 bloc et penchée de 3° hors du plan de rotation : rattachée à cet angle, seuls le décalage et le
	 * penchant sont redressés ; à 93°, ramenée à la butée de 90°. L'articulation la mène ensuite à 0° : elle revient exactement à sa
	 * pose droite, l'angle et son signe étaient donc justes.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void bentHingeHeadsReattachAtTheirAngle(GameTestHelper helper) {
		double[] degrees = {45.0, -45.0, 90.0, -90.0, 93.0, -20.0};
		List<JointBaseBlockEntity> bases = new ArrayList<>();
		for (int i = 0; i < SPOTS.length; i++) {
			JointTests.worldBase(helper, SPOTS[i], ModBlocks.HINGE, FACINGS[i], 0);
			helper.setBlock(SPOTS[i], ModBlocks.HINGE.defaultBlockState().setValue(SEBlock.FACING, FACINGS[i]).setValue(SEBlock.ROLL, i % 4));
			JointBaseBlockEntity base = helper.getBlockEntity(SPOTS[i], JointBaseBlockEntity.class);
			base.setAutoHead(false);
			bases.add(base);
		}
		List<ShipEntity> heads = new ArrayList<>();
		List<LocalTransform> rest = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> bases.forEach(base -> helper.assertTrue(base.gridContext() != null && base.isFunctional(), "grille de la base")))
			.thenExecute(() -> bases.forEach(base -> helper.assertValueEqual(JointHeads.spawnFree(base, base.gridContext()),
				JointHeads.Result.SPAWNED, "tête " + base.getBlockState())))
			.thenWaitUntil(() -> bases.forEach(base -> assertFormed(helper, base)))
			.thenExecute(() -> bases.forEach(base -> {
				heads.add(JointTests.requireHead(helper, base));
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			}))
			.thenWaitUntil(() -> heads.forEach(head -> assertFree(helper, head)))
			.thenExecute(() -> {
				for (int i = 0; i < bases.size(); i++) {
					JointBaseBlockEntity base = bases.get(i);
					ShipEntity head = heads.get(i);
					String label = FACINGS[i] + ", roulis " + i % 4 + ", " + degrees[i] + "°";
					rest.add(JointTests.worldOf(head));
					Vector3dc axis = JointAxis.spawn(base.kind(), base.gridPos(), FACINGS[i], i % 4).axis();
					double kept = Math.min(degrees[i], 90.0);
					place(head, rest.get(i), new Vector3d(), axis, kept);
					LocalTransform wanted = JointTests.worldOf(head);
					if (kept == degrees[i]) {
						// Penchée autour de la perpendiculaire à l'axe et à l'avant de la tête : θ n'en dépend pas.
						Vector3d tilt = wanted.applyDirection(unit(SEBlock.facing(head.getBlockState(BlockPos.ZERO))), new Vector3d()).cross(axis);
						place(head, wanted, new Vector3d(0.1, -0.1, 0.14), tilt, i % 2 == 0 ? 3.0 : -3.0);
					} else {
						place(head, rest.get(i), new Vector3d(), axis, degrees[i]);
					}
					helper.assertValueEqual(attach(base), JointHeads.Result.ATTACHED, "rattachement, " + label);
					helper.assertTrue(Math.abs(base.value() - Math.toRadians(kept)) < 1.0e-6, "θ, " + label + " : " + base.value());
					double moved = wanted.maxDeviation(JointTests.worldOf(head), new Vector3d(-2.0), new Vector3d(3.0));
					helper.assertTrue(moved < 1.0e-6, "pose gardée, " + label + " : écart " + moved);
				}
			})
			.thenWaitUntil(() -> bases.forEach(base -> assertFormed(helper, base)))
			.thenExecute(() -> bases.forEach(base -> base.setTarget(0.0)))
			.thenWaitUntil(() -> bases.forEach(base -> helper.assertTrue(base.value() == 0.0 && base.rate() == 0.0,
				"redressée " + base.gridPos() + " : " + base.value() + ", " + base.status())))
			.thenExecute(() -> {
				for (int i = 0; i < bases.size(); i++) {
					double deviation = rest.get(i).maxDeviation(JointTests.worldOf(heads.get(i)), new Vector3d(-2.0), new Vector3d(3.0));
					helper.assertTrue(deviation < 1.0e-6, "pose droite retrouvée, " + FACINGS[i] + ", " + degrees[i] + "° : écart " + deviation);
				}
				bases.forEach(base -> JointTests.discardHead(helper, base));
			})
			.thenSucceed();
	}

	/**
	 * Charnière à bord d'un vaisseau penché, pliée à 0,5 rad, détachée et laissée libre une demi-seconde, sans autre aide. Le coin de
	 * la tête pliée entre dans la base, qui la repousse et la redresse en partie : elle se rattache à l'angle où elle est alors
	 * (contrôlé sur sa pose), encore bien au-delà de 5°, puis l'articulation la mène à −0,4 rad.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 400)
	public void bentHingeHeadReattachesAboardAndTurns(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.HINGE, Direction.UP, 1);
		ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().fromAxisAngleDeg(new Vector3d(1.0, 0.5, 2.0).normalize(), 25.0));
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				base.setTarget(0.5);
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - 0.5) < 1.0e-9 && base.rate() == 0.0, "pliée : " + base.value()))
			.thenExecute(() -> {
				base.setAutoHead(false);
				base.setVelocity(0.0);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenExecuteAfter(10, () -> {
				assertFree(helper, head[0]);
				// Avant de la tête dans le repère du vaisseau : charnière vers le haut, roulis 0, axe à l'est ; angle = atan2(sud, haut).
				Vector3d front = JointTests.worldOf(ship).inverse().compose(JointTests.worldOf(head[0])).applyDirection(unit(Direction.UP), new Vector3d());
				double observed = Math.atan2(front.z, front.y);
				helper.assertValueEqual(attach(base), JointHeads.Result.ATTACHED, "tête pliée rattachée (vue à " + observed + " rad)");
				helper.assertTrue(Math.abs(base.value() - observed) < 1.0e-6, "θ repris de la pose : " + base.value() + ", vu " + observed);
				helper.assertTrue(observed > 0.2 && observed < 0.6, "laissée libre, elle est restée pliée : " + observed);
			})
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation dès la formation : écart " + deviation);
				base.setTarget(-0.4);
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() + 0.4) < 1.0e-9 && base.rate() == 0.0, "repliée : " + base.value()))
			.thenExecute(() -> {
				assertFormed(helper, base);
				double deviation = JointTests.shipHeadDeviation(head[0], ship, base);
				helper.assertTrue(deviation < 1.0e-6, "tête sur l'articulation : écart " + deviation);
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Une seule tête ---------------------------------------------------------------------------------------

	/** Témoin : tête automatique d'un rotor devant sa tête libre. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 400)
	public void autoHeadTakesBackTheRotorHead(GameTestHelper helper) {
		autoHeadTakesBack(helper, ModBlocks.ROTOR);
	}

	/** Comme {@link #autoHeadTakesBackTheRotorHead}, pour la charnière. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 400)
	public void autoHeadTakesBackTheHingeHead(GameTestHelper helper) {
		autoHeadTakesBack(helper, ModBlocks.HINGE);
	}

	/**
	 * Base alimentée, une plaque restante à son cargo, tête libre décalée de 0,3 bloc : la tête automatique (vrai tick de la base)
	 * la reprend, n'en crée pas une seconde et ne prend aucune plaque.
	 */
	private static void autoHeadTakesBack(GameTestHelper helper, Block block) {
		BlockPos pos = new BlockPos(3, 2, 3);
		JointBaseBlockEntity base = JointTests.worldBase(helper, pos, block, Direction.UP, 2);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(pos.west(), CargoContainerBlockEntity.class);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			.thenExecute(() -> {
				place(head[0], JointTests.worldOf(head[0]), new Vector3d(0.2, 0.1, -0.2), new Vector3d(1.0, 0.0, 0.0), 2.0);
				base.setAutoHead(true);
			})
			.thenWaitUntil(() -> {
				helper.assertValueEqual(heads(helper), 1, "une seule tête");
				assertFormed(helper, base);
			})
			.thenExecute(() -> {
				helper.assertTrue(JointTests.requireHead(helper, base) == head[0], "la même tête, reprise");
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune plaque prise");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Charnière alimentée, tête automatique active, une plaque restante, tête détachée à 0,8 rad : la base la reprend pliée, au même
	 * angle, et n'en crée jamais une seconde.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 400)
	public void autoHeadTakesBackTheBentHingeHead(GameTestHelper helper) {
		BlockPos pos = new BlockPos(3, 2, 3);
		JointBaseBlockEntity base = JointTests.worldBase(helper, pos, ModBlocks.HINGE, Direction.UP, 2);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(pos.west(), CargoContainerBlockEntity.class);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				base.setTarget(0.8);
			})
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - 0.8) < 1.0e-9 && base.rate() == 0.0, "pliée : " + base.value()))
			.thenExecute(() -> {
				base.setVelocity(0.0);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
				helper.assertTrue(!base.hasHead(), "base sans tête");
			})
			.thenWaitUntil(() -> {
				helper.assertValueEqual(heads(helper), 1, "une seule tête");
				assertFormed(helper, base);
			})
			.thenExecute(() -> {
				helper.assertTrue(JointTests.requireHead(helper, base) == head[0], "la même tête, reprise");
				helper.assertTrue(Math.abs(base.value() - 0.8) < 0.1, "au même angle, à ce que la tête libre a bougé près : " + base.value());
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune plaque prise");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/**
	 * Têtes de rotor et de charnière mal placées : trop loin de côté, trop loin devant, penchées de 8° hors du plan de rotation de
	 * la charnière, couchées le long de son axe ; rotor penché de 8° ou plié ; charnière au-delà de sa course. Jamais rattachées, et
	 * la tête automatique ne crée rien à côté d'elles : case prise, plaque gardée, pose inchangée. À 4°, toutes deux se rattachent.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 200)
	public void misplacedHeadIsNeitherAttachedNorDoubled(GameTestHelper helper) {
		BlockPos[] spots = {new BlockPos(2, 2, 1), new BlockPos(2, 2, 5)};
		Block[] blocks = {ModBlocks.ROTOR, ModBlocks.HINGE};
		JointBaseBlockEntity[] bases = new JointBaseBlockEntity[2];
		ShipEntity[] free = new ShipEntity[2];
		for (int i = 0; i < 2; i++) {
			bases[i] = JointTests.worldBase(helper, spots[i], blocks[i], Direction.UP, 2);
		}
		Vector3d none = new Vector3d();
		// Axe de la charnière vers le haut, roulis 0 : est.
		Vector3d east = new Vector3d(1.0, 0.0, 0.0);
		Vector3d south = new Vector3d(0.0, 0.0, 1.0);
		helper.startSequence()
			.thenWaitUntil(() -> {
				assertFormed(helper, bases[0]);
				assertFormed(helper, bases[1]);
			})
			.thenExecute(() -> {
				for (int i = 0; i < 2; i++) {
					free[i] = JointTests.requireHead(helper, bases[i]);
					bases[i].setAutoHead(false);
					helper.assertTrue(JointHeads.detach(bases[i], bases[i].gridContext(), "test"), "tête détachée");
				}
			})
			.thenWaitUntil(() -> {
				assertFree(helper, free[0]);
				assertFree(helper, free[1]);
			})
			.thenExecute(() -> {
				for (int i = 0; i < 2; i++) {
					LocalTransform rest = JointTests.worldOf(free[i]);
					String kind = bases[i].kind().getSerializedName();
					assertLeftAlone(helper, bases[i], free[i], rest, new Vector3d(0.4, 0.0, 0.0), east, 0.0, kind + " de côté");
					assertLeftAlone(helper, bases[i], free[i], rest, new Vector3d(0.0, 0.6, 0.0), east, 0.0, kind + " trop loin devant");
					// Autour du sud : l'avant de la tête sort du plan de rotation de la charnière.
					assertLeftAlone(helper, bases[i], free[i], rest, none, south, 8.0, kind + " penchée de 8° vers l'axe");
					assertLeftAlone(helper, bases[i], free[i], rest, none, south, 90.0, kind + " couchée sur l'axe");
					// Autour de l'est : la charnière est pliée au-delà de sa course (±90°) ; le rotor est penché.
					for (double bent : blocks[i] == ModBlocks.HINGE ? new double[] {97.0, -97.0, 135.0, 180.0} : new double[] {8.0, 45.0, -90.0, 180.0}) {
						assertLeftAlone(helper, bases[i], free[i], rest, none, east, bent, kind + " tournée de " + bent + "°");
					}
					// Couchée : son avant le long de l'axe de rotation de la charnière, sa face arrière au centre de la face avant de la base.
					assertLeftAlone(helper, bases[i], free[i], rest, new Vector3d(0.5, -0.5, 0.0), south, -90.0,
						kind + " couchée le long de l'axe");
					place(free[i], rest, none, east, 4.0);
					LocalTransform leaning = JointTests.worldOf(free[i]);
					helper.assertValueEqual(attach(bases[i]), JointHeads.Result.ATTACHED, kind + " penchée de 4° : rattachée");
					helper.assertTrue(JointTests.requireHead(helper, bases[i]) == free[i], kind + " : la même tête");
					// Rotor : redressée devant la base. Charnière : 4° est un angle de travail, gardé sans déplacer la tête.
					LocalTransform kept = blocks[i] == ModBlocks.HINGE ? leaning : rest;
					double value = blocks[i] == ModBlocks.HINGE ? Math.toRadians(4.0) : 0.0;
					double moved = kept.maxDeviation(JointTests.worldOf(free[i]), new Vector3d(-2.0), new Vector3d(3.0));
					helper.assertTrue(moved < 1.0e-6, kind + " : pose attendue, écart " + moved);
					helper.assertTrue(Math.abs(bases[i].value() - value) < 1.0e-6, kind + " : θ = " + bases[i].value() + ", attendu " + value);
				}
			})
			.thenWaitUntil(() -> {
				assertFormed(helper, bases[0]);
				assertFormed(helper, bases[1]);
			})
			.thenExecute(() -> {
				for (int i = 0; i < 2; i++) {
					helper.assertTrue(JointTests.worldHeadDeviation(free[i], bases[i]) < 1.0e-6, "tête sur l'articulation");
					JointTests.discardHead(helper, bases[i]);
				}
			})
			.thenSucceed();
	}

	/**
	 * Tête de charnière pliée à 45° : à autrui, refusée ({@code DENIED}) ; ancrée devant une base du monde, vue comme déjà reliée
	 * ({@code LOOP}) ; jamais doublée. Libre et à soi, elle est reprise à 45° même si les limites réglées sont plus étroites (±10°) :
	 * aucun saut, l'articulation l'y ramène à sa vitesse.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void bentHingeHeadKeepsTheOtherRules(GameTestHelper helper) {
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 2, 3), ModBlocks.HINGE, Direction.UP, 2);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(2, 2, 3), CargoContainerBlockEntity.class);
		base.setPlacer(UUID.randomUUID());
		double bent = Math.toRadians(45.0);
		ShipEntity[] head = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			.thenExecute(() -> {
				place(head[0], JointTests.worldOf(head[0]), new Vector3d(), unit(Direction.EAST), 45.0);
				UUID owner = head[0].owner();
				String ownerName = head[0].ownerName();
				head[0].setOwner(UUID.randomUUID(), "autrui");
				helper.assertValueEqual(attach(base), JointHeads.Result.DENIED, "tête d'autrui");
				helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.OBSTRUCTED, "tête d'autrui : case prise");
				head[0].setOwner(owner, ownerName);
				head[0].setAnchored(true);
				helper.assertTrue(JointHeads.hasLoopedHead(base, base.gridContext()), "tête ancrée : reconnue comme bouclée");
				helper.assertValueEqual(attach(base), JointHeads.Result.LOOP, "tête ancrée");
				helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.LOOP, "tête ancrée : rien à côté");
				head[0].setAnchored(false);
				helper.assertTrue(!base.hasHead() && head[0].dock().links().isEmpty(), "toujours libre");
				helper.assertValueEqual(heads(helper), 1, "aucune autre tête");
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune plaque prise");
				base.setLimits(Math.toRadians(-10.0), Math.toRadians(10.0));
				base.setTarget(0.0);
				helper.assertValueEqual(attach(base), JointHeads.Result.ATTACHED, "limites plus étroites : rattachée");
				helper.assertTrue(Math.abs(base.value() - bent) < 1.0e-6, "à son angle : " + base.value());
			})
			.thenExecuteAfter(1, () -> helper.assertTrue(base.value() > bent - 0.2, "pas de saut vers la limite : " + base.value()))
			.thenWaitUntil(() -> helper.assertTrue(base.value() == 0.0 && base.rate() == 0.0, "redressée : " + base.value() + ", " + base.status()))
			.thenExecute(() -> {
				assertFormed(helper, base);
				helper.assertTrue(JointTests.worldHeadDeviation(head[0], base) < 1.0e-6, "tête sur l'articulation");
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	private static void assertLeftAlone(GameTestHelper helper, JointBaseBlockEntity base, ShipEntity head, LocalTransform rest, Vector3dc offset,
			Vector3dc axis, double degrees, String label) {
		place(head, rest, offset, axis, degrees);
		LocalTransform before = JointTests.worldOf(head);
		int count = heads(helper);
		helper.assertValueEqual(attach(base), JointHeads.Result.FAILED, label + " : pas rattachée");
		helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.OBSTRUCTED, label + " : case prise");
		helper.assertTrue(!base.hasHead() && head.dock().links().isEmpty(), label + " : toujours libre");
		helper.assertValueEqual(heads(helper), count, label + " : aucune autre tête");
		CargoContainerBlockEntity cargo = (CargoContainerBlockEntity) helper.getLevel().getBlockEntity(base.gridPos().west());
		helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, label + " : aucune plaque prise");
		double moved = before.maxDeviation(JointTests.worldOf(head), new Vector3d(-2.0), new Vector3d(3.0));
		helper.assertTrue(moved < 1.0e-9, label + " : tête pas déplacée, écart " + moved);
	}

	/**
	 * Tête de charnière détachée, son connecteur verrouillé ensuite sur le vaisseau de la base : reconnue comme déjà reliée
	 * ({@code LOOP}, {@link JointHeads#hasLoopedHead}, état de la base), jamais rattachée ni doublée ; libérée, la tête automatique
	 * la reprend. Comme le piston de {@link JointHeadLoopGameTests}.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 500)
	public void hingeHeadLockedToOwnShipIsSeenAsLooped(GameTestHelper helper) {
		BlockPos headConnector = new BlockPos(0, 1, 0);
		// En face du connecteur de la tête (case (1, 3, 1) du vaisseau) : connecteur port à l'ouest, porté par une colonne d'armure.
		BlockPos shipConnector = new BlockPos(2, 3, 1);
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 2, 2), ModBlocks.HINGE, Direction.UP, 2, storage -> {
			TopologyTests.box(storage, new BlockPos(3, 0, 1), new BlockPos(3, 3, 1), TopologyTests.armor());
			storage.setBlockState(shipConnector, DockingTests.connector(Direction.WEST));
		});
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, SHIP_CARGO, CargoContainerBlockEntity.class);
		DockingService docking = DockingTests.docking(helper);
		ShipEntity[] head = new ShipEntity[1];
		PacketProbe[] probe = new PacketProbe[1];
		helper.startSequence()
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				head[0] = JointTests.requireHead(helper, base);
				head[0].setBlockState(headConnector, DockingTests.connector(Direction.EAST));
				base.setAutoHead(false);
				helper.assertTrue(JointHeads.detach(base, base.gridContext(), "test"), "tête détachée");
			})
			.thenWaitUntil(() -> assertFree(helper, head[0]))
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!JointHeads.hasLoopedHead(base, base.gridContext()), "tête libre : pas de boucle");
				helper.assertValueEqual(docking.lockForTests(head[0], headConnector, ship, shipConnector), DockingService.LockResult.LOCKED,
					"connecteur de la tête verrouillé sur le vaisseau de la base");
			})
			.thenWaitUntil(() -> {
				ShipCluster cluster = ship.dock().cluster();
				helper.assertTrue(cluster != null && cluster.contains(head[0]), "groupe par le connecteur");
			})
			.thenExecute(() -> {
				helper.assertTrue(JointHeads.hasLoopedHead(base, base.gridContext()), "tête bouclée reconnue");
				helper.assertValueEqual(attach(base), JointHeads.Result.LOOP, "rattachement refusé");
				helper.assertValueEqual(JointHeads.autoHead(base, base.gridContext()), JointHeads.Result.LOOP, "tête automatique : refus");
				base.setAutoHead(true);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(base.status(), JointBaseBlockEntity.Status.HEAD_LOOPED, "état « tête déjà reliée »"))
			.thenExecute(() -> {
				helper.assertTrue(!base.hasHead() && head[0].dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) == null, "pas rattachée");
				helper.assertValueEqual(heads(helper), 1, "aucune autre tête");
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune plaque prise");
				probe[0] = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), "hinge-loop");
				docking.requestToggle(head[0].gridContext(), headConnector, probe[0].player);
			})
			// Libérée : reprise par la tête automatique à son prochain essai (toutes les 100 ticks).
			.thenWaitUntil(() -> assertFormed(helper, base))
			.thenExecute(() -> {
				helper.assertTrue(JointTests.requireHead(helper, base) == head[0], "la même tête, reprise");
				helper.assertValueEqual(heads(helper), 1, "une seule tête");
				helper.assertValueEqual(TopologyTests.count(cargo, ModItems.STEEL_PLATE), 1, "aucune plaque prise");
				probe[0].remove(helper);
				head[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}
}
