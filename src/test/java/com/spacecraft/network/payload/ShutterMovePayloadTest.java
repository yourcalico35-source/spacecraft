package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Annonce d'une course de porte à caisson (docs/BLOCK_SOUNDS_DESIGN.md §7) : aller-retour, et paquet refusé hors bornes. */
class ShutterMovePayloadTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	private static RegistryFriendlyByteBuf raw(int target, int stepTicks) {
		RegistryFriendlyByteBuf buf = buffer();
		buf.writeVarInt(0);
		buf.writeBlockPos(BlockPos.ZERO);
		buf.writeVarInt(target);
		buf.writeVarInt(stepTicks);
		return buf;
	}

	@Test
	void roundTrip() {
		for (ShutterMovePayload move : new ShutterMovePayload[] {new ShutterMovePayload(ShutterMovePayload.WORLD, new BlockPos(-3, 70, 12), 16, 2),
			new ShutterMovePayload(4_211, new BlockPos(1, -2, 3), 0, 1),
			new ShutterMovePayload(0, BlockPos.ZERO, ShutterMovePayload.MAX_TARGET, ShutterMovePayload.MAX_STEP_TICKS)}) {
			RegistryFriendlyByteBuf buf = buffer();
			ShutterMovePayload.CODEC.encode(buf, move);
			assertEquals(move, ShutterMovePayload.CODEC.decode(buf));
			assertEquals(0, buf.readableBytes());
		}
	}

	@Test
	void outOfBoundsIsRejected() {
		int[][] wrong = {{-1, 2}, {ShutterMovePayload.MAX_TARGET + 1, 2}, {Integer.MAX_VALUE, 2}, {4, 0}, {4, -1}, {4, ShutterMovePayload.MAX_STEP_TICKS + 1}};
		for (int[] row : wrong) {
			assertThrows(DecoderException.class, () -> ShutterMovePayload.CODEC.decode(raw(row[0], row[1])), row[0] + " ; " + row[1]);
		}
	}
}
