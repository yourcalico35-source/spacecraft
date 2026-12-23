package com.spacecraft.content.item;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Foreuse à main (P4_DESIGN §6.5) : tant que le clic droit est tenu, creuse une sphère de terrain autour du point visé
 * ({@link HandDrill}) ; le butin va dans l'inventaire. Monde uniquement : un bloc de vaisseau visé ne fait rien.
 */
public class HandDrillItem extends HandToolItem {
	public HandDrillItem(Properties properties) {
		super(properties);
	}

	@Override
	public void serverTick(ServerPlayer player, ItemStack stack, int elapsedTicks) {
		ToolTargets.Resolved target = ToolTargets.resolve(player);
		if (target == null || target.ship() != null) {
			return;
		}
		HandDrill.tick(player, target.worldHit());
	}

	@Override
	public boolean worldOnly() {
		return true;
	}
}
