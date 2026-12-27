package com.spacecraft.ship.interact;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.mixin.TrapDoorBlockAccessor;
import com.spacecraft.ship.grid.ShipFurnace;
import net.minecraft.core.registries.Registries;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Règles d'un clic droit sur un bloc de vaisseau, partagées par le client (que faire du clic) et le serveur (que
 * permettre). D'abord les outils de construction (P4) :
 * <ul>
 *   <li>soudeuse, meuleuse, foreuse sur un bloc constructible : utilisation vanilla de l'objet (utilisation continue,
 *       jamais le menu du bloc) ;</li>
 *   <li>outil de construction : sur un bloc constructible, pipette accroupi ({@link Use#PICK}, client seulement), sinon
 *       pose du squelette sélectionné ; sur un autre bloc interactif, règle ci-dessous ; sinon pose.</li>
 * </ul>
 * Puis, dans l'ordre, comme vanilla :
 * <ol>
 *   <li>bloc interactif (machine, poste, porte, trappe, portillon, établi, four), sauf accroupi avec un objet en main : utilisé ;</li>
 *   <li>objet « outil de vaisseau » ({@link ShipTool}, convertisseur de grille) : utilisation vanilla de l'objet ;</li>
 *   <li>bloc posable à bord tenu en main : posé contre la face visée ;</li>
 *   <li>mains vides sur un bloc du mod sans menu ({@link SEEntityBlock} : propulseur, gyroscope, bloc de fusion) : utilisé, ce qui
 *       ouvre sa configuration, comme dans le monde ;</li>
 *   <li>sinon, utilisation vanilla de l'objet (manger, arc, seau…), comme sur une cible vide : jamais le bloc du monde
 *       derrière la coque.</li>
 * </ol>
 *
 * <p>Posables : nos blocs ({@link Constructible}), et les blocs vanilla du tag d'objets {@code spacecraft:ship_placeable} (blocs pleins sans état
 * dépendant des voisins du monde : leur état de pose ne lit que le contexte local, ARCHITECTURE risque 8), dont l'établi, le four, le haut
 * fourneau et le fumoir, qui servent à bord comme au sol ({@link ShipCraftingMenu}, {@link ShipFurnace}).
 */
public final class ShipInteractionRules {
	public static final TagKey<Item> SHIP_PLACEABLE = TagKey.create(Registries.ITEM, SpaceCraft.id("ship_placeable"));

	/** Ce que doit faire un clic droit sur un bloc de vaisseau. */
	public enum Use {
		USE_BLOCK, PLACE, VANILLA,
		/** Pipette de l'outil de construction (le client envoie la nouvelle sélection). */
		PICK
	}

	public record Decision(Use use, @Nullable InteractionHand hand) {
		static final Decision VANILLA = new Decision(Use.VANILLA, null);
	}

	private ShipInteractionRules() {
	}

	/** Un clic droit à main vide fait-il quelque chose sur ce bloc ? */
	public static boolean isInteractive(BlockState state) {
		Block block = state.getBlock();
		if (block instanceof SEBlock seBlock) {
			return seBlock.isInteractive(state);
		}
		if (block instanceof DoorBlock door) {
			return door.type().canOpenByHand();
		}
		if (block instanceof TrapDoorBlock trapdoor) {
			return ((TrapDoorBlockAccessor) trapdoor).spacecraft$type().canOpenByHand();
		}
		return block instanceof FenceGateBlock || state.is(Blocks.CRAFTING_TABLE) || ShipFurnace.supports(state);
	}

	/**
	 * Casse à la main commencée sur {@code started} : le bloc {@code now} est-il encore le même ? Tout changement d'état la fait repartir de
	 * zéro, sauf un four qui s'allume ou s'éteint seul. Même règle au serveur ({@link ShipBreakTracker}) et au client.
	 */
	public static boolean sameBreakTarget(BlockState started, BlockState now) {
		return started == now || ShipFurnace.supports(now) && now.is(started.getBlock())
			&& started.setValue(AbstractFurnaceBlock.LIT, now.getValue(AbstractFurnaceBlock.LIT)) == now;
	}

	/** Cet objet est-il un bloc posable à bord ? */
	public static boolean isPlaceable(ItemStack stack) {
		return stack.getItem() instanceof BlockItem blockItem && (blockItem.getBlock() instanceof Constructible || stack.is(SHIP_PLACEABLE));
	}

	/** Vanilla n'utilise pas un bloc quand le joueur s'accroupit avec un objet en main. */
	public static boolean suppressesBlockUse(Player player) {
		return player.isSecondaryUseActive() && !(player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty());
	}

	/** Décision pour un clic droit du joueur sur ce bloc de vaisseau. */
	public static Decision decide(Player player, BlockState target) {
		ItemStack held = player.getMainHandItem();
		if (held.getItem() instanceof HandToolItem && Constructible.is(target)) {
			return Decision.VANILLA;
		}
		if (held.getItem() instanceof ConstructionToolItem) {
			if (Constructible.is(target)) {
				return new Decision(player.isSecondaryUseActive() ? Use.PICK : Use.PLACE, InteractionHand.MAIN_HAND);
			}
			if (isInteractive(target) && !suppressesBlockUse(player)) {
				return new Decision(Use.USE_BLOCK, InteractionHand.MAIN_HAND);
			}
			return new Decision(Use.PLACE, InteractionHand.MAIN_HAND);
		}
		if (isInteractive(target) && !suppressesBlockUse(player)) {
			return new Decision(Use.USE_BLOCK, InteractionHand.MAIN_HAND);
		}
		ItemStack main = held;
		if (main.getItem() instanceof ShipTool tool && tool.handlesShipClick(main, player)) {
			return Decision.VANILLA;
		}
		if (isPlaceable(main)) {
			return new Decision(Use.PLACE, InteractionHand.MAIN_HAND);
		}
		if (main.isEmpty() && isPlaceable(player.getOffhandItem())) {
			return new Decision(Use.PLACE, InteractionHand.OFF_HAND);
		}
		if (main.isEmpty() && player.getOffhandItem().isEmpty() && target.getBlock() instanceof SEEntityBlock) {
			return new Decision(Use.USE_BLOCK, InteractionHand.MAIN_HAND);
		}
		return Decision.VANILLA;
	}
}
