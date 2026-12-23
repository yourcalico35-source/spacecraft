package com.spacecraft.content.menu;

/**
 * Valeurs entières de menu sur deux emplacements de {@code ContainerData} : vanilla ne synchronise que des shorts
 * ({@code ClientboundContainerSetDataPacket}), trop peu pour des litres de réservoirs (jusqu'à 2^30 ici).
 */
public final class MenuValues {
	private static final int BITS = 15;
	private static final int MASK = (1 << BITS) - 1;
	private static final int MAX = (1 << (2 * BITS)) - 1;

	private MenuValues() {
	}

	/** Valeur bornée à [0, 2^30 − 1], arrondie à l'entier. */
	public static int clamp(double value) {
		return (int) Math.max(0L, Math.min(MAX, Math.round(value)));
	}

	public static int low(int value) {
		return value & MASK;
	}

	public static int high(int value) {
		return (value >>> BITS) & MASK;
	}

	public static int join(int high, int low) {
		return ((high & MASK) << BITS) | (low & MASK);
	}
}
