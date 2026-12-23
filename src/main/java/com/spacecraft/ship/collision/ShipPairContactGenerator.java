package com.spacecraft.ship.collision;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Vector3d;

/**
 * Phase étroite d'une paire de corps (P8_DESIGN §4.3, lot A) : la phase étroite de P2c appliquée dans les deux sens.
 *
 * <p>Pour chaque partie P d'un corps et chaque partie S de l'autre, à chaque sous-pas :
 * <ul>
 *   <li><b>briques concernées</b> : celles de P dont la boîte monde recoupe la boîte monde de S élargie de la portée du
 *       sous-pas (vitesse maximale relative × h, plus {@value WorldContactGenerator#STEP_MARGIN}), puis, ramenées dans le
 *       repère de S, qui approchent une brique de la coque de S ({@link ShipHull#anyBrickNear}) ;</li>
 *   <li><b>échantillon de P</b> : point monde ramené dans le repère de S ; déplacement relatif {@code (v_P(p) − v_S(p))·h}
 *       tourné dans S (le point de P relativement aux blocs de S) ; {@link ShapeCast} contre les formes de S : pénétration ou
 *       contact spéculatif ;</li>
 *   <li><b>normale</b> : face sortante du bloc de S, en monde ; elle pousse P hors de S ;</li>
 *   <li><b>sens inverse</b> : les échantillons de S contre les formes de P, normale retournée pour garder la convention de
 *       {@link PairContact} (elle pousse le corps {@code a} de la paire).</li>
 * </ul>
 * Arêtes contre arêtes ignorées, comme pour le monde : les sommets et milieux d'arêtes font partie des échantillons.
 */
final class ShipPairContactGenerator {
	private ShipPairContactGenerator() {
	}

	/** Contacts du sous-pas de durée {@code h} de la paire (poses des deux corps rafraîchies). */
	static void generate(IslandSolver.Pair pair, ShapeCast cast, double h) {
		pair.count = 0;
		double reach = (pair.a.maxPointSpeed() + pair.b.maxPointSpeed()) * h + WorldContactGenerator.STEP_MARGIN;
		sense(pair, pair.a, pair.b, false, cast, h, reach);
		sense(pair, pair.b, pair.a, true, cast, h, reach);
	}

	/** Clé d'un contact de paire : la clé de l'échantillon pour le cas courant (parties 0, premier sens), mêlée sinon. */
	static long pairKey(long sampleKey, int partP, int partS, boolean flipped) {
		int salt = (partP * 64 + partS) * 2 + (flipped ? 1 : 0);
		return salt == 0 ? sampleKey : (sampleKey ^ CollisionBody.mix(salt)) & Long.MAX_VALUE;
	}

