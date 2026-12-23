package com.spacecraft.space.orbit;

import com.spacecraft.space.SpaceDimensions;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Sens d'une transition orbitale : dimensions de départ et d'arrivée. Gardé pour la compatibilité des messages d'arrivée
 * de P6b ({@code ShipTransfer#transfer(ShipEntity, ServerLevel, Vec3, OrbitRoute)}) ; les passages passent désormais par
 * {@link com.spacecraft.space.transit.TransitPlan} ({@code TransitPlan.Kind#route()}).
 */
public enum OrbitRoute {
	/** Overworld au-delà de l'altitude d'orbite → tranche 0, au-dessus de la Terre. */
	TO_SPACE(Level.OVERWORLD, SpaceDimensions.SPACE),
	/** Tranche 0, entrée dans la Terre → haut de l'overworld. */
	TO_OVERWORLD(SpaceDimensions.SPACE, Level.OVERWORLD);

	private final ResourceKey<Level> from;
	private final ResourceKey<Level> to;

	OrbitRoute(ResourceKey<Level> from, ResourceKey<Level> to) {
		this.from = from;
		this.to = to;
	}

	public ResourceKey<Level> from() {
		return from;
	}

	public ResourceKey<Level> to() {
		return to;
	}

	/** Signe de la vitesse verticale qui rapproche du seuil : +1 en montant vers l'espace, −1 en descendant. */
	public int approachSign() {
		return this == TO_SPACE ? 1 : -1;
	}
}
