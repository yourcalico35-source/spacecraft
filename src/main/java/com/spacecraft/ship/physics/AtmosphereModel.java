package com.spacecraft.ship.physics;

import com.spacecraft.ship.ShipSettings;
import com.spacecraft.space.SpaceRules;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Densité de l'atmosphère (0 = vide, 1 = niveau de la mer), utilisée par les propulseurs atmosphériques
 * et ioniques (ARCHITECTURE §3.3/3.5). Overworld : 1 jusqu'à {@link ShipSettings#atmosphereFullUntilY},
 * puis 0 à {@link ShipSettings#atmosphereZeroY}. Nether : 1. End : 0,3 (air raréfié). Tranches de l'espace
 * ({@link SpaceRules#isSpaceLike}, lues avant le Nether et l'End : une dimension qui joue une tranche en test est vide) et
 * dimensions des autres mods : 0.
 */
public final class AtmosphereModel {
	private AtmosphereModel() {
	}

	public static double density(Level level, double y) {
		return density(level.dimension(), y);
	}

	public static double density(ResourceKey<Level> dimension, double y) {
		if (dimension == Level.OVERWORLD) {
			return GravityField.altitudeFactor(y, ShipSettings.atmosphereFullUntilY, ShipSettings.atmosphereZeroY);
		}
		if (SpaceRules.isSpaceLike(dimension)) {
			return 0.0;
		}
		if (dimension == Level.NETHER) {
			return 1.0;
		}
		if (dimension == Level.END) {
			return 0.3;
		}
		return 0.0;
	}
}
