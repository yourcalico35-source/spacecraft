package com.spacecraft.survival.orientation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.survival.SuitSettings;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.junit.jupiter.api.Test;

/**
 * Machine d'états de l'orientation libre (P6, point 7), sans Minecraft : entrée, roulis à 90°/s, durée d'image bornée,
 * redressement (avant gardé, roulis < 0,5° en 20 ticks au plus, corps debout en 10 ticks), reprise sans saut, sortie
 * immédiate, regard imposé de l'extérieur, changement de repère ; pôle avec le corps en partie debout (tangage tenu sous
 * 89°, modèle continu), corps entier sans butée.
 */
class OrientationControllerTest {
	private static OrientationController free(double yaw, double pitch, double roll) {
		OrientationController controller = new OrientationController();
		controller.reset(yaw, pitch);
		controller.tick(true, false);
		controller.orient(yaw, pitch, roll);
		return controller;
	}

	private static void assertSameRotation(Quaterniondc expected, Quaterniondc actual, double tolerance, String message) {
		double dot = Math.abs(expected.dot(actual));
		assertTrue(1.0 - dot <= tolerance, message + " : " + expected + " / " + actual);
	}

	@Test
	void entersFreeAndRampsTheBodyInTenTicks() {
		OrientationController controller = new OrientationController();
		controller.reset(10.0, 20.0);
		assertFalse(controller.turn(5.0, 5.0), "souris vanilla hors vol libre");
		controller.tick(true, false);
		assertTrue(controller.isFree());
		assertEquals(1.0, controller.headShare(), 0.0, "part de tête encore entière à l'entrée");
		for (int tick = 1; tick <= 10; tick++) {
			controller.frame(1.0, 0);
			controller.tick(true, false);
		}
		assertEquals(0.0, controller.headShare(), 1.0e-12, "corps entier en 10 ticks");
		assertTrue(controller.turn(5.0, 0.0), "souris dans le repère du corps");
	}

	@Test
	void rollIntegratesAtNinetyDegreesPerSecondWithBoundedFrames() {
		OrientationController controller = free(0.0, 0.0, 0.0);
		for (int i = 0; i < 40; i++) {
			controller.frame(0.5, 1);
		}
		assertEquals(90.0, controller.deriveAngles().roll(), 1.0e-9, "20 ticks de roulis à gauche : 90°");
		controller.frame(10.0, -1);
		assertEquals(90.0 - 2.0 * SuitSettings.rollDegreesPerTick, controller.deriveAngles().roll(), 1.0e-9, "image bornée à 2 ticks");
		controller.frame(-1.0, -1);
		assertEquals(81.0, controller.deriveAngles().roll(), 1.0e-9, "durée négative ignorée");
	}

	@Test
	void rightingRemovesTheRollKeepsTheForwardAndStandsTheBodyUp() {
		OrientationController controller = free(40.0, 30.0, 180.0);
		for (int i = 0; i < 10; i++) {
			controller.frame(1.0, 0);
		}
		Vec3 forward = BodyOrientation.forward(controller.orientation());
		Quaterniond target = BodyOrientation.fromLook(40.0, 30.0, 0.0, new Quaterniond());
		controller.tick(false, false);
		assertEquals(OrientationController.Mode.RIGHTING, controller.mode());
		int ticks = 0;
		int rightedAt = -1;
		double headAfterTen = -1.0;
		while (controller.isActive()) {
			// Roulis à gauche tenu : sans effet pendant le redressement.
			controller.frame(1.0, 1);
			ticks++;
			assertTrue(BodyOrientation.forward(controller.orientation()).distanceTo(forward) < 1.0e-6, "avant gardé au tick " + ticks);
			if (ticks == 10) {
				headAfterTen = controller.headShare();
			}
			if (rightedAt < 0 && BodyOrientation.angle(controller.orientation(), target) < 0.5) {
				rightedAt = ticks;
			}
			controller.tick(false, false);
			assertTrue(ticks <= 20, "redressement trop long");
		}
		assertTrue(rightedAt > 0 && rightedAt <= 20, "roulis sous 0,5° en " + rightedAt + " ticks");
		assertEquals(1.0, headAfterTen, 1.0e-12, "corps debout en 10 ticks");
		assertTrue(BodyOrientation.angle(controller.orientation(), target) < 1.0e-9, "orientation finale debout");
		// Corps final debout : rotation du modèle rotY(π − lacet) (donnée de rendu rotY(−lacet) après le demi-tour vanilla).
		Quaterniond body = controller.modelBody(new Quaterniond());
		assertSameRotation(new Quaterniond().rotationY(Math.PI - Math.toRadians(40.0)), body, 1.0e-12, "corps debout");
		assertSameRotation(new Quaterniond().rotationY(-Math.toRadians(40.0)), body.mul(new Quaterniond().rotationY(Math.PI)), 1.0e-12,
			"donnée de rendu");
		assertEquals(30.0, controller.headPitch(), 1.0e-9, "la tête porte le tangage");
	}

