package com.spacecraft.ship.interact;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Objet qui agit lui-même quand on vise un vaisseau (convertisseur de grille, plus tard soudeuse et meuleuse) : un clic
 * droit sur un bloc de vaisseau n'est alors pas intercepté, l'objet reçoit son utilisation vanilla
 * ({@code Item#use}) et retrouve le vaisseau visé par son propre lancer de rayon.
 */
public interface ShipTool {
	/** Vrai si l'objet doit recevoir ce clic droit sur un bloc de vaisseau (sinon : utiliser le bloc ou poser). */
	boolean handlesShipClick(ItemStack stack, Player player);
}
