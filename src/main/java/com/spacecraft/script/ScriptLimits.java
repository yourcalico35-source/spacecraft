package com.spacecraft.script;

/**
 * Bornes d'un programme GS (P9_DESIGN §10.2) : à l'analyse (taille de la source, imbrication, identifiants, chaînes,
 * variables) et à l'exécution (instructions, actions, mémoire allouée, listes, sortie). Le serveur les tire de
 * {@code ProgramSettings} ; le client vérifie avec les mêmes valeurs (envoyées dans l'état de l'écran).
 *
 * @param maxSourceChars   caractères de la source
 * @param maxSourceLines   lignes de la source
 * @param maxDepth         imbrication des blocs et des parenthèses (garde de récursion de l'analyseur)
 * @param maxExprHeight    hauteur d'un arbre d'expression (garde de récursion de l'interpréteur)
 * @param maxIdentifier    longueur d'un identifiant
 * @param maxString        longueur d'une chaîne (littérale ou calculée)
 * @param maxVariables     variables déclarées dans un programme
 * @param maxPersist       variables persistantes
 * @param stepsPerRun      instructions par lancement
 * @param actionsPerRun    actions par lancement
 * @param memoryPerRun     cellules allouées par lancement (chaînes : 1 + longueur / 8 ; listes : 1 + taille)
 * @param maxList          éléments d'une liste
 * @param outputLines      lignes de sortie gardées ({@code echo})
 * @param outputLineLength longueur d'une ligne de sortie
 * @param screensPerRun    écrans écrits par lancement (la taille d'une page est fixe : {@link ScreenPage})
 */
public record ScriptLimits(int maxSourceChars, int maxSourceLines, int maxDepth, int maxExprHeight, int maxIdentifier, int maxString,
		int maxVariables, int maxPersist, int stepsPerRun, int actionsPerRun, int memoryPerRun, int maxList, int outputLines,
		int outputLineLength, int screensPerRun) {
	/** Valeurs du §10.2 (et de {@code ProgramSettings} par défaut). */
	public static final ScriptLimits DEFAULT = new ScriptLimits(8_000, 400, 32, 200, 32, 256, 256, 32, 10_000, 64, 65_536, 1_024, 20, 256, 32);

	public ScriptLimits {
		if (maxSourceChars < 1 || maxSourceLines < 1 || maxDepth < 1 || maxExprHeight < 8 || maxIdentifier < 1 || maxString < 16
			|| maxVariables < 1 || maxPersist < 0 || stepsPerRun < 1 || actionsPerRun < 0 || memoryPerRun < 1 || maxList < 1
			|| outputLines < 1 || outputLineLength < 16 || screensPerRun < 0) {
			throw new IllegalArgumentException("bornes de programme invalides");
		}
	}

	/** Mêmes bornes, autre quota d'instructions (tests). */
	public ScriptLimits withSteps(int steps) {
		return new ScriptLimits(maxSourceChars, maxSourceLines, maxDepth, maxExprHeight, maxIdentifier, maxString, maxVariables, maxPersist, steps,
			actionsPerRun, memoryPerRun, maxList, outputLines, outputLineLength, screensPerRun);
	}
}
