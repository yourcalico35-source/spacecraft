package com.spacecraft.grid.power;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Comptabilité du combustible d'un réacteur (P6B_DESIGN §5.1), logique pure : l'énergie restante du lingot entamé
 * ({@link #fuelMWh()}) et les lingots entiers de l'inventaire. La combustion suit la puissance réellement tirée par le
 * réseau ({@code PowerProducer#onOutput}) : un lingot entier n'est entamé que quand le précédent est épuisé.
 */
public final class ReactorFuel {
	/** En dessous, un déficit est un résidu d'arrondi : il n'entame pas un nouveau lingot. */
	private static final double EPSILON = 1.0E-12;

	/** Fournit les lingots entiers (inventaire du réacteur) : en retire un, s'il y en a. */
	public interface IngotSupply {
		/** Lingots entiers disponibles. */
		int ingots();

		/** Retire un lingot ; faux s'il n'y en avait plus. */
		boolean takeOne();
	}

	private double fuelMWh;

	/** Énergie restante du lingot entamé (MWh). */
	public double fuelMWh() {
		return fuelMWh;
	}

	public void setFuelMWh(double fuelMWh) {
		this.fuelMWh = Double.isFinite(fuelMWh) ? Math.clamp(fuelMWh, 0.0, BlockDefinitions.URANIUM_INGOT_MWH) : 0.0;
	}

	/** Énergie totale disponible (MWh) avec {@code ingots} lingots entiers. */
	public double totalMWh(int ingots) {
		return fuelMWh + ingots * BlockDefinitions.URANIUM_INGOT_MWH;
	}

	/** Puissance disponible sur une durée {@code dtHours} : la sortie maximale, bornée par le combustible. */
	public double available(double maxOutputMW, int ingots, double dtHours) {
		return Math.min(maxOutputMW, totalMWh(ingots) / dtHours);
	}

	/**
	 * Brûle {@code outputMW × dtHours} : le lingot entamé d'abord, puis autant de lingots entiers qu'il faut. Renvoie le
	 * nombre de lingots retirés de l'inventaire.
	 */
	public int burn(double outputMW, double dtHours, IngotSupply supply) {
		if (!(outputMW > 0.0)) {
			return 0;
		}
		fuelMWh -= outputMW * dtHours;
		int taken = 0;
		while (fuelMWh < -EPSILON && supply.takeOne()) {
			fuelMWh += BlockDefinitions.URANIUM_INGOT_MWH;
			taken++;
		}
		if (fuelMWh < 0.0) {
			fuelMWh = 0.0;
		}
		return taken;
	}
}
