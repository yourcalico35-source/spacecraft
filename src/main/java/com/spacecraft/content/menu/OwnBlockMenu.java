package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.SEBlockEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MenuType;
import org.jspecify.annotations.Nullable;

/**
 * Menu de l'écran propre d'un bloc réglable, ouvert d'un simple clic (batterie, trieur, générateur de gravité, émetteur) : ses données
 * vanilla, plus l'état d'écran et les réglages de {@link BlockConfigMenu}, dont ses boutons « Copier » et « Coller » ont besoin. Il
 * garde la validité des menus de bloc ({@code SEBlockEntity#stillValid} : bloc fonctionnel, jamais depuis une session distante), plus
 * stricte que celle de l'écran générique.
 */
public abstract class OwnBlockMenu extends BlockConfigMenu {
	protected OwnBlockMenu(MenuType<?> type, int containerId, Inventory inventory, @Nullable SEBlockEntity target) {
		super(type, containerId, inventory, target);
	}

	@Override
	public boolean stillValid(Player player) {
		return blockEntity == null || blockEntity.stillValid(player);
	}
}
