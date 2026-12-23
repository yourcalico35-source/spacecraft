package com.spacecraft.ship.wheel;

/**
 * État d'exécution d'une roue (objet mutable alloué une fois par {@link WheelSet}, jamais par sous-pas) : géométrie dans le
 * repère du corps, commandes du tick, puis grandeurs du sous-pas en cours dans le repère monde (profil, contrainte, impulsions
 * cumulées). Lu et écrit par {@link WheelCast} et {@link WheelSolver} seulement.
 */
final class WheelState {
	// --- Repère du corps : fixe (spécification) ou par tick (orientation, braquage) ----------------------
	/** Centre de roue en butée haute (point A). */
	double topX, topY, topZ;
	/** Haut de la suspension ({@code −u}), unitaire. */
	double upX, upY, upZ;
	/** Sens de roulement orienté, non braqué. */
	double f0X, f0Y, f0Z;
	/** Sens de roulement braqué. */
	double fX, fY, fZ;
	/** Axe de roue braqué ({@code up × f}) : direction des lignes de rayons. */
	double axleX, axleY, axleZ;
	/** Vitesse de coude {@code P_max/F_max} de la taille (m/s) : force pleine en dessous, puissance pleine au-dessus. */
	double kneeSpeed;

	// --- Commandes du tick (WheelDrive) -----------------------------------------------------------
	WheelDrive.Mode mode = WheelDrive.Mode.FREE;
	/** Commande de propulsion dans {@code [−1, 1]}, positive vers {@code f0}. */
	double drive;
	/** Angle de braquage (rad), positif vers {@code f0 × up}. */
	double steer;

	// --- Sous-pas (repère monde) ----------------------------------------------------------------------
	/** La roue touche le sol ({@code c ≤ course}). */
	boolean touching;
	/** La roue touchait au sous-pas précédent : ses impulsions servent au démarrage à chaud. */
	boolean warm;
	/** Plus petit écart {@code c} du profil (blocs ; +∞ en l'air) et compression {@code x = clamp(course − c, 0, course)}. */
	double gap = Double.POSITIVE_INFINITY;
	double compression;
	/** Normale de support (du sol vers la roue), unitaire, inclinaison bornée à 45° autour de {@code −u}. */
	double nx, ny, nz;
	/** Point d'application des efforts (sur la roue, le long de {@code −n}) et bras de levier depuis le centre de masse. */
	double px, py, pz;
	double rx, ry, rz;
	/** Directions longitudinale (sens de roulement dans le plan de contact) et latérale ({@code n × l}). */
	double lx, ly, lz;
	double sx, sy, sz;
	/** {@code I⁻¹·(r × d)} pour d = n, l, s. */
	double anX, anY, anZ, alX, alY, alZ, asX, asY, asZ;
	/** Masses effectives longitudinale et latérale ; masse molle, γ et biais de la suspension. */
	double massL, massS, massSoft, gamma, bias;
	/** Adhérence (μ × surface) et résistance au roulement effectives. */
	double mu, rolling;
	/** Rangée longitudinale de freinage : borne {@code min(brakeCoefficient·λ, brakeCap)}. */
	double brakeCoefficient, brakeCap;
	/** Rangée motrice : vitesse visée le long de l, borne d'impulsion {@code F·h}, γ et masse molle de la rangée. */
	double motorTarget, motorLimit, motorGamma, massMotor;
	/** Vitesse de roulement {@code v_l} au début du sous-pas (m/s). */
	double rollingSpeed;
	/** Impulsions cumulées (N·s) : suspension, freinage/roulement, moteur, latérale. */
	double lambdaN, lambdaB, lambdaM, lambdaS;
	/** Effort de la suspension au dernier sous-pas (N). */
	double load;
	/** Énergie motrice du tick en cours (J) et puissance moyenne du dernier tick terminé (W). */
	double energySum, tickPower;

	/** Applique le braquage {@code angle} au sens de roulement orienté : {@code f = f0·cos θ + (f0 × up)·sin θ}, axe {@code up × f}. */
	void steer(double angle) {
		steer = angle;
		double cos = Math.cos(angle);
		double sin = Math.sin(angle);
		double sideX = f0Y * upZ - f0Z * upY;
		double sideY = f0Z * upX - f0X * upZ;
		double sideZ = f0X * upY - f0Y * upX;
		fX = f0X * cos + sideX * sin;
		fY = f0Y * cos + sideY * sin;
		fZ = f0Z * cos + sideZ * sin;
		axleX = upY * fZ - upZ * fY;
		axleY = upZ * fX - upX * fZ;
		axleZ = upX * fY - upY * fX;
	}

	/** Oublie le contact et le démarrage à chaud (corps déplacé, gelé, sorti de la simulation, roues reconfigurées). */
	void forget() {
		touching = false;
		warm = false;
		gap = Double.POSITIVE_INFINITY;
		compression = 0.0;
		lambdaN = 0.0;
		lambdaB = 0.0;
		lambdaM = 0.0;
		lambdaS = 0.0;
		load = 0.0;
		rollingSpeed = 0.0;
	}
}
