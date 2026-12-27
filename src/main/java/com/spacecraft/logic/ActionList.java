package com.spacecraft.logic;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.buffer.ByteBuf;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Liste de {@value #SIZE} emplacements d'actions, éventuellement vides (P9_DESIGN §4.3) : listes de la minuterie, du
 * capteur, du bouton, barres d'outils d'un poste (NBT {@code toolbar}…, lot 2). Immuable.
 *
 * <p>NBT : {@code {slots: [{index: 0, target: …, action: "on"}, …]}}, seuls les emplacements occupés ; un index hors de
 * [0, 8] ou un emplacement illisible est ignoré à la lecture (liste tolérante, jamais d'échec du bloc entier).
 */
public record ActionList(List<Optional<ActionSlot>> slots) {
	public static final int SIZE = 9;
	public static final ActionList EMPTY = new ActionList(Collections.nCopies(SIZE, Optional.empty()));

	public ActionList {
		if (slots.size() != SIZE) {
			List<Optional<ActionSlot>> fixed = new ArrayList<>(Collections.nCopies(SIZE, Optional.empty()));
			for (int i = 0; i < Math.min(SIZE, slots.size()); i++) {
				fixed.set(i, slots.get(i));
			}
			slots = fixed;
		}
		slots = List.copyOf(slots);
	}

	public Optional<ActionSlot> get(int index) {
		return index >= 0 && index < SIZE ? slots.get(index) : Optional.empty();
	}

	/** Copie avec l'emplacement {@code index} remplacé (vide : effacé). */
	public ActionList with(int index, Optional<ActionSlot> slot) {
		if (index < 0 || index >= SIZE) {
			throw new IndexOutOfBoundsException("emplacement d'action " + index);
		}
		List<Optional<ActionSlot>> copy = new ArrayList<>(slots);
		copy.set(index, slot);
		return new ActionList(copy);
	}

	public boolean isEmpty() {
		return slots.stream().noneMatch(Optional::isPresent);
	}

	private record Indexed(int index, ActionSlot slot) {
		static final Codec<Indexed> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.INT.fieldOf("index").forGetter(Indexed::index),
			ActionSlot.CODEC.fieldOf("slot").forGetter(Indexed::slot)
		).apply(instance, Indexed::new));
	}

	private static ActionList fromIndexed(List<Indexed> entries) {
		List<Optional<ActionSlot>> slots = new ArrayList<>(Collections.nCopies(SIZE, Optional.empty()));
		for (Indexed entry : entries) {
			if (entry.index() >= 0 && entry.index() < SIZE) {
				slots.set(entry.index(), Optional.of(entry.slot()));
			}
		}
		return new ActionList(slots);
	}

	private List<Indexed> toIndexed() {
		List<Indexed> entries = new ArrayList<>();
		for (int i = 0; i < SIZE; i++) {
			int index = i;
			slots.get(i).ifPresent(slot -> entries.add(new Indexed(index, slot)));
		}
		return entries;
	}

	/** Codec tolérant : un emplacement illisible est ignoré (les autres sont gardés). */
	public static final Codec<ActionList> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		lenientList(Indexed.CODEC).optionalFieldOf("slots", List.of()).forGetter(ActionList::toIndexed)
	).apply(instance, ActionList::fromIndexed));

	/**
	 * Liste dont chaque élément est décodé séparément : un élément illisible est ignoré au lieu de faire échouer la liste
	 * (le codec de liste de DFU échoue en entier). L'écriture passe par le NBT, converti vers le format demandé.
	 */
	public static <T> Codec<List<T>> lenientList(Codec<T> element) {
		return Codec.list(Codec.PASSTHROUGH).xmap(
			raw -> {
				List<T> values = new ArrayList<>(raw.size());
				for (Dynamic<?> dynamic : raw) {
					element.parse(dynamic).result().ifPresent(values::add);
				}
				return values;
			},
			values -> {
				List<Dynamic<?>> raw = new ArrayList<>(values.size());
				for (T value : values) {
					raw.add(new Dynamic<>(NbtOps.INSTANCE,
						element.encodeStart(NbtOps.INSTANCE, value).getOrThrow()));
				}
				return raw;
			});
	}

	public static final StreamCodec<ByteBuf, ActionList> STREAM_CODEC = StreamCodec.of(ActionList::write, ActionList::read);

	private static void write(ByteBuf buf, ActionList list) {
		for (Optional<ActionSlot> slot : list.slots()) {
			ByteBufCodecs.optional(ActionSlot.STREAM_CODEC).encode(buf, slot);
		}
	}

	private static ActionList read(ByteBuf buf) {
		List<Optional<ActionSlot>> slots = new ArrayList<>(SIZE);
		for (int i = 0; i < SIZE; i++) {
			slots.add(ByteBufCodecs.optional(ActionSlot.STREAM_CODEC).decode(buf));
		}
		return new ActionList(slots);
	}
}
