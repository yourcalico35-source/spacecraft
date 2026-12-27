package com.spacecraft.space.earth;

import com.spacecraft.space.earth.EarthMapping.Imposter;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Lumière du Soleil sur la Terre vue de l'espace (P6C_DESIGN §H) : couleurs des sommets de l'imposteur, de ses nuages et de ses
 * couches d'atmosphère, dont chaque face est découpée en cases ({@link #GRID}, {@link #ATMOSPHERE_GRID}). Partagé par le rendu
 * ({@code SpaceSkyRenderer}) et les tests ({@code EarthLightTest}), sans dépendance au client ; les panneaux solaires et l'ombre de
 * la Terre n'en dépendent pas.
 *
 * <p>Tout découle de {@link #facing} : le cosinus de l'angle entre la direction du Soleil et la normale du cube, arrondie près des
 * arêtes. Au milieu d'une face, c'est la vraie normale ; sur une arête, les deux faces ont la même : la lumière est continue sur
 * tout le cube et plus forte du côté du Soleil.
 *
 * <ul>
 *   <li><b>Surface et nuages</b> ({@link #surface}) : éclat de {@value #NIGHT} dans la nuit à 1 face au Soleil. La carte garde ses
 *       couleurs : la lumière est à peine chaude en plein jour (au plus un huitième de bleu en moins, à éclat égal), et d'autant
 *       plus neutre qu'elle est faible. À l'approche de la surface, {@link #approachTint} la ramène à un gris de même éclat : la
 *       descente ne change pas de couleur d'un coup.</li>
 *   <li><b>Atmosphère</b> ({@link #atmosphere}) : voile bleu, plus vif côté jour ; la première couche y ajoute un reflet chaud face
 *       au Soleil.</li>
 * </ul>
 */
public final class EarthLight {
	/**
	 * Cases par côté de face, pour la surface et les nuages, puis pour l'atmosphère, dont le voile léger en demande moins : entre
	 * les points de la grille, l'écart à l'écran avec la lumière exacte reste de quelques niveaux sur 255.
	 */
	public static final int GRID = 16;
	public static final int ATMOSPHERE_GRID = 8;
	/** Éclat dans la nuit : la carte y reste lisible. */
	public static final float NIGHT = 0.12F;
	/** Arrondi de la normale : plus il est grand, plus la lumière d'une face ne change que près de ses arêtes. */
	private static final double ROUNDING = 3.2;
	/** Lumière de plein jour (RGB). */
	private static final Vector3f DAY = ARGB.vector3fFromRGB24(0xFFF4DF);
	/** Couches d'atmosphère : intensités et couleur ; reflet du Soleil ajouté à la première. */
	private static final float[] ATMOSPHERE_INTENSITIES = {0.35F, 0.2F, 0.1F};
	private static final Vector3f ATMOSPHERE = ARGB.vector3fFromRGB24(0x6FB0FF);
	private static final Vector3f GLINT = ARGB.vector3fFromRGB24(0xFF9A00);
	private static final float GLINT_INTENSITY = 0.21F;

	private EarthLight() {
	}

	/**
	 * Cosinus entre la direction du Soleil {@code sun} (unitaire) et la normale arrondie au point (x, y, z) de la surface du cube
	 * {@code [−1 ; 1]³} : 1 face au Soleil, 0 à la limite du jour, négatif dans la nuit.
	 */
	public static float facing(double x, double y, double z, Vec3 sun) {
		double nx = rounded(x);
		double ny = rounded(y);
		double nz = rounded(z);
		return (float) ((nx * sun.x + ny * sun.y + nz * sun.z) / Math.sqrt(nx * nx + ny * ny + nz * nz));
	}

	private static double rounded(double t) {
		return Math.copySign(Math.pow(Math.abs(t), ROUNDING), t);
	}

	/** Lumière reçue par la surface et les nuages (couleur de sommet, ARGB opaque). */
	public static int surface(float facing) {
		Vector3f light = light(facing);
		return ARGB.color(255, channel(light.x), channel(light.y), channel(light.z));
	}

	/**
	 * Couche d'atmosphère {@code layer} (couleur de sommet, ARGB) : intensité en alpha, un quart dans la nuit. Le reflet s'ajoute au
	 * bleu (mélange additif : couleur × alpha), il n'en retire rien.
	 */
	public static int atmosphere(int layer, float facing) {
		Vector3f color = new Vector3f(ATMOSPHERE).mul(ATMOSPHERE_INTENSITIES[layer] * (0.25F + 0.75F * daylight(facing)));
		if (layer == 0) {
			color.add(new Vector3f(GLINT).mul(GLINT_INTENSITY * smooth(0.45F, 1.0F, facing)));
		}
		float alpha = Math.max(color.x, Math.max(color.y, color.z));
		color.div(alpha);
		return ARGB.color(channel(alpha), channel(color.x), channel(color.y), channel(color.z));
	}

	/**
	 * Facteur de couleur à l'approche de la surface : 1 au loin ({@code fade} = 1) ; tout près ({@code fade} = 0), celui qui rend
	 * neutre, sans changer son éclat, la lumière du point de la Terre le plus proche de l'œil. Continu avec la position de l'œil. Il
	 * vaut pour toute la Terre : un point lointain moins éclairé vire à peine au bleu, d'un septième au plus (l'écart de {@link #DAY}
	 * avec le blanc).
	 */
	public static Vector3f approachTint(Imposter imposter, Vec3 sun, float fade) {
		if (fade >= 1.0F) {
			return new Vector3f(1.0F);
		}
		double h = imposter.halfSize();
		Vector3f light = light(facing(Math.clamp(-imposter.offsetX() / h, -1.0, 1.0), Math.clamp(-imposter.offsetY() / h, -1.0, 1.0),
			Math.clamp(-imposter.offsetZ() / h, -1.0, 1.0), sun));
		float gray = Math.max(light.x, Math.max(light.y, light.z));
		return new Vector3f(gray).div(light).lerp(new Vector3f(1.0F), fade);
	}

	/** Lumière RGB, de {@value #NIGHT} à 1. */
	private static Vector3f light(float facing) {
		float day = daylight(facing);
		return new Vector3f(1.0F).lerp(DAY, day).mul(NIGHT + (1.0F - NIGHT) * day);
	}

	/** Part de jour dans [0 ; 1] : le couchant déborde un peu dans la nuit. */
	private static float daylight(float facing) {
		return smooth(-0.5F, 0.9F, facing);
	}

	private static float smooth(float from, float to, float x) {
		float t = Math.clamp((x - from) / (to - from), 0.0F, 1.0F);
		return t * t * (3.0F - 2.0F * t);
	}

	/** Composante de couleur de sommet sur 8 bits, arrondie au plus près. */
	private static int channel(float value) {
		return Math.clamp(Math.round(value * 255.0F), 0, 255);
	}
}
