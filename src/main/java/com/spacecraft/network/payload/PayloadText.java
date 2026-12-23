package com.spacecraft.network.payload;

import org.jspecify.annotations.Nullable;

/**
 * Textes des payloads serveur → client (revue de sécurité des onglets, 2026-10-22) : {@code FriendlyByteBuf#writeUtf(texte, max)}
 * lève une {@code EncoderException} au-delà de {@code max} caractères UTF-16, et l'échec d'encodage d'un paquet coupe la
 * connexion du joueur. Toute chaîne écrite est donc d'abord coupée à sa borne ({@link #clip}), qu'elle vienne d'un joueur, d'une
 * équipe {@code /team} d'opérateur ou du disque. Couper à {@code max} caractères suffit : un caractère UTF-16 tient en 3 octets
 * au plus (une paire de substitution, 2 caractères, en 4), sous la borne en octets de vanilla ({@code 3 × max}).
 */
public final class PayloadText {
	private PayloadText() {
	}

	/** Texte coupé à {@code maxChars} caractères UTF-16, sans couper une paire de substitution ; null devient vide. */
	public static String clip(@Nullable String text, int maxChars) {
		if (text == null) {
			return "";
		}
		if (text.length() <= maxChars) {
			return text;
		}
		int end = Math.max(0, maxChars);
		if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(0, end);
	}
}
