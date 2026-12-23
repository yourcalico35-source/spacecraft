package com.spacecraft.ship.joint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.dock.ClusterMass;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Conservation du mouvement d'un groupe libre quand une articulation bouge (P9_DESIGN §5.4, étape L1.4) : une base et
 * un bras décentré sur un rotor, en apesanteur ; le rotor accélère puis tourne à vitesse constante pendant 200 ticks.
 * Le groupe est mené exactement comme par le service : recomposition qui garde le centre de masse monde, vitesse du centre
 * inchangée, vitesse angulaire du repère corrigée par le terme interne ; entre deux pas articulaires, rotation libre du
 * corps rigide (moment cinétique constant). Les sommes sont recalculées membre par membre, indépendamment.
 */
class JointMomentumTest {
	private static final double DT = ShipPhysics.TICK_SECONDS;

	/** Groupe : base (repère) et tête (bras de 6 blocs, centre de masse à 3 blocs de l'axe). */
	private static final class Group {
		final double baseMass = 4000.0;
		final double headMass = 1500.0;
		final Vector3d baseCenter = new Vector3d(0.5, 0.5, 0.5);
		final Vector3d headCenter = new Vector3d(3.0, 0.5, 0.5);
		final Matrix3d baseInertia = new Matrix3d().scaling(800.0, 900.0, 700.0);
		final Matrix3d headInertia = new Matrix3d().scaling(120.0, 4800.0, 4700.0);
		final JointAxis axis = JointAxis.spawn(JointKind.ROTOR, BlockPos.ZERO, Direction.UP);
		final LocalTransform zero = JointKinematics.spawnZero(new BlockPos(0, 1, 0), BlockPos.ZERO);
		final Vector3d center = new Vector3d(10.0, 20.0, 30.0);
		final Vector3d velocity = new Vector3d(0.3, -0.1, 0.2);
		final Quaterniond rotation = new Quaterniond().rotateXYZ(0.3, -0.2, 0.5);
		final Vector3d angularVelocity = new Vector3d(0.01, 0.02, -0.03);
		double theta;
		double rate;

		ClusterMass.Composite composite() {
			return ClusterMass.compose(List.of(new ClusterMass.Member(baseMass, baseCenter, baseInertia, LocalTransform.IDENTITY),
				new ClusterMass.Member(headMass, headCenter, headInertia, head())));
		}

		LocalTransform head() {
			return JointKinematics.headToBase(axis, zero, theta);
		}

		Matrix3d worldInertia(ClusterMass.Composite composite) {
			Matrix3d r = rotation.get(new Matrix3d());
			return new Matrix3d(r).mul(composite.inertia()).mul(new Matrix3d(r).transpose());
		}

		/** Membres (monde) : position, inertie monde, vitesse et spin internes. */
		List<JointMomentum.Member> members(ClusterMass.Composite composite) {
			Matrix3d r = rotation.get(new Matrix3d());
			Vector3d basePosition = new Vector3d(baseCenter).sub(composite.centerOfMass());
			rotation.transform(basePosition).add(center);
			Vector3d inFrame = head().apply(headCenter, new Vector3d());
			Vector3d headPosition = new Vector3d(inFrame).sub(composite.centerOfMass());
			rotation.transform(headPosition).add(center);
			Matrix3d headRotation = head().rotationMatrix(new Matrix3d());
			Matrix3d headLocal = new Matrix3d(headRotation).mul(headInertia).mul(new Matrix3d(headRotation).transpose());
			Vector3d u = JointKinematics.pointVelocity(axis, rate, inFrame, new Vector3d());
			rotation.transform(u);
			Vector3d spin = JointKinematics.angularVelocity(axis, rate, new Vector3d());
			rotation.transform(spin);
			return List.of(
				new JointMomentum.Member(baseMass, basePosition, new Matrix3d(r).mul(baseInertia).mul(new Matrix3d(r).transpose()), new Vector3d(),
					new Vector3d()),
				new JointMomentum.Member(headMass, headPosition, new Matrix3d(r).mul(headLocal).mul(new Matrix3d(r).transpose()), u, spin));
		}

		/** Quantité de mouvement et moment cinétique totaux, recalculés membre par membre (vitesses réelles). */
		Vector3d[] totals() {
			ClusterMass.Composite composite = composite();
			List<JointMomentum.Member> members = members(composite);
			double total = baseMass + headMass;
			Vector3d pInt = JointMomentum.internalMomentum(members, new Vector3d());
			Vector3d p = new Vector3d();
			Vector3d l = new Vector3d();
			for (JointMomentum.Member member : members) {
				Vector3d v = JointMomentum.memberVelocity(velocity, angularVelocity, center, member.position(), member.internalVelocity(), pInt, total,
					new Vector3d());
				p.fma(member.mass(), v);
				Vector3d spin = new Vector3d(angularVelocity).add(member.internalSpin());
				l.add(member.inertiaWorld().transform(spin, new Vector3d()));
				l.add(new Vector3d(member.position()).sub(center).cross(v).mul(member.mass()));
			}
			Vector3d com = new Vector3d();
			for (JointMomentum.Member member : members) {
				com.fma(member.mass() / total, member.position());
			}
			return new Vector3d[] {p, l, com};
		}

