package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.ExplosionDamage;
import org.junit.jupiter.api.Test;

/**
 * Lois des blocs volatils (docs/REACTOR_EXPLOSION_DESIGN.md, D2 et D7) : rayon d'un réacteur en racine cubique de l'uranium chargé
 * (petit 8 à 12, grand 13 à 16, plafond à pleine capacité seulement), rayon d'un réservoir d'hydrogène {@code 1,5 + 4,5 × remplissage},
 * portée des dégâts de grille {@code min(1,5·r ; 6 + 0,5·r)} et pic {@code 125·r}.
 */
class VolatileBlastLawTest {
	private static final BlockDefinitions.ReactorDefinition SMALL = BlockDefinitions.SMALL_REACTOR;
	private static final BlockDefinitions.ReactorDefinition LARGE = BlockDefinitions.LARGE_REACTOR;

	private static float small(double units) {
		return CrashBlasts.reactorRadius(units, SMALL.slots(), SMALL.blastMinRadius(), SMALL.blastMaxRadius());
	}

	private static float large(double units) {
		return CrashBlasts.reactorRadius(units, LARGE.slots(), LARGE.blastMinRadius(), LARGE.blastMaxRadius());
	}

	@Test
	void smallReactorFollowsTheTable() {
		int[] ingots = {1, 2, 5, 10, 20, 32, 64, 128, 192};
		double[] radii = {8.00, 8.69, 9.10, 9.44, 9.85, 10.18, 10.76, 11.49, 12.00};
		for (int i = 0; i < ingots.length; i++) {
			assertEquals(radii[i], small(ingots[i]), 0.01, "petit réacteur, " + ingots[i] + " lingot(s)");
		}
	}

	@Test
	void largeReactorFollowsTheTable() {
		int[] ingots = {1, 2, 10, 32, 64, 192, 288, 576};
		double[] radii = {13.00, 13.36, 13.75, 14.13, 14.44, 15.08, 15.38, 16.00};
		for (int i = 0; i < ingots.length; i++) {
			assertEquals(radii[i], large(ingots[i]), 0.01, "grand réacteur, " + ingots[i] + " lingot(s)");
		}
	}

	@Test
	void reactorRadiusIsBoundedAndMonotonic() {
		assertEquals(8.0F, small(0.5), 1.0e-6F, "combustible entamé seul : rayon minimal");
		assertEquals(13.0F, large(0.5), 1.0e-6F, "combustible entamé seul : rayon minimal");
		assertEquals(12.0F, small(193.0), 1.0e-6F, "au-delà de la capacité : palier");
		assertEquals(12.0F, small(10_000.0), 1.0e-6F, "au-delà de la capacité : palier");
		assertEquals(16.0F, large(577.0), 1.0e-6F, "au-delà de la capacité : palier");
		assertTrue(small(191.0) < 12.0F, "le maximum n'est atteint qu'à pleine capacité");
		assertTrue(large(575.0) < 16.0F, "le maximum n'est atteint qu'à pleine capacité");
		assertEquals(8.0F, small(Double.NaN), 1.0e-6F, "uranium invalide : rayon minimal");
		float previous = 0.0F;
		for (double units = 0.0; units <= 200.0; units += 0.5) {
			float radius = small(units);
			assertTrue(radius >= previous, "croissant en " + units);
			previous = radius;
		}
	}

	@Test
	void hydrogenTankRadius() {
		assertEquals(1.725F, CrashBlasts.hydrogenRadius(0.05), 1.0e-4F, "5 %");
		assertEquals(3.75F, CrashBlasts.hydrogenRadius(0.5), 1.0e-4F, "moitié");
		assertEquals(6.0F, CrashBlasts.hydrogenRadius(1.0), 1.0e-4F, "plein");
		assertEquals(6.0F, CrashBlasts.hydrogenRadius(1.5), 1.0e-4F, "trop-plein : plafond");
		assertEquals(0.0F, CrashBlasts.hydrogenRadius(0.049), 0.0F, "sous le seuil : pas d'explosion");
		assertEquals(0.0F, CrashBlasts.hydrogenRadius(Double.NaN), 0.0F, "remplissage invalide : pas d'explosion");
	}

	@Test
	void gridDamageReach() {
		assertEquals(6.0, ExplosionDamage.reach(4.0), 1.0e-9, "TNT");
		assertEquals(4.5, ExplosionDamage.reach(3.0), 1.0e-9, "creeper");
		assertEquals(9.0, ExplosionDamage.reach(6.0), 1.0e-9, "réservoir plein");
		assertEquals(10.0, ExplosionDamage.reach(8.0), 1.0e-9, "petit réacteur, un lingot");
		assertEquals(12.0, ExplosionDamage.reach(12.0), 1.0e-9, "petit réacteur plein");
		assertEquals(14.0, ExplosionDamage.reach(16.0), 1.0e-9, "grand réacteur plein");
		assertEquals(9.5, ExplosionDamage.reach(7.0), 1.0e-9, "wither");
		assertEquals(2000.0F, ExplosionDamage.points(0.0, 16.0), 1.0e-3F, "pic de 125·r");
		assertEquals(500.0F, ExplosionDamage.points(0.0, 4.0), 1.0e-3F, "TNT au centre");
		assertEquals(0.0F, ExplosionDamage.points(14.0, 16.0), 0.0F, "rien à la portée");
		assertEquals(1000.0F, ExplosionDamage.points(7.0, 16.0), 1.0e-3F, "moitié de la portée : moitié du pic");
	}
}
