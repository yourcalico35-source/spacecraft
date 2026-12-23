package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.definition.BlockDefinitions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

/**
 * Réglages par roue (WHEELS_DESIGN, champs 16 à 31) : valeurs d'usine par taille, bornes, hauteur liée à la course, grandeurs
 * dérivées, codecs NBT et réseau.
 */
class WheelParamsTest {
	@Test
	void defaultsMatchTheDesignTable() {
		WheelParams small = WheelParams.defaults(WheelSize.SMALL);
		assertEquals(50, small.strengthPct());
		assertEquals(40, small.dampingPct());
		assertEquals(0.0, small.height());
		assertEquals(0.40, small.travel(), 1.0e-12);
		assertEquals(80, small.frictionPct());
		assertEquals(100, small.powerPct());
		assertEquals(15.0, small.maxSpeed());
		assertEquals(30.0, small.maxSteerDeg());
		assertFalse(small.invertPropulsion() || small.invertSteering() || small.brake());
		assertTrue(small.propulsion() && small.steering() && small.handbrake());
		assertEquals(0, small.propulsionOverridePct());
		assertEquals(0, small.steeringOverridePct());
		assertEquals(0.60, WheelParams.defaults(WheelSize.MEDIUM).travel(), 1.0e-12);
		assertEquals(20.0, WheelParams.defaults(WheelSize.MEDIUM).maxSpeed());
		assertEquals(25.0, WheelParams.defaults(WheelSize.MEDIUM).maxSteerDeg());
		assertEquals(0.90, WheelParams.defaults(WheelSize.LARGE).travel(), 1.0e-12);
		assertEquals(25.0, WheelParams.defaults(WheelSize.LARGE).maxSpeed());
		assertEquals(20.0, WheelParams.defaults(WheelSize.LARGE).maxSteerDeg());
	}

	@Test
	void defaultsAreAlreadyWithinBounds() {
		for (WheelSize size : WheelSize.values()) {
			assertEquals(WheelParams.defaults(size), WheelParams.defaults(size).sanitized(size), size.suffix());
		}
	}

	@Test
	void derivedQuantitiesFollowTheDesignFormulas() {
		for (WheelSize size : WheelSize.values()) {
			WheelParams params = WheelParams.defaults(size);
			// k = 2 × % × k_ref : à 50 %, exactement k_ref.
			assertEquals(size.definition().stiffnessRef(), params.stiffness(size.definition()), 1.0e-6, size.suffix());
			assertEquals(0.8, params.dampingRatio(), 1.0e-12, "ζ = 40 / 50");
			assertEquals(0.8, params.friction(), 1.0e-12, "μ = 80 / 100");
			assertEquals(1.0, params.powerFraction(), 0.0);
		}
		WheelParams strong = WheelParams.defaults(WheelSize.SMALL).withStrengthPct(100, WheelSize.SMALL);
		assertEquals(2.0 * 250_000.0, strong.stiffness(WheelSize.SMALL.definition()), 1.0e-6);
	}

	@Test
	void travelBoundsAreMultiplesOfTheStep() {
		assertEquals(0.05, WheelParams.minTravel(WheelSize.SMALL), 1.0e-12);
		assertEquals(0.05, WheelParams.minTravel(WheelSize.MEDIUM), 1.0e-12);
		assertEquals(0.10, WheelParams.minTravel(WheelSize.LARGE), 1.0e-12);
		for (WheelSize size : WheelSize.values()) {
			double units = WheelParams.maxTravel(size) / WheelParams.LENGTH_STEP;
			assertEquals(Math.rint(units), units, 1.0e-9, "course max = multiple du pas : " + size.suffix());
		}
	}

