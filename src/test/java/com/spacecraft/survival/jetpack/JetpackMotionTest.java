package com.spacecraft.survival.jetpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.survival.orientation.BodyOrientation;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;

/**
 * Physique du jetpack (P5_DESIGN §6.1) : maintien en 1 g, freinage, montée, plafond de vitesse, zéro G sans
 * amortisseurs, amortisseurs relatifs à un repère en mouvement, plafond dans le plan commandé seulement. Orientation
 * libre (P6, point 7) : base du lacet explicite identique au bit près, poussée et amortisseurs dans la base du corps.
 */
class JetpackMotionTest {
	private static final JetpackMotion.Settings SETTINGS = new JetpackMotion.Settings(0.12, 2.0, 1.0);
	private static final Vec3 ONE_G = new Vec3(0.0, -0.08, 0.0);

	@Test
	void hoversInOneG() {
		JetpackMotion.Result result = JetpackMotion.step(Vec3.ZERO, ONE_G, JetpackMotion.Command.idle(true), 0.0F, SETTINGS);
		assertEquals(0.0, result.velocity().length(), 1.0e-12);
		assertEquals(0.08 / 0.12, result.throttle(), 1.0e-6);
	}

	/** Sens des touches seules : ni amortisseurs, ni gravité, ni vitesse du repère ; dans la base du corps s'il en a une. */
	@Test
	void commandedIsTheKeysAlone() {
		assertEquals(Vec3.ZERO, JetpackMotion.commanded(new JetpackMotion.Command(0, 0, 0, true, new Vec3(0.3, 0.0, -0.7)), 30.0F), "sans touche");
		Vec3 east = JetpackMotion.commanded(new JetpackMotion.Command(1, 0, 1, true), -90.0F);
		assertEquals(0.0, east.distanceTo(new Vec3(1.0, 1.0, 0.0)), 1.0e-6, "avant et haut, tourné vers l'est : " + east);
		JetpackMotion.Basis body = new JetpackMotion.Basis(new Vec3(0.0, 1.0, 0.0), new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 0.0, 1.0));
		Vec3 back = JetpackMotion.commanded(new JetpackMotion.Command(-1, 1, 0, false, Vec3.ZERO, body), 30.0F);
		assertEquals(0.0, back.distanceTo(new Vec3(1.0, -1.0, 0.0)), 1.0e-9, "arrière et gauche du corps : " + back);
	}

	@Test
	void dampenersBrakeAtFullThrustThenSettle() {
		Vec3 v = new Vec3(0.0, 0.0, 1.0);
		for (int tick = 1; tick <= 6; tick++) {
			Vec3 next = JetpackMotion.step(v, ONE_G, JetpackMotion.Command.idle(true), 0.0F, SETTINGS).velocity();
			assertEquals(v.z - 0.12, next.z, 1.0e-6, "décélération maximale au tick " + tick);
			assertEquals(0.0, next.y, 1.0e-9, "altitude tenue pendant le freinage");
			v = next;
		}
		// Fin de course proportionnelle (τ = 2 ticks : la vitesse est divisée par deux à chaque tick).
		for (int tick = 7; tick <= 13; tick++) {
			v = JetpackMotion.step(v, ONE_G, JetpackMotion.Command.idle(true), 0.0F, SETTINGS).velocity();
		}
		// Sous 0,003 bloc/tick, vanilla annule la vitesse (LivingEntity#aiStep) : arrêt en 13 ticks.
		assertTrue(v.length() < 0.003, "vitesse résiduelle après 13 ticks : " + v.length());
		assertTrue(v.z >= 0.0, "pas de dépassement (régulateur sans oscillation) : " + v.z);
	}

	@Test
	void climbsAtThrustMinusGravity() {
		Vec3 v = Vec3.ZERO;
		JetpackMotion.Command up = new JetpackMotion.Command(0, 0, 1, true);
		for (int tick = 1; tick <= 5; tick++) {
			JetpackMotion.Result result = JetpackMotion.step(v, ONE_G, up, 0.0F, SETTINGS);
			assertEquals(0.04 * tick, result.velocity().y, 1.0e-9);
			assertEquals(1.0, result.throttle(), 1.0e-6);
			v = result.velocity();
		}
	}

	@Test
	void thrustIsCappedAtMaxSpeedWhileHovering() {
		Vec3 v = Vec3.ZERO;
		JetpackMotion.Command forward = new JetpackMotion.Command(1, 0, 0, true);
		for (int tick = 0; tick < 40; tick++) {
			v = JetpackMotion.step(v, ONE_G, forward, 0.0F, SETTINGS).velocity();
		}
		// Lacet 0 : l'avant est +Z.
		assertEquals(1.0, v.z, 0.01);
		assertEquals(0.0, v.y, 1.0e-9, "la compensation de la gravité n'est pas rognée par le plafond");
		assertEquals(0.0, v.x, 1.0e-9);
	}

	@Test
	void largerMomentumIsKept() {
		JetpackMotion.Result result = JetpackMotion.step(new Vec3(0.0, 0.0, 3.0), Vec3.ZERO, new JetpackMotion.Command(1, 0, 0, true), 0.0F, SETTINGS);
		assertEquals(3.0, result.velocity().z, 1.0e-9, "élan supérieur au plafond conservé, la poussée ne l'augmente pas");
		JetpackMotion.Result braking = JetpackMotion.step(new Vec3(0.0, 0.0, 3.0), Vec3.ZERO, new JetpackMotion.Command(-1, 0, 0, true), 0.0F,
			SETTINGS);
		assertEquals(2.88, braking.velocity().z, 1.0e-9, "on peut toujours freiner");
	}

	@Test
	void velocityIsKeptInZeroGWithoutDampeners() {
		Vec3 v = new Vec3(0.3, -0.2, 0.1);
		for (int tick = 0; tick < 50; tick++) {
			JetpackMotion.Result result = JetpackMotion.step(v, Vec3.ZERO, JetpackMotion.Command.idle(false), 30.0F, SETTINGS);
			assertEquals(0.0F, result.throttle());
			v = result.velocity();
		}
		assertEquals(0.3, v.x, 1.0e-12);
		assertEquals(-0.2, v.y, 1.0e-12);
		assertEquals(0.1, v.z, 1.0e-12);
	}

	@Test
	void dampenersFollowTheReferenceFrame() {
		Vec3 reference = new Vec3(0.4, 0.0, -0.3);
		Vec3 v = Vec3.ZERO;
		JetpackMotion.Command idle = new JetpackMotion.Command(0, 0, 0, true, reference);
		for (int tick = 0; tick < 30; tick++) {
			v = JetpackMotion.step(v, Vec3.ZERO, idle, 0.0F, SETTINGS).velocity();
		}
		assertEquals(0.0, v.subtract(reference).length(), 1.0e-4, "vitesse ramenée à celle du repère : " + v);
	}

	@Test
	void axesFollowTheYawAndStrafeConvention() {
		// Lacet 90 : l'avant est −X, la gauche (+1, convention xxa) est +Z.
		Vec3 forward = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, new JetpackMotion.Command(1, 0, 0, false), 90.0F, SETTINGS).velocity();
		assertEquals(-0.12, forward.x, 1.0e-6);
		assertEquals(0.0, forward.z, 1.0e-6);
		Vec3 left = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, new JetpackMotion.Command(0, 1, 0, false), 90.0F, SETTINGS).velocity();
		assertEquals(0.0, left.x, 1.0e-6);
		assertEquals(0.12, left.z, 1.0e-6);
	}

	@Test
	void throttleSumsAxesUpToThree() {
		JetpackMotion.Result all = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, new JetpackMotion.Command(1, 1, 1, true), 0.0F, SETTINGS);
		assertEquals(3.0, all.throttle(), 1.0e-6);
		assertTrue(all.velocity().length() <= 1.0 + 1.0e-9);
	}

	// --- Orientation libre : base du corps (P6, point 7) --------------------------------------------

	private static JetpackMotion.Basis body(double yaw, double pitch, double roll) {
		return BodyOrientation.basis(BodyOrientation.fromLook(yaw, pitch, roll, new Quaterniond()));
	}

	private static JetpackMotion.Command withBasis(int forward, int strafe, int vertical, boolean dampeners, JetpackMotion.Basis basis) {
		return new JetpackMotion.Command(forward, strafe, vertical, dampeners, Vec3.ZERO, basis);
	}

	/**
	 * Références relevées avec le pas d'avant l'orientation libre (commit 3b26203, base du lacet calculée dans {@code step}) :
	 * lacet, indices de vitesse et de gravité, commande (avant, côté, vertical, amortisseurs), puis les bits des
	 * composantes de la vitesse obtenue et de la poussée ; 18 cas distincts.
	 */
	private static final Object[][] LEGACY = {
		{0.0F, 0, 0, 0, 0, 0, 1, 0x0000000000000000L, 0x0000000000000000L, 0x0000000000000000L, 0x00000000},
		{17.3F, 1, 0, 0, 1, 0, 0, 0x3FDA885B59999999L, 0xBFE6666666666666L, 0x3FF6F88C91EB851EL, 0x3F800000},
		{-95.0F, 2, 0, 1, 1, 1, 1, 0xBFFE412D85AE147BL, 0x3FC5C28F5C28F5C2L, 0x3FB1EB89A51EB854L, 0x40400000},
		{180.0F, 0, 1, -1, 1, -1, 0, 0xBFBEB851EB851EB7L, 0xBFC999999999999AL, 0x3FBEB851EB851EB9L, 0x40400000},
		{359.9F, 1, 1, 0, -1, 1, 1, 0x3FC703156FAB851FL, 0xBFE51EB851EB851EL, 0x3FF47BC6B3523D71L, 0x40400000},
		{123.456F, 2, 1, 1, 0, 0, 1, 0xBFFEF10BAC28F5C3L, 0x3F9999999999999CL, 0x3FB991B9851EB84BL, 0x3FBAAAAB},
		{0.0F, 1, 2, 1, 0, 0, 1, 0x3FC851EB851EB852L, 0xBFE3851EB851EB85L, 0x3FF6666666666666L, 0x400AAAAB},
		{17.3F, 2, 2, 0, 0, 0, 1, 0xBFFD6F9A0851EB85L, 0x3F9999999999999AL, 0x3FC20FD6D1EB851FL, 0x4002AAAB},
		{-95.0F, 0, 2, 0, 1, 0, 0, 0xBF3DE4CB851EB840L, 0xBF9EB851EB851EB8L, 0xBFB97BB047AE147BL, 0x3F800000},
		{180.0F, 1, 0, 1, 1, 1, 1, 0x3FC70A3D70A3D70AL, 0xBFE28F5C28F5C28FL, 0x3FF47AE147AE147BL, 0x40400000},
		{359.9F, 2, 0, -1, 1, -1, 0, 0xBFFE15604CEBD70AL, 0xBFB1EB851EB851EBL, 0x3FB46C9145BD70A5L, 0x40400000},
		{123.456F, 0, 0, 0, -1, 1, 1, 0x3FB0EF453D70A3D7L, 0x3FBEB851EB851EB8L, 0xBFB9A179AE147AE1L, 0x40000000},
		{0.0F, 2, 1, 0, -1, 1, 1, 0xBFFFFB2F6E13B83BL, 0x3FB5B91B62EB9549L, 0x3FB999999999999AL, 0x3FE66EED},
		{17.3F, 0, 1, 1, 0, 0, 1, 0xBFA244C570A3D70AL, 0x0000000000000000L, 0x3FBD54A099999999L, 0x3FD55556},
		{-95.0F, 1, 1, 0, 0, 0, 1, 0x3FC9C8F23D4C06BAL, 0xBFE51EB851EB851EL, 0x3FF49C4FF2782FACL, 0x402F2A5F},
		{180.0F, 2, 2, 0, 1, 0, 0, 0xBFFFFFFFFFFFFFFFL, 0x3F947AE147AE147CL, 0x3FCC28F5C28F5C29L, 0x3DAAAAAB},
		{359.9F, 0, 2, 1, 1, 1, 1, 0x3FC0AAFF0B35C28FL, 0x3FB70A3D70A3D70AL, 0x3FC1E459C1970A3DL, 0x40400000},
		{123.456F, 1, 2, -1, 1, -1, 0, 0x3FD3260804861622L, 0xBFE7A8D4C697F563L, 0x3FF613A21C128A5CL, 0x3F1156D1},
	};
	private static final Vec3[] LEGACY_VELOCITIES = {Vec3.ZERO, new Vec3(0.3, -0.7, 1.4), new Vec3(-2.0, 0.05, 0.2)};
	private static final Vec3[] LEGACY_GRAVITIES = {Vec3.ZERO, new Vec3(0.0, -0.08, 0.0), new Vec3(0.01, -0.03, 0.02)};

	@Test
	void yawBasisMatchesThePreviousCodeBitForBit() {
		for (Object[] row : LEGACY) {
			float yaw = (Float) row[0];
			Vec3 v = LEGACY_VELOCITIES[(Integer) row[1]];
			Vec3 g = LEGACY_GRAVITIES[(Integer) row[2]];
			int forward = (Integer) row[3];
			int strafe = (Integer) row[4];
			int vertical = (Integer) row[5];
			boolean dampeners = (Integer) row[6] == 1;
			Vec3 expected = new Vec3(Double.longBitsToDouble((Long) row[7]), Double.longBitsToDouble((Long) row[8]),
				Double.longBitsToDouble((Long) row[9]));
			float expectedThrottle = Float.intBitsToFloat((Integer) row[10]);
			String at = "lacet " + yaw + ", commande " + forward + "/" + strafe + "/" + vertical;
			// Sans base (chemin de tous les appelants hors vol libre) et avec la base du lacet explicite.
			for (JetpackMotion.Command command : new JetpackMotion.Command[] {
				new JetpackMotion.Command(forward, strafe, vertical, dampeners),
				new JetpackMotion.Command(forward, strafe, vertical, dampeners, Vec3.ZERO, JetpackMotion.Basis.ofYaw(yaw))}) {
				JetpackMotion.Result result = JetpackMotion.step(v, g, command, yaw, SETTINGS);
				assertEquals(expected, result.velocity(), "vitesse identique au bit près (" + at + ")");
				assertEquals(Float.floatToRawIntBits(expectedThrottle), Float.floatToRawIntBits(result.throttle()), "poussée (" + at + ")");
			}
		}
	}

	@Test
	void upsideDownInZeroGUpPushesTowardsTheWorldFloor() {
		JetpackMotion.Basis upsideDown = body(0.0, 0.0, 180.0);
		Vec3 up = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, withBasis(0, 0, 1, true, upsideDown), 0.0F, SETTINGS).velocity();
		assertEquals(-0.12, up.y, 1.0e-9, "Espace tête en bas : vers le bas du monde");
		assertEquals(0.0, up.x, 1.0e-9);
		assertEquals(0.0, up.z, 1.0e-9);
		Vec3 forward = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, withBasis(1, 0, 0, true, upsideDown), 0.0F, SETTINGS).velocity();
		assertEquals(0.12, forward.z, 1.0e-9, "avancer : selon l'avant du corps (+Z au lacet 0)");
		Vec3 leftward = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, withBasis(0, 1, 0, true, upsideDown), 0.0F, SETTINGS).velocity();
		assertEquals(-0.12, leftward.x, 1.0e-9, "gauche du corps tête en bas = droite du monde");
		// Regard vers le haut (tangage −90) : avancer monte.
		Vec3 climbing = JetpackMotion.step(Vec3.ZERO, Vec3.ZERO, withBasis(1, 0, 0, true, body(0.0, -90.0, 0.0)), 0.0F, SETTINGS).velocity();
		assertEquals(0.12, climbing.y, 1.0e-9, "avant vertical");
	}

	@Test
	void dampenersHoldOnRotatedAxesAndPayAtLeastTheFloor() {
		Vec3 weak = new Vec3(0.0, -0.004, 0.0);
		for (double[] look : new double[][] {{0.0, 0.0, 90.0}, {30.0, 45.0, 60.0}, {-120.0, -80.0, 170.0}}) {
			JetpackMotion.Basis basis = body(look[0], look[1], look[2]);
			Vec3 v = Vec3.ZERO;
			float throttle = 0.0F;
			for (int tick = 0; tick < 20; tick++) {
				JetpackMotion.Result result = JetpackMotion.step(v, weak, withBasis(0, 0, 0, true, basis), 0.0F, SETTINGS);
				v = result.velocity();
				throttle = result.throttle();
			}
			assertEquals(0.0, v.length(), 1.0e-12, "équilibre des amortisseurs, base tournée");
			assertTrue(throttle >= 0.004 / 0.12 - 1.0e-6, "poussée ≥ g/A sur les axes tournés : " + throttle);
		}
		JetpackMotion.Result rolled = JetpackMotion.step(Vec3.ZERO, weak, withBasis(0, 0, 0, true, body(0.0, 0.0, 90.0)), 0.0F, SETTINGS);
		assertEquals(0.004 / 0.12, rolled.throttle(), 1.0e-6, "roulis 90° : la gravité porte sur un seul axe (la gauche)");
	}

	@Test
	void maxSpeedCapHoldsOnARotatedBasis() {
		JetpackMotion.Basis basis = body(30.0, 45.0, 60.0);
		Vec3 v = Vec3.ZERO;
		for (int tick = 0; tick < 40; tick++) {
			v = JetpackMotion.step(v, Vec3.ZERO, withBasis(1, 0, 0, true, basis), 0.0F, SETTINGS).velocity();
		}
		assertEquals(1.0, v.length(), 0.01, "Vmax");
		assertEquals(1.0, v.normalize().dot(basis.forward()), 1.0e-9, "selon l'avant du corps");
	}
}
