package com.spacecraft.core;

import java.util.Locale;

/**
 * Mise en forme des grandeurs électriques pour l'affichage. Les valeurs internes sont en MW et MWh ; on affiche des kW
 * et des kWh en dessous de 1 MW (ou 1 MWh), avec trois chiffres significatifs : « 4.50 kW », « 40.0 kWh », « 280 kW »,
 * « 1.25 MW ». Les unités sont des symboles internationaux, identiques dans toutes les langues.
 */
public final class PowerFormat {
	private PowerFormat() {
	}

	/** Puissance donnée en MW : « 40.0 kW », « 280 kW », « 1.25 MW ». */
	public static String megawatts(double megawatts) {
		return scaled(megawatts, "kW", "MW");
	}

	/** Énergie donnée en MWh : « 3.70 kWh », « 40.0 kWh », « 1.20 MWh ». */
	public static String megawattHours(double megawattHours) {
		return scaled(megawattHours, "kWh", "MWh");
	}

	/**
	 * Stock et capacité dans une même unité et avec la même précision, choisies d'après la capacité :
	 * « 12.5 / 40.0 kWh », « 37 / 120 kWh », « 0.45 / 1.20 MWh ».
	 */
	public static String megawattHoursOf(double storedMWh, double capacityMWh) {
		boolean kilo = Math.abs(capacityMWh) < 0.9995;
		double scale = kilo ? 1000.0 : 1.0;
		String pattern = pattern(capacityMWh * scale);
		return String.format(Locale.ROOT, pattern, storedMWh * scale) + " / " + String.format(Locale.ROOT, pattern, capacityMWh * scale)
			+ (kilo ? " kWh" : " MWh");
	}

	/** Fraction (0–1) en pourcentage entier : « 80% ». */
	public static String percent(double ratio) {
		return Math.round(ratio * 100) + "%";
	}

	/** Valeur en unité « méga » affichée en kilo sous 1 (après arrondi : 0,9996 MW donne « 1.00 MW », pas « 1000 kW »). */
	private static String scaled(double mega, String kiloUnit, String megaUnit) {
		if (Math.abs(mega) < 0.9995) {
			return number(mega * 1000.0) + " " + kiloUnit;
		}
		return number(mega) + " " + megaUnit;
	}

	/** Trois chiffres significatifs, sans décimale au-delà de 100 ; « 0 » pour une valeur nulle. */
	static String number(double value) {
		if (Math.abs(value) < 5.0E-3) {
			return "0";
		}
		return String.format(Locale.ROOT, pattern(value), value);
	}

	private static String pattern(double value) {
		double magnitude = Math.abs(value);
		return magnitude < 9.995 ? "%.2f" : magnitude < 99.95 ? "%.1f" : "%.0f";
	}
}