	@Test
	void heightFollowsTheTravel() {
		assertEquals(0.20, WheelParams.maxHeight(0.40), 1.0e-12);
		assertEquals(0.45, WheelParams.maxHeight(0.90), 1.0e-12);
		assertEquals(0.0, WheelParams.maxHeight(0.05), 1.0e-12, "course d'un pas : la hauteur 0 seule");
		assertEquals(0.05, WheelParams.maxHeight(0.15), 1.0e-12);
		WheelParams raised = WheelParams.defaults(WheelSize.SMALL).withHeight(0.2, WheelSize.SMALL);
		assertEquals(0.2, raised.height(), 1.0e-12);
		// Réduire la course ramène la hauteur dans ± la moitié de la nouvelle course.
		WheelParams shorter = raised.withTravel(0.20, WheelSize.SMALL);
		assertEquals(0.20, shorter.travel(), 1.0e-12);
		assertEquals(0.10, shorter.height(), 1.0e-12);
		assertEquals(-0.10, WheelParams.defaults(WheelSize.SMALL).withTravel(0.2, WheelSize.SMALL).withHeight(-5.0, WheelSize.SMALL).height(), 1.0e-12);
	}

	@Test
	void sanitizingClampsEveryFieldAndReplacesNonFiniteValues() {
		WheelSize size = WheelSize.MEDIUM;
		WheelParams wild = new WheelParams(-4, 900, Double.NaN, Double.POSITIVE_INFINITY, 400, -2, 1.0e9, Double.NaN, true, true, false,
			false, true, false, 250, -250);
		WheelParams clean = wild.sanitized(size);
		assertEquals(WheelParams.MIN_STRENGTH_PCT, clean.strengthPct());
		assertEquals(100, clean.dampingPct());
		assertEquals(0.0, clean.height());
		assertEquals(0.60, clean.travel(), 1.0e-12, "non fini : valeur d'usine");
		assertEquals(100, clean.frictionPct());
		assertEquals(0, clean.powerPct());
		assertEquals(35.0, clean.maxSpeed(), "borne de la taille 2×2");
		assertEquals(25.0, clean.maxSteerDeg(), "non fini : valeur d'usine");
		assertEquals(100, clean.propulsionOverridePct());
		assertEquals(-100, clean.steeringOverridePct());
		assertTrue(clean.invertPropulsion() && clean.invertSteering() && clean.brake());
		assertFalse(clean.propulsion() || clean.steering() || clean.handbrake());
		assertEquals(0.0, WheelParams.defaults(size).withMaxSpeed(-3.0, size).maxSpeed());
		assertEquals(WheelParams.MAX_STEER_DEG, WheelParams.defaults(size).withMaxSteerDeg(80.0, size).maxSteerDeg());
		assertEquals(WheelParams.minTravel(WheelSize.LARGE), WheelParams.defaults(WheelSize.LARGE).withTravel(0.0, WheelSize.LARGE).travel(), 1.0e-12);
	}

	@Test
	void nbtRoundTripKeepsEveryField() {
		for (WheelSize size : WheelSize.values()) {
			WheelParams custom = WheelParams.defaults(size).withStrengthPct(75, size).withDampingPct(10, size).withTravel(WheelParams.minTravel(size) + 0.05, size)
				.withHeight(0.05, size).withFrictionPct(35, size).withPowerPct(60, size).withMaxSpeed(7.0, size).withMaxSteerDeg(12.0, size)
				.withInvertPropulsion(true).withInvertSteering(true).withPropulsion(false).withSteering(false).withBrake(true)
				.withHandbrake(false).withPropulsionOverridePct(-40, size).withSteeringOverridePct(55, size);
			Tag encoded = WheelParams.codec(size).encodeStart(NbtOps.INSTANCE, custom).getOrThrow();
			WheelParams decoded = WheelParams.codec(size).parse(NbtOps.INSTANCE, encoded).getOrThrow();
			assertEquals(custom, decoded, size.suffix());
		}
	}

	@Test
	void emptyNbtGivesTheFactoryDefaultsOfTheSize() {
		for (WheelSize size : WheelSize.values()) {
			WheelParams decoded = WheelParams.codec(size).parse(NbtOps.INSTANCE, new CompoundTag()).getOrThrow();
			assertEquals(WheelParams.defaults(size), decoded, size.suffix());
		}
	}

