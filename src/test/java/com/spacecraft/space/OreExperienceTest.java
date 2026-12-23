package com.spacecraft.space;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.core.OreType;
import com.spacecraft.space.AsteroidMaterial.Ore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Expérience des minerais (demande du joueur du 2026-10-28) : les paliers d'{@link OreType} suivent la rareté réelle des
 * minerais dans les gisements des astéroïdes rocheux (familles tirées selon leurs poids, glace exclue faute de minerai, puis
 * minerai selon les poids de la famille ; tirages balayés régulièrement, exacts aux arrondis près). Plus un minerai est rare,
 * plus son expérience moyenne est haute ; bornes compatibles avec {@code DropExperienceBlock} (0 à 10). Java pur.
 */
class OreExperienceTest {
	/** Tirages balayés pour la famille, puis pour le minerai d'une famille. */
	private static final int KIND_STEPS = 10_000;
	private static final int ORE_STEPS = 10_000;

	/** Part de chaque minerai parmi les gisements des astéroïdes rocheux (somme 1). */
	static Map<Ore, Double> asteroidShares() {
		Map<AsteroidKind, Integer> kinds = new EnumMap<>(AsteroidKind.class);
		for (int i = 0; i < KIND_STEPS; i++) {
			AsteroidKind kind = AsteroidKind.pick((i + 0.5) / KIND_STEPS);
			if (kind.hasOres()) {
				kinds.merge(kind, 1, Integer::sum);
			}
		}
		int rocky = kinds.values().stream().mapToInt(Integer::intValue).sum();
		Map<Ore, Double> shares = new EnumMap<>(Ore.class);
		for (Map.Entry<AsteroidKind, Integer> entry : kinds.entrySet()) {
			double kindShare = entry.getValue() / (double) rocky;
			for (int j = 0; j < ORE_STEPS; j++) {
				shares.merge(entry.getKey().pickOre((j + 0.5) / ORE_STEPS), kindShare / ORE_STEPS, Double::sum);
			}
		}
		return shares;
	}

	private static double meanExperience(OreType ore) {
		return (ore.minExperience() + ore.maxExperience()) / 2.0;
	}

	@Test
	void experienceRisesWithAsteroidRarity() {
		Map<Ore, Double> shares = asteroidShares();
		assertEquals(1.0, shares.values().stream().mapToDouble(Double::doubleValue).sum(), 1.0e-9, "parts des minerais");
		List<Ore> modOres = new ArrayList<>();
		for (Ore ore : Ore.values()) {
			if (ore.modOre() != null) {
				modOres.add(ore);
			}
		}
		assertEquals(OreType.values().length, modOres.size(), "chaque minerai du mod est dans les astéroïdes");
		modOres.sort(Comparator.comparingDouble((Ore ore) -> shares.getOrDefault(ore, 0.0)).reversed());
		StringBuilder table = new StringBuilder();
		double previous = -1.0;
		for (Ore ore : modOres) {
			OreType type = ore.modOre();
			double mean = meanExperience(type);
			table.append(String.format(Locale.ROOT, "%n  %-10s %5.1f %%  XP %d à %d", type.material(), 100.0 * shares.get(ore),
				type.minExperience(), type.maxExperience()));
			assertTrue(mean >= previous, "expérience moyenne de " + type + " (" + mean + ") sous celle d'un minerai plus courant (" + previous + ")");
			previous = mean;
		}
		System.out.println("[OreExperience] parts dans les astéroïdes rocheux et expérience :" + table);
		// Fer et or vanilla (0 point, comme vanilla) : plus courants que le platine et l'uranium, sans palier à vérifier.
		assertTrue(shares.get(Ore.IRON) > shares.get(Ore.PLATINUM) && shares.get(Ore.GOLD) > shares.get(Ore.URANIUM), "fer et or plus courants");
	}

	@Test
	void experienceBoundsFitVanillaOres() {
		for (OreType ore : OreType.values()) {
			assertTrue(ore.minExperience() >= 0 && ore.minExperience() <= ore.maxExperience() && ore.maxExperience() <= 10,
				"bornes de " + ore + " : " + ore.minExperience() + " à " + ore.maxExperience());
		}
		// Paliers documentés (README, docs/CONTENT.md).
		assertEquals(List.of(0, 2), List.of(OreType.NICKEL.minExperience(), OreType.NICKEL.maxExperience()));
		assertEquals(List.of(0, 2), List.of(OreType.SILICON.minExperience(), OreType.SILICON.maxExperience()));
		assertEquals(List.of(1, 3), List.of(OreType.COBALT.minExperience(), OreType.COBALT.maxExperience()));
		assertEquals(List.of(1, 3), List.of(OreType.MAGNESIUM.minExperience(), OreType.MAGNESIUM.maxExperience()));
		assertEquals(List.of(2, 5), List.of(OreType.SILVER.minExperience(), OreType.SILVER.maxExperience()));
		assertEquals(List.of(3, 7), List.of(OreType.PLATINUM.minExperience(), OreType.PLATINUM.maxExperience()));
		assertEquals(List.of(3, 7), List.of(OreType.URANIUM.minExperience(), OreType.URANIUM.maxExperience()));
	}
}
