package com.spacecraft.script;

import java.util.ArrayList;
import java.util.List;

/**
 * Coloration syntaxique d'une ligne de source GS (éditeur du bloc programmable) : tolérante, jamais d'erreur, chaque
 * caractère de la ligne appartient à exactement un segment. Pure (testée en JUnit).
 */
public final class ScriptSyntax {
	public enum Kind {
		TEXT, KEYWORD, LITERAL, BUILTIN, NUMBER, STRING, COMMENT, OPERATOR
	}

	/** Segment {@code [start, end)} de la ligne. */
	public record Span(int start, int end, Kind kind) {
	}

	private ScriptSyntax() {
	}

	public static List<Span> highlight(String line) {
		List<Span> spans = new ArrayList<>();
		int i = 0;
		int n = line.length();
		while (i < n) {
			char c = line.charAt(i);
			int start = i;
			Kind kind;
			if (c == '#') {
				i = n;
				kind = Kind.COMMENT;
			} else if (c == '"') {
				i++;
				while (i < n && line.charAt(i) != '"') {
					i += line.charAt(i) == '\\' && i + 1 < n ? 2 : 1;
				}
				i = Math.min(n, i + 1);
				kind = Kind.STRING;
			} else if (c >= '0' && c <= '9') {
				while (i < n && (Character.isLetterOrDigit(line.charAt(i)) || line.charAt(i) == '.' && i + 1 < n && Character.isDigit(line.charAt(i + 1)))) {
					i++;
				}
				kind = Kind.NUMBER;
			} else if (Character.isLetter(c) || c == '_') {
				while (i < n && (Character.isLetterOrDigit(line.charAt(i)) || line.charAt(i) == '_')) {
					i++;
				}
				String word = line.substring(start, i);
				Token.Type keyword = Token.KEYWORDS.get(word);
				if (keyword == Token.Type.TRUE || keyword == Token.Type.FALSE || keyword == Token.Type.NIL) {
					kind = Kind.LITERAL;
				} else if (keyword != null) {
					kind = Kind.KEYWORD;
				} else if (Builtin.byName(word) != null) {
					kind = Kind.BUILTIN;
				} else {
					kind = Kind.TEXT;
				}
			} else if (c == ' ' || c == '\t') {
				while (i < n && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
					i++;
				}
				kind = Kind.TEXT;
			} else {
				i++;
				kind = "+-*/%=<>!.()[],;".indexOf(c) >= 0 ? Kind.OPERATOR : Kind.TEXT;
			}
			if (!spans.isEmpty() && spans.getLast().kind() == kind && kind == Kind.TEXT) {
				Span last = spans.removeLast();
				spans.add(new Span(last.start(), i, kind));
			} else {
				spans.add(new Span(start, i, kind));
			}
		}
		return spans;
	}
}
