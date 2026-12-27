package com.spacecraft.space.gravity;

import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;

/**
 * L'attraction d'un générateur en une phrase (P6B_DESIGN §22) : la direction la plus proche parmi les six du bloc, puis l'écart vers les
 * voisines, « Tire vers le bas, 30° vers l'avant ». Entre deux aussi proches, celle du bas ou de l'avant plutôt que le côté. Haut et bas
 * sont ceux de la grille ; avant, arrière, gauche et droite ceux du bloc, comme sur les boutons ; un bloc couché tire vers son dos, ou vers
 * sa face s'il est retourné par l'angle.
 */
public final class GravityPullText {
	private static final String KEY = "gui.spacecraft.gravity.pull.";

	private GravityPullText() {
	}

	/** Phrase de l'attraction {@code pull} sous l'intensité {@code strength} (g) : négative, elle pousse dans l'autre sens. */
	public static Component of(GravityPull pull, float strength) {
		if (strength == 0.0F) {
			return Component.translatable(KEY + "none");
		}
		int forward = pull.forwardTilt();
		int side = pull.sideTilt();
		if (strength < 0.0F) {
			forward = GravityPull.wrap(forward + 180);
			side = GravityPull.wrap(-side);
		}
		if (Math.abs(side) > 90) {
			// Au-delà du quart de tour, le même vecteur s'écrit par l'autre côté.
			forward = GravityPull.wrap(forward + 180);
			side = (side > 0 ? 180 : -180) - side;
		}
		// Tour vers l'avant (ou vers l'arrière) : bas du bloc, avant, haut, arrière. À 45° juste, on garde la première.
		Direction toward = forward >= 0 ? pull.forward() : pull.forward().getOpposite();
		Direction[] turn = {pull.down(), toward, pull.down().getOpposite(), toward.getOpposite()};
		int quarter = (Math.abs(forward) + 44) / 90;
		int rest = Math.abs(forward) - 90 * quarter;
		Component main = name(pull, turn[quarter]);
		Component next = rest == 0 ? null : name(pull, turn[quarter + Integer.signum(rest)]);
		int along = Math.abs(rest);
		if (side == 0) {
			return next == null ? straight(main) : tilted(main, along, next);
		}
		Component lateral = name(pull, side > 0 ? pull.right() : pull.right().getOpposite());
		int across = Math.abs(side);
		if (!sideIsNearer(along, across)) {
			return next == null ? tilted(main, across, lateral) : Component.translatable(KEY + "tilted_twice", main, along, next, across, lateral);
		}
		if (across == 90) {
			return straight(lateral);
		}
		return next == null ? tilted(lateral, 90 - across, main) : Component.translatable(KEY + "between", lateral, 90 - across, main, next);
	}

	/**
	 * Le côté est-il plus proche du vecteur que la première direction du tour ? Leurs parts sont {@code sin(across)} et
	 * {@code cos(across)·cos(along)} : penché aussi vers l'avant, le côté l'emporte avant 45°.
	 */
	private static boolean sideIsNearer(int along, int across) {
		double side = Math.sin(Math.toRadians(across));
		return side > Math.cos(Math.toRadians(across)) * Math.cos(Math.toRadians(along)) + 1.0E-9;
	}

	private static Component straight(Component main) {
		return Component.translatable(KEY + "straight", main);
	}

	private static Component tilted(Component main, int degrees, Component toward) {
		return Component.translatable(KEY + "tilted", main, degrees, toward);
	}

	private static Component name(GravityPull pull, Direction direction) {
		String name;
		if (direction == Direction.DOWN) {
			name = "down";
		} else if (direction == Direction.UP) {
			name = "up";
		} else if (direction == pull.forward()) {
			name = "forward";
		} else if (direction == pull.forward().getOpposite()) {
			name = "backward";
		} else if (direction == pull.right()) {
			name = "right";
		} else if (direction == pull.right().getOpposite()) {
			name = "left";
		} else {
			name = direction == pull.down() ? "back_face" : "front_face";
		}
		return Component.translatable(KEY + "to." + name);
	}
}
