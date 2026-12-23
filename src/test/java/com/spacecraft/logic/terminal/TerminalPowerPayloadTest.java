package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.network.payload.TerminalPowerPayload;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.stream.LongStream;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import org.junit.jupiter.api.Test;

/**
 * Limite de puissance réglée au terminal ({@link TerminalPowerPayload}) : aller-retour du codec (valeur et écart négatif), tampon
 * entièrement lu, même plafond d'identifiants que le lot de groupes.
 */
class TerminalPowerPayloadTest {
	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	@Test
	void codecRoundTrip() {
		RegistryFriendlyByteBuf buf = buffer();
		for (TerminalPowerPayload payload : List.of(new TerminalPowerPayload(7, List.of(-7L, 0x5EEDL, Long.MAX_VALUE), false, 70),
			new TerminalPowerPayload(300, LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS).boxed().toList(), true, -10))) {
			TerminalPowerPayload.CODEC.encode(buf, payload);
			assertEquals(payload, TerminalPowerPayload.CODEC.decode(buf));
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
		}

		// Un identifiant de trop : refusé à l'écriture, et à la lecture d'un paquet forgé.
		List<Long> tooMany = LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS + 1).boxed().toList();
		assertThrows(RuntimeException.class, () -> TerminalPowerPayload.CODEC.encode(buffer(), new TerminalPowerPayload(7, tooMany, false, 70)));
		RegistryFriendlyByteBuf forged = buffer();
		forged.writeVarInt(7);
		forged.writeVarInt(tooMany.size());
		tooMany.forEach(forged::writeLong);
		forged.writeBoolean(false);
		forged.writeInt(70);
		assertThrows(RuntimeException.class, () -> TerminalPowerPayload.CODEC.decode(forged));
	}
}
