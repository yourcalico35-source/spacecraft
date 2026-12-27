package com.spacecraft.logic;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import org.jspecify.annotations.Nullable;

/**
 * File des actions différées d'un niveau (D8, P9_DESIGN §4.3) : ce qui y entre pendant un tick est exécuté au plus tôt au
 * tick suivant, jamais dans le tick même ; une même cible n'entre qu'une fois par lot (les offres d'un même tick) ; la file
 * est bornée. Une action exécutée depuis la file qui en diffère une autre la place dans le lot suivant : aucune récursion,
 * chaque cible au plus une fois par tick (minuterie A → B → A).
 *
 * <p>Exécution par tick ({@link #beginBatch}, puis {@link #next} entrée par entrée) : l'appelant peut s'arrêter avant la fin
 * (budget de travail, garde-fou en temps : audit 6.C1, 2026-12-05) ; les entrées non servies restent en attente, à leur rang,
 * et passent avant les plus récentes au tick suivant. Elles restent <b>comptées</b> jusqu'à leur exécution, dans la place
 * occupée comme dans les quotas (relecture de l'audit : un report ne contourne ni la capacité ni les quotas, la file ne
 * grossit jamais au-delà de sa capacité). Une entrée reportée n'écarte jamais une offre plus récente sur la même cible (pas
 * de perte : elle s'exécute un tick plus tard).
 *
 * <p>Quotas, vérifiés dès l'offre sur toutes les entrées en attente :
 * <ul>
 *   <li>par groupe (revue finale de P9, I3 ; couple construction et propriétaire depuis la relecture de l'audit) : un groupe
 *       qui a déjà sa limite d'entrées en attente est refusé ({@link Offer#QUOTA}) ;</li>
 *   <li>par propriétaire de la source (audit 6.M1) : de même ({@link Offer#OWNER_QUOTA}), pour qu'un joueur, même avec
 *       plusieurs constructions, ne remplisse pas la file des autres ;</li>
 *   <li>part réservée (audit 6.M1) : les {@code reserved} dernières places ne servent qu'aux entrées marquées
 *       {@link Quota#direct} (action qu'un joueur déclenche lui-même) ; les automatismes trouvent la file pleine avant.</li>
 * </ul>
 * Ordre de service : d'arrivée ; avec {@code fair} (multijoueur), un premier tour d'une entrée directe par propriétaire, puis
 * le reste à tour de rôle par propriétaire (une chacun par tour ; pour chacun, ses directes puis ses automatismes, dans l'ordre
 * d'arrivée) : un joueur qui multiplie les actions directes n'en passe pas plus d'une avant celles des autres (contre-revue de
 * l'audit). L'appelant peut aussi laisser au tick suivant l'entrée d'un propriétaire qui a pris sa part ({@link #skip},
 * {@link #othersRemaining}). Logique pure, testée en JUnit.
 *
 * @param <E> entrée de la file
 */
public final class DeferredQueue<E> {
	public enum Offer {
		ACCEPTED,
		/** Même cible déjà offerte dans ce lot : ignorée (pas une erreur). */
		DUPLICATE,
		/** File pleine (ou plus de place hors de la part réservée) : refusée. */
		FULL,
		/** Quota du groupe atteint : refusée. */
		QUOTA,
		/** Quota du propriétaire de la source atteint : refusée. */
		OWNER_QUOTA
	}

	/**
	 * Quotas d'une entrée : son groupe et la limite du groupe, son propriétaire (null : sans propriétaire, clé commune) et la
	 * limite par propriétaire, et si elle peut prendre la part réservée ({@code direct} : déclenchée par un joueur).
	 */
	public record Quota(Object group, int groupLimit, @Nullable Object owner, int ownerLimit, boolean direct) {
		/** Aucune limite de groupe ni de propriétaire ; pas d'accès à la part réservée. */
		public static final Quota NONE = new Quota(NO_GROUP, Integer.MAX_VALUE, null, Integer.MAX_VALUE, false);
	}

	private static final class Item<E> {
		final Object key;
		final Quota quota;
		final E entry;
		boolean done;

		Item(Object key, Quota quota, E entry) {
			this.key = key;
			this.quota = quota;
			this.entry = entry;
		}
	}

	private static final Object NO_GROUP = new Object();
	private static final Object NO_OWNER = new Object();

