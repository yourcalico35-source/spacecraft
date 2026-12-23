package com.spacecraft.logic;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;

/**
 * Boîte de détection d'un capteur (P9_DESIGN §6.3), logique pure testée en JUnit : le cube du bloc étendu de six étendues
 * (en blocs, au-delà de ses faces) devant, derrière, à gauche, à droite, en haut et en bas, relatives à sa face avant
 * ({@link FaceFrame} : repère du modèle tourné par l'orientation du bloc, face et roulis ; gauche et droite vues par un joueur qui
 * regarde le capteur). Coordonnées de grille (monde ou locales au vaisseau) : la boîte est alignée sur les axes de la grille.
 */
public final class SensorBox {
	public static final int FRONT = 0;
	public static final int BACK = 1;
	public static final int LEFT = 2;
	public static final int RIGHT = 3;
	public static final int UP = 4;
	public static final int DOWN = 5;
	public static final int COUNT = 6;

	private SensorBox() {
	}

	/** Direction de grille de l'étendue {@code index} pour un capteur d'orientation {@code orientation}. */
	public static Direction direction(ShapeOrientation orientation, int index) {
		return switch (index) {
			case FRONT -> orientation.north();
			case BACK -> orientation.north().getOpposite();
			case LEFT -> FaceFrame.right(orientation).getOpposite();
			case RIGHT -> FaceFrame.right(orientation);
			case UP -> FaceFrame.up(orientation);
			case DOWN -> FaceFrame.up(orientation).getOpposite();
			default -> throw new IllegalArgumentException("étendue de capteur inconnue : " + index);
		};
	}

	/** Direction de grille de l'étendue {@code index} pour un capteur tourné vers {@code facing}, au roulis 0. */
	public static Direction direction(Direction facing, int index) {
		return direction(FacingRoll.orientation(facing, 0), index);
	}

	/** Boîte de détection en coordonnées de grille ({@code extents} : 6 étendues, déjà bornées). */
	public static AABB localBox(BlockPos pos, ShapeOrientation orientation, int[] extents) {
		double[] min = {pos.getX(), pos.getY(), pos.getZ()};
		double[] max = {pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0};
		for (int i = 0; i < COUNT; i++) {
			Direction direction = direction(orientation, i);
			int axis = direction.getAxis().ordinal();
			if (direction.getAxisDirection() == Direction.AxisDirection.POSITIVE) {
				max[axis] += extents[i];
			} else {
				min[axis] -= extents[i];
			}
		}
		return new AABB(min[0], min[1], min[2], max[0], max[1], max[2]);
	}

	/** Boîte de détection d'un capteur tourné vers {@code facing}, au roulis 0. */
	public static AABB localBox(BlockPos pos, Direction facing, int[] extents) {
		return localBox(pos, FacingRoll.orientation(facing, 0), extents);
	}

	/**
	 * Étendues d'un capteur sauvegardé avant le roulis (FACING_ROLL_DESIGN, migration) dans le repère actuel, même boîte : seule la
	 * face vers le haut change de repère (autrefois haut = nord, droite = est ; au roulis 0, haut = sud, droite = ouest : un demi-tour
	 * autour de la face), d'où l'échange gauche ↔ droite et haut ↔ bas. Copie ; les autres faces sont rendues telles quelles.
	 */
	public static int[] fromLegacy(Direction facing, int[] extents) {
		int[] result = extents.clone();
		if (facing == Direction.UP && result.length >= COUNT) {
			result[LEFT] = extents[RIGHT];
			result[RIGHT] = extents[LEFT];
			result[UP] = extents[DOWN];
			result[DOWN] = extents[UP];
		}
		return result;
	}

	/** Le point (coordonnées de grille) est-il dans la boîte (bords compris) ? */
	public static boolean contains(AABB box, double x, double y, double z) {
		return x >= box.minX && x <= box.maxX && y >= box.minY && y <= box.maxY && z >= box.minZ && z <= box.maxZ;
	}
}
