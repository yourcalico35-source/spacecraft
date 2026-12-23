package com.spacecraft.ship.control;

import com.spacecraft.camera.OrbitMath;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.PilotSeatBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/**
 * Repère d'un poste de commande dans le repère du vaisseau. Le repère du poste est celui d'une caméra vanilla : avant {@code −Z},
 * haut {@code +Y}, droite {@code +X}. Sa rotation vers le vaisseau est l'orientation du poste ({@link ControlSeat#seatOrientation},
 * l'une des 24) : l'avant va sur son {@link ShapeOrientation#north()}, le haut sur son {@link ShapeOrientation#up()}, comme les
 * décalages des blocs à empreinte ({@link ShapeOrientation#rotation()}). Un siège à {@code FACING} a l'orientation de sa direction
 * ({@link #orientationOf}) : tourné vers le bas ou le haut, son « haut » va vers le nord ou le sud (comme la face supérieure du
 * modèle tourné de 90° autour de X).
 *
 * <p>Toutes ces rotations sont des quarts de tour : une commande sur un axe du siège reste une commande sur un seul
 * axe du vaisseau (au signe près), ce qui rend l'allocation de poussée triviale (ARCHITECTURE §3.3).
 *
 * <p>L'œil de l'occupant dépend du poste ({@link ControlSeat#eyeUp}, {@link ControlSeat#eyeBack}) : dans la cabine du poste
 * fermé, sur l'assise du siège ouvert. Le même calcul sert aux sièges de la grille du monde (positions du monde).
 */
public final class SeatFrame {
	/**
	 * Œil du pilote du poste de pilotage (COCKPIT_L_DESIGN §4.4), au-dessus du centre de la case du siège, repère du poste : assis
	 * comme au siège de pilotage, coussin à {@link PilotSeatBlock#SEAT_TOP_PX} px et œil à {@link PilotSeatBlock#SEATED_EYE} bloc
	 * au-dessus, soit 0,9675 : dans la case de la verrière, au-dessus de la case du siège. Aussi l'œil par défaut d'un état qui n'est
	 * plus un poste ({@link ControlSeat#orDefault}).
	 */
	public static final double COCKPIT_EYE_UP = PilotSeatBlock.SEAT_TOP_PX / 16.0 + PilotSeatBlock.SEATED_EYE - 0.5;
	/**
	 * Recul de l'œil du pilote derrière le centre de la case du siège (1 px) : la tête reste dans la colonne arrière quand le pilote
	 * se penche en avant.
	 */
	public static final double COCKPIT_EYE_BACK = 1.0 / 16.0;
	/**
	 * Composante horizontale (monde) de l'avant d'un poste sous laquelle son lacet vient seulement du haut du poste
	 * ({@link #riderYaw}) : l'avant est vertical, sa composante horizontale n'est que le bruit de la pose (de l'ordre de 1e-16).
	 */
	public static final double VERTICAL_FRONT_EPSILON = 1.0e-6;
	/**
	 * Composante horizontale de l'avant au-delà de laquelle le lacet vient seulement de l'avant ({@link #riderYaw}) : 0,05, soit
	 * un avant à moins de 2,9° de la verticale. Entre les deux, mélange pondéré.
	 */
	public static final double VERTICAL_FRONT_BLEND = 0.05;
	/** Rotation poste → vaisseau de chaque orientation, par ordinal. */
	private static final Quaterniondc[] ROTATIONS = buildRotations();

	private SeatFrame() {
	}

	/** Rotation poste → vaisseau de l'orientation {@code orientation} (modèle → grille). */
	public static Quaterniond rotation(ShapeOrientation orientation, Quaterniond dest) {
		return dest.set(ROTATIONS[orientation.ordinal()]);
	}

