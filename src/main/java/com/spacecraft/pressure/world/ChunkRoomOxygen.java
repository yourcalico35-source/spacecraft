package com.spacecraft.pressure.world;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import java.util.ArrayList;
import java.util.List;

/**
 * Enregistrements d'O2 des pièces dont la graine (plus petite case) est dans ce chunk : valeur de l'attachement
 * {@code spacecraft:room_oxygen}. <b>Mutable</b> : modifiée en place, puis le chunk est marqué modifié
 * ({@link ChunkOxygenStore}).
 *
 * <p>NBT : liste de {@code {p, o}} (position, litres), décodée élément par élément : un élément illisible est ignoré
 * (journalisé), le reste est conservé.
 */
public final class ChunkRoomOxygen {
	private record Entry(long pos, double litres) {
		static final Codec<Entry> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG.fieldOf("p").forGetter(Entry::pos),
			Codec.DOUBLE.fieldOf("o").forGetter(Entry::litres)
		).apply(i, Entry::new));
	}

	public static final Codec<ChunkRoomOxygen> CODEC = Codec.of(
		Entry.CODEC.listOf().comap(ChunkRoomOxygen::entries),
		Codec.PASSTHROUGH.listOf().map(ChunkRoomOxygen::fromElements));

	private final Long2DoubleOpenHashMap records = new Long2DoubleOpenHashMap();

	/** Écrit l'enregistrement ; renvoie vrai si la valeur a changé. */
	public boolean put(long seed, double litres) {
		boolean changed = !records.containsKey(seed) || records.get(seed) != litres;
		records.put(seed, litres);
		return changed;
	}

	/** Retire l'enregistrement ; renvoie vrai s'il existait. */
	public boolean remove(long seed) {
		if (!records.containsKey(seed)) {
			return false;
		}
		records.remove(seed);
		return true;
	}

	public double get(long seed) {
		return records.get(seed);
	}

	public boolean contains(long seed) {
		return records.containsKey(seed);
	}

	public boolean isEmpty() {
		return records.isEmpty();
	}

	public int size() {
		return records.size();
	}

	/** Copie des enregistrements (dépôts, tests). */
	public Long2DoubleMap snapshot() {
		return new Long2DoubleOpenHashMap(records);
	}

	private List<Entry> entries() {
		List<Entry> entries = new ArrayList<>(records.size());
		for (Long2DoubleMap.Entry entry : records.long2DoubleEntrySet()) {
			entries.add(new Entry(entry.getLongKey(), entry.getDoubleValue()));
		}
		return entries;
	}

	private static ChunkRoomOxygen fromElements(List<Dynamic<?>> elements) {
		ChunkRoomOxygen result = new ChunkRoomOxygen();
		for (int index = 0; index < elements.size(); index++) {
			DataResult<Entry> parsed = Entry.CODEC.parse(elements.get(index));
			if (parsed.result().isPresent() && Double.isFinite(parsed.result().get().litres())) {
				Entry entry = parsed.result().get();
				result.records.put(entry.pos(), Math.max(0.0, entry.litres()));
			} else {
				int at = index;
				SpaceCraft.LOGGER.warn("Enregistrement d'O2 de pièce illisible ignoré (élément {}) : {}", at,
					parsed.error().map(DataResult.Error::message).orElse("valeur non finie"));
			}
		}
		return result;
	}
}