	@Test
	void rightingIsSnappedAfterTheMaximumDuration() {
		OrientationController controller = free(0.0, 0.0, 180.0);
		controller.tick(false, false);
		for (int tick = 0; tick < SuitSettings.rightingMaxTicks; tick++) {
			controller.frame(0.01, 0);
			controller.tick(false, false);
		}
		assertEquals(OrientationController.Mode.VANILLA, controller.mode(), "calé au bout de " + SuitSettings.rightingMaxTicks + " ticks");
		assertEquals(0.0, controller.deriveAngles().roll(), 1.0e-9, "roulis retiré d'un coup");
	}

	@Test
	void resumingFreeDuringRightingDoesNotJump() {
		OrientationController controller = free(-20.0, 10.0, 120.0);
		controller.tick(false, false);
		for (int i = 0; i < 4; i++) {
			controller.frame(1.0, 0);
			controller.tick(false, false);
		}
		Quaterniond before = new Quaterniond(controller.orientation());
		double head = controller.headShare();
		controller.tick(true, false);
		assertTrue(controller.isFree());
		assertEquals(before, new Quaterniond(controller.orientation()), "aucun saut d'orientation");
		assertEquals(head, controller.headShare(), 0.0, "aucun saut de la part de tête");
		controller.frame(1.0, 0);
		assertEquals(head - 1.0 / SuitSettings.headShareRampTicks, controller.headShare(), 1.0e-12, "la part de tête redescend");
	}

	@Test
	void rightingIgnoresTheRollKeys() {
		OrientationController controller = free(0.0, 0.0, 0.0);
		controller.tick(false, false);
		controller.frame(1.0, 1);
		assertEquals(0.0, controller.deriveAngles().roll(), 1.0e-9);
	}

	@Test
	void immediateExitDropsTheRollAndKeepsTheForward() {
		OrientationController controller = free(75.0, -40.0, 135.0);
		Vec3 forward = BodyOrientation.forward(controller.orientation());
		controller.tick(true, true);
		assertEquals(OrientationController.Mode.VANILLA, controller.mode());
		assertEquals(1.0, controller.headShare(), 0.0);
		assertTrue(BodyOrientation.forward(controller.orientation()).distanceTo(forward) < 1.0e-9, "avant gardé");
		assertEquals(0.0, controller.deriveAngles().roll(), 1.0e-9);
	}

	@Test
	void reseedKeepsTheRoll() {
		OrientationController controller = free(0.0, 0.0, 70.0);
		controller.reseed(-120.0, 35.0);
		BodyOrientation.Angles angles = controller.deriveAngles();
		assertEquals(-120.0, angles.yaw(), 1.0e-7);
		assertEquals(35.0, angles.pitch(), 1.0e-7);
		assertEquals(70.0, angles.roll(), 1.0e-7, "roulis gardé");
	}

	@Test
	void reframeToAShipAndBackIsTheIdentity() {
		OrientationController controller = free(33.0, -12.0, 57.0);
		Quaterniond world = new Quaterniond(controller.orientation());
		Quaterniond ship = new Quaterniond().rotationXYZ(0.4, -1.1, 2.3);
		controller.reframe(new Quaterniond(ship).conjugate());
		assertTrue(BodyOrientation.angle(world, controller.orientation()) > 1.0, "repère local différent");
		controller.reframe(ship);
		Quaterniondc back = controller.orientation();
		double sign = Math.signum(world.dot(back));
		assertEquals(world.x, sign * back.x(), 1.0e-12);
		assertEquals(world.y, sign * back.y(), 1.0e-12);
		assertEquals(world.z, sign * back.z(), 1.0e-12);
		assertEquals(world.w, sign * back.w(), 1.0e-12);
	}

	// --- Pôle, corps en partie debout (revue de la phase 1) -------------------------------------------

	/** Pendant le redressement, la souris ne fait ni atteindre ni franchir le pôle ; le modèle reste continu. */
	@Test
	void rightingKeepsThePitchBelowTheLimitAndTheModelContinuous() {
		OrientationController controller = free(20.0, 70.0, 0.0);
		for (int i = 0; i < 10; i++) {
			controller.frame(1.0, 0);
		}
		controller.tick(false, false);
		Quaterniond previous = controller.modelBody(new Quaterniond());
		double maxPitch = 0.0;
		double maxStep = 0.0;
		for (int step = 0; step < 400; step++) {
			controller.turn(step % 7 == 0 ? 3.0 : 0.0, 2.0);
			controller.frame(0.02, 0);
			BodyOrientation.Angles angles = controller.deriveAngles();
			maxPitch = Math.max(maxPitch, Math.abs(angles.pitch()));
			Quaterniond body = controller.modelBody(new Quaterniond());
			maxStep = Math.max(maxStep, BodyOrientation.angle(previous, body));
			previous = body;
			assertEquals(OrientationController.Mode.RIGHTING, controller.mode(), "toujours en redressement (pas " + step + ")");
		}
		assertTrue(maxPitch <= OrientationController.PARTIAL_BODY_PITCH_LIMIT + 1.0e-6, "tangage au-delà de la limite : " + maxPitch);
		System.out.println("[OrientationControllerTest] redressement : pas maximal du modèle " + maxStep + "°, tangage maximal " + maxPitch);
		assertTrue(maxPitch > OrientationController.PARTIAL_BODY_PITCH_LIMIT - 0.5, "la souris a bien poussé vers le pôle : " + maxPitch);
		assertTrue(maxStep < 2.0, "saut du modèle : " + maxStep + "°");
		assertEquals(0.0, controller.deriveAngles().roll(), 1.0e-6, "le lacet de la souris ne fait pas rouler (autour du haut du repère)");
	}

