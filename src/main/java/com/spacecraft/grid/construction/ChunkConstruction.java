package com.spacecraft.grid.construction;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Entrées de construction des blocs incomplets ou endommagés d'un chunk (valeur de l'attachement
 * {@code spacecraft:construction}), indexées par {@code BlockPos#asLong}. <b>Mutable</b> : on la modifie en place, puis on
 * marque le chunk modifié ({@link ChunkConstructionStore}).
 *
 * <p>NBT : liste de {@code {p, m, i}}, décodée élément par élément : un élément illisible est ignoré (journalisé), le
 * reste est conservé.
 */
public final class ChunkConstruction {
	private record Entry(long pos, int mounted, float integrity) {
		static final Codec<Entry> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG.fieldOf("p").forGetter(Entry::pos),
			Codec.INT.fieldOf("m").forGetter(Entry::mounted),
			Codec.FLOAT.fieldOf("i").forGetter(Entry::integrity)
		).apply(i, Entry::new));
	}

	public static final Codec<ChunkConstruction> CODEC = Codec.of(
		Entry.CODEC.listOf().comap(ChunkConstruction::entries),
		Codec.PASSTHROUGH.listOf().map(ChunkConstruction::fromElements));

	private final Long2ObjectOpenHashMap<ConstructionState> states = new Long2ObjectOpenHashMap<>();

	public @Nullable ConstructionState get(long pos) {
		return states.get(pos);
	}

	/** Écrit ou retire ({@code null}) l'entrée ; renvoie vrai si la carte a changé. */
	public boolean put(long pos, @Nullable ConstructionState state) {
		if (state == null) {
			return states.remove(pos) != null;
		}
		return !state.equals(states.put(pos, state));
	}

	public boolean isEmpty() {
		return states.isEmpty();
	}

	public int size() {
		return states.size();
	}

	/** Copie des entrées (tests, commandes). */
	public Long2ObjectMap<ConstructionState> snapshot() {
		return new Long2ObjectOpenHashMap<>(states);
	}

	private List<Entry> entries() {
		List<Entry> entries = new ArrayList<>(states.size());
		for (Long2ObjectMap.Entry<ConstructionState> entry : states.long2ObjectEntrySet()) {
			entries.add(new Entry(entry.getLongKey(), entry.getValue().mounted(), entry.getValue().integrity()));
		}
		return entries;
	}

	private static ChunkConstruction fromElements(List<Dynamic<?>> elements) {
		ChunkConstruction result = new ChunkConstruction();
		for (int index = 0; index < elements.size(); index++) {
			DataResult<Entry> parsed = Entry.CODEC.parse(elements.get(index));
			if (parsed.result().isPresent()) {
				Entry entry = parsed.result().get();
				result.states.put(entry.pos(), new ConstructionState(entry.mounted(), entry.integrity()));
			} else {
				int at = index;
				SpaceCraft.LOGGER.warn("Entrée de construction illisible ignorée (élément {}) : {}", at,
					parsed.error().map(DataResult.Error::message).orElse("?"));
			}
		}
		return result;
	}
}
