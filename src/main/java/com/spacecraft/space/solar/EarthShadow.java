package com.spacecraft.space.solar;

import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import net.minecraft.world.phys.Vec3;

/**
 * Ombre de la Terre sur les panneaux solaires de l'espace (P6C_DESIGN §I, étape 10), fonction pure : un point est à l'ombre
 * si le rayon qui part de lui vers le soleil rencontre le cube de la Terre.
 *
 * <ul>
 *   <li><b>Coordonnées globales</b> : la Terre est dans la tranche 0, dont le repère local est le repère global ; un point
 *       de la tranche n est ramené en Y global ({@code y + PITCH·n}, {@link SpaceSlices#toGlobalY}) avant le test. La Terre
 *       fait donc de l'ombre dans toutes les tranches, sous elle comme au-dessus selon la direction du soleil.</li>
 *   <li><b>Portée illimitée</b> : le soleil est à l'infini (direction fixe), l'ombre d'un cube est un prisme sans fin. Avec
 *       un vrai soleil de 0,5°, l'ombre pleine d'un objet de 2 km s'étendrait sur ≈ 230 km, bien au-delà des ±30 km de la
 *       pile : pas de pénombre (tout ou rien, comme les autres rayons du solaire).</li>
 *   <li><b>Coût</b> : un test rayon-boîte ({@link EarthMapping#rayDistance}), O(1), hors du plafond de rayons de
 *       {@link SolarBudget} (qui ne compte que les parcours de voxels).</li>
 * </ul>
 * Un point dans le cube est à l'ombre (le rayon y commence). Une direction non finie ne fait jamais d'ombre ; une direction
 * nulle, seulement dans le cube.
 * Java pur, sans autre classe Minecraft que {@code Vec3}.
 */
public final class EarthShadow {
	private EarthShadow() {
	}

	/**
	 * Le point {@code (x, localY, z)} de la tranche {@code slice} est-il dans l'ombre de la Terre ?
	 *
	 * @param sunX direction du soleil (repère monde, normalisée ou non : seule la direction compte)
	 */
	public static boolean isShadowed(EarthLayout layout, int slice, double x, double localY, double z, double sunX, double sunY, double sunZ) {
		if (!Double.isFinite(sunX) || !Double.isFinite(sunY) || !Double.isFinite(sunZ)) {
			return false;
		}
		double distance = EarthMapping.rayDistance(layout, x, SpaceSlices.toGlobalY(slice, localY), z, sunX, sunY, sunZ);
		return distance != Double.POSITIVE_INFINITY;
	}

	/** {@link #isShadowed(EarthLayout, int, double, double, double, double, double, double)} en vecteurs. */
	public static boolean isShadowed(EarthLayout layout, int slice, Vec3 point, Vec3 sun) {
		return isShadowed(layout, slice, point.x, point.y, point.z, sun.x, sun.y, sun.z);
	}
}
