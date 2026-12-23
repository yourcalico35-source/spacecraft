package com.spacecraft.ship.joint;

import com.mojang.serialization.Codec;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;

/**
 * Nature d'une articulation (P9_DESIGN §5.2) : rotor (rotation autour de l'axe de la face avant), charnière (rotation
 * autour d'un axe perpendiculaire à la face avant, figé par l'orientation) ou piston (translation le long de la face avant).
 * La valeur articulaire θ est un angle (radians) pour les deux premiers, une extension (blocs) pour le piston.
 */
public enum JointKind implements StringRepresentable {
	ROTOR, HINGE, PISTON;

	public static final Codec<JointKind> CODEC = StringRepresentable.fromEnum(JointKind::values);

	/** Rotation (rotor, charnière) ; faux pour le piston (translation). */
	public boolean rotates() {
		return this != PISTON;
	}

	@Override
	public String getSerializedName() {
		return name().toLowerCase(Locale.ROOT);
	}
}
