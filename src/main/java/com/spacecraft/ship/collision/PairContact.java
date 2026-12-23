package com.spacecraft.ship.collision;

import net.minecraft.core.Direction;

/**
 * Point de contact entre deux corps d'un îlot pendant un sous-pas (P8 lot A, §4.4), objet mutable recyclé. Repère monde
 * sauf mention contraire.
 *
 * <p>La normale {@code n} pousse le corps {@code a} (+n) et repousse le corps {@code b} (−n) : c'est la face sortante du
 * bloc de {@code b} touché par un échantillon de {@code a}. La séparation est la distance signée le long de {@code n}
 * (positive : contact spéculatif ; négative : pénétration). Un corps statique (obstacle, gelé) a une masse et une inertie
 * infinies : ses termes sont nuls.
 */
final class PairContact {
	/** Identité d'un sous-pas et d'un tick à l'autre, propre à la paire (échantillon, partie, sens). */
	long key;
	/** Face du bloc de {@code b} touchée (repère de la partie de {@code b}). */
	Direction face;
	/** Parties touchées de {@code a} (porteuse de l'échantillon) et de {@code b}. */
	int partA, partB;
	double px, py, pz;
	double nx, ny, nz;
	double separation;
	/** Point de contact dans le repère local de la partie de {@code a}, puis de celle de {@code b} (dégâts). */
	double localAX, localAY, localAZ;
	double localBX, localBY, localBZ;

	// --- Préparé par le solveur ---------------------------------------------------------------
	/** Bras de levier depuis chaque centre de masse. */
	double rAx, rAy, rAz, rBx, rBy, rBz;
	double t1x, t1y, t1z, t2x, t2y, t2z;
	/** I⁻¹·(r × u) de chaque corps pour u = n, t1, t2 (nuls pour un corps statique). */
	double anAx, anAy, anAz, at1Ax, at1Ay, at1Az, at2Ax, at2Ay, at2Az;
	double anBx, anBy, anBz, at1Bx, at1By, at1Bz, at2Bx, at2By, at2Bz;
	/** Masses effectives {@code 1 / (1/mA + 1/mB + (rA×u)·IA⁻¹(rA×u) + (rB×u)·IB⁻¹(rB×u))}. */
	double massN, massT1, massT2;
	double bias;
	/** Vitesse d'approche relative au début du sous-pas, avant forces et démarrage à chaud (m/s ; relevé des chocs). */
	double approach;
	double lambdaN, lambdaT1, lambdaT2, lambdaP;
	/** Relevé comme choc à ce sous-pas (fin de sous-pas) : sa suite au sous-pas suivant peut l'être encore. */
	boolean impact;
}
