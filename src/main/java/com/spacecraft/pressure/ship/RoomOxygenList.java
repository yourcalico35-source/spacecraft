package com.spacecraft.pressure.ship;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import java.util.ArrayList;
import java.util.List;

/**
 * O2 des pièces d'un vaisseau dans son NBT (clé {@code room_oxygen}, P7_DESIGN §6.2) : liste de {@code {seed, litres, rule}}
 * (graine locale de la pièce, litres, règle d'étanchéité), sauvegardée atomiquement avec les blocs. Décodée élément par
 * élément : un élément illisible est ignoré (journalisé).
 */
public record RoomOxygenList(List<Entry> entries) {
	/** Règle d'étanchéité en vigueur à l'écriture, comme dans {@code ChunkRoomOxygen}. */
	private static final int RULE = 1;

	/** @param old écrit avant la 0.4.0 : son dépôt est à partager ({@code RoomManager#putDeposit(long, double, boolean)}) */
	public record Entry(long seed, double litres, boolean old) {
		public Entry(long seed, double litres) {
			this(seed, litres, false);
		}

		static final Codec<Entry> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.LONG.fieldOf("seed").forGetter(Entry::seed),
			Codec.DOUBLE.fieldOf("litres").forGetter(Entry::litres),
			Codec.INT.optionalFieldOf("rule", 0).forGetter(entry -> entry.old() ? 0 : RULE)
		).apply(i, (seed, litres, rule) -> new Entry(seed, litres, rule < RULE)));
	}

	public static final RoomOxygenList EMPTY = new RoomOxygenList(List.of());

	public static final Codec<RoomOxygenList> CODEC = Codec.of(
		Entry.CODEC.listOf().comap(RoomOxygenList::entries),
		Codec.PASSTHROUGH.listOf().map(RoomOxygenList::fromElements));

	public boolean isEmpty() {
		return entries.isEmpty();
	}

	private static RoomOxygenList fromElements(List<Dynamic<?>> elements) {
		List<Entry> entries = new ArrayList<>(elements.size());
		for (int index = 0; index < elements.size(); index++) {
			DataResult<Entry> parsed = Entry.CODEC.parse(elements.get(index));
			if (parsed.result().isPresent() && Double.isFinite(parsed.result().get().litres())) {
				entries.add(parsed.result().get());
			} else {
				int at = index;
				SpaceCraft.LOGGER.warn("O2 de pièce de vaisseau illisible ignoré (élément {}) : {}", at,
					parsed.error().map(DataResult.Error::message).orElse("valeur non finie"));
			}
		}
		return new RoomOxygenList(List.copyOf(entries));
	}
}
