package com.spacecraft.core;

import java.util.Locale;

/** Mise en forme des quantités de gaz (litres) pour l'affichage : « 8.3 L », « 12400 L ». */
public final class GasFormat {
	private GasFormat() {
	}

	public static String litres(double litres) {
		double value = Math.max(0.0, litres);
		return String.format(Locale.ROOT, value < 9.95 ? "%.1f L" : "%.0f L", value);
	}

	/** Contenu et capacité : « 12400 / 20000 L ». */
	public static String litresOf(double litres, double capacity) {
		return String.format(Locale.ROOT, "%.0f / %.0f L", Math.max(0.0, litres), Math.max(0.0, capacity));
	}
}
