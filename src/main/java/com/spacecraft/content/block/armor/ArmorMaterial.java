package com.spacecraft.content.block.armor;

import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.registry.ModSoundTypes;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.material.MapColor;

/**
 * Matériau d'un bloc de forme (ARMOR_SHAPES_DESIGN §4 et §5.2) : armure légère, armure lourde ou vitre blindée ; texture du cube,
 * couleur de carte, son, solidité (celles du cube), masse, composants et temps de soudure du bloc plein. Les valeurs d'une forme en
 * découlent par sa part Space Engineers ({@link ArmorShape#part()}), une seule fois ici ; le tableau de {@code CONTENT.md} en est la
 * copie.
 */
public enum ArmorMaterial implements StringRepresentable {
	/** Armure légère : bloc plein 500 kg, 2 plaques d'acier, 2 s. */
	LIGHT("light_armor_block", MapColor.METAL, ModSoundTypes.METAL, 5.0F, 600.0F, 500.0, 2.0F),
	/** Armure lourde : bloc plein 3 300 kg, plaques 4, grille 2, plaques 2, 6 s. */
	HEAVY("heavy_armor_block", MapColor.COLOR_GRAY, ModSoundTypes.HEAVY_ARMOR, 25.0F, 1200.0F, 3300.0, 6.0F),
	/** Vitre blindée (cube : {@code window_block}) : bloc plein 400 kg, poutrelle 1, verre pare-balles 2, 3 s ; translucide. */
	WINDOW("window_block", MapColor.NONE, ModSoundTypes.ARMORED_GLASS, 3.0F, 300.0F, 400.0, 3.0F);

	public static final StringRepresentable.EnumCodec<ArmorMaterial> CODEC = StringRepresentable.fromEnum(ArmorMaterial::values);

	private final String texture;
	private final MapColor mapColor;
	private final SoundType sound;
	private final float hardness;
	private final float resistance;
	private final double fullMassKg;
	private final float fullSeconds;

	ArmorMaterial(String texture, MapColor mapColor, SoundType sound, float hardness, float resistance, double fullMassKg, float fullSeconds) {
		this.texture = texture;
		this.mapColor = mapColor;
		this.sound = sound;
		this.hardness = hardness;
		this.resistance = resistance;
		this.fullMassKg = fullMassKg;
		this.fullSeconds = fullSeconds;
	}

	/** Préfixe des identifiants ({@code light}, {@code heavy}, {@code window}). */
	public String prefix() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** Identifiant du bloc de cette forme ({@code light_armor_slope_1x1}, {@code window_slope_1x1}…). */
	public String blockId(ArmorShape shape) {
		return prefix() + (this == WINDOW ? "_" : "_armor_") + shape.id();
	}

	/** Matériau translucide (la vitre) : ne cache jamais la face d'une armure voisine, laisse passer la lumière. */
	public boolean translucent() {
		return this == WINDOW;
	}

	/** Texture du cube du matériau (et ses dérivées {@code _partial}/{@code _damaged}). */
	public String texture() {
		return texture;
	}

	public MapColor mapColor() {
		return mapColor;
	}

	public SoundType sound() {
		return sound;
	}

	public float hardness() {
		return hardness;
	}

	public float resistance() {
		return resistance;
	}

	/** Masse du bloc de forme : bloc plein × part, arrondie à 10 kg. */
	public double massKg(ArmorShape shape) {
		return Math.round(fullMassKg * shape.part() / 10.0) * 10.0;
	}

	/** Temps de soudure : bloc plein × max(0,5 ; part), arrondi à 0,5 s. */
	public float buildSeconds(ArmorShape shape) {
		return Math.round(fullSeconds * Math.max(0.5, shape.part()) * 2.0) / 2.0F;
	}

	/**
	 * Nombres d'unités par groupe, dans l'ordre de montage : légère {@code [plaques]} ; lourde {@code [plaques, grilles,
	 * plaques]} ; vitre {@code [poutrelles, verres pare-balles]} ; un groupe à 0 est omis par la liste de construction.
	 */
	public int[] componentCounts(ArmorShape shape) {
		double part = shape.part();
		return switch (this) {
			case LIGHT -> new int[] {Math.max(1, (int) Math.round(2.0 * part))};
			case HEAVY -> new int[] {Math.max(1, (int) Math.round(4.0 * part)), Math.max(1, (int) Math.round(2.0 * part)), (int) Math.round(2.0 * part)};
			case WINDOW -> new int[] {1, Math.max(1, (int) Math.round(2.0 * part))};
		};
	}

	@Override
	public String getSerializedName() {
		return prefix();
	}
}
