package com.spacecraft.client.render.ship;

/**
 * Budgets de maillage des vaisseaux pour une image, partagés par tous les vaisseaux : dix vaisseaux modifiés en même temps
 * ne coûtent pas dix budgets. Remis à zéro à la fin de chaque extraction ({@code LevelRenderEvents.END_EXTRACTION}). Thread
 * de rendu uniquement.
 * <ul>
 *   <li><b>Instantanés</b> (maillage asynchrone, P8 lot F1) : copie des sections à refaire sur le thread de rendu, au plus
 *       {@value #SNAPSHOT_BUDGET_NANOS} ns par image ; la tessellation se fait ailleurs.</li>
 *   <li><b>Reconstruction</b> (repli synchrone) : tessellation sur le thread de rendu, au plus {@value #FRAME_BUDGET_NANOS}
 *       ns par image.</li>
 * </ul>
 * Le premier vaisseau servi dans une image traite toujours au moins une section : tout finit par être à jour.
 */
public final class ShipMeshBudget {
	/** Temps de reconstruction synchrone maximal par image, tous vaisseaux confondus. */
	public static final long FRAME_BUDGET_NANOS = 3_000_000L;
	/** Temps d'instantanés maximal par image (maillage asynchrone), tous vaisseaux confondus. */
	public static final long SNAPSHOT_BUDGET_NANOS = 300_000L;

	private static long spentNanos;
	private static long snapshotNanos;

	private ShipMeshBudget() {
	}

	/** Nouvelle image : budgets complets. */
	public static void startFrame() {
		spentNanos = 0L;
		snapshotNanos = 0L;
	}

	/** Budget de reconstruction synchrone restant dans l'image courante (négatif ou nul : plus rien avant l'image suivante). */
	public static long remaining() {
		return FRAME_BUDGET_NANOS - spentNanos;
	}

	public static void consume(long nanos) {
		spentNanos += nanos;
	}

	/** Budget d'instantanés restant dans l'image courante. */
	public static long snapshotRemaining() {
		return SNAPSHOT_BUDGET_NANOS - snapshotNanos;
	}

	public static void consumeSnapshot(long nanos) {
		snapshotNanos += nanos;
	}
}
