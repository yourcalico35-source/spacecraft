package com.spacecraft.ship.dock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Groupes mécaniques (2026-12-02), logique pure (JUnit {@code MechanicalGroupsTest}) : grilles reliées de proche en proche
 * par des articulations (rotor, charnière, piston), le monde comptant pour un seul nœud (tête d'une articulation dont la
 * base est posée dans le monde ; deux telles têtes, même de deux stations voisines, sont dans le même groupe). Deux
 * connecteurs du même groupe ne passent pas à « prêt » ({@link DockingService}) : le but est d'éviter l'accrochage
 * involontaire d'un connecteur à sa propre construction articulée. Les connecteurs et les patins n'unissent rien : un
 * vaisseau amarré par connecteur reste dans un autre groupe (à la différence de la construction des blocs logiques,
 * {@code com.spacecraft.logic.Construct}, qui comprend aussi les grilles amarrées). Une boucle reste donc possible par un
 * tiers (A–piston–tête, A–connecteur–B, puis tête–connecteur–B) : l'articulation passe en conflit et reste immobile. Le
 * chemin inverse (tête détachée, verrouillée sur sa construction, puis rattachée) est refusé par
 * {@code JointHeads#attachAlignedResult} ({@code Result.LOOP}).
 *
 * <p>Union-find sur les UUID des vaisseaux ({@code null} : le monde), avec compression des chemins ; vidé et refait par
 * {@code DockingService#findReadyPairs} à la première paire de connecteurs proche d'un tick (pas du tout sans paire proche).
 * Une grille jamais reliée n'est que dans son propre groupe. Thread du serveur.
 *
 * <p>Construction articulée d'un vaisseau ({@link #construction}, touche P et HUD du pilote) : le même groupe, <b>monde
 * exclu</b>. Le monde ne relie rien : une base posée dans le monde ne fait pas entrer dans le groupe d'un vaisseau toutes
 * les autres têtes du monde.
 */
final class MechanicalGroups {
	/** Nœud du monde : l'UUID nul, jamais celui d'une entité. */
	private static final UUID WORLD = new UUID(0L, 0L);

	/** Parent de chaque nœud relié (les racines n'y figurent pas). */
	private final Map<UUID, UUID> parent = new HashMap<>();

	void clear() {
		parent.clear();
	}

	/** Aucune articulation relevée : chaque grille est seule dans son groupe. */
	boolean isEmpty() {
		return parent.isEmpty();
	}

	/** Relie deux grilles par une articulation ({@code null} : le monde, base posée dans le monde). */
	void join(@Nullable UUID a, @Nullable UUID b) {
		UUID rootA = find(node(a));
		UUID rootB = find(node(b));
		if (!rootA.equals(rootB)) {
			parent.put(rootA, rootB);
		}
	}

	/** Même groupe mécanique ({@code null} : le monde) ; vrai pour une grille et elle-même. */
	boolean same(@Nullable UUID a, @Nullable UUID b) {
		return find(node(a)).equals(find(node(b)));
	}

	/**
	 * Construction articulée de {@code start}, monde exclu (2026-12-02) : {@code start} puis, en largeur, les grilles atteintes
	 * de proche en proche par {@code neighbours} (autres extrémités, vaisseaux seulement, de ses articulations), chacune une
	 * fois, au plus {@code limit} grilles (le reste est ignoré). L'égalité de {@code T} identifie les grilles.
	 */
	static <T> List<T> construction(T start, Function<? super T, ? extends Iterable<? extends T>> neighbours, int limit) {
		Set<T> seen = new HashSet<>();
		List<T> result = new ArrayList<>();
		seen.add(start);
		result.add(start);
		for (int next = 0; next < result.size(); next++) {
			for (T other : neighbours.apply(result.get(next))) {
				if (result.size() >= limit) {
					return result;
				}
				if (other != null && seen.add(other)) {
					result.add(other);
				}
			}
		}
		return result;
	}

	private static UUID node(@Nullable UUID ship) {
		return ship == null ? WORLD : ship;
	}

	private UUID find(UUID node) {
		UUID root = node;
		for (UUID next = parent.get(root); next != null; next = parent.get(root)) {
			root = next;
		}
		UUID current = node;
		while (!current.equals(root)) {
			current = parent.put(current, root);
		}
		return root;
	}
}
