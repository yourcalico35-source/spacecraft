package com.spacecraft.logic.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Configuration générique (P9_DESIGN §4.4, étape S3) : types et bornes des champs (refus, jamais de rabattement), pas
 * des nombres, choix entiers, textes et listes bornés, identifiants réservés aux champs communs, codecs NBT et réseau des
 * valeurs et du schéma.
 */
class ConfigSchemaTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void typesAndBounds() {
		ConfigField number = ConfigField.number(16, "k", 1.0, 3600.0, 0.5);
		assertEquals(Optional.of(new ConfigValue.Num(2.5)), number.normalize(new ConfigValue.Num(2.6)), "ramené au pas");
		assertEquals(Optional.empty(), number.normalize(new ConfigValue.Num(0.5)), "sous le minimum : refusé");
		assertEquals(Optional.empty(), number.normalize(new ConfigValue.Num(4000.0)), "au-dessus du maximum : refusé");
		assertEquals(0.0, new ConfigValue.Num(Double.NaN).value(), "NaN devient 0");
		assertEquals(Optional.empty(), number.normalize(new ConfigValue.Num(Double.POSITIVE_INFINITY)));
		assertEquals(Optional.empty(), number.normalize(new ConfigValue.Bool(true)), "mauvais type");

		ConfigField bool = ConfigField.bool(17, "b");
		assertEquals(Optional.of(new ConfigValue.Bool(false)), bool.normalize(new ConfigValue.Bool(false)));
		assertEquals(Optional.empty(), bool.normalize(new ConfigValue.Num(1.0)));

		ConfigField choice = ConfigField.choice(18, "c", List.of("a", "b", "c"));
		assertEquals(Optional.of(new ConfigValue.Num(2.0)), choice.normalize(new ConfigValue.Num(2.0)));
		assertEquals(Optional.empty(), choice.normalize(new ConfigValue.Num(1.5)), "choix non entier");
		assertEquals(Optional.empty(), choice.normalize(new ConfigValue.Num(3.0)), "choix hors des options");

		ConfigField text = ConfigField.text(19, "t", 8);
		assertEquals(Optional.of(new ConfigValue.Text("abc")), text.normalize(new ConfigValue.Text(" a§bc ")), "filtré");
		assertEquals(Optional.empty(), text.normalize(new ConfigValue.Text("123456789")), "trop long");
		assertEquals(ConfigValue.MAX_TEXT, new ConfigValue.Text("z".repeat(500)).value().length(), "texte borné à la construction");

