package com.spacecraft.grid.power;

/**
 * Valeur reçue d'une résolution de réseau, horodatée au tick de jeu : elle ne vaut que pour le tick
 * de la résolution et le suivant (la grille résout en début de tick, les blocs travaillent ensuite).
 * Un nœud que plus aucun réseau ne résout (grille perdue, chunk devenu inaccessible) retombe ainsi
 * à 0 au lieu de garder indéfiniment sa dernière valeur. Logique pure, sans Minecraft.
 */
public final class SuppliedPower {
	/** Ticks pendant lesquels une résolution reste valable après celui où elle a eu lieu. */
	public static final long VALIDITY_TICKS = 1;

	private double value;
	private long tick = Long.MIN_VALUE;

	/** Enregistre la valeur résolue au tick {@code gameTime}. */
	public void set(double value, long gameTime) {
		this.value = value;
		this.tick = gameTime;
	}

	/** Une résolution date-t-elle de ce tick ou du précédent ? */
	public boolean valid(long gameTime) {
		return tick != Long.MIN_VALUE && gameTime >= tick && gameTime - tick <= VALIDITY_TICKS;
	}

	/** Valeur résolue si elle date de ce tick ou du précédent, sinon 0. */
	public double get(long gameTime) {
		if (tick == Long.MIN_VALUE || gameTime < tick || gameTime - tick > VALIDITY_TICKS) {
			return 0;
		}
		return value;
	}
}
