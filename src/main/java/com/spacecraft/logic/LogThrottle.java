package com.spacecraft.logic;

import java.util.Arrays;
import java.util.function.Supplier;
import org.slf4j.Logger;

/**
 * Limiteur d'un message de journal répétable (audit 6.M1 et 6.B5, 2026-12-05) : au plus une ligne par intervalle, avec le
 * nombre d'occurrences tues depuis la précédente. Le temps est donné par l'appelant (ticks du serveur) : logique pure, testée
 * en JUnit. Thread du serveur.
 *
 * <p>Avec une rafale ({@link #LogThrottle(long, int)}, audit 5.M2) : jusqu'à {@code burst} lignes de suite, puis une de plus par
 * intervalle (seau de jetons). Une rafale de 1 est la règle d'origine : une ligne, puis plus rien avant un intervalle entier.
 */
public final class LogThrottle {
	/** Une minute de ticks serveur. */
	public static final long MINUTE = 1_200L;
	/**
	 * Journaux qu'une minuterie ou un client peut déclencher en boucle (amarrage, articulations, scissions ; audit 5.M2) : 20 lignes
	 * de suite, puis une toutes les 5 secondes. Un joueur qui verrouille, détache ou scinde à la main voit tout dans le journal.
	 */
	public static final long FLOOD_INTERVAL = 100L;
	public static final int FLOOD_BURST = 20;

	private final long interval;
	private final int burst;
	private int tokens;
	private long refilledAt = Long.MIN_VALUE;
	private int suppressed;

	public LogThrottle(long interval) {
		this(interval, 1);
	}

	public LogThrottle(long interval, int burst) {
		this.interval = Math.max(1L, interval);
		this.burst = Math.max(1, burst);
		this.tokens = this.burst;
	}

	/** Limiteur des journaux déclenchables en boucle ({@link #FLOOD_INTERVAL}, {@link #FLOOD_BURST}). */
	public static LogThrottle flood() {
		return new LogThrottle(FLOOD_INTERVAL, FLOOD_BURST);
	}

	/**
	 * Une occurrence au temps {@code now} : vrai s'il faut l'écrire (rafale pas épuisée, ou un jeton regagné depuis). Sinon elle est
	 * comptée, et {@link #takeSuppressed} la rendra avec la ligne suivante. Un temps qui recule (autre serveur) remet la rafale.
	 */
	public boolean shouldLog(long now) {
		if (refilledAt == Long.MIN_VALUE || now < refilledAt) {
			tokens = burst;
			refilledAt = now;
		} else {
			long regained = (now - refilledAt) / interval;
			if (regained > 0) {
				tokens = (int) Math.min(burst, tokens + regained);
				// Seau plein : le temps repart d'ici (rafale de 1 : un intervalle entier après la dernière ligne, règle d'origine).
				refilledAt = tokens >= burst ? now : refilledAt + regained * interval;
			}
		}
		if (tokens > 0) {
			tokens--;
			return true;
		}
		suppressed++;
		return false;
	}

	/** Occurrences tues depuis la dernière ligne écrite, remises à zéro. */
	public int takeSuppressed() {
		int count = suppressed;
		suppressed = 0;
		return count;
	}

	/**
	 * Message INFO limité : écrit si {@link #shouldLog} le permet, suivi du nombre d'occurrences tues depuis la ligne précédente ;
	 * sinon en DEBUG seulement (rien n'est perdu pour qui active ce niveau).
	 */
	public void info(Logger logger, long now, String format, Object... args) {
		if (!shouldLog(now)) {
			if (logger.isDebugEnabled()) {
				logger.debug(format, args);
			}
			return;
		}
		int count = takeSuppressed();
		if (count == 0) {
			logger.info(format, args);
			return;
		}
		Object[] withCount = Arrays.copyOf(args, args.length + 1);
		withCount[args.length] = count;
		logger.info(format + " (+{} semblable(s) tu(s) depuis la ligne précédente)", withCount);
	}

	/**
	 * Comme {@link #info(Logger, long, String, Object...)}, mais le message n'est construit que s'il est écrit (INFO, ou DEBUG
	 * activé) : pour les messages coûteux à formater.
	 */
	public void info(Logger logger, long now, Supplier<String> message) {
		if (!shouldLog(now)) {
			if (logger.isDebugEnabled()) {
				logger.debug("{}", message.get());
			}
			return;
		}
		int count = takeSuppressed();
		if (count == 0) {
			logger.info("{}", message.get());
		} else {
			logger.info("{} (+{} semblable(s) tu(s) depuis la ligne précédente)", message.get(), count);
		}
	}
}
