package com.spacecraft.script;

import java.util.ArrayList;
import java.util.List;

/**
 * Analyse lexicale du langage GS : identifiants ASCII ({@code [A-Za-z_][A-Za-z0-9_]*}), mots-clés, nombres décimaux
 * ({@code 12}, {@code 3.5}, {@code 1e3} ; finis), chaînes entre guillemets doubles (échappements {@code \" \\ \n \t}, sur
 * une seule ligne), opérateurs, commentaires {@code #} jusqu'à la fin de la ligne. Les sauts de ligne ne sont que des
 * espaces. Toute anomalie lève une {@link ScriptError} de compilation positionnée ; aucune autre exception.
 */
public final class Lexer {
	/** Longueur maximale d'un nombre littéral (caractères). */
	static final int MAX_NUMBER_LENGTH = 64;

	private final String source;
	private final ScriptLimits limits;
	private int pos;
	private int line = 1;
	private int lineStart;

	private Lexer(String source, ScriptLimits limits) {
		this.source = source;
		this.limits = limits;
	}

	/** Jetons de la source, terminés par {@link Token.Type#EOF}. */
	public static List<Token> tokenize(String source, ScriptLimits limits) {
		return new Lexer(source, limits).run();
	}

	private List<Token> run() {
		List<Token> tokens = new ArrayList<>();
		while (true) {
			skipSpaceAndComments();
			if (pos >= source.length()) {
				tokens.add(new Token(Token.Type.EOF, "", 0.0, line, column()));
				return tokens;
			}
			tokens.add(next());
		}
	}

	private int column() {
		return pos - lineStart + 1;
	}

	private void skipSpaceAndComments() {
		while (pos < source.length()) {
			char c = source.charAt(pos);
			if (c == '\n') {
				pos++;
				line++;
				lineStart = pos;
			} else if (c == ' ' || c == '\t' || c == '\r') {
				pos++;
			} else if (c == '#') {
				while (pos < source.length() && source.charAt(pos) != '\n') {
					pos++;
				}
			} else {
				return;
			}
		}
	}

	private ScriptError error(int column, String key, Object... args) {
		return new ScriptError(ScriptError.Kind.COMPILE, line, column, key, args);
	}

	private Token next() {
		int startColumn = column();
		char c = source.charAt(pos);
		if (isIdentStart(c)) {
			return identifier(startColumn);
		}
		if (c >= '0' && c <= '9') {
			return number(startColumn);
		}
		if (c == '"') {
			return string(startColumn);
		}
		Token.Type type;
		int length = 1;
		char n = pos + 1 < source.length() ? source.charAt(pos + 1) : '\0';
		switch (c) {
			case '+' -> type = Token.Type.PLUS;
			case '-' -> type = Token.Type.MINUS;
			case '*' -> type = Token.Type.STAR;
			case '/' -> type = Token.Type.SLASH;
			case '%' -> type = Token.Type.PERCENT;
			case '(' -> type = Token.Type.LPAREN;
			case ')' -> type = Token.Type.RPAREN;
			case ',' -> type = Token.Type.COMMA;
			case '[' -> type = Token.Type.LBRACKET;
			case ']' -> type = Token.Type.RBRACKET;
			case ';' -> type = Token.Type.SEMICOLON;
			case '.' -> {
				if (n != '.') {
					throw error(startColumn, ScriptError.UNEXPECTED_CHAR, ".");
				}
				type = Token.Type.CONCAT;
				length = 2;
			}
			case '=' -> {
				type = n == '=' ? Token.Type.EQ : Token.Type.ASSIGN;
				length = n == '=' ? 2 : 1;
			}
			case '!' -> {
				if (n != '=') {
					throw error(startColumn, ScriptError.UNEXPECTED_CHAR, "!");
				}
				type = Token.Type.NE;
				length = 2;
			}
			case '<' -> {
				type = n == '=' ? Token.Type.LE : Token.Type.LT;
				length = n == '=' ? 2 : 1;
			}
			case '>' -> {
				type = n == '=' ? Token.Type.GE : Token.Type.GT;
				length = n == '=' ? 2 : 1;
			}
			default -> throw error(startColumn, ScriptError.UNEXPECTED_CHAR, shown(source.codePointAt(pos)));
		}
		String text = source.substring(pos, pos + length);
		pos += length;
		return new Token(type, text, 0.0, line, startColumn);
	}

