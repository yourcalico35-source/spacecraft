package com.spacecraft.test.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.joml.Vector3d;

/**
 * Suivi d'un point affiché d'un vaisseau d'un tick client à l'autre (P8 lot G : continuité à la scission). Chaque échantillon
 * porte le tick du niveau client : quand le client exécute deux ticks entre deux échantillons du test (rattrapage), le pas est
 * ramené à un tick au lieu de passer pour un saut.
 */
final class PoseTrack {
	record Sample(long tick, Vector3d position) {
	}

	/** Pas moyen par tick {@code velocity} (bloc par tick) entre deux échantillons distants de {@code ticks} ticks. */
	private record Step(Vector3d velocity, long ticks) {
	}

	private final List<Sample> samples = new ArrayList<>();

	void add(long tick, Vector3d position) {
		samples.add(new Sample(tick, new Vector3d(position)));
	}

	/** Les échantillons des ticks {@code ≤ lastTick} seulement (fenêtre d'analyse). */
	PoseTrack until(long lastTick) {
		PoseTrack head = new PoseTrack();
		for (Sample sample : samples) {
			if (sample.tick() <= lastTick) {
				head.samples.add(sample);
			}
		}
		return head;
	}

	/** Tick du dernier échantillon, ou {@link Long#MIN_VALUE}. */
	long lastTick() {
		return samples.isEmpty() ? Long.MIN_VALUE : samples.getLast().tick();
	}

	/** Pas par tick entre échantillons successifs (vitesse affichée, bloc par tick) ; un échantillon du même tick est ignoré. */
	private List<Step> velocities() {
		List<Step> velocities = new ArrayList<>();
		for (int i = 1; i < samples.size(); i++) {
			long ticks = samples.get(i).tick() - samples.get(i - 1).tick();
			if (ticks > 0) {
				velocities.add(new Step(new Vector3d(samples.get(i).position()).sub(samples.get(i - 1).position()).div(ticks), ticks));
			}
		}
		return velocities;
	}

	/**
	 * Plus grande variation du pas d'un tick à l'autre (bloc) : un saut visible s'y lit directement. Autour d'un rattrapage, la
	 * variation est rapportée à l'intervalle entre les milieux des deux pas (1,5 tick entre un pas moyen sur deux ticks et le
	 * suivant) : sans cela, une accélération régulière y paraîtrait moitié plus forte.
	 */
	double maxJerk() {
		List<Step> velocities = velocities();
		double worst = 0.0;
		for (int i = 1; i < velocities.size(); i++) {
			double spacing = (velocities.get(i).ticks() + velocities.get(i - 1).ticks()) / 2.0;
			worst = Math.max(worst, velocities.get(i).velocity().distance(velocities.get(i - 1).velocity()) / spacing);
		}
		return worst;
	}

	double meanStep() {
		List<Step> velocities = velocities();
		double sum = 0.0;
		for (Step step : velocities) {
			sum += step.velocity().length();
		}
		return velocities.isEmpty() ? 0.0 : sum / velocities.size();
	}

	/** Pas par tick, pour le journal. */
	String steps() {
		StringBuilder text = new StringBuilder();
		for (Step step : velocities()) {
			text.append(String.format(Locale.ROOT, "%.3f ", step.velocity().length()));
		}
		return text.toString().trim();
	}
}
