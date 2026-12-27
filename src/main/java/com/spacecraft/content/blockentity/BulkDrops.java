package com.spacecraft.content.blockentity;

import it.unimi.dsi.fastutil.Hash;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Contenu rendu à la casse d'un très grand conteneur (729 emplacements, BLOCS_GRANDE_TAILLE_DESIGN §4) : piles identiques regroupées
 * ({@link #grouped}), chacune lâchée entière ({@link #drop}), une entité par pile. Vanilla coupe chaque pile en deux à six entités : un
 * grand conteneur plein en ferait plus de deux mille. Les autres conteneurs gardent leur comportement.
 */
public final class BulkDrops {
	/** Même sorte : même objet et mêmes composants, quelle que soit la quantité. */
	public static final Hash.Strategy<ItemStack> KIND = new Hash.Strategy<>() {
		@Override
		public int hashCode(@Nullable ItemStack stack) {
			return ItemStack.hashItemAndComponents(stack);
		}

		@Override
		public boolean equals(@Nullable ItemStack a, @Nullable ItemStack b) {
			return a == b || a != null && b != null && ItemStack.isSameItemSameComponents(a, b);
		}
	};

	private BulkDrops() {
	}

	/** Conteneur dont le contenu tombe par piles entières et regroupées. */
	public static boolean applies(Container container) {
		return container.getContainerSize() > SlotStorage.BYTE_SLOTS;
	}

	/** Contenu {@code stacks} (piles non vides) regroupé si {@code container} est très grand, sinon tel quel. */
	public static List<ItemStack> of(Container container, List<ItemStack> stacks) {
		return applies(container) ? grouped(stacks) : stacks;
	}

	/**
	 * Les mêmes objets en aussi peu de piles que possible : même objet et mêmes composants, sans dépasser la taille d'une pile. Les piles
	 * reçues peuvent être modifiées ; l'ordre est celui de la première pile de chaque sorte.
	 */
	public static List<ItemStack> grouped(List<ItemStack> stacks) {
		List<ItemStack> grouped = new ArrayList<>();
		// Dernière pile entamée de chaque sorte.
		Map<ItemStack, ItemStack> open = new Object2ObjectOpenCustomHashMap<>(KIND);
		for (ItemStack stack : stacks) {
			int max = stack.getMaxStackSize();
			if (stack.isEmpty() || stack.getCount() >= max) {
				if (!stack.isEmpty()) {
					grouped.add(stack);
				}
				continue;
			}
			ItemStack started = open.get(stack);
			if (started != null) {
				int moved = Math.min(stack.getCount(), max - started.getCount());
				started.grow(moved);
				stack.shrink(moved);
			}
			if (!stack.isEmpty()) {
				grouped.add(stack);
				open.put(stack.copyWithCount(1), stack);
			}
		}
		return grouped;
	}

	/** Lâche {@code stack} en une seule entité, au même endroit et avec le même élan que {@code Containers#dropItemStack}. */
	public static void drop(Level level, Vec3 center, ItemStack stack) {
		if (stack.isEmpty()) {
			return;
		}
		double width = EntityTypes.ITEM.getWidth();
		RandomSource random = level.getRandom();
		double x = Math.floor(center.x) + random.nextDouble() * (1.0 - width) + width / 2.0;
		double y = Math.floor(center.y) + random.nextDouble() * (1.0 - width);
		double z = Math.floor(center.z) + random.nextDouble() * (1.0 - width) + width / 2.0;
		ItemEntity entity = new ItemEntity(level, x, y, z, stack);
		entity.setDeltaMovement(random.triangle(0.0, 0.11485), random.triangle(0.2, 0.11485), random.triangle(0.0, 0.11485));
		level.addFreshEntity(entity);
	}
}
