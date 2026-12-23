package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Identifiants dérivés ({@link BlueprintIds}) : copie protégée de l'hôtel des ventes (P9_DESIGN §9.9) déterministe, de version 8
 * et de variante RFC 4122, distincte de sa source et d'un identifiant d'envoi calculé sur la même entrée.
 */
class BlueprintIdsTest {
	private static final UUID SOURCE = UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e");

	@Test
	void protectedIdIsDeterministicVersion8Variant2() {
		UUID copy = BlueprintIds.protectedId(SOURCE);
		assertEquals(copy, BlueprintIds.protectedId(new UUID(SOURCE.getMostSignificantBits(), SOURCE.getLeastSignificantBits())),
			"la même source donne toujours la même copie");
		assertEquals(8, copy.version());
		assertEquals(2, copy.variant());
		assertTrue(BlueprintIds.isUploadId(copy), "forme v8 : isUploadId répond vrai aussi (documenté)");
		// Valeur figée (calculée à part : SHA-256 de "spacecraft:protected" ‖ msb ‖ lsb) : un changement du calcul changerait
		// l'identifiant des copies déjà vendues.
		assertEquals(UUID.fromString("e2ef6488-2953-8d5b-991f-90b220b8fba1"), copy);
	}

	@Test
	void protectedIdDiffersFromItsSourceAndFromUploadIds() {
		UUID copy = BlueprintIds.protectedId(SOURCE);
		assertNotEquals(SOURCE, copy);
		byte[] sourceBytes = ByteBuffer.allocate(16).putLong(SOURCE.getMostSignificantBits()).putLong(SOURCE.getLeastSignificantBits()).array();
		assertNotEquals(BlueprintIds.uploadId(SOURCE, new byte[0]), copy, "domaines différents pour la même entrée");
		assertNotEquals(BlueprintIds.uploadId(SOURCE, sourceBytes), copy);
		assertNotEquals(BlueprintIds.protectedId(copy), copy, "protéger une copie donnerait une autre copie (l'API ne le fait pas)");
	}

	@Test
	void distinctSourcesGiveDistinctCopies() {
		Set<UUID> copies = new HashSet<>();
		for (int i = 0; i < 1_000; i++) {
			assertTrue(copies.add(BlueprintIds.protectedId(new UUID(i, -i))));
		}
	}
}
