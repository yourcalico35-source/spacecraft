package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Noms des fichiers de la bibliothèque des plans (bibliothèque globale, 2026-10-29) : nettoyage des noms de plans (séparateurs,
 * {@code ..}, caractères interdits sous Windows, noms réservés, points et espaces de fin, caractères invisibles, longueur),
 * doublons, et refus de tout chemin qui sortirait du dossier.
 */
class BlueprintFileNamesTest {
	@TempDir
	Path folder;

	@Test
	void keepsReadableNames() {
		assertEquals("Mon vaisseau", BlueprintFileNames.stem("Mon vaisseau"));
		assertEquals("Frégate éclair", BlueprintFileNames.stem("Frégate éclair"));
		assertEquals("Chasseur Mk.2", BlueprintFileNames.stem("Chasseur Mk.2"));
		assertEquals("🚀 Fusée", BlueprintFileNames.stem("🚀 Fusée"));
	}

	@Test
	void removesSeparatorsAndParentReferences() {
		assertEquals("_.._evil", BlueprintFileNames.stem("../../evil"));
		assertEquals("_.._evil", BlueprintFileNames.stem("..\\..\\evil"));
		assertEquals("_etc_passwd", BlueprintFileNames.stem("/etc/passwd"));
		assertEquals("C__Windows_x", BlueprintFileNames.stem("C:\\Windows\\x"));
		assertEquals(BlueprintFileNames.FALLBACK, BlueprintFileNames.stem(".."));
		assertEquals(BlueprintFileNames.FALLBACK, BlueprintFileNames.stem("."));
		assertEquals("cache", BlueprintFileNames.stem(".cache"));
	}

	@Test
	void replacesCharactersForbiddenOnWindows() {
		assertEquals("a_b_c_d_e_f_g_h_i", BlueprintFileNames.stem("a<b>c:d\"e/f\\g|h?i"));
		assertEquals("x_y", BlueprintFileNames.stem("x*y"));
		assertEquals("tab sep", BlueprintFileNames.stem("tab\tsep"));
		assertEquals("ctl_x", BlueprintFileNames.stem("ctl\u0001x"));
	}

	@Test
	void disarmsReservedDeviceNames() {
		assertEquals("_CON", BlueprintFileNames.stem("CON"));
		assertEquals("_con", BlueprintFileNames.stem("con"));
		assertEquals("_nul.txt", BlueprintFileNames.stem("nul.txt"));
		assertEquals("_COM1", BlueprintFileNames.stem("COM1"));
		assertEquals("_Lpt9", BlueprintFileNames.stem("Lpt9 "));
		assertEquals("_AUX .x", BlueprintFileNames.stem("AUX .x"));
		assertEquals("CONSOLE", BlueprintFileNames.stem("CONSOLE"));
		assertEquals("COM10", BlueprintFileNames.stem("COM10"));
		assertTrue(BlueprintFileNames.isReserved("PRN"));
		assertTrue(BlueprintFileNames.isReserved("com³"));
		assertFalse(BlueprintFileNames.isReserved("Contrebande"));
	}

	@Test
	void trimsDotsAndSpacesAndInvisibleCharacters() {
		assertEquals("Vaisseau", BlueprintFileNames.stem("  Vaisseau...  "));
		assertEquals(BlueprintFileNames.FALLBACK, BlueprintFileNames.stem("  ...  "));
		assertEquals(BlueprintFileNames.FALLBACK, BlueprintFileNames.stem(""));
		assertEquals(BlueprintFileNames.FALLBACK, BlueprintFileNames.stem(null));
		// Contrôle bidirectionnel (« evil‮exe.nbt » s'afficherait « evilnbt.exe ») et chasse nulle : retirés.
		assertEquals("evilexe", BlueprintFileNames.stem("evil\u202Eexe"));
		assertEquals("ab", BlueprintFileNames.stem("a\u200Bb"));
		assertEquals("a b", BlueprintFileNames.stem("a\u00A0\u00A0 b"));
	}

	@Test
	void boundsLength() {
		String stem = BlueprintFileNames.stem("x".repeat(200));
		assertEquals(BlueprintFileNames.STEM_MAX, stem.length());
		String emoji = BlueprintFileNames.stem("🚀".repeat(100));
		assertEquals(BlueprintFileNames.STEM_MAX, emoji.codePointCount(0, emoji.length()));
		// Blancs ramenés à une espace ; une coupe qui tombe sur une espace ne la garde pas en fin de nom.
		assertEquals("a b", BlueprintFileNames.stem("a" + " ".repeat(BlueprintFileNames.STEM_MAX) + "b"));
		assertEquals("y".repeat(BlueprintFileNames.STEM_MAX - 1), BlueprintFileNames.stem("y".repeat(BlueprintFileNames.STEM_MAX - 1) + " z"));
	}

	@Test
	void numbersDuplicates() {
		assertEquals("Plan.nbt", BlueprintFileNames.fileName("Plan", 1));
		assertEquals("Plan (2).nbt", BlueprintFileNames.fileName("Plan", 2));
		assertEquals("Plan (2)", BlueprintFileNames.stemOf("Plan (2).nbt"));
		assertTrue(BlueprintFileNames.isPlanFile("Plan.NBT"));
		assertFalse(BlueprintFileNames.isPlanFile(".nbt"));
		assertFalse(BlueprintFileNames.isPlanFile(".cache.nbt"));
		assertFalse(BlueprintFileNames.isPlanFile("Plan.nbt.tmp"));
		assertEquals(BlueprintFileNames.key("ÉCLAIR.nbt"), BlueprintFileNames.key("éclair.nbt"));
		// Formes décomposée et composée du même nom : même clé.
		assertEquals(BlueprintFileNames.key("e\u0301clair.nbt"), BlueprintFileNames.key("\u00E9clair.nbt"));
	}

	@Test
	void resolvesOnlyInsideTheFolder() throws IOException {
		Path inside = BlueprintFileNames.resolveInside(folder, "Mon vaisseau (2).nbt");
		assertEquals(folder.toAbsolutePath().normalize(), inside.getParent());
		for (String bad : new String[] {"../x.nbt", "..", ".", "a/b.nbt", "a\\b.nbt", "C:x.nbt", "", "x\0.nbt",
			folder.getRoot().resolve("x.nbt").toString()}) {
			assertThrows(IOException.class, () -> BlueprintFileNames.resolveInside(folder, bad), "refusé : " + bad);
		}
	}

	@Test
	void everySanitizedNameResolvesInside() throws IOException {
		String[] hostile = {"../../x", "..\\..\\y", "/abs", "C:\\abs", "CON", "aux.nbt", "  . . ", "a:b", "\u202E", "x".repeat(300), "<>|?*\"",
			"\\\\server\\share\\x", "~", "-"};
		for (String name : hostile) {
			String fileName = BlueprintFileNames.fileName(BlueprintFileNames.stem(name), 1);
			Path file = BlueprintFileNames.resolveInside(folder, fileName);
			Files.writeString(file, "ok");
			assertTrue(Files.isRegularFile(file), name);
			assertEquals(folder.toAbsolutePath().normalize(), file.getParent(), name);
			Files.delete(file);
		}
	}
}
