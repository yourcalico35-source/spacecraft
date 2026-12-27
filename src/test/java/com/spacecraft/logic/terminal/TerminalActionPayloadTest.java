package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.spacecraft.network.payload.TerminalActionPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.stream.LongStream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

/**
 * Action de plusieurs blocs choisis au terminal ({@link TerminalActionPayload}) : aller-retour du codec, tampon entièrement lu, même
 * plafond d'identifiants que le lot de groupes, identifiant d'action malformé refusé à la lecture.
 */
class TerminalActionPayloadTest {
	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	/** Paquet écrit à la main, sans les contrôles de l'écriture. */
	private static RegistryFriendlyByteBuf forged(List<Long> blockIds, String action) {
		RegistryFriendlyByteBuf buf = buffer();
		buf.writeVarInt(7);
		buf.writeVarInt(blockIds.size());
		blockIds.forEach(buf::writeLong);
		buf.writeUtf(action);
		return buf;
	}

	@Test
	void codecRoundTrip() {
		RegistryFriendlyByteBuf buf = buffer();
		for (TerminalActionPayload payload : List.of(new TerminalActionPayload(7, List.of(-7L, 0x5EEDL, Long.MAX_VALUE), "off"),
			new TerminalActionPayload(300, LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS).boxed().toList(), "lock_toggle"))) {
			TerminalActionPayload.CODEC.encode(buf, payload);
			assertEquals(payload, TerminalActionPayload.CODEC.decode(buf));
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
		}
	}

	@Test
	void forgedPacketsAreRejected() {
		assertEquals(new TerminalActionPayload(7, List.of(1L), "off"), TerminalActionPayload.CODEC.decode(forged(List.of(1L), "off")));
		List<Long> tooMany = LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS + 1).boxed().toList();
		assertThrows(RuntimeException.class, () -> TerminalActionPayload.CODEC.encode(buffer(), new TerminalActionPayload(7, tooMany, "off")));
		assertThrows(RuntimeException.class, () -> TerminalActionPayload.CODEC.decode(forged(tooMany, "off")), "un identifiant de trop");
		assertThrows(RuntimeException.class, () -> TerminalActionPayload.CODEC.decode(forged(List.of(1L), "Off !")), "identifiant d'action malformé");
	}
}
