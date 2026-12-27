package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.CommonFields;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Lot de groupes du terminal ({@link TerminalGroupsPayload}) : aller-retour du codec, tampon entièrement lu, liste d'au plus
 * {@value TerminalGroupsPayload#MAX_BLOCKS} identifiants (au-delà : refusé à l'écriture comme à la lecture).
 */
class TerminalGroupsPayloadTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
	}

	@Test
	void codecRoundTrip() {
		RegistryFriendlyByteBuf buf = buffer();
		TerminalGroupsPayload add = new TerminalGroupsPayload(7, List.of(-7L, 0x5EEDL, Long.MAX_VALUE), true, "Foreuses");
		TerminalGroupsPayload.CODEC.encode(buf, add);
		assertEquals(add, TerminalGroupsPayload.CODEC.decode(buf));
		// Retrait, liste pleine.
		List<Long> ids = new ArrayList<>(LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS).boxed().toList());
		TerminalGroupsPayload remove = new TerminalGroupsPayload(300, ids, false, "Éclairage");
		TerminalGroupsPayload.CODEC.encode(buf, remove);
		TerminalGroupsPayload decoded = TerminalGroupsPayload.CODEC.decode(buf);
		assertEquals(remove, decoded);
		assertEquals(TerminalGroupsPayload.MAX_BLOCKS, decoded.blockIds().size());
		assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
		// Lot le plus gros, nom de groupe le plus long : tient dans un paquet du client (32 767 octets, au-delà il est coupé de force).
		RegistryFriendlyByteBuf largest = buffer();
		TerminalGroupsPayload.CODEC.encode(largest, new TerminalGroupsPayload(Integer.MAX_VALUE, ids, true, "€".repeat(CommonFields.GROUP_NAME_MAX)));
		assertTrue(largest.readableBytes() <= 32_767 - 64, "taille du lot : " + largest.readableBytes());
		// Le paquet garde sa propre liste.
		ids.clear();
		assertEquals(TerminalGroupsPayload.MAX_BLOCKS, remove.blockIds().size(), "liste copiée à la construction");

		// Un identifiant de trop : refusé à l'écriture, et à la lecture d'un paquet forgé (avant toute allocation).
		List<Long> tooMany = LongStream.rangeClosed(1, TerminalGroupsPayload.MAX_BLOCKS + 1).boxed().toList();
		assertThrows(RuntimeException.class, () -> TerminalGroupsPayload.CODEC.encode(buffer(), new TerminalGroupsPayload(7, tooMany, true, "Foreuses")));
		RegistryFriendlyByteBuf forged = buffer();
		forged.writeVarInt(7);
		forged.writeVarInt(tooMany.size());
		tooMany.forEach(forged::writeLong);
		forged.writeBoolean(true);
		forged.writeUtf("Foreuses");
		assertThrows(RuntimeException.class, () -> TerminalGroupsPayload.CODEC.decode(forged));
	}
}
