package com.spacecraft.ship.control;

/**
 * Commandes d'un pilote dans le repère de son siège, chaque axe dans [-1, 1] :
 * translation ({@code right} droite, {@code up} haut, {@code forward} avant) et rotation
 * ({@code pitch} nez vers le haut, {@code yaw} vers la droite, {@code roll} roulis vers la droite).
 */
public record PilotInput(float right, float up, float forward, float pitch, float yaw, float roll) {
	public static final PilotInput ZERO = new PilotInput(0, 0, 0, 0, 0, 0);

	/**
	 * Copie bornée à [-1, 1] ; une valeur non finie (NaN, infinie) devient 0. Appliquée une fois, à l'entrée dans le
	 * vaisseau ({@code ShipEntity#applyPilotInput}), à toute entrée venue du réseau ou d'ailleurs.
	 */
	public PilotInput sanitized() {
		return new PilotInput(clamp(right), clamp(up), clamp(forward), clamp(pitch), clamp(yaw), clamp(roll));
	}

	public boolean isZero() {
		return right == 0 && up == 0 && forward == 0 && pitch == 0 && yaw == 0 && roll == 0;
	}

	private static float clamp(float value) {
		if (!Float.isFinite(value)) {
			return 0.0F;
		}
		return Math.max(-1.0F, Math.min(1.0F, value));
	}
}
