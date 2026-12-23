package com.spacecraft.paint;

import com.mojang.serialization.Codec;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.SectionPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * Peintures d'un chunk du monde (valeur de l'attachement {@code spacecraft:paint}). L'objet garde un {@link Snapshot} immuable, remplacé à
 * chaque modification : l'encodage réseau, le maillage et, en solo, le client (qui reçoit ce même objet) le lisent sans verrou depuis
 * leurs fils. Écrire coûte la copie d'une section (16 Kio) ; un {@link Editor} écrit un lot en ne copiant chaque section qu'une fois.
 */
public final class ChunkPaint {
	/**
	 * Blocs peints au plus par chunk (les deux tiers d'un chunk de 384 blocs de haut) : borne la taille réseau, pire cas
	 * {@link PaintSection#MAX_BYTES_PER_BLOCK} octets par bloc, sous la limite de 1 Mio d'un attachement.
	 */
	public static final int MAX_BLOCKS = 65_536;

	/** État immuable : sections peintes par coordonnée y de section, jamais modifiées une fois publiées, et nombre de blocs peints. */
	public record Snapshot(Int2ObjectMap<PaintSection> sections, int count) {
		public static final Snapshot EMPTY = new Snapshot(new Int2ObjectOpenHashMap<>(), 0);

		/** Peinture du bloc en coordonnées monde (x et z ramenées dans le chunk). */
		public int get(int x, int y, int z) {
			PaintSection section = sections.get(y >> 4);
			return section == null ? Paint.NONE : section.get(x & 15, y & 15, z & 15);
		}
	}

	/** Lot de modifications : invisible jusqu'à {@link #publish}. */
	public static final class Editor {
		private final Snapshot base;
		private final Int2ObjectOpenHashMap<PaintSection> copies = new Int2ObjectOpenHashMap<>();
		private int count;

		public Editor(Snapshot base) {
			this.base = base;
			this.count = base.count();
		}

		public int get(int x, int y, int z) {
			PaintSection copy = copies.get(y >> 4);
			return copy == null ? base.get(x, y, z) : copy.get(x & 15, y & 15, z & 15);
		}

		/** Vrai si la peinture change ; faux aussi si le chunk a déjà {@link #MAX_BLOCKS} blocs peints et que celui-ci ne l'est pas. */
		public boolean set(int x, int y, int z, int paint) {
			int previous = get(x, y, z);
			boolean added = !Paint.isPainted(previous) && Paint.isPainted(paint);
			if (previous == paint || added && count >= MAX_BLOCKS) {
				return false;
			}
			PaintSection copy = copies.get(y >> 4);
			if (copy == null) {
				PaintSection original = base.sections().get(y >> 4);
				copy = original == null ? new PaintSection() : original.copy();
				copies.put(y >> 4, copy);
			}
			copy.set(x & 15, y & 15, z & 15, paint);
			count += added ? 1 : Paint.isPainted(paint) ? 0 : -1;
			return true;
		}

		/** Chunk plein : un bloc non peint ne peut plus l'être. */
		public boolean full() {
			return count >= MAX_BLOCKS;
		}

		public Snapshot publish() {
			if (copies.isEmpty()) {
				return base;
			}
			Int2ObjectOpenHashMap<PaintSection> sections = new Int2ObjectOpenHashMap<>(base.sections());
			for (Int2ObjectMap.Entry<PaintSection> entry : copies.int2ObjectEntrySet()) {
				if (entry.getValue().isEmpty()) {
					sections.remove(entry.getIntKey());
				} else {
					sections.put(entry.getIntKey(), entry.getValue());
				}
			}
			return new Snapshot(sections, count);
		}
	}

	/** Disque : sections de même x et z nuls, le chunk qui les porte les situe (un chunk copié ailleurs garde ses peintures). */
	public static final Codec<ChunkPaint> CODEC = PaintSections.CODEC.xmap(ChunkPaint::fromSections, ChunkPaint::toSections);

	/** Réseau : contenu complet, envoyé par Fabric avec le chunk ; ensuite, des changements ({@code WorldPaintDeltaPayload}). */
	public static final StreamCodec<RegistryFriendlyByteBuf, ChunkPaint> STREAM_CODEC = StreamCodec.of((buf, value) -> value.write(buf), ChunkPaint::read);

	private volatile Snapshot snapshot;

	public ChunkPaint(Snapshot snapshot) {
		this.snapshot = snapshot;
	}

	public Snapshot snapshot() {
		return snapshot;
	}

	/** Serveur seulement : en solo, l'objet est aussi celui du client, qui ne doit jamais y écrire. */
	void publish(Snapshot replacement) {
		snapshot = replacement;
	}

	private static ChunkPaint fromSections(Long2ObjectMap<PaintSection> stored) {
		Int2ObjectOpenHashMap<PaintSection> sections = new Int2ObjectOpenHashMap<>();
		int count = 0;
		for (Long2ObjectMap.Entry<PaintSection> entry : stored.long2ObjectEntrySet()) {
			PaintSection section = entry.getValue();
			if (count + section.count() <= MAX_BLOCKS && sections.putIfAbsent(SectionPos.y(entry.getLongKey()), section) == null) {
				count += section.count();
			}
		}
		return new ChunkPaint(new Snapshot(sections, count));
	}

	private Long2ObjectMap<PaintSection> toSections() {
		Long2ObjectOpenHashMap<PaintSection> stored = new Long2ObjectOpenHashMap<>();
		for (Int2ObjectMap.Entry<PaintSection> entry : snapshot.sections().int2ObjectEntrySet()) {
			stored.put(SectionPos.asLong(0, entry.getIntKey(), 0), entry.getValue());
		}
		return stored;
	}

	private void write(FriendlyByteBuf buf) {
		Int2ObjectMap<PaintSection> sections = snapshot.sections();
		buf.writeVarInt(sections.size());
		for (Int2ObjectMap.Entry<PaintSection> entry : sections.int2ObjectEntrySet()) {
			buf.writeInt(entry.getIntKey());
			entry.getValue().write(buf);
		}
	}

	private static ChunkPaint read(FriendlyByteBuf buf) {
		int size = buf.readVarInt();
		if (size < 0 || size > 256) {
			throw new DecoderException("Nombre de sections peintes invalide : " + size);
		}
		Int2ObjectOpenHashMap<PaintSection> sections = new Int2ObjectOpenHashMap<>();
		int count = 0;
		for (int i = 0; i < size; i++) {
			int y = buf.readInt();
			PaintSection section = PaintSection.read(buf);
			if (!section.isEmpty() && sections.putIfAbsent(y, section) == null) {
				count += section.count();
			}
		}
		return new ChunkPaint(new Snapshot(sections, count));
	}
}
