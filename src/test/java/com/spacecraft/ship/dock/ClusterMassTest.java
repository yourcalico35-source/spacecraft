package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.MassProperties;
import com.spacecraft.ship.physics.RigidBodyState;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Masse d'un groupe amarré (P8_DESIGN §5.3, étape B5) : masse, centre de masse et inertie composés égaux à ceux du
 * stockage fusionné (lien axial) ; la formation conserve la quantité de mouvement et le moment cinétique ; la dérivation
 * des membres est exacte (un bloc d'un membre est au même point monde par sa pose dérivée et par celle du repère).
 */
class ClusterMassTest {
	private static final double EPS = 1.0e-9;

	private record Blocks(List<BlockPos> positions, List<Double> masses) {
		MassProperties properties() {
			MassProperties properties = new MassProperties();
			for (int i = 0; i < positions.size(); i++) {
				BlockPos p = positions.get(i);
				properties.add(p.getX(), p.getY(), p.getZ(), masses.get(i));
			}
			return properties;
		}
	}

	private static Blocks randomBlocks(Random random, int count, int spread) {
		List<BlockPos> positions = new ArrayList<>();
		List<Double> masses = new ArrayList<>();
		while (positions.size() < count) {
			BlockPos p = new BlockPos(random.nextInt(spread) - spread / 2, random.nextInt(spread), random.nextInt(spread) - spread / 2);
			if (!positions.contains(p)) {
				positions.add(p);
				masses.add(300.0 + random.nextInt(3000));
			}
		}
		return new Blocks(positions, masses);
	}

	private static ClusterMass.Member member(MassProperties properties, LocalTransform transform) {
		return new ClusterMass.Member(properties.mass(), properties.centerOfMass(new Vector3d()), properties.inertiaAboutCenterOfMass(new Matrix3d()),
			transform);
	}

	@Test
	void compositeEqualsFusedStorage() {
		Random random = new Random(42);
		for (int trial = 0; trial < 24; trial++) {
			Blocks a = randomBlocks(random, 40, 8);
			Blocks b = randomBlocks(random, 30, 6);
			LocalMapping mapping = new LocalMapping(AxisRotation.ALL.get(trial), new BlockPos(20 + trial, -3, 7));
			LocalTransform transform = DockLink.continuous(mapping);
			MassProperties fused = a.properties();
			for (int i = 0; i < b.positions().size(); i++) {
				BlockPos mapped = mapping.apply(b.positions().get(i));
				fused.add(mapped.getX(), mapped.getY(), mapped.getZ(), b.masses().get(i));
			}
			ClusterMass.Composite composite = ClusterMass.compose(List.of(member(a.properties(), LocalTransform.IDENTITY),
				member(b.properties(), transform)));
			assertEquals(fused.mass(), composite.mass(), EPS * fused.mass());
			assertEquals(0.0, fused.centerOfMass(new Vector3d()).distance(composite.centerOfMass()), EPS);
			Matrix3d expected = fused.inertiaAboutCenterOfMass(new Matrix3d());
			Matrix3d actual = composite.inertia();
			double scale = Math.abs(expected.m00) + Math.abs(expected.m11) + Math.abs(expected.m22);
			for (int c = 0; c < 3; c++) {
				for (int r = 0; r < 3; r++) {
					assertEquals(expected.get(c, r), actual.get(c, r), 1.0e-9 * scale, "inertie (" + c + ", " + r + "), rotation " + trial);
				}
			}
		}
	}

	@Test
	void formationConservesMomentumAndDerivationIsExact() {
		Random random = new Random(7);
		Blocks frameBlocks = randomBlocks(random, 30, 7);
		Blocks childBlocks = randomBlocks(random, 20, 5);
		MassProperties frame = frameBlocks.properties();
		MassProperties child = childBlocks.properties();
		LocalTransform childToFrame = new LocalTransform(new Quaterniond().rotationXYZ(0.3, -1.1, 0.4), new Vector3d(6.5, 1.25, -2.0));
		List<ClusterMass.Member> members = List.of(member(frame, LocalTransform.IDENTITY), member(child, childToFrame));
		ClusterMass.Composite composite = ClusterMass.compose(members);

		// Pose du repère ; poses rigides des membres dérivées d'un état quelconque du groupe.
		Quaterniond frameRotation = new Quaterniond().rotationXYZ(0.2, 0.7, -0.5);
		Vector3d framePosition = new Vector3d(100.0, 64.0, -30.0);
		Vector3d groupCenter = ClusterMass.centerWorld(framePosition, frameRotation, frame.centerOfMass(new Vector3d()), composite.centerOfMass(),
			new Vector3d());
		RigidBodyState group = new RigidBodyState();
		group.position.set(groupCenter);
		group.rotation.set(frameRotation);
		RigidBodyState frameState = ClusterMass.deriveMember(group, composite.centerOfMass(), frame.centerOfMass(new Vector3d()), LocalTransform.IDENTITY,
			new RigidBodyState());
		RigidBodyState childState = ClusterMass.deriveMember(group, composite.centerOfMass(), child.centerOfMass(new Vector3d()), childToFrame,
			new RigidBodyState());
		assertEquals(0.0, frameState.position.distance(framePosition), EPS, "le repère garde sa pose");

		// Vitesses indépendantes avant le verrouillage.
		Vector3d v1 = new Vector3d(3.0, -1.0, 0.5);
		Vector3d w1 = new Vector3d(0.1, 0.2, -0.05);
		Vector3d v2 = new Vector3d(-2.0, 4.0, 1.0);
		Vector3d w2 = new Vector3d(-0.3, 0.0, 0.25);
		List<ClusterMass.MemberMotion> motions = List.of(
			new ClusterMass.MemberMotion(frame.mass(), frameState.position, frameState.rotation, frame.inertiaAboutCenterOfMass(new Matrix3d()), v1, w1),
			new ClusterMass.MemberMotion(child.mass(), childState.position, childState.rotation, child.inertiaAboutCenterOfMass(new Matrix3d()), v2, w2));
		Vector3d momentumBefore = new Vector3d(v1).mul(frame.mass()).add(new Vector3d(v2).mul(child.mass()));
		Vector3d angularBefore = angularMomentum(motions, groupCenter);

		ClusterMass.formationVelocity(motions, composite, groupCenter, frameRotation, group.velocity, group.angularVelocity);
		RigidBodyState frameAfter = ClusterMass.deriveMember(group, composite.centerOfMass(), frame.centerOfMass(new Vector3d()), LocalTransform.IDENTITY,
			new RigidBodyState());
		RigidBodyState childAfter = ClusterMass.deriveMember(group, composite.centerOfMass(), child.centerOfMass(new Vector3d()), childToFrame,
			new RigidBodyState());
		List<ClusterMass.MemberMotion> after = List.of(
			new ClusterMass.MemberMotion(frame.mass(), frameAfter.position, frameAfter.rotation, frame.inertiaAboutCenterOfMass(new Matrix3d()),
				frameAfter.velocity, frameAfter.angularVelocity),
			new ClusterMass.MemberMotion(child.mass(), childAfter.position, childAfter.rotation, child.inertiaAboutCenterOfMass(new Matrix3d()),
				childAfter.velocity, childAfter.angularVelocity));
		Vector3d momentumAfter = new Vector3d(frameAfter.velocity).mul(frame.mass()).add(new Vector3d(childAfter.velocity).mul(child.mass()));
		assertEquals(0.0, momentumAfter.distance(momentumBefore), 1.0e-9 * momentumBefore.length(), "quantité de mouvement");
		Vector3d angularAfter = angularMomentum(after, groupCenter);
		assertEquals(0.0, angularAfter.distance(angularBefore), 1.0e-9 * angularBefore.length(), "moment cinétique");

		// Dérivation exacte : un coin d'un bloc de l'enfant, par sa pose dérivée et par la pose du repère ∘ T.
		ShipTransform framePose = new ShipTransform(frameAfter.position, frameAfter.rotation, frame.centerOfMass(new Vector3d()));
		ShipTransform childPose = new ShipTransform(childAfter.position, childAfter.rotation, child.centerOfMass(new Vector3d()));
		for (BlockPos p : childBlocks.positions()) {
			Vector3d corner = new Vector3d(p.getX() + 1.0, p.getY(), p.getZ() + 1.0);
			Vector3d viaChild = childPose.localToWorld(corner, new Vector3d());
			Vector3d viaFrame = framePose.localToWorld(childToFrame.apply(corner, new Vector3d()), new Vector3d());
			assertEquals(0.0, viaChild.distance(viaFrame), 1.0e-9);
		}
	}

	private static Vector3d angularMomentum(List<ClusterMass.MemberMotion> motions, Vector3d center) {
		Vector3d total = new Vector3d();
		Matrix3d rotation = new Matrix3d();
		for (ClusterMass.MemberMotion motion : motions) {
			motion.rotation().get(rotation);
			Matrix3d world = new Matrix3d(rotation).mul(motion.inertiaLocal()).mul(new Matrix3d(rotation).transpose());
			total.add(world.transform(motion.angularVelocity(), new Vector3d()));
			total.add(new Vector3d(motion.position()).sub(center).cross(motion.velocity()).mul(motion.mass()));
		}
		return total;
	}
}
