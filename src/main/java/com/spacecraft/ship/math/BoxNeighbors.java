package com.spacecraft.ship.math;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.phys.AABB;

/**
 * Vaisseaux voisins d'après leurs boîtes (logique pure, audit de sécurité de la 0.3.0) : premier élagage des recherches de paires de blocs
 * d'un vaisseau à l'autre (blocs de fusion, connecteurs), une fois par vaisseau au lieu d'une fois par paire de blocs.
 */
public final class BoxNeighbors {
	/** Marge entre deux boîtes voisines (blocs). */
	public static final double MARGIN = 1.0;
	/** Marge du balayage : l'arrondi d'un écart égal à la limite ne fait manquer aucune paire. */
	private static final double SWEEP_MARGIN = 1.0e-6;

	private BoxNeighbors() {
	}

	/** Boîtes assez proches pour que deux blocs se fassent face ; {@code a} est celle du premier vaisseau de la liste. */
	public static boolean close(AABB a, AABB b) {
		return a.inflate(MARGIN).intersects(b);
	}

	/**
	 * Vaisseaux dont la boîte est proche de celle d'au moins un autre. Boîtes triées par leur bord ouest : une seule comparaison par
	 * paire de vaisseaux, et aucune pour ceux que l'axe des X sépare déjà.
	 */
	public static boolean[] anyClose(List<AABB> bounds) {
		int count = bounds.size();
		boolean[] near = new boolean[count];
		if (count < 2) {
			return near;
		}
		Integer[] order = new Integer[count];
		Arrays.setAll(order, i -> i);
		Arrays.sort(order, (a, b) -> Double.compare(bounds.get(a).minX, bounds.get(b).minX));
		for (int i = 0; i < count; i++) {
			int a = order[i];
			double reach = bounds.get(a).maxX + MARGIN + SWEEP_MARGIN;
			for (int j = i + 1; j < count && bounds.get(order[j]).minX <= reach; j++) {
				int b = order[j];
				if ((!near[a] || !near[b]) && close(bounds.get(Math.min(a, b)), bounds.get(Math.max(a, b)))) {
					near[a] = true;
					near[b] = true;
				}
			}
		}
		return near;
	}
}
