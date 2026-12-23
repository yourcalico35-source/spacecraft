package com.spacecraft.core;

import java.util.Locale;

/**
 * Mise en forme d'une masse pour l'affichage : en kilogrammes entiers sous une tonne, en tonnes au-delà, avec deux décimales au plus et
 * sans zéro inutile : « 500 kg », « 3.3 t », « 1.25 t », « 16 t ». Symboles internationaux, comme {@link PowerFormat}.
 */
public final class MassFormat {
	private MassFormat() {
	}

	public static String kilograms(double kg) {
		long whole = Math.round(kg);
		if (whole < 1000) {
			return whole + " kg";
		}
		String tonnes = String.format(Locale.ROOT, "%.2f", whole / 1000.0);
		return tonnes.replaceAll("\\.?0+$", "") + " t";
	}
}
