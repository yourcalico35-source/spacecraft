package com.spacecraft.ship.collision;

/**
 * Grille de blocs vue par la détection de collision : boîtes de collision de la case entière {@code (x, y, z)}.
 * Le monde ({@link CollisionWorld}) et le vaisseau ({@link ShipShapes}, repère local) en sont deux, ce qui permet
 * de tester les échantillons dans les deux sens avec le même code ({@link ShapeCast}).
 */
@FunctionalInterface
public interface ShapeSource {
	BlockBoxes boxesAt(int x, int y, int z);
}
