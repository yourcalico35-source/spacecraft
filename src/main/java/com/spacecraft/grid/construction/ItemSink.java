package com.spacecraft.grid.construction;

import com.spacecraft.grid.GridContext;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Collecteur des objets libérés par un retrait de bloc (contenu d'un conteneur meulé, P9_DESIGN §7.1) : inventaire d'un
 * joueur ou réseau de convoyeurs d'un outil de vaisseau ({@link ConveyorComponentSource}). Ce qu'il refuse est lâché au
 * bloc par l'appelant ({@link ConstructionService#remove(GridContext, BlockPos, ItemSink)}) : rien n'est jamais perdu.
 */
@FunctionalInterface
public interface ItemSink {
	/** Range la pile ; renvoie ce qui n'a pas trouvé de place (vide si tout est rangé). Ne modifie pas {@code stack}. */
	ItemStack accept(ItemStack stack);

	/**
	 * Comme {@link #accept}, pour une pile d'un très grand conteneur : un collecteur qui la lâche au sol la laisse entière
	 * ({@link GridContext#dropWholeOrGive}).
	 */
	default ItemStack acceptWhole(ItemStack stack) {
		return accept(stack);
	}

	/**
	 * Range toutes ces piles, dans l'ordre ({@link #acceptWhole} si {@code whole}) ; renvoie ce qui n'a pas trouvé de place. Ne modifie pas
	 * {@code stacks}.
	 */
	default List<ItemStack> acceptAll(List<ItemStack> stacks, boolean whole) {
		List<ItemStack> rests = new ArrayList<>();
		for (ItemStack stack : stacks) {
			ItemStack rest = whole ? acceptWhole(stack) : accept(stack);
			if (!rest.isEmpty()) {
				rests.add(rest);
			}
		}
		return rests;
	}

	/**
	 * Comportement d'avant P9 : donné au joueur s'il a la place, sinon lâché au bloc ({@link GridContext#dropOrGive}) ; sans
	 * joueur, lâché au bloc. Ne refuse jamais rien.
	 */
	static ItemSink dropOrGive(GridContext context, BlockPos pos, @Nullable Player receiver) {
		return new ItemSink() {
			@Override
			public ItemStack accept(ItemStack stack) {
				context.dropOrGive(pos, stack.copy(), receiver);
				return ItemStack.EMPTY;
			}

			@Override
			public ItemStack acceptWhole(ItemStack stack) {
				context.dropWholeOrGive(pos, stack.copy(), receiver);
				return ItemStack.EMPTY;
			}
		};
	}
}