	@Test
	void tamperedNbtIsClampedOnRead() {
		CompoundTag tag = new CompoundTag();
		tag.putInt("strength", 100000);
		tag.putInt("friction", -7);
		tag.putDouble("travel", 99.0);
		tag.putDouble("max_speed", Double.NaN);
		tag.putInt("steering_override", 1000);
		WheelParams decoded = WheelParams.codec(WheelSize.SMALL).parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(100, decoded.strengthPct());
		assertEquals(0, decoded.frictionPct());
		assertEquals(0.40, decoded.travel(), 1.0e-12);
		assertEquals(15.0, decoded.maxSpeed());
		assertEquals(100, decoded.steeringOverridePct());
	}

	@Test
	void layoutPlacesTheWheelOutsideTheHousing() {
		for (WheelSize size : WheelSize.values()) {
			double offset = WheelLayout.axleOffset(size);
			double innerFace = offset - size.definition().width() / 2.0;
			assertEquals(0.5 + WheelLayout.STRUT_GAP, innerFace, 1.0e-12, "flanc intérieur à la jambe du carter : " + size.suffix());
			double axleDrop = size.definition().axleDrop();
			double travel = size.definition().maxTravel();
			assertEquals(axleDrop, WheelLayout.axleDepth(size, 0.0, 0.0), 0.0, "pleine détente");
			assertEquals(axleDrop - travel, WheelLayout.axleDepth(size, 0.0, travel), 1.0e-12, "pleine compression");
			// La hauteur réglée déplace toute la plage : positive, la roue descend (le véhicule monte) ; négative, elle remonte.
			double height = WheelParams.maxHeight(travel);
			assertEquals(axleDrop + height, WheelLayout.axleDepth(size, height, 0.0), 1.0e-12, "pleine détente, roue abaissée");
			assertEquals(axleDrop - height - travel, WheelLayout.axleDepth(size, -height, travel), 1.0e-12, "pleine compression, roue remontée");
		}
	}

	/** Garde au sol (bas de la roue sous le bas du carter) à charge nominale, réglages d'usine, compression statique déduite. */
	private static double nominalClearance(WheelSize size) {
		BlockDefinitions.WheelDefinition definition = size.definition();
		double compression = definition.nominalLoadKg() * 9.81 / WheelParams.defaults(size).stiffness(definition);
		return definition.axleDrop() + definition.radius() - 0.5 - compression;
	}

	/**
	 * Réglage de la 1×1 (WHEELS_DESIGN, « Réglage 1×1 ») : force motrice 30 kN pour toujours 50 kW (coude à 1,67 m/s), axe abaissé à
	 * 0,70 pour une garde au sol d'environ 0,55 bloc à charge nominale, donc au-dessus d'une dalle (0,5) ; 2×2 et 3×3 inchangées.
	 */
	@Test
	void smallWheelTuning() {
		BlockDefinitions.WheelDefinition small = WheelSize.SMALL.definition();
		assertEquals(30_000.0, small.maxForceN(), 0.0, "force motrice 30 kN");
		assertEquals(0.05, small.maxPowerMW(), 0.0, "la puissance reste 50 kW");
		assertEquals(0.70, small.axleDrop(), 0.0, "axe abaissé");
		assertEquals(0.40, small.maxTravel(), 0.0, "course inchangée");
		assertEquals(0.55, nominalClearance(WheelSize.SMALL), 0.02, "garde au sol à charge nominale ≈ 0,55");
		assertTrue(nominalClearance(WheelSize.SMALL) > 0.5, "au-dessus d'une dalle");
		assertEquals(60_000.0, WheelSize.MEDIUM.definition().maxForceN(), 0.0);
		assertEquals(200_000.0, WheelSize.LARGE.definition().maxForceN(), 0.0);
		assertEquals(0.15, WheelSize.MEDIUM.definition().maxPowerMW(), 0.0);
		assertEquals(0.45, WheelSize.LARGE.definition().maxPowerMW(), 0.0);
		assertEquals(1.15, nominalClearance(WheelSize.MEDIUM), 0.03, "2×2 : tableau");
		assertEquals(1.95, nominalClearance(WheelSize.LARGE), 0.03, "3×3 : tableau");
	}
}
