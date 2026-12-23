package com.spacecraft.core.definition;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Débits d'hydrogène documentés des propulseurs H2, figés indépendamment de {@link BlockDefinitions#hydrogenFlow} : le GameTest
 * de consommation ({@code ThrusterChecks#thrustOfAnySize}) prend cette même fonction pour oracle, il ne verrait donc pas un
 * changement de la formule ou des définitions. Valeurs de la Javadoc de {@link BlockDefinitions}, de {@code docs/CONTENT.md} et
 * du tableau des propulseurs de {@code docs/MULTICELL_DESIGN.md} (arrondies au dixième, d'où la tolérance).
 */
class HydrogenFlowTest {
	/** Écart admis sur une valeur arrondie au dixième dans la doc. */
	private static final double ROUNDED = 0.05;

	@Test
	void smallHydrogenThrusterBurnsTenLitresPerTick() {
		assertEquals(10.0, BlockDefinitions.hydrogenFlow(BlockDefinitions.HYDROGEN_THRUSTER), 1.0e-9, "petit propulseur H2 (L/tick)");
	}

	@Test
	void largeHydrogenThrusterBurnsSixtySixPointSevenLitresPerTick() {
		assertEquals(66.7, BlockDefinitions.hydrogenFlow(BlockDefinitions.LARGE_HYDROGEN_THRUSTER), ROUNDED, "gros propulseur H2 (L/tick)");
		assertEquals(7.36e6, BlockDefinitions.LARGE_HYDROGEN_THRUSTER.maxThrustN(), ROUNDED * 1.0e5, "poussée du gros (N, 7,36 MN documentés)");
	}

	@Test
	void flowPerNewtonIsTheSameForBothSizes() {
		double small = BlockDefinitions.hydrogenFlow(BlockDefinitions.HYDROGEN_THRUSTER) / BlockDefinitions.HYDROGEN_THRUSTER.maxThrustN();
		double large = BlockDefinitions.hydrogenFlow(BlockDefinitions.LARGE_HYDROGEN_THRUSTER) / BlockDefinitions.LARGE_HYDROGEN_THRUSTER.maxThrustN();
		assertEquals(small, large, small * 1.0e-12, "même rendement par newton");
	}
}
