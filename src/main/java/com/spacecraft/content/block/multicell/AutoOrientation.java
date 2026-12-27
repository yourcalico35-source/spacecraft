package com.spacecraft.content.block.multicell;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Orientation automatique d'un bloc de plusieurs cases à la pose (MULTICELL_DESIGN, décision 2). L'avant du modèle est sa face
 * nord ({@code z = 0}), son haut la face {@code +y}.
 */
public enum AutoOrientation {
	/**
	 * Machines, conteneurs, réservoirs, réacteurs, émetteurs, panneaux : haut du modèle = haut de la grille, avant vers le joueur
	 * ({@code fromBaseAndBack(DOWN, avant)}), quelle que soit la face cliquée.
	 */
	UPRIGHT,
	/**
	 * Propulseurs, outils, armes : l'avant sort de la face cliquée quand le clic touche une face pleine d'un support (le dos du bloc
	 * se pose contre elle, quel que soit l'angle du regard) ; sinon (bloc remplacé, face non pleine) l'avant suit le regard
	 * ({@code getNearestLookingDirection().getOpposite()}). Le haut reste en haut, ou suit la direction horizontale du joueur quand
	 * l'avant est vertical.
	 */
	FACE_OUT,
	/**
	 * Postes de pilotage (cockpit, COCKPIT_L_DESIGN §4.2) : haut du modèle = haut de la grille, avant dans le sens du regard
	 * horizontal du joueur ({@code of(horizontal, UP)}) : le pilote regarde comme le poseur, quelle que soit la face cliquée.
	 * {@link #UPRIGHT} tournerait au contraire l'avant vers le joueur.
	 */
	UPRIGHT_FORWARD,
	/**
	 * Tourelles : le bas du modèle se pose contre la face cliquée, sol, mur ou plafond, même si elle n'est pas pleine (comme le bloc
	 * d'une case) ; canon au repos dans le sens du regard sur un sol ou un plafond, vers le haut sur un mur. Sans face cliquée (bloc
	 * remplacé) : posé au sol.
	 */
	MOUNT_OUT;

	/** Orientation de la pose automatique sans face de support (repli sur le regard pour {@link #FACE_OUT}). */
	public ShapeOrientation orientation(Direction horizontal, Direction nearest) {
		return orientation(horizontal, nearest, null);
	}

	/**
	 * Orientation de la pose automatique.
	 *
	 * @param horizontal direction horizontale du regard du joueur ({@code getHorizontalDirection})
	 * @param nearest direction la plus proche du regard ({@code getNearestLookingDirection})
	 * @param support face pleine cliquée d'un support (normale sortante, vers la case posée), ou null ; seuls {@link #FACE_OUT} et
	 *     {@link #MOUNT_OUT} la lisent
	 */
	public ShapeOrientation orientation(Direction horizontal, Direction nearest, @Nullable Direction support) {
		return orientation(horizontal, nearest, support, support);
	}

	/**
	 * Comme {@link #orientation(Direction, Direction, Direction)} ; {@code clicked} : face cliquée d'un support, pleine ou non, ou null (bloc
	 * remplacé) ; seul {@link #MOUNT_OUT} la lit.
	 */
	public ShapeOrientation orientation(Direction horizontal, Direction nearest, @Nullable Direction support, @Nullable Direction clicked) {
		return switch (this) {
			case UPRIGHT -> ShapeOrientation.fromBaseAndBack(Direction.DOWN, horizontal.getOpposite());
			case UPRIGHT_FORWARD -> of(horizontal, Direction.UP);
			case FACE_OUT -> {
				Direction front = support != null ? support : nearest.getOpposite();
				Direction up = front.getAxis().isVertical() ? horizontal : Direction.UP;
				yield of(front, up);
			}
			case MOUNT_OUT -> {
				Direction mount = clicked != null ? clicked : Direction.UP;
				yield of(mount.getAxis().isVertical() ? horizontal : Direction.UP, mount);
			}
		};
	}

	/** Orientation dont l'avant (nord du modèle) va en {@code front} et le haut en {@code up}, d'axes différents. */
	public static ShapeOrientation of(Direction front, Direction up) {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			if (orientation.north() == front && orientation.up() == up) {
				return orientation;
			}
		}
		throw new IllegalArgumentException("avant et haut de même axe : " + front + ", " + up);
	}
}
