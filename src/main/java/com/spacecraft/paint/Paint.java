package com.spacecraft.paint;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Peinture d'un bloc, dans un entier : {@link #NONE} (0) pour un bloc non peint, sinon {@code 1 << 30 | finition << 24 | 0xRRGGBB}.
 * Un entier et non un objet : il est lu par bloc au maillage et gardé par milliers dans les vaisseaux et les chunks.
 */
public final class Paint {
	/** Bloc non peint. */
	public static final int NONE = 0;
	private static final int PRESENT = 1 << 30;
	private static final int FINISH_SHIFT = 24;
	private static final int FINISH_MASK = 0x1F;

	private Paint() {
	}

	public static int of(int rgb, PaintFinish finish) {
		return PRESENT | finish.ordinal() << FINISH_SHIFT | rgb & 0xFFFFFF;
	}

	public static boolean isPainted(int paint) {
		return paint != NONE;
	}

	/** Couleur 0xRRGGBB. */
	public static int rgb(int paint) {
		return paint & 0xFFFFFF;
	}

	public static PaintFinish finish(int paint) {
		return PaintFinish.byIndex(paint >> FINISH_SHIFT & FINISH_MASK);
	}

	/**
	 * Valeur sûre tirée d'une donnée extérieure (fichier, réseau) : {@link #NONE} si ce n'est pas une peinture ; une finition inconnue
	 * devient {@link PaintFinish#STANDARD}, la couleur est gardée.
	 */
	public static int sanitize(int value) {
		return (value & PRESENT) == 0 || value < 0 || (value & 1 << 29) != 0 ? NONE : of(rgb(value), finish(value));
	}

	/** « #D9480F ». */
	public static String hex(int rgb) {
		return String.format(Locale.ROOT, "#%06X", rgb & 0xFFFFFF);
	}

	/** Couleur 0xRRGGBB écrite « #D9480F » ou « D9480F », ou null. */
	public static @Nullable Integer parseHex(String text) {
		String digits = text.startsWith("#") ? text.substring(1) : text;
		if (digits.length() != 6) {
			return null;
		}
		int rgb = 0;
		for (int i = 0; i < 6; i++) {
			int digit = Character.digit(digits.charAt(i), 16);
			if (digit < 0) {
				return null;
			}
			rgb = rgb << 4 | digit;
		}
		return rgb;
	}
}
