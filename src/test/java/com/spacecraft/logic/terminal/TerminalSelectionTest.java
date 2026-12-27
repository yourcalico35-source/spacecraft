package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Sélection du terminal de grille ({@link TerminalSelection}) : clic simple (ce bloc seul), Ctrl+clic (ajoute ou retire),
 * Maj+clic (plage depuis l'ancre, qui remplace ; Ctrl+Maj l'ajoute), Maj sans ancre affichée, oubli des blocs disparus ou
 * filtrés (sans retour), borne de taille, groupe entier.
 */
class TerminalSelectionTest {
	/** Liste affichée : six lignes, identifiants 10 à 15 (jamais 0 : « aucune ancre »). */
	private static final long[] SHOWN = {10L, 11L, 12L, 13L, 14L, 15L};

	/** Identifiants choisis, dans l'ordre de la liste affichée. */
	private static List<Long> picked(TerminalSelection selection) {
		List<Long> picked = new ArrayList<>();
		for (long id : SHOWN) {
			if (selection.contains(id)) {
				picked.add(id);
			}
		}
		assertEquals(picked.size(), selection.size(), "rien de choisi hors de la liste");
		return picked;
	}

	@Test
	void plainClickSelectsOnlyThatRow() {
		TerminalSelection selection = new TerminalSelection(8);
		assertTrue(selection.isEmpty());
		assertEquals(0L, selection.anchor(), "pas d'ancre au départ");
		selection.click(SHOWN, 1, false, false);
		selection.click(SHOWN, 4, false, false);
		assertEquals(List.of(14L), picked(selection), "seule la dernière ligne cliquée");
		assertFalse(selection.isEmpty());
		assertEquals(14L, selection.anchor(), "ancre sur la ligne cliquée");
		// Clic hors de la liste : rien ne change.
		selection.click(SHOWN, SHOWN.length, false, false);
		selection.click(SHOWN, -1, false, false);
		assertEquals(List.of(14L), picked(selection));
		assertEquals(14L, selection.anchor());
	}

	@Test
	void controlClickTogglesRows() {
		TerminalSelection selection = new TerminalSelection(8);
		selection.click(SHOWN, 1, false, false);
		selection.click(SHOWN, 3, true, false);
		selection.click(SHOWN, 5, true, false);
		assertEquals(List.of(11L, 13L, 15L), picked(selection), "Ctrl+clic ajoute");
		assertEquals(15L, selection.anchor(), "la ligne ajoutée devient l'ancre");
		selection.click(SHOWN, 3, true, false);
		assertEquals(List.of(11L, 15L), picked(selection), "Ctrl+clic sur une ligne choisie la retire");
		assertEquals(13L, selection.anchor(), "la ligne retirée devient l'ancre");
		selection.click(SHOWN, 1, true, false);
		selection.click(SHOWN, 5, true, false);
		assertTrue(selection.isEmpty(), "la sélection peut redevenir vide");
		assertEquals(0, selection.size());
	}

	@Test
	void shiftClickSelectsRangeFromAnchor() {
		TerminalSelection selection = new TerminalSelection(8);
		selection.click(SHOWN, 1, false, false);
		selection.click(SHOWN, 3, false, true);
		assertEquals(List.of(11L, 12L, 13L), picked(selection), "plage de l'ancre à la ligne, bornes comprises");
		assertEquals(11L, selection.anchor(), "l'ancre ne bouge pas");
		selection.click(SHOWN, 0, false, true);
		assertEquals(List.of(10L, 11L), picked(selection), "la nouvelle plage remplace la précédente, vers le haut aussi");
		assertEquals(11L, selection.anchor(), "l'ancre ne bouge toujours pas");
		selection.click(SHOWN, 1, false, true);
		assertEquals(List.of(11L), picked(selection), "Maj+clic sur l'ancre : elle seule");
	}

	@Test
	void controlShiftAddsRange() {
		TerminalSelection selection = new TerminalSelection(8);
		selection.click(SHOWN, 0, false, false);
		selection.click(SHOWN, 4, true, false);
		assertEquals(List.of(10L, 14L), picked(selection));
		selection.click(SHOWN, 2, true, true);
		assertEquals(List.of(10L, 12L, 13L, 14L), picked(selection), "Ctrl+Maj : la plage s'ajoute à la sélection");
		assertEquals(14L, selection.anchor(), "l'ancre ne bouge pas");
	}

