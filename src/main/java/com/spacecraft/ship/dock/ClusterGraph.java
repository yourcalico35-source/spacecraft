package com.spacecraft.ship.dock;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Graphe des groupes amarrés (P8_DESIGN §5.3), logique pure (JUnit {@code ClusterGraphTest}) : les vaisseaux sont des
 * nœuds, les liens actifs des arêtes portant la transformation relative de leurs repères locaux. Les composantes connexes
 * sont les groupes.
 *
 * <p>Membre-repère : un membre ancré s'il y en a un, sinon la tête d'une articulation dont la base est dans le monde
 * (P9), sinon un membre relié au monde (groupe statique dans ces trois cas), sinon le plus lourd ; à égalité, le plus petit
 * identifiant. Les transformations {@code T_i} (membre → repère) sont composées le long d'un arbre couvrant obtenu par
 * parcours en largeur depuis le repère (voisins visités par identifiant croissant : résultat déterministe) ; les arêtes en
 * trop (boucles, second connecteur entre les mêmes vaisseaux) sont ignorées.
 *
 * <p>Articulations (P9, lot 1) : une arête peut porter une clé d'articulation ({@link Edge#joint}). L'arbre couvrant est
 * rendu ({@link Component#tree} : parent de chaque membre, transformation rigide de l'arête, clé d'articulation) pour que
 * le groupe recompose {@code T_i} quand une valeur articulaire change. Une articulation qui ferme une boucle, ou qui se
 * trouve sur le chemin de l'arbre entre les extrémités d'une arête en trop, est déclarée en conflit
 * ({@link Component#conflicts}) : elle reste immobile.
 *
 * @param <K> identifiant d'un vaisseau (UUID en jeu)
 */
public final class ClusterGraph<K extends Comparable<K>> {
	/**
	 * Vaisseau du graphe.
	 *
	 * @param worldLinked verrouillé à un connecteur du monde, ou tête d'une articulation dont la base est dans le monde
	 * @param held        retenu : un de ses liens attend un partenaire non chargé (figé, non simulé)
	 * @param worldJoint  tête d'une articulation dont la base est dans le monde (préférée comme repère)
	 */
	public record Node<K>(K id, double mass, boolean anchored, boolean worldLinked, boolean held, boolean worldJoint) {
		public Node(K id, double mass, boolean anchored, boolean worldLinked, boolean held) {
			this(id, mass, anchored, worldLinked, held, false);
		}
	}

	/**
	 * Lien actif entre deux vaisseaux : {@code transform} = repère local de {@code from} → repère local de {@code to} ;
	 * {@code joint} : clé de l'articulation portée par ce lien (null : lien rigide). Les deux côtés d'un même lien peuvent
	 * figurer, avec la même clé.
	 */
	public record Edge<K>(K from, K to, LocalTransform transform, @Nullable Object joint) {
		public Edge(K from, K to, LocalTransform transform) {
			this(from, to, transform, null);
		}
	}

	/**
	 * Arête de l'arbre couvrant qui mène d'un membre à son parent.
	 *
	 * @param toParent repère local du membre → repère local du parent (à la valeur articulaire courante pour une articulation)
	 * @param joint    clé de l'articulation de l'arête, ou null (rigide)
	 */
	public record TreeEdge<K>(K parent, LocalTransform toParent, @Nullable Object joint) {
	}

	/**
	 * Groupe.
	 *
	 * @param members    repère en premier, puis ordre du parcours en largeur
	 * @param transforms {@code T_i} : repère local du membre → repère local du membre-repère (identité pour le repère)
	 * @param isStatic   un membre ancré ou relié au monde : jamais simulé (D5)
	 * @param held       un membre retenu : tout le groupe est figé
	 * @param tree       arête vers le parent de chaque membre (le repère n'en a pas)
	 * @param conflicts  clés des articulations en conflit (boucle) : immobiles
	 */
	public record Component<K>(K frame, List<K> members, Map<K, LocalTransform> transforms, boolean isStatic, boolean held,
			Map<K, TreeEdge<K>> tree, Set<Object> conflicts) {
		public int size() {
			return members.size();
		}
	}

	private record Adjacent<K>(K neighbor, LocalTransform toNeighbor, @Nullable Object joint, int index) {
	}

	private ClusterGraph() {
	}

	/** Composantes connexes (groupes, singletons compris), dans l'ordre de leur plus petit identifiant. */
	public static <K extends Comparable<K>> List<Component<K>> build(Collection<Node<K>> nodes, Collection<Edge<K>> edges) {
		Map<K, Node<K>> byId = new HashMap<>();
		for (Node<K> node : nodes) {
			byId.put(node.id(), node);
		}
		Map<K, List<Adjacent<K>>> adjacency = new HashMap<>();
		List<Edge<K>> valid = new ArrayList<>();
		for (Edge<K> edge : edges) {
			if (!byId.containsKey(edge.from()) || !byId.containsKey(edge.to()) || edge.from().equals(edge.to())) {
				continue;
			}
			int index = valid.size();
			valid.add(edge);
			adjacency.computeIfAbsent(edge.from(), key -> new ArrayList<>()).add(new Adjacent<>(edge.to(), edge.transform(), edge.joint(), index));
			adjacency.computeIfAbsent(edge.to(), key -> new ArrayList<>())
				.add(new Adjacent<>(edge.from(), edge.transform().inverse(), edge.joint(), index));
		}
		for (List<Adjacent<K>> list : adjacency.values()) {
			list.sort(Comparator.comparing(Adjacent::neighbor));
		}
		List<K> order = new ArrayList<>(byId.keySet());
		order.sort(Comparator.naturalOrder());
		Map<K, Boolean> seen = new HashMap<>();
		List<Component<K>> components = new ArrayList<>();
		for (K start : order) {
			if (seen.containsKey(start)) {
				continue;
			}
			List<K> component = new ArrayList<>();
			ArrayDeque<K> queue = new ArrayDeque<>();
			queue.add(start);
			seen.put(start, true);
			while (!queue.isEmpty()) {
				K current = queue.poll();
				component.add(current);
				for (Adjacent<K> adjacent : adjacency.getOrDefault(current, List.of())) {
					if (seen.putIfAbsent(adjacent.neighbor(), true) == null) {
						queue.add(adjacent.neighbor());
					}
				}
			}
			components.add(spanningTree(component, byId, adjacency, valid));
		}
		return components;
	}

	/** Repère du groupe, puis transformations le long de l'arbre couvrant issu du repère, puis conflits des articulations. */
	private static <K extends Comparable<K>> Component<K> spanningTree(List<K> component, Map<K, Node<K>> byId,
			Map<K, List<Adjacent<K>>> adjacency, List<Edge<K>> edges) {
		K frame = chooseFrame(component, byId);
		Map<K, LocalTransform> transforms = new LinkedHashMap<>();
		Map<K, TreeEdge<K>> tree = new HashMap<>();
		Map<K, Integer> depth = new HashMap<>();
		Map<K, Integer> treeEdgeIndex = new HashMap<>();
		transforms.put(frame, LocalTransform.IDENTITY);
		depth.put(frame, 0);
		ArrayDeque<K> queue = new ArrayDeque<>();
		queue.add(frame);
		while (!queue.isEmpty()) {
			K current = queue.poll();
			LocalTransform toFrame = transforms.get(current);
			for (Adjacent<K> adjacent : adjacency.getOrDefault(current, List.of())) {
				if (!transforms.containsKey(adjacent.neighbor())) {
					// T(v→repère) = T(u→repère) ∘ T(v→u), avec T(v→u) = T(u→v)⁻¹.
					LocalTransform toParent = adjacent.toNeighbor().inverse();
					transforms.put(adjacent.neighbor(), toFrame.compose(toParent));
					tree.put(adjacent.neighbor(), new TreeEdge<>(current, toParent, adjacent.joint()));
					depth.put(adjacent.neighbor(), depth.get(current) + 1);
					treeEdgeIndex.put(adjacent.neighbor(), adjacent.index());
					queue.add(adjacent.neighbor());
				}
			}
		}
		boolean isStatic = false;
		boolean held = false;
		for (K id : component) {
			Node<K> node = byId.get(id);
			isStatic |= node.anchored() || node.worldLinked();
			held |= node.held();
		}
		Set<Object> conflicts = conflicts(component, edges, tree, depth, treeEdgeIndex);
		return new Component<>(frame, List.copyOf(transforms.keySet()), transforms, isStatic, held, tree, conflicts);
	}

	/**
	 * Articulations en conflit : pour chaque arête hors de l'arbre (qui n'est pas l'autre côté d'une arête de l'arbre), les
	 * articulations du chemin de l'arbre entre ses extrémités, et la sienne.
	 */
	private static <K extends Comparable<K>> Set<Object> conflicts(List<K> component, List<Edge<K>> edges, Map<K, TreeEdge<K>> tree,
			Map<K, Integer> depth, Map<K, Integer> treeEdgeIndex) {
		Set<Object> conflicts = new HashSet<>();
		Set<K> members = new HashSet<>(component);
		Set<Integer> treeEdges = new HashSet<>(treeEdgeIndex.values());
		for (int index = 0; index < edges.size(); index++) {
			Edge<K> edge = edges.get(index);
			if (treeEdges.contains(index) || !members.contains(edge.from())) {
				continue;
			}
			K a = edge.from();
			K b = edge.to();
			// Autre côté (même articulation) d'une arête de l'arbre entre les mêmes vaisseaux : pas une boucle.
			if (edge.joint() != null && (sameTreeJoint(tree, a, b, edge.joint()) || sameTreeJoint(tree, b, a, edge.joint()))) {
				continue;
			}
			List<Object> pathJoints = new ArrayList<>();
			while (!a.equals(b)) {
				if (depth.get(a) >= depth.get(b)) {
					TreeEdge<K> up = tree.get(a);
					if (up.joint() != null) {
						pathJoints.add(up.joint());
					}
					a = up.parent();
				} else {
					TreeEdge<K> up = tree.get(b);
					if (up.joint() != null) {
						pathJoints.add(up.joint());
					}
					b = up.parent();
				}
			}
			if (edge.joint() != null) {
				conflicts.add(edge.joint());
			}
			conflicts.addAll(pathJoints);
		}
		return conflicts;
	}

	private static <K> boolean sameTreeJoint(Map<K, TreeEdge<K>> tree, K child, K parent, Object joint) {
		TreeEdge<K> edge = tree.get(child);
		return edge != null && edge.parent().equals(parent) && Objects.equals(edge.joint(), joint);
	}

	/** Ancré, sinon tête d'une articulation du monde, sinon relié au monde, sinon le plus lourd ; à égalité, le plus petit identifiant. */
	static <K extends Comparable<K>> K chooseFrame(List<K> component, Map<K, Node<K>> byId) {
		K best = null;
		for (K id : component) {
			if (best == null || better(byId.get(id), byId.get(best))) {
				best = id;
			}
		}
		return best;
	}

	private static <K extends Comparable<K>> boolean better(Node<K> candidate, Node<K> current) {
		int rank = Integer.compare(rank(candidate), rank(current));
		if (rank != 0) {
			return rank > 0;
		}
		int mass = Double.compare(candidate.mass(), current.mass());
		if (mass != 0) {
			return mass > 0;
		}
		return candidate.id().compareTo(current.id()) < 0;
	}

	private static int rank(Node<?> node) {
		return node.anchored() ? 3 : node.worldJoint() ? 2 : node.worldLinked() ? 1 : 0;
	}
}
