package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Paquets des sièges de commande (siège de pilotage, 2026-10-30) : déclenchement de la barre et gâchette d'un siège de la grille
 * du monde passent le fil à l'identique (identifiant de monture, position du siège en coordonnées du monde, négatives comprises).
 */
class PayloadSeatTest {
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
	void seatFireRoundTrips() {
		assertEquals(new SeatFirePayload(4021, true), roundTrip(SeatFirePayload.CODEC, new SeatFirePayload(4021, true)));
		assertEquals(new SeatFirePayload(7, false), roundTrip(SeatFirePayload.CODEC, new SeatFirePayload(7, false)));
	}

	@Test
	void toolbarTriggerCarriesWorldSeat() {
		ToolbarTriggerPayload world = new ToolbarTriggerPayload(123456, new BlockPos(-30000, -61, 29999), 8);
		assertEquals(world, roundTrip(ToolbarTriggerPayload.CODEC, world));
	}
}
