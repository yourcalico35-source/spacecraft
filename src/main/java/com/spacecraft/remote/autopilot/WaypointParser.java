package com.spacecraft.remote.autopilot;

import com.spacecraft.gps.personal.GpsCoordinates;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.world.phys.Vec3;

/**
 * Point du pilote automatique tapé à l'écran de la commande (REMOTE_CONTROL_DESIGN, lot 5), lu côté serveur : « x y z », « x,y,z »
 * (espaces permis autour des virgules) ou le format de Space Engineers « GPS:nom:x:y:z: » (couleur facultative, comme les points
 * GPS personnels, {@link GpsCoordinates#parse}). Au plus {@value #MAX_LENGTH} caractères ; nombres décimaux écrits en clair
 * (ni {@code NaN}, ni infini, ni notation scientifique), |x| et |z| au plus {@value #MAX_HORIZONTAL}, y dans les bornes données
 * (celles du niveau, marge comprise, dans le repère où le joueur les tape : Y global dans l'espace). Logique pure.
 */
public final class WaypointParser {
	/** Longueur maximale du texte. */
	public static final int MAX_LENGTH = 64;
	/** Bornes horizontales (m), celles des points GPS personnels. */
	public static final double MAX_HORIZONTAL = GpsCoordinates.MAX_HORIZONTAL;

	private static final String NUMBER = "([-+]?(?:\\d{1,9}(?:\\.\\d{1,6})?|\\.\\d{1,6}))";
	private static final Pattern SPACES = Pattern.compile("\\s*" + NUMBER + "\\s+" + NUMBER + "\\s+" + NUMBER + "\\s*");
	private static final Pattern COMMAS = Pattern.compile("\\s*" + NUMBER + "\\s*,\\s*" + NUMBER + "\\s*,\\s*" + NUMBER + "\\s*");

	/** Point lu : nom (vide pour des coordonnées seules) et position telle qu'écrite. */
	public record Parsed(String name, Vec3 position) {
	}

	private WaypointParser() {
	}

	/** Point lu dans {@code text}, y dans {@code [minY, maxY]}, ou vide (texte trop long, illisible ou hors bornes). */
	public static Optional<Parsed> parse(String text, double minY, double maxY) {
		Optional<Parsed> read = read(text);
		if (read.isEmpty()) {
			return read;
		}
		Vec3 at = read.get().position();
		if (Math.abs(at.x) > MAX_HORIZONTAL || Math.abs(at.z) > MAX_HORIZONTAL || !(at.y >= minY && at.y <= maxY)) {
			return Optional.empty();
		}
		return read;
	}

	/**
	 * Point lu dans {@code text}, sans aucune borne de position (revue finale, M-4 : distinguer un point illisible d'un point hors du
	 * niveau), ou vide : texte trop long, format inconnu, nombre non fini.
	 */
	public static Optional<Parsed> read(String text) {
		if (text == null || text.length() > MAX_LENGTH) {
			return Optional.empty();
		}
		String trimmed = text.strip();
		if (trimmed.isEmpty()) {
			return Optional.empty();
		}
		Parsed parsed;
		if (trimmed.regionMatches(true, 0, "GPS:", 0, 4)) {
			List<GpsCoordinates.Parsed> found = GpsCoordinates.parse(trimmed);
			if (found.size() != 1) {
				return Optional.empty();
			}
			GpsCoordinates.Parsed point = found.getFirst();
			parsed = new Parsed(point.name(), new Vec3(point.x(), point.y(), point.z()));
		} else {
			Matcher matcher = SPACES.matcher(trimmed);
			if (!matcher.matches()) {
				matcher = COMMAS.matcher(trimmed);
				if (!matcher.matches()) {
					return Optional.empty();
				}
			}
			parsed = new Parsed("", new Vec3(Double.parseDouble(matcher.group(1)), Double.parseDouble(matcher.group(2)),
				Double.parseDouble(matcher.group(3))));
		}
		Vec3 at = parsed.position();
		if (!Double.isFinite(at.x) || !Double.isFinite(at.y) || !Double.isFinite(at.z)) {
			return Optional.empty();
		}
		return Optional.of(parsed);
	}
}
