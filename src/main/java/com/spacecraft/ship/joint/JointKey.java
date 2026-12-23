package com.spacecraft.ship.joint;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Identité d'une articulation dans un niveau : la grille de sa base (UUID du vaisseau, ou null pour une base dans le monde)
 * et la position de la base dans cette grille (locale, ou monde). Sert de clé d'arête dans les groupes et de clé du
 * service des articulations.
 */
public record JointKey(@Nullable UUID baseShip, BlockPos basePos) {
	public JointKey {
		basePos = basePos.immutable();
	}

	/** Base dans le monde (grille statique). */
	public boolean worldBase() {
		return baseShip == null;
	}

	@Override
	public String toString() {
		return (baseShip == null ? "monde" : baseShip.toString()) + "@" + basePos.toShortString();
	}
}
