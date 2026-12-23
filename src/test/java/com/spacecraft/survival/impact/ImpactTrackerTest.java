package com.spacecraft.survival.impact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.attach.CrashInjuries;
import com.spacecraft.survival.SuitSettings;
import java.util.List;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * Chocs du personnage, partie pure (COLLISION_DAMAGE.md §8) : courbe, approche estimée avec freinage possible, épisodes de
 * contact, coque en mouvement confirmée par l'échantillon suivant, remises à zéro.
 */
class ImpactTrackerTest {
	/** Freinage d'un jetpack en gravité normale (0,12·√3 + 0,08 + 0,02 blocs/tick²). */
	private static final double JETPACK_BRAKING = ImpactModel.braking(true, 0.08);
	/** Dérive en apesanteur : on ne freine pas dans le vide. */
	private static final double DRIFT_BRAKING = ImpactModel.braking(false, 0.0);
	private static final Vec3 SOUTH = new Vec3(0.0, 0.0, 1.0);
	private static final Vec3 EAST = new Vec3(1.0, 0.0, 0.0);
	private static final Vec3 DOWN = new Vec3(0.0, -1.0, 0.0);

	private static ImpactTracker.Contact wall(Vec3 direction) {
		return new ImpactTracker.Contact(direction, Vec3.ZERO, episode(direction), false, 1.0F);
	}

	private static ImpactTracker.Contact hull(Vec3 direction, Vec3 velocity) {
		return new ImpactTracker.Contact(direction, velocity, episode(direction), true, 1.0F);
	}

	private static int episode(Vec3 d) {
		return net.minecraft.core.Direction.getApproximateNearest(d).ordinal();
	}

	private static ImpactTracker flying(Vec3 velocity, int ticks, double braking) {
		ImpactTracker tracker = new ImpactTracker(SuitSettings.impactWindowSamples);
		for (int i = 0; i < ticks; i++) {
			assertNull(tracker.observe(velocity, List.of(), braking), "aucun choc en vol libre");
		}
		return tracker;
	}

	/**
	 * Courbe du personnage : indemne jusqu'à 12 m/s, blessé à la vitesse maximale de la poussée du jetpack (20 m/s, 2,72
	 * points), mortel à 45 m/s ; celle des occupants d'un vaisseau qui s'écrase garde ses seuils (12 et 32 m/s).
	 */
	@Test
	void characterCurve() {
		assertEquals(0.0F, ImpactModel.damage(5.0));
		assertEquals(0.0F, ImpactModel.damage(12.0));
		assertEquals(0.86F, ImpactModel.damage(15.0), 0.01F);
		assertEquals(2.72F, ImpactModel.damage(SuitSettings.jetpackMaxSpeed * ImpactModel.TICKS_PER_SECOND), 0.01F, "vitesse maximale du jetpack");
		assertEquals(5.11F, ImpactModel.damage(25.0), 0.01F);
		assertEquals(8.04F, ImpactModel.damage(30.0), 0.01F);
		assertEquals(11.49F, ImpactModel.damage(35.0), 0.01F);
		assertEquals(15.48F, ImpactModel.damage(40.0), 0.01F);
		assertEquals(20.0F, ImpactModel.damage(45.0), 1.0E-4F);
		assertTrue(ImpactModel.damage(50.0) > 24.0F, "50 m/s : mortel");
		// Occupants (CrashInjuries) : réglages des vaisseaux, inchangés.
		assertEquals(0.0F, CrashInjuries.damage(12.0));
		assertEquals(1.84F, CrashInjuries.damage(15.0), 0.01F);
		assertEquals(5.82F, CrashInjuries.damage(20.0), 0.01F);
		assertEquals(20.0F, CrashInjuries.damage(32.0), 1.0E-4F);
		float previous = 0.0F;
		for (double v = 0.0; v <= 100.0; v += 0.5) {
			float damage = ImpactModel.damage(v);
			assertTrue(damage >= previous, "courbe croissante");
			previous = damage;
		}
	}

	@Test
	void brakingCapability() {
		assertEquals(0.12 * Math.sqrt(3.0) + 0.08 + 0.02, JETPACK_BRAKING, 1.0E-12);
		assertEquals(0.02, DRIFT_BRAKING, 1.0E-12);
	}

