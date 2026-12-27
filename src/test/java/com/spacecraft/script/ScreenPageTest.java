package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.script.ScreenPage.Bar;
import com.spacecraft.script.ScreenPage.Color;
import com.spacecraft.script.ScreenPage.Line;
import com.spacecraft.script.ScreenPage.Text;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Page d'un écran : filtre et coupure du texte, rangées, octets, barres, égalité, immuabilité. */
class ScreenPageTest {
	private static Text text(String raw) {
		return new Text(raw, 1, Color.WHITE);
	}

	@Test
	void textIsFiltered() {
		assertEquals("cRouge", text("§cRouge").text(), "mise en forme retirée");
		assertEquals("abcd", text("a\u0000b\u001b\u007fc\r\u0085d\n").text(), "caractères de contrôle retirés");
		assertEquals("ab", text("a\u202e\u200b\u200d\ufeffb").text(), "caractères de format (sens d'écriture, invisibles) retirés");
		assertEquals("Fer 12", text("Fer\t12").text(), "une tabulation sépare toujours");
		assertEquals("  Fer : é à ç — 100 % ", text("  Fer : é à ç — 100 % ").text(), "ni accent ni espace perdus");
		assertEquals("", text("").text());
		// sub() peut couper un caractère en deux : une moitié seule ne s'encode pas en UTF-8.
		String rocket = "🚀";
		assertEquals("ab", text("a" + rocket.charAt(0) + "b" + rocket.charAt(1)).text());
		assertEquals("a🚀b", text("a🚀b").text());
	}

	@Test
	void longLinesAreCutBetweenCharacters() {
		String exact = "x".repeat(64);
		assertEquals(exact, text(exact).text(), "64 caractères : intacte");
		assertEquals("x".repeat(63) + "…", text("x".repeat(65)).text());
		assertEquals("x".repeat(63) + "…", text("x".repeat(256)).text());
		assertEquals(exact, text(exact + "§\u200b").text(), "les caractères filtrés ne comptent pas");
		// Caractères de deux, trois et quatre octets : 64 entiers, jamais une moitié.
		for (String character : List.of("é", "漢", "🚀")) {
			assertEquals(character.repeat(64), text(character.repeat(64)).text());
			Text cut = text(character.repeat(100));
			assertEquals(character.repeat(63) + "…", cut.text());
			assertEquals(cut.text(), new String(cut.text().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8), "UTF-8 valide");
			assertEquals(cut.text().getBytes(StandardCharsets.UTF_8).length, cut.bytes());
			assertEquals(cut, text(cut.text()), "filtrée de nouveau : inchangée");
		}
	}

	@Test
	void pageIsBounded() {
		assertEquals(18, new ScreenPage(Collections.nCopies(18, text("a"))).lines().size());
		assertThrows(IllegalArgumentException.class, () -> new ScreenPage(Collections.nCopies(19, text("a"))));
		assertEquals(6, new ScreenPage(Collections.nCopies(6, new Text("a", 3, Color.RED))).lines().size());
		assertThrows(IllegalArgumentException.class, () -> new ScreenPage(Collections.nCopies(7, new Text("a", 3, Color.RED))), "21 rangées");
		// 64 caractères de quatre octets : 256 octets la ligne, huit lignes au plus.
		Text wide = text("🚀".repeat(64));
		assertEquals(256, wide.bytes());
		assertEquals(8, new ScreenPage(Collections.nCopies(8, wide)).lines().size());
		assertThrows(IllegalArgumentException.class, () -> new ScreenPage(Collections.nCopies(9, wide)), "2 304 octets");
		assertThrows(IllegalArgumentException.class, () -> new Text("a", 0, Color.WHITE));
		assertThrows(IllegalArgumentException.class, () -> new Text("a", 4, Color.WHITE));
		assertThrows(IllegalArgumentException.class, () -> new Bar(0, 4, Color.WHITE));
	}

	@Test
	void builderCountsRowsBySizeAndRefusesWhatDoesNotFit() {
		ScreenPage.Builder page = new ScreenPage.Builder(8);
		page.size(3);
		assertTrue(page.add(text("a")) && page.add(text("b")), "6 rangées");
		assertFalse(page.add(text("c")), "9 rangées sur 8");
		page.size(2);
		page.color(Color.GREEN);
		assertTrue(page.add(Bar.of(0.5)), "les deux dernières");
		page.size(1);
		assertFalse(page.add(text("d")), "plein");
		assertEquals(new ScreenPage(List.of(new Text("a", 3, Color.WHITE), new Text("b", 3, Color.WHITE), new Bar(500, 2, Color.GREEN))), page.build());
		page.clear();
		assertEquals(new ScreenPage(List.of()), page.build());
		assertTrue(page.add(text("e")));
		assertEquals(new ScreenPage(List.of(text("e"))), page.build(), "taille et couleur du début");

		ScreenPage.Builder full = new ScreenPage.Builder(18);
		for (int i = 0; i < 8; i++) {
			assertTrue(full.add(text("🚀".repeat(64))));
		}
		assertFalse(full.add(text("a")), "2 048 octets atteints");
		assertTrue(full.add(text("")) && full.add(Bar.of(1.0)), "une ligne vide et une barre n'en prennent aucun");
		assertEquals(10, full.build().lines().size());
		assertEquals(18, fill(new ScreenPage.Builder(1_000)).lines().size(), "jamais plus de rangées que le plus grand écran");
	}

	private static ScreenPage fill(ScreenPage.Builder page) {
		while (page.add(text("a"))) {
			// Jusqu'au refus.
		}
		return page.build();
	}

	@Test
	void barsAreClampedAndRounded() {
		assertEquals(0, Bar.of(-3.0).level());
		assertEquals(1000, Bar.of(7.0).level());
		assertEquals(333, Bar.of(1.0 / 3.0).level());
		assertEquals(0, Bar.of(Double.NaN).level());
		assertEquals(Bar.of(0.5), Bar.of(0.5 + 1.0e-6), "un écart invisible ne change pas la page");
		assertEquals(1000, new Bar(5000, 1, Color.WHITE).level());
	}

	@Test
	void equalityAndImmutability() {
		assertEquals(text("a"), text("§a"), "même texte affiché");
		assertEquals(text("a").hashCode(), text("§a").hashCode());
		assertNotEquals(text("a"), text("b"));
		assertNotEquals(text("a"), new Text("a", 2, Color.WHITE));
		assertNotEquals(text("a"), new Text("a", 1, Color.RED));
		assertNotEquals(text(""), Bar.of(0.0));
		List<Line> lines = new ArrayList<>(List.of(text("a")));
		ScreenPage page = new ScreenPage(lines);
		assertEquals(page, new ScreenPage(List.of(text("a"))));
		lines.add(text("b"));
		assertEquals(1, page.lines().size(), "copie");
		assertThrows(UnsupportedOperationException.class, () -> page.lines().add(text("b")));
	}

	@Test
	void colorsAreFoundByExactName() {
		assertEquals("white, gray, red, orange, yellow, green, cyan, blue", Color.IDS);
		assertTrue(Color.IDS.length() <= ScriptError.MAX_ARG_LENGTH, "liste entière dans le message d'erreur");
		for (Color color : Color.values()) {
			assertEquals(color, Color.byId(color.id()));
		}
		assertNull(Color.byId("Green"));
		assertNull(Color.byId("pink"));
	}
}
