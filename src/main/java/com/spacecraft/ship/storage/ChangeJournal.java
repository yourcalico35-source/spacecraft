package com.spacecraft.ship.storage;

import java.util.function.LongConsumer;
import org.jspecify.annotations.Nullable;

/** Dernières positions modifiées d'un stockage, en anneau, et nombre total de modifications (sa version). */
final class ChangeJournal {
	static final int SIZE = 1024;

	private long count;
	/** Positions ({@code BlockPos#asLong}) des {@link #SIZE} dernières modifications ; créé à la première. */
	private long @Nullable [] positions;

	void record(long position) {
		if (positions == null) {
			positions = new long[SIZE];
		}
		positions[(int) (count % SIZE)] = position;
		count++;
	}

	/** Contenu changé en bloc : aucun lecteur ne peut rejouer, tous refont tout. */
	void invalidate() {
		count += SIZE + 1;
	}

	long count() {
		return count;
	}

	/**
	 * Rejoue les positions modifiées depuis la version {@code since}, dans l'ordre, éventuellement plusieurs fois la même. Faux, sans rien
	 * rejouer, si le journal ne remonte pas si loin.
	 */
	boolean replaySince(long since, LongConsumer consumer) {
		if (since == count) {
			return true;
		}
		if (since < 0 || since > count || count - since > SIZE || positions == null) {
			return false;
		}
		for (long n = since; n < count; n++) {
			consumer.accept(positions[(int) (n % SIZE)]);
		}
		return true;
	}
}
