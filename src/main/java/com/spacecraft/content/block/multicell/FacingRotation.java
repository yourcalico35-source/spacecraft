package com.spacecraft.content.block.multicell;

import com.mojang.math.Quadrant;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.Direction;

/**
 * Rotation du modèle d'un bloc d'une case orienté par {@code SEBlock#FACING} (MULTICELL_DESIGN, décision 4, « blocs d'une case
 * refaits ») : <b>exactement</b> celle du dispatch {@code FACING} du datagen ({@code ModModelProvider} : nord aucune rotation, sud
 * y180, ouest y270, est y90, bas x90, haut x270), calculée comme la cuisson ({@code Quadrant.fromXYZAngles}, {@code Variant}) et
 * ramenée à l'une des 24 rotations axiales. Le modèle a son avant au nord ; une face {@code d} du modèle se retrouve en
 * {@code of(facing).apply(d)} dans la grille. {@code FacingRotationTest} garde l'accord avec le datagen.
 *
 * <p><b>Roulis 0 seulement</b> (FACING_ROLL_DESIGN) : pour un bloc à face et roulis, la rotation de son modèle est celle de son
 * orientation ({@code FacingRoll.orientation(face, roulis).rotation()}, égale à celle-ci au roulis 0).
 */
public final class FacingRotation {
	/** Quadrants (x, y) de la variante de chaque face, ceux du dispatch {@code FACING} du datagen. */
	private static final Map<Direction, Quadrant[]> QUADRANTS = new EnumMap<>(Map.of(
		Direction.NORTH, new Quadrant[] {Quadrant.R0, Quadrant.R0},
		Direction.SOUTH, new Quadrant[] {Quadrant.R0, Quadrant.R180},
		Direction.WEST, new Quadrant[] {Quadrant.R0, Quadrant.R270},
		Direction.EAST, new Quadrant[] {Quadrant.R0, Quadrant.R90},
		Direction.DOWN, new Quadrant[] {Quadrant.R90, Quadrant.R0},
		Direction.UP, new Quadrant[] {Quadrant.R270, Quadrant.R0}));
	private static final AxisRotation[] ROTATIONS = new AxisRotation[6];

	static {
		for (Direction facing : Direction.values()) {
			Quadrant[] q = QUADRANTS.get(facing);
			var group = Quadrant.fromXYZAngles(q[0], q[1], Quadrant.R0);
			AxisRotation found = null;
			for (AxisRotation rotation : AxisRotation.ALL) {
				if (ShapeOrientation.sameAs(group, rotation)) {
					found = rotation;
					break;
				}
			}
			if (found == null) {
				throw new IllegalStateException("rotation de modèle introuvable pour " + facing);
			}
			ROTATIONS[facing.ordinal()] = found;
		}
	}

	private FacingRotation() {
	}

	/** Rotation axiale du modèle d'un bloc dont la face avant regarde {@code facing}, au roulis 0. */
	public static AxisRotation of(Direction facing) {
		return ROTATIONS[facing.ordinal()];
	}

	/** Quadrants (x, y) de la variante du datagen pour {@code facing} (copie). */
	public static Quadrant[] quadrants(Direction facing) {
		return QUADRANTS.get(facing).clone();
	}
}
