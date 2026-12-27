package com.spacecraft.ship.joint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Géométrie d'une articulation dans le repère local de sa <b>base</b> (P9_DESIGN §5.2), logique pure (JUnit
 * {@code JointKinematicsTest}) : nature, point de l'axe {@code O} et direction unitaire {@code a}, en coordonnées de blocs
 * (le bloc local {@code (x, y, z)} occupe le cube {@code [x, x+1]×…}).
 *
 * <p>Mouvement articulaire {@link #motion} {@code J(θ)} : rotation d'angle θ autour de la droite {@code (O, a)} (main
 * droite) pour le rotor et la charnière, translation {@code θ·a} pour le piston. Avec {@code Z} = repère local de la tête
 * → repère local de la base à θ = 0, la tête est placée par {@code T(θ) = J(θ) ∘ Z} ({@link JointKinematics#headToBase}).
 *
 * <p>Géométrie à l'apparition (base en case {@code B}, face avant {@code f}, roulis {@code k}, tête dans la case {@code B + f}
 * avec les mêmes axes, {@link #spawn}) :
 * <ul>
 *   <li>rotor : {@code O = B + ½ + ½f} (centre de la face avant), {@code a = f} ;</li>
 *   <li>charnière : {@code O = B + ½ + f} (centre de la case de la tête), {@code a} = {@link #hingeAxis(Direction, int)}{@code (f, k)} :
 *       l'axe d'avant le roulis au roulis 0, tourné avec le roulis (FACING_ROLL_DESIGN) ;</li>
 *   <li>piston : {@code O = B + ½ + ½f}, {@code a = f}.</li>
 * </ul>
 * Une articulation déjà reliée garde l'axe sauvegardé dans son lien. {@link #hingeAxis(Direction, int)} ne tourne pas avec le bloc : une
 * base de charnière tournée avec sa grille note donc si son axe lui est opposé ({@link #hingeReversedAfter}).
 */
public record JointAxis(JointKind kind, Vector3dc origin, Vector3dc axis) {
	private static final Codec<Vector3dc> VECTOR = Codec.DOUBLE.listOf().comapFlatMap(list -> {
		if (list.size() != 3 || !list.stream().allMatch(Double::isFinite)) {
			return DataResult.error(() -> "vecteur invalide " + list);
		}
		return DataResult.success(new Vector3d(list.get(0), list.get(1), list.get(2)));
	}, v -> List.of(v.x(), v.y(), v.z()));

	public static final Codec<JointAxis> CODEC = RecordCodecBuilder.<JointAxis>create(instance -> instance.group(
		JointKind.CODEC.fieldOf("kind").forGetter(JointAxis::kind),
		VECTOR.fieldOf("origin").forGetter(JointAxis::origin),
		VECTOR.fieldOf("axis").forGetter(JointAxis::axis)
	).apply(instance, JointAxis::new)).validate(axis -> axis.axis().lengthSquared() > 1.0e-12
		? DataResult.success(axis) : DataResult.error(() -> "axe d'articulation nul"));

	public JointAxis {
		origin = new Vector3d(origin);
		Vector3d unit = new Vector3d(axis);
		double length = unit.length();
		axis = length > 1.0e-12 ? unit.div(length) : unit;
	}

	/** Axe de la charnière au roulis 0 (celui d'avant le roulis) : nord/sud et haut/bas → +X ; est/ouest → +Z. */
	public static Direction hingeAxis(Direction facing) {
		return facing.getAxis() == Direction.Axis.X ? Direction.SOUTH : Direction.EAST;
	}

	/** Axe de la charnière d'une base de face avant {@code facing} au roulis {@code roll} : {@link #hingeAxis(Direction)} tourné du roulis. */
	public static Direction hingeAxis(Direction facing, int roll) {
		return FacingRoll.rolled(facing, roll, hingeAxis(facing));
	}

	/**
	 * Charnière de face avant {@code facing} et de roulis {@code roll}, d'axe opposé à {@link #hingeAxis(Direction, int)} si
	 * {@code reversed}, tournée par {@code rotation} avec sa grille : son axe, tourné aussi, est-il opposé à celui de sa nouvelle
	 * orientation ?
	 */
	public static boolean hingeReversedAfter(Direction facing, int roll, boolean reversed, AxisRotation rotation) {
		ShapeOrientation turned = FacingRoll.orientation(facing, roll).then(rotation);
		return reversed != (rotation.apply(hingeAxis(facing, roll)) != hingeAxis(turned.north(), FacingRoll.roll(turned)));
	}

	/** Géométrie d'une tête créée par la base en {@code base}, face avant {@code facing}, au roulis 0. */
	public static JointAxis spawn(JointKind kind, BlockPos base, Direction facing) {
		return spawn(kind, base, facing, 0);
	}

	/** Géométrie d'une tête créée par la base en {@code base}, face avant {@code facing}, roulis {@code roll} (voir la classe). */
	public static JointAxis spawn(JointKind kind, BlockPos base, Direction facing, int roll) {
		double half = 0.5;
		Vector3d origin = new Vector3d(base.getX() + half, base.getY() + half, base.getZ() + half);
		Vector3d direction = new Vector3d(facing.getStepX(), facing.getStepY(), facing.getStepZ());
		return switch (kind) {
			case ROTOR, PISTON -> new JointAxis(kind, origin.fma(half, direction), direction);
			case HINGE -> {
				Direction hinge = hingeAxis(facing, roll);
				yield new JointAxis(kind, origin.add(direction), new Vector3d(hinge.getStepX(), hinge.getStepY(), hinge.getStepZ()));
			}
		};
	}

	/**
	 * Mouvement articulaire {@code J(θ)} dans le repère de la base : rotation autour de {@code (O, a)}, ou translation
	 * {@code θ·a}. {@code J(0)} est exactement l'identité ; {@code J(θ1) ∘ J(θ2) = J(θ1 + θ2)}.
	 */
	public LocalTransform motion(double value) {
		if (!kind.rotates()) {
			return new LocalTransform(new Quaterniond(), new Vector3d(axis).mul(value));
		}
		Quaterniond rotation = new Quaterniond().fromAxisAngleRad(axis.x(), axis.y(), axis.z(), value);
		// t = O − R·O : la droite (O, a) est fixe.
		Vector3d translation = rotation.transform(new Vector3d(origin)).negate().add(origin);
		return new LocalTransform(rotation, translation);
	}

	/** Même droite, sens opposé : une valeur {@code θ} y devient {@code −θ}. */
	public JointAxis reversed() {
		return new JointAxis(kind, origin, new Vector3d(axis).negate());
	}

	/** Même géométrie après réindexation de la base ({@code mapping} : ancien repère local de la base → nouveau). */
	public JointAxis mapped(LocalTransform mapping) {
		return new JointAxis(kind, mapping.apply(origin, new Vector3d()), mapping.applyDirection(axis, new Vector3d()));
	}

	/** Valeurs finies et axe unitaire. */
	public boolean isValid() {
		return origin.isFinite() && axis.isFinite() && Math.abs(axis.length() - 1.0) < 1.0e-6;
	}
}
