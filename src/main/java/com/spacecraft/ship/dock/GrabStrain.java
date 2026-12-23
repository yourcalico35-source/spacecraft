package com.spacecraft.ship.dock;

import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Tension d'une saisie par patin (remorquage, P8_DESIGN §5.6), logique pure. {@code F} est la poussée que commande le pilote du
 * vaisseau saisi (ses seuls propulseurs), {@code n} la normale de séparation : la face des patins du remorqueur, en repère monde
 * (le vaisseau saisi s'en va dans ce sens). Tension = {@code |F|} si {@code F·n ≥ 0}, sinon {@code |F − (F·n)n|} : pousser contre
 * le remorqueur ne compte pas, le cisaillement compte. Ni le poids ni les accélérations du remorqueur ne comptent (le remorquage
 * à 20 m/s ne lâche pas), écart volontaire à Space Engineers. La saisie cède quand la tension dépasse la tenue des patins
 * ({@link #holdNewtons}) pendant {@link #BREAKAWAY_TICKS} ticks d'affilée.
 */
public final class GrabStrain {
	/** Ticks d'affilée au-dessus de la tenue pour s'arracher (1 s). */
	public static final int BREAKAWAY_TICKS = 20;
	/** Après un arrachement, saisie avec P de la même paire refusée pendant ces ticks (5 s). */
	public static final int GRAB_COOLDOWN_TICKS = 100;
	private static final double EPS = 1.0e-9;

	private GrabStrain() {
	}

	/**
	 * Tension (N) de la poussée {@code force} (N, repère monde) sur la normale {@code normal} (normalisée ici ; nulle, faces de
	 * patins qui s'annulent : la poussée entière, par prudence).
	 */
	public static double strain(Vector3dc force, Vector3dc normal) {
		double length = normal.length();
		if (length < EPS) {
			return force.length();
		}
		Vector3d n = new Vector3d(normal).div(length);
		double along = force.dot(n);
		if (along >= 0.0) {
			return force.length();
		}
		return new Vector3d(force).fma(-along, n).length();
	}

	/** Tenue (N) de {@code pads} patins réglés à {@code kiloNewtons} chacun ; réglage nul ou négatif : incassable (+∞). */
	public static double holdNewtons(int kiloNewtons, int pads) {
		if (kiloNewtons <= 0) {
			return Double.POSITIVE_INFINITY;
		}
		return kiloNewtons * 1000.0 * Math.max(1, pads);
	}

	/** La tension dépasse-t-elle la tenue ? */
	public static boolean breaks(double strain, double hold) {
		return strain > hold;
	}
}
