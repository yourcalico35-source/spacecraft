package com.spacecraft.space.earth;

import java.util.List;
import net.fabricmc.fabric.api.tag.convention.v2.ConventionalBiomeTags;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import org.jspecify.annotations.Nullable;

/**
 * Catégories de biomes de la carte de la Terre (P6C_DESIGN §G) et leurs couleurs, originales (teintes « vues de l'orbite »,
 * désaturées, sans rapport avec les cartes de couleurs vanilla). Classement par tags : pour chaque catégorie, dans l'ordre
 * des constantes, les tags vanilla ({@link BiomeTags}) puis les tags conventionnels Fabric ({@link ConventionalBiomeTags}) ;
 * la première qui correspond l'emporte (un océan gelé est {@link #FROZEN_OCEAN} avant d'être {@link #OCEAN}, une taïga
 * enneigée est {@link #SNOW} avant d'être {@link #TAIGA}). Un biome sans tag connu prend la neige si sa température de base
 * est sous {@value #SNOW_TEMPERATURE}, sinon une couleur d'herbe ({@link #fallbackColor}).
 *
 * <p>L'ordinal est l'indice de la catégorie dans la palette de la carte ({@link EarthMapFormat}) : ne pas réordonner sans
 * changer {@link #VERSION}.
 */
public enum EarthBiomeCategory {
	FROZEN_OCEAN(0xFF7EA3C4, List.of(), List.of(ConventionalBiomeTags.IS_AQUATIC_ICY)),
	DEEP_OCEAN(0xFF143766, List.of(BiomeTags.IS_DEEP_OCEAN), List.of(ConventionalBiomeTags.IS_DEEP_OCEAN)),
	OCEAN(0xFF1F5596, List.of(BiomeTags.IS_OCEAN), List.of(ConventionalBiomeTags.IS_OCEAN)),
	RIVER(0xFF2D6DB4, List.of(BiomeTags.IS_RIVER), List.of(ConventionalBiomeTags.IS_RIVER)),
	BEACH(0xFFD9CB93, List.of(BiomeTags.IS_BEACH), List.of(ConventionalBiomeTags.IS_BEACH)),
	MUSHROOM(0xFF8A6A8E, List.of(), List.of(ConventionalBiomeTags.IS_MUSHROOM)),
	ICE(0xFFB4D3E4, List.of(), List.of(ConventionalBiomeTags.IS_ICY)),
	SNOW(0xFFDDE5EA, List.of(), List.of(ConventionalBiomeTags.IS_SNOWY, ConventionalBiomeTags.IS_SNOWY_PLAINS)),
	PEAK(0xFF8E8983, List.of(), List.of(ConventionalBiomeTags.IS_MOUNTAIN_PEAK, ConventionalBiomeTags.IS_STONY_SHORES)),
	BADLANDS(0xFFBE6239, List.of(BiomeTags.IS_BADLANDS), List.of(ConventionalBiomeTags.IS_BADLANDS)),
	DESERT(0xFFE1C582, List.of(), List.of(ConventionalBiomeTags.IS_DESERT)),
	JUNGLE(0xFF2A7826, List.of(BiomeTags.IS_JUNGLE), List.of(ConventionalBiomeTags.IS_JUNGLE)),
	SAVANNA(0xFFA9A052, List.of(BiomeTags.IS_SAVANNA), List.of(ConventionalBiomeTags.IS_SAVANNA)),
	SWAMP(0xFF4A5E36, List.of(), List.of(ConventionalBiomeTags.IS_SWAMP)),
	DARK_FOREST(0xFF1E4925, List.of(), List.of(ConventionalBiomeTags.IS_DARK_FOREST)),
	TAIGA(0xFF39634F, List.of(BiomeTags.IS_TAIGA), List.of(ConventionalBiomeTags.IS_TAIGA)),
	FOREST(0xFF3A7833, List.of(BiomeTags.IS_FOREST), List.of(ConventionalBiomeTags.IS_FOREST)),
	MOUNTAIN(0xFF6E895B, List.of(BiomeTags.IS_MOUNTAIN, BiomeTags.IS_HILL),
		List.of(ConventionalBiomeTags.IS_MOUNTAIN, ConventionalBiomeTags.IS_HILL, ConventionalBiomeTags.IS_WINDSWEPT)),
	PLAINS(0xFF78A64D, List.of(), List.of(ConventionalBiomeTags.IS_PLAINS));

	/** Version des catégories et de leurs couleurs (empreinte du cache de la carte). */
	public static final int VERSION = 1;
	/** Repli : un biome sans tag connu plus froid que ceci est enneigé. */
	public static final float SNOW_TEMPERATURE = 0.15F;

	private static final EarthBiomeCategory[] VALUES = values();

	private final int color;
	private final List<TagKey<Biome>> vanillaTags;
	private final List<TagKey<Biome>> conventionalTags;

	EarthBiomeCategory(int color, List<TagKey<Biome>> vanillaTags, List<TagKey<Biome>> conventionalTags) {
		this.color = color;
		this.vanillaTags = vanillaTags;
		this.conventionalTags = conventionalTags;
	}

	/** Couleur ARGB opaque de la catégorie. */
	public int color() {
		return color;
	}

	/** Catégorie d'indice {@link #ordinal()}, ou null hors bornes. */
	public static @Nullable EarthBiomeCategory byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : null;
	}

	/** Catégorie d'un biome par ses tags, ou null s'il n'en porte aucun connu (repli : {@link #fallbackColor}). */
	public static @Nullable EarthBiomeCategory of(Holder<Biome> biome) {
		for (EarthBiomeCategory category : VALUES) {
			if (category.matches(biome)) {
				return category;
			}
		}
		return null;
	}

	private boolean matches(Holder<Biome> biome) {
		for (TagKey<Biome> tag : vanillaTags) {
			if (biome.is(tag)) {
				return true;
			}
		}
		for (TagKey<Biome> tag : conventionalTags) {
			if (biome.is(tag)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Couleur de repli d'un biome sans tag connu : neige sous {@value #SNOW_TEMPERATURE}, sinon couleur d'herbe imposée par le
	 * biome ({@code grass_color} de ses effets), sinon un dégradé original selon la température et les précipitations (la carte
	 * de couleurs d'herbe vanilla n'est chargée que par le client : un serveur dédié y lirait du noir).
	 */
	public static int fallbackColor(Biome biome) {
		float temperature = biome.getBaseTemperature();
		if (temperature < SNOW_TEMPERATURE) {
			return SNOW.color;
		}
		return biome.getSpecialEffects().grassColorOverride().map(rgb -> 0xFF000000 | rgb).orElseGet(() -> grassGradient(temperature,
			biome.hasPrecipitation()));
	}

	/** Dégradé d'herbe original : vert froid vers vert franc, puis olive chaude ; jaune paille sans précipitations. */
	static int grassGradient(float temperature, boolean precipitation) {
		if (!precipitation) {
			return 0xFFC2AE66;
		}
		float t = Math.clamp(temperature, 0.0F, 2.0F) / 2.0F;
		return t < 0.4F ? lerp(0xFF5C8961, 0xFF6E9D47, t / 0.4F) : lerp(0xFF6E9D47, 0xFFAD9F4C, (t - 0.4F) / 0.6F);
	}

	private static int lerp(int a, int b, float k) {
		int r = Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * k);
		int g = Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * k);
		int bl = Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * k);
		return 0xFF000000 | r << 16 | g << 8 | bl;
	}
}
