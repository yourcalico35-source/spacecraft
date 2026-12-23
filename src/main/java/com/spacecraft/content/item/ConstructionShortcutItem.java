package com.spacecraft.content.item;

import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;

/**
 * Raccourci de construction (palette G, barre d'action à la Space Engineers) : un outil de construction marqué, avec sa propre
 * sélection ({@code spacecraft:construction_selection}). Tenu en main, il se comporte exactement comme l'outil avec ce bloc choisi
 * (aperçu, pose, rotation, pipette, HUD) : toute la logique vient de {@link ConstructionToolItem}, rien n'est redéfini ici.
 *
 * <p>Ce n'est jamais un vrai objet : il n'existe que dans les emplacements 0 à 8 de la barre d'action de son joueur. Les règles
 * (création, déplacement, suppression hors de la barre, aucune chute, aucune duplication) sont appliquées côté serveur par
 * {@link ConstructionShortcuts}. Objet distinct (et non composant de l'outil) : aucune recette, aucun étiquetage, aucun
 * décompte d'outils (« un vrai outil dans l'inventaire ») ne peut le confondre avec l'outil fabriqué.
 */
public class ConstructionShortcutItem extends ConstructionToolItem {
	/** Clé du nom d'un raccourci avec son bloc : « Raccourci de construction : %s ». */
	public static final String NAMED_KEY = "item.spacecraft.construction_shortcut.named";

	public ConstructionShortcutItem(Properties properties) {
		super(properties);
	}

	/** Nom (infobulle, nom affiché au-dessus de la barre) : « Raccourci de construction : bloc ». */
	@Override
	public Component getName(ItemStack stack) {
		Block block = selectedBlock(stack);
		return block == null ? super.getName(stack) : Component.translatable(NAMED_KEY, block.getName());
	}

	/** Ni sac ni boîte de Shulker : il ne quitte jamais la barre d'action, même rangé dans un objet conteneur. */
	@Override
	public boolean canFitInsideContainerItems() {
		return false;
	}
}
