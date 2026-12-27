package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.DockingService.LockResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Vaisseaux amarrés l'un dans l'autre (2026-12-24) : un recalage qui amène un bloc pile dans la case d'un autre est refusé, que l'obstacle
 * soit du monde ou d'un vaisseau, plein ou mince, au bord ou au cœur d'une coque. Un amarrage honnête, faces contre faces, reste accepté.
 * Comparaison avec l'examen d'avant : {@code DockObstructionGameTests}.
 */
public class DockOverlapGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	/** Connecteur du monde, port à l'est, et celui du vaisseau en face de lui. */
	private static final BlockPos PORT = new BlockPos(2, 3, 2);
	private static final BlockPos SHIP = PORT.east();
	/** Bout du bras de {@link #arm}, dans le vaisseau. */
	private static final BlockPos TIP = new BlockPos(0, 0, 11);
	private static final Vector3d NEAR = new Vector3d(0.2, 0.05, 0.15);

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = DockingTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/** Connecteur à l'ouest et bras de 11 blocs vers le sud, terminé par {@code tip}. */
	private static ShipBlockStorage arm(BlockState tip) {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
		TopologyTests.box(storage, new BlockPos(0, 0, 1), TIP.north(), DockingTests.armor());
		storage.setBlockState(TIP, tip);
		return storage;
	}

	/** Déplace le vaisseau de {@code offset} et le tourne de {@code yaw} degrés autour de la face de son connecteur. */
	private static void displace(ShipEntity ship, BlockPos connector, Vector3d offset, double yaw) {
		Vector3d pivot = DockingTests.faceCenter(ship, connector);
		Quaterniond turn = new Quaterniond().rotateY(Math.toRadians(yaw));
		Vector3d position = turn.transform(new Vector3d(ship.getTransform().position()).sub(pivot)).add(pivot).add(offset);
		ship.setPose(position, turn.mul(ship.getTransform().rotation(), new Quaterniond()));
	}

	/** Verrouille le connecteur {@code connector} du vaisseau sur celui du monde ; refusé, il ne doit ni bouger ni se lier. */
	private static void lock(GameTestHelper helper, ShipEntity ship, BlockPos connector, boolean free, String what) {
		Vector3d before = new Vector3d(ship.getTransform().position());
		LockResult result = DockingTests.docking(helper).lockForTests(null, helper.absolutePos(PORT), ship, connector);
		helper.assertValueEqual(result, free ? LockResult.LOCKED : LockResult.OBSTRUCTED, what);
		if (!free) {
			helper.assertTrue(!ship.dock().hasLinks() && ship.getTransform().position().distance(before) == 0.0, what + " : ni lié ni déplacé");
		}
	}


	/** Blocs entiers, minces ou partiels. */
	private static List<BlockState> shapes() {
		return List.of(Blocks.STONE.defaultBlockState(), Blocks.STONE_SLAB.defaultBlockState(), Blocks.OAK_STAIRS.defaultBlockState(),
			Blocks.GLASS_PANE.defaultBlockState(), Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false),
			ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1).defaultBlockState(),
			ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.CORNER_2X1_TIP).defaultBlockState());
	}

	private static void place(GameTestHelper helper, BlockPos pos, BlockState state) {
		helper.getLevel().setBlock(helper.absolutePos(pos), state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
	}

	/**
	 * Bras de 11 blocs, de biais devant le connecteur : redressé, son bout prend la case d'un bloc du monde ou d'un autre vaisseau, plein ou
	 * mince, d'un côté ou de l'autre. Refusé ; accepté dès que la case est libre, murs tout autour.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void armTipInAnotherBlock(GameTestHelper helper) {
		BlockPos cell = SHIP.offset(TIP);
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		for (double yaw : new double[] {0.0, 8.0, -8.0}) {
			for (BlockState thin : shapes()) {
				for (boolean thinArm : new boolean[] {false, true}) {
					BlockState tip = thinArm ? thin : DockingTests.armor();
					BlockState obstacle = thinArm ? Blocks.STONE.defaultBlockState() : thin;
					String what = "biais " + yaw + ", bout " + tip + ", obstacle " + obstacle;
					ShipEntity ship = spawn(helper, arm(tip), SHIP);
					displace(ship, BlockPos.ZERO, NEAR, yaw);
					place(helper, cell, obstacle);
					lock(helper, ship, BlockPos.ZERO, false, what + ", monde");
					place(helper, cell, Blocks.AIR.defaultBlockState());

					ShipEntity other = spawn(helper, DockingTests.blocks(BlockPos.ZERO, obstacle), cell);
					lock(helper, ship, BlockPos.ZERO, false, what + ", autre vaisseau");
					other.discard();

					for (Direction side : new Direction[] {Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN, Direction.SOUTH}) {
						place(helper, cell.relative(side), Blocks.STONE.defaultBlockState());
					}
					lock(helper, ship, BlockPos.ZERO, true, what + ", case libre");
					for (Direction side : new Direction[] {Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN, Direction.SOUTH}) {
						place(helper, cell.relative(side), Blocks.AIR.defaultBlockState());
					}
					ship.discard();
					DockingTests.docking(helper).tick();
				}
			}
		}
		helper.succeed();
	}

	/** Connecteur à l'ouest et {@code tip} au bout, rien entre les deux : seul le bout peut buter. */
	private static ShipBlockStorage tipOnly(BlockState tip) {
		return DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), TIP, tip);
	}

	/**
	 * Amarré à une station, un vaisseau dont le bord en pente entrerait dans celui, presque aligné, d'un vaisseau immobile d'une autre
	 * grille : refusé pour chaque forme d'armure et de vitre, axes parallèles ou non ; accepté dès que l'autre est à côté.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void slopedEdgesCannotInterlock(GameTestHelper helper) {
		BlockPos cell = SHIP.offset(TIP);
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		for (ArmorShape shape : ArmorShape.values()) {
			for (ArmorMaterial material : ArmorMaterial.values()) {
				BlockState state = ModBlocks.armorShape(material, shape).defaultBlockState();
				ShipEntity ship = spawn(helper, tipOnly(state), SHIP);
				displace(ship, BlockPos.ZERO, NEAR, 6.0);
				ShipEntity other = spawn(helper, DockingTests.blocks(BlockPos.ZERO, state), cell);
				Vector3d center = new Vector3d(other.getTransform().position());
				for (double yaw : new double[] {0.0, 0.2}) {
					for (double up : new double[] {0.05, 0.1, -0.05, 0.3}) {
						other.setPose(new Vector3d(center).add(0.0, up, 0.0), new Quaterniond().rotateY(yaw));
						lock(helper, ship, BlockPos.ZERO, false, state + ", décalé de " + up + ", tourné de " + yaw);
					}
				}
				other.setPose(new Vector3d(center).add(0.0, 1.0, 0.0), new Quaterniond());
				lock(helper, ship, BlockPos.ZERO, true, state + ", l'un sur l'autre");
				ship.discard();
				other.discard();
				DockingTests.docking(helper).tick();
			}
		}
		helper.succeed();
	}

	/** Blocs minces du monde dans la case du bout : une couche de neige est sans épaisseur, la seconde se voit ; échelle, échafaudage, tapis. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void thinWorldBlocks(GameTestHelper helper) {
		BlockPos cell = SHIP.offset(TIP);
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		Map<BlockState, Boolean> free = new LinkedHashMap<>();
		for (int layers = 1; layers <= 8; layers++) {
			free.put(Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, layers), layers == 1);
		}
		free.put(Blocks.CARPET.pick(DyeColor.WHITE).defaultBlockState(), true);
		free.put(Blocks.SHORT_GRASS.defaultBlockState(), true);
		free.put(Blocks.LADDER.defaultBlockState(), false);
		free.put(Blocks.SCAFFOLDING.defaultBlockState(), false);
		free.put(Blocks.IRON_TRAPDOOR.defaultBlockState(), false);
		free.forEach((state, accepted) -> {
			ShipEntity ship = spawn(helper, tipOnly(DockingTests.armor()), SHIP);
			displace(ship, BlockPos.ZERO, NEAR, 0.0);
			place(helper, cell, state);
			lock(helper, ship, BlockPos.ZERO, accepted, state.toString());
			place(helper, cell, Blocks.AIR.defaultBlockState());
			ship.discard();
			DockingTests.docking(helper).tick();
		});
		helper.succeed();
	}

	/** Le message du refus donne la case du bloc gênant. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void refusalTellsWhichBlock(GameTestHelper helper) {
		BlockPos cell = SHIP.offset(TIP);
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		place(helper, cell, Blocks.STONE.defaultBlockState());
		ShipEntity ship = spawn(helper, arm(DockingTests.armor()), SHIP);
		displace(ship, BlockPos.ZERO, NEAR, 8.0);
		TestPlayers.Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(6, 1, 6), "obstrue", false);
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, player));
		DockingService docking = DockingTests.docking(helper);
		docking.requestToggle(ship.gridContext(), BlockPos.ZERO, player);
		docking.tick();
		helper.assertTrue(player.shown("message.spacecraft.dock.obstructed_at"), "message avec la position : " + player.overlays);
		String where = helper.absolutePos(cell).toShortString();
		helper.assertTrue(player.overlays.toString().contains(where), "case " + where + " : " + player.overlays);
		helper.assertTrue(!ship.dock().hasLinks(), "refusé");
		helper.succeed();
	}

	/** Un bloc seul au cœur d'une coque pleine de 7 × 7 × 7, qu'aucun bloc de surface ne touche ; et le petit vaisseau dans la grande coque. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void obstacleInsideASolidHull(GameTestHelper helper) {
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		BlockPos heart = SHIP.offset(3, 1, 1);
		for (BlockState obstacle : shapes()) {
			ShipBlockStorage solid = new ShipBlockStorage();
			TopologyTests.box(solid, new BlockPos(0, -2, -2), new BlockPos(6, 4, 4), DockingTests.armor());
			solid.setBlockState(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
			ShipEntity ship = spawn(helper, solid, SHIP);
			displace(ship, BlockPos.ZERO, NEAR, 0.0);
			place(helper, heart, obstacle);
			lock(helper, ship, BlockPos.ZERO, false, "au cœur de la coque, monde : " + obstacle);
			place(helper, heart, Blocks.AIR.defaultBlockState());
			ShipEntity small = spawn(helper, DockingTests.blocks(BlockPos.ZERO, obstacle), heart);
			lock(helper, ship, BlockPos.ZERO, false, "au cœur de la coque, vaisseau : " + obstacle);
			// De travers aussi : les deux grilles n'ont pas à être alignées.
			small.setPose(new Vector3d(small.getTransform().position()), new Quaterniond().rotateXYZ(0.4, 0.7, 0.2));
			lock(helper, ship, BlockPos.ZERO, false, "au cœur de la coque, vaisseau de travers : " + obstacle);
			small.discard();
			lock(helper, ship, BlockPos.ZERO, true, "coque pleine, rien dedans");
			ship.discard();
			DockingTests.docking(helper).tick();
		}

		// L'inverse : le bout du bras au cœur d'une coque pleine qui ne bouge pas.
		ShipBlockStorage target = new ShipBlockStorage();
		TopologyTests.box(target, BlockPos.ZERO, new BlockPos(4, 2, 2), DockingTests.armor());
		ShipEntity ship = spawn(helper, arm(DockingTests.armor()), SHIP);
		displace(ship, BlockPos.ZERO, NEAR, 0.0);
		ShipEntity hull = spawn(helper, target, SHIP.offset(TIP).offset(-2, -1, 0));
		lock(helper, ship, BlockPos.ZERO, false, "bout du bras dans une coque pleine");
		hull.setPose(new Vector3d(hull.getTransform().position()).add(0.0, 0.0, 1.0), hull.getTransform().rotation());
		lock(helper, ship, BlockPos.ZERO, true, "bout du bras contre la coque pleine");
		helper.succeed();
	}

	/** Le bloc gêné appartient à un vaisseau amarré à celui qu'on recale, ou le bloc gênant à un vaisseau amarré à celui qui ne bouge pas. */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 40)
	public void dockedCompanionsCount(GameTestHelper helper) {
		DockingService docking = DockingTests.docking(helper);
		BlockPos middle = new BlockPos(0, 0, 5);
		ShipBlockStorage front = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST), middle, DockingTests.connector(Direction.SOUTH));
		TopologyTests.box(front, new BlockPos(0, 0, 1), middle.north(), DockingTests.armor());
		ShipBlockStorage back = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.NORTH));
		TopologyTests.box(back, new BlockPos(0, 0, 1), new BlockPos(0, 0, 5), DockingTests.armor());
		BlockPos cell = SHIP.offset(TIP);
		place(helper, PORT, DockingTests.connector(Direction.EAST));

		ShipEntity a = spawn(helper, front, SHIP);
		ShipEntity b = spawn(helper, back, SHIP.offset(middle).south());
		displace(a, BlockPos.ZERO, NEAR, 0.0);
		displace(b, BlockPos.ZERO, NEAR, 0.0);
		helper.assertValueEqual(docking.lockForTests(a, middle, b, BlockPos.ZERO), LockResult.LOCKED, "bras en deux vaisseaux");
		place(helper, cell, Blocks.STONE.defaultBlockState());
		helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(PORT), a, BlockPos.ZERO), LockResult.OBSTRUCTED,
			"bout du compagnon dans la pierre");
		place(helper, cell, Blocks.AIR.defaultBlockState());

		// Obstacle : un vaisseau amarré à un autre, qui ne bouge pas.
		ShipEntity holder = spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)), cell.east(2));
		ShipEntity held = spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), new BlockPos(1, 0, 0),
			DockingTests.connector(Direction.EAST)), cell);
		helper.assertValueEqual(docking.lockForTests(holder, BlockPos.ZERO, held, new BlockPos(1, 0, 0)), LockResult.LOCKED, "obstacle amarré");
		helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(PORT), a, BlockPos.ZERO), LockResult.OBSTRUCTED,
			"bout du compagnon dans un vaisseau amarré");
		held.discard();
		holder.discard();
		helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(PORT), a, BlockPos.ZERO), LockResult.LOCKED, "case libre");
		helper.succeed();
	}

	/** Tête d'articulation du vaisseau recalé : son bloc compte ; sa case, partagée avec la base d'une charnière, n'est pas un obstacle. */
	private static void jointHead(GameTestHelper helper, Block base) {
		// Pont 3 × 3 au niveau du port, tête sur la base ; un bras d'armure sur la tête.
		BlockPos connector = new BlockPos(-1, 0, 1);
		BlockPos origin = PORT.offset(2, 0, -1);
		ShipEntity ship = JointTests.shipWithBase(helper, origin, base, Direction.UP, 1,
			storage -> storage.setBlockState(connector, DockingTests.connector(Direction.WEST)));
		TestCleanups.always(helper, ship::discard);
		JointBaseBlockEntity joint = JointTests.shipBase(helper, ship);
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		BlockPos post = new BlockPos(0, 1, 0);
		helper.startSequence()
			.thenWaitUntil(() -> {
				ShipEntity head = JointTests.head(helper, joint);
				helper.assertTrue(head != null && JointTests.clusterJoint(head) != null, "tête apparue, groupe formé");
			})
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, joint);
				TestCleanups.always(helper, head::discard);
				head.setBlockState(post, DockingTests.armor());
			})
			.thenExecuteAfter(2, () -> {
				ShipEntity head = JointTests.requireHead(helper, joint);
				// Case où le recalage amène le bloc de la tête : décalage des deux connecteurs, sans rotation.
				BlockPos port = helper.absolutePos(PORT);
				Vector3d shift = new Vector3d(port.getX() + 1.0, port.getY() + 0.5, port.getZ() + 0.5).sub(DockingTests.faceCenter(ship, connector));
				Vector3d target = head.getTransform().localToWorld(post.getX() + 0.5, post.getY() + 0.5, post.getZ() + 0.5, new Vector3d()).add(shift);
				BlockPos cell = BlockPos.containing(target.x, target.y, target.z);
				helper.getLevel().setBlockAndUpdate(cell, Blocks.STONE.defaultBlockState());
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(null, port, ship, connector), LockResult.OBSTRUCTED, "bloc de la tête dans la pierre");
				helper.getLevel().setBlockAndUpdate(cell, Blocks.AIR.defaultBlockState());
				helper.assertValueEqual(docking.lockForTests(null, port, ship, connector), LockResult.LOCKED, "case libre");
			})
			.thenSucceed();
	}

	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void rotorHeadCounts(GameTestHelper helper) {
		jointHead(helper, ModBlocks.ROTOR);
	}

	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void hingeHeadCounts(GameTestHelper helper) {
		jointHead(helper, ModBlocks.HINGE);
	}

	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void pistonHeadCounts(GameTestHelper helper) {
		jointHead(helper, ModBlocks.PISTON);
	}

	private static BlockState anyBlock(Random random) {
		int pick = random.nextInt(9);
		if (pick < 3) {
			return DockingTests.armor();
		}
		if (pick < 6) {
			ArmorShape[] shapes = ArmorShape.values();
			ShapeOrientation[] orientations = ShapeOrientation.values();
			ArmorShape shape = shapes[random.nextInt(shapes.length)];
			return ModBlocks.armorShape(ArmorMaterial.LIGHT, shape).defaultBlockState()
				.setValue(ArmorShapeBlock.ORIENTATION, shape.canonical(orientations[random.nextInt(orientations.length)]));
		}
		return switch (pick) {
			case 6 -> Blocks.STONE_SLAB.defaultBlockState();
			case 7 -> Blocks.OAK_STAIRS.defaultBlockState();
			default -> Blocks.GLASS_PANE.defaultBlockState();
		};
	}

	/**
	 * Quai ajusté au bloc près, 60 formes au hasard : toutes les cases autour du vaisseau sont pleines, dessous, dessus et autour du port
	 * compris ; le quai est au monde, puis porté par un vaisseau tourné n'importe comment. Un peu décalé et de biais, le vaisseau s'y amarre.
	 * Un seul bloc de trop dans une de ses cases, et il est refusé.
	 */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 100)
	public void snugDockIsAccepted(GameTestHelper helper) {
		Random random = new Random(24);
		DockingService docking = DockingTests.docking(helper);
		// Bien au-dessus des grands vaisseaux des autres tests du lot, plus larges que leur zone.
		BlockPos origin = new BlockPos(8, 130, 8);
		for (int scene = 0; scene < 60; scene++) {
			ShipBlockStorage boat = DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST));
			List<BlockPos> cells = new ArrayList<>(List.of(BlockPos.ZERO));
			while (cells.size() < 12) {
				BlockPos next = cells.get(random.nextInt(cells.size())).relative(Direction.values()[random.nextInt(6)]);
				if (!cells.contains(next) && !next.equals(BlockPos.ZERO.west()) && next.distManhattan(BlockPos.ZERO) < 7) {
					cells.add(next);
					boat.setBlockState(next, anyBlock(random));
				}
			}
			ShipBlockStorage dock = new ShipBlockStorage();
			for (BlockPos cell : cells) {
				for (BlockPos near : BlockPos.betweenClosed(cell.offset(-1, -1, -1), cell.offset(1, 1, 1))) {
					if (!cells.contains(near)) {
						dock.setBlockState(near.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					}
				}
			}
			BlockPos port = BlockPos.ZERO.west();
			dock.setBlockState(port, DockingTests.connector(Direction.EAST));
			BlockPos extra = cells.get(1 + random.nextInt(cells.size() - 1));
			boolean world = scene % 3 == 0;
			String what = "scène " + scene + (world ? ", quai du monde" : ", quai d'un vaisseau");

			ShipEntity pier = null;
			if (world) {
				dock.forEachBlock((x, y, z, state) -> place(helper, origin.offset(x, y, z), state));
			} else {
				pier = spawn(helper, dock, origin);
				Quaterniond turn = scene % 3 == 1 ? new Quaterniond() : new Quaterniond().rotateXYZ(6.0 * random.nextDouble(), 6.0 * random.nextDouble(),
					6.0 * random.nextDouble());
				pier.setPose(new Vector3d(pier.getTransform().position()), turn);
			}
			ShipEntity ship = spawn(helper, boat, origin);
			Vector3d place = new Vector3d(ship.getTransform().position());
			Quaterniond rotation = new Quaterniond();
			if (pier != null) {
				pier.getTransform().localToWorld(new Vector3d(ship.getCenterOfMass()), place);
				rotation.set(pier.getTransform().rotation());
			}
			// Écart d'approche : 0,2 bloc et 3° au plus, autour de tous les axes.
			Vector3d offset = new Vector3d(random.nextDouble(), random.nextDouble(), random.nextDouble()).sub(0.5, 0.5, 0.5).mul(0.4);
			Quaterniond tilt = new Quaterniond().rotateXYZ(0.05 * random.nextDouble(), 0.05 * random.nextDouble(), 0.05 * random.nextDouble());
			ship.setPose(new Vector3d(place).add(offset), tilt.mul(rotation, new Quaterniond()));

			BlockPos worldPort = helper.absolutePos(origin.offset(port));
			Consumer<BlockState> fill = state -> {
				if (world) {
					place(helper, origin.offset(extra), state);
				}
			};
			if (pier != null) {
				pier.setBlockState(extra, DockingTests.armor());
			}
			fill.accept(Blocks.STONE.defaultBlockState());
			LockResult refused = docking.lockForTests(pier, world ? worldPort : port, ship, BlockPos.ZERO);
			helper.assertValueEqual(refused, LockResult.OBSTRUCTED,
				what + ", bloc de trop en " + extra.toShortString() + " contre " + boat.getBlockState(extra));
			fill.accept(Blocks.AIR.defaultBlockState());
			if (pier != null) {
				pier.setBlockState(extra, Blocks.AIR.defaultBlockState());
			}
			helper.assertValueEqual(docking.lockForTests(pier, world ? worldPort : port, ship, BlockPos.ZERO), LockResult.LOCKED, what);
			double error = ship.getTransform().position().distance(place);
			helper.assertTrue(error < 1.0e-6, what + " : à sa place, à " + error + " près");
			ship.discard();
			if (pier != null) {
				pier.discard();
			}
			dock.forEachBlock((x, y, z, state) -> place(helper, origin.offset(x, y, z), Blocks.AIR.defaultBlockState()));
			docking.tick();
		}
		helper.succeed();
	}

	/** Deux pentes qui se complètent dans la même case se touchent sans se recouvrir : quai en biseau accepté. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void matchingSlopesShareACell(GameTestHelper helper) {
		place(helper, PORT, DockingTests.connector(Direction.EAST));
		BlockPos cell = SHIP.offset(TIP);
		Block slope = ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1);
		int complements = 0;
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			if (ArmorShape.SLOPE_1X1.canonical(orientation) != orientation) {
				continue;
			}
			ShipEntity ship = spawn(helper, arm(slope.defaultBlockState().setValue(ArmorShapeBlock.ORIENTATION, orientation)), SHIP);
			for (ShapeOrientation other : ShapeOrientation.values()) {
				if (ArmorShape.SLOPE_1X1.canonical(other) != other) {
					continue;
				}
				// Complémentaires : aucun point intérieur commun, sur une grille fine décalée des surfaces.
				boolean apart = true;
				for (int i = 0; i < 1_000 && apart; i++) {
					double x = (i % 10 + 0.45) / 10.0;
					double y = (i / 10 % 10 + 0.48) / 10.0;
					double z = (i / 100 + 0.53) / 10.0;
					apart = !(inside(orientation, x, y, z) && inside(other, x, y, z));
				}
				displace(ship, BlockPos.ZERO, NEAR, 0.0);
				place(helper, cell, slope.defaultBlockState().setValue(ArmorShapeBlock.ORIENTATION, other));
				lock(helper, ship, BlockPos.ZERO, apart, "pentes " + orientation + " et " + other);
				complements += apart ? 1 : 0;
				DockingTests.docking(helper).tick();
				if (apart) {
					ship.discard();
					DockingTests.docking(helper).tick();
					ship = spawn(helper, arm(slope.defaultBlockState().setValue(ArmorShapeBlock.ORIENTATION, orientation)), SHIP);
				} else {
					displace(ship, BlockPos.ZERO, new Vector3d(NEAR).negate(), 0.0);
				}
			}
			ship.discard();
		}
		helper.assertValueEqual(complements, 12, "une pente complémentaire par orientation");
		helper.succeed();
	}

	/** Point {@code (x, y, z)} de la case dans la pente orientée. */
	private static boolean inside(ShapeOrientation orientation, double x, double y, double z) {
		Vector3d local = new Vector3d(x - 0.5, y - 0.5, z - 0.5);
		orientation.rotation().toQuaternion().transformInverse(local);
		return ArmorShape.SLOPE_1X1.geometry().contains(local.x + 0.5, local.y + 0.5, local.z + 0.5, 0.0);
	}

	/** Coques bord à bord sur 5 × 5 blocs, connecteurs au milieu, approche de biais. */
	@GameTest(environment = AutoLockLoadGameTests.AUTO_LOCK_LOAD, structure = TopologyTests.WIDE, maxTicks = 40)
	public void hullsSideBySide(GameTestHelper helper) {
		BlockPos port = new BlockPos(1, 2, 2);
		BlockPos face = new BlockPos(0, 2, 2);
		for (double yaw : new double[] {0.0, 4.0, -9.0}) {
			ShipBlockStorage left = new ShipBlockStorage();
			TopologyTests.box(left, BlockPos.ZERO, new BlockPos(1, 4, 4), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
			left.setBlockState(port, DockingTests.connector(Direction.EAST));
			ShipBlockStorage right = new ShipBlockStorage();
			TopologyTests.box(right, BlockPos.ZERO, new BlockPos(1, 4, 4), DockingTests.armor());
			right.setBlockState(face, DockingTests.connector(Direction.WEST));
			ShipEntity a = spawn(helper, left, new BlockPos(4, 2, 4));
			ShipEntity b = spawn(helper, right, new BlockPos(6, 2, 4));
			displace(b, face, NEAR, yaw);
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(a, port, b, face), LockResult.LOCKED, "bord à bord, biais " + yaw);
			a.discard();
			b.discard();
			DockingTests.docking(helper).tick();
		}
		helper.succeed();
	}

	/** Vaisseau posé pour de bon, sur sa coque ou sur ses trains, avec la gravité : il s'amarre au connecteur du quai. */
	private static void parked(GameTestHelper helper, boolean gears) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(4, 1, 2), DockingTests.armor());
		BlockPos connector = new BlockPos(0, 1, 1);
		storage.setBlockState(connector, DockingTests.connector(Direction.WEST));
		BlockState foot = gears ? ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN) : DockingTests.armor();
		for (BlockPos pos : List.of(new BlockPos(1, 0, 0), new BlockPos(1, 0, 2), new BlockPos(4, 0, 0), new BlockPos(4, 0, 2))) {
			storage.setBlockState(pos, foot);
		}
		BlockPos port = new BlockPos(3, 1, 7);
		place(helper, port, DockingTests.connector(Direction.EAST));
		ShipEntity ship = spawn(helper, storage, new BlockPos(4, 0, 6));
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.3, 0.1), ship.getTransform().rotation());
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				double height = DockingTests.faceCenter(ship, connector).y - helper.absolutePos(port).getY() - 0.5;
				helper.assertTrue(Math.abs(height) < 0.1, "posé au sol : port à " + height);
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(null, helper.absolutePos(port), ship, connector), LockResult.LOCKED,
					"vaisseau posé, port à " + height);
			})
			.thenSucceed();
	}

	@GameTest(structure = TopologyTests.WIDE, maxTicks = 100)
	public void shipOnTheGround(GameTestHelper helper) {
		parked(helper, false);
	}

	@GameTest(structure = TopologyTests.WIDE, maxTicks = 100)
	public void shipOnItsLandingGears(GameTestHelper helper) {
		parked(helper, true);
	}

	/**
	 * Sauvegarde où deux vaisseaux amarrés sont déjà l'un dans l'autre : relus, ils restent amarrés, à la même place l'un par rapport à
	 * l'autre, sans un bloc de moins.
	 */
	@GameTest(environment = NO_GRAVITY, structure = TopologyTests.WIDE, maxTicks = 100)
	public void savedOverlapStaysDocked(GameTestHelper helper) {
		ShipEntity a = spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.EAST)), PORT);
		ShipEntity b = spawn(helper, arm(DockingTests.armor()), SHIP);
		DockingService docking = DockingTests.docking(helper);
		helper.assertValueEqual(docking.lockForTests(a, BlockPos.ZERO, b, BlockPos.ZERO), LockResult.LOCKED, "amarrés");
		// La coque de A est ensuite étendue jusque dans le bras de B : même état qu'un amarrage de travers d'avant la correction.
		for (BlockPos pos = new BlockPos(0, 0, 1); pos.getZ() <= 11; pos = pos.south()) {
			a.setBlockState(pos, DockingTests.armor());
		}
		a.setBlockState(new BlockPos(1, 0, 11), DockingTests.armor());
		int blocksA = a.getStorage().blockCount();
		int blocksB = b.getStorage().blockCount();
		CompoundTag savedA = DockingGameTests.save(helper, a);
		CompoundTag savedB = DockingGameTests.save(helper, b);
		a.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		b.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		ShipEntity againA = DockingGameTests.reload(helper, savedA);
		ShipEntity againB = DockingGameTests.reload(helper, savedB);
		TestCleanups.always(helper, againA::discard);
		TestCleanups.always(helper, againB::discard);
		var before = DockingTests.relative(againA, againB);
		Vector3d place = new Vector3d(againA.getTransform().position());
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertTrue(DockingTests.linked(againA, BlockPos.ZERO, DockLink.Kind.CONNECTOR) && DockingTests.linked(againB, BlockPos.ZERO,
					DockLink.Kind.CONNECTOR), "toujours amarrés");
				helper.assertTrue(DockingTests.deviation(DockingTests.relative(againA, againB), before) < 1.0e-6, "même place l'un par rapport à l'autre");
				helper.assertTrue(againA.getTransform().position().distance(place) < 1.0e-3 && againA.getVelocity().length() < 1.0e-3, "pas de choc");
				helper.assertValueEqual(againA.getStorage().blockCount(), blocksA, "blocs de A");
				helper.assertValueEqual(againB.getStorage().blockCount(), blocksB, "blocs de B");
			})
			.thenSucceed();
	}
}