	private final IntSupplier capacity;
	private final IntSupplier reserved;
	/** Entrées en attente, dans l'ordre d'arrivée (les exécutées sont retirées au lot suivant). */
	private final List<Item<E>> waiting = new ArrayList<>();
	/** Cibles offertes dans le lot en cours (depuis le dernier {@link #beginBatch}). */
	private Set<Object> keys = new HashSet<>();
	private final Object2IntOpenHashMap<Object> groups = new Object2IntOpenHashMap<>();
	private final Object2IntOpenHashMap<Object> owners = new Object2IntOpenHashMap<>();
	/** Entrées en attente (non exécutées). */
	private int size;
	/** Lot en cours d'exécution, dans l'ordre de service, et la prochaine à servir. */
	private List<Item<E>> batch = List.of();
	private int cursor;
	/** Entrées du lot ouvert pas encore servies ni laissées, par propriétaire. */
	private final Object2IntOpenHashMap<Object> batchOwners = new Object2IntOpenHashMap<>();
	/** Entrées refusées faute de place ou de quota, ou écartées par une capacité abaissée, depuis la création (journal, tests). */
	private int refused;

	public DeferredQueue(IntSupplier capacity) {
		this(capacity, () -> 0);
	}

	/** File de {@code capacity} places, dont {@code reserved} réservées aux entrées directes (bornée à la moitié). */
	public DeferredQueue(IntSupplier capacity, IntSupplier reserved) {
		this.capacity = capacity;
		this.reserved = reserved;
	}

	/** Ajoute l'entrée au lot en cours, si sa cible {@code key} n'y est pas déjà et s'il reste de la place. */
	public Offer offer(Object key, E entry) {
		return offer(key, Quota.NONE, entry);
	}

	/**
	 * Comme {@link #offer(Object, Object)}, l'entrée comptant pour le groupe {@code group}, qui n'en a pas plus de
	 * {@code groupLimit} en attente.
	 */
	public Offer offer(Object key, long group, int groupLimit, E entry) {
		return offer(key, new Quota(group, groupLimit, null, Integer.MAX_VALUE, false), entry);
	}

	/** Comme {@link #offer(Object, Object)}, sous les quotas {@code quota}. */
	public Offer offer(Object key, Quota quota, E entry) {
		if (keys.contains(key)) {
			return Offer.DUPLICATE;
		}
		int places = Math.max(0, capacity.getAsInt());
		int limit = quota.direct() ? places : places - reservedPlaces(places);
		if (size >= limit) {
			refused++;
			return Offer.FULL;
		}
		int used = groups.getInt(quota.group());
		if (used >= quota.groupLimit()) {
			refused++;
			return Offer.QUOTA;
		}
		Object owner = ownerKey(quota);
		int ownerUsed = owners.getInt(owner);
		if (ownerUsed >= quota.ownerLimit()) {
			refused++;
			return Offer.OWNER_QUOTA;
		}
		groups.put(quota.group(), used + 1);
		owners.put(owner, ownerUsed + 1);
		keys.add(key);
		waiting.add(new Item<>(key, quota, entry));
		size++;
		return Offer.ACCEPTED;
	}

	private int reservedPlaces(int places) {
		return Math.clamp(reserved.getAsInt(), 0, places / 2);
	}

	private static Object ownerKey(Quota quota) {
		return quota.owner() == null ? NO_OWNER : quota.owner();
	}

	/**
	 * Ouvre le lot du tick : les entrées en attente maintenant, chaque cible une fois (la plus ancienne ; une autre entrée sur
	 * la même cible attend le tick suivant), dans l'ordre de service ({@code fair} : une directe par propriétaire, puis à tour
	 * de rôle par propriétaire ; sinon d'arrivée). Les offres suivantes forment le lot d'après. Une file au-delà de sa capacité (réglage
	 * abaissé) est d'abord ramenée à sa capacité en écartant les entrées les plus récentes, celles qui ne viennent pas d'un
	 * joueur d'abord. Renvoie le nombre d'entrées du lot.
	 */
	public int beginBatch(boolean fair) {
		compact();
		truncate();
		keys = new HashSet<>();
		Set<Object> seen = new HashSet<>();
		List<Item<E>> eligible = new ArrayList<>(waiting.size());
		for (Item<E> item : waiting) {
			if (seen.add(item.key)) {
				eligible.add(item);
			}
		}
		batch = fair ? fairOrder(eligible) : eligible;
		cursor = 0;
		batchOwners.clear();
		for (Item<E> item : batch) {
			batchOwners.addTo(ownerKey(item.quota), 1);
		}
		return batch.size();
	}

	/** Prochaine entrée du lot, retirée de la file et de ses quotas avant d'être rendue ; null quand le lot est servi. */
	public @Nullable E next() {
		if (cursor >= batch.size()) {
			return null;
		}
		Item<E> item = batch.get(cursor++);
		batchOwners.addTo(ownerKey(item.quota), -1);
		item.done = true;
		release(item);
		return item.entry;
	}

	/**
	 * Laisse la prochaine entrée du lot pour le tick suivant, sans l'exécuter : elle reste en attente, à son rang, comptée dans
	 * la file et ses quotas. Faux quand le lot est servi.
	 */
	public boolean skip() {
		if (cursor >= batch.size()) {
			return false;
		}
		batchOwners.addTo(ownerKey(batch.get(cursor++).quota), -1);
		return true;
	}

