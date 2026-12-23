package com.spacecraft.logic;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import net.minecraft.core.Direction;

/**
 * Repère de la face avant d'un bloc orienté, vu par un joueur qui la regarde (P9_DESIGN §6.3, §6.5 ; FACING_ROLL_DESIGN), logique
 * pure testée en JUnit : directions « droite » et « haut » de la face, en coordonnées de grille. C'est le repère du modèle tourné
 * par l'orientation du bloc (face et roulis) : haut = image du haut du modèle, droite = image de l'ouest du modèle (le modèle
 * regarde le nord : un joueur qui le regarde a l'ouest à sa droite). Le dessin du modèle et ce repère coïncident donc toujours.
 * <ul>
 *   <li>face horizontale {@code F} au roulis 0 : haut = {@link Direction#UP}, droite = {@code F.getCounterClockWise()} ;</li>
 *   <li>face vers le haut au roulis 0 (rotation {@code x = 270} du modèle) : haut = sud, droite = ouest ;</li>
 *   <li>face vers le bas au roulis 0 ({@code x = 90}) : haut = nord, droite = ouest.</li>
 * </ul>
 * Sert au capteur (étendues gauche/droite/haut/bas) et au panneau de boutons ({@link ButtonPanelLayout}). Avant le roulis, le
 * capteur face vers le haut avait le repère haut = nord, droite = est ({@link SensorBox#fromLegacy} : migration de ses étendues).
 */
public final class FaceFrame {
	private FaceFrame() {
	}

	/** Droite de la face avant d'un bloc d'orientation {@code orientation}, pour un joueur qui la regarde. */
	public static Direction right(ShapeOrientation orientation) {
		return orientation.rotation().apply(Direction.WEST);
	}

	/** Haut de la face avant d'un bloc d'orientation {@code orientation}, pour un joueur qui la regarde. */
	public static Direction up(ShapeOrientation orientation) {
		return orientation.rotation().apply(Direction.UP);
	}

	/** Droite de la face {@code facing} au roulis 0. */
	public static Direction right(Direction facing) {
		return right(FacingRoll.orientation(facing, 0));
	}

	/** Haut de la face {@code facing} au roulis 0. */
	public static Direction up(Direction facing) {
		return up(FacingRoll.orientation(facing, 0));
	}

	/**
	 * Coordonnée du point le long de {@code direction}, ramenée dans [0, 1] croissant vers elle : {@code x} pour l'est,
	 * {@code 1 − x} pour l'ouest, etc.
	 */
	static double component(Direction direction, double x, double y, double z) {
		double value = switch (direction.getAxis()) {
			case X -> x;
			case Y -> y;
			case Z -> z;
		};
		return direction.getAxisDirection() == Direction.AxisDirection.POSITIVE ? value : 1.0 - value;
	}
}
