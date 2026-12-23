package com.spacecraft.survival.look;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * Nom ou numéro écrit sur la tenue. Le constructeur nettoie toujours le texte, d'où qu'il vienne (disque, réseau, champ de saisie) :
 * au plus {@link #MAX_LENGTH} caractères, sans code de couleur ni caractère invisible.
 */
public record Marking(String text, boolean chest, boolean back, int color) {
	public static final int MAX_LENGTH = 10;
	public static final Marking NONE = new Marking("", true, true, 0xFFFFFF);
	public static final Codec<Marking> CODEC = RecordCodecBuilder.create(i -> i.group(
		Codec.STRING.fieldOf("text").forGetter(Marking::text),
		Codec.BOOL.fieldOf("chest").forGetter(Marking::chest),
		Codec.BOOL.fieldOf("back").forGetter(Marking::back),
		Codec.INT.fieldOf("color").forGetter(Marking::color)
	).apply(i, Marking::new));

	public Marking {
		text = clean(text);
		color &= 0xFFFFFF;
	}

	private static String clean(String raw) {
		StringBuilder clean = new StringBuilder(MAX_LENGTH);
		int kept = 0;
		for (int i = 0; i < raw.length() && kept < MAX_LENGTH; ) {
			int c = raw.codePointAt(i);
			i += Character.charCount(c);
			if (c == ' ' || Character.isLetterOrDigit(c) && !blankLetter(c) || c > ' ' && c < 127) {
				clean.appendCodePoint(c);
				kept++;
			}
		}
		return clean.toString();
	}

	/** Remplissages hangûl : des lettres pour Unicode, mais dessinées vides (un marquage invisible, ou un faux espace). */
	private static boolean blankLetter(int c) {
		return c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0;
	}

	public Marking withText(String value) {
		return new Marking(value, chest, back, color);
	}

	public Marking withPlaces(boolean onChest, boolean onBack) {
		return new Marking(text, onChest, onBack, color);
	}

	public Marking withColor(int value) {
		return new Marking(text, chest, back, value);
	}
}
