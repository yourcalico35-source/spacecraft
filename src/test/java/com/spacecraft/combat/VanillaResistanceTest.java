package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import org.junit.jupiter.api.Test;

/**
 * Résistance des blocs vanilla aux armes ({@link VanillaResistance}) : courbe tirée de la dureté vanilla, calibrée contre la
 * gatling (30 points, 10 coups/s) et l'armure (légère 200, lourde 660) : terre ≈ 0,25 s, pierre et bois ≈ 1 s, ardoise des
 * abîmes ≈ 1,5 s, obsidienne ≥ 10 s ; dureté négative (incassable) : immunisé ; dureté nulle : un coup.
 */
class VanillaResistanceTest {
	private static final double GATLING = BlockDefinitions.GATLING.blockDamage();
	/** Secondes entre deux balles de gatling. */
	private static final double PERIOD = BlockDefinitions.GATLING.cooldownTicks() / 20.0;

	/** Temps de gatling (s) entre la première balle et celle qui détruit le bloc de dureté {@code hardness}. */
	private static double gatlingSeconds(float hardness) {
		return (VanillaResistance.shotsToBreak(VanillaResistance.points(hardness), GATLING) - 1) * PERIOD;
	}

	@Test
	void curveFollowsHardness() {
		assertEquals(85.0F, VanillaResistance.points(0.5F), 1.0e-3F, "terre");
		assertEquals(255.0F, VanillaResistance.points(1.5F), 1.0e-3F, "pierre");
		assertEquals(340.0F, VanillaResistance.points(2.0F), 1.0e-3F, "planches");
		assertEquals(510.0F, VanillaResistance.points(3.0F), 1.0e-3F, "ardoise des abîmes");
		assertEquals(850.0F, VanillaResistance.points(5.0F), 1.0e-3F, "bloc de fer, coude");
		assertEquals(3325.0F, VanillaResistance.points(50.0F), 1.0e-3F, "obsidienne");
		assertTrue(VanillaResistance.points(-1.0F) < 0.0F, "incassable");
		assertTrue(VanillaResistance.points(Float.NaN) < 0.0F, "dureté invalide : immunisé");
		assertEquals(1.0F, VanillaResistance.points(0.0F), 1.0e-6F, "dureté nulle : un coup suffit");
		float previous = 0.0F;
		for (float h = 0.0F; h <= 60.0F; h += 0.25F) {
			float points = VanillaResistance.points(h);
			assertTrue(points >= previous, "croissante en " + h);
			previous = points;
		}
	}

	@Test
	void gatlingCalibration() {
		double dirt = gatlingSeconds(0.5F);
		double stone = gatlingSeconds(1.5F);
		double planks = gatlingSeconds(2.0F);
		double deepslate = gatlingSeconds(3.0F);
		double obsidian = gatlingSeconds(50.0F);
		assertTrue(dirt >= 0.1 && dirt <= 0.35, "terre ≈ 0,25 s : " + dirt);
		assertTrue(stone >= 0.6 && stone <= 1.3, "pierre ≈ 1 s : " + stone);
		assertTrue(planks >= 0.7 && planks <= 1.4, "bois ≈ 1 s : " + planks);
		assertTrue(deepslate >= 1.2 && deepslate <= 1.9, "ardoise des abîmes ≈ 1,5 s : " + deepslate);
		assertTrue(obsidian >= 10.0 && obsidian <= 15.0, "obsidienne ≥ 10 s : " + obsidian);
		// Contre l'armure : la pierre tient à peine plus qu'une armure légère, le bloc de fer à peine plus qu'une armure lourde.
		assertTrue(VanillaResistance.points(1.5F) > 200.0F && VanillaResistance.points(1.5F) < 300.0F, "pierre / armure légère");
		assertTrue(VanillaResistance.points(5.0F) > 660.0F && VanillaResistance.points(5.0F) < 1000.0F, "bloc de fer / armure lourde");
		assertEquals(3, VanillaResistance.shotsToBreak(85.0F, GATLING), "terre : trois balles");
		assertEquals(1, VanillaResistance.shotsToBreak(30.0F, GATLING), "30 points : une balle");
	}

	// --- À bord (chantier vanilla-armor) ---------------------------------------------------------------------------------------

	/** Plafond par défaut à bord et masse de l'armure légère (référence). */
	private static final double CAP = 180.0;
	private static final double LIGHT_ARMOR_POINTS = 200.0;

	private static float ship(float hardness, double massKg) {
		return VanillaResistance.shipPoints(hardness, massKg, CAP, WeaponSettings.shipVanillaReferenceMassKg);
	}

