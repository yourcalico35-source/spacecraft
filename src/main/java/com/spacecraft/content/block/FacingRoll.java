package com.spacecraft.content.block;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.Direction;

/**
 * Orientation d'un bloc à face avant et roulis (FACING_ROLL_DESIGN), logique pure testée en JUnit ({@code FacingRollTest}) : la
 * face {@code facing} (image du nord du modèle) et le roulis {@code roll} (0 à 3) désignent l'une des 24 rotations axiales
 * ({@link ShapeOrientation}).
 * <ul>
 *   <li><b>Roulis 0 = rendu d'avant</b> : l'orientation de {@code (f, 0)} est exactement celle du dispatch {@code FACING} du datagen
 *       (nord tel quel, sud {@code y180}, ouest {@code y270}, est {@code y90}, bas {@code x90}, haut {@code x270}) : le haut du modèle
 *       reste en haut pour une face horizontale, va au nord pour la face vers le bas et au sud pour la face vers le haut
 *       ({@link #legacyUp}). Un bloc posé avant le roulis (propriété absente : roulis 0) garde son aspect.</li>
 *   <li>Roulis {@code k} : {@code k} quarts de tour antihoraires autour de la face, vus de face ({@code AxisRotation#quarterTurn}).</li>
 *   <li>Directions héritées (axe de la charnière, lacet nul de la tourelle) : valeur d'avant au roulis 0, tournées avec le roulis
 *       ({@link #rolled}).</li>
 * </ul>
 */
public final class FacingRoll {
	/** Nombre de roulis par face. */
	public static final int ROLLS = 4;
	/** Orientation de chaque (face, roulis). */
	private static final ShapeOrientation[][] ORIENTATION = new ShapeOrientation[Direction.values().length][ROLLS];
	/** Roulis de chaque orientation (par ordinal ; sa face est {@code ShapeOrientation#north}). */
	private static final int[] ROLL = new int[ShapeOrientation.values().length];

	static {
		for (Direction facing : Direction.values()) {
			AxisRotation turn = AxisRotation.quarterTurn(facing);
			Direction up = legacyUp(facing);
			for (int roll = 0; roll < ROLLS; roll++) {
				ShapeOrientation orientation = ShapeOrientation.fromBaseAndBack(up.getOpposite(), facing);
				ORIENTATION[facing.ordinal()][roll] = orientation;
				ROLL[orientation.ordinal()] = roll;
				up = turn.apply(up);
			}
		}
	}

	private FacingRoll() {
	}

	/** Image du haut du modèle au roulis 0 : haut pour une face horizontale, nord pour la face vers le bas, sud pour la face vers le haut. */
	public static Direction legacyUp(Direction facing) {
		return switch (facing) {
			case DOWN -> Direction.NORTH;
			case UP -> Direction.SOUTH;
			default -> Direction.UP;
		};
	}

	/** Orientation de la face {@code facing} au roulis {@code roll} (pris modulo 4). */
	public static ShapeOrientation orientation(Direction facing, int roll) {
		return ORIENTATION[facing.ordinal()][Math.floorMod(roll, ROLLS)];
	}

	/** Roulis d'une orientation (0 à 3) ; sa face est {@code orientation.north()}. */
	public static int roll(ShapeOrientation orientation) {
		return ROLL[orientation.ordinal()];
	}

	/**
	 * Pose automatique : face avant {@code front}, haut du modèle « droit dans la vue » d'un joueur tourné vers {@code horizontal}
	 * (direction horizontale du regard). Face horizontale : haut en haut (roulis 0) ; face vers le haut (bloc posé au sol, vu de
	 * dessus) : haut du modèle vers {@code horizontal} ; face vers le bas (au plafond, vu de dessous) : vers son opposée. Un joueur
	 * tourné vers le sud obtient ainsi le roulis 0 (l'état d'avant le roulis).
	 */
	public static ShapeOrientation placement(Direction front, Direction horizontal) {
		Direction look = horizontal.getAxis().isHorizontal() ? horizontal : Direction.SOUTH;
		Direction up = switch (front) {
			case UP -> look;
			case DOWN -> look.getOpposite();
			default -> Direction.UP;
		};
		return ShapeOrientation.fromBaseAndBack(up.getOpposite(), front);
	}

	/**
	 * Direction héritée {@code legacy} (définie au roulis 0, perpendiculaire à la face) tournée avec le roulis : {@code roll} quarts de
	 * tour autour de {@code facing} ; inchangée au roulis 0.
	 */
	public static Direction rolled(Direction facing, int roll, Direction legacy) {
		AxisRotation turn = AxisRotation.quarterTurn(facing);
		Direction result = legacy;
		for (int i = 0; i < Math.floorMod(roll, ROLLS); i++) {
			result = turn.apply(result);
		}
		return result;
	}
}
