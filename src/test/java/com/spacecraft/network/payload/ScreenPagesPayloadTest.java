package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.script.ScreenPage.Bar;
import com.spacecraft.script.ScreenPage.Color;
import com.spacecraft.script.ScreenPage.Text;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Pages d'écran envoyées au client : aller-retour, taille annoncée exacte, texte refiltré, et tout ce qui est hors bornes refusé. */
class ScreenPagesPayloadTest {
	private static final BlockPos POS = new BlockPos(-30_000_000, -64, 29_999_999);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
	}

	private static ScreenPagesPayload.Entry entry(int shipId, ScreenNotice notice, ScreenPage.Line... lines) {
		return new ScreenPagesPayload.Entry(shipId, POS, new ScreenPage(List.of(lines)), notice);
	}

	/** Toutes les tailles, couleurs et bandeaux, texte de un à quatre octets, page vide, retrait. */
	private static List<ScreenPagesPayload.Entry> samples() {
		List<ScreenPagesPayload.Entry> entries = new ArrayList<>();
		for (ScreenNotice notice : ScreenNotice.values()) {
			for (Color color : Color.values()) {
				entries.add(entry(ScreenPagesPayload.WORLD, notice, new Text("Fer : 12", 1, color), new Bar(0, 2, color), new Text("Énergie", 3, color)));
			}
		}
		entries.add(entry(Integer.MAX_VALUE - 1, ScreenNotice.NONE, new Text("漢🚀".repeat(32), 2, Color.WHITE), new Bar(127, 1, Color.RED),
			new Bar(128, 1, Color.RED), new Bar(ScreenPage.FULL_BAR, 3, Color.BLUE), new Text("", 1, Color.GRAY)));
		entries.add(entry(300, ScreenNotice.ERROR));
		entries.add(ScreenPagesPayload.Entry.removal(12, POS));
		entries.add(ScreenPagesPayload.Entry.removal(ScreenPagesPayload.WORLD, BlockPos.ZERO));
		return entries;
	}

	@Test
	void codecRoundTrip() {
		ScreenPagesPayload payload = new ScreenPagesPayload(samples());
		RegistryFriendlyByteBuf buf = buffer();
		ScreenPagesPayload.CODEC.encode(buf, payload);
		assertEquals(payload, ScreenPagesPayload.CODEC.decode(buf));
		assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
	}

	/** Le seau d'octets d'un joueur compte la taille annoncée : elle doit être la vraie. */
	@Test
	void announcedSizeIsExact() {
		for (ScreenPagesPayload.Entry entry : samples()) {
			RegistryFriendlyByteBuf buf = buffer();
			ScreenPagesPayload.CODEC.encode(buf, new ScreenPagesPayload(List.of(entry)));
			assertEquals(buf.readableBytes(), 1 + entry.bytes(), entry.toString());
		}
	}

	/** Paquet le plus lourd : 32 pages de 2 Kio, sous la limite d'un paquet du serveur (1 Mio). */
	@Test
	void worstPacketIsSmall() {
		ScreenPage page = new ScreenPage(Collections.nCopies(8, new Text("🚀".repeat(64), 1, Color.WHITE)));
		ScreenPagesPayload payload = new ScreenPagesPayload(Collections.nCopies(32, new ScreenPagesPayload.Entry(1, POS, page, ScreenNotice.NONE)));
		RegistryFriendlyByteBuf buf = buffer();
		ScreenPagesPayload.CODEC.encode(buf, payload);
		assertTrue(buf.readableBytes() < 70_000, "octets : " + buf.readableBytes());
		assertThrows(IllegalArgumentException.class, () -> new ScreenPagesPayload(Collections.nCopies(33, ScreenPagesPayload.Entry.removal(1, POS))));
	}

	private static ScreenPagesPayload forged(Consumer<RegistryFriendlyByteBuf> content) {
		RegistryFriendlyByteBuf buf = buffer();
		content.accept(buf);
		return ScreenPagesPayload.CODEC.decode(buf);
	}

	private static void refused(String what, Consumer<RegistryFriendlyByteBuf> content) {
		assertThrows(DecoderException.class, () -> forged(content), what);
	}

	/** Une page d'une entrée du monde, de {@code lines} lignes annoncées, dont le contenu est écrit par {@code content}. */
	private static Consumer<RegistryFriendlyByteBuf> page(int kind, int lines, Consumer<RegistryFriendlyByteBuf> content) {
		return buf -> {
			buf.writeVarInt(1);
			buf.writeVarInt(0);
			buf.writeBlockPos(POS);
			buf.writeByte(kind);
			buf.writeVarInt(lines);
			content.accept(buf);
		};
	}

	private static Consumer<RegistryFriendlyByteBuf> text(int style, String text) {
		return buf -> {
			buf.writeByte(style);
			buf.writeByteArray(text.getBytes(StandardCharsets.UTF_8));
		};
	}

	private static Consumer<RegistryFriendlyByteBuf> repeat(int count, Consumer<RegistryFriendlyByteBuf> line) {
		return buf -> {
			for (int i = 0; i < count; i++) {
				line.accept(buf);
			}
		};
	}

	@Test
	void outOfBoundsIsRefused() {
		refused("33 écrans", buf -> buf.writeVarInt(33));
		refused("nombre d'écrans négatif", buf -> buf.writeVarInt(-1));
		refused("bandeau inconnu", page(4, 0, buf -> {
		}));
		refused("19 lignes", page(1, 19, repeat(19, text(0, "a"))));
		refused("nombre de lignes négatif", page(1, -1, buf -> {
		}));
		refused("taille 4", page(1, 1, text(3 << 1, "a")));
		refused("couleur 8", page(1, 1, text(8 << 3, "a")));
		refused("bits en trop", page(1, 1, text(0x80, "a")));
		refused("65 caractères", page(1, 1, text(0, "a".repeat(65))));
		refused("257 octets", page(1, 1, text(0, "a".repeat(257))));
		refused("longueur négative", page(1, 1, buf -> {
			buf.writeByte(0);
			buf.writeVarInt(-1);
		}));
		refused("barre à 1 001", page(1, 1, buf -> {
			buf.writeByte(1);
			buf.writeVarInt(1_001);
		}));
		refused("barre négative", page(1, 1, buf -> {
			buf.writeByte(1);
			buf.writeVarInt(-1);
		}));
		refused("21 rangées", page(1, 7, repeat(7, text(2 << 1, "a"))));
		refused("2 304 octets", page(1, 9, repeat(9, text(0, "🚀".repeat(64)))));
	}

	@Test
	void receivedTextIsFilteredAgain() {
		ScreenPagesPayload payload = forged(page(1, 1, text(0, "§k\u202eBon\u0000jour\n")));
		assertEquals(new ScreenPage(List.of(new Text("kBonjour", 1, Color.WHITE))), payload.entries().getFirst().page());
	}
}
