package com.spacecraft.content.menu.linked;

import java.text.Normalizer;
import java.util.Comparator;

/**
 * Ordre « naturel » des noms : « Conteneur 2 » avant « Conteneur 10 », sans regard aux majuscules ni aux accents. Une suite de chiffres
 * se compare par sa valeur, sans limite de longueur ; deux noms égaux à la casse, aux accents ou aux zéros de tête près sont départagés
 * par leur texte exact : l'ordre est total. Logique pure.
 */
public final class NaturalOrder implements Comparator<String> {
	public static final NaturalOrder INSTANCE = new NaturalOrder();

	private NaturalOrder() {
	}

	@Override
	public int compare(String a, String b) {
		int i = 0;
		int j = 0;
		while (i < a.length() && j < b.length()) {
			char x = a.charAt(i);
			char y = b.charAt(j);
			int order;
			if (digit(x) && digit(y)) {
				int endA = endOfDigits(a, i);
				int endB = endOfDigits(b, j);
				order = compareNumbers(a, i, endA, b, j, endB);
				i = endA;
				j = endB;
			} else {
				order = Character.compare(fold(x), fold(y));
				i++;
				j++;
			}
			if (order != 0) {
				return order;
			}
		}
		int rest = Integer.compare(a.length() - i, b.length() - j);
		return rest != 0 ? rest : a.compareTo(b);
	}

	private static boolean digit(char c) {
		return c >= '0' && c <= '9';
	}

	/** Lettre comparée : sans majuscule ni accent (« É » se range avec « e »). */
	private static char fold(char c) {
		char base = c < 0x80 ? c : Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFD).charAt(0);
		return Character.toLowerCase(Character.toUpperCase(base));
	}

	private static int endOfDigits(String text, int from) {
		int end = from;
		while (end < text.length() && digit(text.charAt(end))) {
			end++;
		}
		return end;
	}

	/** Compare deux nombres écrits en chiffres : zéros de tête ignorés, puis longueur, puis chiffre à chiffre. */
	private static int compareNumbers(String a, int fromA, int endA, String b, int fromB, int endB) {
		while (fromA < endA - 1 && a.charAt(fromA) == '0') {
			fromA++;
		}
		while (fromB < endB - 1 && b.charAt(fromB) == '0') {
			fromB++;
		}
		int length = Integer.compare(endA - fromA, endB - fromB);
		if (length != 0) {
			return length;
		}
		for (int k = 0; k < endA - fromA; k++) {
			int order = Character.compare(a.charAt(fromA + k), b.charAt(fromB + k));
			if (order != 0) {
				return order;
			}
		}
		return 0;
	}
}
