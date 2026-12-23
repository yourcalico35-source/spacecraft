package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.terminal.TerminalHeader;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Bornes réseau de la revue finale de P9 (mineurs) : les décodeurs des tirs et des tourelles refusent un compte négatif ou
 * excessif (paquet rejeté, jamais lu en partie) ; l'en-tête du terminal coupe côté serveur un libellé trop long (un nom de
 * vaisseau posé par commande ne fait plus échouer l'envoi).
 */
class ReviewBoundsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	@Test
	void weaponFireCountIsBounded() {
		for (int count : new int[] {WeaponFirePayload.MAX_SHOTS + 1, -1, Integer.MAX_VALUE}) {
			RegistryFriendlyByteBuf buf = buffer();
			buf.writeVarInt(count);
			assertThrows(DecoderException.class, () -> WeaponFirePayload.CODEC.decode(buf), "compte " + count);
		}
		RegistryFriendlyByteBuf empty = buffer();
		empty.writeVarInt(0);
		assertTrue(WeaponFirePayload.CODEC.decode(empty).shots().isEmpty(), "compte nul : paquet vide");
	}

	@Test
	void turretStateCountIsBounded() {
		for (int count : new int[] {TurretStatePayload.MAX_ENTRIES + 1, -5}) {
			RegistryFriendlyByteBuf buf = buffer();
			buf.writeVarInt(count);
			assertThrows(DecoderException.class, () -> TurretStatePayload.CODEC.decode(buf), "compte " + count);
		}
	}

	@Test
	void terminalHeaderClipsLongLabels() {
		String longName = "S:" + "Ω".repeat(400);
		TerminalHeader header = new TerminalHeader(List.of(longName, "W:"), List.of("g".repeat(300)), false, Optional.empty(), -1);
		assertEquals(CommonFields.NAME_MAX * 4, header.members().getFirst().length(), "libellé coupé à la borne du paquet");
		assertEquals("W:", header.members().get(1));
		assertEquals(CommonFields.GROUP_NAME_MAX * 4, header.groups().getFirst().length());
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
		TerminalHeader.STREAM_CODEC.encode(buf, header);
		assertEquals(header, TerminalHeader.STREAM_CODEC.decode(buf), "aller-retour sans erreur d'encodage");
		assertEquals(0, buf.readableBytes());
	}
}
