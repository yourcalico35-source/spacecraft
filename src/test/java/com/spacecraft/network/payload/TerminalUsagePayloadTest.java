package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalUsage;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.LongStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Énergie du terminal de grille ({@link TerminalUsagePayload}, 2026-12-22) : aller-retour du codec, tampon entièrement lu, listes
 * trop longues refusées, pire cas des bornes sous la taille déclarée, et différentiel des blocs entre deux envois.
 */
class TerminalUsagePayloadTest {
	/** Puissances de l'ordre du gigawatt : cinq octets chacune, au-delà de tout ce qu'un bloc tire. */
	private static final long LARGE_W = 4_000_000_000L;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
	}

	private static TerminalUsage.BlockUsage block(long id, long nowW, long maxW) {
		return new TerminalUsage.BlockUsage(id, nowW, maxW);
	}

	@Test
	void codecRoundTrip() {
		TerminalUsagePayload payload = new TerminalUsagePayload(7, true, true,
			List.of(new TerminalUsage.MemberPower(160_000, 200_000, 30_000, 0, 500_000, 1_000_000, 40_000, 80_000), TerminalUsage.MemberPower.NONE),
			List.of(new TerminalUsage.TypeUsage(0, Blocks.STONE, 12, 3, 4_500, 18_000), new TerminalUsage.TypeUsage(1, Blocks.DIRT, 1, 0, 0, 2_000)),
			List.of(block(-7L, 1_500, 1_500), block(Long.MAX_VALUE, 0, LARGE_W)), List.of(0x5EEDL, Long.MIN_VALUE));
		RegistryFriendlyByteBuf buf = buffer();
		TerminalUsagePayload.CODEC.encode(buf, payload);
		assertEquals(payload, TerminalUsagePayload.CODEC.decode(buf));
		assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
	}

	@Test
	void tooLongListsAreRefused() {
		TerminalUsage.MemberPower member = TerminalUsage.MemberPower.NONE;
		TerminalUsage.TypeUsage type = new TerminalUsage.TypeUsage(0, Blocks.STONE, 1, 1, 1, 1);
		refused(new TerminalUsagePayload(1, false, false, Collections.nCopies(TerminalHeader.MAX_MEMBERS + 1, member), List.of(), List.of(), List.of()));
		refused(new TerminalUsagePayload(1, false, false, List.of(), Collections.nCopies(TerminalUsagePayload.MAX_TYPES + 1, type), List.of(), List.of()));
		refused(new TerminalUsagePayload(1, false, false, List.of(), List.of(),
			Collections.nCopies(TerminalUsagePayload.MAX_BLOCKS + 1, block(1, 1, 1)), List.of()));
		refused(new TerminalUsagePayload(1, false, false, List.of(), List.of(), List.of(), Collections.nCopies(TerminalUsagePayload.MAX_BLOCKS + 1, 1L)));
		// Paquet forgé : refusé à la lecture, avant toute allocation.
		RegistryFriendlyByteBuf forged = buffer();
		forged.writeVarInt(1);
		forged.writeBoolean(false);
		forged.writeBoolean(false);
		forged.writeVarInt(TerminalHeader.MAX_MEMBERS + 1);
		assertThrows(RuntimeException.class, () -> TerminalUsagePayload.CODEC.decode(forged));
	}

	private static void refused(TerminalUsagePayload payload) {
		assertThrows(RuntimeException.class, () -> TerminalUsagePayload.CODEC.encode(buffer(), payload));
	}

	/** Toutes les listes pleines, valeurs d'un gigawatt : sous la taille déclarée à Fabric, qui couperait la connexion au-delà. */
	@Test
	void worstCaseFitsTheDeclaredSize() {
		Block last = BuiltInRegistries.BLOCK.byId(BuiltInRegistries.BLOCK.size() - 1);
		TerminalUsagePayload payload = new TerminalUsagePayload(Integer.MAX_VALUE, false, true,
			Collections.nCopies(TerminalHeader.MAX_MEMBERS, new TerminalUsage.MemberPower(LARGE_W, LARGE_W, LARGE_W, LARGE_W, LARGE_W, LARGE_W, LARGE_W,
				LARGE_W)),
			Collections.nCopies(TerminalUsagePayload.MAX_TYPES, new TerminalUsage.TypeUsage(TerminalHeader.MAX_MEMBERS - 1, last, 20_000, 20_000, LARGE_W,
				LARGE_W)),
			LongStream.range(0, TerminalUsagePayload.MAX_BLOCKS).mapToObj(id -> block(id, LARGE_W, LARGE_W)).toList(),
			LongStream.range(0, TerminalUsagePayload.MAX_BLOCKS).boxed().toList());
		RegistryFriendlyByteBuf buf = buffer();
		TerminalUsagePayload.CODEC.encode(buf, payload);
		assertTrue(buf.readableBytes() <= TerminalUsagePayload.MAX_SIZE, "pire cas : " + buf.readableBytes() + " octets");
	}

	@Test
	void changesHoldOnlyWhatDiffers() {
		TerminalUsage first = new TerminalUsage(false, List.of(TerminalUsage.MemberPower.NONE), List.of(), List.of(block(1, 10, 20), block(2, 0, 20),
			block(3, 5, 5)));
		TerminalUsagePayload opening = TerminalUsagePayload.changes(4, null, first);
		assertTrue(opening.full());
		assertEquals(first.blocks(), opening.upserts());
		assertTrue(opening.removed().isEmpty());

		// 1 inchangé, 2 change, 3 disparaît, 4 arrive.
		TerminalUsage second = new TerminalUsage(true, first.members(), List.of(new TerminalUsage.TypeUsage(0, Blocks.STONE, 1, 1, 7, 20)),
			new ArrayList<>(List.of(block(1, 10, 20), block(2, 7, 20), block(4, 1, 1))));
		TerminalUsagePayload changes = TerminalUsagePayload.changes(4, first, second);
		assertEquals(new TerminalUsagePayload(4, false, true, second.members(), second.types(), List.of(block(2, 7, 20), block(4, 1, 1)), List.of(3L)),
			changes);
	}
}
