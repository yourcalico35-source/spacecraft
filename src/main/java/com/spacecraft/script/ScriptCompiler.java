package com.spacecraft.script;

/**
 * Compilation d'une source GS : bornes de taille (caractères, lignes), analyse lexicale ({@link Lexer}), puis syntaxique
 * ({@link Parser}). Même code sur le serveur (qui ne croit jamais le client) et sur le client (bouton « Vérifier » de
 * l'éditeur). Ne lève que des {@link ScriptError} de compilation.
 */
public final class ScriptCompiler {
	private ScriptCompiler() {
	}

	/** Programme compilé, ou {@link ScriptError} positionnée. */
	public static CompiledScript compile(String source, ScriptLimits limits) {
		if (source.length() > limits.maxSourceChars()) {
			throw new ScriptError(ScriptError.Kind.COMPILE, 0, 0, ScriptError.SOURCE_TOO_LONG, limits.maxSourceChars());
		}
		int lines = lineCount(source);
		if (lines > limits.maxSourceLines()) {
			throw new ScriptError(ScriptError.Kind.COMPILE, limits.maxSourceLines() + 1, 1, ScriptError.TOO_MANY_LINES, limits.maxSourceLines());
		}
		return Parser.parse(Lexer.tokenize(source, limits), limits);
	}

	/** Nombre de lignes (sauts de ligne + 1). */
	public static int lineCount(String source) {
		int lines = 1;
		for (int i = 0; i < source.length(); i++) {
			if (source.charAt(i) == '\n') {
				lines++;
			}
		}
		return lines;
	}
}
