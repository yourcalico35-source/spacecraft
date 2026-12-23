package com.spacecraft.ship.control;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.physics.ShipPhysics;
import java.util.Arrays;
import net.minecraft.core.Direction;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Paramètres du vol d'un vaisseau piloté, tels que le serveur les a préparés pour le tick (P8_DESIGN §8.1, lot E) : poussée
 * disponible par direction (efficacité de l'air, énergie et carburant compris), couple des gyroscopes, masse, inertie et
 * centre de masse, orientation du poste du pilote et drapeaux. Envoyés au seul pilote aux commandes
 * ({@code ShipFlightModelPayload}) ; le modèle de vol client ({@link PredictedFlight}) en a besoin pour donner les mêmes
 * forces que {@link ShipController}.
 *
 * <p>Valeurs en double (et non en float comme prévu au §10) : la parité de la prédiction se mesure à 1e-9 près.
 *
 * @param maxThrust    poussée disponible par direction de poussée, indexée par {@link Direction#ordinal()} (N) ; copie
 *                     défensive à la construction, à ne pas modifier
 * @param maxTorque    couple maximal par axe (N·m)
 * @param mass         masse vue par le contrôleur (kg)
 * @param inertia      tenseur d'inertie autour du centre de masse, repère local (kg·m²)
 * @param centerOfMass centre de masse local (blocs)
 * @param orientation  orientation du poste du pilote aux commandes (repère du siège, l'une des 24 : {@code SeatFrame#rotation})
 * @param flags        {@link #ACTIVE}, {@link #DAMPENERS}, {@link #COASTING}, {@link #GEARS_TOUCHING}, {@link #DOCKED},
 *                     {@link #WHEELS_TOUCHING}, {@link #WHEELED}
 * @param wheelPower   facteur d'énergie de la propulsion des roues dans [0, 1] ({@code WheelService#energy} : priorité propulsion),
 *                     0 sans roue (WHEELS_DESIGN, lot R3)
 * @param wheelVersion version du jeu de roues du vaisseau ({@code ShipWheels#revision}) : le client ne prédit qu'avec le jeu reçu
 *                     de cette version ({@code ShipWheelsPayload}), 0 sans roue
 */
public record FlightModel(double[] maxThrust, double maxTorque, double mass, Matrix3dc inertia, Vector3dc centerOfMass,
		ShapeOrientation orientation, int flags, double wheelPower, int wheelVersion) {
	/** Commandes de vol actives (poste, pas de croisière, membre de commande). */
	public static final int ACTIVE = 1;
	/** Amortisseurs inertiels actifs. */
	public static final int DAMPENERS = 1 << 1;
	/** Croisière d'après transition orbitale (P6b) : ni poussée ni amortisseurs. */
	public static final int COASTING = 1 << 2;
	/** Un patin touche le monde (fin du dernier tick simulé) : les amortisseurs ne compensent plus la gravité. */
	public static final int GEARS_TOUCHING = 1 << 3;
	/** Membre d'un groupe amarré (lot B) : prédiction coupée. */
	public static final int DOCKED = 1 << 4;
	/**
	 * Une roue touche le monde (fin du dernier tick simulé, WHEELS_DESIGN) : comme {@link #GEARS_TOUCHING}, les amortisseurs ne compensent
	 * plus la gravité, et les gyroscopes laissent le lacet libre sans commande de lacet. Lu par la prédiction au lot R3.
	 */
	public static final int WHEELS_TOUCHING = 1 << 5;
	/**
	 * Le vaisseau a des roues (WHEELS_DESIGN) : la prédiction pose le jeu de roues reçu ({@code ShipWheelsPayload}) de la version
	 * {@link #wheelVersion} sur son corps, et avance le braquage global (lot R3).
	 */
	public static final int WHEELED = 1 << 6;
	/** Écart relatif de poussée ou de couple au-delà duquel le modèle est renvoyé au pilote (§8.1). */
	public static final double RESEND_RELATIVE_CHANGE = 0.01;

	/** Modèle sans roue. */
	public FlightModel(double[] maxThrust, double maxTorque, double mass, Matrix3dc inertia, Vector3dc centerOfMass, ShapeOrientation orientation,
			int flags) {
		this(maxThrust, maxTorque, mass, inertia, centerOfMass, orientation, flags, 0.0, 0);
	}

	public FlightModel {
		if (maxThrust.length != 6) {
			throw new IllegalArgumentException("6 directions de poussée attendues : " + maxThrust.length);
		}
		maxThrust = maxThrust.clone();
		inertia = new Matrix3d(inertia);
		centerOfMass = new Vector3d(centerOfMass);
		flags &= 0xFF;
	}

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}

	public boolean isActive() {
		return has(ACTIVE);
	}

	public boolean gearsTouching() {
		return has(GEARS_TOUCHING);
	}

	/** Une roue touchait le monde à la fin du dernier tick simulé (WHEELS_DESIGN) : gravité portée, lacet libre. */
	public boolean wheelsTouching() {
		return has(WHEELS_TOUCHING);
	}

	/** Valeurs finies et positives, masse non nulle : sinon le client ignore le modèle (prédiction coupée). */
	public boolean isValid() {
		for (double thrust : maxThrust) {
			if (!Double.isFinite(thrust) || thrust < 0.0) {
				return false;
			}
		}
		if (!Double.isFinite(maxTorque) || maxTorque < 0.0 || !Double.isFinite(mass) || mass <= 0.0 || !centerOfMass.isFinite()) {
			return false;
		}
		if (!Double.isFinite(wheelPower) || wheelPower < 0.0 || wheelPower > 1.0) {
			return false;
		}
		for (int column = 0; column < 3; column++) {
			for (int row = 0; row < 3; row++) {
				if (!Double.isFinite(inertia.get(column, row))) {
					return false;
				}
			}
		}
		return true;
	}

	/** 1/M, comme {@code ShipEntity#getInverseMass} (0 pour une masse nulle). */
	public double inverseMass() {
		return mass <= 0.0 ? 0.0 : 1.0 / mass;
	}

	/** Inverse du tenseur d'inertie, comme {@code ShipEntity#getInverseInertia} (nul s'il est singulier). */
	public Matrix3d inverseInertia(Matrix3d dest) {
		return ShipPhysics.invertInertia(inertia, dest);
	}

	/** Somme des poussées disponibles (N). */
	public double totalThrust() {
		double total = 0.0;
		for (double thrust : maxThrust) {
			total += thrust;
		}
		return total;
	}

	/**
	 * Vrai si ce modèle diffère assez de {@code previous} pour être renvoyé au pilote : drapeaux, poste, masse, inertie,
	 * centre de masse ou version des roues changés (valeurs discrètes : tout changement compte), poussée, couple ou énergie des roues
	 * changés de plus de {@link #RESEND_RELATIVE_CHANGE} (§8.1).
	 */
	public boolean differsNotably(FlightModel previous) {
		if (flags != previous.flags || orientation != previous.orientation || mass != previous.mass || !inertia.equals(previous.inertia)
			|| !centerOfMass.equals(previous.centerOfMass) || wheelVersion != previous.wheelVersion) {
			return true;
		}
		if (relativeChange(maxTorque, previous.maxTorque) || relativeChange(wheelPower, previous.wheelPower)
			|| (wheelPower > 0.0) != (previous.wheelPower > 0.0)) {
			return true;
		}
		for (int i = 0; i < 6; i++) {
			if (relativeChange(maxThrust[i], previous.maxThrust[i])) {
				return true;
			}
		}
		return false;
	}

	private static boolean relativeChange(double value, double previous) {
		return Math.abs(value - previous) > RESEND_RELATIVE_CHANGE * Math.max(Math.abs(previous), 1.0);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof FlightModel model && Arrays.equals(maxThrust, model.maxThrust) && maxTorque == model.maxTorque
			&& mass == model.mass && inertia.equals(model.inertia) && centerOfMass.equals(model.centerOfMass) && orientation == model.orientation
			&& flags == model.flags && wheelPower == model.wheelPower && wheelVersion == model.wheelVersion;
	}

	@Override
	public int hashCode() {
		return Arrays.hashCode(maxThrust) * 31 + Double.hashCode(mass) * 17 + orientation.hashCode() + flags + wheelVersion * 7;
	}

	@Override
	public String toString() {
		return "FlightModel[thrust=" + Arrays.toString(maxThrust) + ", torque=" + maxTorque + ", mass=" + mass + ", orientation=" + orientation
			+ ", flags=" + flags + ", wheelPower=" + wheelPower + ", wheelVersion=" + wheelVersion + "]";
	}
}
