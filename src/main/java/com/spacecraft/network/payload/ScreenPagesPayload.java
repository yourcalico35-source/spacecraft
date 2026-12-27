package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.script.ScreenPage;
import io.netty.handler.codec.DecoderException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.VarInt;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers client (SCREENS_DESIGN §4) : pages d'écrans qui apparaissent, changent ou sortent de la portée du joueur
 * ({@code ScreenSync}). Clé : vaisseau ({@code shipId}, {@link #WORLD} dans le monde) et position de grille de la case principale.
 * Toute borne dépassée fait rejeter le paquet ; le texte est filtré une seconde fois par {@link ScreenPage.Text}.
 */
public record ScreenPagesPayload(List<Entry> entries) implements CustomPacketPayload {
	public static final int WORLD = -1;
	public static final int MAX_ENTRIES = 32;
	/** Premier octet d'une entrée : écran à oublier, sinon 1 + rang du bandeau. */
	private static final int REMOVED = 0;
	/** Octet d'une ligne : barre (bit 0), taille − 1 (bits 1 et 2), couleur (bits 3 à 5). */
	private static final int BAR = 1;
	/** Quatre octets UTF-8 au plus par caractère. */
	private static final int MAX_LINE_BYTES = 4 * ScreenPage.MAX_LINE_LENGTH;
	private static final ScreenPage.Color[] COLORS = ScreenPage.Color.values();
	public static final Type<ScreenPagesPayload> TYPE = new Type<>(SpaceCraft.id("screen_pages"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ScreenPagesPayload> CODEC = CustomPacketPayload.codec(ScreenPagesPayload::write,
		ScreenPagesPayload::read);

	/** Page d'un écran et son bandeau ; {@code page} null : l'écran n'a plus de page, ou n'est plus à portée. */
	public record Entry(int shipId, BlockPos pos, @Nullable ScreenPage page, ScreenNotice notice) {
		public static Entry removal(int shipId, BlockPos pos) {
			return new Entry(shipId, pos, null, ScreenNotice.NONE);
		}

		/** Octets de l'entrée dans le paquet. */
		public int bytes() {
			int bytes = VarInt.getByteSize(shipId + 1) + Long.BYTES + 1;
			if (page != null) {
				bytes += VarInt.getByteSize(page.lines().size());
				for (ScreenPage.Line line : page.lines()) {
					bytes += 1 + switch (line) {
						case ScreenPage.Text text -> VarInt.getByteSize(text.bytes()) + text.bytes();
						case ScreenPage.Bar bar -> VarInt.getByteSize(bar.level());
					};
				}
			}
			return bytes;
		}
	}

	public ScreenPagesPayload {
		entries = List.copyOf(entries);
		if (entries.size() > MAX_ENTRIES) {
			throw new IllegalArgumentException("trop d'écrans dans un paquet : " + entries.size());
		}
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeVarInt(entry.shipId() + 1);
			buf.writeBlockPos(entry.pos());
			ScreenPage page = entry.page();
			if (page == null) {
				buf.writeByte(REMOVED);
				continue;
			}
			buf.writeByte(1 + entry.notice().ordinal());
			buf.writeVarInt(page.lines().size());
			for (ScreenPage.Line line : page.lines()) {
				int style = line.size() - 1 << 1 | line.color().ordinal() << 3;
				switch (line) {
					case ScreenPage.Text text -> {
						buf.writeByte(style);
						buf.writeByteArray(text.text().getBytes(StandardCharsets.UTF_8));
					}
					case ScreenPage.Bar bar -> {
						buf.writeByte(style | BAR);
						buf.writeVarInt(bar.level());
					}
				}
			}
		}
	}

	private static ScreenPagesPayload read(RegistryFriendlyByteBuf buf) {
		int count = bounded(buf.readVarInt(), MAX_ENTRIES, "nombre d'écrans");
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int shipId = buf.readVarInt() - 1;
			BlockPos pos = buf.readBlockPos();
			int kind = buf.readUnsignedByte();
			if (kind == REMOVED) {
				entries.add(Entry.removal(shipId, pos));
				continue;
			}
			ScreenNotice notice = ScreenNotice.byIndex(kind - 1);
			if (notice == null) {
				throw new DecoderException("Bandeau d'écran inconnu : " + kind);
			}
			entries.add(new Entry(shipId, pos, readPage(buf), notice));
		}
		return new ScreenPagesPayload(entries);
	}

	private static ScreenPage readPage(RegistryFriendlyByteBuf buf) {
		int count = bounded(buf.readVarInt(), ScreenPage.MAX_ROWS, "nombre de lignes");
		List<ScreenPage.Line> lines = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int style = buf.readUnsignedByte();
			int size = (style >> 1 & 3) + 1;
			int color = style >> 3;
			if (size > ScreenPage.MAX_SIZE || color >= COLORS.length) {
				throw new DecoderException("Ligne d'écran invalide : " + style);
			}
			if ((style & BAR) != 0) {
				lines.add(new ScreenPage.Bar(bounded(buf.readVarInt(), ScreenPage.FULL_BAR, "niveau de barre"), size, COLORS[color]));
				continue;
			}
			byte[] bytes = new byte[bounded(buf.readVarInt(), MAX_LINE_BYTES, "octets de ligne")];
			buf.readBytes(bytes);
			String text = new String(bytes, StandardCharsets.UTF_8);
			bounded(text.codePointCount(0, text.length()), ScreenPage.MAX_LINE_LENGTH, "longueur de ligne");
			lines.add(new ScreenPage.Text(text, size, COLORS[color]));
		}
		try {
			return new ScreenPage(lines);
		} catch (IllegalArgumentException e) {
			throw new DecoderException(e.getMessage(), e);
		}
	}

	private static int bounded(int value, int max, String what) {
		if (value < 0 || value > max) {
			throw new DecoderException("Écran : " + what + " hors bornes (" + value + ")");
		}
		return value;
	}

	@Override
	public Type<ScreenPagesPayload> type() {
		return TYPE;
	}
}
