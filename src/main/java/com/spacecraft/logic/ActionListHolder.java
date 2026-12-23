package com.spacecraft.logic;

import org.jspecify.annotations.Nullable;

/**
 * Block entity qui porte des listes d'actions éditables (P9_DESIGN §6.7) : minuterie (1), capteur (2 : détection, perte),
 * contrôleur d'événements (2 : condition remplie, levée), panneau de boutons (4, une par bouton), poste de pilotage (1 :
 * barre d'outils). Éditées par {@code ActionListEditPayload}, validé par {@code ActionListService}.
 */
public interface ActionListHolder {
	/** Nombre de listes. */
	int actionListCount();

	/** Liste {@code index} (dans [0, {@link #actionListCount()}[). */
	ActionList actionList(int index);

	/** Remplace la liste {@code index} ; la block entity est marquée modifiée. */
	void setActionList(int index, ActionList list);

	/** Clé de libellé de la liste {@code index} dans l'éditeur, ou null (titre par défaut). */
	default @Nullable String actionListLabel(int index) {
		return null;
	}

	/** La liste accepte-t-elle l'action {@code equip} (barre d'outils d'un poste seulement) ? */
	default boolean allowsEquip() {
		return false;
	}
}
