package com.spacecraft.ship.thrust.sound;

import com.spacecraft.content.block.ship.ThrusterType;

/**
 * Lois des sons de propulseurs (THRUSTER_SOUNDS_DESIGN §4.2 et §4.3), fonctions pures et sans allocation : volume, hauteur, portée,
 * gain de distance, air, poids des variantes normale et coque, lissage d'une voix et position de panoramique. Les constantes sont
 * dans {@link ThrusterSoundTuning}. Une entrée non finie (NaN, infinie) est traitée comme nulle, sauf mention contraire.
 */
public final class ThrusterSoundLaws {
	/** Indice du poids de la variante normale dans le tableau de {@link #weights}. */
	public static final int NORMAL = 0;
	/** Indice du poids de la variante coque ({@code _vacuum}) dans le tableau de {@link #weights}. */
	public static final int HULL = 1;

	private ThrusterSoundLaws() {
	}

	/** Gain de famille G_f, dans [0, 1]. */
	public static double gain(ThrusterType type) {
		return switch (type) {
			case HYDROGEN -> ThrusterSoundTuning.GAIN_HYDROGEN;
			case ATMOSPHERIC -> ThrusterSoundTuning.GAIN_ATMOSPHERIC;
			case ION -> ThrusterSoundTuning.GAIN_ION;
		};
	}

	/**
	 * Volume d'une voix : {@code G_f × min(1 ; 0,25 × S^(1/3))}, dans [0, G_f]. {@code sum} : poussée S en petits propulseurs
	 * (≥ 0) ; croissant, compressif ({@code V(2S) ≤ 2^(1/3) V(S)}) et plafonné.
	 */
	public static double volume(ThrusterType type, double sum) {
		double s = nonNegative(sum);
		return gain(type) * Math.min(1.0, ThrusterSoundTuning.VOLUME_SCALE * Math.pow(s, ThrusterSoundTuning.VOLUME_EXPONENT));
	}

	/**
	 * Hauteur d'une voix, bornée à [{@value ThrusterSoundTuning#PITCH_MIN} ; {@value ThrusterSoundTuning#PITCH_MAX}] : loi linéaire
	 * du régime par famille, × {@value ThrusterSoundTuning#LARGE_PITCH} pour un gros. {@code regime} est ramené dans [0, 1] ; pour
	 * l'atmosphérique, c'est le régime des canaux de l'hélice.
	 */
	public static double pitch(ThrusterType type, boolean large, double regime) {
		double r = clamp01(regime);
		double base = switch (type) {
			case HYDROGEN -> ThrusterSoundTuning.PITCH_HYDROGEN_BASE + ThrusterSoundTuning.PITCH_HYDROGEN_SLOPE * r;
			case ION -> ThrusterSoundTuning.PITCH_ION_BASE + ThrusterSoundTuning.PITCH_ION_SLOPE * r;
			case ATMOSPHERIC -> ThrusterSoundTuning.PITCH_ATMOSPHERIC_BASE + ThrusterSoundTuning.PITCH_ATMOSPHERIC_SLOPE * r;
		};
		return Math.clamp((large ? ThrusterSoundTuning.LARGE_PITCH : 1.0) * base, ThrusterSoundTuning.PITCH_MIN, ThrusterSoundTuning.PITCH_MAX);
	}

	/**
	 * Portée d'une voix (blocs) : {@code min(160 ; R_f × (1 + 0,6·log10(1 + S)))}, croissante avec S (≥ 0), au moins R_f et au plus
	 * {@value ThrusterSoundTuning#RANGE_MAX}.
	 */
	public static double range(ThrusterType type, double sum) {
		double base = switch (type) {
			case HYDROGEN -> ThrusterSoundTuning.RANGE_HYDROGEN;
			case ATMOSPHERIC -> ThrusterSoundTuning.RANGE_ATMOSPHERIC;
			case ION -> ThrusterSoundTuning.RANGE_ION;
		};
		return Math.min(ThrusterSoundTuning.RANGE_MAX, base * (1.0 + ThrusterSoundTuning.RANGE_GROWTH * Math.log10(1.0 + nonNegative(sum))));
	}

	/**
	 * Gain de distance {@code (1 − d/R)²} si {@code d < R}, 0 sinon : 1 à d ≤ 0, 0,25 à R/2, décroissant. {@code distance} et
	 * {@code range} en blocs ; une portée nulle ou non finie donne 0.
	 */
	public static double distanceGain(double distance, double range) {
		if (!(range > 0.0) || !Double.isFinite(range) || !(distance < range)) {
			return 0.0;
		}
		double f = 1.0 - Math.max(0.0, distance) / range;
		return f * f;
	}

