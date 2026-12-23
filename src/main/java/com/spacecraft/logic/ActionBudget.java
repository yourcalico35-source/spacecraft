package com.spacecraft.logic;

import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Plafonds d'actions par tick (D8) : compteurs par couple (construction, propriétaire de l'auteur), remis à zéro à chaque
 * nouveau tick. Logique pure, testée en JUnit.
 * <ul>
 *   <li><b>actions</b> exécutées ({@link LogicSettings#actionsPerConstructPerTick}) ;</li>
 *   <li><b>visites</b> ({@link LogicSettings#visitsPerConstructPerTick}, audit 6.C1) : chaque cible résolue et chaque membre
 *       d'un groupe parcouru, qu'il soit exécuté, ignoré (type sans l'action) ou refusé (droits) ; une action de groupe
 *       s'arrête dès que ce budget est épuisé, au lieu de parcourir tous ses membres pour les refuser un par un. Les visites
 *       d'un propriétaire sont aussi comptées toutes constructions confondues (une instance par niveau :
 *       {@link LogicSettings#visitsPerOwnerPerTick}, relecture de l'audit, en multijoueur).</li>
 * </ul>
 * Par propriétaire (audit 2.B4) : sur une construction partagée (grille statique, vaisseaux amarrés), les automatismes d'un
 * joueur n'épuisent pas le budget d'un autre. Les auteurs sans propriétaire partagent une même clé.
 */
public final class ActionBudget {
	/** Clé des auteurs sans propriétaire. */
	public static final Object NO_OWNER = new Object() {
		@Override
		public String toString() {
			return "sans propriétaire";
		}
	};

	/** Visites d'un propriétaire, toutes constructions confondues, pour le tick en cours. */
	private static final class OwnerVisits {
		int visits;
	}

	/** Compteurs d'un couple (construction, propriétaire) pour le tick en cours. */
	public static final class Usage {
		private final OwnerVisits owner;
		private int actions;
		private int visits;

		private Usage(OwnerVisits owner) {
			this.owner = owner;
		}

		/** Consomme une action ; faux si {@code limit} est déjà atteint. */
		public boolean tryAction(int limit) {
			if (actions >= limit) {
				return false;
			}
			actions++;
			return true;
		}

		/** Reste-t-il une visite sous {@code limit} pour la construction et sous {@code ownerLimit} pour le propriétaire ? */
		public boolean canVisit(int limit, int ownerLimit) {
			return visits < limit && owner.visits < ownerLimit;
		}

		/** Consomme une visite ; faux si {@code limit} (construction) ou {@code ownerLimit} (propriétaire) est déjà atteint. */
		public boolean tryVisit(int limit, int ownerLimit) {
			if (!canVisit(limit, ownerLimit)) {
				return false;
			}
			visits++;
			owner.visits++;
			return true;
		}

		public int actions() {
			return actions;
		}

		public int visits() {
			return visits;
		}

		/** Visites du propriétaire ce tick, toutes constructions confondues. */
		public int ownerVisits() {
			return owner.visits;
		}
	}

	private record Key(long construct, Object owner) {
	}

	private final Map<Key, Usage> used = new HashMap<>();
	private final Map<Object, OwnerVisits> owners = new HashMap<>();
	private long tick = Long.MIN_VALUE;

	/** Compteurs de la construction {@code construct} et du propriétaire {@code owner} (null : sans propriétaire) au tick {@code now}. */
	public Usage usage(long construct, @Nullable Object owner, long now) {
		if (now != tick) {
			tick = now;
			used.clear();
			owners.clear();
		}
		Object key = owner == null ? NO_OWNER : owner;
		Usage usage = used.get(new Key(construct, key));
		if (usage == null) {
			usage = new Usage(owners.computeIfAbsent(key, k -> new OwnerVisits()));
			used.put(new Key(construct, key), usage);
		}
		return usage;
	}
}
