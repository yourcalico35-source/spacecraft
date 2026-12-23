package com.spacecraft.combat;

/**
 * Cadence de tir (P9_DESIGN §8.2), pure : au plus un tir toutes les {@code cooldownTicks} ticks. Transitoire (non
 * sauvegardée) : une arme rechargée peut tirer tout de suite.
 */
public final class FireCadence {
	private static final long NEVER = Long.MIN_VALUE;

	private final int cooldownTicks;
	private long lastShot = NEVER;

	public FireCadence(int cooldownTicks) {
		this.cooldownTicks = Math.max(1, cooldownTicks);
	}

	public int cooldownTicks() {
		return cooldownTicks;
	}

	/** Peut-on tirer au tick {@code tick} ? Une horloge revenue en arrière (rechargement) libère la cadence. */
	public boolean ready(long tick) {
		return lastShot == NEVER || tick - lastShot >= cooldownTicks || tick < lastShot;
	}

	public void fired(long tick) {
		lastShot = tick;
	}

	/** Tirs au plus pendant {@code ticks} ticks consécutifs de gâchette tenue, le premier au premier tick. */
	public static int shotsIn(int ticks, int cooldownTicks) {
		if (ticks <= 0) {
			return 0;
		}
		return (ticks - 1) / Math.max(1, cooldownTicks) + 1;
	}
}
