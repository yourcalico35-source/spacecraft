package com.spacecraft.ship.dock;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Contrôle de recouvrement d'un recalage ({@link DockObstruction}), face à deux références sans raccourci : la boucle de la 0.3.0, qui
 * examine chaque échantillon de coque, et la profondeur de chaque bloc dans chaque bloc voisin, d'après ses sommets et, pour une forme
 * d'armure, sa géométrie exacte. Tout ce que la 0.3.0 refusait l'est encore, et seuls s'y ajoutent les recouvrements de blocs de plus que la
 * tolérance, qu'elle ne voyait pas.
 */
public class DockObstructionGameTests {
	private static final double TOLERANCE = 0.1;
	private static final int SCENES = 150;
	private static final int POSES = 40;
	/** Autour de la tolérance, l'arrondi décide : les deux réponses sont bonnes. */
	private static final double ROUNDING = 1.0e-6;

	private static final BlockState[] PALETTE = {
		ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(),
		ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP),
		ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST),
		Blocks.STONE_SLAB.defaultBlockState(),
		Blocks.OAK_STAIRS.defaultBlockState(),
		Blocks.GLASS_PANE.defaultBlockState(),
	};
	/** Formes convexes : la référence les compare d'un seul tenant (la noue : {@code ArmorOverlapTest}). */
	private static final ArmorShape[] SHAPES = {ArmorShape.SLOPE_1X1, ArmorShape.CORNER, ArmorShape.INV_CORNER, ArmorShape.SLOPE_2X1_BASE,
		ArmorShape.SLOPE_2X1_TIP, ArmorShape.CORNER_2X1_BASE, ArmorShape.SLOPED_CORNER};

	private static BlockState any(Random random) {
		int pick = random.nextInt(PALETTE.length + 3);
		if (pick < PALETTE.length) {
			return PALETTE[pick];
		}
		ArmorShape shape = SHAPES[random.nextInt(SHAPES.length)];
		return ModBlocks.armorShape(random.nextBoolean() ? ArmorMaterial.LIGHT : ArmorMaterial.WINDOW, shape).defaultBlockState()
			.setValue(ArmorShapeBlock.ORIENTATION, shape.canonical(ShapeOrientation.byOrdinal(random.nextInt(24))));
	}

	/** Petite coque trouée, posée vers le milieu de la zone, droite, tournée par quarts de tour ou de travers. */
	private static ShipEntity randomShip(GameTestHelper helper, Random random, int height, int turn) {
		ShipBlockStorage storage = new ShipBlockStorage();
		int size = 1 + random.nextInt(9);
		storage.setBlockState(BlockPos.ZERO, any(random));
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(size, random.nextInt(4), size))) {
			if (random.nextInt(4) != 0) {
				storage.setBlockState(pos.immutable(), any(random));
			}
		}
		BlockPos origin = helper.absolutePos(new BlockPos(2 + random.nextInt(8), height + random.nextInt(8), 2 + random.nextInt(8)));
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, origin);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		Quaterniond rotation = new Quaterniond(ship.getTransform().rotation());
		if (turn == 1) {
			rotation.rotateY(Math.PI / 2.0 * random.nextInt(4));
		} else if (turn == 2) {
			rotation.rotateXYZ(6.0 * random.nextDouble(), 6.0 * random.nextDouble(), 6.0 * random.nextDouble());
		}
		ship.setPose(new Vector3d(ship.getTransform().position()), rotation);
		return ship;
	}

	/** Décalage d'une pose visée : quelques blocs, entiers ou non, au ras de la tolérance, parfois loin (chunk non chargé) ou sous le monde. */
	private static Vector3d randomShift(Random random, boolean far) {
		Vector3d shift = new Vector3d(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) - 4);
		if (random.nextInt(3) != 0) {
			shift.add(random.nextDouble(), random.nextDouble(), random.nextDouble());
		} else if (random.nextBoolean()) {
			shift.add(0.0, random.nextBoolean() ? 0.1 : 0.9, 0.0);
		}
		if (far) {
			shift.x += 2_000.0 + random.nextInt(400);
		} else if (random.nextInt(20) == 0) {
			shift.y -= 80.0;
		}
		return shift;
	}

	/**
	 * Scènes au hasard (graine fixe) : blocs du monde, dalles, escaliers et vitres, quatre vaisseaux dont un ou deux recalés, les autres
	 * faisant obstacle. Une même instance sert toute la scène, et quelques essais nommés y reviennent : l'indice du dernier refus est repris
	 * pour d'autres poses, d'autres vaisseaux, et quand un obstacle s'est déplacé entre deux examens.
	 */
	@GameTest(environment = "spacecraft-test:auto_lock_load", structure = "spacecraft-test:empty_16x8x16", maxTicks = 100)
	public void sameAnswerAsBeforeExceptOverlaps(GameTestHelper helper) {
		Random random = new Random(77);
		ServerLevel level = helper.getLevel();
		for (int i = 0; i < 60; i++) {
			helper.setBlock(new BlockPos(random.nextInt(16), random.nextInt(7), random.nextInt(16)), any(random));
		}
		int free = 0;
		int blocked = 0;
		int unloaded = 0;
		int afterMove = 0;
		int added = 0;
		for (int scene = 0; scene < SCENES; scene++) {
			List<ShipEntity> ships = new ArrayList<>();
			int height = random.nextBoolean() ? 60 : 3;
			for (int k = 0; k < 4; k++) {
				ships.add(randomShip(helper, random, height, scene % 3));
			}
			DockObstruction obstruction = new DockObstruction();
			boolean lastBlocked = false;
			for (int attempt = 0; attempt < POSES; attempt++) {
				boolean obstacleMoved = random.nextInt(3) == 0;
				if (obstacleMoved) {
					ShipEntity obstacle = ships.get(3);
					Vector3d moved = new Vector3d(obstacle.getTransform().position())
						.add(random.nextInt(5) - 2 + random.nextDouble(), random.nextInt(3) - 1, random.nextInt(5) - 2);
					obstacle.setPose(moved, new Quaterniond(obstacle.getTransform().rotation()));
				}
				List<ShipEntity> moved = random.nextBoolean() ? List.of(ships.get(0)) : List.of(ships.get(1), ships.get(2));
				boolean far = random.nextInt(20) == 0;
				Vector3d shift = randomShift(random, far);
				List<ShipTransform> poses = new ArrayList<>();
				for (ShipEntity ship : moved) {
					ShipTransform pose = ship.getTransform();
					poses.add(new ShipTransform(new Vector3d(pose.position()).add(shift), pose.rotation(), pose.centerOfMass()));
				}
				boolean before = everySample(level, moved, poses);
				double depth = deepestOverlap(level, moved, poses);
				boolean found = obstruction.obstructed(level, moved, poses, TOLERANCE, random.nextInt(3));
				boolean expected = before || Math.abs(depth - TOLERANCE) < ROUNDING && found || depth >= TOLERANCE + ROUNDING;
				helper.assertValueEqual(found, expected,
					"obstrué, scène " + scene + ", pose " + attempt + " (avant : " + before + ", profondeur " + depth + ")");
				added += found && !before ? 1 : 0;
				free += expected ? 0 : 1;
				blocked += expected ? 1 : 0;
				unloaded += far && expected ? 1 : 0;
				afterMove += obstacleMoved && lastBlocked && !expected ? 1 : 0;
				lastBlocked = expected;
			}
			ships.forEach(ShipEntity::discard);
		}
		String seen = free + " libres, " + blocked + " obstruées, " + unloaded + " hors des chunks chargés, " + afterMove
			+ " libérées par un obstacle déplacé, " + added + " refusées en plus";
		SpaceCraft.LOGGER.info("[DockObstruction] {}", seen);
		helper.assertTrue(free > 500 && blocked > 500 && unloaded > 100 && afterMove > 50 && added > 50, "cas couverts : " + seen);
		helper.succeed();
	}

	/** Plus grande profondeur d'un bloc des vaisseaux déplacés dans un bloc du monde ou d'un autre vaisseau, chaque paire de blocs comparée. */
	private static double deepestOverlap(ServerLevel level, List<ShipEntity> moved, List<ShipTransform> poses) {
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		double[] deepest = {0.0};
		for (int i = 0; i < moved.size(); i++) {
			ShipTransform pose = poses.get(i);
			moved.get(i).getStorage().forEachBlock((x, y, z, state) -> {
				List<Hull> hulls = hulls(pose, x, y, z, state);
				neighbours(pose, ShipTransform.IDENTITY, x, y, z, cell -> {
					BlockState other = world.stateAt(cell.getX(), cell.getY(), cell.getZ());
					if (other != null && !other.isAir()) {
						deepest[0] = Math.max(deepest[0], deepest(hulls, hulls(ShipTransform.IDENTITY, cell.getX(), cell.getY(), cell.getZ(), other)));
					}
				});
				for (ShipEntity ship : ShipManager.get(level).ships()) {
					if (!moved.contains(ship)) {
						neighbours(pose, ship.getTransform(), x, y, z, cell -> {
							BlockState other = ship.getStorage().getBlockState(cell);
							if (!other.isAir()) {
								deepest[0] = Math.max(deepest[0],
									deepest(hulls, hulls(ship.getTransform(), cell.getX(), cell.getY(), cell.getZ(), other)));
							}
						});
					}
				}
			});
		}
		return deepest[0];
	}

	/** Cases de l'autre grille dont le centre est à moins de deux demi-diagonales de celui du bloc. */
	private static void neighbours(ShipTransform pose, ShipTransform other, int x, int y, int z, Consumer<BlockPos> action) {
		Vector3d center = other.worldToLocal(pose.localToWorld(x + 0.5, y + 0.5, z + 0.5, new Vector3d()), new Vector3d());
		BlockPos cell = BlockPos.containing(center.x, center.y, center.z);
		for (BlockPos near : BlockPos.betweenClosed(cell.offset(-2, -2, -2), cell.offset(2, 2, 2))) {
			if (center.distanceSquared(near.getX() + 0.5, near.getY() + 0.5, near.getZ() + 0.5) < 3.0) {
				action.accept(near.immutable());
			}
		}
	}

	/** Volume convexe, repère du monde : sommets, normales des faces et directions des arêtes. */
	private record Hull(List<Vector3d> vertices, List<Vector3d> normals, List<Vector3d> edges) {
	}

	/** Volumes convexes d'un bloc : géométrie exacte d'une forme d'armure, ou boîtes de collision. */
	private static List<Hull> hulls(ShipTransform pose, int x, int y, int z, BlockState state) {
		List<Hull> hulls = new ArrayList<>();
		if (state.getBlock() instanceof ArmorShapeBlock armor) {
			Hull hull = new Hull(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
			for (ShapeGeometry.Face face : armor.shape().geometry(ArmorShapeBlock.orientation(state)).faces()) {
				hull.normals().add(pose.localDirToWorld(new Vector3d(face.normal()), new Vector3d()));
				for (int i = 0; i < face.size(); i++) {
					Vector3d vertex = new Vector3d(face.vertices()[i]);
					hull.edges().add(pose.localDirToWorld(new Vector3d(face.vertices()[(i + 1) % face.size()]).sub(vertex), new Vector3d()));
					hull.vertices().add(pose.localToWorld(x + vertex.x, y + vertex.y, z + vertex.z, new Vector3d()));
				}
			}
			return List.of(hull);
		}
		BlockBoxes boxes = BlockBoxes.of(state, new BlockPos(x, y, z));
		for (int box = 0; box < boxes.count(); box++) {
			Hull hull = new Hull(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
			for (int c = 0; c < 8; c++) {
				hull.vertices().add(pose.localToWorld(x + boxes.get(box, (c & 1) * 3), y + boxes.get(box, 1 + (c >> 1 & 1) * 3),
					z + boxes.get(box, 2 + (c >> 2) * 3), new Vector3d()));
			}
			for (int k = 0; k < 3; k++) {
				Vector3d axis = pose.localDirToWorld(new Vector3d(k == 0 ? 1.0 : 0.0, k == 1 ? 1.0 : 0.0, k == 2 ? 1.0 : 0.0), new Vector3d());
				hull.normals().add(axis);
				hull.edges().add(axis);
			}
			hulls.add(hull);
		}
		return hulls;
	}

	private static double deepest(List<Hull> a, List<Hull> b) {
		double deepest = 0.0;
		for (Hull first : a) {
			for (Hull second : b) {
				deepest = Math.max(deepest, depth(first, second));
			}
		}
		return deepest;
	}

	/** Plus petit déplacement qui sépare deux volumes : recouvrement de leurs projections sur chaque face et chaque paire d'arêtes. */
	private static double depth(Hull a, Hull b) {
		List<Vector3d> axes = new ArrayList<>(a.normals());
		axes.addAll(b.normals());
		for (Vector3d edge : a.edges()) {
			for (Vector3d other : b.edges()) {
				Vector3d cross = new Vector3d(edge).normalize().cross(new Vector3d(other).normalize());
				if (cross.length() > 1.0e-4) {
					axes.add(cross.normalize());
				}
			}
		}
		double depth = Double.POSITIVE_INFINITY;
		for (Vector3d axis : axes) {
			double[] range = {Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY};
			// Depuis un sommet commun : au loin, une projection de position absolue perdrait des décimales.
			Vector3d origin = a.vertices().getFirst();
			for (Vector3d vertex : a.vertices()) {
				double on = new Vector3d(vertex).sub(origin).dot(axis);
				range[0] = Math.min(range[0], on);
				range[1] = Math.max(range[1], on);
			}
			for (Vector3d vertex : b.vertices()) {
				double on = new Vector3d(vertex).sub(origin).dot(axis);
				range[2] = Math.min(range[2], on);
				range[3] = Math.max(range[3], on);
			}
			depth = Math.min(depth, Math.min(range[1] - range[2], range[3] - range[0]));
		}
		return Math.max(0.0, depth);
	}

	/** Référence : la boucle de la 0.3.0, échantillon par échantillon, contre le monde et chaque autre vaisseau. */
	private static boolean everySample(ServerLevel level, List<ShipEntity> moved, List<ShipTransform> poses) {
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		Vector3d point = new Vector3d();
		Vector3d local = new Vector3d();
		for (int i = 0; i < moved.size(); i++) {
			ShipEntity ship = moved.get(i);
			ShipTransform pose = poses.get(i);
			var bounds = ship.getStorage().bounds();
			AABB box = pose.toWorldAabb(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1)
				.inflate(0.5);
			List<ShipEntity> others = new ArrayList<>();
			for (ShipEntity other : ShipManager.get(level).intersecting(box)) {
				if (!moved.contains(other)) {
					others.add(other);
				}
			}
			HullSamples hull = ClusterBody.ownHull(ship);
			for (int sample = 0; sample < hull.size(); sample++) {
				pose.localToWorld(hull.x(sample), hull.y(sample), hull.z(sample), point);
				BlockBoxes boxes = world.boxesAt(Mth.floor(point.x), Mth.floor(point.y), Mth.floor(point.z));
				if (boxes == BlockBoxes.UNKNOWN || depth(boxes, point) > TOLERANCE) {
					return true;
				}
				for (ShipEntity other : others) {
					other.getTransform().worldToLocal(point, local);
					if (depth(new ShipShapes(other.getStorage()).boxesAt(Mth.floor(local.x), Mth.floor(local.y), Mth.floor(local.z)), local) > TOLERANCE) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Profondeur de {@code point} dans les boîtes de sa case : distance à la face la plus proche, dans la boîte où elle est la plus grande. */
	private static double depth(BlockBoxes boxes, Vector3d point) {
		double u = point.x - Mth.floor(point.x);
		double v = point.y - Mth.floor(point.y);
		double w = point.z - Mth.floor(point.z);
		double deepest = 0.0;
		for (int i = 0; i < boxes.count(); i++) {
			double inX = Math.min(u - boxes.get(i, 0), boxes.get(i, 3) - u);
			double inY = Math.min(v - boxes.get(i, 1), boxes.get(i, 4) - v);
			double inZ = Math.min(w - boxes.get(i, 2), boxes.get(i, 5) - w);
			deepest = Math.max(deepest, Math.min(Math.min(inX, inY), inZ));
		}
		return deepest;
	}
}
