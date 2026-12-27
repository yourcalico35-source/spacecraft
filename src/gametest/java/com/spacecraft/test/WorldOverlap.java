package com.spacecraft.test;

import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Mesure des tests de la traversée du terrain (docs/TRAVERSEE_DESIGN.md) : de combien une boîte, droite dans le monde ou dans un
 * vaisseau penché, est enfoncée dans les blocs du monde. Calcul propre aux tests, indépendant de celui du mod.
 */
public final class WorldOverlap {
	private static final Vec3[] UNIT = {new Vec3(1, 0, 0), new Vec3(0, 1, 0), new Vec3(0, 0, 1)};

	private WorldOverlap() {
	}

	/**
	 * Plus grand enfoncement (blocs) de {@code box} dans un bloc du monde : plus petite sortie sur les 15 axes séparateurs ; 0 si elle est
	 * libre. {@code pose} : vaisseau dans le repère duquel la boîte est droite, null si elle l'est dans le monde.
	 */
	public static double depth(CollisionGetter level, @Nullable ShipTransform pose, AABB box) {
		Vec3 center = pose == null ? box.getCenter() : pose.toWorld(box.getCenter());
		double[] half = {box.getXsize() / 2.0, box.getYsize() / 2.0, box.getZsize() / 2.0};
		Vec3[] axes = new Vec3[3];
		List<Vec3> tested = new ArrayList<>(List.of(UNIT));
		for (int i = 0; i < 3; i++) {
			axes[i] = pose == null ? UNIT[i] : pose.toWorldDir(UNIT[i]);
			tested.add(axes[i]);
		}
		for (Vec3 a : UNIT) {
			for (Vec3 b : axes) {
				Vec3 cross = a.cross(b);
				if (cross.lengthSqr() > 1.0E-8) {
					tested.add(cross.normalize());
				}
			}
		}
		double worst = 0.0;
		for (VoxelShape shape : level.getBlockCollisions(null, pose == null ? box : pose.toWorldAabb(box))) {
			for (AABB part : shape.toAabbs()) {
				Vec3 offset = center.subtract(part.getCenter());
				double depth = Double.MAX_VALUE;
				for (Vec3 axis : tested) {
					double reach = (Math.abs(axis.x) * part.getXsize() + Math.abs(axis.y) * part.getYsize() + Math.abs(axis.z) * part.getZsize()) / 2.0;
					for (int i = 0; i < 3; i++) {
						reach += Math.abs(axis.dot(axes[i])) * half[i];
					}
					depth = Math.min(depth, reach - Math.abs(axis.dot(offset)));
				}
				worst = Math.max(worst, depth);
			}
		}
		return worst;
	}
}
