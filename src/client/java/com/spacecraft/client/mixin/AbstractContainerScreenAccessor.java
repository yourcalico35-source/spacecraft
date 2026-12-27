package com.spacecraft.client.mixin;

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : position et taille du panneau d'un écran de conteneur, protégées chez
 * vanilla. Sert à placer la barre d'onglets « Inventaire | GPS | Groupe » au-dessus du panneau de l'inventaire
 * ({@code InventoryTabBar}), relue à chaque image : le livre de recettes déplace {@code leftPos} sans refaire {@code init}
 * ({@code AbstractRecipeBookScreen}, bouton du livre).
 */
@Mixin(AbstractContainerScreen.class)
public interface AbstractContainerScreenAccessor {
	@Accessor("leftPos")
	int spacecraft$leftPos();

	@Accessor("topPos")
	int spacecraft$topPos();

	@Accessor("imageWidth")
	int spacecraft$imageWidth();

	@Accessor("imageHeight")
	int spacecraft$imageHeight();

	/** Second clic d'un double-clic sur le même emplacement, pas encore relâché : {@code LargeCargoScreen} y envoie son balayage. */
	@Accessor("doubleclick")
	boolean spacecraft$doubleclick();
}
