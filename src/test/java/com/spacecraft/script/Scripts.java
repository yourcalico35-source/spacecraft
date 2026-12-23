package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

/** Aides des tests du langage GS. */
final class Scripts {
	private Scripts() {
	}

	static CompiledScript compile(String source) {
		return ScriptCompiler.compile(source, ScriptLimits.DEFAULT);
	}

	static ScriptError compileError(String source) {
		ScriptError error = assertThrows(ScriptError.class, () -> compile(source), () -> "devait échouer : " + source);
		assertEquals(ScriptError.Kind.COMPILE, error.kind(), error.getMessage());
		return error;
	}

	static void assertCompileError(String source, String key, int line, int column) {
		ScriptError error = compileError(source);
		assertEquals(key, error.key(), () -> source + " → " + error.getMessage());
		assertEquals(line, error.line(), () -> "ligne de " + error.getMessage());
		if (column > 0) {
			assertEquals(column, error.column(), () -> "colonne de " + error.getMessage());
		}
	}

	static RunResult run(String source) {
		return run(source, new FakeHost());
	}

	static RunResult run(String source, FakeHost host) {
		return run(source, host, "", Map.of());
	}

	static RunResult run(String source, FakeHost host, String argument, Map<String, ScriptValue> persisted) {
		return Interpreter.run(compile(source), host, ScriptLimits.DEFAULT, argument, persisted);
	}

	/** Sortie d'un lancement réussi, lignes jointes par « | ». */
	static String output(String source) {
		return output(source, new FakeHost());
	}

	static String output(String source, FakeHost host) {
		RunResult result = run(source, host);
		assertTrue(result.ok(), () -> "erreur inattendue : " + result.error().getMessage() + " pour " + source);
		return String.join("|", result.output());
	}

	static ScriptError runError(String source, FakeHost host) {
		RunResult result = run(source, host);
		assertTrue(!result.ok(), () -> "devait échouer : " + source + " → " + result.output());
		return result.error();
	}
}
