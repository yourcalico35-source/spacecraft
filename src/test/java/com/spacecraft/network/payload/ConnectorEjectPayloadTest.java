package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.Collections;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Annonce d'une éjection (P8_DESIGN §5.7 bis) : aller-retour, paquet court, et paquet refusé hors bornes. */
class ConnectorEjectPayloadTest {
	private static RegistryAccess registries;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
	}

	/** Paquet écrit octet par octet, sans les gardes de l'enregistrement. */
	private static RegistryFriendlyByteBuf raw(int kinds, List<Integer> ids, int pieces) {
		RegistryFriendlyByteBuf buf = buffer();
		buf.writeVarInt(0);
		buf.writeBlockPos(BlockPos.ZERO);
		buf.writeVarInt(kinds);
		ids.forEach(buf::writeVarInt);
		buf.writeVarInt(pieces);
		return buf;
	}

	@Test
	void roundTrip() {
		List<Item> most = List.of(Items.COBBLESTONE, Items.RAW_IRON, Items.DIAMOND_PICKAXE, Items.SHULKER_BOX);
		for (ConnectorEjectPayload eject : List.of(new ConnectorEjectPayload(ConnectorEjectPayload.WORLD, new BlockPos(-3, 70, 12), List.of(Items.DIRT), 1),
			new ConnectorEjectPayload(4_211, new BlockPos(1, -2, 3), most, ConnectorEjectPayload.MAX_PIECES))) {
			RegistryFriendlyByteBuf buf = buffer();
			ConnectorEjectPayload.CODEC.encode(buf, eject);
			assertTrue(buf.readableBytes() <= 24, "paquet court : " + buf.readableBytes() + " octets");
			assertEquals(eject, ConnectorEjectPayload.CODEC.decode(buf));
			assertEquals(0, buf.readableBytes());
		}
	}

	@Test
	void outOfBoundsIsRejected() {
		int dirt = BuiltInRegistries.ITEM.getId(Items.DIRT);
		int tooMany = ConnectorEjectPayload.MAX_KINDS + 1;
		assertEquals(1, ConnectorEjectPayload.CODEC.decode(raw(1, List.of(dirt), 1)).pieces(), "témoin");
		assertThrows(DecoderException.class, () -> ConnectorEjectPayload.CODEC.decode(raw(0, List.of(), 1)), "aucune sorte");
		assertThrows(DecoderException.class, () -> ConnectorEjectPayload.CODEC.decode(raw(tooMany, Collections.nCopies(tooMany, dirt), 1)), "trop de sortes");
		assertThrows(DecoderException.class, () -> ConnectorEjectPayload.CODEC.decode(raw(Integer.MAX_VALUE, List.of(), 1)), "taille énorme");
		for (int pieces : new int[] {0, -1, ConnectorEjectPayload.MAX_PIECES + 1, Integer.MAX_VALUE}) {
			assertThrows(DecoderException.class, () -> ConnectorEjectPayload.CODEC.decode(raw(1, List.of(dirt), pieces)), pieces + " objets");
		}
	}

	/** Le registre des objets rend l'air pour un numéro inconnu : rien à dessiner, pas d'erreur. */
	@Test
	void unknownItemReadsAsAir() {
		assertEquals(List.of(Items.AIR), ConnectorEjectPayload.CODEC.decode(raw(1, List.of(Integer.MAX_VALUE), 1)).kinds());
	}
}
