package com.spacecraft.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.CompatibilityFingerprint.BlockEntry;
import com.spacecraft.network.CompatibilityFingerprint.StateProperty;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * Empreinte de compatibilité (contrôle de version à la connexion) : déterministe, indépendante de l'ordre des registres et des
 * paquets, sensible à tout ce qui décale les identifiants d'états, change le protocole ou les canaux synchronisés.
 */
class CompatibilityFingerprintTest {
	private static final int PROTOCOL = 1;

	private static List<BlockEntry> blocks() {
		return List.of(
			new BlockEntry("spacecraft:light_armor_block", List.of()),
			new BlockEntry("spacecraft:solar_panel", List.of(
				new StateProperty("facing", List.of("north", "east", "south", "west", "up", "down")),
				new StateProperty("roll", List.of("0", "1", "2", "3")))),
			new BlockEntry("spacecraft:battery", List.of(new StateProperty("charge", List.of("0", "1", "2")))));
	}

	private static Map<String, List<String>> registries() {
		Map<String, List<String>> registries = new LinkedHashMap<>();
		registries.put("minecraft:block", List.of("spacecraft:light_armor_block", "spacecraft:solar_panel", "spacecraft:battery"));
		registries.put("minecraft:item", List.of("spacecraft:steel_plate", "spacecraft:battery"));
		registries.put("minecraft:sound_event", List.of("spacecraft:thruster.ion"));
		return registries;
	}

	private static List<String> payloads() {
		return List.of("play/clientbound spacecraft:ship_pose", "play/serverbound spacecraft:pilot_input",
			"configuration/clientbound spacecraft:version_check");
	}

	private static List<String> attachments() {
		return List.of("spacecraft:suit", "spacecraft:room_air", "spacecraft:body_orientation");
	}

	private static String fingerprint() {
		return CompatibilityFingerprint.compute(PROTOCOL, blocks(), registries(), payloads(), attachments());
	}

	@Test
	void deterministicAndWellFormed() {
		String first = fingerprint();
		assertEquals(first, fingerprint());
		assertTrue(VersionCheck.validFingerprint(first), first);
		assertEquals(VersionCheck.FINGERPRINT_LENGTH, first.length());
	}

	@Test
	void registryAndPayloadOrderDoNotMatter() {
		Map<String, List<String>> reversed = new LinkedHashMap<>();
		List<String> keys = new ArrayList<>(registries().keySet());
		for (int i = keys.size() - 1; i >= 0; i--) {
			List<String> ids = new ArrayList<>(registries().get(keys.get(i)));
			Collections.reverse(ids);
			reversed.put(keys.get(i), ids);
		}
		Set<String> payloads = new TreeSet<>(Comparator.reverseOrder());
		payloads.addAll(payloads());
		List<String> reversedAttachments = new ArrayList<>(attachments());
		Collections.reverse(reversedAttachments);
		assertEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), reversed, payloads, reversedAttachments));
		// Un registre sans entrée du mod ne compte pas.
		Map<String, List<String>> withEmpty = new LinkedHashMap<>(registries());
		withEmpty.put("minecraft:menu", List.of());
		assertEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), withEmpty, payloads(), attachments()));
	}

	@Test
	void changesWhenABlockGainsAPropertyValue() {
		List<BlockEntry> gained = new ArrayList<>(blocks());
		gained.set(2, new BlockEntry("spacecraft:battery", List.of(new StateProperty("charge", List.of("0", "1", "2", "3")))));
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, gained, registries(), payloads(), attachments()));

		// Une propriété nouvelle (le roulis des blocs), ou des valeurs réordonnées, décalent aussi les identifiants d'états.
		List<BlockEntry> newProperty = new ArrayList<>(blocks());
		newProperty.set(0, new BlockEntry("spacecraft:light_armor_block", List.of(new StateProperty("roll", List.of("0", "1")))));
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, newProperty, registries(), payloads(), attachments()));
		List<BlockEntry> reordered = new ArrayList<>(blocks());
		reordered.set(2, new BlockEntry("spacecraft:battery", List.of(new StateProperty("charge", List.of("2", "1", "0")))));
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, reordered, registries(), payloads(), attachments()));
	}

	@Test
	void changesWithTheBlockRegistrationOrder() {
		List<BlockEntry> swapped = new ArrayList<>(blocks());
		Collections.swap(swapped, 0, 2);
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, swapped, registries(), payloads(), attachments()));
	}

	@Test
	void changesWithTheProtocolVersion() {
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL + 1, blocks(), registries(), payloads(), attachments()));
	}

	@Test
	void changesWithARegistryEntryOrAPayload() {
		Map<String, List<String>> moreItems = new LinkedHashMap<>(registries());
		moreItems.put("minecraft:item", List.of("spacecraft:steel_plate", "spacecraft:battery", "spacecraft:motor"));
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), moreItems, payloads(), attachments()));

		List<String> morePayloads = new ArrayList<>(payloads());
		morePayloads.add("play/clientbound/large spacecraft:ship_contents");
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), registries(), morePayloads, attachments()));

		// Même id, autre sens : un autre paquet.
		List<String> otherFlow = List.of("play/serverbound spacecraft:ship_pose", "play/serverbound spacecraft:pilot_input",
			"configuration/clientbound spacecraft:version_check");
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), registries(), otherFlow, attachments()));
	}

	@Test
	void changesWithASyncedAttachment() {
		List<String> moreAttachments = new ArrayList<>(attachments());
		moreAttachments.add("spacecraft:jetpack_state");
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), registries(), payloads(), moreAttachments));
		assertNotEquals(fingerprint(), CompatibilityFingerprint.compute(PROTOCOL, blocks(), registries(), payloads(), List.of()));
		// Même chaîne dans une autre section : pas la même empreinte.
		assertNotEquals(CompatibilityFingerprint.compute(PROTOCOL, List.of(), Map.of(), List.of("spacecraft:x"), List.of()),
			CompatibilityFingerprint.compute(PROTOCOL, List.of(), Map.of(), List.of(), List.of("spacecraft:x")));
	}

	@Test
	void boundariesBetweenStringsAreUnambiguous() {
		List<BlockEntry> a = List.of(new BlockEntry("spacecraft:ab", List.of(new StateProperty("c", List.of("d")))));
		List<BlockEntry> b = List.of(new BlockEntry("spacecraft:a", List.of(new StateProperty("bc", List.of("d")))));
		assertNotEquals(CompatibilityFingerprint.compute(PROTOCOL, a, Map.of(), List.of(), List.of()),
			CompatibilityFingerprint.compute(PROTOCOL, b, Map.of(), List.of(), List.of()));
		List<BlockEntry> twoValues = List.of(new BlockEntry("spacecraft:x", List.of(new StateProperty("p", List.of("1", "2")))));
		List<BlockEntry> oneValue = List.of(new BlockEntry("spacecraft:x", List.of(new StateProperty("p", List.of("12")))));
		assertNotEquals(CompatibilityFingerprint.compute(PROTOCOL, twoValues, Map.of(), List.of(), List.of()),
			CompatibilityFingerprint.compute(PROTOCOL, oneValue, Map.of(), List.of(), List.of()));
	}
}
