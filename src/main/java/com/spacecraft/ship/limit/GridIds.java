package com.spacecraft.ship.limit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Identifiants des grilles d'un joueur, montrés par {@code /spacecraft ship limit} et tapés dans
 * {@code /spacecraft ship limit delete <id>} (logique pure). Une base garde son numéro au registre ({@link BaseRegistry.Base#id},
 * accepté tel quel par {@code forget_base}) ; un vaisseau prend le début de son UUID, {@value #SHIP_LENGTH} caractères, allongé
 * seulement s'il désignerait aussi une autre grille du même joueur. Les deux sont les mêmes après un redémarrage.
 */
public final class GridIds {
	/** Longueur habituelle de l'identifiant d'un vaisseau : le premier groupe de son UUID. */
	public static final int SHIP_LENGTH = 8;

	private GridIds() {
	}

	/** Une grille d'un joueur : un vaisseau (UUID) ou une base (numéro au registre). */
	public sealed interface Target {
		record Ship(UUID ship) implements Target {
		}

		record Base(long id) implements Target {
		}
	}

	/** Grille désignée par un texte ({@code target} null : aucune) ; {@code ambiguous} : plusieurs vaisseaux commencent ainsi. */
	public record Match(@Nullable Target target, boolean ambiguous) {
		static final Match NONE = new Match(null, false);
	}

	/** Identifiant montré de chaque vaisseau de {@code ships}, dans leur ordre ; {@code bases} : numéros des bases du même joueur. */
	public static Map<UUID, String> ofShips(Collection<UUID> ships, Collection<Long> bases) {
		Set<String> numbers = new HashSet<>();
		for (long base : bases) {
			numbers.add(Long.toString(base));
		}
		List<String> sorted = new ArrayList<>(ships.size());
		for (UUID ship : new HashSet<>(ships)) {
			sorted.add(ship.toString());
		}
		Collections.sort(sorted);
		Map<String, String> shown = new LinkedHashMap<>();
		for (int i = 0; i < sorted.size(); i++) {
			String full = sorted.get(i);
			// Triés : les plus longs débuts communs sont ceux des voisins.
			int length = Math.max(SHIP_LENGTH, 1 + Math.max(i == 0 ? 0 : common(full, sorted.get(i - 1)),
				i + 1 == sorted.size() ? 0 : common(full, sorted.get(i + 1))));
			while (length < full.length() && (full.charAt(length - 1) == '-' || numbers.contains(full.substring(0, length)))) {
				length++;
			}
			shown.put(full, full.substring(0, length));
		}
		Map<UUID, String> ids = new LinkedHashMap<>();
		for (UUID ship : ships) {
			ids.put(ship, shown.get(ship.toString()));
		}
		return ids;
	}

	private static int common(String a, String b) {
		int length = 0;
		while (length < a.length() && length < b.length() && a.charAt(length) == b.charAt(length)) {
			length++;
		}
		return length;
	}

	/**
	 * Grille de {@code text} parmi celles d'un joueur : le numéro exact d'une base, sinon le début ({@value #SHIP_LENGTH} caractères au
	 * moins, UUID entier compris) d'un seul de ses vaisseaux.
	 */
	public static Match find(String text, Collection<UUID> ships, Collection<Long> bases) {
		for (long base : bases) {
			if (Long.toString(base).equals(text)) {
				return new Match(new Target.Base(base), false);
			}
		}
		String prefix = text.toLowerCase(Locale.ROOT);
		if (prefix.length() < SHIP_LENGTH) {
			return Match.NONE;
		}
		UUID found = null;
		for (UUID ship : ships) {
			if (ship.toString().startsWith(prefix)) {
				if (found != null && !found.equals(ship)) {
					return new Match(null, true);
				}
				found = ship;
			}
		}
		return found == null ? Match.NONE : new Match(new Target.Ship(found), false);
	}
}
