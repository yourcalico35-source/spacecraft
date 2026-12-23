package com.spacecraft.projectile;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Élan hérité (docs/PROJECTILES_DESIGN.md §6), partie pure ({@link ShipLaunch#corrected}) : joueur attaché au sol (la verticale,
 * que vanilla retire au sol, est rendue), assis (vanilla n'apporte rien : vitesse du point ajoutée), chemin {@code shoot()} (aucun
 * apport vanilla), pas de double compte.
 */
class ShipLaunchTest {
	private static final Vec3 SHOT = new Vec3(0.0, 0.2, 2.9);

	private static void assertVec(Vec3 expected, Vec3 actual) {
		assertEquals(0.0, expected.subtract(actual).length(), 1.0e-12, expected + " ≠ " + actual);
	}

	/** Ce que vanilla laisse après {@code shootFromRotation} : tir plus {@code (k.x, auSol ? 0 : k.y, k.z)}. */
	private static Vec3 vanilla(Vec3 known, boolean onGround) {
		return SHOT.add(known.x, onGround ? 0.0 : known.y, known.z);
	}

	@Test
	void attachedOnDeckGetsVerticalBack() {
		Vec3 point = new Vec3(0.0, 1.0, 0.0);
		Vec3 relative = new Vec3(0.1, 0.0, 0.0);
		Vec3 known = point.add(relative);
		Vec3 result = ShipLaunch.corrected(vanilla(known, true), known, true, point, relative);
		assertVec(SHOT.add(point).add(relative), result);
		assertEquals(SHOT.y + 1.0, result.y, 1.0e-12, "un vaisseau qui monte ne rattrape pas sa flèche");
	}

	@Test
	void seatedGetsPointVelocity() {
		Vec3 known = Vec3.ZERO;
		Vec3 point = new Vec3(1.0, 0.0, -0.5);
		assertVec(SHOT.add(point), ShipLaunch.corrected(vanilla(known, false), known, false, point, Vec3.ZERO));
		// Monture qui annonce un mouvement (vaisseau piloté) : remplacé, pas ajouté.
		Vec3 stale = new Vec3(0.3, 0.3, 0.3);
		assertVec(SHOT.add(point), ShipLaunch.corrected(vanilla(stale, false), stale, false, point, Vec3.ZERO));
	}

	@Test
	void shootPathAddsPointOnly() {
		// shoot() seul : vanilla n'ajoute rien, l'apparition ajoute la vitesse du point (k nul pour la correction).
		Vec3 point = new Vec3(-1.0, 0.25, 0.0);
		assertVec(SHOT.add(point), ShipLaunch.corrected(SHOT, Vec3.ZERO, false, point, Vec3.ZERO));
	}

	@Test
	void airborneAttachedKeepsWholeKnownMovement() {
		// En l'air (saut à bord) : vanilla a ajouté k en entier ; le résultat est le même que vanilla quand k = point + relatif.
		Vec3 point = new Vec3(0.5, 0.5, 0.0);
		Vec3 relative = new Vec3(0.0, 0.3, 0.1);
		Vec3 known = point.add(relative);
		assertVec(vanilla(known, false), ShipLaunch.corrected(vanilla(known, false), known, false, point, relative));
	}
}
