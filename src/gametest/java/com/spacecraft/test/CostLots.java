package com.spacecraft.test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Coût relevé en plusieurs lots de mesures, pour les tests de coût : chaque lot donne la médiane de ses mesures. Le coût retenu
 * ({@link #cost}) est la plus petite médiane de la première moitié des lots ou celle de la seconde, la plus grande des deux. Le bruit
 * d'une mesure en temps mural (code que la JVM recompile encore, pause du ramasse-miettes, autre programme qui prend le processeur) ne
 * fait qu'ajouter du temps, et pour un moment : la plus petite médiane l'écarte. Un vrai surcoût est dans tous les lots ; un coût qui
 * grimpe pendant la mesure est dans tous ceux de la seconde moitié.
 *
 * <p>Pour un coût seulement, jamais pour une <b>différence</b> de deux mesures : le bruit de la mesure retranchée la fait baisser, et
 * la plus petite médiane cacherait un surcoût. Une différence se juge sur la médiane de toutes ses paires.
 */
final class CostLots {
	private final long[] lot;
	private final long[] medians;
	private int inLot;
	private int closed;

	/** {@code lots} lots (au moins deux, un par moitié) de {@code lotSize} mesures. */
	CostLots(int lots, int lotSize) {
		if (lots < 2) {
			throw new IllegalArgumentException("au moins deux lots : " + lots);
		}
		this.lot = new long[lotSize];
		this.medians = new long[lots];
	}

	/** Lots de {@code lotSize} mesures déjà relevées, dans l'ordre ; leur nombre doit être un multiple de {@code lotSize}. */
	static CostLots of(List<Long> samples, int lotSize) {
		if (samples.isEmpty() || samples.size() % lotSize != 0) {
			throw new IllegalArgumentException(samples.size() + " mesures en lots de " + lotSize);
		}
		CostLots lots = new CostLots(samples.size() / lotSize, lotSize);
		samples.forEach(lots::add);
		return lots;
	}

	/** Ajoute une mesure (ns). */
	void add(long nanos) {
		if (full()) {
			throw new IllegalStateException("lots déjà pleins");
		}
		lot[inLot++] = nanos;
		if (inLot == lot.length) {
			long[] sorted = lot.clone();
			Arrays.sort(sorted);
			medians[closed++] = sorted[sorted.length / 2];
			inLot = 0;
		}
	}

	boolean full() {
		return closed == medians.length;
	}

	/** Coût retenu (ns) : la plus grande des plus petites médianes de chaque moitié des lots. Tous les lots doivent être pleins. */
	long cost() {
		if (!full()) {
			throw new IllegalStateException("mesure incomplète : " + closed + " lots sur " + medians.length);
		}
		int half = medians.length / 2;
		return Math.max(Arrays.stream(medians, 0, half).min().orElseThrow(), Arrays.stream(medians, half, medians.length).min().orElseThrow());
	}

	/** Toutes les médianes de lot, dans l'ordre des mesures (µs), pour le journal : un coût qui dérive ou qui hésite s'y voit. */
	String medians() {
		StringBuilder out = new StringBuilder();
		for (int i = 0; i < closed; i++) {
			out.append(i == 0 ? "" : " / ").append(String.format(Locale.ROOT, "%.2f", medians[i] / 1000.0));
		}
		return out.toString();
	}
}