	/**
	 * Air qui porte le son : {@code smoothstep(clamp(ρ / 0,5 ; 0 ; 1))}, 0 dans le vide, 1 dès ρ ≥ 0,5, continu et croissant.
	 * {@code density} : densité de l'air ({@code AtmosphereModel.density}).
	 */
	public static double airBlend(double density) {
		double x = clamp01(density / ThrusterSoundTuning.AIR_FULL_DENSITY);
		return x * x * (3.0 - 2.0 * x);
	}

	/**
	 * Poids des deux variantes d'une voix (§4.3), écrits dans {@code out[NORMAL]} et {@code out[HULL]} (tableau d'au moins 2 cases,
	 * réutilisable). Étrangère : normale {@code min(a_L, a_S)}, coque 0 ; d'appartenance : normale {@code a_L}, coque {@code 1 − a_L}.
	 * {@code airListener} (a_L, lissé) et {@code airSource} (a_S) sont des sorties de {@link #airBlend}, ramenées dans [0, 1].
	 */
	public static void weights(boolean own, double airListener, double airSource, double[] out) {
		double listener = clamp01(airListener);
		if (own) {
			out[NORMAL] = listener;
			out[HULL] = 1.0 - listener;
		} else {
			out[NORMAL] = Math.min(listener, clamp01(airSource));
			out[HULL] = 0.0;
		}
	}

	/** Volume visé de la variante normale : {@code V × g(d) × w_normal}. */
	public static double normalVolume(double volume, double distanceGain, double weight) {
		return nonNegative(volume) * nonNegative(distanceGain) * nonNegative(weight);
	}

	/** Volume visé de la variante coque : {@code V × 0,6 × w_coque}, sans atténuation de distance. */
	public static double hullVolume(double volume, double weight) {
		return nonNegative(volume) * ThrusterSoundTuning.HULL_GAIN * nonNegative(weight);
	}

	/** Niveau perçu d'une voix : le plus fort des deux volumes visés. */
	public static double level(double normal, double hull) {
		return Math.max(nonNegative(normal), nonNegative(hull));
	}

	/** Vrai si un niveau perçu (ou un volume de son ponctuel) atteint {@value ThrusterSoundTuning#AUDIBLE_LEVEL}. */
	public static boolean audible(double level) {
		return level >= ThrusterSoundTuning.AUDIBLE_LEVEL;
	}

	/**
	 * Un pas de durée {@code dt} (s) d'un filtre du premier ordre de constante {@code tau} (s) :
	 * {@code value + (target − value)·(1 − e^(−dt/τ))}. Sous 1e-6 de la cible, on la rejoint (pas de traîne de valeurs minuscules) ;
	 * {@code tau ≤ 0} donne la cible.
	 */
	public static double smooth(double value, double target, double tau, double dt) {
		if (!(tau > 0.0)) {
			return target;
		}
		double next = value + (target - value) * (1.0 - Math.exp(-dt / tau));
		return Math.abs(next - target) < 1.0e-6 ? target : next;
	}

	/**
	 * Position de panoramique (§4.2) : {@code P = L + (B − L) × max(1, 16 / |B − L|)}, même direction que la vraie source, à au moins
	 * {@value ThrusterSoundTuning#PAN_MIN_DISTANCE} blocs de l'auditeur. {@code L} : auditeur, {@code B} : barycentre monde. Écrit P dans
	 * {@code out[0..2]} (tableau d'au moins 3 cases, réutilisable) et renvoie la vraie distance {@code |B − L|}, celle du volume. Une
	 * source confondue avec l'auditeur (moins de 1e-9 bloc) n'a pas de direction : P = B.
	 */
	public static double panPosition(double lx, double ly, double lz, double bx, double by, double bz, double[] out) {
		double dx = bx - lx;
		double dy = by - ly;
		double dz = bz - lz;
		double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
		double stretch = distance < 1.0e-9 ? 1.0 : Math.max(1.0, ThrusterSoundTuning.PAN_MIN_DISTANCE / distance);
		out[0] = lx + dx * stretch;
		out[1] = ly + dy * stretch;
		out[2] = lz + dz * stretch;
		return distance;
	}

	private static double clamp01(double value) {
		return value > 0.0 ? Math.min(1.0, value) : 0.0;
	}

	private static double nonNegative(double value) {
		return value > 0.0 && value < Double.POSITIVE_INFINITY ? value : 0.0;
	}
}
