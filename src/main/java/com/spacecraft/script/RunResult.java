package com.spacecraft.script;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Résultat d'un lancement ({@link Interpreter#run}) : erreur éventuelle, instructions consommées, sortie ({@code echo},
 * gardée même en cas d'erreur pour aider au débogage), actions à exécuter, pages d'écran à publier (une par écran, dans
 * l'ordre du premier appel) et variables persistantes à garder. En cas d'erreur, aucune action, aucune page et les variables
 * persistantes d'avant le lancement (tout ou rien).
 *
 * @param cause exception inattendue à l'origine d'une erreur {@link ScriptError.Kind#INTERNAL} (à journaliser), sinon null
 */
public record RunResult(@Nullable ScriptError error, int steps, int memory, List<String> output, List<ScriptAction> actions,
		List<ScreenWrite> screens, Map<String, ScriptValue> persisted, @Nullable Throwable cause) {
	public RunResult {
		output = List.copyOf(output);
		actions = List.copyOf(actions);
		screens = List.copyOf(screens);
		persisted = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(persisted));
	}

	public boolean ok() {
		return error == null;
	}
}
