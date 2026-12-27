package com.spacecraft.logic.program;

import com.spacecraft.script.ScriptLimits;

/**
 * Réglages serveur du bloc programmable (P9_DESIGN §15, lot 6), posés au lot S. Statiques comme {@code ShipSettings}.
 */
public final class ProgramSettings {
	public enum Mode {
		/** Les programmes s'exécutent. */
		ON,
		/** Programmes désactivés sur ce serveur (édition permise, exécution refusée). */
		OFF
	}

	public static Mode mode = Mode.ON;
	/** Instructions au plus par exécution d'un programme. */
	public static int stepsPerRun = 10_000;
	/** Instructions au plus par tick pour tout le serveur ; au-delà, les exécutions attendent le tick suivant. */
	public static int globalStepsPerTick = 100_000;
	/** Actions au plus par exécution. */
	public static int actionsPerRun = 64;
	/** Écrans au plus écrits par exécution. */
	public static int screensPerRun = 32;
	public static int sourceMaxChars = 8_000;
	public static int outputLines = 20;
	/** Variables persistantes au plus par programme. */
	public static int persistMaxVars = 32;
	/** Lignes au plus dans la source (lot 6). */
	public static int sourceMaxLines = 400;
	/** Cellules allouées au plus par exécution (chaînes et listes, lot 6). */
	public static int memoryPerRun = 65_536;
	/** Enregistrements de source par joueur et par seconde (lot 6). */
	public static int savesPerSecond = 2;
	/** Lancements en attente au plus par bloc (arguments gardés dans l'ordre, lot 6). */
	public static int pendingRunsPerBlock = 8;
	/** Blocs en attente au plus dans la file du serveur (lot 6). */
	public static int queueMax = 4_096;
	/** Blocs en attente au plus par propriétaire (revue finale, I2) : un joueur ne remplit pas la file des autres. */
	public static int queuePerOwner = 512;
	/**
	 * Coût minimal d'un lancement compté au budget du serveur, plus une instruction par grille de la construction (revue
	 * finale, I2) : résoudre la construction et lancer l'interpréteur n'est pas gratuit, même pour un programme vide.
	 */
	public static int minRunCost = 50;
	/**
	 * Garde-fou temps réel de l'ordonnanceur (ms par tick, lot 6) : au-delà, plus aucun lancement ne démarre dans ce tick (un
	 * au moins). 0 : désactivé.
	 */
	public static double tickMillisBudget = 5.0;

	private ProgramSettings() {
	}

	/** Bornes du langage tirées des réglages (les autres valeurs du §10.2 sont fixes). */
	public static ScriptLimits limits() {
		ScriptLimits base = ScriptLimits.DEFAULT;
		return new ScriptLimits(Math.max(1, sourceMaxChars), Math.max(1, sourceMaxLines), base.maxDepth(), base.maxExprHeight(), base.maxIdentifier(),
			base.maxString(), base.maxVariables(), Math.max(0, persistMaxVars), Math.max(1, stepsPerRun), Math.max(0, actionsPerRun),
			Math.max(1, memoryPerRun), base.maxList(), Math.max(1, outputLines), base.outputLineLength(), Math.max(0, screensPerRun));
	}
}
