package com.spacecraft.logic.program;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Codec;
import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.script.ScriptError;
import com.spacecraft.script.ScriptLimits;
import com.spacecraft.script.ScriptValue;
import io.netty.buffer.Unpooled;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Données du bloc programmable : variables persistantes, erreur et sortie (NBT, lecture tolérante et bornée), payload de
 * la source (8 000 caractères au plus, sous la limite d'un paquet client), bornes tirées des réglages.
 */
class ProgramCodecsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(Codec<T> codec, T value) {
		Tag tag = codec.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
		return codec.parse(NbtOps.INSTANCE, tag).getOrThrow();
	}

	@Test
	void persistedValuesRoundTrip() {
		Map<String, ScriptValue> values = new LinkedHashMap<>();
		values.put("compte", new ScriptValue.Num(42.5));
		values.put("actif", ScriptValue.TRUE);
		values.put("mode", new ScriptValue.Str("minage"));
		values.put("rien", ScriptValue.NIL);
		values.put("cargo", new ScriptValue.Ref(0x1234_5678_9ABCL, "Cargo"));
		Map<String, ScriptValue> back = roundTrip(ProgramCodecs.PERSISTED, values);
		assertEquals(values, back);
		assertEquals(List.copyOf(values.keySet()), List.copyOf(back.keySet()), "ordre gardé");
	}

	@Test
	void persistedReadIsTolerant() {
		ListTag list = new ListTag();
		list.add(entry("bon", "num", 1.0));
		list.add(entry("mauvais nom", "num", 2.0));
		list.add(entry("bon", "num", 3.0));
		CompoundTag longString = new CompoundTag();
		longString.putString("name", "long");
		CompoundTag value = new CompoundTag();
		value.putString("type", "str");
		value.putString("value", "x".repeat(1000));
		longString.put("value", value);
		list.add(longString);
		Map<String, ScriptValue> read = ProgramCodecs.PERSISTED.parse(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(new ScriptValue.Num(1.0), read.get("bon"), "premier gardé");
		assertTrue(!read.containsKey("mauvais nom"), "nom invalide ignoré");
		assertEquals(ScriptLimits.DEFAULT.maxString(), ((ScriptValue.Str) read.get("long")).value().length(), "chaîne ramenée à 256");
	}

	private static CompoundTag entry(String name, String type, double number) {
		CompoundTag tag = new CompoundTag();
		tag.putString("name", name);
		CompoundTag value = new CompoundTag();
		value.putString("type", type);
		value.putDouble("value", number);
		tag.put("value", value);
		return tag;
	}

	@Test
	void errorsAndOutputRoundTrip() {
		ScriptError error = new ScriptError(ScriptError.Kind.QUOTA, 12, 3, ScriptError.TOO_MANY_STEPS, 10_000);
		ScriptError back = roundTrip(ProgramCodecs.ERROR, error);
		assertEquals(error.kind(), back.kind());
		assertEquals(12, back.line());
		assertEquals(3, back.column());
		assertEquals(error.key(), back.key());
		assertEquals(List.of("10000"), back.args());
		List<String> lines = new java.util.ArrayList<>();
		for (int i = 0; i < 30; i++) {
			lines.add("ligne " + i);
		}
		List<String> output = roundTrip(ProgramCodecs.OUTPUT, lines);
		assertEquals(20, output.size(), "20 dernières lignes");
		assertEquals("ligne 29", output.getLast());
	}

	@Test
	void sourcePayloadFitsAClientPacket() {
		String source = "é".repeat(ProgramSourcePayload.MAX_CHARS);
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		ProgramSourcePayload.CODEC.encode(buf, new ProgramSourcePayload(7, source));
		assertTrue(buf.readableBytes() < 32_767, "paquet de " + buf.readableBytes() + " octets");
		ProgramSourcePayload back = ProgramSourcePayload.CODEC.decode(buf);
		assertEquals(7, back.containerId());
		assertEquals(source, back.source());
	}

	@Test
	void limitsFollowSettings() {
		int steps = ProgramSettings.stepsPerRun;
		try {
			ProgramSettings.stepsPerRun = 1234;
			assertEquals(1234, ProgramSettings.limits().stepsPerRun());
			assertEquals(ScriptLimits.DEFAULT.maxDepth(), ProgramSettings.limits().maxDepth());
		} finally {
			ProgramSettings.stepsPerRun = steps;
		}
		assertEquals(ScriptLimits.DEFAULT, ProgramSettings.limits(), "réglages par défaut = bornes du §10.2");
	}
}
