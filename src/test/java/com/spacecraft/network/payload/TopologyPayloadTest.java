package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Payloads de scission et de fusion (P8_DESIGN §10, lot C) : aller-retour, tampon entièrement lu, rotation hors bornes refusée.
 * Contenu complet avec l'origine des graines de modèle (lot G).
 */
class TopologyPayloadTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
			T decoded = codec.decode(buf);
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
			return decoded;
		} finally {
			buf.release();
		}
	}

	@Test
	void splitRoundTrip() {
		ShipSplitPayload sent = new ShipSplitPayload(12, 345678);
		assertEquals(sent, roundTrip(ShipSplitPayload.CODEC, sent));
	}

	@Test
	void mergeRoundTripForEveryRotation() {
		for (AxisRotation rotation : AxisRotation.ALL) {
			LocalMapping mapping = new LocalMapping(rotation, new BlockPos(-30000, 7, 1 << 20));
			ShipMergePayload sent = new ShipMergePayload(4, 9, mapping);
			ShipMergePayload received = roundTrip(ShipMergePayload.CODEC, sent);
			assertEquals(sent, received);
			assertEquals(mapping, received.mapping());
		}
	}

	@Test
	void invalidRotationIsRejected() {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			buf.writeVarInt(1);
			buf.writeVarInt(2);
			buf.writeByte(24);
			buf.writeInt(0);
			buf.writeInt(0);
			buf.writeInt(0);
			assertThrows(RuntimeException.class, () -> ShipMergePayload.CODEC.decode(buf));
		} finally {
			buf.release();
		}
	}

	@Test
	void contentsCarrySeedOrigin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(1, 2, 3), Blocks.STONE.defaultBlockState());
		storage.setBlockState(new BlockPos(-17, 0, 40), Blocks.GRASS_BLOCK.defaultBlockState());
		BlockPos seed = new BlockPos(-29_999_000, -61, 12_345_678);
		ShipContentsPayload sent = ShipContentsPayload.of(77, storage, seed);
		ShipContentsPayload received = roundTrip(ShipContentsPayload.CODEC, sent);
		assertEquals(77, received.entityId());
		assertEquals(seed, received.seedOrigin());
		assertArrayEquals(sent.blocks(), received.blocks());
		ShipBlockStorage decoded = received.decode();
		assertEquals(Blocks.STONE.defaultBlockState(), decoded.getBlockState(new BlockPos(1, 2, 3)));
		assertEquals(Blocks.GRASS_BLOCK.defaultBlockState(), decoded.getBlockState(new BlockPos(-17, 0, 40)));
		assertEquals(2, decoded.blockCount());
	}
}
