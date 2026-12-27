package com.spacecraft.content.menu;

import com.spacecraft.ship.interact.ShipCraftingMenu;
import java.util.List;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Pile tenue au curseur d'un écran ouvert quand le joueur meurt ou change de niveau (recherche des duplications, 2026-12-22). Vanilla
 * la rend en fermant l'écran, trop tard dans trois cas :
 * <ul>
 *   <li><b>mort</b> : l'écran d'un bloc du mod se ferme au tick suivant (le terminal ne vaut plus pour un mort) ; la pile rejoignait
 *       l'inventaire du mort, déjà vidé, et disparaissait à la réapparition. Elle tombe avec le reste, dès la mort ;</li>
 *   <li><b>changement de niveau</b>, inventaire plein : la pile tombait dans l'ancien niveau, là d'où le vaisseau vient de partir. Elle
 *       est mise de côté avant ({@link #setAside}) et rendue après ({@link #giveBack}) ;</li>
 *   <li><b>départ</b> : la pile tombait au sol après l'écriture de l'inventaire. Elle le rejoint juste avant, s'il
 *       reste de la place.</li>
 * </ul>
 * Les ingrédients posés sur un établi de bord ({@link ShipCraftingMenu}) ont le même sort, la fermeture les rendant comme la pile au
 * curseur ({@code AbstractContainerMenu#dropOrPlaceInInventory}) : perdus à la mort, jetés au sol au départ, rendus à l'inventaire au
 * changement de niveau, sauf ce qui n'y tient pas, jeté dans l'ancien niveau. Ils sont repris et rendus avec elle. Thread serveur.
 */
public final class CarriedStacks {
	/** Pile mise de côté : son joueur, l'écran et le niveau où il la tenait ; avec elle, les ingrédients de son établi de bord. */
	public record Held(ServerPlayer player, AbstractContainerMenu menu, ServerLevel level, ItemStack stack, List<ItemStack> ingredients) {
	}

	private CarriedStacks() {
	}

	public static void initialize() {
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (entity instanceof ServerPlayer player) {
				onDeath(player);
			}
		});
		ServerPlayerEvents.LEAVE.register(player -> {
			ItemStack carried = player.isAlive() ? take(player) : ItemStack.EMPTY;
			if (!carried.isEmpty()) {
				player.getInventory().placeItemBackInInventory(carried);
			}
			if (player.isAlive()) {
				takeIngredients(player).forEach(player.getInventory()::placeItemBackInInventory);
			}
		});
	}

	/** Inventaire gardé à la mort : la pile est laissée à vanilla, qui la rend à la fermeture de l'écran ou à la réapparition. */
	private static void onDeath(ServerPlayer player) {
		boolean keepInventory = player.isSpectator() || player.level().getGameRules().get(GameRules.KEEP_INVENTORY);
		for (ItemStack ingredient : takeIngredients(player)) {
			if (keepInventory) {
				player.getInventory().placeItemBackInInventory(ingredient);
			} else if (!ingredient.isEmpty()) {
				player.drop(ingredient, true, false);
			}
		}
		if (keepInventory) {
			return;
		}
		ItemStack carried = take(player);
		if (!carried.isEmpty()) {
			player.drop(carried, true, false);
		}
	}

	/** Met de côté, dans {@code held}, la pile au curseur de ce joueur s'il en a une. À rendre dans le même tick par {@link #giveBack}. */
	public static void setAside(ServerPlayer player, List<Held> held) {
		AbstractContainerMenu menu = player.containerMenu;
		ItemStack carried = take(player);
		List<ItemStack> ingredients = takeIngredients(player);
		if (!carried.isEmpty() || !ingredients.isEmpty()) {
			held.add(new Held(player, menu, player.level(), carried, ingredients));
		}
	}

	/**
	 * Rend chaque pile : au curseur si le joueur n'a pas bougé (passage annulé, même écran), sinon dans son inventaire, ou à ses pieds
	 * là où il est maintenant s'il est plein. De même des ingrédients : dans leurs cases, sinon dans l'inventaire.
	 */
	public static void giveBack(List<Held> held) {
		for (Held entry : held) {
			ServerPlayer player = entry.player();
			if (player.level() == entry.level() && player.containerMenu == entry.menu() && entry.menu().getCarried().isEmpty()) {
				entry.menu().setCarried(entry.stack());
			} else {
				player.getInventory().placeItemBackInInventory(entry.stack());
			}
			if (player.level() == entry.level() && player.containerMenu == entry.menu() && entry.menu() instanceof ShipCraftingMenu crafting) {
				crafting.putIngredients(entry.ingredients());
			} else {
				entry.ingredients().forEach(player.getInventory()::placeItemBackInInventory);
			}
		}
		held.clear();
	}

	private static ItemStack take(ServerPlayer player) {
		ItemStack carried = player.containerMenu.getCarried();
		player.containerMenu.setCarried(ItemStack.EMPTY);
		return carried;
	}

	/** Ingrédients posés sur l'établi de bord ouvert par ce joueur, case par case ; liste vide sans établi de bord ouvert. */
	private static List<ItemStack> takeIngredients(ServerPlayer player) {
		return player.containerMenu instanceof ShipCraftingMenu crafting ? crafting.takeIngredients() : List.of();
	}
}
