package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.spacecraft.logic.config.SettingsCopyService;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Report des réglages d'un bloc ({@link BlockSettingsPayload}, {@link BlockSettingsResultPayload}) : aller-retour des deux codecs
 * pour chaque opération et chaque issue, tampon entièrement lu ; opération ou issue inconnue (paquet forgé, autre version) rejetée à
 * la lecture.
 */
class BlockSettingsPayloadTest {
	/** Octet qui n'est le rang d'aucune opération ni d'aucune issue. */
	private static final int UNKNOWN = 0xFF;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY));
	}

	@Test
	void requestRoundTrip() {
		for (BlockSettingsPayload.Op op : BlockSettingsPayload.Op.values()) {
			for (int containerId : new int[] {0, 7, 300}) {
				RegistryFriendlyByteBuf buf = buffer();
				BlockSettingsPayload sent = new BlockSettingsPayload(containerId, op);
				BlockSettingsPayload.CODEC.encode(buf, sent);
				assertEquals(sent, BlockSettingsPayload.CODEC.decode(buf), "aller-retour de " + op);
				assertEquals(0, buf.readableBytes(), "tampon entièrement lu : " + op);
			}
		}
	}

	@Test
	void unknownRequestIsRejected() {
		for (int op : new int[] {BlockSettingsPayload.Op.values().length, UNKNOWN}) {
			RegistryFriendlyByteBuf forged = buffer();
			forged.writeVarInt(7);
			forged.writeByte(op);
			assertThrows(RuntimeException.class, () -> BlockSettingsPayload.CODEC.decode(forged), "opération " + op);
		}
	}

	@Test
	void resultRoundTrip() {
		for (BlockSettingsPayload.Op op : BlockSettingsPayload.Op.values()) {
			for (SettingsCopyService.Outcome outcome : SettingsCopyService.Outcome.values()) {
				// Un compte différent par rubrique : deux rubriques inversées se verraient.
				roundTrip(new BlockSettingsResultPayload(300, new SettingsCopyService.Result(op, outcome, 1, 200, 3, 40_000, 5),
					"spacecraft:wheel_suspension_1x1"));
			}
		}
		// Presse-papiers vide.
		roundTrip(new BlockSettingsResultPayload(1, new SettingsCopyService.Result(BlockSettingsPayload.Op.PASTE,
			SettingsCopyService.Outcome.NOTHING_COPIED, 0, 0, 0, 0, 0), ""));
	}

	private static void roundTrip(BlockSettingsResultPayload sent) {
		RegistryFriendlyByteBuf buf = buffer();
		BlockSettingsResultPayload.CODEC.encode(buf, sent);
		assertEquals(sent, BlockSettingsResultPayload.CODEC.decode(buf));
		assertEquals(0, buf.readableBytes(), "tampon entièrement lu : " + sent);
	}

	/** Octets 1 et 2 du résultat, après un numéro de menu d'un octet : l'opération, puis l'issue. */
	@Test
	void unknownResultIsRejected() {
		BlockSettingsResultPayload valid = new BlockSettingsResultPayload(7, new SettingsCopyService.Result(BlockSettingsPayload.Op.APPLY_ALL,
			SettingsCopyService.Outcome.DONE, 4, 0, 0, 0, 0), "");
		for (int index : new int[] {1, 2}) {
			RegistryFriendlyByteBuf forged = buffer();
			BlockSettingsResultPayload.CODEC.encode(forged, valid);
			forged.setByte(index, UNKNOWN);
			assertThrows(RuntimeException.class, () -> BlockSettingsResultPayload.CODEC.decode(forged), "octet " + index);
		}
	}
}
