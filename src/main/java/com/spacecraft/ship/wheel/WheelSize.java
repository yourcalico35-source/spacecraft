package com.spacecraft.ship.wheel;

import com.mojang.serialization.Codec;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;

/**
 * Taille d'une roue (WHEELS_DESIGN) : 1×1, 2×2 ou 3×3 blocs de diamètre. Un bloc de suspension par taille ; les valeurs
 * d'équilibrage sont dans {@link BlockDefinitions} (source unique). Les lignes de rayons sur la largeur de la bande de
 * roulement passent de 1 à 3 avec la taille (WHEELS_DESIGN §1), plus une à chaque bord de la bande pour toutes les tailles
 * ({@link WheelGeometry#EDGE_LINES}).
 */
public enum WheelSize implements StringRepresentable {
	SMALL("1x1", BlockDefinitions.WHEEL_1X1, 1),
	MEDIUM("2x2", BlockDefinitions.WHEEL_2X2, 2),
	LARGE("3x3", BlockDefinitions.WHEEL_3X3, 3);

	public static final Codec<WheelSize> CODEC = StringRepresentable.fromEnum(WheelSize::values);

	private final String suffix;
	private final WheelDefinition definition;
	private final int rayLines;

	WheelSize(String suffix, WheelDefinition definition, int rayLines) {
		this.suffix = suffix;
		this.definition = definition;
		this.rayLines = rayLines;
	}

	/** Valeurs d'équilibrage de cette taille. */
	public WheelDefinition definition() {
		return definition;
	}

	/** Suffixe des identifiants ({@code wheel_suspension_1x1}…). */
	public String suffix() {
		return suffix;
	}

	/** Lignes de rayons réparties sur la largeur de la bande de roulement (sans les deux lignes de bord). */
	public int rayLines() {
		return rayLines;
	}

	@Override
	public String getSerializedName() {
		return name().toLowerCase(Locale.ROOT);
	}
}