	/** Lancé à 1 bloc/tick (20 m/s) contre un mur : tick partiel au contact, puis arrêt ; un seul choc, à 20 m/s. */
	@Test
	void wallHitCountsOnce() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 1.0), 5, DRIFT_BRAKING);
		ImpactTracker.Impact impact = tracker.observe(new Vec3(0.0, 0.0, 0.4), List.of(wall(SOUTH)), DRIFT_BRAKING);
		assertNotNull(impact);
		assertEquals(20.0, impact.speedChange(), 1.0E-9);
		for (int i = 0; i < 20; i++) {
			assertNull(tracker.observe(Vec3.ZERO, List.of(wall(SOUTH)), DRIFT_BRAKING), "appui contre le mur : pas de nouveau choc");
		}
	}

	/** Un freinage réel (jetpack à sa capacité) ne gonfle pas l'approche : le choc vaut la vitesse au contact. */
	@Test
	void legitimateBrakingIsNotInflated() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 2.0), 3, JETPACK_BRAKING);
		double v = 2.0;
		for (int i = 0; i < 4; i++) {
			v -= JETPACK_BRAKING;
			assertNull(tracker.observe(new Vec3(0.0, 0.0, v), List.of(), JETPACK_BRAKING));
		}
		ImpactTracker.Impact impact = tracker.observe(new Vec3(0.0, 0.0, 0.3), List.of(wall(SOUTH)), JETPACK_BRAKING);
		assertNotNull(impact);
		assertEquals(v * 20.0, impact.speedChange(), 1.0E-9);
	}

	/**
	 * Client qui s'annonce arrêté juste avant le mur à 55 m/s : l'approche des ticks d'avant, freinage possible déduit
	 * (48,8 m/s), reste.
	 */
	@Test
	void impossibleStopBeforeTheWallStillHurts() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 2.75), 5, JETPACK_BRAKING);
		assertNull(tracker.observe(Vec3.ZERO, List.of(), JETPACK_BRAKING), "arrêt annoncé sans contact");
		ImpactTracker.Impact impact = tracker.observe(Vec3.ZERO, List.of(wall(SOUTH)), JETPACK_BRAKING);
		assertNotNull(impact);
		assertEquals((2.75 - JETPACK_BRAKING) * 20.0, impact.speedChange(), 1.0E-9);
		assertTrue(ImpactModel.damage(impact.speedChange()) >= 20.0F, "mortel");
	}

	/** Frôlement : 20 m/s le long du mur, 2 m/s vers lui : rien. */
	@Test
	void grazingDoesNotHurt() {
		ImpactTracker tracker = flying(new Vec3(1.0, 0.0, 0.1), 5, DRIFT_BRAKING);
		assertNull(tracker.observe(new Vec3(1.0, 0.0, 0.0), List.of(wall(SOUTH)), DRIFT_BRAKING));
	}

	/** Un coin : les deux faces, en somme vectorielle. */
	@Test
	void cornerAddsBothFaces() {
		ImpactTracker tracker = flying(new Vec3(1.0, 0.0, 1.0), 3, DRIFT_BRAKING);
		ImpactTracker.Impact impact = tracker.observe(new Vec3(0.2, 0.0, 0.2), List.of(wall(SOUTH), wall(EAST)), DRIFT_BRAKING);
		assertNotNull(impact);
		assertEquals(Math.sqrt(2.0) * 20.0, impact.speedChange(), 1.0E-9);
	}

	/** Atterrissage sur un bloc de slime : choc relevé, facteur 0. */
	@Test
	void landingMultiplierIsKept() {
		ImpactTracker tracker = flying(new Vec3(0.0, -2.0, 0.0), 3, JETPACK_BRAKING);
		ImpactTracker.Impact impact = tracker.observe(new Vec3(0.0, -0.5, 0.0),
			List.of(new ImpactTracker.Contact(DOWN, Vec3.ZERO, episode(DOWN), false, 0.0F)), JETPACK_BRAKING);
		assertNotNull(impact);
		assertEquals(0.0F, impact.multiplier());
	}

	/**
	 * Coque qui s'éloigne à 0,5 bloc/tick rattrapée à 1,5 : choc à 1 bloc/tick relatif (20 m/s), retenu à l'échantillon suivant
	 * quand la vitesse relative a chuté.
	 */
	@Test
	void movingHullIsRelativeAndConfirmed() {
		Vec3 hull = new Vec3(0.0, 0.0, 0.5);
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 1.5), 4, DRIFT_BRAKING);
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 0.8), List.of(hull(SOUTH, hull)), DRIFT_BRAKING), "attente de confirmation");
		assertEquals(1, tracker.pendingCount());
		ImpactTracker.Impact impact = tracker.observe(Vec3.ZERO, List.of(hull(SOUTH, hull)), DRIFT_BRAKING);
		assertNotNull(impact, "confirmé : arrêté contre la coque");
		assertEquals(20.0, impact.speedChange(), 1.0E-9);
		assertNull(tracker.observe(hull, List.of(hull(SOUTH, hull)), DRIFT_BRAKING), "emporté par la coque : pas de nouveau choc");
	}

	/** Pose historique trompeuse (sillage d'un vaisseau passé) : la vitesse du joueur ne change pas, rien n'est retenu. */
	@Test
	void unconfirmedHullContactIsDropped() {
		Vec3 hull = new Vec3(0.0, 0.0, -2.0);
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 0.3), 4, DRIFT_BRAKING);
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 0.3), List.of(hull(SOUTH, hull)), DRIFT_BRAKING));
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 0.3), List.of(), DRIFT_BRAKING), "vitesse inchangée : pas de choc");
		assertEquals(0, tracker.pendingCount());
	}

	/**
	 * Coque qui s'éloigne, vue par le client avec retard : le joueur touche d'abord des poses trop anciennes (contact non
	 * confirmé, il file toujours), puis s'arrête réellement (tick partiel, puis plus de position : échantillon immobile) ;
	 * le choc est retenu une fois, à 20 m/s relatifs.
	 */
	@Test
	void staleHullPosesDoNotHideTheRealImpact() {
		Vec3 hull = new Vec3(0.0, 0.0, 0.5);
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 1.5), 4, DRIFT_BRAKING);
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 1.5), List.of(hull(SOUTH, hull)), DRIFT_BRAKING), "pose trop ancienne touchée");
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 1.5), List.of(hull(SOUTH, hull)), DRIFT_BRAKING), "file toujours : non confirmé");
		assertEquals(1, tracker.pendingCount(), "contact réexaminé");
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 1.4), List.of(hull(SOUTH, hull)), DRIFT_BRAKING), "tick partiel presque entier");
		ImpactTracker.Impact impact = tracker.observe(Vec3.ZERO, List.of(), DRIFT_BRAKING);
		assertNotNull(impact, "échantillon immobile : confirmé");
		assertEquals(20.0, impact.speedChange(), 1.0E-9);
		assertNull(tracker.observe(Vec3.ZERO, List.of(), DRIFT_BRAKING));
	}

	/** Joueur immobile heurté par une coque : à 30 m/s blessé, à 4 m/s (simple poussée) rien. */
	@Test
	void hullPushingThePlayer() {
		Vec3 north = new Vec3(0.0, 0.0, -1.0);
		Vec3 fast = new Vec3(0.0, 0.0, 1.5);
		ImpactTracker tracker = flying(Vec3.ZERO, 4, JETPACK_BRAKING);
		assertNull(tracker.observe(Vec3.ZERO, List.of(hull(north, fast)), JETPACK_BRAKING));
		ImpactTracker.Impact impact = tracker.observe(fast, List.of(hull(north, fast)), JETPACK_BRAKING);
		assertNotNull(impact);
		assertEquals(30.0, impact.speedChange(), 1.0E-9);
		assertTrue(ImpactModel.damage(impact.speedChange()) > 0.0F, "30 m/s : blessé");

		Vec3 slow = new Vec3(0.0, 0.0, 0.2);
		ImpactTracker gentle = flying(Vec3.ZERO, 4, JETPACK_BRAKING);
		assertNull(gentle.observe(Vec3.ZERO, List.of(hull(north, slow)), JETPACK_BRAKING));
		assertEquals(0, gentle.pendingCount(), "4 m/s : sous le seuil d'examen");
		assertNull(gentle.observe(slow, List.of(hull(north, slow)), JETPACK_BRAKING));
	}

	/**
	 * Audit 4.H4 : part propre du choc. Joueur immobile heurté par la coque d'un vaisseau à 30 m/s : choc de 30 m/s, part propre
	 * nulle, vaisseau source retenu. Joueur qui dérive à 5 m/s vers une coque qui vient à 25 m/s : 30 m/s, part propre 5 m/s. Joueur
	 * à 45 m/s contre une coque qui s'éloigne à 15 m/s : 30 m/s, tout est à lui (part propre bornée au choc). Mur immobile : part
	 * propre égale au choc, sans source.
	 */
	@Test
	void ownShareOfAHullImpact() {
		java.util.UUID ship = java.util.UUID.randomUUID();
		Vec3 north = new Vec3(0.0, 0.0, -1.0);
		Vec3 fast = new Vec3(0.0, 0.0, 1.5);
		ImpactTracker still = flying(Vec3.ZERO, 4, DRIFT_BRAKING);
		assertNull(still.observe(Vec3.ZERO, List.of(sourced(north, fast, ship)), DRIFT_BRAKING));
		ImpactTracker.Impact pushed = still.observe(fast, List.of(sourced(north, fast, ship)), DRIFT_BRAKING);
		assertNotNull(pushed);
		assertEquals(30.0, pushed.speedChange(), 1.0E-9);
		assertEquals(0.0, pushed.ownSpeedChange(), 1.0E-9, "immobile : rien n'est à lui");
		assertEquals(ship, pushed.source());

		Vec3 coming = new Vec3(0.0, 0.0, -1.25);
		ImpactTracker drifting = flying(new Vec3(0.0, 0.0, 0.25), 4, DRIFT_BRAKING);
		assertNull(drifting.observe(new Vec3(0.0, 0.0, 0.25), List.of(sourced(SOUTH, coming, ship)), DRIFT_BRAKING));
		ImpactTracker.Impact carried = drifting.observe(coming, List.of(), DRIFT_BRAKING);
		assertNotNull(carried, "emporté par la coque : confirmé");
		assertEquals(30.0, carried.speedChange(), 1.0E-9);
		assertEquals(5.0, carried.ownSpeedChange(), 1.0E-9, "sa dérive seule");
		assertEquals(ship, carried.source());

		Vec3 leaving = new Vec3(0.0, 0.0, 0.75);
		ImpactTracker chasing = flying(new Vec3(0.0, 0.0, 2.25), 4, DRIFT_BRAKING);
		assertNull(chasing.observe(new Vec3(0.0, 0.0, 2.25), List.of(sourced(SOUTH, leaving, ship)), DRIFT_BRAKING));
		ImpactTracker.Impact caught = chasing.observe(leaving, List.of(), DRIFT_BRAKING);
		assertNotNull(caught);
		assertEquals(30.0, caught.speedChange(), 1.0E-9);
		assertEquals(30.0, caught.ownSpeedChange(), 1.0E-9, "il rattrape la coque : tout est à lui");

		ImpactTracker walled = flying(new Vec3(0.0, 0.0, 1.5), 4, DRIFT_BRAKING);
		ImpactTracker.Impact wall = walled.observe(Vec3.ZERO, List.of(wall(SOUTH)), DRIFT_BRAKING);
		assertNotNull(wall);
		assertEquals(wall.speedChange(), wall.ownSpeedChange(), 1.0E-9);
		assertNull(wall.source());
	}

	private static ImpactTracker.Contact sourced(Vec3 direction, Vec3 velocity, java.util.UUID ship) {
		return new ImpactTracker.Contact(direction, velocity, episode(direction), true, 1.0F, ship);
	}

	/** Téléportation ou changement de repère : l'élan d'avant ne compte plus. */
	@Test
	void resetForgetsTheMomentum() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 2.0), 5, DRIFT_BRAKING);
		tracker.reset();
		assertNull(tracker.observe(Vec3.ZERO, List.of(wall(SOUTH)), DRIFT_BRAKING), "premier échantillon après une téléportation");
		tracker.rebase(new Vec3(0.0, 0.0, 0.1));
		assertNull(tracker.observe(Vec3.ZERO, List.of(wall(SOUTH)), DRIFT_BRAKING), "vitesse convertie lente");
	}

	/**
	 * Décélération expliquée (toile d'araignée, de 40 à 10 m/s) juste avant un mur : l'élan d'avant ne compte plus, le choc
	 * vaut 10 m/s (indemne).
	 */
	@Test
	void explainedDecelerationClearsTheWindow() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 2.0), 5, JETPACK_BRAKING);
		tracker.observeExplained(new Vec3(0.0, 0.0, 0.5));
		ImpactTracker.Impact impact = tracker.observe(new Vec3(0.0, 0.0, 0.2), List.of(wall(SOUTH)), JETPACK_BRAKING);
		assertNotNull(impact);
		assertEquals(10.0, impact.speedChange(), 1.0E-9);
		assertEquals(0.0F, ImpactModel.damage(impact.speedChange()));
	}

	/** Après un choc, l'historique repart sans la composante d'approche : rebond et retour lents ne rejouent pas le choc. */
	@Test
	void momentumCountsOnlyOnce() {
		ImpactTracker tracker = flying(new Vec3(0.0, 0.0, 1.5), 5, DRIFT_BRAKING);
		assertNotNull(tracker.observe(new Vec3(0.0, 0.0, 0.7), List.of(wall(SOUTH)), DRIFT_BRAKING));
		assertNull(tracker.observe(new Vec3(0.0, 0.0, -0.1), List.of(), DRIFT_BRAKING), "décollé du mur");
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 0.1), List.of(), DRIFT_BRAKING));
		assertNull(tracker.observe(new Vec3(0.0, 0.0, 0.05), List.of(wall(SOUTH)), DRIFT_BRAKING), "retour lent au mur");
	}
}
