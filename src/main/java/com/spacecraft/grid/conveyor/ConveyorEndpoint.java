package com.spacecraft.grid.conveyor;

import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Inventaire accessible par un réseau de convoyeurs (conteneur à emplacements vanilla).
 * Les machines tirent elles-mêmes leurs entrées ; le réseau ne pousse que vers les emplacements
 * qui l'acceptent explicitement (les conteneurs cargo).
 */
public interface ConveyorEndpoint {
	Container conveyorInventory();

	/** Le réseau peut-il retirer le contenu de cet emplacement (stock, sorties de machine) ? */
	boolean canConveyorExtract(int slot);

	/** Le réseau peut-il déposer cet objet dans cet emplacement ? */
	boolean canConveyorInsert(int slot, ItemStack stack);

	/**
	 * Le réseau peut-il y déposer quelque chose ({@link #canConveyorInsert} parfois vrai) ? Tant qu'un tel inventaire est hors service,
	 * rien n'est éjecté ({@link ConveyorNetwork#unavailableStorage}). Faux pour les machines, qui tirent elles-mêmes leurs entrées.
	 */
	default boolean takesDeposits() {
		return true;
	}
}
