package com.spacecraft.survival;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.mojang.serialization.JsonOps;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Instantané de la combinaison : le disque garde jauges et bascules ; le réseau transporte aussi l'état et l'acquittement. */
class SuitStateCodecTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static final SuitState STATE = new SuitState(0.42F, 73.5F, 12.25F, (byte) (SuitState.HELMET_CLOSED | SuitState.JETPACK_ON),
		(byte) (SuitState.ASPHYXIA | SuitState.IN_COCKPIT), 17);

	@Test
	void diskRoundTripKeepsGaugesAndTogglesOnly() {
		var json = SuitState.CODEC.encodeStart(JsonOps.INSTANCE, STATE).getOrThrow();
		SuitState read = SuitState.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(new SuitState(0.42F, 73.5F, 12.25F, STATE.toggles(), (byte) 0, 0), read, "état et acquittement non persistés");
	}

	@Test
	void networkRoundTripKeepsEverything() {
		RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		SuitState.STREAM_CODEC.encode(buffer, STATE);
		assertEquals(STATE, SuitState.STREAM_CODEC.decode(buffer));
	}

	@Test
	void fullSuitHasDampenersOnly() {
		SuitState full = SuitState.full();
		assertEquals(1.0F, full.energy());
		assertEquals(100.0F, full.oxygen());
		assertEquals(100.0F, full.hydrogen());
		assertEquals(SuitState.DAMPENERS_ON, full.toggles());
	}
}
