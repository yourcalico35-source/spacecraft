package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Analyse lexicale du langage GS : jetons, positions, nombres, chaînes, commentaires, erreurs positionnées. */
class ScriptLexerTest {
	private static List<Token> tokens(String source) {
		return Lexer.tokenize(source, ScriptLimits.DEFAULT);
	}

	private static List<Token.Type> types(String source) {
		return tokens(source).stream().map(Token::type).toList();
	}

	private static ScriptError error(String source) {
		return assertThrows(ScriptError.class, () -> tokens(source));
	}

	@Test
	void tokensCarryPositions() {
		List<Token> list = tokens("var x = 3.5 # commentaire\n  x = x .. \"a\\\"b\"");
		assertEquals(List.of(Token.Type.VAR, Token.Type.NAME, Token.Type.ASSIGN, Token.Type.NUMBER, Token.Type.NAME, Token.Type.ASSIGN,
			Token.Type.NAME, Token.Type.CONCAT, Token.Type.STRING, Token.Type.EOF), list.stream().map(Token::type).toList());
		assertEquals(3.5, list.get(3).number());
		assertEquals(1, list.get(3).line());
		assertEquals(9, list.get(3).column());
		Token second = list.get(4);
		assertEquals(2, second.line());
		assertEquals(3, second.column());
		assertEquals("a\"b", list.get(8).text());
		assertEquals(2, list.get(9).line(), "fin à la dernière ligne");
	}

	@Test
	void numbersOperatorsAndKeywords() {
		assertEquals(List.of(Token.Type.NUMBER, Token.Type.CONCAT, Token.Type.NUMBER, Token.Type.EOF), types("1..2"));
		assertEquals(1000.0, tokens("1e3").getFirst().number());
		assertEquals(0.025, tokens("2.5e-2").getFirst().number());
		assertEquals(List.of(Token.Type.EQ, Token.Type.NE, Token.Type.LE, Token.Type.GE, Token.Type.LT, Token.Type.GT, Token.Type.ASSIGN,
			Token.Type.PERCENT, Token.Type.LBRACKET, Token.Type.RBRACKET, Token.Type.SEMICOLON, Token.Type.EOF), types("== != <= >= < > = % [ ] ;"));
		assertEquals(List.of(Token.Type.IF, Token.Type.THEN, Token.Type.ELIF, Token.Type.ELSE, Token.Type.END, Token.Type.PERSIST, Token.Type.NAME,
			Token.Type.EOF), types("if then elif else end persist Persist"));
		assertEquals(List.of(Token.Type.STRING, Token.Type.EOF), types("\"tab\\tligne\\n\\\\\""));
		assertEquals("tab\tligne\n\\", tokens("\"tab\\tligne\\n\\\\\"").getFirst().text());
		assertEquals(List.of(Token.Type.EOF), types("   # rien\r\n\t# encore"));
	}

	@Test
	void errorsArePositioned() {
		ScriptError unterminated = error("x = \"abc\ny = 2");
		assertEquals(ScriptError.UNTERMINATED_STRING, unterminated.key());
		assertEquals(1, unterminated.line());
		assertEquals(5, unterminated.column());
		ScriptError badChar = error("x = 1\n  y = @");
		assertEquals(ScriptError.UNEXPECTED_CHAR, badChar.key());
		assertEquals(2, badChar.line());
		assertEquals(7, badChar.column());
		assertEquals("@", badChar.args().getFirst());
		assertEquals(ScriptError.UNEXPECTED_CHAR, error("café = 1").key(), "lettres accentuées refusées dans les noms");
		assertEquals("U+0000", error("x = \u0000").args().getFirst(), "caractère de contrôle montré par son code");
		assertEquals(ScriptError.IDENTIFIER_TOO_LONG, error("a".repeat(33)).key());
		tokens("a".repeat(32));
		assertEquals(ScriptError.LITERAL_TOO_LONG, error("\"" + "x".repeat(257) + "\"").key());
		tokens("\"" + "x".repeat(256) + "\"");
		assertEquals(ScriptError.BAD_ESCAPE, error("\"a\\q\"").key());
		assertEquals(ScriptError.BAD_NUMBER, error("1e").key());
		assertEquals(ScriptError.BAD_NUMBER, error("12abc").key());
		assertEquals(ScriptError.BAD_NUMBER, error("1e400").key(), "nombre infini refusé");
		assertEquals(ScriptError.UNEXPECTED_CHAR, error("x.y").key());
		assertEquals(ScriptError.UNEXPECTED_CHAR, error("!x").key());
		assertEquals(ScriptError.Kind.COMPILE, error("$").kind());
	}
}
