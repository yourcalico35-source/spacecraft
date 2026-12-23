package com.spacecraft.content.block.armor.shape;

import com.mojang.math.OctahedralGroup;
import com.mojang.math.Quadrant;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import org.joml.Matrix3fc;
import org.joml.Vector3f;

/**
 * Orientation d'un bloc de forme (ARMOR_SHAPES_DESIGN, décision 2) : l'une des 24 rotations axiales, nommée
 * {@code <image du nord>_<image du haut>} ; {@link #NORTH_UP} (ordinal 0) est l'identité. Les formes symétriques ramènent
 * leurs orientations équivalentes à un représentant canonique, l'ordinal le plus petit de la classe
 * ({@link ArmorShape#canonical}).
 *
 * <p>Ordre des valeurs : haut vers le haut (4 lacets), haut vers le bas, puis haut horizontal (nord, sud, ouest, est) : les
 * représentants canoniques sont ainsi, autant que possible, les poses « posées » sur leur base.
 */
public enum ShapeOrientation implements StringRepresentable {
	NORTH_UP(Direction.NORTH, Direction.UP),
	EAST_UP(Direction.EAST, Direction.UP),
	SOUTH_UP(Direction.SOUTH, Direction.UP),
	WEST_UP(Direction.WEST, Direction.UP),
	NORTH_DOWN(Direction.NORTH, Direction.DOWN),
	EAST_DOWN(Direction.EAST, Direction.DOWN),
	SOUTH_DOWN(Direction.SOUTH, Direction.DOWN),
	WEST_DOWN(Direction.WEST, Direction.DOWN),
	UP_NORTH(Direction.UP, Direction.NORTH),
	DOWN_NORTH(Direction.DOWN, Direction.NORTH),
	EAST_NORTH(Direction.EAST, Direction.NORTH),
	WEST_NORTH(Direction.WEST, Direction.NORTH),
	UP_SOUTH(Direction.UP, Direction.SOUTH),
	DOWN_SOUTH(Direction.DOWN, Direction.SOUTH),
	EAST_SOUTH(Direction.EAST, Direction.SOUTH),
	WEST_SOUTH(Direction.WEST, Direction.SOUTH),
	UP_WEST(Direction.UP, Direction.WEST),
	DOWN_WEST(Direction.DOWN, Direction.WEST),
	NORTH_WEST(Direction.NORTH, Direction.WEST),
	SOUTH_WEST(Direction.SOUTH, Direction.WEST),
	UP_EAST(Direction.UP, Direction.EAST),
	DOWN_EAST(Direction.DOWN, Direction.EAST),
	NORTH_EAST(Direction.NORTH, Direction.EAST),
	SOUTH_EAST(Direction.SOUTH, Direction.EAST);

	public static final StringRepresentable.EnumCodec<ShapeOrientation> CODEC = StringRepresentable.fromEnum(ShapeOrientation::values);
	private static final ShapeOrientation[] VALUES = values();

	private final Direction north;
	private final Direction up;
	private final String serializedName;

	ShapeOrientation(Direction north, Direction up) {
		this.north = north;
		this.up = up;
		this.serializedName = name().toLowerCase(Locale.ROOT);
	}

	/** Tables calculées une fois (après la construction des valeurs). */
	private static final class Tables {
		static final AxisRotation[] ROTATION = new AxisRotation[VALUES.length];
		/** Orientation de chaque rotation axiale, par {@link AxisRotation#index()}. */
		static final ShapeOrientation[] BY_ROTATION = new ShapeOrientation[AxisRotation.ALL.size()];
		/** Quadrants (x, y, z) du modèle, au plus petit nombre de quarts de tour. */
		static final Quadrant[][] MODEL = new Quadrant[VALUES.length][];

		static {
			for (ShapeOrientation orientation : VALUES) {
				AxisRotation found = null;
				for (AxisRotation rotation : AxisRotation.ALL) {
					if (rotation.apply(Direction.NORTH) == orientation.north && rotation.apply(Direction.UP) == orientation.up) {
						found = rotation;
						break;
					}
				}
				if (found == null) {
					throw new IllegalStateException("orientation sans rotation : " + orientation);
				}
				ROTATION[orientation.ordinal()] = found;
				BY_ROTATION[found.index()] = orientation;
				MODEL[orientation.ordinal()] = searchModelRotation(found);
			}
		}

