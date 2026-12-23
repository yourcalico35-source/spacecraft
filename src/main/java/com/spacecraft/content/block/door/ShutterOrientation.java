package com.spacecraft.content.block.door;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.math.AxisRotation;
import java.util.Locale;
import net.minecraft.core.Direction;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

/**
 * Orientation d'une porte de hangar à caisson et de son rideau (HANGAR_SHUTTER_DESIGN, décision 4) : <b>sortie</b> du rideau
 * (direction dans laquelle il se déroule depuis le caisson) et <b>axe de la normale</b> du panneau, perpendiculaire à la sortie.
 * Deux axes possibles par sortie : 6 × 2 = 12 orientations, nommées {@code <sortie>_<axe de la normale>}. Le troisième axe est
 * celui de la <b>largeur</b> : des caissons voisins de même orientation le long de cet axe forment une porte large.
 *
 * <p>Repère du modèle : sortie vers le bas (−Y), normale selon Z ({@link #DOWN_Z}, valeur par défaut), soit
 * {@link ShapeOrientation#NORTH_UP}. Une orientation à 24 valeurs se ramène à l'une des 12 en oubliant le sens de la normale :
 * le panneau et le caisson sont symétriques par un demi-tour autour de la sortie ({@link #of(ShapeOrientation)},
 * {@link #toShape()}).
 */
public enum ShutterOrientation implements StringRepresentable {
	DOWN_X(Direction.DOWN, Direction.Axis.X),
	DOWN_Z(Direction.DOWN, Direction.Axis.Z),
	UP_X(Direction.UP, Direction.Axis.X),
	UP_Z(Direction.UP, Direction.Axis.Z),
	NORTH_X(Direction.NORTH, Direction.Axis.X),
	NORTH_Y(Direction.NORTH, Direction.Axis.Y),
	SOUTH_X(Direction.SOUTH, Direction.Axis.X),
	SOUTH_Y(Direction.SOUTH, Direction.Axis.Y),
	EAST_Y(Direction.EAST, Direction.Axis.Y),
	EAST_Z(Direction.EAST, Direction.Axis.Z),
	WEST_Y(Direction.WEST, Direction.Axis.Y),
	WEST_Z(Direction.WEST, Direction.Axis.Z);

	public static final StringRepresentable.EnumCodec<ShutterOrientation> CODEC = StringRepresentable.fromEnum(ShutterOrientation::values);
	private static final ShutterOrientation[] VALUES = values();

	private final Direction exit;
	private final Direction.Axis normal;
	private final Direction.Axis width;
	private final String serializedName;

	ShutterOrientation(Direction exit, Direction.Axis normal) {
		if (exit.getAxis() == normal) {
			throw new IllegalArgumentException("sortie et normale de même axe : " + exit + ", " + normal);
		}
		this.exit = exit;
		this.normal = normal;
		this.width = third(exit.getAxis(), normal);
		this.serializedName = name().toLowerCase(Locale.ROOT);
	}

	private static Direction.Axis third(Direction.Axis a, Direction.Axis b) {
		for (Direction.Axis axis : Direction.Axis.values()) {
			if (axis != a && axis != b) {
				return axis;
			}
		}
		throw new IllegalArgumentException("axes identiques : " + a);
	}

	/** Direction dans laquelle le rideau se déroule depuis le caisson (case {@code k} du rideau en {@code caisson + k·sortie}). */
	public Direction exit() {
		return exit;
	}

	/** Axe de la normale du panneau (son épaisseur de 4/16). */
	public Direction.Axis normal() {
		return normal;
	}

	/** Axe de la largeur : celui le long duquel des caissons voisins de même orientation forment une seule porte. */
	public Direction.Axis width() {
		return width;
	}

	/**
	 * Orientation à 24 valeurs qui tourne le repère du modèle (sortie −Y, normale Z) sur celle-ci : base = sortie, dos = côté
	 * négatif de la normale. Sert aux variantes de modèle et à l'outil de construction (sélection, touches de rotation).
	 */
	public ShapeOrientation toShape() {
		return ShapeOrientation.fromBaseAndBack(exit, Direction.fromAxisAndDirection(normal, Direction.AxisDirection.NEGATIVE));
	}

	/** Orientation de la sortie et de l'axe de normale donnés (d'axes différents). */
	public static ShutterOrientation of(Direction exit, Direction.Axis normal) {
		for (ShutterOrientation orientation : VALUES) {
			if (orientation.exit == exit && orientation.normal == normal) {
				return orientation;
			}
		}
		throw new IllegalArgumentException("orientation impossible : sortie " + exit + ", normale " + normal);
	}

	/** Réduction d'une orientation à 24 valeurs : sortie = base, axe de normale = axe du dos (demi-tour autour de la sortie oublié). */
	public static ShutterOrientation of(ShapeOrientation shape) {
		return of(shape.base(), shape.north().getAxis());
	}

	/** Orientation obtenue en appliquant la rotation axiale {@code rotation} (désassemblage, fusion, plans). */
	public ShutterOrientation rotated(AxisRotation rotation) {
		return of(toShape().then(rotation));
	}

	/** Rotation vanilla autour de la verticale (structures, {@code Block#rotate}). */
	public ShutterOrientation rotated(Rotation rotation) {
		return rotated(ShapeOrientation.yaw(rotation));
	}

	/** Miroir vanilla : la sortie est réfléchie, l'axe de la normale ne change pas (le panneau est symétrique). */
	public ShutterOrientation mirrored(Mirror mirror) {
		return of(mirror.mirror(exit), normal);
	}

	@Override
	public String getSerializedName() {
		return serializedName;
	}
}
