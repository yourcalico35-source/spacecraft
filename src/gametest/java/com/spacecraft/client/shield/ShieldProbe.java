package com.spacecraft.client.shield;

/** Accès des tests client au rendu des boucliers. */
public final class ShieldProbe {
	private ShieldProbe() {
	}

	/** Temps (ns) passé sur les boucliers à la dernière image : suivi, forme et dessin préparé. */
	public static double frameNanos() {
		return ShieldRenderer.lastNanos;
	}

	/** Boucliers suivis. */
	public static int known() {
		return ShieldRenderer.known();
	}

	/** Générateurs qui ronronnent. */
	public static int humming() {
		return ShieldHum.playing();
	}
}
