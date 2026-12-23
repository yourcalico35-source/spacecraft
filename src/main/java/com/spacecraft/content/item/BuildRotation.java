package com.spacecraft.content.item;

import com.spacecraft.ship.math.AxisRotation;
import java.util.Set;
import net.minecraft.core.Direction;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Rotation des blocs de l'outil de construction à la Space Engineers (ARMOR_SHAPES_DESIGN, « Rotation à la Space Engineers ») :
 * trois axes relatifs à la vue, ramenés à la grille (monde, ou repère local du vaisseau), un quart de tour par touche. Calcul pur,
 * partagé par le client (touches, repère dessiné autour de l'aperçu) et les tests.
 *
 * <p>Le repère de la caméra (droite, haut, arrière : vers l'œil) est ramené à la rotation axiale la plus proche, si bien que les
 * trois axes restent orthogonaux quel que soit le regard. Sens « + » (règle de la main droite) choisis pour que la position de la
 * touche dise le mouvement de la face visible :
 * <ul>
 *   <li>{@link Axis#YAW lacet} autour du haut : + (Page ↓, à droite) pousse la face proche vers la droite, − (Suppr, à gauche) vers
 *       la gauche ;</li>
 *   <li>{@link Axis#PITCH tangage} autour de la gauche : + (Début, en haut) lève la face proche, − (Fin, en bas) l'abaisse ;</li>
 *   <li>{@link Axis#ROLL roulis} autour de l'arrière (vers l'œil) : + (Inser, à gauche) penche le haut vers la gauche (sens
 *       antihoraire à l'écran), − (Page ↑, à droite) vers la droite.</li>
 * </ul>
 * Les deux touches d'une paire se compensent. Depuis une orientation quelconque, 18 des 24 orientations sont à deux appuis au plus,
 * les 6 demi-tours autour d'une diagonale d'arête à trois (JUnit {@code BuildRotationTest}).
 */
public final class BuildRotation {
	/** Écart de score (trace, 3 au plus) en deçà duquel le repère précédent est gardé : pas de bascule au moindre frémissement. */
	public static final double HYSTERESIS = 0.15;

	/** Les trois axes de rotation, dans l'ordre de la légende. */
	public enum Axis {
		/** Autour du haut de la vue. */
		YAW,
		/** Autour de la gauche de la vue. */
		PITCH,
		/** Autour de l'axe de la vue, orienté vers l'œil. */
		ROLL
	}

	private BuildRotation() {
	}

	/**
	 * Repère de la vue ramené à la grille : rotation axiale qui envoie l'est (droite canonique), le haut et le sud (arrière canonique,
	 * vers l'œil) sur les axes de grille les plus proches de la droite, du haut et de l'arrière de la caméra, exprimés dans le repère de
	 * la grille. {@code previous} (même grille) est gardé tant qu'il reste à moins de {@link #HYSTERESIS} du meilleur.
	 */
	public static AxisRotation snap(Vector3dc right, Vector3dc up, Vector3dc back, @Nullable AxisRotation previous) {
		AxisRotation best = AxisRotation.IDENTITY;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (AxisRotation candidate : AxisRotation.ALL) {
			double score = score(candidate, right, up, back);
			if (score > bestScore) {
				bestScore = score;
				best = candidate;
			}
		}
		if (previous != null && score(previous, right, up, back) >= bestScore - HYSTERESIS) {
			return previous;
		}
		return best;
	}

	/** Trace de Mᵀ·C, C ayant pour colonnes droite, haut, arrière : maximiser revient à minimiser ‖M − C‖. */
	private static double score(AxisRotation m, Vector3dc right, Vector3dc up, Vector3dc back) {
		Vector3dc[] columns = {right, up, back};
		double score = 0.0;
		for (int column = 0; column < 3; column++) {
			Vector3dc c = columns[column];
			score += m.get(0, column) * c.x() + m.get(1, column) * c.y() + m.get(2, column) * c.z();
		}
		return score;
	}

	/** Direction de grille du sens « + » de l'axe, pour le repère {@code frame} ({@link #snap}). */
	public static Direction plus(AxisRotation frame, Axis axis) {
		return frame.apply(switch (axis) {
			case YAW -> Direction.UP;
			case PITCH -> Direction.WEST;
			case ROLL -> Direction.SOUTH;
		});
	}

	/**
	 * Direction horizontale du regard dans la grille du repère {@code frame} ({@link #snap}) : l'avant de la caméra ; regard plus
	 * vertical qu'horizontal : le haut de la caméra en plongée, son bas en contre-plongée, qui pointent alors vers l'avant horizontal.
	 * Toujours horizontale dans la grille (l'image d'un axe perpendiculaire à l'avant vertical).
	 */
	public static Direction horizontalLook(AxisRotation frame) {
		Direction forward = frame.apply(Direction.NORTH);
		if (forward.getAxis().isHorizontal()) {
			return forward;
		}
		return frame.apply(forward == Direction.DOWN ? Direction.UP : Direction.DOWN);
	}

	/** Axe orienté du quart de tour : celui du sens « + », ou son opposé pour « − ». */
	public static Direction turnAxis(AxisRotation frame, Axis axis, boolean plus) {
		Direction direction = plus(frame, axis);
		return plus ? direction : direction.getOpposite();
	}

	/**
	 * Face d'un bloc à orientation simple ({@code FACING} à six directions, {@code HORIZONTAL_FACING} à quatre) après un quart de tour
	 * autour de {@code axis} ; null si elle ne change pas (axe de la face) ou si le résultat n'est pas permis ({@code allowed} : faces
	 * que la liste de construction et la propriété admettent).
	 */
	public static @Nullable Direction rotateFacing(Direction facing, Direction axis, Set<Direction> allowed) {
		Direction next = AxisRotation.quarterTurn(axis).apply(facing);
		return next == facing || !allowed.contains(next) ? null : next;
	}
}
