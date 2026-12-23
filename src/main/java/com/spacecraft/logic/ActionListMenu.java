package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Menu où l'on édite des listes d'actions ({@code ActionListEditPayload}, P9_DESIGN §6.7) : écrans des blocs logiques, et
 * terminal de grille ouvert assis (barre d'outils du poste). La cible est une block entity {@link ActionListHolder} ; ses
 * listes ne visent que des blocs de sa construction.
 */
public interface ActionListMenu {
	/** Numéro du menu (celui du conteneur vanilla). */
	int actionListContainerId();

	/** Block entity dont on édite les listes (côté serveur ; null côté client ou si elle n'existe plus). */
	@Nullable SEBlockEntity actionListTarget();

	/** Le menu est-il encore valide pour ce joueur ? */
	boolean stillValid(Player player);

	/** Les listes ont changé : l'écran doit suivre (état renvoyé). */
	void actionListsChanged();
}
