package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Fuzzing du langage GS (L6.1) : 10 000 sources aléatoires (jetons plausibles mêlés de caractères quelconques). La
 * compilation réussit ou lève une {@link ScriptError} de compilation ; un programme compilé s'exécute sans jamais d'erreur
 * interne ni d'exception non contrôlée. Graine fixe : reproductible.
 */
class ScriptFuzzTest {
	private static final List<String> VOCABULARY = List.of("var", "persist", "if", "then", "elif", "else", "end", "while", "do", "for", "in",
		"break", "continue", "return", "and", "or", "not", "true", "false", "nil", "x", "y", "i", "l", "=", "==", "!=", "<", "<=", ">", ">=", "+",
		"-", "*", "/", "%", "..", "(", ")", "[", "]", ",", ";", "\n", "0", "1", "2.5", "1e3", "\"a\"", "\"\"", "echo", "act", "get", "block",
		"group", "me", "len", "split", "sub", "str", "num", "abs", "min", "max", "sqrt", "round", "tick", "arg", "count", "grid", "gridact",
		"name", "kind", "exists", "typeof", "find", "clamp", "pow", "write", "bar", "color", "size", "clear", "\"red\"", "#");

	@Test
	void randomSourcesNeverEscape() {
		Random random = new Random(0x5EED_6L);
		FakeHost host = new FakeHost();
		host.add(10, "A", "battery").group("G").property("charge", 0.5);
		host.add(11, "E", "screen_1x1").screen(8).group("G");
		ScriptLimits limits = ScriptLimits.DEFAULT.withSteps(2_000);
		int compiled = 0;
		for (int n = 0; n < 10_000; n++) {
			String source = randomSource(random, n);
			CompiledScript script;
			try {
				script = ScriptCompiler.compile(source, limits);
			} catch (ScriptError e) {
				assertTrue(e.kind() == ScriptError.Kind.COMPILE, () -> "erreur d'analyse attendue : " + e.getMessage());
				continue;
			} catch (Throwable t) {
				fail("exception non contrôlée à l'analyse de : " + source, t);
				return;
			}
			compiled++;
			RunResult result = Interpreter.run(script, host, limits, "arg", Map.of());
			if (result.error() != null && result.error().kind() == ScriptError.Kind.INTERNAL) {
				fail("erreur interne à l'exécution de : " + source, result.cause());
			}
		}
		System.out.printf("[ScriptFuzzTest] 10 000 sources, %d compilées et exécutées%n", compiled);
		assertTrue(compiled > 50, "trop peu de sources valides pour éprouver l'interpréteur : " + compiled);
	}

	private static String randomSource(Random random, int n) {
		StringBuilder source = new StringBuilder();
		if (n % 3 == 0) {
			// Petits programmes presque valides : déclarations, puis instructions.
			source.append("var x = 1\nvar y = \"a\"\nvar l = group(\"G\")\n");
		}
		int length = 1 + random.nextInt(n % 10 == 0 ? 400 : 40);
		for (int i = 0; i < length; i++) {
			if (random.nextInt(25) == 0) {
				source.append((char) random.nextInt(0x3000));
			} else {
				source.append(VOCABULARY.get(random.nextInt(VOCABULARY.size())));
			}
			source.append(random.nextInt(4) == 0 ? "" : " ");
		}
		return source.toString();
	}

	/** Programmes valides générés : l'exécution aboutit ou s'arrête sur une erreur contrôlée. */
	@Test
	void generatedValidProgramsRun() {
		Random random = new Random(42);
		FakeHost host = new FakeHost();
		host.add(10, "A", "battery").group("G").property("charge", 0.5);
		host.add(11, "E", "screen_1x1").screen(8).group("G");
		int ran = 0;
		for (int n = 0; n < 2_000; n++) {
			StringBuilder source = new StringBuilder("var a = ").append(random.nextInt(10)).append("\nvar b = ").append(random.nextInt(10) + 1)
				.append("\n");
			for (int s = 0; s < 1 + random.nextInt(8); s++) {
				source.append(switch (random.nextInt(8)) {
					case 0 -> "a = a " + pick(random, "+", "-", "*", "/", "%") + " b\n";
					case 1 -> "if a " + pick(random, "<", ">", "==", "!=") + " b then echo(a) else b = b + 1 end\n";
					case 2 -> "for i = 1, " + random.nextInt(20) + " do a = a + i end\n";
					case 3 -> "while a < " + random.nextInt(100) + " do a = a + b end\n";
					case 4 -> "echo(str(a) .. \"/\" .. str(b))\n";
					case 5 -> "for x in group(\"G\") do act(x, \"on\") end\n";
					case 6 -> pick(random, "write(block(\"E\"), a, b)", "bar(group(\"G\"), a / b)", "size(block(\"E\"), 2)", "color(group(\"G\"), \"red\")",
						"clear(block(\"E\"))") + "\n";
					default -> "b = clamp(abs(b), 1, 9)\n";
				});
			}
			RunResult result = Interpreter.run(ScriptCompiler.compile(source.toString(), ScriptLimits.DEFAULT), host, ScriptLimits.DEFAULT, "",
				Map.of());
			if (result.error() != null && result.error().kind() == ScriptError.Kind.INTERNAL) {
				fail("erreur interne : " + source, result.cause());
			}
			ran++;
		}
		assertTrue(ran == 2_000);
	}

	private static String pick(Random random, String... options) {
		return options[random.nextInt(options.length)];
	}
}
