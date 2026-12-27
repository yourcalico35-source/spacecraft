package com.spacecraft.content.menu.linked;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Ordre naturel des noms de conteneurs ({@link NaturalOrder}). */
class NaturalOrderTest {
	@Test
	void numbersCompareByValue() {
		List<String> expected = List.of("", "2", "10", "Cargo", "cargo 1", "Cargo 2", "Cargo 02", "cargo 10", "Cargo 10 bis",
			"Cargo 99999999999999999999", "Cargo 100000000000000000000", "Minerai", "minerai a", "Minerai B");
		List<String> shuffled = new ArrayList<>(expected);
		Collections.shuffle(shuffled, new Random(4));
		shuffled.sort(NaturalOrder.INSTANCE);
		// « Cargo 02 » et « Cargo 2 » ont la même valeur : départagés par leur texte exact.
		assertEquals(expected.stream().filter(name -> !name.startsWith("Cargo 0") && !name.equals("Cargo 2")).toList(),
			shuffled.stream().filter(name -> !name.startsWith("Cargo 0") && !name.equals("Cargo 2")).toList());
		assertTrue(shuffled.indexOf("Cargo 02") > shuffled.indexOf("cargo 1") && shuffled.indexOf("Cargo 02") < shuffled.indexOf("cargo 10"), "02 vaut 2");
	}

	@Test
	void accentsSortWithTheirLetter() {
		List<String> names = new ArrayList<>(List.of("Zinc", "Électronique", "Eau", "énergie", "À part", "Ferraille"));
		names.sort(NaturalOrder.INSTANCE);
		assertEquals(List.of("À part", "Eau", "Électronique", "énergie", "Ferraille", "Zinc"), names);
	}

	/** Ordre total : antisymétrique, transitif, nul seulement pour deux textes identiques. */
	@Test
	void orderIsTotal() {
		Random random = new Random(11);
		String[] names = new String[60];
		for (int i = 0; i < names.length; i++) {
			StringBuilder name = new StringBuilder();
			for (int k = random.nextInt(5); k > 0; k--) {
				name.append("aAbB019 éeÉ".charAt(random.nextInt(11)));
			}
			names[i] = name.toString();
		}
		NaturalOrder order = NaturalOrder.INSTANCE;
		for (String a : names) {
			for (String b : names) {
				assertEquals(Integer.signum(order.compare(a, b)), -Integer.signum(order.compare(b, a)), "« " + a + " » et « " + b + " »");
				assertEquals(a.equals(b), order.compare(a, b) == 0, "« " + a + " » et « " + b + " »");
				for (String c : names) {
					if (order.compare(a, b) <= 0 && order.compare(b, c) <= 0) {
						assertTrue(order.compare(a, c) <= 0, Arrays.asList(a, b, c).toString());
					}
				}
			}
		}
	}
}
