package com.spacecraft.camera;

/**
 * Ressort critique exact d'une grandeur scalaire (caméra orbitale, {@code CAMERA_DESIGN.md} décision 2). Pour une cible
 * constante, le pas est la solution exacte de {@code e'' = −2ω·e' − ω²·e} (e = valeur − cible, u = vitesse) :
 * <pre>
 * k = exp(−ω·dt) ; j = (u + ω·e)·dt ; e' = (e + j)·k ; u' = (u − ω·j)·k
 * </pre>
 * Composer deux pas de dt/2 donne donc exactement un pas de dt : la trajectoire ne dépend pas du taux d'images. Pas de
 * dépassement depuis le repos. Une pulsation nulle, négative ou infinie rend le ressort rigide (valeur = cible).
 */
public final class CriticalSpring {
	/** Pas de temps maximal (s) : au-delà (pause, saccade), le pas est borné. */
	public static final double MAX_DT = 0.1;

	private double value;
	private double velocity;

	public double value() {
		return value;
	}

	public double velocity() {
		return velocity;
	}

	/** Valeur imposée, au repos. */
	public void reset(double value) {
		this.value = value;
		this.velocity = 0.0;
	}

	/** Valeur et vitesse imposées. */
	public void set(double value, double velocity) {
		this.value = value;
		this.velocity = velocity;
	}

	/**
	 * Un pas de {@code dt} secondes (borné à [0 ; {@value #MAX_DT}]) vers {@code target}. Une cible non finie est ignorée (la
	 * valeur ne devient jamais NaN).
	 */
	public double step(double target, double omega, double dt) {
		if (!Double.isFinite(target)) {
			return value;
		}
		if (isRigid(omega)) {
			value = target;
			velocity = 0.0;
			return value;
		}
		double h = clampDt(dt);
		if (h == 0.0 || value == target && velocity == 0.0) {
			// Pas de temps nul, ou au repos sur la cible (cas courant : décalages d'orbite, distance) : rien à calculer.
			return value;
		}
		double e = value - target;
		double k = Math.exp(-omega * h);
		double j = (velocity + omega * e) * h;
		value = target + (e + j) * k;
		velocity = (velocity - omega * j) * k;
		return value;
	}

	/** Rapprochement immédiat : la valeur ne dépasse plus {@code max} ; si elle est ramenée, le ressort repart du repos. */
	public void limit(double max) {
		if (value > max) {
			value = max;
			velocity = 0.0;
		}
	}

	/** Pulsation effective selon le lissage {@code s} ∈ [0 ; 2] : ω/s, infinie (rigide) pour s = 0. */
	public static double omega(double base, double smoothing) {
		return smoothing <= 0.0 ? Double.POSITIVE_INFINITY : base / smoothing;
	}

	/** Pulsation nulle, négative, NaN ou infinie : ressort rigide. */
	public static boolean isRigid(double omega) {
		return !(omega > 0.0) || omega == Double.POSITIVE_INFINITY;
	}

	/** Pas de temps borné à [0 ; {@value #MAX_DT}] (NaN → 0). */
	public static double clampDt(double dt) {
		return dt > 0.0 ? Math.min(dt, MAX_DT) : 0.0;
	}
}
