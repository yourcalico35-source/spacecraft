package com.spacecraft.script;

import static com.spacecraft.script.Scripts.assertCompileError;
import static com.spacecraft.script.Scripts.compile;
import static com.spacecraft.script.Scripts.compileError;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Analyse syntaxique du langage GS (L6.1) : grammaire complète, erreurs avec ligne et colonne, portées, bornes de la source,
 * imbrication 32 acceptée et 33 refusée sans {@link StackOverflowError}, chaînes d'opérateurs très longues sans récursion.
 */
class ScriptParserTest {
	static final String FULL = """
		# Grammaire complète
		persist var mode = "attente"
		persist var compte = 0
		var seuil = 0.95
		var cargo = block("Cargo")
		if cargo and get(cargo, "fill") > seuil then
		  for f in group("Foreuses") do act(f, "off") end
		  mode = "plein"
		elif cargo == nil then
		  echo("pas de cargo")
		else
		  mode = "minage"
		end
		var i = 0
		while i < 10 do
		  i = i + 1
		  if i % 2 == 0 then continue end
		  if i > 7 then break end
		end
		for k = 10, 1, -3 do echo(k) end
		var l = split("a,b,c", ",")
		echo(l[1] .. l[2], len(l), -i, not true, (1 + 2) * 3 / 4 - 5 % 2)
		compte = compte + 1;
		gridact("dampeners_toggle")
		return
		""";

	@Test
	void fullGrammarParses() {
		CompiledScript script = compile(FULL);
		assertEquals(List.of("mode", "compte"), script.persistNames());
		assertTrue(script.slotCount() >= 7, "variables : " + script.slotCount());
		assertTrue(script.statementCount() > 15);
		compile("");
		compile("# seulement un commentaire");
		compile("echo(1) echo(2); ; echo(3)");
	}

	@Test
	void errorsHaveLineAndColumn() {
		assertCompileError("if true then\n  echo(1)\n", ScriptError.UNCLOSED, 1, 1);
		assertCompileError("x = 1", ScriptError.UNDECLARED, 1, 1);
		assertCompileError("var x = 1\nvar x = 2", ScriptError.ALREADY_DECLARED, 2, 5);
		assertCompileError("var y = 1\nif y then\n  persist var z = 1\nend", ScriptError.PERSIST_TOP_LEVEL, 3, 3);
		assertCompileError("break", ScriptError.OUTSIDE_LOOP, 1, 1);
		assertCompileError("echo(1)\nfoo(2)", ScriptError.UNKNOWN_FUNCTION, 2, 1);
		assertCompileError("echo()", ScriptError.ARITY, 1, 1);
		assertCompileError("var t = tick(1)", ScriptError.ARITY, 1, 9);
		assertCompileError("if 1 < 2 < 3 then end", ScriptError.CHAINED_COMPARISON, 1, 10);
		assertCompileError("var a = 1\na + 2", ScriptError.EXPECTED, 2, 3);
		assertCompileError("then", ScriptError.STATEMENT_EXPECTED, 1, 1);
		assertCompileError("var = 3", ScriptError.NAME_EXPECTED, 1, 5);
		assertCompileError("var x = (1 + 2", ScriptError.UNEXPECTED_END, 1, 15);
		assertCompileError("var x = 1 +", ScriptError.EXPRESSION_EXPECTED, 1, 12);
		assertCompileError("while true echo(1) end", ScriptError.EXPECTED, 1, 12);
		assertCompileError("var min = 3", ScriptError.RESERVED_NAME, 1, 5);
		assertCompileError("for i in 3 echo(i) end", ScriptError.EXPECTED, 1, 12);
		assertCompileError("for i do end", ScriptError.EXPECTED, 1, 7);
		assertCompileError("end", ScriptError.STATEMENT_EXPECTED, 1, 1);
		assertCompileError("if true then echo(1) else echo(2) else echo(3) end", ScriptError.EXPECTED, 1, 35);
		ScriptError unclosed = compileError("var a = 1\nwhile a < 3 do\n  a = a + 1\n");
		assertEquals(List.of("while", "2"), unclosed.args(), "mot-clé et ligne du bloc non fermé");
	}

	@Test
	void scopesAreBlockLocal() {
		compile("var x = 1\nif true then var x = 2 echo(x) end\necho(x)");
		assertCompileError("if true then var y = 2 end\necho(y)", ScriptError.UNDECLARED, 2, 6);
		assertCompileError("for i = 1, 3 do end\necho(i)", ScriptError.UNDECLARED, 2, 6);
		assertCompileError("var z = z", ScriptError.UNDECLARED, 1, 9);
		StringBuilder many = new StringBuilder();
		for (int i = 0; i < 257; i++) {
			many.append("var v").append(i).append(" = ").append(i).append('\n');
		}
		assertCompileError(many.toString(), ScriptError.TOO_MANY_VARIABLES, 257, 5);
		StringBuilder persists = new StringBuilder();
		for (int i = 0; i < 33; i++) {
			persists.append("persist var p").append(i).append(" = 0\n");
		}
		assertCompileError(persists.toString(), ScriptError.TOO_MANY_PERSIST, 33, 1);
	}

