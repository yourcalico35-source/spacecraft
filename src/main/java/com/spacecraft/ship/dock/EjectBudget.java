package com.spacecraft.ship.dock;

/**
 * Réserve de débit d'un connecteur en mode Éjecter (seau à jetons) : {@code perSecond} objets par seconde, au plus {@code burst} en
 * réserve, calculée sur l'heure de jeu au moment de la lecture (aucun tick). Pleine au premier appel, jamais négative ; une heure qui
 * recule (changement de dimension, monde rechargé) ne rajoute rien et repart de la nouvelle heure. Logique pure, sans Minecraft.
 */
public final class EjectBudget {
	private static final long NEVER = Long.MIN_VALUE;

	private final double perTick;
	private final double burst;
	private double tokens;
	private long tick = NEVER;

	public EjectBudget(double perSecond, double burst) {
		this.perTick = Math.max(0.0, perSecond) / 20.0;
		this.burst = Math.max(0.0, burst);
	}

	/** Objets disponibles à l'heure {@code gameTime} (partie entière de la réserve, remplie depuis la dernière lecture). */
	public int available(long gameTime) {
		refill(gameTime);
		return (int) Math.floor(tokens);
	}

	/** Retire {@code count} objets de la réserve (au plus ce qu'elle contient ; négatif : ignoré). */
	public void consume(int count, long gameTime) {
		refill(gameTime);
		if (count > 0) {
			tokens = Math.max(0.0, tokens - count);
		}
	}

	private void refill(long gameTime) {
		if (tick == NEVER) {
			tokens = burst;
		} else if (gameTime > tick) {
			// Écart borné : un saut énorme remplit la réserve sans débordement ni perte de précision.
			long delta = gameTime - tick;
			double elapsed = delta < 0L || delta > 1_000_000L ? 1_000_000.0 : (double) delta;
			tokens = Math.min(burst, tokens + elapsed * perTick);
		}
		// Heure égale ou qui recule : rien de plus, on repart de la nouvelle heure.
		tick = gameTime;
	}
}
