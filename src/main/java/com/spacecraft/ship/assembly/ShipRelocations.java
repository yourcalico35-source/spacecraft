package com.spacecraft.ship.assembly;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Références locales à bord qui suivent une scission ou une fusion (P8_DESIGN §6.3, §6.7), règles communes : appui sous les
 * pieds d'une entité (qui décide de quel côté d'une scission elle part), transformation des pieds et du regard par une
 * {@link LocalMapping}, ancre de reconnexion d'un joueur résolue par les relocalisations du registre. Serveur.
 */
public final class ShipRelocations {
	/** Profondeur (blocs) de la colonne sous les pieds où l'on cherche l'appui d'une entité. */
	public static final int SUPPORT_DEPTH = 3;

	private ShipRelocations() {
	}

	/**
	 * Premier bloc non vide sous les pieds (colonne locale de {@value #SUPPORT_DEPTH} blocs, à partir de la case qui contient
	 * le point juste sous les pieds), ou null.
	 */
	public static @Nullable BlockPos supportOf(ShipBlockStorage storage, Vec3 feet) {
		int x = (int) Math.floor(feet.x);
		int z = (int) Math.floor(feet.z);
		int top = (int) Math.floor(feet.y - 1.0e-3);
		for (int y = top; y > top - SUPPORT_DEPTH; y--) {
			if (!storage.getBlockState(x, y, z).isAir()) {
				return new BlockPos(x, y, z);
			}
		}
		return null;
	}

	/** Lacet local transformé par la rotation d'une application (regard horizontal tourné, tangage gardé à part). */
	public static float mapYaw(LocalMapping mapping, float yaw) {
		if (mapping.rotation() == com.spacecraft.ship.math.AxisRotation.IDENTITY) {
			return yaw;
		}
		return AttachFrames.yawOf(mapping.applyDirection(AttachFrames.viewVector(yaw, 0.0F)));
	}

	/** Regard local (lacet, tangage) transformé par la rotation d'une application. */
	public static float[] mapView(LocalMapping mapping, float yaw, float pitch) {
		if (mapping.rotation() == com.spacecraft.ship.math.AxisRotation.IDENTITY) {
			return new float[] {yaw, pitch};
		}
		Vec3 view = mapping.applyDirection(AttachFrames.viewVector(yaw, pitch));
		return new float[] {AttachFrames.yawOf(view), AttachFrames.pitchOf(view)};
	}

	/**
	 * Ancre de reconnexion (ou de réapparition) d'un joueur après une scission ou une fusion survenue pendant son absence
	 * (P8_DESIGN §6.7) : gardée si son vaisseau est chargé et porte encore ses pieds, ou s'il n'est pas encore chargé mais
	 * existe toujours (on l'attend) ; sinon résolue par les relocalisations du registre (région d'une scission qui contient
	 * l'appui sous ses pieds, vaisseau absorbé) : pieds et regard transformés. Renvoie l'ancre d'origine si rien ne s'applique.
	 */
	public static ShipAnchor resolveAnchor(ServerLevel level, ShipAnchor anchor) {
		ShipRegistry registry = ShipRegistry.get(level.getServer());
		ShipEntity ship = level.getEntity(anchor.shipUuid()) instanceof ShipEntity loaded && !loaded.isRemoved() ? loaded : null;
		if (ship != null && (ship.isUnreadable() || supportOf(ship.getStorage(), anchor.feet()) != null)) {
			return anchor;
		}
		if (ship == null && registry.get(anchor.shipUuid()) != null) {
			return anchor;
		}
		BlockPos probe = BlockPos.containing(anchor.feet().x, anchor.feet().y - 0.5, anchor.feet().z);
		ShipRegistry.Resolution resolution = registry.resolve(anchor.shipUuid(), probe, level.getGameTime());
		if (resolution == null || resolution.ship().equals(anchor.shipUuid())) {
			return anchor;
		}
		float[] view = mapView(resolution.mapping(), anchor.yaw(), anchor.pitch());
		ShipAnchor resolved = new ShipAnchor(resolution.ship(), resolution.mapping().apply(anchor.feet()), view[0], view[1], anchor.waited());
		SpaceCraft.LOGGER.info("Ancre de bord {} → {} ({} relocalisation(s) suivie(s))", anchor, resolved, resolution.hops());
		return resolved;
	}
}