	/** Échantillons du corps {@code p} contre les formes du corps {@code s}. */
	private static void sense(IslandSolver.Pair pair, IslandSolver.Body p, IslandSolver.Body s, boolean flipped, ShapeCast cast,
			double h, double reach) {
		CollisionBody pc = p.collision;
		CollisionBody sc = s.collision;
		Vector3d xp = pc.state.position;
		Vector3d vp = p.velocity();
		Vector3d wp = p.angularVelocity();
		Vector3d xs = sc.state.position;
		Vector3d vs = s.velocity();
		Vector3d ws = s.angularVelocity();
		int partsS = sc.partCount();
		double[][] sWorld = new double[partsS][];
		double[] tmp = new double[6];
		for (int i = 0; i < partsS; i++) {
			CollisionBody.Part partS = sc.part(i);
			BoundingBox bounds = partS.hull.storage().bounds();
			if (bounds == null) {
				continue;
			}
			partS.boxToBody(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1, tmp);
			double[] box = new double[6];
			sc.worldAabb(tmp[0], tmp[1], tmp[2], tmp[3], tmp[4], tmp[5], box);
			sWorld[i] = box;
		}
		double[] bodyBox = new double[6];
		double[] groupWorld = new double[6];
		double[] localBox = new double[6];
		double[] point = new double[3];
		double[] bodyPoint = new double[3];
		double[] sBody = new double[3];
		double[] sl = new double[3];
		double[] d = new double[3];
		double[] dl = new double[3];
		double[] n = new double[3];
		double[] nBody = new double[3];
		for (int partPIndex = 0; partPIndex < pc.partCount(); partPIndex++) {
			CollisionBody.Part partP = pc.part(partPIndex);
			HullSamples hull = partP.hull.samples();
			if (hull.isEmpty()) {
				continue;
			}
			for (int partSIndex = 0; partSIndex < partsS; partSIndex++) {
				double[] target = sWorld[partSIndex];
				if (target == null) {
					continue;
				}
				CollisionBody.Part partS = sc.part(partSIndex);
				BoundingBox bounds = partS.hull.storage().bounds();
				ShapeSource shapes = partS.hull.shapes();
				for (int group = 0; group < hull.groupCount(); group++) {
					partP.boxToBody(hull.groupBound(group, 0), hull.groupBound(group, 1), hull.groupBound(group, 2),
						hull.groupBound(group, 3), hull.groupBound(group, 4), hull.groupBound(group, 5), bodyBox);
					pc.worldAabb(bodyBox[0], bodyBox[1], bodyBox[2], bodyBox[3], bodyBox[4], bodyBox[5], groupWorld);
					if (groupWorld[0] > target[3] + reach || groupWorld[3] < target[0] - reach
						|| groupWorld[1] > target[4] + reach || groupWorld[4] < target[1] - reach
						|| groupWorld[2] > target[5] + reach || groupWorld[5] < target[2] - reach) {
						continue;
					}
					worldBoxToPart(sc, partS, groupWorld, reach, localBox);
					if (!partS.hull.anyBrickNear(localBox[0], localBox[1], localBox[2], localBox[3], localBox[4], localBox[5])) {
						continue;
					}
					for (int sample = hull.groupStart(group); sample < hull.groupEnd(group); sample++) {
						if (partP.identity) {
							pc.toWorld(hull.x(sample), hull.y(sample), hull.z(sample), point);
						} else {
							partP.toBody(hull.x(sample), hull.y(sample), hull.z(sample), bodyPoint);
							pc.toWorld(bodyPoint[0], bodyPoint[1], bodyPoint[2], point);
						}
						sc.toLocal(point[0], point[1], point[2], sBody);
						if (partS.identity) {
							sl[0] = sBody[0];
							sl[1] = sBody[1];
							sl[2] = sBody[2];
						} else {
							partS.toPart(sBody[0], sBody[1], sBody[2], sl);
						}
						if (sl[0] < bounds.minX() - reach || sl[0] > bounds.maxX() + 1 + reach
							|| sl[1] < bounds.minY() - reach || sl[1] > bounds.maxY() + 1 + reach
							|| sl[2] < bounds.minZ() - reach || sl[2] > bounds.maxZ() + 1 + reach) {
							continue;
						}
						// Vitesse relative du point : (vP + ωP × rP) − (vS + ωS × rS).
						double rpx = point[0] - xp.x, rpy = point[1] - xp.y, rpz = point[2] - xp.z;
						double rsx = point[0] - xs.x, rsy = point[1] - xs.y, rsz = point[2] - xs.z;
						double vx = (vp.x + wp.y * rpz - wp.z * rpy) - (vs.x + ws.y * rsz - ws.z * rsy);
						double vy = (vp.y + wp.z * rpx - wp.x * rpz) - (vs.y + ws.z * rsx - ws.x * rsz);
						double vz = (vp.z + wp.x * rpy - wp.y * rpx) - (vs.z + ws.x * rsy - ws.y * rsx);
						sc.rotateToLocal(vx * h, vy * h, vz * h, d);
						if (partS.identity) {
							dl[0] = d[0];
							dl[1] = d[1];
							dl[2] = d[2];
						} else {
							partS.dirToPart(d[0], d[1], d[2], dl);
						}
						long key = pairKey(hull.key(sample), partPIndex, partSIndex, flipped);
						PairContact previous = pair.cache.previous.get(key);
						if (!cast.cast(shapes, sl[0], sl[1], sl[2], dl[0], dl[1], dl[2], previous == null ? null : previous.face)) {
							continue;
						}
						// Face sortante du bloc de S : pousse P hors de S.
						if (partS.identity) {
							sc.rotateToWorld(cast.face.getStepX(), cast.face.getStepY(), cast.face.getStepZ(), n);
						} else {
							partS.dirToBody(cast.face.getStepX(), cast.face.getStepY(), cast.face.getStepZ(), nBody);
							sc.rotateToWorld(nBody[0], nBody[1], nBody[2], n);
						}
						PairContact contact = pair.next();
						contact.key = key;
						contact.face = cast.face;
						contact.px = point[0];
						contact.py = point[1];
						contact.pz = point[2];
						contact.separation = cast.separation;
						if (!flipped) {
							contact.nx = n[0];
							contact.ny = n[1];
							contact.nz = n[2];
							contact.partA = partPIndex;
							contact.partB = partSIndex;
							contact.localAX = hull.x(sample);
							contact.localAY = hull.y(sample);
							contact.localAZ = hull.z(sample);
							contact.localBX = sl[0];
							contact.localBY = sl[1];
							contact.localBZ = sl[2];
						} else {
							contact.nx = -n[0];
							contact.ny = -n[1];
							contact.nz = -n[2];
							contact.partA = partSIndex;
							contact.partB = partPIndex;
							contact.localAX = sl[0];
							contact.localAY = sl[1];
							contact.localAZ = sl[2];
							contact.localBX = hull.x(sample);
							contact.localBY = hull.y(sample);
							contact.localBZ = hull.z(sample);
						}
					}
				}
			}
		}
	}

	/** Boîte monde élargie de {@code margin} → boîte englobante dans le repère de la partie de {@code body}. */
	private static void worldBoxToPart(CollisionBody body, CollisionBody.Part part, double[] world, double margin, double[] out) {
		double[] local = new double[3];
		double[] partLocal = new double[3];
		out[0] = out[1] = out[2] = Double.POSITIVE_INFINITY;
		out[3] = out[4] = out[5] = Double.NEGATIVE_INFINITY;
		for (int corner = 0; corner < 8; corner++) {
			double x = (corner & 1) == 0 ? world[0] - margin : world[3] + margin;
			double y = (corner & 2) == 0 ? world[1] - margin : world[4] + margin;
			double z = (corner & 4) == 0 ? world[2] - margin : world[5] + margin;
			body.toLocal(x, y, z, local);
			if (part.identity) {
				partLocal[0] = local[0];
				partLocal[1] = local[1];
				partLocal[2] = local[2];
			} else {
				part.toPart(local[0], local[1], local[2], partLocal);
			}
			out[0] = Math.min(out[0], partLocal[0]);
			out[1] = Math.min(out[1], partLocal[1]);
			out[2] = Math.min(out[2], partLocal[2]);
			out[3] = Math.max(out[3], partLocal[0]);
			out[4] = Math.max(out[4], partLocal[1]);
			out[5] = Math.max(out[5], partLocal[2]);
		}
	}
}
