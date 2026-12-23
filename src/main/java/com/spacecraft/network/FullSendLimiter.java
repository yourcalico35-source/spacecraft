package com.spacecraft.network;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Limite des envois complets du contenu des vaisseaux à un joueur (audit de sécurité du 2026-12-05, 5.C1 et 1.B3) : logique pure,
 * testée en JUnit ; le temps est donné par l'appelant (ticks du serveur). Un par joueur. Thread du serveur.
 * <ul>
 *   <li><b>Premier envoi</b> : un vaisseau que le joueur n'a pas reçu depuis {@link #recentTicks} ticks part tout de suite, sans
 *       rien consommer. Un joueur qui s'approche le voit donc aussi vite qu'avant.</li>
 *   <li><b>Renvoi</b> (le joueur a reçu ce vaisseau il y a moins de {@link #recentTicks} ticks : il a cessé de le suivre puis le
 *       suit de nouveau) : il faut un jeton du couple (joueur, vaisseau) et un solde d'octets positif pour le joueur.
 *       <ul>
 *         <li>Le couple a {@link #pairBurst} jetons au plus et en regagne un tous les {@link #pairRefillTicks} ticks : quelques
 *             allers-retours honnêtes à la limite du suivi passent tout de suite, un client qui oscille à chaque paquet n'obtient
 *             plus qu'un renvoi par intervalle.</li>
 *         <li>Le seau d'octets du joueur ({@link ByteBucket}) borne le débit de tous ses renvois. Un renvoi part dès que le solde
 *             est positif et le rend négatif au besoin : un très grand vaisseau finit toujours par partir. Un envoi n'y prend pas
 *             plus de {@link #maxSendCharge} octets : un seul très gros vaisseau ne bloque pas tous les autres pendant des
 *             secondes.</li>
 *       </ul></li>
 *   <li><b>Priorité</b> ({@link Decision#PRIORITY}, demandée par l'appelant : vaisseau où le joueur est à bord) : elle ne
 *       contourne que le seau d'octets, et seulement jusqu'à une dette de {@link #priorityDebt} octets (capacité du seau plus une
 *       part d'envoi) ; le jeton du couple reste exigé. Un client qui fait osciller le suivi d'un vaisseau de son groupe n'obtient
 *       donc pas plus de renvois qu'un autre (contre-revue du lot D, BL1), et le débit de tous ses renvois prioritaires reste borné par
 *       la recharge du seau. Des renvois de vaisseaux tiers ne mènent pas le solde sous {@code -maxSendCharge} : le vaisseau où
 *       il est à bord passe toujours devant eux.</li>
 *   <li><b>Refus</b> : l'appelant diffère l'envoi et le redemande plus tard tant que le joueur suit le vaisseau.</li>
 * </ul>
 */
public final class FullSendLimiter {
	/** Décision pour un envoi complet. */
	public enum Decision {
		/** Premier envoi (rien de récent) : tout de suite, sans rien consommer. */
		FIRST,
		/** Renvoi permis : un jeton du couple et la taille en octets sont consommés. */
		RESEND,
		/** Renvoi refusé pour l'instant : à redemander plus tard. */
		DEFER,
		/** Renvoi prioritaire (joueur à bord) : jeton du couple consommé, seau vide permis jusqu'à {@link #priorityDebt}. */
		PRIORITY
	}

	/** État d'un couple (joueur, vaisseau). */
	private static final class Pair {
		long lastSend;
		long tokens;
		long lastRefill;
	}

	private final long recentTicks;
	private final int pairBurst;
	private final long pairRefillTicks;
	private final long maxSendCharge;
	/** Dette du seau (octets) jusqu'à laquelle un renvoi prioritaire part encore : capacité du seau plus une part d'envoi. */
	private final long priorityDebt;
	private final ByteBucket bytes;
	private final Map<UUID, Pair> pairs = new HashMap<>();

	/** Sans plafond de la part d'un envoi dans le seau. */
	public FullSendLimiter(long recentTicks, int pairBurst, long pairRefillTicks, long byteCapacity, long byteRefillPerTick) {
		this(recentTicks, pairBurst, pairRefillTicks, byteCapacity, byteRefillPerTick, Long.MAX_VALUE);
	}

	/** {@code maxSendCharge} : octets pris dans le seau par un envoi, au plus. */
	public FullSendLimiter(long recentTicks, int pairBurst, long pairRefillTicks, long byteCapacity, long byteRefillPerTick, long maxSendCharge) {
		this.recentTicks = Math.max(1L, recentTicks);
		this.pairBurst = Math.max(1, pairBurst);
		this.pairRefillTicks = Math.max(1L, pairRefillTicks);
		this.maxSendCharge = Math.max(1L, maxSendCharge);
		long debt = Math.max(0L, byteCapacity) + this.maxSendCharge;
		this.priorityDebt = debt < 0L ? Long.MAX_VALUE : debt;
		this.bytes = new ByteBucket(byteCapacity, byteRefillPerTick);
	}

	/** Décision pour envoyer maintenant le contenu complet du vaisseau {@code ship}, sans priorité ; ne consomme rien ({@link #sent}). */
	public Decision decide(UUID ship, long now) {
		return decide(ship, now, () -> false);
	}

	/**
	 * Décision pour envoyer maintenant le contenu complet du vaisseau {@code ship} ; ne consomme rien ({@link #sent}). {@code priority}
	 * (joueur à bord) n'est demandé que si un jeton reste et que le seau est vide : il ne sert qu'à passer le seau, jamais le jeton.
	 */
	public Decision decide(UUID ship, long now, BooleanSupplier priority) {
		Pair pair = pairs.get(ship);
		if (pair == null || now - pair.lastSend >= recentTicks || now < pair.lastSend) {
			return Decision.FIRST;
		}
		refillPair(pair, now);
		if (pair.tokens <= 0) {
			return Decision.DEFER;
		}
		if (bytes.canSend(now)) {
			return Decision.RESEND;
		}
		return bytes.balance(now) > -priorityDebt && priority.getAsBoolean() ? Decision.PRIORITY : Decision.DEFER;
	}

	/** L'envoi est parti ({@code decision} : celle rendue par {@link #decide}, sauf DEFER ; {@code size} : octets). */
	public void sent(UUID ship, long now, int size, Decision decision) {
		Pair pair = pairs.get(ship);
		if (decision == Decision.FIRST || pair == null) {
			pair = new Pair();
			pair.tokens = pairBurst;
			pair.lastRefill = now;
			pairs.put(ship, pair);
		} else if (decision == Decision.RESEND || decision == Decision.PRIORITY) {
			refillPair(pair, now);
			pair.tokens = Math.max(0L, pair.tokens - 1);
			bytes.consume(Math.min(Math.max(0, size), maxSendCharge));
		}
		pair.lastSend = now;
	}

	/** Oublie les couples sans envoi depuis {@link #recentTicks} ticks (sauf {@code keep}, encore en attente). */
	public void prune(long now, Predicate<UUID> keep) {
		for (Iterator<Map.Entry<UUID, Pair>> it = pairs.entrySet().iterator(); it.hasNext(); ) {
			Map.Entry<UUID, Pair> entry = it.next();
			long age = now - entry.getValue().lastSend;
			if ((age >= recentTicks || age < 0) && !keep.test(entry.getKey())) {
				it.remove();
			}
		}
	}

	/** Solde du seau d'octets (tests). */
	public long bytes(long now) {
		return bytes.balance(now);
	}

	/** Couples suivis (tests). */
	public int pairCount() {
		return pairs.size();
	}

	private void refillPair(Pair pair, long now) {
		if (now < pair.lastRefill) {
			pair.lastRefill = now;
			return;
		}
		long regained = (now - pair.lastRefill) / pairRefillTicks;
		if (regained > 0) {
			pair.tokens = Math.min(pairBurst, pair.tokens + regained);
			pair.lastRefill = pair.tokens >= pairBurst ? now : pair.lastRefill + regained * pairRefillTicks;
		}
	}
}
