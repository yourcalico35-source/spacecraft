package com.spacecraft.ship.collision;

import net.minecraft.core.Direction;

/**
 * Point de contact entre un vaisseau et le monde pendant un sous-pas (objet mutable, recyclé d'un sous-pas à
 * l'autre par {@link CollisionBody}). Repère monde sauf mention contraire.
 *
 * <p>La normale {@code n} est la direction dans laquelle le contact pousse le vaisseau (du monde vers le vaisseau).
 * La séparation est la distance signée le long de {@code n} : positive pour un contact spéculatif (pas encore
 * touché), négative en pénétration.
 */
final class Contact {
	/**
	 * Clé d'échantillon de coque (≥ 0) ou de point du monde (< 0), mêlée à l'indice de partie ({@link CollisionBody#partKey}) :
	 * identité d'un sous-pas et d'un tick à l'autre.
	 */
	long key;
	/** Partie du corps concernée (0 : le vaisseau lui-même). */
	int part;
	/** Face de la grille testée (monde pour un échantillon de coque, vaisseau pour un point du monde). */
	Direction face;
	double px, py, pz;
	double nx, ny, nz;
	double separation;
	/** Point du vaisseau concerné, repère local de la partie (dégâts). */
	double localX, localY, localZ;

	// --- Préparé par le solveur ---------------------------------------------------------------
	/** Bras de levier r = p − x (centre de masse). */
	double rx, ry, rz;
	double t1x, t1y, t1z, t2x, t2y, t2z;
	/** r × n, r × t1, r × t2. */
	double rnX, rnY, rnZ, rt1X, rt1Y, rt1Z, rt2X, rt2Y, rt2Z;
	/** I⁻¹·(r × u) pour u = n, t1, t2. */
	double anX, anY, anZ, at1X, at1Y, at1Z, at2X, at2Y, at2Z;
	/** Masses effectives 1/K. */
	double massN, massT1, massT2;
	/** Vitesse normale minimale visée (restitution ou approche spéculative). */
	double bias;
	/** Vitesse d'approche au début du sous-pas, avant forces et démarrage à chaud (−v_n, m/s ; relevé des chocs). */
	double approach;
	/** Impulsions cumulées (N·s) : normale, tangentes, pseudo-impulsion de correction de position. */
	double lambdaN, lambdaT1, lambdaT2, lambdaP;
	/** Relevé comme choc à ce sous-pas (fin de sous-pas) : sa suite au sous-pas suivant peut l'être encore. */
	boolean impact;
	/** Contact « jante » d'une roue (WHEELS_DESIGN §1), oublié quand le jeu de roues est refait (clé tirée de l'indice de la roue). */
	boolean rim;
}
