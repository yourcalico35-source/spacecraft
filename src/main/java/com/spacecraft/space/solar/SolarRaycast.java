package com.spacecraft.space.solar;

/**
 * Lancer de rayon dans une grille de voxels (parcours d'Amanatides et Woo) : le rayon traverse chaque voxel qu'il
 * coupe, dans l'ordre, sans en sauter ni en compter deux fois. Java pur (P6B_DESIGN §4.1).
 */
public final class SolarRaycast {
	private SolarRaycast() {
	}

	/**
	 * Vrai si le rayon {@code origine + t·d} ({@code t} de 0 à {@code maxDistance}) n'est arrêté par aucun voxel
	 * {@link VoxelOccluder#BLOCKED} ; un voxel {@link VoxelOccluder#END_CLEAR} l'arrête dégagé. Le voxel de l'origine
	 * compte : l'origine se place juste devant la face éclairée ({@code centre + n·0,51}).
	 *
	 * @param dx direction (normalisée ou non : seule la direction compte, la distance est mesurée en norme)
	 */
	public static boolean isClear(VoxelOccluder occluder, double ox, double oy, double oz, double dx, double dy, double dz, double maxDistance) {
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (!(length > 0.0) || !Double.isFinite(length)) {
			return true;
		}
		dx /= length;
		dy /= length;
		dz /= length;
		int x = (int) Math.floor(ox);
		int y = (int) Math.floor(oy);
		int z = (int) Math.floor(oz);
		int stepX = dx > 0 ? 1 : dx < 0 ? -1 : 0;
		int stepY = dy > 0 ? 1 : dy < 0 ? -1 : 0;
		int stepZ = dz > 0 ? 1 : dz < 0 ? -1 : 0;
		// Distance le long du rayon jusqu'au prochain plan de voxel sur chaque axe, puis entre deux plans.
		double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dx);
		double deltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dy);
		double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dz);
		double nextX = stepX == 0 ? Double.POSITIVE_INFINITY : (stepX > 0 ? x + 1 - ox : ox - x) * deltaX;
		double nextY = stepY == 0 ? Double.POSITIVE_INFINITY : (stepY > 0 ? y + 1 - oy : oy - y) * deltaY;
		double nextZ = stepZ == 0 ? Double.POSITIVE_INFINITY : (stepZ > 0 ? z + 1 - oz : oz - z) * deltaZ;
		double travelled = 0.0;
		while (travelled <= maxDistance) {
			int state = occluder.sample(x, y, z);
			if (state == VoxelOccluder.BLOCKED) {
				return false;
			}
			if (state == VoxelOccluder.END_CLEAR) {
				return true;
			}
			if (nextX <= nextY && nextX <= nextZ) {
				travelled = nextX;
				nextX += deltaX;
				x += stepX;
			} else if (nextY <= nextZ) {
				travelled = nextY;
				nextY += deltaY;
				y += stepY;
			} else {
				travelled = nextZ;
				nextZ += deltaZ;
				z += stepZ;
			}
		}
		return true;
	}

	/**
	 * Distance le long du rayon jusqu'à la sortie de la boîte {@code [min, max]} (bornes réelles), 0 si l'origine en est
	 * déjà sortie dans le sens du rayon : borne d'un rayon à travers les blocs d'un vaisseau.
	 */
	public static double exitDistance(double ox, double oy, double oz, double dx, double dy, double dz,
		double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (!(length > 0.0)) {
			return 0.0;
		}
		double exit = Math.min(axisExit(ox, dx / length, minX, maxX), Math.min(axisExit(oy, dy / length, minY, maxY), axisExit(oz, dz / length, minZ, maxZ)));
		return Math.max(0.0, exit);
	}

	private static double axisExit(double origin, double direction, double min, double max) {
		if (direction > 0) {
			return (max - origin) / direction;
		}
		if (direction < 0) {
			return (min - origin) / direction;
		}
		return origin >= min && origin <= max ? Double.POSITIVE_INFINITY : 0.0;
	}
}
