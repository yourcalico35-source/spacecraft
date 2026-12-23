package com.spacecraft.remote.camera;

/**
 * Charge de balayage d'une caméra (REMOTE_CONTROL_DESIGN, D9, lot 6) : la longueur de rayon disponible, en mètres, comme la portée
 * de balayage du « raycast » de Space Engineers. Elle monte de {@value #RATE_PER_SECOND} m/s ({@value #PER_TICK} m par tick) tant que
 * la caméra marche (allumée, fonctionnelle et alimentée), jusqu'au plafond ({@code cameras.max_scan_range}, {@link CameraSettings}) ;
 * arrêtée, elle ne monte plus et ne fond pas. Un balayage consomme la longueur réellement balayée ({@link #consume}).
 *
 * <p>Avancée une fois par tick, à la résolution du réseau électrique de la grille ({@link #tick}) : une grille figée (vaisseau hors des
 * chunks simulés, chunk déchargé) ne la recharge pas. Logique pure, sans Minecraft, testée en JUnit ({@code ScanChargeTest}).
 */
public final class ScanCharge {
	/** Recharge (m/s), celle de Space Engineers. */
	public static final double RATE_PER_SECOND = 2000.0;
	/** Recharge par tick (m). */
	public static final double PER_TICK = RATE_PER_SECOND / 20.0;

	private double charge;
	private long lastTick = Long.MIN_VALUE;

	/** Caméra neuve : charge vide. */
	public ScanCharge() {
	}

	/** Charge relue (NBT) ; une valeur non finie ou négative vaut 0. */
	public ScanCharge(double charge) {
		this.charge = sanitize(charge);
	}

	/**
	 * Un pas de recharge au tick {@code gameTime} : {@value #PER_TICK} m si la caméra marche, au plus {@code cap}. Un seul pas par tick
	 * (une grille peut être résolue deux fois dans un tick).
	 */
	public void tick(long gameTime, boolean working, double cap) {
		if (gameTime == lastTick) {
			return;
		}
		lastTick = gameTime;
		double bounded = bounded(cap);
		if (working && charge < bounded) {
			charge = Math.min(bounded, charge + PER_TICK);
		} else if (charge > bounded) {
			charge = bounded;
		}
	}

	/** Charge disponible (m), bornée par le plafond {@code cap}. */
	public double available(double cap) {
		return Math.min(charge, bounded(cap));
	}

	/**
	 * Consomme une demande de {@code requested} m : rend la longueur réellement balayée, au plus la charge disponible (bornée par
	 * {@code cap}), et la retire. Une demande négative ou non définie ne balaie rien.
	 */
	public double consume(double requested, double cap) {
		double available = available(cap);
		if (!(requested > 0.0)) {
			charge = available;
			return 0.0;
		}
		double scanned = Math.min(requested, available);
		charge = available - scanned;
		return scanned;
	}

	/** Charge brute (m), celle que garde le NBT. */
	public double value() {
		return charge;
	}

	/** Ticks pour passer de {@code from} m à pleine charge sous le plafond {@code cap}. */
	public static int ticksToFull(double from, double cap) {
		double missing = bounded(cap) - sanitize(from);
		return missing <= 0.0 ? 0 : (int) Math.ceil(missing / PER_TICK - 1.0e-9);
	}

	private static double bounded(double cap) {
		return cap > 0.0 && Double.isFinite(cap) ? cap : 0.0;
	}

	private static double sanitize(double value) {
		return Double.isFinite(value) && value > 0.0 ? value : 0.0;
	}
}
