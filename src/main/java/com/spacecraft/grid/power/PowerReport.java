package com.spacecraft.grid.power;

import java.util.Arrays;

/**
 * Bilan immuable d'une résolution de {@link PowerNetwork} (MW et MWh).
 * Sert à l'affichage (écrans, commande) et à la synchronisation client.
 */
public final class PowerReport {
	public static final PowerReport EMPTY = new PowerReport(0, 0, 0, 0, 0, 0, 0, 0, 0,
		new double[PowerPriority.count()], filled(1.0), 0, 0, 0);

	private final double renewableAvailable;
	private final double fuelAvailable;
	private final double batteryOutputAvailable;
	private final double renewableUsed;
	private final double fuelUsed;
	private final double batteryDischarge;
	private final double batteryCharge;
	private final double storedMWh;
	private final double capacityMWh;
	private final double[] demand;
	private final double[] satisfaction;
	private final int producers;
	private final int consumers;
	private final int storages;

	public PowerReport(double renewableAvailable, double fuelAvailable, double batteryOutputAvailable,
		double renewableUsed, double fuelUsed, double batteryDischarge, double batteryCharge,
		double storedMWh, double capacityMWh, double[] demand, double[] satisfaction,
		int producers, int consumers, int storages) {
		if (demand.length != PowerPriority.count() || satisfaction.length != PowerPriority.count()) {
			throw new IllegalArgumentException("Un tableau par priorité attendu");
		}
		this.renewableAvailable = renewableAvailable;
		this.fuelAvailable = fuelAvailable;
		this.batteryOutputAvailable = batteryOutputAvailable;
		this.renewableUsed = renewableUsed;
		this.fuelUsed = fuelUsed;
		this.batteryDischarge = batteryDischarge;
		this.batteryCharge = batteryCharge;
		this.storedMWh = storedMWh;
		this.capacityMWh = capacityMWh;
		this.demand = demand.clone();
		this.satisfaction = satisfaction.clone();
		this.producers = producers;
		this.consumers = consumers;
		this.storages = storages;
	}

	private static double[] filled(double value) {
		double[] array = new double[PowerPriority.count()];
		Arrays.fill(array, value);
		return array;
	}

	/** Production renouvelable disponible (solaire au soleil actuel). */
	public double renewableAvailable() {
		return renewableAvailable;
	}

	/** Puissance maximale des générateurs à carburant. */
	public double fuelAvailable() {
		return fuelAvailable;
	}

	/** Puissance que les batteries pouvaient fournir. */
	public double batteryOutputAvailable() {
		return batteryOutputAvailable;
	}

	/** Renouvelable effectivement prélevé (consommateurs + recharge). */
	public double renewableUsed() {
		return renewableUsed;
	}

	public double fuelUsed() {
		return fuelUsed;
	}

	public double batteryDischarge() {
		return batteryDischarge;
	}

	public double batteryCharge() {
		return batteryCharge;
	}

	public double storedMWh() {
		return storedMWh;
	}

	public double capacityMWh() {
		return capacityMWh;
	}

	public double demand(PowerPriority priority) {
		return demand[priority.ordinal()];
	}

	/** Fraction servie de la classe, 1 si elle ne demandait rien. */
	public double satisfaction(PowerPriority priority) {
		return satisfaction[priority.ordinal()];
	}

	public int producers() {
		return producers;
	}

	public int consumers() {
		return consumers;
	}

	public int storages() {
		return storages;
	}

	/** Production hors batteries (renouvelable + carburant), recharge comprise. */
	public double generation() {
		return renewableUsed + fuelUsed;
	}

	/** Production maximale hors batteries. */
	public double generationAvailable() {
		return renewableAvailable + fuelAvailable;
	}

	public double totalDemand() {
		double total = 0;
		for (double value : demand) {
			total += value;
		}
		return total;
	}

	/** Puissance réellement livrée aux consommateurs (hors recharge des batteries). */
	public double totalSupplied() {
		double total = 0;
		for (int i = 0; i < demand.length; i++) {
			total += demand[i] * satisfaction[i];
		}
		return total;
	}

	/** Flux net des batteries : positif en charge, négatif en décharge. */
	public double batteryFlow() {
		return batteryCharge - batteryDischarge;
	}

	public double chargeRatio() {
		return capacityMWh > 0 ? storedMWh / capacityMWh : 0;
	}

	/** Vrai si une classe qui demandait de l'énergie n'est pas entièrement servie. */
	public boolean hasShortage() {
		for (int i = 0; i < demand.length; i++) {
			if (demand[i] > 0 && satisfaction[i] < 0.999) {
				return true;
			}
		}
		return false;
	}
}
