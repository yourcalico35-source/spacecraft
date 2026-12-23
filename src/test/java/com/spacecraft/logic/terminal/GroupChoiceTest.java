package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Groupes proposés au terminal pour les blocs choisis ({@link GroupChoice}) : nombre de blocs choisis dans chaque groupe (bits
 * du masque des entrées, le bit 31 compris), ordre alphabétique sans casse quel que soit ce nombre, filtre par sous-chaîne
 * sans casse.
 */
class GroupChoiceTest {
	private static List<String> names(List<GroupChoice> choices) {
		return choices.stream().map(GroupChoice::name).toList();
	}

	@Test
	void countsMembersPerGroup() {
		List<String> table = List.of("A", "B", "C");
		assertEquals(List.of(new GroupChoice("A", 2), new GroupChoice("B", 1), new GroupChoice("C", 0)),
			GroupChoice.of(table, new int[] {0b011, 0b001}, ""));
		assertEquals(List.of(new GroupChoice("A", 1), new GroupChoice("B", 1), new GroupChoice("C", 0)), GroupChoice.of(table, new int[] {0b011}, ""),
			"un seul bloc choisi");
		assertTrue(GroupChoice.of(table, new int[0], "").isEmpty(), "aucun bloc choisi : rien à proposer");
		assertTrue(GroupChoice.of(List.of(), new int[] {0b011}, "").isEmpty(), "aucun groupe dans la construction");
		// Table pleine : le bit 31 est le bit de signe du masque.
		List<String> full = new ArrayList<>();
		for (int i = 0; i < TerminalHeader.MAX_GROUPS; i++) {
			full.add(String.format("G%02d", i));
		}
		List<GroupChoice> choices = GroupChoice.of(full, new int[] {1 << 31, -1}, "");
		assertEquals(TerminalHeader.MAX_GROUPS, choices.size());
		assertEquals(new GroupChoice("G00", 1), choices.getFirst());
		assertEquals(new GroupChoice("G30", 1), choices.get(30));
		assertEquals(new GroupChoice("G31", 2), choices.getLast(), "bit 31 compté comme les autres : les deux blocs y sont");
		List<GroupChoice> signOnly = GroupChoice.of(full, new int[] {Integer.MIN_VALUE}, "");
		assertEquals(new GroupChoice("G31", 1), signOnly.getLast(), "masque négatif : seul le dernier groupe");
		assertEquals(1, signOnly.stream().mapToInt(GroupChoice::members).sum());
	}

	@Test
	void ordersAlphabeticallyWhateverTheMembers() {
		// Deux blocs choisis. Tous : Zinc, alpha ; certains : bravo, Mine ; aucun : delta, Charlie.
		List<String> table = List.of("Zinc", "bravo", "alpha", "Mine", "delta", "Charlie");
		int[] masks = {0b001111, 0b000101};
		List<String> alphabetical = List.of("alpha", "bravo", "Charlie", "delta", "Mine", "Zinc");
		assertEquals(alphabetical, names(GroupChoice.of(table, masks, "")), "ordre alphabétique sans casse");
		assertEquals(List.of(2, 1, 0, 0, 1, 2), GroupChoice.of(table, masks, "").stream().map(GroupChoice::members).toList(),
			"le nombre de blocs choisis n'entre pas dans l'ordre");
		// Les mêmes groupes après un clic qui les a tous ajoutés, puis sans aucun bloc dedans : aucune pastille ne bouge.
		assertEquals(alphabetical, names(GroupChoice.of(table, new int[] {0b111111, 0b111111}, "")), "tous dedans : même ordre");
		assertEquals(alphabetical, names(GroupChoice.of(table, new int[] {0, 0}, "")), "aucun dedans : même ordre");
		assertEquals(alphabetical, names(GroupChoice.of(table.reversed(), new int[] {0b001111, 0b000101}, "")),
			"l'ordre de la table n'y entre pas non plus");
		assertEquals(List.of("Mine", "mine", "Zinc"), names(GroupChoice.of(List.of("mine", "Zinc", "Mine"), new int[] {0b001}, "")),
			"égaux à la casse près : l'ordre naturel départage");
	}

	@Test
	void needleFiltersWithoutCase() {
		List<String> table = List.of("Drills", "Foreuses", "Quadrant", "Portes");
		int[] masks = {0b1001, 0b1000};
		assertEquals(List.of(new GroupChoice("Drills", 1), new GroupChoice("Quadrant", 0)), GroupChoice.of(table, masks, "dr"),
			"seuls les noms qui contiennent le texte");
		assertEquals(names(GroupChoice.of(table, masks, "dr")), names(GroupChoice.of(table, masks, " DR ")), "sans casse, espaces rognés");
		assertEquals(List.of(new GroupChoice("Portes", 2)), GroupChoice.of(table, masks, "port"),
			"le compte suit la place du groupe dans la table, pas dans la liste filtrée");
		assertTrue(GroupChoice.of(table, masks, "zz").isEmpty(), "rien ne correspond");
		assertEquals(4, GroupChoice.of(table, masks, "  ").size(), "texte vide : tous les groupes");
	}
}
