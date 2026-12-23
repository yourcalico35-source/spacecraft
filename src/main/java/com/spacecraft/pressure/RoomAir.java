package com.spacecraft.pressure;

/**
 * Air de la pièce où respire un joueur (P7_DESIGN §7.1) : contrat avec la survie (P5, {@code survival/Breathability}).
 *
 * <p>Règle retenue (D8, écart à une phrase de P5 §4.1) : <b>respirable = environnement respirable OU pièce étanche
 * pressurisée à {@link PressureSettings#breathableRoomLevel} ou plus</b> ({@link #combine}). Dans un environnement
 * irrespirable, une pièce en attente de calcul ({@link Kind#PENDING}) garde le verdict précédent. Une pièce ne rend donc
 * jamais irrespirable un air qui l'est (pièce vide sur Terre), et créer puis dépressuriser une pièce ne fabrique pas d'O2.
 *
 * @param level niveau d'O2 de 0 à 1 (0 si la pièce fuit ou s'il n'y en a pas)
 * @param ship  la pièce est à bord d'un vaisseau
 */
public record RoomAir(Kind kind, float level, boolean ship) {
	public enum Kind {
		/** Aucune pièce connue à cet endroit. */
		NONE,
		SEALED,
		LEAKING,
		/** Calcul en attente (chunk inaccessible, connexion récente) : garder la valeur précédente. */
		PENDING;

		private static final Kind[] VALUES = values();

		public static Kind byOrdinal(int ordinal) {
			return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : NONE;
		}
	}

	public static final RoomAir NONE = new RoomAir(Kind.NONE, 0.0F, false);

	/** Air de la pièce seul : étanche et pressurisée au seuil ou plus. */
	public boolean breathable() {
		return kind == Kind.SEALED && level >= PressureSettings.breathableRoomLevel;
	}

	/**
	 * Verdict de respiration (pur, pour {@code Breathability.at} de P5) : vrai si l'environnement est respirable ; sinon la
	 * valeur précédente si la pièce est en attente, sinon la pièce. L'environnement l'emporte sur une pièce en attente
	 * (fusion avec P5) : un joueur qui arrive de l'espace dans l'overworld près d'une base en cours de calcul ne suffoque
	 * pas à l'air libre sur le verdict de l'espace.
	 *
	 * @param environmentBreathable l'atmosphère de la dimension est respirable à hauteur des yeux
	 * @param previous              verdict du tick précédent (vrai au premier tick)
	 */
	public static boolean combine(boolean environmentBreathable, RoomAir air, boolean previous) {
		if (environmentBreathable) {
			return true;
		}
		return air.kind() == Kind.PENDING ? previous : air.breathable();
	}
}
