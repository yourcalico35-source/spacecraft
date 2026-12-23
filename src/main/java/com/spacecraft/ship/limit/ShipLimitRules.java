package com.spacecraft.ship.limit;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Règles pures de la limite de vaisseaux et de bases par joueur ({@link ShipLimits}) : lecture de la méta, refus, compte sans
 * doublon, propriétaire d'une base commune, limite en usage.
 */
public final class ShipLimitRules {
	private ShipLimitRules() {
	}

	/**
	 * Limite lue dans une méta : entier positif ou nul en chiffres ASCII, espaces autour permis ; 0 : pas de limite. Vide pour
	 * {@code null}, une valeur vide, négative, décimale, non numérique ou trop grande pour un {@code int}.
	 */
	public static OptionalInt parseLimit(@Nullable String raw) {
		if (raw == null) {
			return OptionalInt.empty();
		}
		String value = raw.trim();
		if (value.isEmpty()) {
			return OptionalInt.empty();
		}
		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);
			if (c < '0' || c > '9') {
				return OptionalInt.empty();
			}
		}
		try {
			return OptionalInt.of(Integer.parseInt(value));
		} catch (NumberFormatException e) {
			// Dépassement d'entier.
			return OptionalInt.empty();
		}
	}

	/** Un nouvel assemblage est-il refusé ? Jamais sans limite (0) ni pour un exempté ; sinon quand le compte atteint la limite. */
	public static boolean refuses(int limit, boolean exempt, int total) {
		return !exempt && limit > 0 && total >= limit;
	}

	/**
	 * Compte d'un joueur : {@code world} vaisseaux dans le monde (chargés ou non), {@code bases} bases (grilles statiques dont il
	 * est le propriétaire majoritaire), puis un nombre par fournisseur externe, dans l'ordre des fournisseurs.
	 */
	public record Tally(int world, int bases, List<Integer> external) {
		public Tally {
			bases = Math.max(0, bases);
			external = List.copyOf(external);
		}

		/** Vaisseaux seulement (aucune base). */
		public Tally(int world, List<Integer> external) {
			this(world, 0, external);
		}

		public int total() {
			int total = world + bases;
			for (int count : external) {
				total += count;
			}
			return total;
		}
	}

	/** Comme {@link #tally(Set, List)}, avec {@code bases} bases en plus (identifiants à part : aucun recouvrement possible). */
	public static Tally tally(Set<UUID> world, int bases, List<? extends Collection<UUID>> external) {
		Tally ships = tally(world, external);
		return new Tally(ships.world(), bases, ships.external());
	}

	/**
	 * Propriétaire d'une base commune : le joueur qui y a posé le plus de blocs fonctionnels ({@code placers} : blocs par poseur).
	 * À égalité, {@code previous} la garde s'il fait partie des ex æquo, sinon le plus petit UUID (choix stable). Aucun poseur :
	 * vide. Aider un ami ne lui prend donc rien tant qu'on n'y pose pas plus de blocs fonctionnels que lui.
	 */
	public static Optional<UUID> majorityOwner(Map<UUID, Integer> placers, Optional<UUID> previous) {
		int best = 0;
		for (int count : placers.values()) {
			best = Math.max(best, count);
		}
		if (best <= 0) {
			return Optional.empty();
		}
		if (previous.isPresent() && placers.getOrDefault(previous.get(), 0) == best) {
			return previous;
		}
		UUID chosen = null;
		for (Map.Entry<UUID, Integer> entry : placers.entrySet()) {
			if (entry.getValue() == best && (chosen == null || entry.getKey().compareTo(chosen) < 0)) {
				chosen = entry.getKey();
			}
		}
		return Optional.ofNullable(chosen);
	}

	/**
	 * Une limite est-elle en usage : réglage du serveur au-dessus de 0, ou au moins un joueur noté avec une méta de grade au-dessus
	 * de 0 ? Sans quoi les bases ne sont pas suivies et rien n'est écrit.
	 */
	public static boolean limitsInUse(int defaultLimit, int rankLimitedPlayers) {
		return defaultLimit > 0 || rankLimitedPlayers > 0;
	}

	/**
	 * Compte sans doublon : un UUID déjà dans le monde n'est pas recompté par un fournisseur, un UUID cité par deux fournisseurs
	 * compte pour le premier ; les listes et les UUID {@code null} sont ignorés.
	 */
	public static Tally tally(Set<UUID> world, List<? extends Collection<UUID>> external) {
		Set<UUID> seen = new HashSet<>();
		for (UUID id : world) {
			if (id != null) {
				seen.add(id);
			}
		}
		int inWorld = seen.size();
		List<Integer> counts = new ArrayList<>(external.size());
		for (Collection<UUID> ids : external) {
			int count = 0;
			if (ids != null) {
				for (UUID id : ids) {
					if (id != null && seen.add(id)) {
						count++;
					}
				}
			}
			counts.add(count);
		}
		return new Tally(inWorld, counts);
	}
}
