package com.spacecraft.paint;

import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.Arrays;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.VarInt;

/**
 * Peintures ({@link Paint}) des 16³ blocs d'une section, de vaisseau ou de chunk. Créée au premier bloc peint : une section sans peinture
 * n'en a pas. Forme compacte commune au disque et au réseau ({@link Packed}) : couleurs distinctes, puis suites de cases identiques.
 */
public final class PaintSection {
	public static final int SIZE = 16;
	private static final int VOLUME = SIZE * SIZE * SIZE;
	/** Octets au plus par bloc peint, sur le réseau : sa couleur (4), sa suite (1 + 2) et la suite vide qui la précède (2 + 1). */
	public static final int MAX_BYTES_PER_BLOCK = 10;

	/**
	 * Section compactée. {@code palette} : peintures distinctes ; {@code runs} : couples de nombres à taille variable, rang dans la palette
	 * plus un (zéro : non peint) puis longueur de la suite moins un, dans l'ordre y, z, x, jusqu'à couvrir la section.
	 */
	public record Packed(int[] palette, byte[] runs) {
	}

	private final int[] cells;
	private int count;

	public PaintSection() {
		this(new int[VOLUME], 0);
	}

	private PaintSection(int[] cells, int count) {
		this.cells = cells;
		this.count = count;
	}

	private static int index(int x, int y, int z) {
		return y << 8 | z << 4 | x;
	}

	/** Peinture de la case (coordonnées dans la section, 0 à 15). */
	public int get(int x, int y, int z) {
		return cells[index(x, y, z)];
	}

	/** Écrit la peinture de la case et renvoie l'ancienne. */
	public int set(int x, int y, int z, int paint) {
		int index = index(x, y, z);
		int previous = cells[index];
		cells[index] = paint;
		count += (Paint.isPainted(paint) ? 1 : 0) - (Paint.isPainted(previous) ? 1 : 0);
		return previous;
	}

	/** Nombre de blocs peints. */
	public int count() {
		return count;
	}

	public boolean isEmpty() {
		return count == 0;
	}

	public PaintSection copy() {
		return new PaintSection(cells.clone(), count);
	}

	public boolean contentEquals(PaintSection other) {
		return other == this || other.count == count && Arrays.equals(cells, other.cells);
	}

	// --- Forme compacte ------------------------------------------------------------------------------------------------------

	public Packed pack() {
		Int2IntOpenHashMap ranks = new Int2IntOpenHashMap();
		IntArrayList palette = new IntArrayList();
		ByteArrayList runs = new ByteArrayList();
		int start = 0;
		while (start < VOLUME) {
			int paint = cells[start];
			int end = start + 1;
			while (end < VOLUME && cells[end] == paint) {
				end++;
			}
			int rank = 0;
			if (Paint.isPainted(paint)) {
				rank = ranks.get(paint);
				if (rank == 0) {
					palette.add(paint);
					rank = palette.size();
					ranks.put(paint, rank);
				}
			}
			writeVarInt(runs, rank);
			writeVarInt(runs, end - start - 1);
			start = end;
		}
		return new Packed(palette.toIntArray(), runs.toByteArray());
	}

	private static void writeVarInt(ByteArrayList out, int value) {
		int rest = value;
		while ((rest & ~0x7F) != 0) {
			out.add((byte) (rest & 0x7F | 0x80));
			rest >>>= 7;
		}
		out.add((byte) rest);
	}

	/** Section d'une forme compacte ; {@link IllegalArgumentException} si elle est mal formée. Les valeurs inconnues sont assainies. */
	public static PaintSection unpack(Packed packed) {
		int[] palette = packed.palette();
		byte[] runs = packed.runs();
		PaintSection section = new PaintSection();
		int cell = 0;
		int at = 0;
		while (cell < VOLUME) {
			int[] numbers = new int[2];
			for (int n = 0; n < 2; n++) {
				int shift = 0;
				byte next;
				do {
					if (at >= runs.length || shift > 14) {
						throw new IllegalArgumentException("suites de peinture tronquées ou mal formées (octet " + at + ")");
					}
					next = runs[at++];
					numbers[n] |= (next & 0x7F) << shift;
					shift += 7;
				} while (next < 0);
			}
			int length = numbers[1] + 1;
			if (numbers[0] > palette.length || length > VOLUME - cell) {
				throw new IllegalArgumentException("suite de peinture hors bornes (rang " + numbers[0] + ", longueur " + length + ")");
			}
			int paint = numbers[0] == 0 ? Paint.NONE : Paint.sanitize(palette[numbers[0] - 1]);
			if (Paint.isPainted(paint)) {
				Arrays.fill(section.cells, cell, cell + length, paint);
				section.count += length;
			}
			cell += length;
		}
		if (at != runs.length) {
			throw new IllegalArgumentException("octets en trop après les suites de peinture (" + (runs.length - at) + ")");
		}
		return section;
	}

	public void write(FriendlyByteBuf buf) {
		Packed packed = pack();
		buf.writeVarInt(packed.palette().length);
		for (int paint : packed.palette()) {
			buf.writeInt(paint);
		}
		buf.writeByteArray(packed.runs());
	}

	/** Octets écrits par {@link #write}. */
	public int networkSize() {
		Packed packed = pack();
		return VarInt.getByteSize(packed.palette().length) + Integer.BYTES * packed.palette().length + VarInt.getByteSize(packed.runs().length)
			+ packed.runs().length;
	}

	public static PaintSection read(FriendlyByteBuf buf) {
		int colors = buf.readVarInt();
		if (colors < 0 || colors > VOLUME || colors > buf.readableBytes() / Integer.BYTES) {
			throw new DecoderException("Nombre de peintures invalide : " + colors);
		}
		int[] palette = new int[colors];
		for (int i = 0; i < colors; i++) {
			palette[i] = buf.readInt();
		}
		try {
			return unpack(new Packed(palette, buf.readByteArray(VOLUME * 4)));
		} catch (IllegalArgumentException e) {
			throw new DecoderException(e.getMessage(), e);
		}
	}
}
