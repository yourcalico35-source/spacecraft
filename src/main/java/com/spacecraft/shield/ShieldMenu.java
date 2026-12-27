package com.spacecraft.shield;

import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.registry.ModMenus;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import org.jspecify.annotations.Nullable;

/** Menu du générateur de bouclier : réglages, droits et état communs ({@link BlockConfigMenu}), écran à part. */
public final class ShieldMenu extends BlockConfigMenu {
	public ShieldMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, null);
	}

	ShieldMenu(int containerId, Inventory inventory, @Nullable ShieldGeneratorBlockEntity target) {
		super(ModMenus.SHIELD_GENERATOR, containerId, inventory, target);
	}

	static MenuProvider provider(ShieldGeneratorBlockEntity shield) {
		return new SimpleMenuProvider((containerId, inventory, player) -> new ShieldMenu(containerId, inventory, shield), shield.terminalName());
	}

	static void open(ServerPlayer player, GridContext context, ShieldGeneratorBlockEntity shield) {
		if (LogicPermissions.checkConfigure(player, context, shield.gridPos()) && player.openMenu(provider(shield)).isPresent()
			&& player.containerMenu instanceof ShieldMenu menu) {
			BlockConfigService.sendState(player, menu);
		}
	}
}
