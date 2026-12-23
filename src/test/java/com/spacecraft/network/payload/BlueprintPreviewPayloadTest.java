package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Codecs de l'aperçu 3D des plans (P9_DESIGN §9.9) : {@link BlueprintPreviewShowPayload} avec et sans contenu (aller-retour,
 * paquet entièrement lu), nom tronqué, incohérences refusées (contenu absent pour OK, présent pour un autre statut, contenu d'un
 * autre plan, statut inconnu) ; {@link BlueprintPreviewHidePayload}.
 */
class BlueprintPreviewPayloadTest {
	private static BlueprintData plan;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		ShipBlockStorage ship = new ShipBlockStorage();
		ship.setBlockState(0, 64, 0, Blocks.IRON_BLOCK.defaultBlockState());
		ship.setBlockState(1, 64, 0, Blocks.GLASS.defaultBlockState());
		ship.setBlockState(1, 65, 0, Blocks.STONE.defaultBlockState());
		plan = BlueprintData.capture(UUID.randomUUID(), "Corvette", UUID.randomUUID(), "Testeur", 1234L, ship, state -> false);
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	private static BlueprintPreviewShowPayload roundTrip(BlueprintPreviewShowPayload payload) {
		RegistryFriendlyByteBuf buf = buffer();
		BlueprintPreviewShowPayload.CODEC.encode(buf, payload);
		BlueprintPreviewShowPayload read = BlueprintPreviewShowPayload.CODEC.decode(buf);
		assertEquals(0, buf.readableBytes(), "paquet entièrement lu");
		return read;
	}

	@Test
	void showWithContents() {
		BlueprintPreviewShowPayload read = roundTrip(BlueprintPreviewShowPayload.ok(7, plan));
		assertEquals(7, read.containerId());
		assertEquals(plan.id(), read.planId());
		assertEquals("Corvette", read.name());
		assertEquals(3, read.blocks());
		assertEquals(BlueprintPreviewShowPayload.Status.OK, read.status());
		BlueprintData contents = read.contents();
		assertNotNull(contents);
		assertEquals(plan.id(), contents.id());
		assertEquals(plan.blockCount(), contents.blockCount());
		plan.forEachBlock((x, y, z, state) -> assertEquals(state, contents.getBlockState(x, y, z)));
	}

	@Test
	void showWithoutContents() {
		for (BlueprintPreviewShowPayload.Status status : new BlueprintPreviewShowPayload.Status[] {BlueprintPreviewShowPayload.Status.NOT_FOUND,
			BlueprintPreviewShowPayload.Status.UNUSABLE, BlueprintPreviewShowPayload.Status.BUSY}) {
			UUID id = UUID.randomUUID();
			BlueprintPreviewShowPayload read = roundTrip(BlueprintPreviewShowPayload.unavailable(300, id, "Fantôme", 12, status));
			assertEquals(300, read.containerId());
			assertEquals(id, read.planId());
			assertEquals(status, read.status());
			assertNull(read.contents());
		}
		BlueprintPreviewShowPayload longName = BlueprintPreviewShowPayload.unavailable(1, UUID.randomUUID(), "x".repeat(500), -5,
			BlueprintPreviewShowPayload.Status.BUSY);
		assertEquals(BlueprintData.NAME_MAX, longName.name().length(), "nom tronqué");
		assertEquals(0, longName.blocks(), "nombre de blocs borné");
	}

	@Test
	void inconsistentPayloadsAreRefused() {
		assertThrows(IllegalArgumentException.class, () -> new BlueprintPreviewShowPayload(1, plan.id(), "a", 1, BlueprintPreviewShowPayload.Status.OK,
			null));
		assertThrows(IllegalArgumentException.class, () -> new BlueprintPreviewShowPayload(1, plan.id(), "a", 1,
			BlueprintPreviewShowPayload.Status.BUSY, plan));
		// Forgés à la main : statut OK sans contenu, statut inconnu, contenu d'un autre plan.
		RegistryFriendlyByteBuf noContents = header(BlueprintPreviewShowPayload.Status.OK.ordinal(), plan.id());
		noContents.writeBoolean(false);
		assertThrows(DecoderException.class, () -> BlueprintPreviewShowPayload.CODEC.decode(noContents));
		RegistryFriendlyByteBuf unknown = header(9, plan.id());
		unknown.writeBoolean(false);
		assertThrows(DecoderException.class, () -> BlueprintPreviewShowPayload.CODEC.decode(unknown));
		RegistryFriendlyByteBuf other = header(BlueprintPreviewShowPayload.Status.OK.ordinal(), UUID.randomUUID());
		other.writeBoolean(true);
		other.writeBytes(plan.networkBytes());
		assertThrows(DecoderException.class, () -> BlueprintPreviewShowPayload.CODEC.decode(other));
	}

	private static RegistryFriendlyByteBuf header(int status, UUID id) {
		RegistryFriendlyByteBuf buf = buffer();
		buf.writeVarInt(1);
		buf.writeUUID(id);
		buf.writeUtf("a");
		buf.writeVarInt(1);
		buf.writeByte(status);
		return buf;
	}

	@Test
	void hide() {
		RegistryFriendlyByteBuf buf = buffer();
		BlueprintPreviewHidePayload.CODEC.encode(buf, new BlueprintPreviewHidePayload(42));
		assertEquals(42, BlueprintPreviewHidePayload.CODEC.decode(buf).containerId());
		assertEquals(0, buf.readableBytes());
	}
}