		private static Quadrant[] searchModelRotation(AxisRotation rotation) {
			List<Quadrant[]> candidates = new ArrayList<>();
			for (Quadrant x : Quadrant.values()) {
				for (Quadrant y : Quadrant.values()) {
					for (Quadrant z : Quadrant.values()) {
						candidates.add(new Quadrant[] {x, y, z});
					}
				}
			}
			// Moins de rotations d'abord, z en dernier recours : des états de bloc lisibles.
			candidates.sort(Comparator.comparingInt((Quadrant[] q) -> (q[0] != Quadrant.R0 ? 1 : 0) + (q[1] != Quadrant.R0 ? 1 : 0)
				+ (q[2] != Quadrant.R0 ? 2 : 0)));
			for (Quadrant[] candidate : candidates) {
				if (sameAs(Quadrant.fromXYZAngles(candidate[0], candidate[1], candidate[2]), rotation)) {
					return candidate;
				}
			}
			throw new IllegalStateException("aucune rotation de modèle pour " + rotation);
		}
	}

	/**
	 * Vrai si la matrice d'un groupe octaédrique (celle que la cuisson applique aux sommets, {@code BlockModelRotation}) envoie
	 * chaque direction comme la rotation axiale.
	 */
	public static boolean sameAs(OctahedralGroup group, AxisRotation rotation) {
		Matrix3fc matrix = group.transformation();
		for (Direction direction : Direction.values()) {
			Vector3f v = matrix.transform(new Vector3f(direction.getStepX(), direction.getStepY(), direction.getStepZ()));
			Direction expected = rotation.apply(direction);
			if (Math.round(v.x) != expected.getStepX() || Math.round(v.y) != expected.getStepY() || Math.round(v.z) != expected.getStepZ()) {
				return false;
			}
		}
		return true;
	}

	/** Image du nord canonique (le « dos » des formes). */
	public Direction north() {
		return north;
	}

	/** Image du haut canonique ; la base (bas canonique) est son opposée. */
	public Direction up() {
		return up;
	}

	/** Image de la base (face DOWN canonique). */
	public Direction base() {
		return up.getOpposite();
	}

	public AxisRotation rotation() {
		return Tables.ROTATION[ordinal()];
	}

	/** Quadrants (x, y, z) de la variante d'état de bloc qui tourne le modèle canonique ({@code Quadrant.fromXYZAngles}). */
	public Quadrant[] modelRotation() {
		return Tables.MODEL[ordinal()].clone();
	}

	/** Orientation d'une rotation axiale. */
	public static ShapeOrientation of(AxisRotation rotation) {
		return Tables.BY_ROTATION[rotation.index()];
	}

	public static ShapeOrientation byOrdinal(int ordinal) {
		return VALUES[ordinal];
	}

	/** Orientation obtenue en appliquant {@code rotation} après celle-ci. */
	public ShapeOrientation then(AxisRotation rotation) {
		return of(rotation.compose(rotation()));
	}

	/** Orientation de base {@code base} (face DOWN canonique) et de dos {@code back} (face NORTH canonique), d'axes différents. */
	public static ShapeOrientation fromBaseAndBack(Direction base, Direction back) {
		if (base.getAxis() == back.getAxis()) {
			throw new IllegalArgumentException("base et dos de même axe : " + base + ", " + back);
		}
		for (ShapeOrientation orientation : VALUES) {
			if (orientation.up == base.getOpposite() && orientation.north == back) {
				return orientation;
			}
		}
		throw new IllegalStateException("orientation introuvable : " + base + ", " + back);
	}

	/** Rotation axiale d'une rotation vanilla autour de la verticale. */
	public static AxisRotation yaw(Rotation rotation) {
		for (AxisRotation candidate : AxisRotation.ALL) {
			if (candidate.isYawOnly() && candidate.asYawRotation() == rotation) {
				return candidate;
			}
		}
		return AxisRotation.IDENTITY;
	}

	/** Matrice du miroir vanilla ({@code LEFT_RIGHT} : nord ↔ sud ; {@code FRONT_BACK} : est ↔ ouest). */
	public static int[][] mirrorMatrix(Mirror mirror) {
		return switch (mirror) {
			case NONE -> new int[][] {{1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
			case LEFT_RIGHT -> new int[][] {{1, 0, 0}, {0, 1, 0}, {0, 0, -1}};
			case FRONT_BACK -> new int[][] {{-1, 0, 0}, {0, 1, 0}, {0, 0, 1}};
		};
	}

	@Override
	public String getSerializedName() {
		return serializedName;
	}
}
