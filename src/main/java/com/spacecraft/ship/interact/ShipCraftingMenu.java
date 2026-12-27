package com.spacecraft.ship.interact;

import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

/**
 * Établi de vanilla ouvert à bord d'un vaisseau (serveur ; le client a l'écran de vanilla). Ouvert à tous, comme une porte : il ne
 * garde rien. Vanilla relirait le bloc du monde et y mesurerait la distance ; ici, l'écran vaut tant que l'établi est à sa place à bord
 * et que le joueur en est proche, où que soit le vaisseau.
 *
 * <p>Les ingrédients posés reviennent au joueur à la fermeture, par vanilla. Trois fermetures ne les rendraient pas tous : au départ du
 * joueur, ils tomberaient au sol, derrière un vaisseau en vol ; à sa mort, l'écran se fermant au tick suivant, ils rejoindraient son
 * inventaire déjà vidé et seraient perdus ; au changement de niveau, ceux que l'inventaire ne peut pas prendre tomberaient dans l'ancien
 * niveau. {@code CarriedStacks} les reprend avant ({@link #takeIngredients}).
 */
public final class ShipCraftingMenu extends CraftingMenu {
	private static final Component TITLE = Component.translatable("container.crafting");

	private final ShipEntity ship;
	private final BlockPos table;

	private ShipCraftingMenu(int containerId, Inventory inventory, ShipEntity ship, BlockPos table) {
		super(containerId, inventory, ContainerLevelAccess.create(ship.level(), ShipProtection.worldPos(ship, table)));
		this.ship = ship;
		this.table = table.immutable();
	}

	static void open(ServerPlayer player, ShipEntity ship, BlockPos table) {
		player.openMenu(new SimpleMenuProvider((containerId, inventory, owner) -> new ShipCraftingMenu(containerId, inventory, ship, table), TITLE));
		player.awardStat(Stats.INTERACT_WITH_CRAFTING_TABLE);
	}

	@Override
	public boolean stillValid(Player player) {
		GridContext context = ship.gridContext();
		return player.isAlive() && context != null && context.canInteract(player, table) && ship.getBlockState(table).is(Blocks.CRAFTING_TABLE);
	}

	/** Ouvert sur un établi de {@code ship} situé à l'une de ces positions locales ? */
	public boolean isOpenOn(ShipEntity ship, LongSet positions) {
		return this.ship == ship && positions.contains(table.asLong());
	}

	/** Retire et renvoie les ingrédients posés, case par case (piles vides comprises) ; le résultat affiché disparaît avec eux. */
	public List<ItemStack> takeIngredients() {
		List<ItemStack> ingredients = new ArrayList<>(craftSlots.getContainerSize());
		for (int slot = 0; slot < craftSlots.getContainerSize(); slot++) {
			ingredients.add(craftSlots.removeItemNoUpdate(slot));
		}
		resultSlots.clearContent();
		return ingredients;
	}

	/** Repose des ingrédients repris par {@link #takeIngredients}, chacun dans sa case. */
	public void putIngredients(List<ItemStack> ingredients) {
		for (int slot = 0; slot < ingredients.size(); slot++) {
			craftSlots.setItem(slot, ingredients.get(slot));
		}
	}
}
