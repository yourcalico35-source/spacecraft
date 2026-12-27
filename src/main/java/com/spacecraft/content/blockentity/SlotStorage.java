package com.spacecraft.content.blockentity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.NonNullList;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Contenu d'un conteneur dans son NBT, sous la clé vanilla {@value ContainerHelper#TAG_ITEMS}. Jusqu'à {@value #BYTE_SLOTS} emplacements,
 * c'est le format de vanilla ({@link ContainerHelper}), inchangé. Celui-ci écrit l'emplacement sur un octet : au-delà, il perdrait les
 * objets sans rien dire. Un conteneur plus grand écrit donc le même enregistrement avec un numéro entier.
 */
public final class SlotStorage {
	/** Emplacements que le format de vanilla sait numéroter (0 à 255). */
	public static final int BYTE_SLOTS = 256;

	private record Entry(int slot, ItemStack stack) {
		static final Codec<Entry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("Slot").forGetter(Entry::slot),
			ItemStack.MAP_CODEC.forGetter(Entry::stack)).apply(instance, Entry::new));
	}

	private SlotStorage() {
	}

	public static void save(ValueOutput output, NonNullList<ItemStack> items) {
		if (items.size() <= BYTE_SLOTS) {
			ContainerHelper.saveAllItems(output, items);
			return;
		}
		ValueOutput.TypedOutputList<Entry> list = output.list(ContainerHelper.TAG_ITEMS, Entry.CODEC);
		for (int slot = 0; slot < items.size(); slot++) {
			ItemStack stack = items.get(slot);
			if (!stack.isEmpty()) {
				list.add(new Entry(slot, stack));
			}
		}
	}

	/** Remplit {@code items} (vide, à la taille du conteneur) ; un emplacement hors du conteneur est ignoré, comme par vanilla. */
	public static void load(ValueInput input, NonNullList<ItemStack> items) {
		if (items.size() <= BYTE_SLOTS) {
			ContainerHelper.loadAllItems(input, items);
			return;
		}
		for (Entry entry : input.listOrEmpty(ContainerHelper.TAG_ITEMS, Entry.CODEC)) {
			if (entry.slot() >= 0 && entry.slot() < items.size()) {
				items.set(entry.slot(), entry.stack());
			}
		}
	}
}