	/** Entrée en regardant à la verticale : le regard est écarté du pôle pendant la rampe, sans saut du modèle. */
	@Test
	void entryAtThePoleIsPulledAwaySmoothly() {
		OrientationController controller = new OrientationController();
		controller.reset(30.0, 90.0);
		controller.tick(true, false);
		assertTrue(controller.partialBody());
		Quaterniond previous = controller.modelBody(new Quaterniond());
		double maxStep = 0.0;
		for (int frame = 0; frame < 40; frame++) {
			controller.turn(4.0, 0.0);
			controller.frame(0.25, 0);
			Quaterniond body = controller.modelBody(new Quaterniond());
			maxStep = Math.max(maxStep, BodyOrientation.angle(previous, body));
			previous = body;
		}
		assertEquals(0.0, controller.headShare(), 1.0e-12, "rampe terminée");
		assertTrue(Math.abs(controller.deriveAngles().pitch()) <= OrientationController.PARTIAL_BODY_PITCH_LIMIT + 0.05,
			"regard écarté du pôle : " + controller.deriveAngles().pitch());
		System.out.println("[OrientationControllerTest] rampe au pôle : pas maximal du modèle " + maxStep + "°");
		// Pas d'image : 0,25 tick ; la rampe seule incline le corps de 89° × 0,025 = 2,2° par image.
		assertTrue(maxStep < 3.0, "saut du modèle pendant la rampe : " + maxStep + "°");
	}

	/** Corps entier (rampe terminée) : aucune butée, le regard franchit le pôle. */
	@Test
	void wholeBodyHasNoPitchStop() {
		OrientationController controller = free(0.0, 0.0, 0.0);
		for (int i = 0; i < 10; i++) {
			controller.frame(1.0, 0);
		}
		assertFalse(controller.partialBody());
		for (int i = 0; i < 1000; i++) {
			controller.turn(0.0, 1.0);
		}
		Vec3 forward = BodyOrientation.forward(controller.orientation());
		assertEquals(Math.cos(Math.toRadians(150.0)), forward.z, 1.0e-9, "avant tourné de 150° (pôle franchi)");
	}

	/**
	 * Changement de repère pendant la rampe (corps en partie debout) vers un vaisseau incliné : le corps rendu ne saute pas
	 * (il est continu dans le monde), puis rejoint le corps calculé dans le nouveau repère ; retour au monde de même.
	 */
	@Test
	void frameChangeDuringTheRampKeepsTheRenderedBodyContinuous() {
		OrientationController controller = free(30.0, 50.0, 20.0);
		for (int i = 0; i < 4; i++) {
			controller.frame(1.0, 0);
		}
		assertTrue(controller.partialBody(), "rampe en cours");
		Quaterniond ship = new Quaterniond().rotationZ(Math.toRadians(30.0)).rotateY(Math.toRadians(-70.0));
		Quaterniond worldBody = controller.modelBody(new Quaterniond());
		controller.reframe(new Quaterniond(ship).conjugate());
		Quaterniond localBody = controller.modelBody(new Quaterniond());
		assertTrue(BodyOrientation.angle(worldBody, new Quaterniond(ship).mul(localBody)) < 1.0e-9, "corps rendu continu à l'attache");
		assertSameRotation(new Quaterniond(ship).conjugate().mul(BodyOrientation.fromLook(30.0, 50.0, 20.0, new Quaterniond())),
			controller.orientation(), 1.0e-12, "q_local = R⁻¹·q");
		for (int i = 0; i < 30; i++) {
			controller.frame(1.0, 0);
		}
		Quaterniond raw = BodyOrientation.modelBody(controller.orientation(), controller.previousYaw(), controller.headShare(), new Quaterniond());
		assertTrue(BodyOrientation.angle(raw, controller.modelBody(new Quaterniond())) < 1.0e-3, "correction effacée");

		OrientationController righting = free(10.0, 20.0, 60.0);
		for (int i = 0; i < 10; i++) {
			righting.frame(1.0, 0);
		}
		righting.tick(false, false);
		righting.frame(3.0 / 2.0, 0);
		Quaterniond localBefore = righting.modelBody(new Quaterniond());
		righting.reframe(ship);
		assertTrue(BodyOrientation.angle(new Quaterniond(ship).mul(localBefore), righting.modelBody(new Quaterniond())) < 1.0e-9,
			"corps rendu continu au détachement pendant le redressement");
	}
}