		/** Pas articulaire conservatif : nouvelle valeur et vitesse, centre de masse et v_c gardés, ω corrigée. */
		void jointStep(double newRate, boolean reaction) {
			ClusterMass.Composite before = composite();
			Matrix3d inertiaBefore = worldInertia(before);
			Vector3d internalBefore = JointMomentum.internalAngularMomentum(members(before), center, new Vector3d());
			rate = newRate;
			theta += rate * DT;
			ClusterMass.Composite after = composite();
			Vector3d internalAfter = JointMomentum.internalAngularMomentum(members(after), center, new Vector3d());
			if (reaction) {
				JointMomentum.angularVelocityAfter(inertiaBefore, angularVelocity, internalBefore, worldInertia(after), internalAfter, angularVelocity);
			}
		}

		/** Rotation libre du corps rigide pendant un tick, moment cinétique total constant. */
		void freeStep() {
			Vector3d momentum = totals()[1];
			center.fma(DT, velocity);
			// Plusieurs sous-pas : ω relu du moment cinétique (I monde change avec l'orientation).
			for (int i = 0; i < 16; i++) {
				ClusterMass.Composite composite = composite();
				Vector3d internal = JointMomentum.internalAngularMomentum(members(composite), center, new Vector3d());
				Matrix3d inverse = ShipPhysics.invertInertia(worldInertia(composite), new Matrix3d());
				inverse.transform(new Vector3d(momentum).sub(internal), angularVelocity);
				ShipPhysics.rotate(rotation, angularVelocity, DT / 16.0);
			}
			ClusterMass.Composite composite = composite();
			Vector3d internal = JointMomentum.internalAngularMomentum(members(composite), center, new Vector3d());
			ShipPhysics.invertInertia(worldInertia(composite), new Matrix3d()).transform(new Vector3d(momentum).sub(internal), angularVelocity);
		}
	}

	@Test
	void acceleratingRotorConservesMomentumAndAngularMomentum() {
		Group group = new Group();
		Vector3d[] initial = group.totals();
		double pScale = Math.max(1.0, initial[0].length());
		double lScale = Math.max(1.0, initial[1].length());
		double worstP = 0.0;
		double worstL = 0.0;
		double worstStep = 0.0;
		Vector3d expectedCom = new Vector3d(initial[2]);
		for (int tick = 0; tick < 200; tick++) {
			Vector3d[] before = group.totals();
			double rate = Math.min(Math.PI, 0.1 * (tick + 1));
			group.jointStep(rate, true);
			Vector3d[] after = group.totals();
			worstStep = Math.max(worstStep, after[1].distance(before[1]) / lScale);
			assertTrue(after[2].distance(before[2]) < 1.0e-9, "centre de masse inchangé par le pas articulaire, tick " + tick);
			group.freeStep();
			expectedCom.fma(DT, group.velocity);
			Vector3d[] now = group.totals();
			worstP = Math.max(worstP, now[0].distance(initial[0]) / pScale);
			worstL = Math.max(worstL, now[1].distance(initial[1]) / lScale);
		}
		assertTrue(worstStep < 1.0e-9, "L conservé par chaque pas articulaire : " + worstStep);
		assertTrue(worstP < 1.0e-9, "P conservée : " + worstP);
		assertTrue(worstL < 1.0e-6, "L conservé sur 200 ticks : " + worstL);
		assertTrue(group.totals()[2].distance(expectedCom) < 1.0e-6, "centre de masse en mouvement uniforme");
		assertEquals(Math.PI, group.rate, 0.0);
	}

	@Test
	void rotorOnAFreeHullCounterRotatesIt() {
		Group group = new Group();
		group.velocity.zero();
		group.angularVelocity.zero();
		Vector3d axisWorld = group.rotation.transform(new Vector3d(group.axis.axis()));
		for (int tick = 0; tick < 20; tick++) {
			group.jointStep(Math.PI, true);
			group.freeStep();
		}
		double spin = group.angularVelocity.dot(axisWorld);
		assertTrue(spin < -1.0e-3, "la coque contre-tourne : " + spin);
		Vector3d[] totals = group.totals();
		assertTrue(totals[1].length() < 1.0e-6, "moment cinétique total nul : " + totals[1].length());
		assertTrue(totals[0].length() < 1.0e-9, "quantité de mouvement nulle");
	}

	@Test
	void withoutReactionTorqueTheFrameSpinIsUnchanged() {
		Group group = new Group();
		group.angularVelocity.set(0.0, 0.0, 0.0);
		group.jointStep(Math.PI, false);
		assertEquals(0.0, group.angularVelocity.length(), 0.0, "réglage reactionTorque = faux : ω_c inchangée");
	}
}
