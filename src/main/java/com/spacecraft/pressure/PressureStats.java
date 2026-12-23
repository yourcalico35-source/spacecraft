package com.spacecraft.pressure;

/**
 * Compteurs d'un gestionnaire de pièces ({@code /spacecraft pressure stats}) : parcours, lectures, cases, temps, pertes.
 * Lu et écrit sur le thread de son niveau.
 */
public final class PressureStats {
	/** Parcours (une graine qui est une paroi ne compte pas : une seule lecture). */
	public long scans;
	/** Lectures de cases. */
	public long probes;
	/** Cases visitées. */
	public long cells;
	/** Temps total des recalculs (nanosecondes). */
	public long nanos;
	/** Recalculs reportés au tick suivant faute de budget. */
	public long deferred;
	/** Recalculs remis à plus tard (chunk inaccessible). */
	public long incomplete;
	/** O2 perdu (litres) : fuites, parois posées, air comprimé. */
	public double lostLitres;
	/** Décompressions (perte d'au moins {@link PressureSettings#blowoutMinLitres} par une brèche). */
	public long decompressions;
	/** Durée du dernier tick de recalcul (nanosecondes). */
	public long lastTickNanos;

	public void add(PressureStats other) {
		scans += other.scans;
		probes += other.probes;
		cells += other.cells;
		nanos += other.nanos;
		deferred += other.deferred;
		incomplete += other.incomplete;
		lostLitres += other.lostLitres;
		decompressions += other.decompressions;
		lastTickNanos = Math.max(lastTickNanos, other.lastTickNanos);
	}
}
