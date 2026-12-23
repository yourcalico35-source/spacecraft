package com.spacecraft.gps;

/**
 * Noms saisis par les joueurs (émetteurs, vaisseaux ; P6B_DESIGN §8) : caractères de mise en forme ({@code §}) et de
 * contrôle retirés, espaces rognés, au plus {@value #MAX_LENGTH} points de code. Logique pure.
 */
public final class GpsNames {
	public static final int MAX_LENGTH = 32;

	private GpsNames() {
	}

	public static String sanitize(String raw) {
		return sanitize(raw, MAX_LENGTH);
	}

	/**
	 * Même filtrage avec une longueur maximale propre (P9, lot S : noms de groupes de blocs), en points de code.
	 */
	public static String sanitize(String raw, int maxLength) {
		if (raw == null) {
			return "";
		}
		StringBuilder clean = new StringBuilder(Math.min(raw.length(), maxLength * 2));
		raw.codePoints()
			.filter(codePoint -> codePoint != '§' && !Character.isISOControl(codePoint) && Character.getType(codePoint) != Character.FORMAT)
			.forEach(clean::appendCodePoint);
		String trimmed = clean.toString().strip();
		if (trimmed.codePointCount(0, trimmed.length()) > maxLength) {
			trimmed = trimmed.substring(0, trimmed.offsetByCodePoints(0, maxLength)).strip();
		}
		return trimmed;
	}
}
