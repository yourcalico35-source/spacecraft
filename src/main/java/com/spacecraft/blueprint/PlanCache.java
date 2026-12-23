package com.spacecraft.blueprint;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Plans connus d'un client (P9_DESIGN §9.4, §12 : « le serveur mémorise les plans envoyés, LRU de 16 »), pur et déterministe :
 * le client garde les plans reçus ({@code BlueprintContentsPayload}) et le serveur tient, par joueur, une copie conforme de
 * cette table (même classe, mêmes opérations dans le même ordre, celui des paquets) pour savoir sans demande ce que le client
 * a déjà.
 *
 * <p>Règle : un plan reçu devient le plus récent ; après chaque changement de projection ({@link #retain}), tant que la table
 * dépasse sa capacité, le plus ancien plan <em>non référencé</em> par une projection courante est oublié. Un plan en cours
 * d'affichage n'est donc jamais oublié (la table peut dépasser sa capacité si plus de plans sont affichés à la fois).
 *
 * <p>Délai de grâce (audit de sécurité du 2026-12-05, 5.M1) : un plan qui n'est plus référencé n'est oublié que s'il ne l'est plus
 * depuis au moins {@code graceTicks} ticks du serveur. Des projecteurs basculés par une minuterie ne font donc plus renvoyer leurs
 * plans à chaque bascule (jusqu'à 1 Mio chacun). Le temps est celui du serveur, donné par l'appelant : le client lit celui qu'apporte
 * chaque {@code ProjectionPayload}, et les deux tables restent identiques. La table peut dépasser sa capacité pendant ce délai ;
 * le seau d'octets de chaque joueur ({@code ProjectionSync}) borne ce qu'elle peut recevoir entre-temps.
 *
 * @param <V> contenu gardé (client : le plan ; serveur : rien d'utile)
 */
public final class PlanCache<V> {
	private final int capacity;
	private final long graceTicks;
	private final LinkedHashMap<UUID, V> entries = new LinkedHashMap<>();
	/** Tick (serveur) depuis lequel chaque plan gardé n'est plus référencé ; absent : référencé au dernier {@link #retain}. */
	private final Map<UUID, Long> unreferencedSince = new HashMap<>();

	/** Sans délai de grâce : le plus ancien plan non référencé part dès que la capacité est dépassée. */
	public PlanCache(int capacity) {
		this(capacity, 0L);
	}

	public PlanCache(int capacity, long graceTicks) {
		this.capacity = Math.max(1, capacity);
		this.graceTicks = Math.max(0L, graceTicks);
	}

	public boolean contains(UUID id) {
		return entries.containsKey(id);
	}

	public @Nullable V get(UUID id) {
		return entries.get(id);
	}

	/** Plan reçu : il devient le plus récent (remplacé s'il était déjà là). */
	public void put(UUID id, V value) {
		entries.remove(id);
		entries.put(id, value);
		unreferencedSince.remove(id);
	}

	/**
	 * Après un changement de projection, au tick {@code now} du serveur : note depuis quand chaque plan n'est plus référencé, puis
	 * oublie les plus anciens plans non référencés depuis au moins le délai de grâce, tant que la table dépasse sa capacité.
	 */
	public void retain(Set<UUID> referenced, long now) {
		for (UUID id : entries.keySet()) {
			if (referenced.contains(id)) {
				unreferencedSince.remove(id);
			} else {
				unreferencedSince.putIfAbsent(id, now);
			}
		}
		Iterator<Map.Entry<UUID, V>> iterator = entries.entrySet().iterator();
		while (entries.size() > capacity && iterator.hasNext()) {
			UUID id = iterator.next().getKey();
			Long since = unreferencedSince.get(id);
			// Temps qui recule (autre serveur) : délai tenu pour écoulé, comme des deux côtés.
			if (since != null && (now - since >= graceTicks || now < since)) {
				iterator.remove();
				unreferencedSince.remove(id);
			}
		}
	}

	public int size() {
		return entries.size();
	}

	public void clear() {
		entries.clear();
		unreferencedSince.clear();
	}

	/** Identifiants, du plus ancien au plus récent (tests). */
	public Set<UUID> ids() {
		return Set.copyOf(entries.keySet());
	}
}
