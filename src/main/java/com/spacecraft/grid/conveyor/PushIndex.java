package com.spacecraft.grid.conveyor;

import com.spacecraft.content.blockentity.BulkDrops;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenCustomHashMap;
import it.unimi.dsi.fastutil.objects.ObjectOpenCustomHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/**
 * Dépôt d'une longue liste de piles dans les inventaires d'un réseau ({@link ConveyorNetwork#simulatePush},
 * {@link ConveyorNetwork#pushAll}) : les emplacements
 * sont lus une fois, puis chaque pile va droit à ceux de sa sorte et au premier vide. Sans lui, une meuleuse bloquée devant un grand
 * conteneur plein comparait 729 piles à 729 emplacements à chaque tick (22 ms). Mêmes règles, donc mêmes restes : la place libre d'une
 * sorte ne dépend pas de l'ordre où ses piles se remplissent. Ne modifie aucun inventaire avant {@link #commit}.
 */
final class PushIndex {
	/** En dessous, parcourir les emplacements pour chaque pile coûte moins que les indexer. */
	static final int MIN_STACKS = 16;

	/** Inventaires permis, dans l'ordre du réseau. */
	private final List<ConveyorEndpoint> destinations;
	/** Emplacements de chaque sorte à déposer qui ont peut-être encore de la place, dans l'ordre ({@link #key}). */
	private final Map<ItemStack, LongArrayList> open = new Object2ObjectOpenCustomHashMap<>(BulkDrops.KIND);
	/** Emplacements touchés par la simulation → contenu simulé. */
	private final Long2ObjectOpenHashMap<ItemStack> overlay = new Long2ObjectOpenHashMap<>();
	/** Par inventaire : tous les emplacements d'avant celui-ci sont pris. */
	private final int[] firstEmpty;

	PushIndex(List<ConveyorEndpoint> destinations, List<ItemStack> stacks) {
		this.destinations = destinations;
		this.firstEmpty = new int[destinations.size()];
		Set<ItemStack> kinds = new ObjectOpenCustomHashSet<>(BulkDrops.KIND);
		kinds.addAll(stacks);
		for (int index = 0; index < destinations.size(); index++) {
			Container container = destinations.get(index).conveyorInventory();
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				ItemStack current = container.getItem(slot);
				if (!current.isEmpty() && current.getCount() < limit(container, current) && kinds.contains(current)) {
					open.computeIfAbsent(current, kind -> new LongArrayList()).add(key(index, slot));
				}
			}
		}
	}

	private static long key(int index, int slot) {
		return (long) index << 32 | slot;
	}

	private static int limit(Container container, ItemStack stack) {
		return Math.min(container.getMaxStackSize(stack), stack.getMaxStackSize());
	}

	private ItemStack current(Container container, long key) {
		ItemStack simulated = overlay.get(key);
		return simulated != null ? simulated : container.getItem((int) key);
	}

	/** Dépose {@code rest} : il n'y reste que ce qui n'a pas trouvé de place. */
	void place(ItemStack rest) {
		merge(rest);
		for (int index = 0; index < destinations.size() && !rest.isEmpty(); index++) {
			fillEmpty(index, rest);
		}
	}

	/** Écrit le contenu simulé dans les inventaires : le dépôt a lieu. À appeler une fois, dans le tick de la construction de l'index. */
	void commit() {
		for (Long2ObjectMap.Entry<ItemStack> entry : overlay.long2ObjectEntrySet()) {
			long key = entry.getLongKey();
			destinations.get((int) (key >> 32)).conveyorInventory().setItem((int) key, entry.getValue());
		}
	}

	/** Complète les piles de la même sorte. */
	private void merge(ItemStack rest) {
		LongArrayList slots = open.get(rest);
		if (slots == null) {
			return;
		}
		for (int i = 0; i < slots.size() && !rest.isEmpty(); ) {
			long key = slots.getLong(i);
			ConveyorEndpoint endpoint = destinations.get((int) (key >> 32));
			if (!endpoint.canConveyorInsert((int) key, rest)) {
				i++;
				continue;
			}
			Container container = endpoint.conveyorInventory();
			ItemStack current = current(container, key);
			int room = limit(container, current) - current.getCount();
			int moved = Math.min(rest.getCount(), room);
			overlay.put(key, current.copyWithCount(current.getCount() + moved));
			rest.shrink(moved);
			if (moved == room) {
				slots.removeLong(i);
			}
		}
	}

	/** Remplit les emplacements vides d'un inventaire. */
	private void fillEmpty(int index, ItemStack rest) {
		ConveyorEndpoint endpoint = destinations.get(index);
		Container container = endpoint.conveyorInventory();
		for (int slot = firstEmpty[index]; slot < container.getContainerSize() && !rest.isEmpty(); slot++) {
			long key = key(index, slot);
			if (!current(container, key).isEmpty()) {
				if (slot == firstEmpty[index]) {
					firstEmpty[index]++;
				}
				continue;
			}
			if (!endpoint.canConveyorInsert(slot, rest) || !container.canPlaceItem(slot, rest)) {
				continue;
			}
			int limit = container.getMaxStackSize(rest);
			ItemStack placed = rest.copyWithCount(Math.min(rest.getCount(), limit));
			overlay.put(key, placed);
			rest.shrink(placed.getCount());
			if (placed.getCount() < limit(container, placed)) {
				open.computeIfAbsent(placed, kind -> new LongArrayList()).add(key);
			}
		}
	}
}
