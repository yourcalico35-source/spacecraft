package com.spacecraft.ship.collision;

import net.minecraft.core.Direction;

/**
 * Échantillons de coque d'un vaisseau (coordonnées locales), immuables : instantané d'une {@link ShipHull}.
 *
 * <p>Ils sont regroupés par brique de 4×4×4 blocs (P8 lot A ; par section 16³ auparavant), avec la boîte locale de chaque
 * groupe : la phase large écarte un groupe entier quand le monde (ou l'autre vaisseau) est vide autour de lui. Chaque
 * échantillon a une clé stable ({@link #key}, coordonnées quantifiées) : identité d'un contact d'un sous-pas et d'un tick à
 * l'autre, même après une modification de la coque. Les trains d'atterrissage (position et face du patin) sont relevés au
 * passage.
 */
public final class HullSamples {
	public static final HullSamples EMPTY = new HullSamples(new double[0], new long[0], new int[] {0}, new double[0], new int[0]);

	/** x, y, z par échantillon. */
	private final double[] points;
	/** Clé de chaque échantillon ({@link HullSampler#key}, ≥ 0). */
	private final long[] keys;
	/** Indice du premier échantillon de chaque groupe, plus un dernier élément = nombre total. */
	private final int[] groupStarts;
	/** minX, minY, minZ, maxX, maxY, maxZ par groupe. */
	private final double[] groupBounds;
	/** x, y, z, face (ordinal de {@link Direction}) par train d'atterrissage. */
	private final int[] gears;

	HullSamples(double[] points, long[] keys, int[] groupStarts, double[] groupBounds, int[] gears) {
		this.points = points;
		this.keys = keys;
		this.groupStarts = groupStarts;
		this.groupBounds = groupBounds;
		this.gears = gears;
	}

	public int size() {
		return points.length / 3;
	}

	public boolean isEmpty() {
		return points.length == 0;
	}

	public double x(int sample) {
		return points[sample * 3];
	}

	public double y(int sample) {
		return points[sample * 3 + 1];
	}

	public double z(int sample) {
		return points[sample * 3 + 2];
	}

	/** Clé stable de l'échantillon (coordonnées quantifiées au 1/64, ≥ 0). */
	public long key(int sample) {
		return keys[sample];
	}

	public int groupCount() {
		return groupStarts.length - 1;
	}

	public int groupStart(int group) {
		return groupStarts[group];
	}

	public int groupEnd(int group) {
		return groupStarts[group + 1];
	}

	/** Coordonnée {@code k} (0..5 : minX, minY, minZ, maxX, maxY, maxZ) de la boîte locale du groupe. */
	public double groupBound(int group, int k) {
		return groupBounds[group * 6 + k];
	}

	public int gearCount() {
		return gears.length / 4;
	}

	public int gearX(int gear) {
		return gears[gear * 4];
	}

	public int gearY(int gear) {
		return gears[gear * 4 + 1];
	}

	public int gearZ(int gear) {
		return gears[gear * 4 + 2];
	}

	/** Face du patin du train (repère local). */
	public Direction gearFacing(int gear) {
		return Direction.values()[gears[gear * 4 + 3]];
	}
}
