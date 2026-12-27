package com.spacecraft.space.gravity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Champ d'un générateur de gravité artificielle (P6B_DESIGN §6.1), dans le repère de sa grille (position monde pour une
 * grille statique, locale à bord) : une boîte alignée sur les axes de la grille, centrée sur le bloc, de demi-côtés
 * {@code hx, hy, hz} blocs (au-delà de la moitié du bloc central), qui tire selon {@code pull} avec l'intensité
 * {@code strength} (en g, négative : pousse dans l'autre sens). L'angle ne tourne que l'attraction, jamais la boîte. Immuable : partagé
 * tel quel entre threads.
 *
 * @param active alimenté, fonctionnel et en marche (binaire, synchronisé : même résultat côté client et serveur)
 */
public record GravityFieldSpec(BlockPos center, GravityPull pull, int hx, int hy, int hz, float strength, boolean active) {
	public GravityFieldSpec {
		center = center.immutable();
	}

	/** Champ sans inclinaison, qui tire vers une face. */
	public GravityFieldSpec(BlockPos center, Direction down, int hx, int hy, int hz, float strength, boolean active) {
		this(center, GravityPull.straight(down), hx, hy, hz, strength, active);
	}

	/** Le point (repère de la grille) est-il dans la boîte du champ ? */
	public boolean contains(double x, double y, double z) {
		return Math.abs(x - (center.getX() + 0.5)) <= hx + 0.5
			&& Math.abs(y - (center.getY() + 0.5)) <= hy + 0.5
			&& Math.abs(z - (center.getZ() + 0.5)) <= hz + 0.5;
	}

	/** Volume de la boîte (blocs). */
	public long volume() {
		return (2L * hx + 1) * (2L * hy + 1) * (2L * hz + 1);
	}

	/** Copie avec un autre état actif. */
	public GravityFieldSpec withActive(boolean active) {
		return active == this.active ? this : new GravityFieldSpec(center, pull, hx, hy, hz, strength, active);
	}
}
