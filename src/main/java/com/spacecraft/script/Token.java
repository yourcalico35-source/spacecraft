package com.spacecraft.script;

import java.util.Map;

/**
 * Jeton du langage GS : type, texte (nom, chaîne déjà décodée, ou orthographe de l'opérateur), valeur d'un nombre, position
 * 1-based dans la source.
 */
public record Token(Type type, String text, double number, int line, int column) {
	public enum Type {
		NUMBER, STRING, NAME,
		// Mots-clés.
		VAR, PERSIST, IF, THEN, ELIF, ELSE, END, WHILE, DO, FOR, IN, BREAK, CONTINUE, RETURN, AND, OR, NOT, TRUE, FALSE, NIL,
		// Opérateurs et ponctuation.
		PLUS, MINUS, STAR, SLASH, PERCENT, CONCAT, EQ, NE, LT, LE, GT, GE, ASSIGN, LPAREN, RPAREN, COMMA, LBRACKET, RBRACKET, SEMICOLON,
		EOF
	}

	/** Mots-clés (réservés : ni variable, ni fonction). */
	public static final Map<String, Type> KEYWORDS = Map.ofEntries(
		Map.entry("var", Type.VAR), Map.entry("persist", Type.PERSIST), Map.entry("if", Type.IF), Map.entry("then", Type.THEN),
		Map.entry("elif", Type.ELIF), Map.entry("else", Type.ELSE), Map.entry("end", Type.END), Map.entry("while", Type.WHILE),
		Map.entry("do", Type.DO), Map.entry("for", Type.FOR), Map.entry("in", Type.IN), Map.entry("break", Type.BREAK),
		Map.entry("continue", Type.CONTINUE), Map.entry("return", Type.RETURN), Map.entry("and", Type.AND), Map.entry("or", Type.OR),
		Map.entry("not", Type.NOT), Map.entry("true", Type.TRUE), Map.entry("false", Type.FALSE), Map.entry("nil", Type.NIL));

	/** Texte montré dans un message d'erreur (« fin du programme » : {@code <eof>}). */
	public String shown() {
		return switch (type) {
			case EOF -> "<eof>";
			case STRING -> "\"" + text + "\"";
			default -> text;
		};
	}
}
