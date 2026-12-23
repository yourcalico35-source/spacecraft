package com.spacecraft.ship;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntArrays;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;
import org.jspecify.annotations.Nullable;

/**
 * Index spatial par colonnes (audit de sécurité du 2026-12-05, 5.H1) : des clés entières rangées, selon leur boîte en x et z, dans
 * des colonnes carrées de {@value #CELL} blocs. Une requête rend les clés dont la boîte <em>peut</em> recouper la sienne : un
 * sur-ensemble exact (deux intervalles fermés qui se recoupent, même en un point, ont toujours une colonne commune), trié par clé
 * croissante et sans doublon. L'appelant fait ensuite son test exact, dans l'ordre des clés.
 * <ul>
 *   <li>Une boîte non finie, ou qui couvrirait plus de {@value #MAX_CELLS} colonnes, est rangée à part et rendue par toute
 *       requête.</li>
 *   <li>Une requête non finie, ou qui couvrirait plus de {@value #MAX_QUERY_CELLS} colonnes, est refusée : l'appelant parcourt
 *       alors toutes ses entrées, comme avant l'index.</li>
 * </ul>
 * Pur (aucune dépendance au jeu), testé en JUnit. Un seul thread.
 */
public final class SpatialColumns {
	/** Côté d'une colonne (blocs), puissance de deux. */
	public static final int CELL = 32;
	private static final int SHIFT = Integer.numberOfTrailingZeros(CELL);
	/** Colonnes couvertes au plus par une entrée rangée normalement. */
	public static final int MAX_CELLS = 64;
	/** Colonnes couvertes au plus par une requête servie par l'index. */
	public static final int MAX_QUERY_CELLS = 256;
	/** Colonne la plus éloignée de l'origine que l'index range (bien au-delà de la bordure du monde, ±30 millions de blocs). */
	private static final long MAX_COLUMN = 1L << 26;

	/** Clés par colonne ({@link #columnKey}). */
	private final Long2ObjectOpenHashMap<IntArrayList> cells = new Long2ObjectOpenHashMap<>();
	/** Colonnes de chaque clé rangée normalement : {minX, minZ, maxX, maxZ} (bornes comprises). */
	private final Int2ObjectOpenHashMap<int[]> areas = new Int2ObjectOpenHashMap<>();
	/** Clés rangées à part (boîte non finie ou trop étendue). */
	private final IntOpenHashSet wide = new IntOpenHashSet();

	/** Range (ou déplace) la clé selon sa boîte en x et z. */
	public void put(int key, double minX, double minZ, double maxX, double maxZ) {
		int[] wanted = area(minX, minZ, maxX, maxZ, MAX_CELLS);
		int[] current = areas.get(key);
		if (wanted != null && current != null && Arrays.equals(wanted, current)) {
			return;
		}
		remove(key);
		if (wanted == null) {
			wide.add(key);
			return;
		}
		areas.put(key, wanted);
		for (int x = wanted[0]; x <= wanted[2]; x++) {
			for (int z = wanted[1]; z <= wanted[3]; z++) {
				cells.computeIfAbsent(columnKey(x, z), k -> new IntArrayList(2)).add(key);
			}
		}
	}

	/** Range la clé à part : rendue par toute requête. */
	public void putWide(int key) {
		if (!wide.contains(key)) {
			remove(key);
			wide.add(key);
		}
	}

	public void remove(int key) {
		if (wide.remove(key)) {
			return;
		}
		int[] area = areas.remove(key);
		if (area == null) {
			return;
		}
		for (int x = area[0]; x <= area[2]; x++) {
			for (int z = area[1]; z <= area[3]; z++) {
				long column = columnKey(x, z);
				IntArrayList list = cells.get(column);
				if (list != null) {
					list.rem(key);
					if (list.isEmpty()) {
						cells.remove(column);
					}
				}
			}
		}
	}

	public boolean contains(int key) {
		return wide.contains(key) || areas.containsKey(key);
	}

	public int size() {
		return wide.size() + areas.size();
	}

	public void clear() {
		cells.clear();
		areas.clear();
		wide.clear();
	}

	/**
	 * Clés dont la boîte peut recouper {@code [minX, maxX] × [minZ, maxZ]}, triées et sans doublon, dans {@code out} (vidée d'abord).
	 * Faux, {@code out} vide, si la requête est refusée (non finie ou trop étendue) : l'appelant doit tout parcourir.
	 */
	public boolean query(double minX, double minZ, double maxX, double maxZ, IntArrayList out) {
		return query(minX, minZ, maxX, maxZ, MAX_QUERY_CELLS, out);
	}

	/** Comme {@link #query(double, double, double, double, IntArrayList)}, refusée au-delà de {@code maxCells} colonnes. */
	public boolean query(double minX, double minZ, double maxX, double maxZ, int maxCells, IntArrayList out) {
		out.clear();
		// Sans allocation (garde des coques : requête à chaque fin de tick de chaque joueur).
		if (!fits(minX, minZ, maxX, maxZ, maxCells)) {
			return false;
		}
		int x0 = (int) column(minX);
		int z0 = (int) column(minZ);
		int x1 = (int) column(maxX);
		int z1 = (int) column(maxZ);
		for (int x = x0; x <= x1; x++) {
			for (int z = z0; z <= z1; z++) {
				IntArrayList list = cells.get(columnKey(x, z));
				if (list != null) {
					out.addAll(list);
				}
			}
		}
		if (!wide.isEmpty()) {
			out.addAll(wide);
		}
		if (out.size() > 1) {
			int[] keys = out.elements();
			IntArrays.quickSort(keys, 0, out.size());
			int unique = 1;
			for (int i = 1; i < out.size(); i++) {
				if (keys[i] != keys[unique - 1]) {
					keys[unique++] = keys[i];
				}
			}
			out.size(unique);
		}
		return true;
	}

	/**
	 * Colonnes couvertes (bornes comprises), ou null : boîte non finie, inversée, hors de ±{@value #MAX_COLUMN} colonnes, ou plus de
	 * {@code limit} colonnes.
	 */
	private static int @Nullable [] area(double minX, double minZ, double maxX, double maxZ, int limit) {
		if (!fits(minX, minZ, maxX, maxZ, limit)) {
			return null;
		}
		return new int[] {(int) column(minX), (int) column(minZ), (int) column(maxX), (int) column(maxZ)};
	}

	/** La boîte couvre-t-elle au plus {@code limit} colonnes valides ({@link #area}, sans allocation) ? */
	private static boolean fits(double minX, double minZ, double maxX, double maxZ, int limit) {
		if (!Double.isFinite(minX) || !Double.isFinite(minZ) || !Double.isFinite(maxX) || !Double.isFinite(maxZ) || maxX < minX || maxZ < minZ) {
			return false;
		}
		long x0 = column(minX);
		long z0 = column(minZ);
		long x1 = column(maxX);
		long z1 = column(maxZ);
		if (x0 < -MAX_COLUMN || z0 < -MAX_COLUMN || x1 > MAX_COLUMN || z1 > MAX_COLUMN) {
			return false;
		}
		long width = x1 - x0 + 1;
		long depth = z1 - z0 + 1;
		return width <= limit && depth <= limit && width * depth <= limit;
	}

	/** Colonne d'une coordonnée finie (arrondi vers le bas, puis division par {@value #CELL}). */
	private static long column(double value) {
		return (long) Math.floor(value) >> SHIFT;
	}

	private static long columnKey(int x, int z) {
		return (long) x << 32 | z & 0xFFFFFFFFL;
	}
}
