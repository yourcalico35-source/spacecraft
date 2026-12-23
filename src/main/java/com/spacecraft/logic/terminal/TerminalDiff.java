package com.spacecraft.logic.terminal;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Différentiel des entrées du terminal (P9_DESIGN §6.8 : envoi « par version »), logique pure testée en JUnit : à partir
 * des entrées déjà envoyées et des entrées courantes, les entrées nouvelles ou changées (à remplacer côté client) et les
 * identifiants disparus. Le client applique le différentiel à sa copie ({@link #apply}) : il retrouve exactement l'état du
 * serveur, dans l'ordre du serveur pour les entrées nouvelles.
 */
public final class TerminalDiff {
	/** Changements d'un envoi. */
	public record Changes(List<TerminalEntry> upserts, LongList removed) {
		public boolean isEmpty() {
			return upserts.isEmpty() && removed.isEmpty();
		}
	}

	private TerminalDiff() {
	}

	/** Changements de {@code previous} (identifiant → entrée envoyée) vers {@code current}. */
	public static Changes compute(Long2ObjectMap<TerminalEntry> previous, Collection<TerminalEntry> current) {
		List<TerminalEntry> upserts = new ArrayList<>();
		Long2ObjectLinkedOpenHashMap<TerminalEntry> now = new Long2ObjectLinkedOpenHashMap<>(current.size());
		for (TerminalEntry entry : current) {
			now.put(entry.blockId(), entry);
			TerminalEntry before = previous.get(entry.blockId());
			if (!entry.equals(before)) {
				upserts.add(entry);
			}
		}
		LongArrayList removed = new LongArrayList();
		for (long id : previous.keySet()) {
			if (!now.containsKey(id)) {
				removed.add(id);
			}
		}
		return new Changes(upserts, removed);
	}

	/** Applique des changements à une copie (client, ou suivi du serveur). */
	public static void apply(Long2ObjectMap<TerminalEntry> copy, List<TerminalEntry> upserts, LongList removed) {
		for (int i = 0; i < removed.size(); i++) {
			copy.remove(removed.getLong(i));
		}
		for (TerminalEntry entry : upserts) {
			copy.put(entry.blockId(), entry);
		}
	}
}
