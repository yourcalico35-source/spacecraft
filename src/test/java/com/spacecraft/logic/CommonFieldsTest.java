package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Champs communs des block entities (P9_DESIGN §4.1, étape S1, {@code SEBlockEntityFieldsTest}) : aller-retour du NBT,
 * clé {@code enabled} relue depuis un NBT d'avant le lot S (réacteur P6b), identifiant tiré une seule fois, noms et
 * groupes filtrés et bornés, valeurs vides non écrites.
 */
class CommonFieldsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static CompoundTag write(CommonFields fields) {
		TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		fields.write(output);
		return output.buildResult();
	}

	private static CommonFields read(CompoundTag tag) {
		CommonFields fields = new CommonFields();
		fields.read(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, tag));
		return fields;
	}

	@Test
	void roundTrip() {
		CommonFields fields = new CommonFields();
		UUID placer = UUID.fromString("12345678-0000-0000-0000-00000000abcd");
		fields.setEnabled(false);
		fields.setCustomName("  Réacteur §cprincipal  ");
		fields.addGroup("Énergie");
		fields.addGroup("Pont B");
		fields.ensureBlockId(() -> 0x1234_5678_9ABC_DEF0L);
		fields.setPlacer(placer, "Alice");

		CompoundTag tag = write(fields);
		CommonFields again = read(tag);
		assertFalse(again.enabled());
		assertEquals("Réacteur cprincipal", again.customName(), "mise en forme retirée, espaces rognés");
		assertEquals(List.of("Énergie", "Pont B"), again.groups());
		assertEquals(0x1234_5678_9ABC_DEF0L, again.blockId());
		assertEquals(placer, again.placer());
		assertEquals("Alice", again.placerName(), "nom du poseur relu (docs/OWNERSHIP.md)");
		assertEquals(tag, write(again), "écriture stable");
	}

	/** Nom du poseur (docs/OWNERSHIP.md) : effacé avec un autre poseur, borné, jamais écrit sans poseur. */
	@Test
	void placerNameFollowsPlacer() {
		CommonFields fields = new CommonFields();
		UUID alice = UUID.fromString("12345678-0000-0000-0000-00000000abcd");
		fields.setPlacer(alice, "Alice");
		fields.setPlacer(alice);
		assertEquals("Alice", fields.placerName(), "même poseur : nom gardé");
		fields.setPlacer(UUID.fromString("12345678-0000-0000-0000-00000000beef"));
		assertEquals("", fields.placerName(), "autre poseur : nom effacé");
		fields.setPlacer(alice, "x".repeat(100));
		assertEquals(CommonFields.PLACER_NAME_MAX, fields.placerName().length(), "nom borné");
		fields.setPlacer(null, "Alice");
		assertEquals("", fields.placerName(), "sans poseur, pas de nom");
		assertFalse(write(fields).contains(CommonFields.PLACER_NAME_KEY), "nom jamais écrit sans poseur");
	}

	/** NBT d'un réacteur P6b : {@code enabled} propre à la classe, même clé ; le reste absent prend les valeurs par défaut. */
	@Test
	void enabledReadFromPreviousFormat() {
		CompoundTag reactor = new CompoundTag();
		reactor.putDouble("fuel", 0.25);
		reactor.putBoolean("enabled", false);
		CommonFields fields = read(reactor);
		assertFalse(fields.enabled(), "arrêt relu sous la même clé");
		assertEquals("", fields.customName());
		assertTrue(fields.groups().isEmpty());
		assertEquals(0L, fields.blockId(), "identifiant non tiré à la lecture");
		assertNull(fields.placer());

		CommonFields fresh = read(new CompoundTag());
		assertTrue(fresh.enabled(), "en marche par défaut (NBT d'avant P6b sans la clé)");
	}

	@Test
	void emptyValuesAreNotWritten() {
		CompoundTag tag = write(new CommonFields());
		assertEquals(1, tag.size(), "seul enabled est toujours écrit : " + tag);
		assertTrue(tag.getBooleanOr(CommonFields.ENABLED_KEY, false));
	}

	@Test
	void blockIdDrawnOnce() {
		CommonFields fields = new CommonFields();
		long[] sequence = {0L, 0L, 42L, 99L};
		int[] next = {0};
		assertTrue(fields.ensureBlockId(() -> sequence[next[0]++]), "tiré la première fois");
		assertEquals(42L, fields.blockId(), "jamais nul : les tirages nuls sont refaits");
		assertFalse(fields.ensureBlockId(() -> 7L), "pas de second tirage");
		assertEquals(42L, fields.blockId());
		assertEquals(42L, read(write(fields)).blockId(), "relu tel quel");

		CommonFields a = new CommonFields();
		CommonFields b = new CommonFields();
		a.ensureBlockId();
		b.ensureBlockId();
		assertNotEquals(0L, a.blockId());
		assertNotEquals(a.blockId(), b.blockId(), "deux tirages aléatoires distincts");
	}

	@Test
	void namesAndGroupsAreBounded() {
		CommonFields fields = new CommonFields();
		fields.setCustomName("x".repeat(80));
		assertEquals(CommonFields.NAME_MAX, fields.customName().length());
		assertFalse(fields.addGroup("   "), "groupe vide refusé");
		assertTrue(fields.addGroup("y".repeat(40)));
		assertEquals(CommonFields.GROUP_NAME_MAX, fields.groups().getFirst().length());
		assertFalse(fields.addGroup("y".repeat(40)), "doublon refusé (après filtrage)");
		for (int i = 1; i < CommonFields.MAX_GROUPS; i++) {
			assertTrue(fields.addGroup("g" + i));
		}
		assertFalse(fields.addGroup("de trop"), "liste pleine");
		assertEquals(CommonFields.MAX_GROUPS, fields.groups().size());
		assertTrue(fields.removeGroup("g3"));
		assertFalse(fields.removeGroup("g3"));

		// NBT édité à la main : groupes invalides, doublons et surplus ignorés à la lecture.
		CompoundTag tag = new CompoundTag();
		ListTag list = new ListTag();
		for (String name : List.of("a", "", "a", "b", "c", "d", "e", "f", "g", "h", "i")) {
			list.add(StringTag.valueOf(name));
		}
		tag.put(CommonFields.GROUPS_KEY, list);
		assertEquals(List.of("a", "b", "c", "d", "e", "f", "g", "h"), read(tag).groups());
	}
}
