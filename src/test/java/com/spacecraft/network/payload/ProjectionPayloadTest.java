package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.blueprint.ProjectionLayers;
import com.spacecraft.ship.math.AxisRotation;
import io.netty.buffer.Unpooled;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Projection d'une grille d'un plan (P9_DESIGN §9.4, §9.12) : aller-retour, retrait, tampon entièrement lu. */
class ProjectionPayloadTest {
	private static final Identifier OVERWORLD = Identifier.withDefaultNamespace("overworld");

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static ProjectionPayload roundTrip(ProjectionPayload payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			ProjectionPayload.CODEC.encode(buf, payload);
			ProjectionPayload decoded = ProjectionPayload.CODEC.decode(buf);
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
			return decoded;
		} finally {
			buf.release();
		}
	}

	@Test
	void everyGridOfThePlanKeepsItsShip() {
		for (int part : new int[] {0, 1, 32}) {
			for (AxisRotation rotation : AxisRotation.ALL) {
				ProjectionPayload sent = new ProjectionPayload(12, new BlockPos(-3, 7, 40), part, OVERWORLD, false, new UUID(5L, 6L),
					part == 0 ? 12 : 987_654, new BlockPos(1, -2, 3), rotation.index(), new BlockPos(0, 5_000, -1),
					new ProjectionLayers(ProjectionLayers.Mode.UP_TO, 4), part == 0 ? 1 << 31 | 5 : 0, 123_456_789L);
				assertEquals(sent, roundTrip(sent));
			}
		}
	}

	@Test
	void removalCarriesOnlyItsKey() {
		for (int part : new int[] {0, 7}) {
			ProjectionPayload sent = ProjectionPayload.removal(ProjectionPayload.WORLD, new BlockPos(100, 64, -100), part, OVERWORLD, 42L);
			assertEquals(sent, roundTrip(sent));
		}
	}
}
