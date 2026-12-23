package com.spacecraft.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

/** Règles d'armes du monde : tir ami vrai par défaut, et ce que devient un fichier écrit avec l'ancien défaut (faux). */
class WeaponRulesCodecTest {
	@Test
	void friendlyFireIsOnByDefault() {
		assertTrue(WeaponSettings.Rules.DEFAULTS.friendlyFire());
		assertTrue(WeaponSettings.friendlyFire);
	}

	@Test
	void aValueEqualToTheDefaultIsNotWrittenSoOldWorldsSwitchOn() {
		// Ancien défaut (faux) : un monde qui le gardait n'a pas écrit le champ, il relit le nouveau défaut.
		JsonObject oldFile = JsonParser.parseString("{\"mode\": \"auto\"}").getAsJsonObject();
		assertTrue(WeaponSettings.Rules.CODEC.parse(JsonOps.INSTANCE, oldFile).getOrThrow().friendlyFire(),
			"champ absent : le nouveau défaut (vrai)");
		// Une valeur égale au défaut est omise à l'écriture : faux (désormais hors défaut) est écrit, vrai non.
		JsonObject writtenOn = WeaponSettings.Rules.CODEC.encodeStart(JsonOps.INSTANCE, WeaponSettings.Rules.DEFAULTS).getOrThrow().getAsJsonObject();
		assertFalse(writtenOn.has("friendly_fire"), "vrai = défaut : champ omis");
		JsonObject writtenOff = WeaponSettings.Rules.CODEC.encodeStart(JsonOps.INSTANCE, WeaponSettings.Rules.DEFAULTS.with("friendly_fire", false))
			.getOrThrow().getAsJsonObject();
		assertTrue(writtenOff.has("friendly_fire") && !writtenOff.get("friendly_fire").getAsBoolean(), "faux écrit explicitement");
		// Relu : un faux explicite reste faux.
		assertFalse(WeaponSettings.Rules.CODEC.parse(JsonOps.INSTANCE, writtenOff).getOrThrow().friendlyFire());
		assertEquals(WeaponSettings.Rules.DEFAULTS, WeaponSettings.Rules.CODEC.parse(JsonOps.INSTANCE, writtenOn).getOrThrow());
	}
}