		ConfigField ints = ConfigField.ints(20, "i", 1, 32);
		assertEquals(Optional.of(new ConfigValue.Ints(new int[] {1, 32, 5})), ints.normalize(new ConfigValue.Ints(new int[] {1, 32, 5})));
		assertEquals(Optional.empty(), ints.normalize(new ConfigValue.Ints(new int[] {1, 33})), "élément hors bornes");
		assertEquals(ConfigValue.MAX_INTS, new ConfigValue.Ints(new int[20]).values().length, "liste bornée");
	}

	@Test
	void schemaRules() {
		ConfigSchema schema = ConfigSchema.of(ConfigField.bool(16, "a"), ConfigField.number(17, "b", 0.0, 10.0, 0.0));
		assertEquals(Optional.empty(), schema.validate(99, new ConfigValue.Bool(true)), "champ inconnu");
		assertEquals(Optional.of(new ConfigValue.Num(7.25)), schema.validate(17, new ConfigValue.Num(7.25)), "pas nul : valeur libre");
		assertThrows(IllegalArgumentException.class, () -> ConfigSchema.of(ConfigField.bool(3, "réservé")));
		assertThrows(IllegalArgumentException.class, () -> ConfigSchema.of(ConfigField.bool(16, "a"), ConfigField.bool(16, "b")));
		assertThrows(IllegalArgumentException.class, () -> ConfigField.number(16, "x", 5.0, 1.0, 0.0));
		assertThrows(IllegalArgumentException.class, () -> ConfigField.choice(16, "x", List.of()));
	}

	@Test
	void commonFieldsAreReservedAndBounded() {
		for (ConfigField field : CommonConfig.FIELDS) {
			assertTrue(field.id() < ConfigSchema.FIRST_BLOCK_FIELD);
			assertTrue(CommonConfig.isCommon(field.id()));
		}
		assertEquals(Optional.empty(), CommonConfig.FIELDS.get(CommonConfig.NAME).normalize(new ConfigValue.Text("n".repeat(40))), "nom > 32 refusé");
		assertEquals(Optional.empty(), CommonConfig.FIELDS.get(CommonConfig.GROUP_ADD).normalize(new ConfigValue.Text("g".repeat(25))), "groupe > 24 refusé");
		assertEquals(Optional.empty(), CommonConfig.FIELDS.get(CommonConfig.ENABLED).normalize(new ConfigValue.Text("oui")), "mauvais type");
		assertTrue(!CommonConfig.isCommon(ConfigSchema.FIRST_BLOCK_FIELD));
	}

	@Test
	void valueCodecsRoundTrip() {
		List<ConfigValue> values = List.of(new ConfigValue.Bool(true), new ConfigValue.Num(-12.75), new ConfigValue.Text("Porte B"),
			new ConfigValue.Ints(new int[] {3, -1, 70000}));
		for (ConfigValue value : values) {
			Tag tag = ConfigValue.CODEC.encodeStart(NbtOps.INSTANCE, value).getOrThrow();
			assertEquals(value, ConfigValue.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow(), "NBT " + value);
			ByteBuf buf = Unpooled.buffer();
			ConfigValue.STREAM_CODEC.encode(buf, value);
			assertEquals(value, ConfigValue.STREAM_CODEC.decode(buf), "réseau " + value);
			assertEquals(0, buf.readableBytes());
		}
		ByteBuf bad = Unpooled.buffer();
		bad.writeByte(3);
		bad.writeByte(ConfigValue.MAX_INTS + 1);
		assertThrows(IllegalArgumentException.class, () -> ConfigValue.STREAM_CODEC.decode(bad), "liste trop longue refusée à la lecture");
	}

	@Test
	void schemaCodecRoundTrip() {
		ConfigSchema schema = ConfigSchema.of(ConfigField.choice(16, "mode", List.of("a", "b")), ConfigField.number(17, "delay", 1.0, 60.0, 1.0),
			ConfigField.text(18, "label", 16), ConfigField.number(19, "range", 16.0, 1000.0, 1.0, 10.0));
		Tag tag = ConfigSchema.CODEC.encodeStart(NbtOps.INSTANCE, schema).getOrThrow();
		assertEquals(schema, ConfigSchema.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow());
	}

	/**
	 * Boutons −/+ de l'écran générique (portée de la tourelle, 2026-10-22) : pas des boutons distinct du pas de normalisation,
	 * valeur posée sur un multiple du pas, Maj dix fois plus loin, bornes ; sans pas des boutons, celui du champ (ou un vingtième
	 * de l'étendue).
	 */
	@Test
	void buttonsNudgeOnTheirGrid() {
		ConfigField range = ConfigField.number(16, "range", 16.0, 1000.0, 1.0, 10.0);
		assertEquals(100.0, range.nudge(96.0, 1, false), "96 + : 100");
		assertEquals(90.0, range.nudge(96.0, -1, false), "96 − : 90");
		assertEquals(110.0, range.nudge(100.0, 1, false), "100 + : 110");
		assertEquals(200.0, range.nudge(100.0, 1, true), "Maj + : 100 m");
		assertEquals(1000.0, range.nudge(995.0, 1, true), "borné au maximum");
		assertEquals(16.0, range.nudge(20.0, -1, false), "borné au minimum");
		assertEquals(Optional.of(new ConfigValue.Num(250.0)), range.normalize(new ConfigValue.Num(250.4)), "saisie ramenée au mètre");
		assertEquals(Optional.of(new ConfigValue.Num(1000.0)), range.normalize(new ConfigValue.Num(1000.0)), "1 000 accepté");

		ConfigField delay = ConfigField.number(17, "delay", 0.05, 3600.0, 0.05);
		assertEquals(1.1, delay.nudge(1.05, 1, false), 1.0e-9, "pas du champ, sans dérive d'arrondi");
		assertEquals(1.0, delay.nudge(1.05, -1, false), 1.0e-9);
		assertEquals(0.05, delay.nudge(0.05, -1, false), 1.0e-9, "borné au minimum");
		ConfigField free = ConfigField.number(18, "free", 0.0, 10.0, 0.0);
		assertEquals(0.5, free.nudge(0.0, 1, false), 1.0e-9, "pas nul : un vingtième de l'étendue");
		assertThrows(IllegalArgumentException.class, () -> ConfigField.number(19, "x", 0.0, 1.0, 0.1, -1.0), "pas des boutons négatif");
	}
}
