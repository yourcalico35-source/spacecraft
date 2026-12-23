package com.spacecraft.space;

import com.spacecraft.space.AsteroidMaterial.Ore;
import com.spacecraft.space.AsteroidMaterial.Rock;

/**
 * Familles d'astéroïdes : roches de la croûte et du noyau, roches des poches secondaires, relief
 * et minerais (poids relatifs). Les minerais rares (platine, uranium) sont plus fréquents dans les
 * astéroïdes denses et métalliques, comme les gisements de SE.
 */
public enum AsteroidKind {
	/** Roche commune : pierre en surface, deepslate au cœur. */
	STONE(38, Rock.STONE, Rock.DEEPSLATE, Rock.ANDESITE, Rock.TUFF, 0.20,
		new Ore[] {Ore.IRON, Ore.NICKEL, Ore.SILICON, Ore.MAGNESIUM, Ore.COBALT, Ore.SILVER, Ore.GOLD, Ore.PLATINUM, Ore.URANIUM},
		new int[] {25, 22, 22, 8, 8, 6, 5, 2, 2}),
	/** Roche dense : deepslate dans la masse, riche en métaux moyens et rares. */
	DENSE(15, Rock.DEEPSLATE, Rock.DEEPSLATE, Rock.TUFF, Rock.BLACKSTONE, 0.18,
		new Ore[] {Ore.IRON, Ore.NICKEL, Ore.COBALT, Ore.SILVER, Ore.GOLD, Ore.PLATINUM, Ore.URANIUM, Ore.SILICON, Ore.MAGNESIUM},
		new int[] {12, 12, 14, 14, 12, 10, 10, 8, 8}),
	/** Métallique : basalte et roche noire, fer, nickel, cobalt et platine. */
	METALLIC(12, Rock.BASALT, Rock.BLACKSTONE, Rock.SMOOTH_BASALT, Rock.BASALT, 0.24,
		new Ore[] {Ore.IRON, Ore.NICKEL, Ore.COBALT, Ore.PLATINUM, Ore.GOLD, Ore.URANIUM},
		new int[] {30, 25, 18, 10, 7, 5}),
	/** Silicaté : tuf et calcite, silicium et magnésium. */
	SILICATE(13, Rock.TUFF, Rock.DEEPSLATE, Rock.CALCITE, Rock.TUFF, 0.20,
		new Ore[] {Ore.SILICON, Ore.MAGNESIUM, Ore.SILVER, Ore.IRON, Ore.NICKEL, Ore.URANIUM, Ore.GOLD},
		new int[] {35, 25, 12, 10, 10, 4, 4}),
	/** Glace compacte, cœur de glace bleue : la future ressource des générateurs O2/H2. */
	ICE(22, Rock.PACKED_ICE, Rock.BLUE_ICE, Rock.BLUE_ICE, Rock.PACKED_ICE, 0.12, new Ore[0], new int[0]);

	private static final AsteroidKind[] VALUES = values();
	private static final int TOTAL_WEIGHT;
	/** Poids des familles rocheuses (toutes sauf la glace) : astéroïde principal d'un amas (P6c). */
	private static final int ROCK_WEIGHT;

	static {
		int total = 0;
		for (AsteroidKind kind : VALUES) {
			total += kind.weight;
		}
		TOTAL_WEIGHT = total;
		ROCK_WEIGHT = total - ICE.weight;
	}

	private final int weight;
	final Rock shell;
	final Rock core;
	final Rock shellPatch;
	final Rock corePatch;
	/** Amplitude du relief, en fraction du rayon. */
	final double roughness;
	private final Ore[] ores;
	private final int[] oreWeights;
	private final int oreWeightTotal;

	AsteroidKind(int weight, Rock shell, Rock core, Rock shellPatch, Rock corePatch, double roughness, Ore[] ores, int[] oreWeights) {
		this.weight = weight;
		this.shell = shell;
		this.core = core;
		this.shellPatch = shellPatch;
		this.corePatch = corePatch;
		this.roughness = roughness;
		this.ores = ores;
		this.oreWeights = oreWeights;
		int total = 0;
		for (int oreWeight : oreWeights) {
			total += oreWeight;
		}
		this.oreWeightTotal = total;
	}

	public boolean hasOres() {
		return oreWeightTotal > 0;
	}

	/** Minerai tiré selon les poids de la famille ({@code roll} uniforme dans [0, 1)). */
	Ore pickOre(double roll) {
		int target = (int) (roll * oreWeightTotal);
		for (int i = 0; i < ores.length; i++) {
			target -= oreWeights[i];
			if (target < 0) {
				return ores[i];
			}
		}
		return ores[ores.length - 1];
	}

	/** Famille tirée selon les poids ({@code roll} uniforme dans [0, 1)). */
	static AsteroidKind pick(double roll) {
		int target = (int) (roll * TOTAL_WEIGHT);
		for (AsteroidKind kind : VALUES) {
			target -= kind.weight;
			if (target < 0) {
				return kind;
			}
		}
		return VALUES[VALUES.length - 1];
	}

	/** Famille rocheuse (jamais la glace) tirée selon les poids des familles rocheuses ({@code roll} uniforme dans [0, 1)). */
	static AsteroidKind pickRock(double roll) {
		int target = (int) (roll * ROCK_WEIGHT);
		for (AsteroidKind kind : VALUES) {
			if (kind == ICE) {
				continue;
			}
			target -= kind.weight;
			if (target < 0) {
				return kind;
			}
		}
		return STONE;
	}
}
