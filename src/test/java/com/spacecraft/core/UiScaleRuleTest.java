package com.spacecraft.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.function.IntUnaryOperator;
import org.junit.jupiter.api.Test;

/** Échelle des interfaces du mod : choix lu, borne de la fenêtre, police Unicode, panneau trop grand, marges du HUD. */
class UiScaleRuleTest {
	/** Copie de {@code Window#calculateScale} (26.2, client seul) : 320 × 240 au moins, échelle paire en police Unicode. */
	private static IntUnaryOperator window(int width, int height, boolean unicode) {
		return choice -> {
			int scale = 1;
			while (scale != choice && scale < width && scale < height && width / (scale + 1) >= 320 && height / (scale + 1) >= 240) {
				scale++;
			}
			return unicode && scale % 2 != 0 ? scale + 1 : scale;
		};
	}

	@Test
	void absentOrInvalidChoiceIsMinecraftScale() {
		for (String text : new String[] {null, "", " ", "abc", "-1", "-2147483648", "2.5", "3 4", "9999999999", "0"}) {
			assertEquals(UiScaleRule.SAME_AS_MINECRAFT, UiScaleRule.parse(text), "« " + text + " »");
		}
		assertEquals(3, UiScaleRule.parse("3"));
		assertEquals(2, UiScaleRule.parse(" 2 "));
	}

	@Test
	void defaultFollowsMinecraftWhateverItsScale() {
		IntUnaryOperator window = window(1920, 1080, false);
		for (int minecraft = 1; minecraft <= 4; minecraft++) {
			assertEquals(minecraft, UiScaleRule.chosen(UiScaleRule.SAME_AS_MINECRAFT, minecraft, window));
		}
	}

	@Test
	void chosenScaleIsIndependentOfMinecraftAndBoundedByTheWindow() {
		assertEquals(2, UiScaleRule.chosen(2, 3, window(1920, 1080, false)));
		assertEquals(4, UiScaleRule.chosen(4, 3, window(1920, 1080, false)));
		// 1080 / 5 = 216 < 240 : l'échelle 5 n'est pas permise ; dans une petite fenêtre, 2 au plus.
		assertEquals(4, UiScaleRule.chosen(7, 3, window(1920, 1080, false)));
		assertEquals(2, UiScaleRule.chosen(4, 2, window(854, 480, false)));
		// Police Unicode : échelles paires, comme Minecraft.
		assertEquals(4, UiScaleRule.chosen(3, 2, window(1920, 1080, true)));
	}

	@Test
	void panelThatFitsKeepsItsScale() {
		assertEquals(4, UiScaleRule.fit(4, 1920, 1080, false, 400, 236));
		assertEquals(5, UiScaleRule.fit(5, 1920, 1200, false, 176, 234));
		// Tout juste : 400 × 4 = 1600.
		assertEquals(4, UiScaleRule.fit(4, 1600, 904, false, 400, 226));
	}

	@Test
	void panelTooWideOrTooHighShrinksUntilItFits() {
		// Terminal (400 × 226) en 1920 × 1200, échelle automatique 5 : 2 000 pixels de large.
		assertEquals(4, UiScaleRule.fit(5, 1920, 1200, false, 400, 226));
		assertEquals(3, UiScaleRule.fit(4, 1599, 1080, false, 400, 226));
		assertEquals(3, UiScaleRule.fit(4, 1920, 903, false, 400, 226));
		assertEquals(1, UiScaleRule.fit(4, 640, 480, false, 400, 226));
	}

	@Test
	void unicodeFontKeepsEvenScales() {
		assertEquals(4, UiScaleRule.fit(6, 1920, 1200, true, 400, 226));
		assertEquals(2, UiScaleRule.fit(4, 1366, 768, true, 400, 226));
	}

	@Test
	void smallestScaleWhenNothingFits() {
		assertEquals(1, UiScaleRule.fit(3, 320, 200, false, 400, 226));
		assertEquals(1, UiScaleRule.fit(1, 1, 1, false, 400, 226));
		assertEquals(2, UiScaleRule.fit(4, 640, 480, true, 400, 226));
		assertEquals(1, UiScaleRule.fit(1, 320, 200, true, 400, 226));
	}

	@Test
	void hudMarginsCoverTheSameScreenPixels() {
		assertEquals(72, UiScaleRule.convert(72, 3, 3));
		assertEquals(216, UiScaleRule.convert(72, 3, 1));
		assertEquals(54, UiScaleRule.convert(72, 3, 4));
		assertEquals(11, UiScaleRule.convert(14, 3, 4));
		assertEquals(0, UiScaleRule.convert(0, 3, 2));
		for (int from = 1; from <= 8; from++) {
			for (int to = 1; to <= 8; to++) {
				int converted = UiScaleRule.convert(62, from, to) * to;
				assertTrue(converted >= 62 * from && converted < 62 * from + to, from + " → " + to + " : " + converted);
			}
		}
	}
}
