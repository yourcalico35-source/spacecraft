package com.spacecraft.client.space.ghost;

import com.spacecraft.client.ship.ClientShipState;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.List;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;

/**
 * File de poses d'un fantôme de la tranche voisine (P6c, étape 12), datées du tick serveur : même lecture que
 * {@link ClientShipState} (retard de {@value ClientShipState#INTERPOLATION_DELAY_TICKS} ticks pour toujours interpoler entre
 * deux poses connues, extrapolation bornée, correction progressive de la dérive d'horloge), pour qu'un fantôme et le vaisseau
 * réel qu'il relaie s'affichent au même instant. À chaque tick client : précédente ← courante, courante ← échantillon ; le
 * rendu interpole entre les deux. Thread client.
 *
 * @param <T> pose (immuable)
 */
final class GhostTimeline<T> {
	/** Mélange de deux poses et extrapolation d'une pose (vaisseaux : vitesses ; joueurs : tenue). */
	interface Blend<T> {
		T interpolate(T from, T to, double t);

		/** Pose {@code seconds} secondes (≥ 0) après la dernière connue. */
		T extrapolate(T last, double seconds);
	}

	/** Pose datée du tick serveur. */
	record Sample<T>(long tick, T value) {
	}

	private static final int MAX_SAMPLES = 64;
	/** Au-delà de cet écart (ticks) entre l'horloge locale et le serveur, recalage d'un coup. */
	private static final double RESYNC_THRESHOLD = 10.0;
	private static final double TICK_SECONDS = 0.05;

	private final ArrayDeque<Sample<T>> samples = new ArrayDeque<>();
	private final Blend<T> blend;
	private final int maxExtrapolationTicks;
	private double playbackTick = Double.NaN;
	private double clockError;
	private @Nullable T previous;
	private @Nullable T current;

	GhostTimeline(Blend<T> blend, int maxExtrapolationTicks) {
		this.blend = blend;
		this.maxExtrapolationTicks = maxExtrapolationTicks;
	}

	/** Une pose a été lue au moins une fois (le fantôme peut être dessiné). */
	boolean ready() {
		return current != null;
	}

	/** Ajoute une pose (insertion triée ; une pose du même tick remplace l'ancienne). */
	void add(long tick, T value) {
		Sample<T> sample = new Sample<>(tick, value);
		Sample<T> last = samples.peekLast();
		if (last == null || tick > last.tick()) {
			samples.addLast(sample);
		} else {
			ArrayDeque<Sample<T>> reordered = new ArrayDeque<>(samples.size() + 1);
			boolean inserted = false;
			for (Sample<T> existing : samples) {
				if (!inserted && tick <= existing.tick()) {
					reordered.addLast(sample);
					inserted = true;
					if (tick == existing.tick()) {
						continue;
					}
				}
				reordered.addLast(existing);
			}
			samples.clear();
			samples.addAll(reordered);
		}
		while (samples.size() > MAX_SAMPLES) {
			samples.removeFirst();
		}
		double target = tick - ClientShipState.INTERPOLATION_DELAY_TICKS - 1;
		if (Double.isNaN(playbackTick)) {
			playbackTick = target;
			current = value;
			previous = value;
		} else if (Math.abs(target - playbackTick) > RESYNC_THRESHOLD) {
			playbackTick = target;
		} else if (tick >= samples.peekLast().tick()) {
			clockError = target - playbackTick;
		}
	}

	/** Avance d'un tick (début du tick du niveau client, comme les vaisseaux). */
	void advance() {
		previous = current;
		if (Double.isNaN(playbackTick) || samples.isEmpty()) {
			return;
		}
		double correction = Math.clamp(clockError * 0.2, -0.1, 0.1);
		playbackTick += 1.0 + correction;
		clockError -= correction;
		current = sample(playbackTick);
		while (samples.size() > 2) {
			Iterator<Sample<T>> iterator = samples.iterator();
			iterator.next();
			if (iterator.next().tick() <= playbackTick) {
				samples.removeFirst();
			} else {
				break;
			}
		}
	}

	private T sample(double tick) {
		Sample<T> newest = samples.peekLast();
		if (tick >= newest.tick()) {
			double ticks = Math.min(tick - newest.tick(), maxExtrapolationTicks);
			return ticks > 0.0 ? blend.extrapolate(newest.value(), ticks * TICK_SECONDS) : newest.value();
		}
		Sample<T> after = null;
		Iterator<Sample<T>> descending = samples.descendingIterator();
		while (descending.hasNext()) {
			Sample<T> before = descending.next();
			if (before.tick() <= tick) {
				return blend.interpolate(before.value(), after.value(), (tick - before.tick()) / (double) (after.tick() - before.tick()));
			}
			after = before;
		}
		return samples.peekFirst().value();
	}

	/** Pose de rendu, entre la pose du tick précédent et la courante ({@link #ready()} requis). */
	T render(float partialTicks) {
		return blend.interpolate(previous, current, partialTicks);
	}

	T previous() {
		return previous;
	}

	T current() {
		return current;
	}

	double playbackTick() {
		return playbackTick;
	}

	double clockError() {
		return clockError;
	}

	/** Pose la plus récente reçue (la dernière du serveur), ou null si aucune n'est en attente. */
	@Nullable T newest() {
		Sample<T> last = samples.peekLast();
		return last == null ? null : last.value();
	}

	/** Poses en attente (copie), les plus anciennes d'abord. */
	List<Sample<T>> samples() {
		return List.copyOf(samples);
	}

	/**
	 * Reprend l'état complet d'une autre file (poses en attente, tête de lecture, dérive, poses précédente et courante), chaque
	 * pose transformée par {@code map} (changement de repère).
	 */
	void copyFrom(GhostTimeline<T> other, UnaryOperator<T> map) {
		samples.clear();
		for (Sample<T> sample : other.samples) {
			samples.addLast(new Sample<>(sample.tick(), map.apply(sample.value())));
		}
		playbackTick = other.playbackTick;
		clockError = other.clockError;
		previous = other.previous == null ? null : map.apply(other.previous);
		current = other.current == null ? null : map.apply(other.current);
	}

	/** Reprend une file complète (relais depuis un vaisseau réel) ; sans effet si elle n'a jamais été lue. */
	void restore(List<Sample<T>> restored, double playback, double error, T previousPose, T currentPose) {
		if (Double.isNaN(playback) || restored.isEmpty()) {
			return;
		}
		samples.clear();
		samples.addAll(restored);
		while (samples.size() > MAX_SAMPLES) {
			samples.removeFirst();
		}
		playbackTick = playback;
		clockError = error;
		previous = previousPose;
		current = currentPose;
	}
}
