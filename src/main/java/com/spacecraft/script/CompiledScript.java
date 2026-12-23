package com.spacecraft.script;

import java.util.List;

/**
 * Programme GS compilé ({@link ScriptCompiler#compile}) : arbre syntaxique résolu, nombre d'emplacements de variables,
 * noms des variables persistantes (dans l'ordre de déclaration) et nombre d'instructions. Immuable ; jamais persisté (le
 * bloc garde la source et recompile au chargement).
 */
public record CompiledScript(Ast.Block program, int slotCount, List<String> persistNames, int statementCount) {
	public CompiledScript {
		persistNames = List.copyOf(persistNames);
	}
}
