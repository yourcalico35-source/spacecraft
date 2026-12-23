package com.spacecraft.blueprint;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.registry.ModMenus;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/**
 * Menu de l'écran du projecteur (P9_DESIGN §9.4) : celui de la configuration générique (réglages par
 * {@code BlockConfigPayload}, état par {@code BlockScreenStatePayload}, renvoyé quand il change), avec son propre type pour
 * que le client ouvre l'écran du projecteur. Sans emplacement : le plan se charge par un clic avec l'objet de plan.
 */
public class ProjectorMenu extends BlockConfigMenu {
	/** Constructeur client. */
	public ProjectorMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, null);
	}

	public ProjectorMenu(int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		super(ModMenus.PROJECTOR, containerId, inventory, target);
	}
}
