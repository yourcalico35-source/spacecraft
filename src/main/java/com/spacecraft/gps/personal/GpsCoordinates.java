package com.spacecraft.gps.personal;

import com.spacecraft.gps.GpsNames;
import com.spacecraft.space.slice.SpaceSlices;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Coordonnées des points GPS personnels (docs/SOCIAL_DESIGN.md §3), logique pure (JUnit) :
 * <ul>
 *   <li><b>Format de Space Engineers</b> pour le presse-papiers : {@code GPS:nom:x:y:z:}, suivi en option de la couleur
 *       {@code #AARRGGBB:} ({@link #parse}, {@link #format}) ; un {@code :} du nom devient {@code -} ; au plus
 *       {@value #MAX_PASTE} points par collage ;</li>
 *   <li><b>Espace</b> : un point est rangé dans la tranche qui possède son Y global ({@link SpaceSlices#ownerOf}), avec son y
 *       local ({@link #inSpace}) ; l'écran, l'export et la saisie montrent le Y global ({@link #globalY}) ;</li>
 *   <li><b>Bornes</b> : valeurs finies, |x| et |z| ≤ 30 000 000, |y| ≤ 100 000 ({@link #inBounds}) ; positions arrondies au
 *       centième ({@link #round}).</li>
 * </ul>
 */
public final class GpsCoordinates {
	public static final int NAME_MAX = 32;
	public static final int DESCRIPTION_MAX = 128;
	public static final double MAX_HORIZONTAL = 30_000_000.0;
	public static final double MAX_VERTICAL = 100_000.0;
	/** Couleur par défaut d'un point (cyan des points GPS de Space Engineers). */
	public static final int DEFAULT_COLOR = 0x75C9F1;
	public static final int MAX_PASTE = 16;
	private static final String NUMBER = "(-?\\d{1,9}(?:\\.\\d{1,6})?)";
	private static final Pattern SE = Pattern.compile("GPS:([^:\\r\\n]{0,96}):" + NUMBER + ":" + NUMBER + ":" + NUMBER + ":(?:#([0-9A-Fa-f]{8}):)?");

	private GpsCoordinates() {
	}

	/** Nom filtré : caractères de mise en forme retirés, {@code :} remplacés par {@code -}, au plus {@value #NAME_MAX} points de code. */
	public static String cleanName(String raw) {
		return GpsNames.sanitize(raw == null ? "" : raw.replace(':', '-'), NAME_MAX);
	}

	/** Description filtrée (une ligne), au plus {@value #DESCRIPTION_MAX} points de code. */
	public static String cleanDescription(String raw) {
		return GpsNames.sanitize(raw == null ? "" : raw, DESCRIPTION_MAX);
	}

	public static double round(double value) {
		return Math.round(value * 100.0) / 100.0;
	}

	/** Coordonnées finies et dans les bornes (y : Y global dans l'espace, vanilla ailleurs). */
	public static boolean inBounds(double x, double y, double z) {
		return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Math.abs(x) <= MAX_HORIZONTAL && Math.abs(z) <= MAX_HORIZONTAL
			&& Math.abs(y) <= MAX_VERTICAL;
	}

	/** Tranche propriétaire d'un Y global et y local dans cette tranche. */
	public record SlicePosition(int slice, double localY) {
	}

	/** Rangement d'un Y global de l'espace : tranche qui le possède, y local (arrondi au centième). */
	public static SlicePosition inSpace(double globalY) {
		int slice = SpaceSlices.ownerOf(globalY);
		return new SlicePosition(slice, round(SpaceSlices.toLocalY(slice, globalY)));
	}

	/** La tranche qui possède ce Y global est-elle présente ({@code range}, null : aucune tranche) ? */
	public static boolean sliceAvailable(SpaceSlices.@Nullable Range range, double globalY) {
		return range != null && range.contains(SpaceSlices.ownerOf(globalY));
	}

	/** Y global d'un y local de la tranche {@code slice}. */
	public static double globalY(int slice, double localY) {
		return round(SpaceSlices.toGlobalY(slice, localY));
	}

	/** Y montré à l'écran et exporté : global pour une tranche ({@code slice} présent), vanilla sinon. */
	public static double shownY(OptionalInt slice, double localY) {
		return slice.isPresent() ? globalY(slice.getAsInt(), localY) : round(localY);
	}

	/** Point lu au format de Space Engineers ; {@code y} tel qu'écrit (Y global dans l'espace) ; couleur ARGB facultative. */
	public record Parsed(String name, double x, double y, double z, OptionalInt argb) {
		/** Couleur 0xRRGGBB, ou la couleur par défaut. */
		public int rgb() {
			return argb.isPresent() ? argb.getAsInt() & 0xFFFFFF : DEFAULT_COLOR;
		}
	}

	/** Points {@code GPS:…} d'un texte (plusieurs lignes possibles), au plus {@value #MAX_PASTE}, hors bornes ignorés. */
	public static List<Parsed> parse(String text) {
		List<Parsed> parsed = new ArrayList<>();
		if (text == null) {
			return parsed;
		}
		Matcher matcher = SE.matcher(text);
		while (matcher.find() && parsed.size() < MAX_PASTE) {
			double x = Double.parseDouble(matcher.group(2));
			double y = Double.parseDouble(matcher.group(3));
			double z = Double.parseDouble(matcher.group(4));
			if (!inBounds(x, y, z)) {
				continue;
			}
			OptionalInt argb = matcher.group(5) == null ? OptionalInt.empty() : OptionalInt.of((int) Long.parseLong(matcher.group(5), 16));
			parsed.add(new Parsed(cleanName(matcher.group(1)), round(x), round(y), round(z), argb));
		}
		return parsed;
	}

	/** Point au format de Space Engineers, couleur comprise : {@code GPS:nom:x:y:z:#FFRRGGBB:}. */
	public static String format(String name, double x, double y, double z, int rgb) {
		return "GPS:" + cleanName(name) + ":" + number(x) + ":" + number(y) + ":" + number(z) + ":"
			+ String.format(Locale.ROOT, "#FF%06X:", rgb & 0xFFFFFF);
	}

	/** Nombre au centième, sans zéros inutiles ni notation scientifique ({@code 100}, {@code -20.5}). */
	public static String number(double value) {
		BigDecimal decimal = BigDecimal.valueOf(round(value)).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
		String text = decimal.toPlainString();
		return text.equals("-0") ? "0" : text;
	}
}