	/** Caractère montré dans un message : lui-même s'il est imprimable, sinon {@code U+XXXX}. */
	private static String shown(int codePoint) {
		if (codePoint < 0x20 || codePoint == 0x7F || !Character.isDefined(codePoint) || Character.isISOControl(codePoint)) {
			return String.format(java.util.Locale.ROOT, "U+%04X", codePoint);
		}
		return new String(Character.toChars(codePoint));
	}

	private static boolean isIdentStart(char c) {
		return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '_';
	}

	private static boolean isIdentPart(char c) {
		return isIdentStart(c) || c >= '0' && c <= '9';
	}

	private Token identifier(int startColumn) {
		int start = pos;
		while (pos < source.length() && isIdentPart(source.charAt(pos))) {
			pos++;
		}
		String text = source.substring(start, pos);
		if (text.length() > limits.maxIdentifier()) {
			throw error(startColumn, ScriptError.IDENTIFIER_TOO_LONG, limits.maxIdentifier());
		}
		Token.Type keyword = Token.KEYWORDS.get(text);
		return new Token(keyword != null ? keyword : Token.Type.NAME, text, 0.0, line, startColumn);
	}

	private Token number(int startColumn) {
		int start = pos;
		digits();
		if (pos + 1 < source.length() && source.charAt(pos) == '.' && isDigit(source.charAt(pos + 1))) {
			pos++;
			digits();
		}
		if (pos < source.length() && (source.charAt(pos) == 'e' || source.charAt(pos) == 'E')) {
			int mark = pos;
			pos++;
			if (pos < source.length() && (source.charAt(pos) == '+' || source.charAt(pos) == '-')) {
				pos++;
			}
			if (pos >= source.length() || !isDigit(source.charAt(pos))) {
				throw error(startColumn, ScriptError.BAD_NUMBER, source.substring(start, Math.min(source.length(), mark + 2)));
			}
			digits();
		}
		if (pos < source.length() && isIdentPart(source.charAt(pos))) {
			// « 12abc » : un nombre collé à un nom.
			throw error(startColumn, ScriptError.BAD_NUMBER, source.substring(start, Math.min(source.length(), pos + 1)));
		}
		String text = source.substring(start, pos);
		if (text.length() > MAX_NUMBER_LENGTH) {
			throw error(startColumn, ScriptError.BAD_NUMBER, text.substring(0, 16) + "…");
		}
		double value;
		try {
			value = Double.parseDouble(text);
		} catch (NumberFormatException e) {
			throw error(startColumn, ScriptError.BAD_NUMBER, text);
		}
		if (!Double.isFinite(value)) {
			throw error(startColumn, ScriptError.BAD_NUMBER, text);
		}
		return new Token(Token.Type.NUMBER, text, value, line, startColumn);
	}

	private static boolean isDigit(char c) {
		return c >= '0' && c <= '9';
	}

	private void digits() {
		while (pos < source.length() && isDigit(source.charAt(pos))) {
			pos++;
		}
	}

	private Token string(int startColumn) {
		pos++;
		StringBuilder out = new StringBuilder();
		while (true) {
			if (pos >= source.length() || source.charAt(pos) == '\n') {
				throw error(startColumn, ScriptError.UNTERMINATED_STRING);
			}
			char c = source.charAt(pos);
			if (c == '"') {
				pos++;
				break;
			}
			if (c == '\\') {
				if (pos + 1 >= source.length()) {
					throw error(startColumn, ScriptError.UNTERMINATED_STRING);
				}
				char e = source.charAt(pos + 1);
				switch (e) {
					case '"' -> out.append('"');
					case '\\' -> out.append('\\');
					case 'n' -> out.append('\n');
					case 't' -> out.append('\t');
					default -> throw error(column(), ScriptError.BAD_ESCAPE, "\\" + shown(e));
				}
				pos += 2;
			} else {
				out.append(c);
				pos++;
			}
			if (out.length() > limits.maxString()) {
				throw error(startColumn, ScriptError.LITERAL_TOO_LONG, limits.maxString());
			}
		}
		return new Token(Token.Type.STRING, out.toString(), 0.0, line, startColumn);
	}
}
