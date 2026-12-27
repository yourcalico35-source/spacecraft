package com.spacecraft.space.gravity;

import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Direction dans laquelle tire un générateur de gravité (P6B_DESIGN §22), dans le repère de sa grille : l'arrière de son bloc
 * ({@code down}), incliné de deux angles entiers en degrés. {@code f} vers l'avant du bloc ({@code forward}, le haut de son modèle),
 * {@code s} vers sa droite :
 *
 * <pre>vecteur = cos(s)·(cos(f)·down + sin(f)·forward) + sin(s)·right</pre>
 *
 * Unitaire. Le client et le serveur le calculent chacun, au bit près, à partir des mêmes entiers : {@link StrictMath}, et des quarts de
 * tour exacts. À 0°, c'est donc exactement la face du bloc ; à 90° et 180°, exactement une autre face. Immuable : calculé une fois par
 * réglage, puis partagé par tous les calculs.
 */
public final class GravityPull {
	private static final GravityPull[] STRAIGHT = new GravityPull[Direction.values().length];

	static {
		for (Direction down : Direction.values()) {
			STRAIGHT[down.ordinal()] = new GravityPull(down, anyForward(down), 0, 0);
		}
	}

	private final Direction down;
	private final Direction forward;
	private final Direction right;
	private final int forwardTilt;
	private final int sideTilt;
	private final Vec3 vector;

	private GravityPull(Direction down, Direction forward, int forwardTilt, int sideTilt) {
		this.down = down;
		this.forward = forward;
		this.right = cross(down, forward);
		this.forwardTilt = forwardTilt;
		this.sideTilt = sideTilt;
		double alongDown = cos(sideTilt) * cos(forwardTilt);
		double alongForward = cos(sideTilt) * sin(forwardTilt);
		double alongRight = sin(sideTilt);
		this.vector = new Vec3(
			component(alongDown * down.getStepX(), alongForward * forward.getStepX(), alongRight * right.getStepX()),
			component(alongDown * down.getStepY(), alongForward * forward.getStepY(), alongRight * right.getStepY()),
			component(alongDown * down.getStepZ(), alongForward * forward.getStepZ(), alongRight * right.getStepZ()));
	}

	/** Sans inclinaison : tire vers {@code down}. */
	public static GravityPull straight(Direction down) {
		return STRAIGHT[down.ordinal()];
	}

	/**
	 * Bas du bloc {@code down}, incliné de {@code forwardTilt} vers {@code forward} et de {@code sideTilt} vers la droite (degrés, ramenés
	 * dans ]−180, 180]). Un avant qui n'est pas perpendiculaire au bas (paquet forgé) est remplacé.
	 */
	public static GravityPull of(Direction down, Direction forward, int forwardTilt, int sideTilt) {
		return new GravityPull(down, forward.getAxis() == down.getAxis() ? anyForward(down) : forward, wrap(forwardTilt), wrap(sideTilt));
	}

	/** Angle ramené dans ]−180, 180]. */
	public static int wrap(int degrees) {
		int turned = Math.floorMod(degrees, 360);
		return turned > 180 ? turned - 360 : turned;
	}

	/** Bas du bloc : l'opposé de sa face avant. */
	public Direction down() {
		return down;
	}

	/** Avant du bloc : le haut de son modèle ; posé au sol, la direction où regardait le joueur. */
	public Direction forward() {
		return forward;
	}

	/** Droite du bloc, pour qui regarde vers l'avant la tête du côté de la face. */
	public Direction right() {
		return right;
	}

	/** Inclinaison vers l'avant (degrés, négative : vers l'arrière). */
	public int forwardTilt() {
		return forwardTilt;
	}

	/** Inclinaison vers la droite (degrés, négative : vers la gauche). */
	public int sideTilt() {
		return sideTilt;
	}

	/** Vecteur unitaire de l'attraction (repère de la grille). */
	public Vec3 vector() {
		return vector;
	}

	/** Part vers le bas de la grille, dans [−1, 1] : la seule qui compte dans le monde. */
	public double downShare() {
		return 0.0 - vector.y;
	}

	private static double component(double a, double b, double c) {
		// Un zéro négatif serait un autre nombre pour equals, et pour un paquet.
		return a + b + c + 0.0;
	}

	private static double sin(int degrees) {
		return switch (degrees) {
			case 0, 180, -180 -> 0.0;
			case 90 -> 1.0;
			case -90 -> -1.0;
			default -> StrictMath.sin(degrees * (Math.PI / 180.0));
		};
	}

	private static double cos(int degrees) {
		return switch (degrees) {
			case 0 -> 1.0;
			case 90, -90 -> 0.0;
			case 180, -180 -> -1.0;
			default -> StrictMath.cos(degrees * (Math.PI / 180.0));
		};
	}

	/** Produit vectoriel de deux directions perpendiculaires. */
	private static Direction cross(Direction a, Direction b) {
		int x = a.getStepY() * b.getStepZ() - a.getStepZ() * b.getStepY();
		int y = a.getStepZ() * b.getStepX() - a.getStepX() * b.getStepZ();
		int z = a.getStepX() * b.getStepY() - a.getStepY() * b.getStepX();
		return Direction.getNearest(x, y, z, a);
	}

	private static Direction anyForward(Direction down) {
		return down.getAxis().isVertical() ? Direction.SOUTH : Direction.UP;
	}

	/** Même direction du bloc et mêmes angles. */
	public boolean is(Direction down, Direction forward, int forwardTilt, int sideTilt) {
		return this.down == down && this.forward == forward && this.forwardTilt == forwardTilt && this.sideTilt == sideTilt;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof GravityPull pull && is(pull.down, pull.forward, pull.forwardTilt, pull.sideTilt);
	}

	@Override
	public int hashCode() {
		return ((down.ordinal() * 31 + forward.ordinal()) * 31 + forwardTilt) * 31 + sideTilt;
	}

	@Override
	public String toString() {
		return "GravityPull[" + down + ", avant " + forward + ", " + forwardTilt + "°, " + sideTilt + "°]";
	}
}
