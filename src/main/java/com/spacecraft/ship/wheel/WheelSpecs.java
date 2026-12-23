package com.spacecraft.ship.wheel;

import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import net.minecraft.core.Direction;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Spécification physique d'une roue ({@link WheelSet.Spec}) tirée de son bloc de suspension : taille, réglages, position et face
 * de montage dans la grille, marche (WHEELS_DESIGN, lots R2 et R3). <b>Un seul chemin</b> pour le serveur ({@code WheelService},
 * depuis la block entity) et pour le client ({@code ShipWheelsPayload} : prédiction du pilote, rendu) : le jeu de roues prédit est
 * celui du serveur, valeur pour valeur. Pur, sans monde.
 */
public final class WheelSpecs {
	private WheelSpecs() {
	}

	/**
	 * Spécification d'une roue de la partie {@code part}, placée par {@code rotation} (null : identité) et {@code translation} dans le
	 * repère du corps.
	 *
	 * @param params  réglages du bloc (ramenés dans les bornes de la taille ici)
	 * @param x       position du bloc de suspension dans la grille de sa partie
	 * @param mount   face de montage (côté de la roue, axe de la roue)
	 * @param working la block entity travaille (en marche, au-dessus du seuil critique)
	 * @param driven  roue du membre de commande (seule à propulser et braquer, WHEELS_DESIGN, décision sur les groupes)
	 */
	public static WheelSet.Spec of(WheelSize size, WheelParams params, int x, int y, int z, Direction mount, boolean working, int part,
			@Nullable Matrix3dc rotation, @Nullable Vector3dc translation, boolean driven) {
		WheelDefinition definition = size.definition();
		WheelParams sane = params.sanitized(size);
		double lx = x + 0.5;
		double ly = y + 0.5;
		double lz = z + 0.5;
		Vector3d center = new Vector3d(lx, ly, lz);
		Vector3d axis = new Vector3d(mount.getStepX(), mount.getStepY(), mount.getStepZ());
		Vector3d up = new Vector3d(0.0, 1.0, 0.0);
		if (rotation != null && translation != null) {
			rotation.transform(center).add(translation);
			rotation.transform(axis);
			rotation.transform(up);
		}
		boolean active = driven && working;
		return WheelSet.Spec.builder(size)
			.at(center.x, center.y, center.z)
			.local(part, lx, ly, lz)
			.axis(axis.x, axis.y, axis.z)
			.up(up.x, up.y, up.z)
			.stiffness(sane.stiffness(definition))
			.dampingRatio(sane.dampingRatio())
			.travel(sane.travel())
			.height(sane.height())
			.friction(sane.friction())
			.maxForce(definition.maxForceN())
			.maxPower(definition.maxPowerMW() * 1.0e6 * sane.powerFraction())
			.maxSpeed(sane.maxSpeed())
			.maxSteer(sane.maxSteerRad())
			.propulsion(active && sane.propulsion())
			.steering(active && sane.steering())
			.invertPropulsion(sane.invertPropulsion())
			.invertSteering(sane.invertSteering())
			.permanentBrake(sane.brake())
			.handbrakeAllowed(sane.handbrake())
			.propulsionOverride(active && sane.propulsion() ? sane.propulsionOverride() : 0.0)
			.steeringOverride(active && sane.steering() ? sane.steeringOverride() : 0.0)
			.build();
	}

	/** Spécification d'une roue dans le repère de sa propre grille (partie 0, roue commandée) : vaisseau seul, bloc du monde. */
	public static WheelSet.Spec local(WheelSize size, WheelParams params, int x, int y, int z, Direction mount, boolean working) {
		return of(size, params, x, y, z, mount, working, 0, null, null, true);
	}
}
