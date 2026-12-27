package com.spacecraft.script;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Page d'un écran, écrite par un programme ({@code write}, {@code bar}, {@code color}, {@code size}, {@code clear} ;
 * SCREENS_DESIGN §1) : des lignes de texte et des barres, de haut en bas. Immuable et bornée : au plus
 * {@value #MAX_ROWS} rangées (une ligne de taille n en occupe n), {@value #MAX_LINE_LENGTH} caractères par ligne et
 * {@value #MAX_BYTES} octets UTF-8 de texte. Deux pages de même contenu sont égales.
 */
public record ScreenPage(List<Line> lines) {
	/** Rangées du plus grand écran (3×2). */
	public static final int MAX_ROWS = 18;
	/** Caractères d'une ligne, en points de code. */
	public static final int MAX_LINE_LENGTH = 64;
	/** Octets UTF-8 du texte d'une page. */
	public static final int MAX_BYTES = 2_048;
	/** Plus grande taille de ligne. */
	public static final int MAX_SIZE = 3;
	/** Niveau d'une barre pleine : des millièmes suffisent, un écran fait moins de 300 points de large. */
	public static final int FULL_BAR = 1_000;

	/** Couleurs du langage ; {@link #WHITE} par défaut. */
	public enum Color {
		WHITE, GRAY, RED, ORANGE, YELLOW, GREEN, CYAN, BLUE;

		/** Noms permis, pour le message d'erreur. */
		static final String IDS = Stream.of(values()).map(Color::id).collect(Collectors.joining(", "));

		private final String id = name().toLowerCase(Locale.ROOT);

		public String id() {
			return id;
		}

		/** Couleur de ce nom (exact, minuscules), ou null. */
		public static @Nullable Color byId(String id) {
			for (Color color : values()) {
				if (color.id().equals(id)) {
					return color;
				}
			}
			return null;
		}
	}

	/** Une ligne de la page. */
	public sealed interface Line permits Text, Bar {
		/** Taille, de 1 à {@link #MAX_SIZE} : le nombre de rangées occupées. */
		int size();

		Color color();

		/** Octets UTF-8 de son texte. */
		int bytes();

		/** La même ligne, dans cette taille et cette couleur. */
		Line styled(int size, Color color);
	}

	/**
	 * Ligne de texte, toujours filtrée et coupée ({@link #clean}). Une classe plutôt qu'un record : {@link #styled} reprend un
	 * texte déjà filtré, pour qu'un texte écrit sur une liste d'écrans ne soit pas filtré une fois par écran.
	 */
	public static final class Text implements Line {
		private final String text;
		private final int bytes;
		private final int size;
		private final Color color;

		public Text(String raw, int size, Color color) {
			this(clean(raw), -1, size, color);
		}

		private Text(String text, int bytes, int size, Color color) {
			checkSize(size);
			this.text = text;
			this.bytes = bytes < 0 ? text.getBytes(StandardCharsets.UTF_8).length : bytes;
			this.size = size;
			this.color = color;
		}

		public String text() {
			return text;
		}

		@Override
		public int size() {
			return size;
		}

		@Override
		public Color color() {
			return color;
		}

		@Override
		public int bytes() {
			return bytes;
		}

		@Override
		public Text styled(int size, Color color) {
			return size == this.size && color == this.color ? this : new Text(text, bytes, size, color);
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof Text line && size == line.size && color == line.color && text.equals(line.text);
		}

		@Override
		public int hashCode() {
			return (text.hashCode() * 31 + size) * 31 + color.ordinal();
		}

		@Override
		public String toString() {
			return "Text[" + text + ", " + size + ", " + color.id() + "]";
		}
	}

	/** Barre sur toute la largeur, remplie à {@code level} millièmes (borné de 0 à {@value #FULL_BAR}). */
	public record Bar(int level, int size, Color color) implements Line {
		public Bar {
			checkSize(size);
			level = Math.clamp(level, 0, FULL_BAR);
		}

		/** Barre d'une valeur de 0 à 1, bornée. */
		static Bar of(double value) {
			return new Bar((int) Math.round(Math.clamp(value, 0.0, 1.0) * FULL_BAR), 1, Color.WHITE);
		}

		@Override
		public int bytes() {
			return 0;
		}

		@Override
		public Bar styled(int size, Color color) {
			return new Bar(level, size, color);
		}
	}

	public ScreenPage {
		lines = List.copyOf(lines);
		int rows = 0;
		int bytes = 0;
		for (Line line : lines) {
			rows += line.size();
			bytes += line.bytes();
		}
		if (rows > MAX_ROWS || bytes > MAX_BYTES) {
			throw new IllegalArgumentException("page d'écran trop grande : " + rows + " rangées, " + bytes + " octets");
		}
	}

	private static void checkSize(int size) {
		if (size < 1 || size > MAX_SIZE) {
			throw new IllegalArgumentException("taille de ligne invalide : " + size);
		}
	}

	/**
	 * Texte d'une ligne, avec le filtre des noms de joueurs ({@code GpsNames}) sans son rognage : ni « § », ni caractère de
	 * contrôle ou de format, ni moitié de caractère ({@code sub} peut en couper un en deux) ; une tabulation devient une espace.
	 * Au-delà de {@value #MAX_LINE_LENGTH} caractères, la fin est remplacée par « … ».
	 */
	static String clean(String raw) {
		StringBuilder clean = new StringBuilder(Math.min(raw.length(), MAX_LINE_LENGTH));
		int count = 0;
		int next = 0;
		while (next < raw.length()) {
			int codePoint = raw.codePointAt(next);
			next += Character.charCount(codePoint);
			if (codePoint == '\t') {
				codePoint = ' ';
			}
			int type = Character.getType(codePoint);
			if (codePoint == '§' || type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE) {
				continue;
			}
			if (count == MAX_LINE_LENGTH) {
				clean.setLength(clean.offsetByCodePoints(clean.length(), -1));
				return clean.append('…').toString();
			}
			clean.appendCodePoint(codePoint);
			count++;
		}
		return clean.toString();
	}

	/** Lignes d'un texte, coupé à chaque « \n » ; ce qui dépasse {@value #MAX_ROWS} lignes ne tient sur aucun écran et reste d'un bloc. */
	static List<Line> textLines(String text) {
		List<Line> lines = new ArrayList<>();
		for (String part : text.split("\n", MAX_ROWS + 1)) {
			lines.add(new Text(part, 1, Color.WHITE));
		}
		return lines;
	}

	/** Page en cours d'écriture pendant un lancement : rangées de l'écran, taille et couleur des lignes suivantes. */
	static final class Builder {
		private final int capacity;
		private final List<Line> lines = new ArrayList<>();
		private int rows;
		private int bytes;
		private int size;
		private Color color;

		Builder(int capacity) {
			this.capacity = Math.min(capacity, MAX_ROWS);
			clear();
		}

		void size(int size) {
			this.size = size;
		}

		void color(Color color) {
			this.color = color;
		}

		/** Page vide, taille 1 et blanc, comme au début du lancement. */
		void clear() {
			lines.clear();
			rows = 0;
			bytes = 0;
			size = 1;
			color = Color.WHITE;
		}

		/** Ajoute la ligne dans la taille et la couleur du moment ; faux, sans rien ajouter, si elle ne tient pas en entier. */
		boolean add(Line line) {
			if (rows + size > capacity || bytes + line.bytes() > MAX_BYTES) {
				return false;
			}
			lines.add(line.styled(size, color));
			rows += size;
			bytes += line.bytes();
			return true;
		}

		ScreenPage build() {
			return new ScreenPage(lines);
		}
	}
}
