package com.spacecraft.ship.dock;

import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.Direction;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Recalage d'un connecteur au verrouillage (P8_DESIGN §5.5, étape 2), logique pure (JUnit {@code DockSnapTest}) :
 * <ol>
 *   <li>rotation la plus courte qui oppose exactement la normale du connecteur déplacé à celle du connecteur fixe ;</li>
 *   <li>roulis autour de la normale arrondi au multiple de 90° le plus proche s'il en est à moins de
 *       {@code rollSnapDegrees} : l'orientation relative des deux grilles devient l'une des 24 rotations axiales (lien
 *       axial).</li>
 * </ol>
 * La translation (centres des faces confondus) est faite par l'appelant.
 */
public final class DockSnap {
	private DockSnap() {
	}

	/**
	 * Orientation recalée de la grille déplacée.
	 *
	 * @param rotation orientation monde visée de la grille déplacée
	 * @param axial    l'orientation relative est axiale ({@code relative} non null)
	 * @param relative rotation axiale « repère déplacé → repère fixe », si {@code axial}
	 */
	public record Result(Quaterniond rotation, boolean axial, @Nullable AxisRotation relative) {
	}

	/**
	 * @param movedRotation  orientation monde de la grille déplacée
	 * @param movedFacing    face avant du connecteur déplacé (repère de sa grille)
	 * @param fixedRotation  orientation monde de la grille fixe (identité pour le monde)
	 * @param fixedFacing    face avant du connecteur fixe (repère de sa grille)
	 */
	public static Result snap(Quaterniondc movedRotation, Direction movedFacing, Quaterniondc fixedRotation, Direction fixedFacing,
			double rollSnapDegrees) {
		Vector3d movedNormal = movedRotation.transform(axis(movedFacing));
		Vector3d target = fixedRotation.transform(axis(fixedFacing)).negate();
		Quaterniond correction = shortestArc(movedNormal, target);
		Quaterniond opposed = new Quaterniond(correction).mul(movedRotation).normalize();
		// Orientation relative « déplacé → fixe » ; seul reste un roulis autour de la normale.
		Quaterniond relative = new Quaterniond(fixedRotation).conjugate().mul(opposed).normalize();
		AxisRotation nearest = AxisRotation.nearest(relative);
		Quaterniond axial = nearest.toQuaternion();
		double angle = 2.0 * Math.acos(Math.min(1.0, Math.abs(axial.dot(relative))));
		if (angle <= Math.toRadians(rollSnapDegrees) && nearest.apply(movedFacing) == fixedFacing.getOpposite()) {
			return new Result(new Quaterniond(fixedRotation).mul(axial).normalize(), true, nearest);
		}
		return new Result(opposed, false, null);
	}

	/** Rotation la plus courte qui amène la direction unitaire {@code from} sur {@code to} (demi-tour : axe perpendiculaire). */
	static Quaterniond shortestArc(Vector3d from, Vector3d to) {
		double dot = from.dot(to);
		if (dot > 1.0 - 1.0e-12) {
			return new Quaterniond();
		}
		if (dot < -1.0 + 1.0e-12) {
			Vector3d perpendicular = Math.abs(from.x) < 0.9 ? new Vector3d(1, 0, 0) : new Vector3d(0, 1, 0);
			perpendicular.cross(from).normalize();
			return new Quaterniond().fromAxisAngleRad(perpendicular, Math.PI);
		}
		return new Quaterniond().rotationTo(from, to).normalize();
	}

	private static Vector3d axis(Direction direction) {
		return new Vector3d(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}
}
