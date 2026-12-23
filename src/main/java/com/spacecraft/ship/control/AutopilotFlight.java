package com.spacecraft.ship.control;

import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.autopilot.AutopilotMath;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.physics.GravityField;
import net.minecraft.core.BlockPos;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Vol du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5, étapes 4 et 5), une fois par tick dans la préparation du contrôleur
 * ({@link ShipController}), après les commandes du pilote, avec la pose du début du tick et le but posé au pré-tick
 * ({@code AutopilotController#preTick}). Repère : celui de la commande engagée ({@code RemoteControlBlock#frame} de l'état à
 * {@link ShipControlState#autopilotPos}), jamais celui d'un poste occupé ou d'une session (revue du lot 5, I-2).
 * <ul>
 *   <li>vitesse visée vers le but ({@link AutopilotMath#desiredVelocity}), freinée selon la poussée qui s'oppose au déplacement et la
 *       gravité ({@link AutopilotMath#brakeAcceleration}) ; les amortisseurs, forcés, la rejoignent
 *       ({@link ShipControlState#autopilotVelocity}) ; aucune entrée de mouvement ;</li>
 *   <li>en gravité ({@code |g| ≥ 0,5 m/s²}) et vol à plat : haut de la commande contre la gravité, avant vers la direction
 *       horizontale du but (cap gardé près du but ou à moins de 5° de sa verticale) ; poussée vers le haut de la commande trop faible
 *       pour le poids : ticks comptés ({@link ShipControlState#autopilotStarvedTicks}), la coupure revient au pré-tick ;</li>
 *   <li>dans l'espace : avant vers le but, sans commande de roulis ; cap gardé près du but.</li>
 * </ul>
 * Freinage (revue du lot 5, I-1) : les composantes de la direction du but sous sin 1°, ou de décalage sous un mètre, ne comptent pas
 * ({@link AutopilotMath#ignoredComponent}). Poussée insuffisante : jugée dans le repère visé (avant vers le but, haut contre la gravité en vol à plat),
 * pas dans le repère actuel : un drone sans propulseurs latéraux qui tourne vers son but n'est pas coupé pendant qu'il tourne ; il
 * ne prend de la vitesse (freinage du repère actuel) qu'une fois tourné. En éperon (lot 7, {@link ShipControlState#autopilotRam}),
 * jamais coupé faute de poussée.
 *
 * <p>Mode cible (lot 7) : éperon, sans vol à plat (l'avant suit la vitesse visée, même en gravité). Le but posé au pré-tick est la
 * cible ; le vol vise son point d'interception ({@link AutopilotMath#interceptAim}), recalculé à chaque tick avec la vitesse de la
 * cible ({@link ShipControlState#autopilotTargetVelocity}), la vitesse actuelle du vaisseau et l'accélération de sa poussée avant ; la
 * vitesse visée y va à la vitesse maximale, sans freiner.
 *
 * <p>Rotation visée {@link AutopilotMath#angularCommand}, ramenée au repère du vaisseau dans la consigne des gyroscopes. Thread du
 * serveur ; vecteurs de travail propres (un seul appel à la fois).
 */
final class AutopilotFlight {
	private static final Vector3d GRAVITY = new Vector3d();
	private static final Vector3d GRAVITY_LOCAL = new Vector3d();
	private static final Vector3d TO_GOAL = new Vector3d();
	private static final Vector3d DIRECTION = new Vector3d();
	private static final Vector3d DIRECTION_LOCAL = new Vector3d();
	private static final Vector3d FORWARD_LOCAL = new Vector3d();
	private static final Vector3d UP_LOCAL = new Vector3d();
	private static final Vector3d RIGHT_LOCAL = new Vector3d();
	private static final Vector3d FORWARD = new Vector3d();
	private static final Vector3d UP = new Vector3d();
	private static final Vector3d WANTED_FORWARD = new Vector3d();
	private static final Vector3d WANTED_UP = new Vector3d();
	private static final Vector3d FRAME_UP = new Vector3d();
	private static final Vector3d FRAME_RIGHT = new Vector3d();
	private static final Vector3d AIMED_DIRECTION = new Vector3d();
	private static final Vector3d AIMED_GRAVITY = new Vector3d();
	private static final Vector3d OMEGA = new Vector3d();
	private static final Vector3d AIM = new Vector3d();
	private static final Quaterniond SEAT = new Quaterniond();
	private static final double SIN_VERTICAL_CONE = Math.sin(AutopilotMath.VERTICAL_CONE);

	private AutopilotFlight() {
	}

	/**
	 * Commandes du pilote automatique pour ce tick, si un but a été posé ({@link ShipControlState#hasAutopilotGoal}) : consigne de
	 * vitesse, rotation visée, entrée de mouvement annulée ; vrai s'il commande le vol. Sinon, rien ne change (commandes du pilote).
	 */
	static boolean apply(ShipEntity ship, ShipControlState control, long gameTime) {
		control.autopilotActive = false;
		BlockPos controlPos = control.autopilotPos();
		if (!control.hasAutopilotGoal(gameTime) || controlPos == null) {
			control.autopilotStarved = 0;
			return false;
		}
		long start = System.nanoTime();
		Quaterniondc rotation = ship.getTransform().rotation();
		Vector3d reference = control.autopilotReference();
		double mass = control.mass;
		boolean ram = control.autopilotRam();

		// Repère de la commande engagée : avant −Z et haut +Y du poste, dans le vaisseau puis dans le monde.
		SeatFrame.rotation(RemoteControlBlock.frame(ship.getBlockState(controlPos)), SEAT);
		SEAT.transform(FORWARD_LOCAL.set(0.0, 0.0, -1.0));
		SEAT.transform(UP_LOCAL.set(0.0, 1.0, 0.0));
		FORWARD_LOCAL.cross(UP_LOCAL, RIGHT_LOCAL);
		rotation.transform(FORWARD_LOCAL, FORWARD);
		rotation.transform(UP_LOCAL, UP);

		Vector3d goal = control.autopilotGoal();
		if (ram) {
			// Mode cible (lot 7) : point d'interception de la cible, recalculé à chaque tick depuis la vitesse actuelle et l'accélération
			// de la poussée avant (MissileGuidance, plafond : la vitesse maximale réglée).
			double forwardAcceleration = mass > 0.0 ? AutopilotMath.thrustAlong(control.maxThrust, FORWARD_LOCAL) / mass : 0.0;
			goal = AutopilotMath.interceptAim(reference, goal, control.autopilotTargetVelocity(), ship.getVelocity().length(), forwardAcceleration,
				control.autopilotSpeed(), AIM);
			control.noteAutopilotAim(goal, gameTime);
		}
		if (ShipSettings.gravityEnabled) {
			GravityField.at(ship.level(), reference.x, reference.y, reference.z, GRAVITY).add(ship.dock().frame(ship).vehicleGravity().pull());
		} else {
			GRAVITY.zero();
		}
		double gravity = GRAVITY.length();
		rotation.transformInverse(GRAVITY, GRAVITY_LOCAL);

		goal.sub(reference, TO_GOAL);
		double distance = TO_GOAL.length();
		if (distance > 1.0e-9) {
			DIRECTION.set(TO_GOAL).div(distance);
		} else {
			DIRECTION.zero();
		}
		rotation.transformInverse(DIRECTION, DIRECTION_LOCAL);
		double ignored = AutopilotMath.ignoredComponent(distance);
		double brake = AutopilotMath.brakeAcceleration(control.maxThrust, mass, DIRECTION_LOCAL, GRAVITY_LOCAL, ignored);
		AutopilotMath.desiredVelocity(reference, ship.getVelocity(), goal, control.autopilotSpeed(), brake, AutopilotMath.ARRIVAL_RADIUS, ram,
			control.autopilotVelocity);

		boolean starved = false;
		boolean turn;
		Vector3d wantedUp = null;
		if (gravity >= AutopilotMath.LEVEL_GRAVITY && control.autopilotLevel()) {
			// Vol à plat : haut contre la gravité ; poussée vers le haut de la commande (à plat) contre le poids.
			wantedUp = WANTED_UP.set(GRAVITY).div(-gravity);
			starved = !ram && AutopilotMath.thrustAlong(control.maxThrust, UP_LOCAL) < mass * gravity;
			WANTED_FORWARD.set(TO_GOAL).fma(-TO_GOAL.dot(wantedUp), wantedUp);
			if (distance <= AutopilotMath.HOLD_DISTANCE || WANTED_FORWARD.length() <= SIN_VERTICAL_CONE * distance) {
				// Cap gardé : l'avant actuel couché à l'horizontale (nez à la verticale : l'arrière du haut actuel).
				WANTED_FORWARD.set(FORWARD).fma(-FORWARD.dot(wantedUp), wantedUp);
				if (WANTED_FORWARD.lengthSquared() < 1.0e-2) {
					WANTED_FORWARD.set(UP).fma(-UP.dot(wantedUp), wantedUp).negate();
				}
			}
			turn = WANTED_FORWARD.lengthSquared() > 1.0e-12;
			if (turn) {
				WANTED_FORWARD.normalize();
			}
		} else {
			turn = distance > AutopilotMath.HOLD_DISTANCE;
			if (turn) {
				WANTED_FORWARD.set(DIRECTION);
			}
		}
		if (!ram && distance > AutopilotMath.ARRIVAL_RADIUS && brake < AutopilotMath.MIN_BRAKE) {
			// Freinage nul dans le repère actuel : poussée insuffisante seulement si le repère visé n'en a pas non plus.
			starved |= !turn || aimedBrake(control, mass, wantedUp, ignored) < AutopilotMath.MIN_BRAKE;
		}
		control.autopilotStarved = starved ? control.autopilotStarved + 1 : 0;

		if (turn) {
			double acceleration = AutopilotMath.angularAcceleration(control.maxTorque, control.inertia);
			AutopilotMath.angularCommand(FORWARD, UP, WANTED_FORWARD, wantedUp, Math.min(AutopilotMath.MAX_TURN_RATE, ShipSettings.maxAngularSpeed),
				acceleration, OMEGA);
		} else {
			OMEGA.zero();
		}
		rotation.transformInverse(OMEGA, control.targetOmega);
		control.moveCommand.zero();
		control.autopilotActive = true;
		AutopilotController.addSpent(System.nanoTime() - start);
		return true;
	}

	/**
	 * Freinage (m/s²) vers le but une fois le vaisseau tourné dans le repère visé : avant de la commande sur {@link #WANTED_FORWARD},
	 * haut sur {@code wantedUp} (vol à plat) ou sur le haut actuel redressé (espace, sans roulis). Direction du but et gravité y sont
	 * exprimées dans le repère du vaisseau tourné : composantes sur (avant, haut, droite) du repère visé reportées sur (avant, haut,
	 * droite) de la commande dans le vaisseau.
	 */
	private static double aimedBrake(ShipControlState control, double mass, @Nullable Vector3d wantedUp, double ignored) {
		if (wantedUp != null) {
			FRAME_UP.set(wantedUp);
		} else {
			FRAME_UP.set(UP).fma(-UP.dot(WANTED_FORWARD), WANTED_FORWARD);
			if (FRAME_UP.lengthSquared() < 1.0e-6) {
				// Haut actuel sur l'axe visé : n'importe quel haut perpendiculaire.
				FRAME_UP.set(FORWARD).fma(-FORWARD.dot(WANTED_FORWARD), WANTED_FORWARD);
			}
			FRAME_UP.normalize();
		}
		WANTED_FORWARD.cross(FRAME_UP, FRAME_RIGHT);
		inAimedFrame(DIRECTION, AIMED_DIRECTION);
		inAimedFrame(GRAVITY, AIMED_GRAVITY);
		return AutopilotMath.brakeAcceleration(control.maxThrust, mass, AIMED_DIRECTION, AIMED_GRAVITY, ignored);
	}

	/** {@code world} (repère monde) exprimé dans le repère du vaisseau une fois tourné dans le repère visé. */
	private static void inAimedFrame(Vector3d world, Vector3d dest) {
		double forward = world.dot(WANTED_FORWARD);
		double up = world.dot(FRAME_UP);
		double right = world.dot(FRAME_RIGHT);
		dest.set(FORWARD_LOCAL).mul(forward).fma(up, UP_LOCAL).fma(right, RIGHT_LOCAL);
	}
}
