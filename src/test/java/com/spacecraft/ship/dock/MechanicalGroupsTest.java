package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Groupes mécaniques (« même construction » des connecteurs, 2026-12-02) : grilles reliées de proche en proche par des
 * articulations, le monde comptant pour un nœud ; une grille jamais reliée est seule dans son groupe ; lien relevé des deux
 * côtés, auto-lien, longue chaîne ; remise à zéro. Construction articulée ({@link MechanicalGroups#construction}, monde
 * exclu) : parcours en largeur, chaque grille une fois, bornée.
 */
class MechanicalGroupsTest {
	private static UUID id(int n) {
		return new UUID(1L, n);
	}

	@Test
	void joinsStepByStep() {
		MechanicalGroups groups = new MechanicalGroups();
		assertTrue(groups.isEmpty());
		// a — b — c (vaisseau, tête, tête portée par la tête), d — e à part.
		groups.join(id(1), id(2));
		groups.join(id(3), id(2));
		groups.join(id(4), id(5));
		assertFalse(groups.isEmpty());
		assertTrue(groups.same(id(1), id(3)), "de proche en proche");
		assertTrue(groups.same(id(3), id(1)), "symétrique");
		assertTrue(groups.same(id(4), id(5)));
		assertFalse(groups.same(id(1), id(4)), "deux groupes distincts");
		assertTrue(groups.same(id(6), id(6)), "une grille et elle-même");
		assertFalse(groups.same(id(6), id(1)), "grille jamais reliée : seule");
		// Deux groupes réunis par une articulation de plus.
		groups.join(id(5), id(2));
		assertTrue(groups.same(id(1), id(4)));
	}

	@Test
	void worldIsANode() {
		MechanicalGroups groups = new MechanicalGroups();
		// Têtes de deux articulations du monde, et une tête portée par la première.
		groups.join(id(1), null);
		groups.join(id(2), null);
		groups.join(id(3), id(1));
		assertTrue(groups.same(id(1), null), "tête d'une base du monde : groupe du monde");
		assertTrue(groups.same(null, id(3)), "de proche en proche jusqu'au monde");
		assertTrue(groups.same(id(1), id(2)), "deux têtes du monde : même groupe (par le monde)");
		assertTrue(groups.same(null, null), "le monde et lui-même");
		assertFalse(groups.same(id(4), null), "vaisseau sans articulation : hors du groupe du monde");
	}

	@Test
	void clearForgetsEverything() {
		MechanicalGroups groups = new MechanicalGroups();
		groups.join(id(1), id(2));
		groups.join(id(2), null);
		groups.clear();
		assertTrue(groups.isEmpty());
		assertFalse(groups.same(id(1), id(2)));
		assertFalse(groups.same(id(1), null));
	}

	@Test
	void linkJoinedFromBothSides() {
		MechanicalGroups groups = new MechanicalGroups();
		// Une articulation entre vaisseaux porte un lien de chaque côté : relevée côté tête, puis côté base.
		groups.join(id(2), id(1));
		groups.join(id(1), id(2));
		groups.join(id(3), null);
		groups.join(null, id(3));
		assertTrue(groups.same(id(1), id(2)));
		assertTrue(groups.same(id(2), id(1)));
		assertTrue(groups.same(id(3), null));
		assertFalse(groups.same(id(1), id(3)), "le doublon ne relie rien d'autre");
		assertFalse(groups.same(id(2), null));
	}

	@Test
	void selfLinkJoinsNothing() {
		MechanicalGroups groups = new MechanicalGroups();
		groups.join(id(1), id(1));
		groups.join(null, null);
		assertTrue(groups.isEmpty(), "auto-lien : rien de relevé");
		assertTrue(groups.same(id(1), id(1)));
		assertFalse(groups.same(id(1), id(2)));
		assertFalse(groups.same(id(1), null));
		// Puis une vraie articulation : l'auto-lien n'a rien laissé qui gêne.
		groups.join(id(1), id(2));
		groups.join(id(2), id(2));
		assertTrue(groups.same(id(1), id(2)));
		assertFalse(groups.same(id(2), id(3)));
	}

	@Test
	void longChain() {
		MechanicalGroups groups = new MechanicalGroups();
		for (int i = 1; i < 200; i++) {
			groups.join(id(i), id(i + 1));
		}
		assertTrue(groups.same(id(1), id(200)));
		assertTrue(groups.same(id(200), id(1)));
		assertFalse(groups.same(id(1), id(201)));
	}

	// --- Construction articulée (touche P, HUD) -------------------------------------------------------------------

	/** Articulations de vaisseau à vaisseau, relevées des deux côtés (comme les liens {@code JOINT}). */
	private static Map<Integer, List<Integer>> joints(int[]... pairs) {
		Map<Integer, List<Integer>> neighbours = new HashMap<>();
		for (int[] pair : pairs) {
			neighbours.computeIfAbsent(pair[0], key -> new ArrayList<>()).add(pair[1]);
			neighbours.computeIfAbsent(pair[1], key -> new ArrayList<>()).add(pair[0]);
		}
		return neighbours;
	}

	@Test
	void constructionFollowsJointsStepByStep() {
		// 1 — 2 — 3 (vaisseau, tête, tête portée par la tête), 2 — 4, et 5 — 6 à part.
		Map<Integer, List<Integer>> neighbours = joints(new int[] {1, 2}, new int[] {2, 3}, new int[] {2, 4}, new int[] {5, 6});
		List<Integer> construction = MechanicalGroups.construction(1, ship -> neighbours.getOrDefault(ship, List.of()), 64);
		assertEquals(List.of(1, 2, 3, 4), construction, "le vaisseau d'abord, puis en largeur, chaque grille une fois");
		assertEquals(List.of(3, 2, 1, 4), MechanicalGroups.construction(3, ship -> neighbours.getOrDefault(ship, List.of()), 64),
			"depuis une tête : toute la construction");
		assertEquals(List.of(7), MechanicalGroups.construction(7, ship -> neighbours.getOrDefault(ship, List.of()), 64),
			"grille sans articulation : seule");
	}

	@Test
	void constructionLoopAndAbsentNeighbour() {
		// Boucle 1 — 2 — 3 — 1 ; une extrémité absente (null : tête non chargée, ou le monde, que l'appelant ne donne pas).
		Map<Integer, List<Integer>> neighbours = joints(new int[] {1, 2}, new int[] {2, 3}, new int[] {3, 1});
		neighbours.get(2).add(null);
		assertEquals(List.of(1, 2, 3), MechanicalGroups.construction(1, ship -> neighbours.getOrDefault(ship, List.of()), 64),
			"boucle parcourue une fois, extrémité absente ignorée");
	}

	@Test
	void constructionIsBounded() {
		Map<Integer, List<Integer>> neighbours = new HashMap<>();
		for (int i = 1; i < 1000; i++) {
			neighbours.computeIfAbsent(i, key -> new ArrayList<>()).add(i + 1);
		}
		List<Integer> construction = MechanicalGroups.construction(1, ship -> neighbours.getOrDefault(ship, List.of()), 16);
		assertEquals(16, construction.size(), "au plus la borne");
		assertEquals(16, construction.getLast());
		assertEquals(List.of(1), MechanicalGroups.construction(1, ship -> neighbours.getOrDefault(ship, List.of()), 1), "borne 1 : lui seul");
	}
}
