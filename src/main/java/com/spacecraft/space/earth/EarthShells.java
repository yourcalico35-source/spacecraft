package com.spacecraft.space.earth;

import com.spacecraft.space.earth.EarthMapping.Imposter;
import net.minecraft.world.phys.Vec3;

/**
 * Coques du ciel de l'espace autour de l'imposteur de la Terre (P6C_DESIGN §H, « Dessins du ciel regroupés (2026-12-04) ») :
 * les nuages et les trois couches d'atmosphère, cubes de même centre que l'imposteur, agrandis, dessinés chacun en entier
 * (coins {@link EarthFace#corner}) et dont le pipeline élimine les faces arrière. Partagé par le rendu ({@code SpaceSkyRenderer} :
 * sommets, matrices, faces comptées) et les tests ({@code ImposterCullingTest}), sans dépendance au client. Lumière de
 * leurs sommets : {@link EarthLight}.
 *
 * <ul>
 *   <li><b>Nuages</b> : sommets à l'échelle 1, agrandissement de {@value #CLOUD_GROW} dans la matrice
 *       ({@link #cloudHalfSize}).</li>
 *   <li><b>Atmosphère</b> : les trois cubes d'un même tampon, agrandis dans les sommets ({@link #atmosphereVertexScale}, en
 *       float), placés par la matrice de l'imposteur ({@link #atmosphereHalfSize}).</li>
 * </ul>
 */
public final class EarthShells {
	/** Nuages : agrandissement relatif. */
	public static final double CLOUD_GROW = 0.003;
	/** Nombre de couches d'atmosphère. */
	public static final int ATMOSPHERE_LAYERS = 3;
	/** Couches d'atmosphère : agrandissements relatifs, de la plus proche à la plus lointaine. */
	private static final double[] ATMOSPHERE_GROWS = {0.015, 0.035, 0.06};
	private static final EarthFace[] FACES = EarthFace.values();

	private EarthShells() {
	}

	/** Agrandissement relatif de la couche d'atmosphère {@code layer} (0 à {@value #ATMOSPHERE_LAYERS} − 1). */
	public static double atmosphereGrow(int layer) {
		return ATMOSPHERE_GROWS[layer];
	}

	/** Échelle des sommets de la couche {@code layer} telle qu'écrite dans le tampon : cube {@code [−s ; s]³}. */
	public static float atmosphereVertexScale(int layer) {
		return (float) (1.0 + ATMOSPHERE_GROWS[layer]);
	}

	/** Demi-arête des nuages relative à l'œil (blocs) : échelle de leur matrice, sommets à l'échelle 1. */
	public static double cloudHalfSize(Imposter imposter) {
		return imposter.halfSize() * (1.0 + CLOUD_GROW);
	}

	/** Demi-arête de la couche {@code layer} relative à l'œil (blocs) : matrice de l'imposteur × échelle des sommets. */
	public static double atmosphereHalfSize(Imposter imposter, int layer) {
		return imposter.halfSize() * atmosphereVertexScale(layer);
	}

	/**
	 * Faces d'une coque de demi-arête {@code halfSize} (relative à l'œil) centrée comme l'imposteur, tournées vers l'œil : celles dont
	 * l'œil est strictement devant le plan, c'est-à-dire celles que garde l'élimination des faces arrière. Masque de
	 * {@link EarthFace#bit()} ; 0 si l'œil est dans la coque.
	 */
	public static int facesTowardEye(Imposter imposter, double halfSize) {
		int faces = 0;
		for (EarthFace face : FACES) {
			Vec3 n = face.normal();
			double front = -(imposter.offsetX() * n.x + imposter.offsetY() * n.y + imposter.offsetZ() * n.z);
			if (front > halfSize) {
				faces |= face.bit();
			}
		}
		return faces;
	}
}