	@Test
	void shiftWithoutAnchorIsPlainClick() {
		TerminalSelection selection = new TerminalSelection(8);
		selection.click(SHOWN, 2, false, true);
		assertEquals(List.of(12L), picked(selection), "Maj+clic sans ancre : la ligne seule");
		assertEquals(12L, selection.anchor(), "elle devient l'ancre");
		// Ancre purgée : la ligne de l'ancre quitte la liste affichée.
		selection.click(SHOWN, 4, false, false);
		selection.click(SHOWN, 1, true, false);
		assertEquals(11L, selection.anchor());
		long[] reduced = {10L, 12L, 13L, 14L, 15L};
		assertTrue(selection.retain(reduced), "la ligne de l'ancre était choisie : la sélection change");
		assertEquals(0L, selection.anchor(), "ancre oubliée avec sa ligne");
		assertEquals(List.of(14L), picked(selection));
		selection.click(reduced, 0, false, true);
		assertEquals(List.of(10L), picked(selection), "Maj+clic après la purge de l'ancre : la ligne seule, pas une plage");
		assertEquals(10L, selection.anchor());
		// Ctrl+Maj sans ancre : la plage se réduit à la ligne, qui s'ajoute sans rien retirer.
		selection.click(SHOWN, 3, false, false);
		selection.click(SHOWN, 5, true, false);
		assertTrue(selection.retain(new long[] {10L, 11L, 12L, 13L, 14L}), "la ligne de l'ancre disparaît");
		assertEquals(0L, selection.anchor());
		selection.click(SHOWN, 1, true, true);
		assertEquals(List.of(11L, 13L), picked(selection), "Ctrl+Maj sans ancre : la ligne s'ajoute");
		assertEquals(11L, selection.anchor());
	}

	@Test
	void retainForgetsMissingAndFilteredRows() {
		TerminalSelection selection = new TerminalSelection(8);
		assertFalse(selection.retain(SHOWN), "sélection vide : rien à oublier");
		selection.click(SHOWN, 0, false, false);
		selection.click(SHOWN, 2, true, false);
		selection.click(SHOWN, 5, true, false);
		assertEquals(List.of(10L, 12L, 15L), picked(selection));
		assertFalse(selection.retain(SHOWN), "même liste : rien ne change");
		// 12 est filtré, 14 a disparu.
		assertTrue(selection.retain(new long[] {10L, 11L, 13L, 15L}), "un bloc choisi n'est plus affiché");
		assertEquals(List.of(10L, 15L), picked(selection));
		assertEquals(15L, selection.anchor(), "ancre encore affichée : gardée");
		assertFalse(selection.retain(SHOWN), "la liste complète revient : rien ne change");
		assertFalse(selection.contains(12L), "un bloc oublié ne revient pas");
		assertEquals(2, selection.size());
		// L'ancre peut être une ligne retirée par Ctrl+clic : elle est oubliée avec sa ligne, sans que la sélection change.
		selection.click(SHOWN, 3, true, false);
		selection.click(SHOWN, 3, true, false);
		assertEquals(13L, selection.anchor());
		assertFalse(selection.retain(new long[] {10L, 11L, 15L}), "ancre non choisie disparue : la sélection ne change pas");
		assertEquals(0L, selection.anchor(), "ancre oubliée");
		assertTrue(selection.retain(new long[0]), "liste vide : tout est oublié");
		assertTrue(selection.isEmpty());
	}

	@Test
	void selectionIsCapped() {
		TerminalSelection selection = new TerminalSelection(3);
		selection.click(SHOWN, 0, false, false);
		selection.click(SHOWN, 4, false, true);
		assertEquals(3, selection.size(), "plage de cinq lignes, trois gardées");
		assertEquals(List.of(10L, 11L, 12L), picked(selection), "les lignes les plus proches de l'ancre");
		selection.click(SHOWN, 5, true, false);
		assertEquals(List.of(10L, 11L, 12L), picked(selection), "sélection pleine : l'ajout est ignoré");
		assertEquals(10L, selection.anchor(), "l'ancre ne bouge pas pour un ajout ignoré");
		// Retirer reste possible, et libère une place.
		selection.click(SHOWN, 1, true, false);
		selection.click(SHOWN, 5, true, false);
		assertEquals(List.of(10L, 12L, 15L), picked(selection));
		// Une plage vers le haut garde aussi les lignes les plus proches de l'ancre.
		selection.click(SHOWN, 0, false, true);
		assertEquals(List.of(13L, 14L, 15L), picked(selection));
		TerminalSelection tiny = new TerminalSelection(0);
		tiny.click(SHOWN, 2, false, false);
		assertEquals(List.of(12L), picked(tiny), "borne d'au moins un bloc");
	}

	@Test
	void selectReplacesWithAWholeGroup() {
		TerminalSelection selection = new TerminalSelection(3);
		selection.click(SHOWN, 0, false, false);
		selection.select(new long[] {11L, 13L, 14L});
		assertEquals(List.of(11L, 13L, 14L), picked(selection), "le groupe remplace la sélection");
		assertEquals(11L, selection.anchor(), "sa première ligne devient l'ancre");
		selection.click(SHOWN, 2, false, true);
		assertEquals(List.of(11L, 12L), picked(selection), "Maj+clic ensuite : la plage depuis cette ligne");
		selection.select(SHOWN);
		assertEquals(List.of(10L, 11L, 12L), picked(selection), "borne de taille");
		selection.select(new long[0]);
		assertTrue(selection.isEmpty());
		assertEquals(0L, selection.anchor());
	}
}