	/** Clé du propriétaire de la prochaine entrée du lot (opaque : à comparer, ou à passer à {@link #othersRemaining}) ; null quand le lot est servi. */
	public @Nullable Object nextOwner() {
		return cursor >= batch.size() ? null : ownerKey(batch.get(cursor).quota);
	}

	/** Entrées du lot pas encore servies ni laissées dont le propriétaire n'est pas {@code owner} (clé de {@link #nextOwner}). */
	public int othersRemaining(Object owner) {
		return remaining() - batchOwners.getInt(owner);
	}

	/** Oublie ce qui attend sur la cible {@code key}, entre deux lots : rien de ce qui lui a déjà été demandé ne s'exécutera. */
	public void cancel(Object key) {
		for (Item<E> item : waiting) {
			if (!item.done && item.key.equals(key)) {
				item.done = true;
				release(item);
			}
		}
		keys.remove(key);
	}

	/** Entrées du lot ouvert pas encore servies ni laissées : elles restent en attente, à leur rang, pour le tick suivant. */
	public int remaining() {
		return batch.size() - cursor;
	}

	/**
	 * Premier tour : une directe par propriétaire (ordre d'arrivée) ; puis le reste à tour de rôle par propriétaire, ceux qui
	 * ont encore des directes d'abord, chacun servant ses directes puis ses automatismes.
	 */
	private List<Item<E>> fairOrder(List<Item<E>> eligible) {
		List<Item<E>> ordered = new ArrayList<>(eligible.size());
		Map<Object, ArrayDeque<Item<E>>> direct = new LinkedHashMap<>();
		Map<Object, ArrayDeque<Item<E>>> automated = new LinkedHashMap<>();
		for (Item<E> item : eligible) {
			(item.quota.direct() ? direct : automated).computeIfAbsent(ownerKey(item.quota), owner -> new ArrayDeque<>()).add(item);
		}
		Map<Object, ArrayDeque<Item<E>>> byOwner = new LinkedHashMap<>();
		for (Map.Entry<Object, ArrayDeque<Item<E>>> entry : direct.entrySet()) {
			ordered.add(entry.getValue().pollFirst());
			if (!entry.getValue().isEmpty()) {
				byOwner.put(entry.getKey(), entry.getValue());
			}
		}
		for (Map.Entry<Object, ArrayDeque<Item<E>>> entry : automated.entrySet()) {
			byOwner.merge(entry.getKey(), entry.getValue(), (directs, rest) -> {
				directs.addAll(rest);
				return directs;
			});
		}
		while (!byOwner.isEmpty()) {
			Iterator<ArrayDeque<Item<E>>> turn = byOwner.values().iterator();
			while (turn.hasNext()) {
				ArrayDeque<Item<E>> queue = turn.next();
				ordered.add(queue.pollFirst());
				if (queue.isEmpty()) {
					turn.remove();
				}
			}
		}
		return ordered;
	}

	/** Retire les entrées déjà exécutées. */
	private void compact() {
		waiting.removeIf(item -> item.done);
		batch = List.of();
		cursor = 0;
		batchOwners.clear();
	}

	/** Ramène la file à sa capacité : les plus récentes d'abord, celles qui ne viennent pas d'un joueur avant les directes. */
	private void truncate() {
		int places = Math.max(0, capacity.getAsInt());
		for (boolean direct : new boolean[] {false, true}) {
			for (int i = waiting.size() - 1; i >= 0 && size > places; i--) {
				Item<E> item = waiting.get(i);
				if (item.quota.direct() == direct) {
					waiting.remove(i);
					release(item);
					refused++;
				}
			}
		}
	}

	/** L'entrée ne compte plus dans la place occupée ni dans ses quotas (compteurs à zéro retirés). */
	private void release(Item<E> item) {
		size--;
		decrement(groups, item.quota.group());
		decrement(owners, ownerKey(item.quota));
	}

	private static void decrement(Object2IntOpenHashMap<Object> counts, Object key) {
		int count = counts.getInt(key) - 1;
		if (count > 0) {
			counts.put(key, count);
		} else {
			counts.removeInt(key);
		}
	}

	/** Entrées en attente (lot en cours d'offre et reste des lots précédents). */
	public int size() {
		return size;
	}

	/** Entrées en attente du groupe {@code group}. */
	public int groupSize(Object group) {
		return groups.getInt(group);
	}

	/** Entrées en attente du propriétaire {@code owner} (null : sans propriétaire). */
	public int ownerSize(@Nullable Object owner) {
		return owners.getInt(owner == null ? NO_OWNER : owner);
	}

	public int refused() {
		return refused;
	}
}
