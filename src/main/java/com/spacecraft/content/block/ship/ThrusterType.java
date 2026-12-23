package com.spacecraft.content.block.ship;

import com.spacecraft.core.definition.BlockDefinitions;

/**
 * Familles de propulseurs (ARCHITECTURE §3.3). L'efficacité dépend de la densité de l'atmosphère
 * ({@code 0} = vide, {@code 1} = niveau de la mer) ; elle multiplie la poussée maximale.
 */
public enum ThrusterType {
	/** Ne pousse que dans l'air : efficacité = densité. */
	ATMOSPHERIC(BlockDefinitions.ATMOSPHERIC_THRUSTER) {
		@Override
		public double efficiency(double airDensity) {
			return clamp01(airDensity);
		}
	},
	/** Plein régime dans le vide, faible au niveau de la mer : efficacité = 1 − 0,7 × densité. */
	ION(BlockDefinitions.ION_THRUSTER) {
		@Override
		public double efficiency(double airDensity) {
			return 1.0 - 0.7 * clamp01(airDensity);
		}
	},
	/**
	 * Hydrogène (P5) : pleine poussée dans l'air comme dans le vide, sans électricité ; il brûle l'H2 des réservoirs reliés
	 * par les convoyeurs, en proportion de la commande ({@code ShipController}).
	 */
	HYDROGEN(BlockDefinitions.HYDROGEN_THRUSTER) {
		@Override
		public double efficiency(double airDensity) {
			return 1.0;
		}

		@Override
		public boolean usesHydrogen() {
			return true;
		}
	};

	private final BlockDefinitions.ThrusterDefinition definition;

	ThrusterType(BlockDefinitions.ThrusterDefinition definition) {
		this.definition = definition;
	}

	public BlockDefinitions.ThrusterDefinition definition() {
		return definition;
	}

	/** Fraction de la poussée maximale disponible à cette densité d'air, dans [0, 1]. */
	public abstract double efficiency(double airDensity);

	/** Brûle de l'hydrogène au lieu d'électricité (sa poussée suit le carburant reçu). */
	public boolean usesHydrogen() {
		return false;
	}

	private static double clamp01(double value) {
		return value <= 0.0 ? 0.0 : Math.min(1.0, value);
	}
}
