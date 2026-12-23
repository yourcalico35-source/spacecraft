package com.spacecraft.camera;

/**
 * Hystérésis du halo (CAMERA_DESIGN, décision 5) : la cible s'allume après {@link #HIDDEN_TO_SHOW} ticks cachés consécutifs
 * et s'éteint après {@link #VISIBLE_TO_HIDE} ticks visibles consécutifs ; un tick contraire remet le compte à zéro. Évite le
 * clignotement au passage derrière un poteau ou le bord d'un toit. Java pur (JUnit), un état par cible.
 */
public final class HaloHysteresis {
	/** Ticks cachés consécutifs pour allumer. */
	public static final int HIDDEN_TO_SHOW = 2;
	/** Ticks visibles consécutifs pour éteindre. */
	public static final int VISIBLE_TO_HIDE = 4;

	private int run;
	private boolean shown;

	/** Avance d'un tick avec la visibilité mesurée ; renvoie vrai si le halo est allumé après ce tick. */
	public boolean update(boolean visible) {
		if (shown == visible) {
			// Mesure contraire à l'état affiché : elle s'accumule jusqu'au seuil de bascule.
			run++;
			if (run >= (shown ? VISIBLE_TO_HIDE : HIDDEN_TO_SHOW)) {
				shown = !shown;
				run = 0;
			}
		} else {
			run = 0;
		}
		return shown;
	}

	public boolean shown() {
		return shown;
	}

	/** Éteint et oublie la série en cours (changement de cible, caméra revenue à la première personne). */
	public void reset() {
		run = 0;
		shown = false;
	}
}
