package com.spacecraft.ship.collision;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipPhysics;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;

/**
 * Copie figée du cœur de {@link ContactSolver} tel qu'il était avant le lot A de P8 (une seule méthode {@code resolve},
 * pseudo-vitesses en variables locales), pour le test de parité bit à bit des briques ({@code ContactSolverParityTest},
 * critère A3). Ne pas modifier : c'est la référence.
 *
 * <p>Seules retouches depuis, celles du correctif des vitesses emballées de la 0.2.0, faites comme dans
 * {@link ContactSolver#prepare} : le rebond d'un contact est tiré de sa vitesse d'approche au début du sous-pas
 * ({@link CollisionBody#approachVelocity}, figée ici aussi à la fin de chaque résolution), et l'échelle des impulsions reprises
 * est plafonnée à 1 ({@link ContactSolver#warmStartRatio}). Ces changements sont voulus des deux côtés ; la parité continue de
 * garantir que les briques et le solveur d'îlot calculent la même chose que la méthode monobloc.
 */
final class LegacyContactSolver {
	private LegacyContactSolver() {
	}

	static void resolve(CollisionBody body, double h) {
		body.refreshPose();
		WorldContactGenerator.generate(body, h);
		int count = body.contactCount;
		boolean supported = false;
		if (count > 0 && (body.inverseMass > 0.0 || !isZero(body.inverseInertiaLocal))) {
			prepare(body, h);
			solveVelocities(body);
			correctPositions(body, h);
			for (int i = 0; i < count; i++) {
				Contact contact = body.contact(i);
				if (contact.lambdaN > 0.0) {
					supported = true;
					if (contact.approach > ContactSolver.IMPACT_SPEED) {
						body.recordImpact(contact);
					}
				}
			}
		}
		body.supported = supported;
		body.finishSubstep(h);
		body.snapshotApproach();
	}

	private static void prepare(CollisionBody body, double h) {
		// Vitesses du début du sous-pas, avant ses forces et tout démarrage à chaud.
		Vector3d v = body.approachVelocity;
		Vector3d w = body.approachAngularVelocity;
		Vector3d x = body.state.position;
		double ratio = ContactSolver.warmStartRatio(h, body.previousStep);
		for (int i = 0; i < body.contactCount; i++) {
			Contact c = body.contact(i);
			c.rx = c.px - x.x;
			c.ry = c.py - x.y;
			c.rz = c.pz - x.z;
			tangents(c);
			c.rnX = c.ry * c.nz - c.rz * c.ny;
			c.rnY = c.rz * c.nx - c.rx * c.nz;
			c.rnZ = c.rx * c.ny - c.ry * c.nx;
			c.rt1X = c.ry * c.t1z - c.rz * c.t1y;
			c.rt1Y = c.rz * c.t1x - c.rx * c.t1z;
			c.rt1Z = c.rx * c.t1y - c.ry * c.t1x;
			c.rt2X = c.ry * c.t2z - c.rz * c.t2y;
			c.rt2Y = c.rz * c.t2x - c.rx * c.t2z;
			c.rt2Z = c.rx * c.t2y - c.ry * c.t2x;
			Matrix3d inv = body.inverseInertiaWorld;
			c.anX = inv.m00 * c.rnX + inv.m10 * c.rnY + inv.m20 * c.rnZ;
			c.anY = inv.m01 * c.rnX + inv.m11 * c.rnY + inv.m21 * c.rnZ;
			c.anZ = inv.m02 * c.rnX + inv.m12 * c.rnY + inv.m22 * c.rnZ;
			c.at1X = inv.m00 * c.rt1X + inv.m10 * c.rt1Y + inv.m20 * c.rt1Z;
			c.at1Y = inv.m01 * c.rt1X + inv.m11 * c.rt1Y + inv.m21 * c.rt1Z;
			c.at1Z = inv.m02 * c.rt1X + inv.m12 * c.rt1Y + inv.m22 * c.rt1Z;
			c.at2X = inv.m00 * c.rt2X + inv.m10 * c.rt2Y + inv.m20 * c.rt2Z;
			c.at2Y = inv.m01 * c.rt2X + inv.m11 * c.rt2Y + inv.m21 * c.rt2Z;
			c.at2Z = inv.m02 * c.rt2X + inv.m12 * c.rt2Y + inv.m22 * c.rt2Z;
			c.massN = inverse(body.inverseMass + c.rnX * c.anX + c.rnY * c.anY + c.rnZ * c.anZ);
			c.massT1 = inverse(body.inverseMass + c.rt1X * c.at1X + c.rt1Y * c.at1Y + c.rt1Z * c.at1Z);
			c.massT2 = inverse(body.inverseMass + c.rt2X * c.at2X + c.rt2Y * c.at2Y + c.rt2Z * c.at2Z);

			double vn = (v.x + w.y * c.rz - w.z * c.ry) * c.nx + (v.y + w.z * c.rx - w.x * c.rz) * c.ny + (v.z + w.x * c.ry - w.y * c.rx) * c.nz;
			c.approach = -vn;
			if (c.separation > 0.0) {
				c.bias = -c.separation / h;
			} else {
				c.bias = ContactSolver.restitutionBias(c.approach);
			}

			c.lambdaN = 0.0;
			c.lambdaT1 = 0.0;
			c.lambdaT2 = 0.0;
			c.lambdaP = 0.0;
			Contact old = body.previous.get(c.key);
			if (old != null && old.face == c.face) {
				c.lambdaN = old.lambdaN * ratio;
				double tx = (old.lambdaT1 * old.t1x + old.lambdaT2 * old.t2x) * ratio;
				double ty = (old.lambdaT1 * old.t1y + old.lambdaT2 * old.t2y) * ratio;
				double tz = (old.lambdaT1 * old.t1z + old.lambdaT2 * old.t2z) * ratio;
				c.lambdaT1 = tx * c.t1x + ty * c.t1y + tz * c.t1z;
				c.lambdaT2 = tx * c.t2x + ty * c.t2y + tz * c.t2z;
				apply(body, c, c.lambdaN, c.lambdaT1, c.lambdaT2);
			}
		}
	}

