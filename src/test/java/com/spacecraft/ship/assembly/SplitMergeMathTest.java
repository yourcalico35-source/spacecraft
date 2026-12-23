package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.dock.ClusterMass;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.MassProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Mécanique de la scission et de la fusion (P8_DESIGN §6, D8, D10), sans Minecraft en marche :
 * <ul>
 *   <li>répartition de la masse et des vitesses d'une scission ({@code ShipEntity#createFragment} : même repère, centre de
 *       masse de chaque morceau placé par la pose, {@code v' = v + ω×(x' − x)}, {@code ω' = ω}) : masses sommées, quantité
 *       de mouvement et moment cinétique conservés ;</li>
 *   <li>fusion : vitesses du vaisseau fusionné (formules de §5.3) qui conservent les deux ;</li>
 *   <li>détection d'alignement des blocs de fusion : rotation axiale à 5° près, faces opposées.</li>
 * </ul>
 */
class SplitMergeMathTest {
	private static final double EPS = 1.0e-9;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private record Body(MassProperties mass, Vector3d position, Quaterniond rotation, Vector3d velocity, Vector3d angular) {
		Vector3d center() {
			return mass.centerOfMass(new Vector3d());
		}

		/** Point local → monde : {@code x + R·(p − c)}. */
		Vector3d toWorld(Vector3d local) {
			return rotation.transform(new Vector3d(local).sub(center())).add(position);
		}

		Matrix3d inertiaWorld() {
			Matrix3d r = rotation.get(new Matrix3d());
			return new Matrix3d(r).mul(mass.inertiaAboutCenterOfMass(new Matrix3d())).mul(new Matrix3d(r).transpose());
		}

		Vector3d momentum() {
			return new Vector3d(velocity).mul(mass.mass());
		}

		/** Moment cinétique autour du point {@code about}. */
		Vector3d angularMomentum(Vector3d about) {
			Vector3d spin = inertiaWorld().transform(new Vector3d(angular));
			Vector3d orbital = new Vector3d(position).sub(about).cross(velocity).mul(mass.mass());
			return spin.add(orbital);
		}
	}

	/** Morceau d'une scission : repère local conservé, centre de masse placé par la pose du parent, vitesse de ce point. */
	private static Body fragment(Body parent, List<BlockPos> blocks, List<Double> masses) {
		MassProperties properties = new MassProperties();
		for (int i = 0; i < blocks.size(); i++) {
			properties.add(blocks.get(i).getX(), blocks.get(i).getY(), blocks.get(i).getZ(), masses.get(i));
		}
		Vector3d position = parent.toWorld(properties.centerOfMass(new Vector3d()));
		Vector3d lever = new Vector3d(position).sub(parent.position());
		Vector3d velocity = new Vector3d(parent.angular()).cross(lever).add(parent.velocity());
		return new Body(properties, position, new Quaterniond(parent.rotation()), velocity, new Vector3d(parent.angular()));
	}

	@Test
	void splitConservesMassMomentumAndAngularMomentum() {
		Random random = new Random(7);
		for (int trial = 0; trial < 50; trial++) {
			List<BlockPos> blocksA = new ArrayList<>();
			List<BlockPos> blocksB = new ArrayList<>();
			List<Double> massesA = new ArrayList<>();
			List<Double> massesB = new ArrayList<>();
			MassProperties whole = new MassProperties();
			for (int i = 0; i < 60; i++) {
				BlockPos pos = new BlockPos(random.nextInt(12) - 6, random.nextInt(6), random.nextInt(12) - 6);
				if (blocksA.contains(pos) || blocksB.contains(pos)) {
					continue;
				}
				double m = 200.0 + random.nextInt(4000);
				whole.add(pos.getX(), pos.getY(), pos.getZ(), m);
				if (pos.getX() < 0) {
					blocksA.add(pos);
					massesA.add(m);
				} else {
					blocksB.add(pos);
					massesB.add(m);
				}
			}
			Body parent = new Body(whole, new Vector3d(1000.5, 70.25, -2000.75),
				new Quaterniond().rotateXYZ(random.nextDouble(), random.nextDouble(), random.nextDouble()),
				new Vector3d(random.nextGaussian() * 10, random.nextGaussian() * 10, random.nextGaussian() * 10),
				new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()));
			Body a = fragment(parent, blocksA, massesA);
			Body b = fragment(parent, blocksB, massesB);
			assertEquals(parent.mass().mass(), a.mass().mass() + b.mass().mass(), EPS * parent.mass().mass(), "masses sommées");
			// Centre de masse du tout = barycentre des morceaux (monde).
			Vector3d barycenter = new Vector3d(a.position()).mul(a.mass().mass()).fma(b.mass().mass(), b.position()).div(parent.mass().mass());
			assertTrue(barycenter.distance(parent.position()) < 1.0e-6, "barycentre " + barycenter + " / " + parent.position());
			Vector3d p = a.momentum().add(b.momentum());
			assertTrue(p.distance(parent.momentum()) < 1.0e-6 * Math.max(1.0, parent.momentum().length()), "quantité de mouvement");
			Vector3d l = a.angularMomentum(parent.position()).add(b.angularMomentum(parent.position()));
			Vector3d l0 = parent.angularMomentum(parent.position());
			assertTrue(l.distance(l0) < 1.0e-6 * Math.max(1.0, l0.length()), "moment cinétique : " + l + " / " + l0);
		}
	}

	@Test
	void mergeVelocityConservesMomentum() {
		Random random = new Random(11);
		for (int trial = 0; trial < 30; trial++) {
			MassProperties massS = new MassProperties();
			MassProperties massA = new MassProperties();
			MassProperties merged = new MassProperties();
			AxisRotation rotation = AxisRotation.ALL.get(random.nextInt(24));
			BlockPos offset = new BlockPos(random.nextInt(9) - 4, random.nextInt(9) - 4, random.nextInt(9) + 10);
			LocalMapping mapping = new LocalMapping(rotation, offset);
			for (int i = 0; i < 30; i++) {
				int x = random.nextInt(5);
				int y = random.nextInt(5);
				int z = random.nextInt(5);
				double m = 500.0 + random.nextInt(2000);
				massS.add(x, y, z, m);
				merged.add(x, y, z, m);
				double ma = 300.0 + random.nextInt(2000);
				massA.add(x, y, z, ma);
				BlockPos image = mapping.apply(new BlockPos(x, y, z));
				merged.add(image.getX(), image.getY(), image.getZ(), ma);
			}
			Quaterniond qS = new Quaterniond().rotateXYZ(random.nextDouble(), random.nextDouble(), random.nextDouble());
			Quaterniond qA = new Quaterniond(qS).mul(rotation.toQuaternion());
			Body s = new Body(massS, new Vector3d(5.0, 64.0, 3.0), qS, new Vector3d(1.0, 0.0, -0.5), new Vector3d(0.0, 0.2, 0.0));
			// L'absorbé, dans sa pose recalée (exacte ici) : son centre de masse placé par l'application dans le repère de S.
			Vector3d centerAInS = new Vector3d();
			Vector3d centerA = massA.centerOfMass(new Vector3d());
			rotation.transform(centerA.x - 0.5, centerA.y - 0.5, centerA.z - 0.5, centerAInS).add(offset.getX() + 0.5, offset.getY() + 0.5,
				offset.getZ() + 0.5);
			Body a = new Body(massA, s.toWorld(centerAInS), qA, new Vector3d(-0.5, 0.1, 0.3), new Vector3d(0.05, -0.1, 0.0));
			ClusterMass.Composite composite = new ClusterMass.Composite(merged.mass(), merged.centerOfMass(new Vector3d()),
				merged.inertiaAboutCenterOfMass(new Matrix3d()));
			Vector3d center = s.toWorld(merged.centerOfMass(new Vector3d()));
			Vector3d velocity = new Vector3d();
			Vector3d angular = new Vector3d();
			List<ClusterMass.MemberMotion> motions = List.of(
				new ClusterMass.MemberMotion(massS.mass(), s.position(), s.rotation(), massS.inertiaAboutCenterOfMass(new Matrix3d()), s.velocity(), s.angular()),
				new ClusterMass.MemberMotion(massA.mass(), a.position(), a.rotation(), massA.inertiaAboutCenterOfMass(new Matrix3d()), a.velocity(), a.angular()));
			ClusterMass.formationVelocity(motions, composite, center, qS, velocity, angular);
			Body result = new Body(merged, center, qS, velocity, angular);
			Vector3d p0 = s.momentum().add(a.momentum());
			assertTrue(result.momentum().distance(p0) < 1.0e-6 * p0.length(), "quantité de mouvement");
			Vector3d l0 = s.angularMomentum(center).add(a.angularMomentum(center));
			assertTrue(result.angularMomentum(center).distance(l0) < 1.0e-6 * Math.max(1.0, l0.length()), "moment cinétique");
		}
	}

	@Test
	void mergeAlignmentWithinFiveDegrees() {
		Random random = new Random(3);
		for (int trial = 0; trial < 200; trial++) {
			Quaterniond qS = new Quaterniond().rotateXYZ(random.nextDouble() * 6, random.nextDouble() * 6, random.nextDouble() * 6);
			AxisRotation m = AxisRotation.ALL.get(random.nextInt(24));
			Direction facingS = Direction.values()[random.nextInt(6)];
			// Face avant de l'absorbé : celle que M envoie à l'opposé de celle du survivant.
			Direction facingA = null;
			for (Direction candidate : Direction.values()) {
				if (m.apply(candidate) == facingS.getOpposite()) {
					facingA = candidate;
				}
			}
			Vector3d axis = new Vector3d(random.nextGaussian(), random.nextGaussian(), random.nextGaussian()).normalize();
			Quaterniond small = new Quaterniond().fromAxisAngleRad(axis, Math.toRadians(4.0));
			Quaterniond qA = new Quaterniond(qS).mul(m.toQuaternion()).mul(small);
			assertSame(m, MergeService.alignment(qS, facingS, qA, facingA, Math.toRadians(5.0)), "à 4° : alignés");
			Quaterniond far = new Quaterniond(qS).mul(m.toQuaternion()).mul(new Quaterniond().fromAxisAngleRad(axis, Math.toRadians(15.0)));
			assertNull(MergeService.alignment(qS, facingS, far, facingA, Math.toRadians(5.0)), "à 15° : rien");
			Direction wrong = facingA.getOpposite();
			assertNull(MergeService.alignment(qS, facingS, qA, wrong, Math.toRadians(5.0)), "faces non opposées : rien");
			assertTrue(MergeService.angle(qA, new Quaterniond(qS).mul(m.toQuaternion())) < Math.toRadians(4.0) + 1.0e-9);
		}
	}
}
