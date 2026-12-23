package com.spacecraft.content.blockentity;

/** État d'un procédé de machine, affiché dans son écran. */
public enum MachineStatus {
	/** Rien à faire (entrée ou file d'attente vide). */
	IDLE,
	WORKING,
	/** Sortie pleine. */
	BLOCKED,
	/** Ingrédients manquants pour l'élément en tête de file. */
	MISSING_INGREDIENTS,
	/** Tout est prêt, mais le réseau ne fournit aucune énergie. */
	NO_POWER;

	private static final MachineStatus[] VALUES = values();

	public static MachineStatus byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : IDLE;
	}
}