	private static void solveVelocities(CollisionBody body) {
		Vector3d v = body.state.velocity;
		Vector3d w = body.state.angularVelocity;
		for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
			for (int i = 0; i < body.contactCount; i++) {
				Contact c = body.contact(i);
				double vpx = v.x + w.y * c.rz - w.z * c.ry;
				double vpy = v.y + w.z * c.rx - w.x * c.rz;
				double vpz = v.z + w.x * c.ry - w.y * c.rx;
				double vn = vpx * c.nx + vpy * c.ny + vpz * c.nz;
				double lambda = Math.max(c.lambdaN + (c.bias - vn) * c.massN, 0.0);
				double dn = lambda - c.lambdaN;
				c.lambdaN = lambda;

				double dvx = vpx + body.inverseMass * dn * c.nx + (dn * c.anY * c.rz - dn * c.anZ * c.ry);
				double dvy = vpy + body.inverseMass * dn * c.ny + (dn * c.anZ * c.rx - dn * c.anX * c.rz);
				double dvz = vpz + body.inverseMass * dn * c.nz + (dn * c.anX * c.ry - dn * c.anY * c.rx);
				double vt1 = dvx * c.t1x + dvy * c.t1y + dvz * c.t1z;
				double vt2 = dvx * c.t2x + dvy * c.t2y + dvz * c.t2z;
				double t1 = c.lambdaT1 - vt1 * c.massT1;
				double t2 = c.lambdaT2 - vt2 * c.massT2;
				double limit = ContactSolver.FRICTION * c.lambdaN;
				double magnitude = Math.sqrt(t1 * t1 + t2 * t2);
				if (magnitude > limit) {
					double scale = magnitude > 0.0 ? limit / magnitude : 0.0;
					t1 *= scale;
					t2 *= scale;
				}
				double d1 = t1 - c.lambdaT1;
				double d2 = t2 - c.lambdaT2;
				c.lambdaT1 = t1;
				c.lambdaT2 = t2;
				apply(body, c, dn, d1, d2);
			}
		}
	}

	private static void correctPositions(CollisionBody body, double h) {
		boolean any = false;
		for (int i = 0; i < body.contactCount; i++) {
			any |= body.contact(i).separation < -ContactSolver.SLOP;
		}
		if (!any) {
			return;
		}
		double vx = 0, vy = 0, vz = 0;
		double wx = 0, wy = 0, wz = 0;
		for (int iteration = 0; iteration < ContactSolver.ITERATIONS; iteration++) {
			for (int i = 0; i < body.contactCount; i++) {
				Contact c = body.contact(i);
				if (c.separation >= -ContactSolver.SLOP) {
					continue;
				}
				double target = ContactSolver.BAUMGARTE * (-c.separation - ContactSolver.SLOP) / h;
				double vn = (vx + wy * c.rz - wz * c.ry) * c.nx + (vy + wz * c.rx - wx * c.rz) * c.ny + (vz + wx * c.ry - wy * c.rx) * c.nz;
				double lambda = Math.max(c.lambdaP + (target - vn) * c.massN, 0.0);
				double dp = lambda - c.lambdaP;
				c.lambdaP = lambda;
				vx += body.inverseMass * dp * c.nx;
				vy += body.inverseMass * dp * c.ny;
				vz += body.inverseMass * dp * c.nz;
				wx += dp * c.anX;
				wy += dp * c.anY;
				wz += dp * c.anZ;
			}
		}
		RigidBodyState state = body.state;
		state.position.add(vx * h, vy * h, vz * h);
		ShipPhysics.rotate(state.rotation, new Vector3d(wx, wy, wz), h);
	}

	private static void apply(CollisionBody body, Contact c, double dn, double d1, double d2) {
		double im = body.inverseMass;
		body.state.velocity.add(
			im * (dn * c.nx + d1 * c.t1x + d2 * c.t2x),
			im * (dn * c.ny + d1 * c.t1y + d2 * c.t2y),
			im * (dn * c.nz + d1 * c.t1z + d2 * c.t2z));
		body.state.angularVelocity.add(
			dn * c.anX + d1 * c.at1X + d2 * c.at2X,
			dn * c.anY + d1 * c.at1Y + d2 * c.at2Y,
			dn * c.anZ + d1 * c.at1Z + d2 * c.at2Z);
	}

	private static void tangents(Contact c) {
		double ax, ay, az;
		if (Math.abs(c.nx) < 0.6) {
			ax = 0;
			ay = c.nz;
			az = -c.ny;
		} else {
			ax = -c.nz;
			ay = 0;
			az = c.nx;
		}
		double length = Math.sqrt(ax * ax + ay * ay + az * az);
		c.t1x = ax / length;
		c.t1y = ay / length;
		c.t1z = az / length;
		c.t2x = c.ny * c.t1z - c.nz * c.t1y;
		c.t2y = c.nz * c.t1x - c.nx * c.t1z;
		c.t2z = c.nx * c.t1y - c.ny * c.t1x;
	}

	private static double inverse(double k) {
		return k > 1.0e-12 ? 1.0 / k : 0.0;
	}

	private static boolean isZero(Matrix3dc m) {
		return m.m00() == 0 && m.m11() == 0 && m.m22() == 0 && m.m01() == 0 && m.m02() == 0 && m.m12() == 0;
	}
}
