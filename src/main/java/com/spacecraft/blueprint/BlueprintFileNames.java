package com.spacecraft.blueprint;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Noms des fichiers de la bibliothèque des plans (bibliothèque globale, 2026-10-29) : un fichier par plan, au nom lisible tiré
 * du nom du plan ({@code Mon vaisseau.nbt}, doublons {@code Mon vaisseau (2).nbt}). Pur (sans Minecraft), testé en JUnit.
 *
 * <p>Aucun nom fourni par un joueur ou lu dans un fichier n'est utilisé tel quel comme chemin : {@link #stem} retire les
 * séparateurs, les caractères interdits sous Windows, les caractères de contrôle et de mise en forme (bidirectionnels, chasse
 * nulle), les points et espaces de tête et de fin, borne la longueur et désarme les noms de périphériques réservés
 * ({@code CON}, {@code NUL}, {@code COM1}…) ; {@link #resolveInside} vérifie en plus que le chemin normalisé reste dans le
 * dossier.
 */
public final class BlueprintFileNames {
	public static final String EXTENSION = ".nbt";
	/** Longueur maximale du radical (points de code) : le nom d'un plan en a au plus {@link BlueprintData#NAME_MAX}. */
	public static final int STEM_MAX = 48;
	/** Radical par défaut d'un nom vide. */
	public static final String FALLBACK = "Plan";
	/** Caractères interdits dans un nom de fichier sous Windows (les séparateurs y compris). */
	private static final String FORBIDDEN = "<>:\"/\\|?*";
	/** Noms de périphériques réservés par Windows, quelle que soit l'extension ({@code con.nbt} l'est aussi). */
	private static final Set<String> RESERVED = reserved();

	private BlueprintFileNames() {
	}

	private static Set<String> reserved() {
		Set<String> names = new HashSet<>(Set.of("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$", "CLOCK$"));
		for (String device : new String[] {"COM", "LPT"}) {
			for (int i = 0; i <= 9; i++) {
				names.add(device + i);
			}
			// Exposants ¹ ² ³ : Windows les traite comme des chiffres dans les noms de périphériques.
			names.add(device + '¹');
			names.add(device + '²');
			names.add(device + '³');
		}
		return Set.copyOf(names);
	}

	/**
	 * Radical de fichier sûr (sans extension) tiré du nom d'un plan : forme NFC, caractères interdits et de contrôle remplacés
	 * par {@code _}, caractères de mise en forme retirés, blancs ramenés à une espace simple, points et espaces de tête et de
	 * fin retirés, au plus {@link #STEM_MAX} points de code, {@value #FALLBACK} s'il ne reste rien, {@code _} devant un nom de
	 * périphérique réservé.
	 */
	public static String stem(@Nullable String name) {
		String text = name == null ? "" : Normalizer.normalize(name, Normalizer.Form.NFC);
		StringBuilder out = new StringBuilder(text.length());
		boolean space = false;
		for (int i = 0; i < text.length(); ) {
			int cp = text.codePointAt(i);
			i += Character.charCount(cp);
			int type = Character.getType(cp);
			if (type == Character.FORMAT) {
				// Bidirectionnels (U+202E…), chasse nulle : invisibles, ils servent à maquiller un nom.
				continue;
			}
			if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
				if (!space && !out.isEmpty()) {
					out.append(' ');
				}
				space = true;
				continue;
			}
			space = false;
			if (Character.isISOControl(cp) || FORBIDDEN.indexOf(cp) >= 0 || type == Character.SURROGATE || type == Character.UNASSIGNED
				|| type == Character.PRIVATE_USE) {
				out.append('_');
			} else {
				out.appendCodePoint(cp);
			}
		}
		String result = trim(out.toString());
		if (result.codePointCount(0, result.length()) > STEM_MAX) {
			result = trim(result.substring(0, result.offsetByCodePoints(0, STEM_MAX)));
		}
		if (result.isEmpty()) {
			return FALLBACK;
		}
		return isReserved(result) ? "_" + result : result;
	}

	/** Retire les points et espaces de tête (fichier caché, {@code ..}) et de fin (ignorés par Windows). */
	private static String trim(String text) {
		int start = 0;
		int end = text.length();
		while (start < end && (text.charAt(start) == '.' || text.charAt(start) == ' ')) {
			start++;
		}
		while (end > start && (text.charAt(end - 1) == '.' || text.charAt(end - 1) == ' ')) {
			end--;
		}
		return text.substring(start, end);
	}

	/** Vrai si Windows réserve ce radical à un périphérique (partie avant le premier point, sans espaces de fin, sans casse). */
	public static boolean isReserved(String stem) {
		int dot = stem.indexOf('.');
		String device = (dot < 0 ? stem : stem.substring(0, dot)).stripTrailing().toUpperCase(Locale.ROOT);
		return RESERVED.contains(device);
	}

	/** Nom du fichier : {@code radical.nbt} pour la première copie, {@code radical (n).nbt} ensuite ({@code copy} ≥ 1). */
	public static String fileName(String stem, int copy) {
		return copy <= 1 ? stem + EXTENSION : stem + " (" + copy + ")" + EXTENSION;
	}

	/** Fichier de plan : extension {@code .nbt} (sans casse), radical non vide, pas un fichier caché. */
	public static boolean isPlanFile(String fileName) {
		return fileName.length() > EXTENSION.length() && fileName.regionMatches(true, fileName.length() - EXTENSION.length(), EXTENSION, 0,
			EXTENSION.length()) && fileName.charAt(0) != '.';
	}

	/** Radical d'un nom de fichier de plan (sans {@code .nbt}). */
	public static String stemOf(String fileName) {
		return isPlanFile(fileName) ? fileName.substring(0, fileName.length() - EXTENSION.length()) : fileName;
	}

	/** Clé de comparaison d'un nom de fichier, insensible à la casse comme le système de fichiers de Windows. */
	public static String key(String fileName) {
		return Normalizer.normalize(fileName, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
	}

	/**
	 * Chemin de {@code fileName} dans {@code directory}, refusé ({@link IOException}) s'il n'est pas un simple nom de fichier du
	 * dossier : séparateur, {@code .} ou {@code ..}, chemin absolu ou relatif à un lecteur, nom invalide pour le système, ou
	 * chemin normalisé dont le parent n'est pas exactement le dossier.
	 */
	public static Path resolveInside(Path directory, String fileName) throws IOException {
		if (fileName.isEmpty() || fileName.indexOf('/') >= 0 || fileName.indexOf('\\') >= 0 || fileName.indexOf(':') >= 0 || fileName.equals(".")
			|| fileName.equals("..") || fileName.indexOf('\0') >= 0) {
			throw new IOException("nom de fichier de plan refusé : « " + fileName + " »");
		}
		Path base = directory.toAbsolutePath().normalize();
		Path resolved;
		try {
			resolved = base.resolve(fileName).toAbsolutePath().normalize();
		} catch (InvalidPathException e) {
			throw new IOException("nom de fichier de plan invalide : « " + fileName + " »", e);
		}
		if (!base.equals(resolved.getParent()) || !resolved.getFileName().toString().equals(fileName)) {
			throw new IOException("chemin hors du dossier des plans : « " + fileName + " »");
		}
		return resolved;
	}
}
