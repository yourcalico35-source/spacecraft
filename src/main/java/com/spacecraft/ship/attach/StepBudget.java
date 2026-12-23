package com.spacecraft.ship.attach;

/**
 * Seau de pas d'un joueur attaché (audit de sécurité du 2026-12-05, 1.H2), pur : la distance locale acceptée est prise dans un
 * seau qui se remplit de {@code perTick} blocs par tick serveur écoulé, jusqu'à {@code capacity}. Un client qui envoie beaucoup
 * de paquets par tick ne va donc pas plus loin qu'un client qui en envoie un : sur une durée de {@code T} ticks, la distance
 * acceptée reste sous {@code capacity + perTick·T}.
 *
 * <p>Écoulé = le plus grand des deux : ticks du serveur, ou temps réel compté en ticks de 50 ms. Un serveur en retard (moins
 * de 20 ticks par seconde) reçoit encore un paquet par tick du client, qui suit le temps réel : le seau se remplit au même
 * rythme que le client avance, et un joueur honnête n'est pas freiné par la charge du serveur. Ni l'une ni l'autre horloge ne
 * dépend du client.
 */
public final class StepBudget {
	/** Durée d'un tick en temps réel (nanosecondes). */
	static final long TICK_NANOS = 50_000_000L;

	private double available;
	private long lastTick;
	private long lastNanos;
	private boolean started;

	/**
	 * Prend {@code distance} blocs dans le seau, rempli d'abord jusqu'à l'horloge donnée ; faux (rien n'est pris) s'il n'y en a
	 * pas assez.
	 *
	 * @param serverTick ticks du serveur ({@code MinecraftServer#getTickCount})
	 * @param nanos      temps réel ({@code Util#getNanos})
	 */
	public boolean tryTake(double distance, long serverTick, long nanos, double perTick, double capacity) {
		refill(serverTick, nanos, perTick, capacity);
		if (distance > available) {
			return false;
		}
		available -= distance;
		return true;
	}

	/** Distance disponible après remplissage jusqu'à l'horloge donnée (tests, débogage). */
	public double available(long serverTick, long nanos, double perTick, double capacity) {
		refill(serverTick, nanos, perTick, capacity);
		return available;
	}

	private void refill(long serverTick, long nanos, double perTick, double capacity) {
		if (!started) {
			// Premier pas de la session : seau plein.
			started = true;
			available = capacity;
		} else {
			double elapsed = Math.max(0.0, Math.max(serverTick - lastTick, (double) (nanos - lastNanos) / TICK_NANOS));
			available = Math.min(capacity, available + perTick * elapsed);
		}
		lastTick = serverTick;
		lastNanos = nanos;
	}
}
