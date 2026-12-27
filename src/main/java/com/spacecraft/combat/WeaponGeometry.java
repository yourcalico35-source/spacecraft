package com.spacecraft.combat;

import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ShipPoseHistory;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Passages grille ↔ monde des armes : direction monde ramenée dans le repère de la grille (visée des tourelles), vitesse
 * monde d'un point de grille (vitesse de la bouche, héritée par les projectiles). Pose courante : appelé après la physique,
 * c'est la pose finale du tick.
 */
public final class WeaponGeometry {
	private WeaponGeometry() {
	}

	/** Direction monde → grille (identité pour une grille statique). */
	public static Vec3 toGridDir(GridContext context, Vec3 worldDir) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ship.getTransform().toLocalDir(worldDir);
		}
		return worldDir;
	}

	/** Vitesse monde (m/s) du point de grille {@code gridPoint} : {@code v + ω × (p − x)} à bord, nulle dans le monde. */
	public static Vec3 pointVelocity(GridContext context, Vec3 gridPoint) {
		if (!(context.ship().orElse(null) instanceof ShipEntity ship)) {
			return Vec3.ZERO;
		}
		Vec3 world = context.toWorld(gridPoint);
		Vector3d v = ShipPoseHistory.pointVelocity(ship.getTransform(), ship.getVelocity(), ship.getAngularVelocity(),
			new Vector3d(world.x, world.y, world.z), new Vector3d());
		return new Vec3(v.x, v.y, v.z);
	}

	/**
	 * Vitesse (m/s) d'une entité, d'après son déplacement du dernier tick. Un joueur à pied avance hors de son tick, quand arrivent les paquets
	 * de son client ({@code getX() − xo} vaut alors 0) : son dernier pas accepté par le serveur, mouvement du vaisseau qui le porte compris.
	 */
	public static Vec3 entityVelocity(Entity entity) {
		if (entity instanceof ServerPlayer player && !player.isPassenger()) {
			return player.getKnownMovement().scale(20.0);
		}
		return new Vec3(entity.getX() - entity.xo, entity.getY() - entity.yo, entity.getZ() - entity.zo).scale(20.0);
	}
}
