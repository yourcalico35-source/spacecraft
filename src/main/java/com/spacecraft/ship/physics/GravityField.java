package com.spacecraft.ship.physics;

import com.spacecraft.core.TestHooks;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.space.SpaceRules;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;

/**
 * Champ de gravité naturelle (m/s²) selon la dimension et l'altitude (ARCHITECTURE §3.5).
 * Overworld : 9,81 jusqu'à {@link ShipSettings#gravityFullUntilY}, puis décroissance linéaire jusqu'à 0
 * à {@link ShipSettings#orbitAltitudeY}. Espace (toutes les tranches, {@link SpaceRules#isSpaceLike}) : 0. Toute autre dimension (nether, End,
 * dimensions des autres mods) : 9,81 constant. La gravité artificielle (générateurs) ne s'applique qu'aux vaisseaux à roues
 * ({@link VehicleGravity}). Les entités suivent le même profil, en fraction de leur gravité vanilla ({@code EntityGravity}).
 */
public final class GravityField {
	public static final double STANDARD = 9.81;

	private GravityField() {
	}

	/** Accélération de la gravité au point monde ({@code dest}, repère monde), renvoie {@code dest}. */
	public static Vector3d at(Level level, double x, double y, double z, Vector3d dest) {
		return dest.set(0.0, -magnitude(level, y), 0.0);
	}

	/** Intensité (m/s², ≥ 0) à l'altitude {@code y}. */
	public static double magnitude(Level level, double y) {
		double forced = TestHooks.shipNaturalGravity();
		if (!Double.isNaN(forced)) {
			// Facteur imposé par un environnement de test (jamais en jeu).
			return STANDARD * forced;
		}
		if (level.dimension() == Level.OVERWORLD) {
			return STANDARD * altitudeFactor(y, ShipSettings.gravityFullUntilY, ShipSettings.orbitAltitudeY);
		}
		// Dimension inconnue (autre mod) : gravité normale, un vaisseau n'y flotte pas.
		return SpaceRules.isSpaceLike(level) ? 0.0 : STANDARD;
	}

	/** 1 sous {@code fullUntil}, 0 au-delà de {@code zeroAt}, linéaire entre les deux. */
	public static double altitudeFactor(double y, double fullUntil, double zeroAt) {
		if (y <= fullUntil) {
			return 1.0;
		}
		if (y >= zeroAt) {
			return 0.0;
		}
		return 1.0 - (y - fullUntil) / (zeroAt - fullUntil);
	}
}
