package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Graphe des groupes amarrés (P8_DESIGN §5.3, étape B2) : composantes connexes, choix du membre-repère (ancré, relié au
 * monde, puis le plus lourd, puis le plus petit identifiant), transformations composées le long d'un arbre couvrant,
 * boucles ignorées, groupes statiques et retenus.
 */
class ClusterGraphTest {
	private static final double EPS = 1.0e-12;

	private static ClusterGraph.Node<String> node(String id, double mass) {
		return new ClusterGraph.Node<>(id, mass, false, false, false);
	}

	private static LocalTransform shift(double x, double y, double z) {
		return new LocalTransform(new Quaterniond(), new Vector3d(x, y, z));
	}

	@Test
	void componentsAndHeaviestFrame() {
		List<ClusterGraph.Component<String>> components = ClusterGraph.build(
			List.of(node("a", 10), node("b", 50), node("c", 20), node("d", 5), node("e", 1)),
			List.of(new ClusterGraph.Edge<>("a", "b", shift(1, 0, 0)), new ClusterGraph.Edge<>("b", "c", shift(0, 2, 0)),
				new ClusterGraph.Edge<>("d", "e", shift(0, 0, 3))));
		assertEquals(2, components.size());
		ClusterGraph.Component<String> first = components.get(0);
		assertEquals("b", first.frame(), "le plus lourd");
		assertEquals(List.of("b", "a", "c"), first.members());
		assertFalse(first.isStatic());
		assertEquals("d", components.get(1).frame());
	}

	@Test
	void transformsComposeAlongTheSpanningTree() {
		// a → b : décalage (1,0,0) ; b → c : quart de tour autour de Y puis (0,2,0). Repère : c (le plus lourd).
		LocalTransform ab = shift(1, 0, 0);
		LocalTransform bc = new LocalTransform(new Quaterniond().rotationY(Math.PI / 2), new Vector3d(0, 2, 0));
		List<ClusterGraph.Component<String>> components = ClusterGraph.build(List.of(node("a", 1), node("b", 2), node("c", 3)),
			List.of(new ClusterGraph.Edge<>("a", "b", ab), new ClusterGraph.Edge<>("b", "c", bc)));
		ClusterGraph.Component<String> group = components.getFirst();
		assertEquals("c", group.frame());
		Vector3d p = new Vector3d(0.5, 1.5, -2.0);
		Vector3d expected = bc.apply(ab.apply(p, new Vector3d()), new Vector3d());
		Vector3d actual = group.transforms().get("a").apply(p, new Vector3d());
		assertEquals(0.0, actual.distance(expected), EPS, "T_a = T(b→c) ∘ T(a→b)");
		assertEquals(0.0, group.transforms().get("c").apply(p, new Vector3d()).distance(p), EPS, "repère : identité");
	}

	@Test
	void loopEdgesAreIgnored() {
		// Boucle a-b-c-a : la troisième arête (incohérente) ne change rien aux transformations.
		List<ClusterGraph.Component<String>> components = ClusterGraph.build(List.of(node("a", 3), node("b", 2), node("c", 1)),
			List.of(new ClusterGraph.Edge<>("a", "b", shift(1, 0, 0)), new ClusterGraph.Edge<>("a", "c", shift(0, 1, 0)),
				new ClusterGraph.Edge<>("b", "c", shift(50, 50, 50))));
		ClusterGraph.Component<String> group = components.getFirst();
		assertEquals(3, group.size());
		Vector3d origin = new Vector3d();
		assertEquals(0.0, group.transforms().get("b").apply(origin, new Vector3d()).distance(-1, 0, 0), EPS);
		assertEquals(0.0, group.transforms().get("c").apply(origin, new Vector3d()).distance(0, -1, 0), EPS);
	}

	@Test
	void anchoredThenWorldLinkedFrameAndStatic() {
		List<ClusterGraph.Component<String>> anchored = ClusterGraph.build(
			List.of(node("heavy", 1000), new ClusterGraph.Node<>("station", 1, true, false, false), new ClusterGraph.Node<>("dock", 2, false, true, false)),
			List.of(new ClusterGraph.Edge<>("heavy", "station", shift(1, 0, 0)), new ClusterGraph.Edge<>("station", "dock", shift(1, 0, 0))));
		assertEquals("station", anchored.getFirst().frame(), "ancré d'abord");
		assertTrue(anchored.getFirst().isStatic());

		List<ClusterGraph.Component<String>> world = ClusterGraph.build(
			List.of(node("heavy", 1000), new ClusterGraph.Node<>("dock", 2, false, true, false)),
			List.of(new ClusterGraph.Edge<>("heavy", "dock", shift(1, 0, 0))));
		assertEquals("dock", world.getFirst().frame(), "relié au monde ensuite");
		assertTrue(world.getFirst().isStatic());
	}

	@Test
	void heldMemberHoldsTheGroupAndTiesUseSmallestId() {
		List<ClusterGraph.Component<String>> components = ClusterGraph.build(
			List.of(node("y", 5), new ClusterGraph.Node<>("x", 5, false, false, true)),
			List.of(new ClusterGraph.Edge<>("y", "x", shift(0, 1, 0))));
		ClusterGraph.Component<String> group = components.getFirst();
		assertEquals("x", group.frame(), "à masse égale : plus petit identifiant");
		assertTrue(group.held());
		assertFalse(group.isStatic());
		// Un vaisseau sans lien actif forme une composante seule (le service n'en fait un groupe que s'il est relié au monde
		// ou retenu).
		assertEquals(1, ClusterGraph.build(List.of(node("solo", 1)), List.of()).getFirst().size());
	}
}