	@Test
	void sourceBounds() {
		assertCompileError("#".repeat(8001), ScriptError.SOURCE_TOO_LONG, 0, 0);
		compile("#".repeat(8000));
		assertCompileError("\n".repeat(400), ScriptError.TOO_MANY_LINES, 401, 1);
		compile("\n".repeat(399));
	}

	@Test
	void nestingOf32AcceptedAnd33Refused() {
		assertEquals(32, ScriptLimits.DEFAULT.maxDepth());
		compile(nestedIfs(32));
		assertCompileError(nestedIfs(33), ScriptError.TOO_DEEP, 34, 1);
		compile("var x = " + "(".repeat(32) + "1" + ")".repeat(32));
		assertEquals(ScriptError.TOO_DEEP, compileError("var x = " + "(".repeat(33) + "1" + ")".repeat(33)).key());
		assertEquals(ScriptError.TOO_DEEP, compileError("var x = " + "abs(".repeat(33) + "1" + ")".repeat(33)).key());
		// Très au-delà : toujours une erreur propre, jamais de débordement de pile.
		assertEquals(ScriptError.TOO_DEEP, compileError("var x = " + "(".repeat(3000) + "1" + ")".repeat(3000)).key());
		assertEquals(ScriptError.TOO_DEEP, compileError("var x = 0 " + "if true then ".repeat(400) + "x = 1" + " end".repeat(400)).key());
	}

	private static String nestedIfs(int depth) {
		StringBuilder source = new StringBuilder("var x = 0\n");
		for (int i = 0; i < depth; i++) {
			source.append("if true then\n");
		}
		source.append("x = 1\n");
		source.append("end\n".repeat(depth));
		return source.toString();
	}

	@Test
	void longOperatorChainsAreSafe() {
		String sum = "var x = 1" + " + 1".repeat(1500);
		assertEquals(ScriptError.TOO_COMPLEX, compileError(sum).key(), "arbre trop haut refusé");
		assertEquals(ScriptError.TOO_COMPLEX, compileError("var x = \"a\"" + " .. \"a\"".repeat(1000)).key());
		assertEquals(ScriptError.TOO_COMPLEX, compileError("var x = " + "not ".repeat(1500) + "true").key());
		compile("var x = " + "- ".repeat(3000) + "1");
		compile("var x = 1" + " + 1".repeat(150));
		assertEquals(1.0, ((ScriptValue.Num) ((Ast.Literal) ((Ast.VarDecl) compile("var x = - - 1").program().statements().getFirst()).value())
			.value()).value(), "moins répété replié");
	}

	@Test
	void precedenceShape() {
		Ast.VarDecl decl = (Ast.VarDecl) compile("var x = not 1 + 2 * 3 == 7 and true or false").program().statements().getFirst();
		Ast.Logical or = (Ast.Logical) decl.value();
		assertTrue(!or.and(), "or au sommet");
		Ast.Logical and = (Ast.Logical) or.left();
		Ast.Unary not = (Ast.Unary) and.left();
		Ast.Binary eq = (Ast.Binary) not.operand();
		assertEquals(Ast.BinaryOp.EQ, eq.op(), "not a == b vaut not (a == b)");
		Ast.Binary add = (Ast.Binary) eq.left();
		assertEquals(Ast.BinaryOp.ADD, add.op());
		assertEquals(Ast.BinaryOp.MUL, ((Ast.Binary) add.right()).op());
		Ast.Binary concat = (Ast.Binary) ((Ast.VarDecl) compile("var s = \"a\" .. \"b\" .. \"c\"").program().statements().getFirst()).value();
		assertTrue(concat.left() instanceof Ast.Literal && concat.right() instanceof Ast.Binary, "concaténation associative à droite");
	}

	@Test
	void highlightingCoversEveryCharacter() {
		String line = "if get(b, \"fill\") > 0.5 then act(b, \"on\") end # fin";
		List<ScriptSyntax.Span> spans = ScriptSyntax.highlight(line);
		int at = 0;
		for (ScriptSyntax.Span span : spans) {
			assertEquals(at, span.start());
			at = span.end();
		}
		assertEquals(line.length(), at);
		assertEquals(ScriptSyntax.Kind.KEYWORD, spans.getFirst().kind());
		assertTrue(spans.stream().anyMatch(span -> span.kind() == ScriptSyntax.Kind.BUILTIN && line.substring(span.start(), span.end()).equals("get")));
		assertTrue(spans.stream().anyMatch(span -> span.kind() == ScriptSyntax.Kind.STRING && line.substring(span.start(), span.end()).equals("\"fill\"")));
		assertEquals(ScriptSyntax.Kind.COMMENT, spans.getLast().kind());
		ScriptSyntax.highlight("\"non fermée \\");
		ScriptSyntax.highlight("");
	}
}
