package com.spacecraft.ship.attach;

import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.AABB;

/**
 * Blocs du monde vus par un joueur attaché à un vaisseau, pour une pose donnée : dans sa physique locale ({@link ShipLocalMotion}), il ne
 * traverse ni le terrain sur lequel le vaisseau est posé, ni les murs et plafonds du monde voisins de sa grille (correctif du 2026-10-30,
 * P3_DESIGN §19).
 *
 * <p>Son corps, droit dans le vaisseau, est comparé dans le monde aux boîtes exactes des blocs ({@link TerrainBody}), quelle que soit
 * l'inclinaison (docs/TRAVERSEE_DESIGN.md). Avant, chaque bloc devenait sa boîte locale englobante : sous un vaisseau penché, elle
 * recoupait déjà le joueur debout à côté, et un bloc déjà recoupé n'arrêtait plus.
 *
 * <p>Formes sans contexte d'entité ({@code getBlockCollisions(null, …)}, comme celles du vaisseau) : le client et le serveur
 * rejouent exactement la même règle, avec la même pose (celle du {@code poseTick} annoncé par le client). Seuls les blocs
 * du monde comptent : ni entités, ni bordure du monde, ni autres vaisseaux.
 */
public final class ShipWorldShapes implements ShipLocalCollider.ExtraShapes {
	private final CollisionGetter level;
	private final ShipTransform pose;

	public ShipWorldShapes(CollisionGetter level, ShipTransform pose) {
		this.level = level;
		this.pose = pose;
	}

	@Override
	public TerrainBody around(AABB box, AABB area) {
		return new TerrainBody(level, pose, box, pose.toWorldAabb(area));
	}
}