	/**
	 * Tableau du plan : à bord, planches, pierre, bloc de fer et obsidienne (comptée comme la pierre de l'End) plafonnés à 180 ; dalle
	 * de bois (250 kg) à 90 ; terre et verre gardent leurs points du monde, sous le plafond ; laine (100 kg) à 36. Par kilo, jamais
	 * plus de 0,36 point, sous l'armure légère (0,40).
	 */
	@Test
	void shipPointsCappedBelowLightArmor() {
		assertEquals(180.0F, ship(2.0F, 500.0), 1.0e-3F, "planches");
		assertEquals(180.0F, ship(1.5F, 2_000.0), 1.0e-3F, "pierre");
		assertEquals(180.0F, ship(5.0F, 4_000.0), 1.0e-3F, "bloc de fer (armure lourde : 660)");
		assertEquals(180.0F, ship(3.0F, 2_000.0), 1.0e-3F, "obsidienne, comptée comme la pierre de l'End");
		assertEquals(90.0F, ship(2.0F, 250.0), 1.0e-3F, "dalle de bois");
		assertEquals(85.0F, ship(0.5F, 1_000.0), 1.0e-3F, "terre");
		assertEquals(51.0F, ship(0.3F, 300.0), 1.0e-3F, "verre");
		assertEquals(36.0F, ship(0.8F, 100.0), 1.0e-3F, "laine (136 dans le monde)");
		assertEquals(1.0F, ship(2.0F, 0.0), 1.0e-6F, "sans masse : un point au moins");
		assertTrue(ship(-1.0F, 500.0) < 0.0F, "incassable : immunisé à bord aussi");
		double perKg = CAP / WeaponSettings.shipVanillaReferenceMassKg;
		assertTrue(perKg <= 0.36 + 1.0e-9 && perKg < LIGHT_ARMOR_POINTS / WeaponSettings.shipVanillaReferenceMassKg, "par kilo : " + perKg);
		for (double mass = 5.0; mass <= 8_000.0; mass *= 1.5) {
			for (float hardness = 0.0F; hardness <= 60.0F; hardness += 0.5F) {
				float points = ship(hardness, mass);
				assertTrue(points <= CAP && points / mass <= perKg + 1.0e-6 || points <= 1.0F, "dureté " + hardness + ", " + mass + " kg : " + points);
				assertTrue(points <= VanillaResistance.points(hardness), "jamais plus que dans le monde");
			}
		}
	}

	/** Gatling : à 180, un bloc embarqué cède à la 6e balle (0,5 s), l'armure légère à la 7e (0,6 s). */
	@Test
	void shipGatlingNeedsFewerBulletsThanLightArmor() {
		assertEquals(6, VanillaResistance.shotsToBreak(ship(2.0F, 500.0), GATLING), "planche embarquée");
		assertEquals(6, VanillaResistance.shotsToBreak(ship(5.0F, 4_000.0), GATLING), "bloc de fer embarqué");
		assertEquals(7, VanillaResistance.shotsToBreak((float) LIGHT_ARMOR_POINTS, GATLING), "armure légère");
		assertEquals(12, VanillaResistance.shotsToBreak(VanillaResistance.points(2.0F), GATLING), "planche du monde, inchangée");
		assertEquals(7, VanillaResistance.shotsToBreak(VanillaResistance.shipPoints(2.0F, 500.0, 190.0, 500.0), GATLING),
			"à 190, l'égalité avec l'armure légère : d'où 180");
	}

	/** La référence du facteur de masse est la masse de l'armure légère (500 kg, celle d'un bloc de bois plein). */
	@Test
	void lightArmorReferenceMass() {
		assertEquals(500.0, WeaponSettings.shipVanillaReferenceMassKg, 1.0e-9);
		assertEquals(com.spacecraft.ship.physics.BlockMass.WOOD_KG, WeaponSettings.shipVanillaReferenceMassKg, 1.0e-9, "planches : 500 kg");
	}

	/** Plafond relevé au maximum (10 000) : le bloc garde ses points du monde tant que sa masse ne le limite pas. */
	@Test
	void highCapKeepsWorldCurve() {
		for (float hardness = 0.0F; hardness <= 60.0F; hardness += 0.25F) {
			assertEquals(VanillaResistance.points(hardness), VanillaResistance.shipPoints(hardness, 4_000.0, 10_000.0, 500.0), 1.0e-3F,
				"dureté " + hardness);
		}
		assertEquals(2_000.0F, VanillaResistance.shipPoints(50.0F, 100.0, 10_000.0, 500.0), 1.0e-3F, "laine d'obsidienne : la masse limite");
	}
}
