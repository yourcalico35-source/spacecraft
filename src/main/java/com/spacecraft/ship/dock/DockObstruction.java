package com.spacecraft.ship.dock;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;

/**
 * Contrôle de recouvrement d'un recalage (P8_DESIGN §5.5, étape 3) : aux poses visées, aucun échantillon de coque des
 * vaisseaux déplacés ne doit pénétrer le monde ni un autre vaisseau de plus de {@code tolerance} bloc. Un échantillon dans
 * un chunk non chargé compte comme obstrué (on ne sait pas).
 */
final class DockObstruction {
	private DockObstruction() {
	}

	/** Vrai si une coque des vaisseaux {@code moved}, aux poses {@code poses}, pénètre le monde ou un autre vaisseau. */
	static boolean obstructed(ServerLevel level, List<ShipEntity> moved, List<ShipTransform> poses, double tolerance) {
		Set<ShipEntity> movedSet = Collections.newSetFromMap(new IdentityHashMap<>());
		movedSet.addAll(moved);
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		Vector3d point = new Vector3d();
		Vector3d local = new Vector3d();
		for (int i = 0; i < moved.size(); i++) {
			ShipEntity ship = moved.get(i);
			ShipTransform pose = poses.get(i);
			var bounds = ship.getStorage().bounds();
			if (bounds == null) {
				continue;
			}
			AABB box = pose.toWorldAabb(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1)
				.inflate(0.5);
			List<ShipEntity> others = new ArrayList<>();
			for (ShipEntity other : ShipManager.get(level).intersecting(box)) {
				if (!movedSet.contains(other)) {
					others.add(other);
				}
			}
			// Coque propre du vaisseau (partie 0) : sans défaire les parties du corps d'un groupe dont il est le repère.
			HullSamples hull = ClusterBody.ownHull(ship);
			for (int sample = 0; sample < hull.size(); sample++) {
				pose.localToWorld(hull.x(sample), hull.y(sample), hull.z(sample), point);
				int x = Mth.floor(point.x);
				int y = Mth.floor(point.y);
				int z = Mth.floor(point.z);
				BlockBoxes boxes = world.boxesAt(x, y, z);
				if (boxes == BlockBoxes.UNKNOWN || depth(boxes, point.x - x, point.y - y, point.z - z) > tolerance) {
					return true;
				}
				for (ShipEntity other : others) {
					other.getTransform().worldToLocal(point, local);
					int lx = Mth.floor(local.x);
					int ly = Mth.floor(local.y);
					int lz = Mth.floor(local.z);
					BlockBoxes otherBoxes = new ShipShapes(other.getStorage()).boxesAt(lx, ly, lz);
					if (depth(otherBoxes, local.x - lx, local.y - ly, local.z - lz) > tolerance) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Profondeur du point (repère de la case) dans les boîtes : distance à la face la plus proche de la boîte la plus profonde. */
	static double depth(BlockBoxes boxes, double u, double v, double w) {
		double deepest = 0.0;
		for (int i = 0; i < boxes.count(); i++) {
			double minX = boxes.get(i, 0);
			double minY = boxes.get(i, 1);
			double minZ = boxes.get(i, 2);
			double maxX = boxes.get(i, 3);
			double maxY = boxes.get(i, 4);
			double maxZ = boxes.get(i, 5);
			if (u < minX || u > maxX || v < minY || v > maxY || w < minZ || w > maxZ) {
				continue;
			}
			double d = Math.min(Math.min(Math.min(u - minX, maxX - u), Math.min(v - minY, maxY - v)), Math.min(w - minZ, maxZ - w));
			deepest = Math.max(deepest, d);
		}
		return deepest;
	}
}
