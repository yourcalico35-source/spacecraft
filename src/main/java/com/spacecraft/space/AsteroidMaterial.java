package com.spacecraft.space;

import com.spacecraft.core.OreType;
import org.jspecify.annotations.Nullable;

/**
 * Matériaux des astéroïdes, codés en entiers ({@link #EMPTY} = vide) pour remplir les chunks sans
 * allocation. Le passage aux {@code BlockState} se fait dans {@link AsteroidPalette} : le champ
 * d'astéroïdes reste du Java pur, testable sans les registres du jeu.
 */
public final class AsteroidMaterial {
	public static final int EMPTY = 0;
	private static final int ORE_BASE = 32;
	private static final Rock[] ROCKS = Rock.values();
	private static final Ore[] ORES = Ore.values();
	/** Borne exclusive des codes. */
	public static final int CODE_COUNT = ORE_BASE + ORES.length * 2;

	private AsteroidMaterial() {
	}

	/** Roches et glaces. Les minerais pris dans une roche « profonde » utilisent leur variante deepslate. */
	public enum Rock {
		STONE(false),
		ANDESITE(false),
		CALCITE(false),
		DEEPSLATE(true),
		TUFF(true),
		BASALT(true),
		SMOOTH_BASALT(true),
		BLACKSTONE(true),
		PACKED_ICE(false),
		BLUE_ICE(false);

		private final boolean deepHost;

		Rock(boolean deepHost) {
			this.deepHost = deepHost;
		}

		public int code() {
			return 1 + ordinal();
		}

		public boolean deepHost() {
			return deepHost;
		}

		public boolean isIce() {
			return this == PACKED_ICE || this == BLUE_ICE;
		}
	}

	/** Minerais : fer et or vanilla, les sept autres du mod. */
	public enum Ore {
		IRON(null),
		GOLD(null),
		NICKEL(OreType.NICKEL),
		SILICON(OreType.SILICON),
		COBALT(OreType.COBALT),
		MAGNESIUM(OreType.MAGNESIUM),
		SILVER(OreType.SILVER),
		PLATINUM(OreType.PLATINUM),
		URANIUM(OreType.URANIUM);

		private final @Nullable OreType modOre;

		Ore(@Nullable OreType modOre) {
			this.modOre = modOre;
		}

		/** Minerai du mod correspondant, {@code null} pour le fer et l'or vanilla. */
		public @Nullable OreType modOre() {
			return modOre;
		}

		public int code(boolean deep) {
			return ORE_BASE + ordinal() * 2 + (deep ? 1 : 0);
		}
	}

	public static boolean isOre(int code) {
		return code >= ORE_BASE;
	}

	/** Minerai d'un code de minerai ({@link #isOre}). */
	public static Ore ore(int code) {
		return ORES[(code - ORE_BASE) >> 1];
	}

	/** Variante deepslate d'un code de minerai. */
	public static boolean isDeepOre(int code) {
		return ((code - ORE_BASE) & 1) == 1;
	}

	/** Roche d'un code non vide qui n'est pas un minerai. */
	public static Rock rock(int code) {
		return ROCKS[code - 1];
	}

	public static boolean isIce(int code) {
		return code != EMPTY && !isOre(code) && rock(code).isIce();
	}
}
