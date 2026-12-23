package com.spacecraft.grid.power;

/** Stockage (batterie) : se décharge en dernier recours et se recharge avec le surplus. */
public interface PowerStorage {
	/** Énergie stockée, en MWh. */
	double stored();

	/** Capacité, en MWh. */
	double capacity();

	/** Puissance de charge maximale, en MW. */
	double maxInput();

	/** Puissance de décharge maximale, en MW. */
	double maxOutput();

	/**
	 * Applique le résultat de la résolution.
	 *
	 * @param storedMWh nouvelle énergie stockée
	 * @param flowMW    flux du tick : positif en charge, négatif en décharge
	 */
	void onStorageResolved(double storedMWh, double flowMW);
}
