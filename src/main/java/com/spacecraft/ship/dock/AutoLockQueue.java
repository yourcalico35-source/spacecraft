package com.spacecraft.ship.dock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tour des paires de connecteurs en verrouillage automatique (logique pure, audit de sécurité de la 0.3.0). Essayer une paire examine la
 * coque du vaisseau à recaler : une phase n'en essaie que {@link #PER_SHIPS} par couple de vaisseaux et {@link #PER_PHASE} en tout, et moins
 * si leurs examens sont longs ({@link #cutShort}) ; les autres gardent leur tour pour les phases suivantes.
 * <ul>
 *   <li>Dans un couple, la paire qui attend depuis le plus longtemps passe d'abord : une paire refusée, revenue de son délai, repasse
 *       derrière celles qui n'ont pas encore été essayées. Seul dans le niveau, un couple de {@code n} paires les essaie donc toutes en
 *       {@code n / PER_SHIPS} phases, arrondi au-dessus, et en {@code n} phases au pire.</li>
 *   <li>Entre couples, celui dont une paire a été essayée il y a le plus longtemps passe d'abord : quelques couples aux nombreuses paires
 *       n'en retardent pas un autre, et aucun n'attend sans fin.</li>
 *   <li>Tant que ces bornes ne sont pas atteintes, toutes les paires sont essayées, dans l'ordre reçu.</li>
 * </ul>
 *
 * @param <P> identité d'une paire
 * @param <S> identité d'un couple de vaisseaux
 */
final class AutoLockQueue<P, S> {
	/** Essais par phase entre deux mêmes vaisseaux : au-dessus des paires d'un amarrage ordinaire (1 à 5), donc sans effet sur lui. */
	static final int PER_SHIPS = 8;
	/** Essais par phase dans le niveau : deux couples aux nombreuses paires. */
	static final int PER_PHASE = 16;
	/**
	 * Phases pendant lesquelles un couple essayé garde son rang (20 s), même si ses connecteurs cessent un moment d'être prêts : sinon il
	 * repasserait devant tous les autres à chaque retour.
	 */
	static final int MEMORY = 400;

	/** Paire prête : son identité et celle de ses deux vaisseaux. */
	interface Candidate<P, S> {
		P pair();

		S ships();
	}

	private record Waiting<T>(T candidate, long since) {
	}

	/** Tick depuis lequel chaque paire attend son tour : sa première phase, ou la fin de son délai après un refus. */
	private final Map<P, Long> waitingSince = new HashMap<>();
	/** Phase du dernier essai de chaque couple. */
	private final Map<S, Long> served = new HashMap<>();
	private long phase;
	/** La phase précédente s'est arrêtée avant d'avoir essayé toutes ses paires. */
	private boolean cut;

	/** Paires à essayer dans cette phase, dans cet ordre, parmi celles qui sont prêtes ; {@link #tried} pour chacune. */
	<T extends Candidate<P, S>> List<T> next(List<T> ready, long now) {
		phase++;
		served.values().removeIf(last -> phase - last > MEMORY);
		if (ready.isEmpty() && waitingSince.isEmpty()) {
			return ready;
		}
		Set<P> present = new HashSet<>();
		List<T> due = new ArrayList<>();
		List<Waiting<T>> waiting = new ArrayList<>();
		for (T candidate : ready) {
			present.add(candidate.pair());
			long since = waitingSince.computeIfAbsent(candidate.pair(), pair -> now);
			if (since <= now) {
				due.add(candidate);
				waiting.add(new Waiting<>(candidate, since));
			}
		}
		// Le délai d'une paire refusée court même si elle cesse d'être prête entre-temps.
		waitingSince.entrySet().removeIf(entry -> entry.getValue() <= now && !present.contains(entry.getKey()));
		boolean late = cut;
		cut = false;
		if (due.size() <= PER_SHIPS && !late) {
			return due;
		}
		List<T> chosen = share(waiting);
		// Rang par rang dès qu'une paire attend depuis une autre phase ou qu'une paire doit attendre ; sinon l'ordre reçu.
		return late || chosen.size() < due.size() ? chosen : due;
	}

	/** Partage des essais de la phase entre les couples, puis entre les paires de chacun, les plus anciens d'abord. */
	private <T extends Candidate<P, S>> List<T> share(List<Waiting<T>> waiting) {
		Map<S, List<Waiting<T>>> byShips = new LinkedHashMap<>();
		for (Waiting<T> entry : waiting) {
			byShips.computeIfAbsent(entry.candidate().ships(), ships -> new ArrayList<>()).add(entry);
		}
		List<S> order = new ArrayList<>(byShips.keySet());
		order.sort(Comparator.comparingLong(ships -> served.getOrDefault(ships, 0L)));
		List<T> chosen = new ArrayList<>();
		for (S ships : order) {
			List<Waiting<T>> pairs = byShips.get(ships);
			pairs.sort(Comparator.comparingLong(Waiting::since));
			int given = Math.min(Math.min(PER_SHIPS, pairs.size()), PER_PHASE - chosen.size());
			pairs.subList(0, given).forEach(entry -> chosen.add(entry.candidate()));
		}
		return chosen;
	}

	/** Paire essayée dans cette phase : son couple a eu son tour. */
	void tried(Candidate<P, S> candidate) {
		served.put(candidate.ships(), phase);
	}

	/** La phase s'arrête avant d'avoir essayé toutes ses paires : la suivante reprend par les plus anciennes. */
	void cutShort() {
		cut = true;
	}

	/** Paire refusée : elle reprend un tour dans {@code delay} ticks. */
	void refused(P pair, long now, int delay) {
		waitingSince.put(pair, now + delay);
	}
}
