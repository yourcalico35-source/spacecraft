package com.spacecraft.logic;

/**
 * Décompte d'une minuterie (P9_DESIGN §6.2), logique pure testée en JUnit : délai en ticks, ticks restants, en cours.
 *
 * <p>Ordre dans un tick : la file des actions différées ({@code ActionService#tickDeferred}, début du tick du niveau) passe
 * avant les block entities. Un {@link #start} exécuté au début du tick {@code S} donne donc un déclenchement au tick
 * {@code S + délai − 1} ({@link #tick} décompte dès le tick du démarrage). Comme « démarrer » est une action différée
 * (accordée au tick {@code T0}, exécutée en {@code T0 + 1}), la minuterie se déclenche exactement {@code délai} ticks après la
 * demande ; et une liste qui se relance elle-même (démarrer sur soi) donne une période d'exactement {@code délai} ticks.
 */
public final class TimerState {
	private int delay;
	private int remaining;
	private boolean running;

	public TimerState(int delay) {
		this.delay = Math.max(1, delay);
	}

	public int delay() {
		return delay;
	}

	/** Nouveau délai (au moins un tick) ; un décompte en cours n'est pas modifié. Vrai s'il a changé. */
	public boolean setDelay(int delay) {
		int clamped = Math.max(1, delay);
		if (clamped == this.delay) {
			return false;
		}
		this.delay = clamped;
		return true;
	}

	public int remaining() {
		return remaining;
	}

	public boolean running() {
		return running;
	}

	/** Démarre le décompte ; sans effet (faux) si la minuterie tourne déjà. */
	public boolean start() {
		if (running) {
			return false;
		}
		running = true;
		remaining = delay;
		return true;
	}

	/** Arrête et remet à zéro ; faux si elle était déjà arrêtée. */
	public boolean stop() {
		if (!running) {
			return false;
		}
		running = false;
		remaining = 0;
		return true;
	}

	/** Un tick de décompte ; vrai au tick où la minuterie se déclenche (elle s'arrête alors). */
	public boolean tick() {
		if (!running) {
			return false;
		}
		if (--remaining <= 0) {
			running = false;
			remaining = 0;
			return true;
		}
		return false;
	}

	/** Relit un état sauvegardé (délai d'au moins un tick ; un décompte sans tick restant est arrêté). */
	public void restore(int delay, int remaining, boolean running) {
		this.delay = Math.max(1, delay);
		this.running = running && remaining > 0;
		this.remaining = this.running ? remaining : 0;
	}
}
