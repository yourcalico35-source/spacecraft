package com.spacecraft.ship.math;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;
import net.minecraft.core.BlockPos;
import org.joml.Vector3dc;

/**
 * Points rangés dans une grille grossière du monde, pour ne comparer chacun qu'à ses voisins (logique pure, audit de sécurité de la
 * 0.3.0). Les points d'un même vaisseau étant posés sur une grille d'un bloc, une cellule n'en contient que quelques-uns par vaisseau : le
 * coût d'une recherche de paires suit le nombre de points, pas leur carré.
 */
public final class PointGrid {
	private static final int NONE = -1;
	/** Côté minimal d'une cellule (blocs) : au plus quelques points d'un même vaisseau par cellule. */
	private static final double MIN_CELL = 1.0;
	/** Marge de recherche : l'arrondi d'une distance égale à la limite ne fait manquer aucune cellule. */
	private static final double SEARCH_MARGIN = 1.0e-6;
	/** Rang de cellule extrême : au-delà (coordonnée absurde, infinie), les points partagent la dernière cellule. */
	private static final double LAST_CELL = 1.0e9;

	private final double reach;
	private final double cell;
	/** Premier point de chaque cellule, puis chaînage dans l'ordre des rangs. */
	private final Long2IntOpenHashMap heads;
	private final int[] next;

	/** Range {@code count} points ; {@code radius} : distance (blocs) des voisins cherchés par {@link #forNeighbors}. */
	public PointGrid(int count, IntFunction<? extends Vector3dc> points, double radius) {
		reach = radius + SEARCH_MARGIN;
		// Au moins le diamètre de recherche : un voisinage ne déborde que sur deux cellules par axe.
		cell = Math.max(MIN_CELL, 2.0 * reach);
		heads = new Long2IntOpenHashMap(count);
		heads.defaultReturnValue(NONE);
		next = new int[count];
		for (int i = count - 1; i >= 0; i--) {
			Vector3dc point = points.apply(i);
			next[i] = heads.put(BlockPos.asLong(cellOf(point.x()), cellOf(point.y()), cellOf(point.z())), i);
		}
	}

	/**
	 * Passe à {@code visitor} le rang de chaque point des cellules voisines de {@code center} : tous ceux à {@code radius} blocs au plus, et
	 * quelques autres, à écarter d'après leur distance. Rangs croissants dans une cellule, cellules dans un ordre quelconque.
	 */
	public void forNeighbors(Vector3dc center, IntConsumer visitor) {
		int maxX = cellOf(center.x() + reach);
		int maxY = cellOf(center.y() + reach);
		int maxZ = cellOf(center.z() + reach);
		for (int x = cellOf(center.x() - reach); x <= maxX; x++) {
			for (int y = cellOf(center.y() - reach); y <= maxY; y++) {
				for (int z = cellOf(center.z() - reach); z <= maxZ; z++) {
					for (int i = heads.get(BlockPos.asLong(x, y, z)); i != NONE; i = next[i]) {
						visitor.accept(i);
					}
				}
			}
		}
	}

	/** Cellule d'une coordonnée. Hors des bornes de {@code BlockPos#asLong}, deux cellules partagent une clé : comparées pour rien. */
	private int cellOf(double coordinate) {
		return (int) Math.floor(Math.clamp(coordinate / cell, -LAST_CELL, LAST_CELL));
	}
}
