package com.spacecraft.camera;

import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Suiveur 3D du pivot de la caméra orbitale, à anticipation filtrée ({@code CAMERA_DESIGN.md} décision 2 et bilan). À chaque
 * image, de cible T (pivot voulu) et de durée h :
 * <ol>
 *   <li>vitesse brute {@code r = ΔT/h}. Si elle s'écarte de la vitesse anticipée V de plus de {@value #JUMP_THRESHOLD} bloc par
 *       tick de jeu ({@code |r − V|·}{@value #REFERENCE_STEP} s), c'est une discontinuité (recalage de prédiction, téléportation
 *       courte) : V n'en est pas tirée. Le seuil est rapporté au tick et non à l'image : un recalage de la pose d'un vaisseau est
 *       étalé sur un tick par l'interpolation de rendu, donc sur plusieurs images à haut taux d'images. Une vitesse brute qui
 *       reste la même pendant {@value #ADOPT_TICKS} ticks est un mouvement (entrée en troisième personne à pleine vitesse,
 *       explosion) : V la prend aussitôt ;</li>
 *   <li>sinon, vitesse de fin d'image estimée {@code x = r + (r − r_préc)·h/(h + h_préc)} (exacte à accélération constante :
 *       r est la vitesse du milieu de l'image), puis filtre exponentiel de constante λ exact pour une entrée en rampe (retard
 *       {@code a/λ} indépendant du taux d'images) ;</li>
 *   <li>P += ½·(V_préc + V)·h, puis un pas de ressort critique sur l'écart E = P − T (vers 0) ; P = T + E.</li>
 * </ol>
 * À vitesse constante, l'écart ne bouge pas : retard nul. Une accélération, un saut ou un recalage laissent un écart amorti par
 * le ressort, sans saut de la position. Au-delà de {@code resetDistance}, le pivot est recalé sur la cible (passage de
 * tranche, changement de niveau). Coordonnées en {@code double} (grandes coordonnées des tranches). Sans allocation.
 */
public final class FollowSpring3 {
	/** Écart de vitesse (blocs par tick de jeu) au-delà duquel une image est une discontinuité. */
	public static final double JUMP_THRESHOLD = 0.5;
	/** Durée de référence de l'écart de vitesse : un tick de jeu (s). */
	public static final double REFERENCE_STEP = 0.05;
	/** Durée (ticks) d'une vitesse brute constante qui en fait un mouvement plutôt qu'un saut. */
	public static final double ADOPT_TICKS = 2.0;

	private final Vector3d position = new Vector3d();
	private final Vector3d lastTarget = new Vector3d();
	private final Vector3d feedForward = new Vector3d();
	/** Vitesse brute (ΔT/h) et vitesse de fin d'image estimée de l'image précédente. */
	private final Vector3d lastRaw = new Vector3d();
	private final Vector3d lastEnd = new Vector3d();
	/** Vitesse brute candidate pendant une suite de discontinuités, et sa durée (s). */
	private final Vector3d candidate = new Vector3d();
	private double candidateTime;
	private final CriticalSpring errorX = new CriticalSpring();
	private final CriticalSpring errorY = new CriticalSpring();
	private final CriticalSpring errorZ = new CriticalSpring();
	private double lastStep;
	/** Vitesse brute de l'image précédente utilisable (ni discontinuité, ni départ). */
	private boolean haveRaw;
	private boolean initialized;
	/** Images de discontinuité, mouvements adoptés et recalages (tests, statistiques). */
	public int discontinuities;
	public int adoptions;
	public int resets;

	/** Position du pivot lissé. */
	public Vector3dc position() {
		return position;
	}

	/** Vitesse anticipée (blocs par seconde). */
	public Vector3dc feedForward() {
		return feedForward;
	}

	/** Écart courant pivot − cible. */
	public double errorX() {
		return position.x - lastTarget.x;
	}

	public double errorY() {
		return position.y - lastTarget.y;
	}

	public double errorZ() {
		return position.z - lastTarget.z;
	}

	public boolean initialized() {
		return initialized;
	}

	/** Départ sur la cible, au repos (première image, nouvelle entrée). */
	public void reset(double x, double y, double z) {
		feedForward.zero();
		haveRaw = false;
		candidateTime = 0.0;
		snap(x, y, z);
	}

	/** Pivot recalé sur la cible, vitesse anticipée gardée (passage de tranche, changement de niveau). */
	public void snap(double x, double y, double z) {
		position.set(x, y, z);
		lastTarget.set(x, y, z);
		errorX.reset(0.0);
		errorY.reset(0.0);
		errorZ.reset(0.0);
		initialized = true;
	}

	/**
	 * Une image. {@code omega} : pulsation du ressort de l'écart (infinie : rigide, P = T) ; {@code lambda} : constante du filtre
	 * de la vitesse anticipée (s⁻¹) ; {@code resetDistance} : écart au-delà duquel le pivot est recalé.
	 */
	public Vector3dc step(double tx, double ty, double tz, double omega, double lambda, double dt, double resetDistance) {
		if (!Double.isFinite(tx) || !Double.isFinite(ty) || !Double.isFinite(tz)) {
			return position;
		}
		if (!initialized) {
			reset(tx, ty, tz);
			return position;
		}
		double h = CriticalSpring.clampDt(dt);
		double dx = tx - lastTarget.x;
		double dy = ty - lastTarget.y;
		double dz = tz - lastTarget.z;
		lastTarget.set(tx, ty, tz);
		if (h > 0.0) {
			advance(dx / h, dy / h, dz / h, h, lambda);
		}
		if (CriticalSpring.isRigid(omega)) {
			snap(tx, ty, tz);
			return position;
		}
		errorX.set(position.x - tx, errorX.velocity());
		errorY.set(position.y - ty, errorY.velocity());
		errorZ.set(position.z - tz, errorZ.velocity());
		double ex = errorX.step(0.0, omega, h);
		double ey = errorY.step(0.0, omega, h);
		double ez = errorZ.step(0.0, omega, h);
		if (ex * ex + ey * ey + ez * ez > resetDistance * resetDistance) {
			resets++;
			snap(tx, ty, tz);
			return position;
		}
		position.set(tx + ex, ty + ey, tz + ez);
		return position;
	}

	/** Vitesse anticipée de l'image (ou discontinuité), puis intégration de la position anticipée. */
	private void advance(double rx, double ry, double rz, double h, double lambda) {
		double v0x = feedForward.x;
		double v0y = feedForward.y;
		double v0z = feedForward.z;
		if (distance(rx - v0x, ry - v0y, rz - v0z) * REFERENCE_STEP > JUMP_THRESHOLD) {
			discontinuities++;
			haveRaw = false;
			// Même vitesse brute que les images précédentes de la suite : elle dure, c'est peut-être un mouvement.
			if (candidateTime > 0.0 && distance(rx - candidate.x, ry - candidate.y, rz - candidate.z) * REFERENCE_STEP <= JUMP_THRESHOLD) {
				candidateTime += h;
			} else {
				candidate.set(rx, ry, rz);
				candidateTime = h;
			}
			if (candidateTime < ADOPT_TICKS * REFERENCE_STEP) {
				position.x += v0x * h;
				position.y += v0y * h;
				position.z += v0z * h;
				return;
			}
			// Mouvement adopté : la vitesse anticipée le prend, l'écart accumulé est amorti par le ressort.
			adoptions++;
			feedForward.set(rx, ry, rz);
			lastEnd.set(rx, ry, rz);
			lastRaw.set(rx, ry, rz);
			lastStep = h;
			haveRaw = true;
			candidateTime = 0.0;
		} else {
			candidateTime = 0.0;
			// Vitesse de fin d'image (accélération constante), puis filtre exact pour une rampe entre deux images.
			double ex = rx;
			double ey = ry;
			double ez = rz;
			if (haveRaw) {
				double f = h / (h + lastStep);
				ex += (rx - lastRaw.x) * f;
				ey += (ry - lastRaw.y) * f;
				ez += (rz - lastRaw.z) * f;
			} else {
				lastEnd.set(ex, ey, ez);
			}
			double k = Math.exp(-lambda * h);
			feedForward.x = ramp(v0x, lastEnd.x, ex, h, lambda, k);
			feedForward.y = ramp(v0y, lastEnd.y, ey, h, lambda, k);
			feedForward.z = ramp(v0z, lastEnd.z, ez, h, lambda, k);
			lastEnd.set(ex, ey, ez);
			lastRaw.set(rx, ry, rz);
			lastStep = h;
			haveRaw = true;
		}
		position.x += 0.5 * (v0x + feedForward.x) * h;
		position.y += 0.5 * (v0y + feedForward.y) * h;
		position.z += 0.5 * (v0z + feedForward.z) * h;
	}

	/**
	 * Filtre {@code dV/dt = λ·(x(t) − V)} sur une image où l'entrée va linéairement de {@code x0} à {@code x1} : solution exacte
	 * {@code V = x1 − s/λ + (V0 − x0 + s/λ)·e^(−λh)}, s = (x1 − x0)/h.
	 */
	private static double ramp(double v0, double x0, double x1, double h, double lambda, double k) {
		double lag = (x1 - x0) / h / lambda;
		return x1 - lag + (v0 - x0 + lag) * k;
	}

	private static double distance(double x, double y, double z) {
		return Math.sqrt(x * x + y * y + z * z);
	}
}
