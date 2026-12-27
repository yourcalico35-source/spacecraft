package com.spacecraft.client.forcefield;

import net.minecraft.client.Minecraft;

/** Accès des tests client au suivi des champs de force. */
public final class ForceFieldProbe {
	private ForceFieldProbe() {
	}

	/** Durée (ns) du dernier relevé de silhouette. */
	public static long outlineNanos() {
		return ForceFieldCrossings.outlineNanos;
	}

	/** Temps moyen (ns) du suivi des voiles et de ce qui les traverse, pour un tick. */
	public static double tickNanos(Minecraft minecraft) {
		double best = Double.MAX_VALUE;
		for (int pass = 0; pass < 5; pass++) {
			long start = System.nanoTime();
			for (int i = 0; i < 500; i++) {
				ForceFieldCrossings.tick(minecraft);
			}
			best = Math.min(best, (System.nanoTime() - start) / 500.0);
		}
		return best;
	}
}
