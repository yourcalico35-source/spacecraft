package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Lot R2 (WHEELS_DESIGN §3) : demande d'énergie des roues ({@link WheelService#request}). La roue a fourni {@code power} au facteur
 * d'énergie {@code energy} ; elle demande ce qu'elle fournirait à pleine énergie, au plus sa puissance : à source limitée {@code S},
 * le régime établi fournit alors {@code S} (et non {@code √(S·P)}, ce qui créerait de l'énergie).
 */
class WheelServiceTest {
	private static final double MAX = 450_000.0;

	@Test
	void requestIsThePowerAtFullEnergy() {
		assertEquals(200_000.0, WheelService.request(200_000.0, 1.0, MAX), 0.0, "pleine énergie : la puissance fournie");
		assertEquals(400_000.0, WheelService.request(200_000.0, 0.5, MAX), 1.0e-9, "moitié d'énergie : le double");
		assertEquals(MAX, WheelService.request(300_000.0, 0.5, MAX), 0.0, "au plus la puissance de la roue");
		assertEquals(0.0, WheelService.request(0.0, 0.5, MAX), 0.0, "repos, frein, roue libre : rien");
		assertEquals(0.0, WheelService.request(100_000.0, 0.0, MAX), 0.0, "sans énergie : rien (le facteur se rétablit seul)");
	}

	/** Boucle demande → satisfaction → force, un tick de retard : six roues de 450 kW sur une source de 1,5 MW. */
	@Test
	void limitedSourceIsNotExceededInSteadyState() {
		double supply = 1.5e6;
		double wanted = 6 * MAX;
		double energy = 1.0;
		double delivered = 0.0;
		for (int tick = 0; tick < 50; tick++) {
			delivered = wanted * energy;
			double demand = 6 * WheelService.request(delivered / 6, energy, MAX);
			energy = Math.min(1.0, supply / demand);
		}
		assertEquals(supply, delivered, 1.0, "régime établi : la source, pas plus");
		assertEquals(supply / wanted, energy, 1.0e-9, "facteur d'énergie S / P");
	}
}