	/**
	 * Orientation d'un siège à {@code FACING} tourné vers {@code facing} (sans roulis) : l'avant va sur {@code facing} ; le haut
	 * reste en haut pour un siège horizontal, va vers le nord pour un siège tourné vers le bas et vers le sud pour un siège
	 * tourné vers le haut.
	 */
	public static ShapeOrientation orientationOf(Direction facing) {
		return switch (facing) {
			case NORTH -> ShapeOrientation.NORTH_UP;
			case SOUTH -> ShapeOrientation.SOUTH_UP;
			case EAST -> ShapeOrientation.EAST_UP;
			case WEST -> ShapeOrientation.WEST_UP;
			case DOWN -> ShapeOrientation.DOWN_NORTH;
			case UP -> ShapeOrientation.UP_SOUTH;
		};
	}

	/** Repère du poste d'état {@code state} ({@link ControlSeat#orDefault} : face avant d'un état qui n'est plus un poste). */
	public static ShapeOrientation orientation(BlockState state) {
		return ControlSeat.orDefault(state).seatOrientation(state);
	}

	/**
	 * Œil de l'occupant du poste d'état {@code state} en {@code seat} (sa case principale), dans le repère de la grille
	 * (coordonnées locales du vaisseau, ou du monde pour un siège de la grille du monde).
	 */
	public static Vector3d eyeLocal(BlockPos seat, BlockState state, Vector3d dest) {
		ControlSeat block = ControlSeat.orDefault(state);
		return eyeLocal(seat, block.seatOrientation(state), block.eyeUp(), block.eyeBack(), dest);
	}

	/**
	 * Œil à {@code up} au-dessus du centre de la case {@code seat} et {@code back} en arrière, repère du poste d'orientation
	 * {@code orientation}.
	 */
	public static Vector3d eyeLocal(BlockPos seat, ShapeOrientation orientation, double up, double back, Vector3d dest) {
		rotation(orientation, new Quaterniond()).transform(dest.set(0.0, up, back));
		return dest.add(seat.getX() + 0.5, seat.getY() + 0.5, seat.getZ() + 0.5);
	}

	/**
	 * Consigne de translation dans le repère du vaisseau ; chaque composante est dans [-1, 1].
	 * Repère du siège : droite +X, haut +Y, avant −Z.
	 */
	public static Vector3d moveToLocal(PilotInput input, ShapeOrientation orientation, Vector3d dest) {
		dest.set(input.right(), input.up(), -input.forward());
		return round(rotation(orientation, new Quaterniond()).transform(dest));
	}

	/**
	 * Lacet (degrés, convention vanilla) de l'occupant d'un poste d'avant {@code f} et de haut {@code u} (unitaires, monde), pour
	 * {@code ShipEntity#positionRider}. Avant horizontal (composante horizontale ≥ {@value #VERTICAL_FRONT_BLEND}) : celui de
	 * l'avant, {@code atan2(−f.x, f.z)}. Avant vertical (composante horizontale sous {@value #VERTICAL_FRONT_EPSILON}) : celui du
	 * haut du poste, qui donne le haut de l'image (regard vers le haut : haut de l'image derrière le lacet ; vers le bas : devant),
	 * {@code atan2(−s·u.x, s·u.z)} avec {@code s = −signe(f.y)}. Entre les deux, cap des deux directions horizontales normées,
	 * pondérées par {@code w = smoothstep(0 ; 0,05 ; |f horizontal|)} pour l'avant et {@code 1 − w} pour le haut : un avant presque
	 * vertical (vaisseau qui tangue au repos, poste tourné vers le ciel) ne fait plus pivoter le corps d'un tick à l'autre. Les deux
	 * cas extrêmes gardent leurs formules exactes, donc les 6 orientations historiques sur un vaisseau de niveau leurs valeurs bit à
	 * bit. Seul un avant à moins de 3° au-delà de la verticale (boucle) retourne encore le cap, là où ses deux directions s'opposent :
	 * une caméra vanilla, sans roulis, ne peut pas passer la verticale autrement.
	 */
	public static double riderYaw(double fx, double fy, double fz, double ux, double uy, double uz) {
		double horizontal = Math.hypot(fx, fz);
		if (horizontal >= VERTICAL_FRONT_BLEND) {
			return Math.toDegrees(Math.atan2(-fx, fz));
		}
		double sign = fy > 0.0 ? -1.0 : 1.0;
		if (horizontal < VERTICAL_FRONT_EPSILON) {
			return Math.toDegrees(Math.atan2(-sign * ux, sign * uz));
		}
		double w = OrbitMath.smoothstep(0.0, VERTICAL_FRONT_BLEND, horizontal);
		double hx = w * fx / horizontal;
		double hz = w * fz / horizontal;
		double top = Math.hypot(ux, uz);
		if (top > 1.0e-12) {
			hx += (1.0 - w) * sign * ux / top;
			hz += (1.0 - w) * sign * uz / top;
		}
		if (hx * hx + hz * hz < 1.0e-18) {
			// Directions opposées à poids égaux (avant juste au-delà de la verticale) : celle du haut.
			return Math.toDegrees(Math.atan2(-sign * ux, sign * uz));
		}
		return Math.toDegrees(Math.atan2(-hx, hz));
	}

