package com.spacecraft.network;

/**
 * Seau d'octets d'un joueur pour les gros envois (audit de sécurité du 2026-12-05, 5.C1 et 5.M1) : {@link #capacity} octets au
 * plus, {@link #refillPerTick} regagnés par tick. Un envoi part dès que le solde est positif et le rend négatif au besoin : un très
 * gros envoi finit toujours par partir, et le débit moyen reste borné. Logique pure (temps donné par l'appelant, ticks du serveur),
 * testée en JUnit. Thread du serveur.
 */
public final class ByteBucket {
	private final long capacity;
	private final long refillPerTick;
	private long bytes;
	private long refilledAt = Long.MIN_VALUE;

	public ByteBucket(long capacity, long refillPerTick) {
		this.capacity = Math.max(1L, capacity);
		this.refillPerTick = Math.max(0L, refillPerTick);
		this.bytes = this.capacity;
	}

	/** Solde au temps {@code now} (négatif après un envoi plus gros que le solde). */
	public long balance(long now) {
		refill(now);
		return bytes;
	}

	/** Un envoi peut-il partir au temps {@code now} (solde positif) ? */
	public boolean canSend(long now) {
		return balance(now) > 0;
	}

	/** Un envoi de {@code size} octets est parti. */
	public void consume(long size) {
		bytes -= Math.max(0L, size);
	}

	private void refill(long now) {
		if (refilledAt == Long.MIN_VALUE || now < refilledAt) {
			// Premier appel, ou compteur de ticks remis à zéro (serveur relancé) : rien à regagner, jamais un refus définitif.
			refilledAt = now;
			return;
		}
		long elapsed = now - refilledAt;
		if (elapsed > 0) {
			refilledAt = now;
			if (refillPerTick == 0 || bytes >= capacity) {
				return;
			}
			// Manque à combler (le solde peut être négatif après un gros envoi), sans dépassement de capacité.
			long missing = bytes < 0 && capacity > Long.MAX_VALUE + bytes ? Long.MAX_VALUE : capacity - bytes;
			bytes = elapsed >= missing / refillPerTick + 1 ? capacity : bytes + elapsed * refillPerTick;
			bytes = Math.min(capacity, bytes);
		}
	}
}
