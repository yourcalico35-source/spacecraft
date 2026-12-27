package com.spacecraft.ship.joint;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.HullSampler;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.dock.ClusterBody;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Place libre d'un bras d'articulation, à la pose qu'il prendrait quand la grille de sa base est recalée sur les cases du monde
 * ({@link JointConversion}, P9_DESIGN §5.16) : ni bloc du monde, ni bloc d'un vaisseau qui ne bouge pas avec lui.
 *
 * <p>Deux jeux de points, parce qu'un bras recalé peut retomber exactement sur les cases :
 * <ul>
 *   <li>les échantillons de coque de {@link JointSweep}, sur les faces des blocs : ils voient un bras entré d'une fraction de bloc ;
 *       mais un bras aligné, noyé dans la roche, a toutes ses faces sur celles des cases, à une profondeur nulle ;</li>
 *   <li>le centre et les coins rentrés de chaque boîte de collision du bras : ils voient ce bras aligné.</li>
 * </ul>
 * Un obstacle plus fin que l'écart des points (poteau de barrière) peut leur échapper, comme au balayage des articulations.
 *
 * <p>Sert aussi à un seul bloc qu'on va poser sur un bras, à sa pose du moment ({@link CellClearance#blockFits}).
 */
final class ArmClearance {
	/** Pénétration (blocs) tolérée dans le terrain : celle d'un pas d'articulation, à l'arrondi près ; au-delà, elle resterait bloquée. */
	private static final double WORLD_TOLERANCE = JointSweep.TOLERANCE + 1.0e-3;
	/** Pénétration (blocs) tolérée dans un autre vaisseau : un contact ordinaire, que la physique écarte. */
	private static final double SHIP_TOLERANCE = 0.05;
	/** Retrait (blocs) des points intérieurs depuis les faces d'une boîte ; un quart de sa taille au plus. */
	private static final double INSET = 0.1;

	private final ServerLevel level;
	private final LevelCollisionWorld world;
	/** Vaisseaux qui ne sont pas des obstacles : ceux qui bougent avec le bras, et celui qui devient des blocs. */
	private final Set<ShipEntity> moving;
	private final double shipTolerance;

	ArmClearance(ServerLevel level, Set<ShipEntity> moving) {
		this(level, moving, SHIP_TOLERANCE);
	}

	private ArmClearance(ServerLevel level, Set<ShipEntity> moving, double shipTolerance) {
		this.level = level;
		this.world = LevelCollisionWorld.forSimulation(level);
		this.moving = moving;
		this.shipTolerance = shipTolerance;
	}

	/**
	 * Premier obstacle aux blocs {@code blocks} (repère local de {@code ship}) qu'on ajouterait à ce vaisseau, là où il est ; null : la place est
	 * libre. Sa base est un obstacle comme un autre vaisseau, et rien ne l'en écarterait ensuite : la tolérance est celle du terrain.
	 */
	static @Nullable Obstacle toAdd(ServerLevel level, ShipEntity ship, ShipBlockStorage blocks) {
		return new ArmClearance(level, Set.of(ship), WORLD_TOLERANCE).find(blocks, HullSampler.sample(blocks), ship.getTransform());
	}

	/** @param blocking bloc du monde (ou case du monde où se trouve celui d'un autre vaisseau) où le bras entrerait ; null : zone pas chargée */
	record Obstacle(@Nullable BlockPos blocking) {
	}

	/** Premier obstacle à la coque de {@code ship} en {@code pose}, ou null si la place est libre. */
	@Nullable Obstacle find(ShipEntity ship, ShipTransform pose) {
		return find(ship.getStorage(), ClusterBody.ownHull(ship), pose);
	}

	private @Nullable Obstacle find(ShipBlockStorage blocks, HullSamples hull, ShipTransform pose) {
		BoundingBox bounds = blocks.bounds();
		if (bounds == null) {
			return null;
		}
		AABB box = pose.toWorldAabb(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1);
		CollisionWorld.Region region = world.scan(Mth.floor(box.minX), Mth.floor(box.minY), Mth.floor(box.minZ), Mth.floor(box.maxX),
			Mth.floor(box.maxY), Mth.floor(box.maxZ));
		if (region == CollisionWorld.Region.UNAVAILABLE) {
			return new Obstacle(null);
		}
		List<Other> others = new ArrayList<>();
		for (ShipEntity other : ShipManager.get(level).intersecting(box)) {
			if (!moving.contains(other) && !other.isRemoved() && !other.getStorage().isEmpty()) {
				others.add(new Other(other.getTransform(), new ShipShapes(other.getStorage())));
			}
		}
		if (region != CollisionWorld.Region.BLOCKS && others.isEmpty()) {
			return null;
		}
		Probe probe = new Probe(pose, others);
		for (int i = 0; i < hull.size() && probe.found == null; i++) {
			probe.test(hull.x(i), hull.y(i), hull.z(i));
		}
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		blocks.forEachBlock((x, y, z, state) -> {
			if (probe.found == null) {
				probe.testInside(BlockBoxes.of(state, cursor.set(x, y, z)), x, y, z);
			}
		});
		return probe.found;
	}

	private record Other(ShipTransform transform, ShipShapes shapes) {
	}

	/** Test des points d'un bras (repère local) contre le monde et les autres vaisseaux ; s'arrête au premier obstacle. */
	private final class Probe {
		private final ShipTransform pose;
		private final List<Other> others;
		private final Vector3d point = new Vector3d();
		private final Vector3d local = new Vector3d();
		private @Nullable Obstacle found;

		private Probe(ShipTransform pose, List<Other> others) {
			this.pose = pose;
			this.others = others;
		}

		/** Centre et huit coins rentrés de chaque boîte du bloc {@code (x, y, z)}. */
		private void testInside(BlockBoxes boxes, int x, int y, int z) {
			for (int box = 0; box < boxes.count(); box++) {
				for (int corner = 0; corner < 9 && found == null; corner++) {
					test(x + inside(boxes, box, 0, corner, 1), y + inside(boxes, box, 1, corner, 2), z + inside(boxes, box, 2, corner, 4));
				}
			}
		}

		private static double inside(BlockBoxes boxes, int box, int axis, int corner, int bit) {
			double min = boxes.get(box, axis);
			double max = boxes.get(box, axis + 3);
			if (corner == 8) {
				return 0.5 * (min + max);
			}
			double inset = Math.min(INSET, 0.25 * (max - min));
			return (corner & bit) == 0 ? min + inset : max - inset;
		}

		private void test(double sx, double sy, double sz) {
			pose.localToWorld(sx, sy, sz, point);
			int x = Mth.floor(point.x);
			int y = Mth.floor(point.y);
			int z = Mth.floor(point.z);
			BlockBoxes boxes = world.boxesAt(x, y, z);
			if (boxes == BlockBoxes.UNKNOWN) {
				found = new Obstacle(null);
				return;
			}
			boolean blocked = JointSweep.depth(boxes, point.x - x, point.y - y, point.z - z) > WORLD_TOLERANCE;
			for (int i = 0; i < others.size() && !blocked; i++) {
				Other other = others.get(i);
				other.transform().worldToLocal(point, local);
				int lx = Mth.floor(local.x);
				int ly = Mth.floor(local.y);
				int lz = Mth.floor(local.z);
				blocked = JointSweep.depth(other.shapes().boxesAt(lx, ly, lz), local.x - lx, local.y - ly, local.z - lz) > shipTolerance;
			}
			if (blocked) {
				found = new Obstacle(new BlockPos(x, y, z));
			}
		}
	}
}