	/**
	 * Consigne de rotation (fraction de la vitesse angulaire maximale) dans le repère du vaisseau. Règle de la main
	 * droite dans le repère du siège : tangage vers le haut = +X, lacet à droite = −Y, roulis à droite = −Z.
	 */
	public static Vector3d rotationToLocal(PilotInput input, ShapeOrientation orientation, Vector3d dest) {
		dest.set(input.pitch(), -input.yaw(), -input.roll());
		return round(rotation(orientation, new Quaterniond()).transform(dest));
	}

	/** Les quarts de tour en double laissent des résidus de l'ordre de 1e-17 : on les ramène à 0. */
	private static Vector3d round(Vector3d v) {
		v.x = Math.abs(v.x) < 1.0e-9 ? 0.0 : v.x;
		v.y = Math.abs(v.y) < 1.0e-9 ? 0.0 : v.y;
		v.z = Math.abs(v.z) < 1.0e-9 ? 0.0 : v.z;
		return v;
	}

	/**
	 * Quaternions des 24 orientations, tirés de leur base {@link ShapeOrientation#rotation()}. Les 6 orientations des sièges à
	 * {@code FACING} ({@link #orientationOf}) gardent, bit à bit, les quaternions qu'elles avaient avant les 24 orientations
	 * ({@link #facingRotation}) : vue, commandes et prédiction de ces sièges ne changent pas d'un ulp.
	 */
	private static Quaterniondc[] buildRotations() {
		ShapeOrientation[] orientations = ShapeOrientation.values();
		Quaterniondc[] rotations = new Quaterniondc[orientations.length];
		for (ShapeOrientation orientation : orientations) {
			rotations[orientation.ordinal()] = orientation.rotation().toQuaternion();
		}
		for (Direction facing : Direction.values()) {
			rotations[orientationOf(facing).ordinal()] = facingRotation(facing, new Quaterniond());
		}
		return rotations;
	}

	/**
	 * Rotation historique d'un siège tourné vers {@code facing}. Autour de X, on passe par {@code rotationAxis} :
	 * {@code Quaterniond#rotationX} de JOML 1.10.8 (livré avec le jeu) écrit le cosinus dans {@code z} au lieu de {@code w}.
	 */
	private static Quaterniond facingRotation(Direction facing, Quaterniond dest) {
		return switch (facing) {
			case NORTH -> dest.identity();
			case SOUTH -> dest.rotationY(Math.PI);
			case EAST -> dest.rotationY(-Math.PI / 2.0);
			case WEST -> dest.rotationY(Math.PI / 2.0);
			case DOWN -> dest.rotationAxis(-Math.PI / 2.0, 1.0, 0.0, 0.0);
			case UP -> dest.rotationAxis(Math.PI / 2.0, 1.0, 0.0, 0.0);
		};
	}
}
