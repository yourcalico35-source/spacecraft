package com.spacecraft.space.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.earth.EarthMapping.Imposter;
import com.spacecraft.space.solar.SunDirection;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.util.ARGB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

/**
 * Lumière du Soleil sur la Terre ({@link EarthLight}), pour la direction fixe du Soleil dans l'espace : faces au Soleil claires et
 * chaudes, nuit neutre à l'opposé, couleurs de la carte gardées partout, continuité d'un point de la grille à l'autre et d'une face à
 * l'autre, écart avec la lumière exacte entre les points de la grille, et retour à une lumière neutre, sans saut, à l'approche de la
 * surface, sans que le reste de la Terre change de couleur.
 */
class EarthLightTest {
	/** Angle {@code visual/sun_angle} de l'espace. */
	private static final Vec3 SUN = SunDirection.ofAngle(320.0F);

	@Test
	void sunlitFacesAreBrightAndWarmAndTheNightIsNeutral() {
		for (EarthFace face : new EarthFace[] {EarthFace.TOP, EarthFace.EAST}) {
			int color = center(face);
			assertTrue(ARGB.red(color) >= 230, face + " : " + Integer.toHexString(color));
			assertTrue(ARGB.red(color) - ARGB.blue(color) >= 25, face + " devrait être chaude : " + Integer.toHexString(color));
		}
		int night = Math.round(EarthLight.NIGHT * 255.0F);
		for (EarthFace face : new EarthFace[] {EarthFace.WEST, EarthFace.BOTTOM}) {
			assertEquals(ARGB.color(255, night, night, night), center(face), face + " devrait être dans la nuit");
		}
		for (EarthFace face : new EarthFace[] {EarthFace.NORTH, EarthFace.SOUTH}) {
			int red = ARGB.red(center(face));
			assertTrue(red > 2 * night && red < 128, face + " devrait être au couchant : " + red);
		}
		// Le point le plus clair de la Terre est face au Soleil, sur l'arête du dessus et de l'est.
		assertTrue(EarthLight.facing(1.0, 1.0, 0.0, SUN) > 0.99F && EarthLight.facing(1.0, 1.0, 0.0, SUN) > EarthLight.facing(0.0, 1.0, 0.0, SUN));
	}

	/**
	 * La carte garde ses couleurs : au plus un huitième de bleu en moins à éclat égal, et au milieu de chaque face, aucune couleur
	 * moins éclairée que par la lumière grise d'avant le 2026-12-25 (dessus 0,85, est 0,77, nord et sud 0,35, ouest et dessous 0,12).
	 */
	@Test
	void lightKeepsTheColorsOfTheMap() {
		for (float f = -1.0F; f <= 1.0F; f += 0.005F) {
			int color = EarthLight.surface(f);
			assertTrue(ARGB.blue(color) + 0.5 >= 0.874 * (ARGB.red(color) - 0.5) && ARGB.green(color) >= ARGB.blue(color) && ARGB.red(color) >= ARGB.green(color),
				"teinte à " + f + " : " + Integer.toHexString(color));
		}
		Map<EarthFace, Double> before = Map.of(EarthFace.TOP, 0.85, EarthFace.EAST, 0.77, EarthFace.NORTH, 0.35, EarthFace.SOUTH, 0.35, EarthFace.WEST, 0.12,
			EarthFace.BOTTOM, 0.12);
		before.forEach((face, gray) -> assertTrue(ARGB.blue(center(face)) >= Math.floor(gray * 255.0),
			face + " : moins de bleu qu'avant, " + Integer.toHexString(center(face))));
	}

	/** Un point d'une arête ou d'un coin a la même lumière sur chacune de ses faces ; deux points voisins de la grille se ressemblent. */
	@Test
	void lightIsContinuousAcrossTheWholeCube() {
		Map<Vector3f, Integer> seen = new HashMap<>();
		int shared = 0;
		int widest = 0;
		for (EarthFace face : EarthFace.values()) {
			for (int j = 0; j <= EarthLight.GRID; j++) {
				for (int i = 0; i <= EarthLight.GRID; i++) {
					// + 0 : −0 et 0 sont le même point.
					Vector3f point = grid(face, i, j, EarthLight.GRID).add(0.0F, 0.0F, 0.0F);
					int color = EarthLight.surface(facing(face, i, j, EarthLight.GRID));
					Integer other = seen.put(point, color);
					if (other != null) {
						assertEquals(other, color, "lumière différente d'une face à l'autre en " + point);
						shared++;
					}
					if (i > 0) {
						widest = Math.max(widest, difference(color, EarthLight.surface(facing(face, i - 1, j, EarthLight.GRID))));
					}
					if (j > 0) {
						widest = Math.max(widest, difference(color, EarthLight.surface(facing(face, i, j - 1, EarthLight.GRID))));
					}
				}
			}
		}
		// 12 arêtes de GRID − 1 points vus deux fois, 8 coins vus trois fois.
		assertEquals(12 * (EarthLight.GRID - 1) + 2 * 8, shared);
		assertTrue(widest <= 56, "saut de lumière entre deux points voisins : " + widest);
	}

	/** Entre les points de la grille, ce que la carte graphique interpole reste proche de la lumière exacte. */
	@Test
	void gridsAreFineEnough() {
		double surface = worstGap(EarthLight.GRID, EarthLight::surface);
		assertTrue(surface <= 11.0, "surface : écart de " + surface + " niveaux avec la lumière exacte");
		for (int layer = 0; layer < EarthShells.ATMOSPHERE_LAYERS; layer++) {
			int index = layer;
			double veil = worstGap(EarthLight.ATMOSPHERE_GRID, facing -> EarthLight.atmosphere(index, facing));
			assertTrue(veil <= 11.0, "couche " + layer + " : écart de " + veil + " niveaux avec la lumière exacte");
		}
	}

	/** Plus grand écart à l'écran (niveaux : couleur × opacité), au milieu de la diagonale commune aux deux triangles de chaque case. */
	private static double worstGap(int grid, FacingColor color) {
		double worst = 0.0;
		for (EarthFace face : EarthFace.values()) {
			for (int j = 0; j < grid; j++) {
				for (int i = 0; i < grid; i++) {
					double[] a = channels(color.at(facing(face, i, j, grid)));
					double[] b = channels(color.at(facing(face, i + 1, j + 1, grid)));
					double[] exact = channels(color.at(facing(face, i + 0.5F, j + 0.5F, grid)));
					for (int k = 0; k < 3; k++) {
						worst = Math.max(worst, Math.abs((a[k] + b[k]) / 2.0 * (a[3] + b[3]) / 2.0 - exact[k] * exact[3]));
					}
				}
			}
		}
		return worst;
	}

	private interface FacingColor {
		int at(float facing);
	}

	private static double[] channels(int color) {
		return new double[] {ARGB.red(color), ARGB.green(color), ARGB.blue(color), ARGB.alpha(color) / 255.0};
	}

	@Test
	void lightBecomesNeutralNearTheSurfaceWithoutAJump() {
		EarthLayout layout = EarthLayout.DEFAULT;
		assertEquals(new Vector3f(1.0F), EarthLight.approachTint(above(layout, 600.0, 0.0), SUN, 1.0F));
		Vector3f before = null;
		for (int step = 0; step <= 200; step++) {
			float fade = step / 200.0F;
			Vector3f tint = EarthLight.approachTint(above(layout, 64.0 + 448.0 * fade, 0.0), SUN, fade);
			if (step == 0) {
				// Au ras du sol : même éclat, plus de teinte.
				int light = center(EarthFace.TOP);
				assertEquals(ARGB.red(light), ARGB.green(light) * tint.y, 1.0F);
				assertEquals(ARGB.red(light), ARGB.blue(light) * tint.z, 1.0F);
			}
			if (before != null) {
				assertTrue(before.distance(tint) < 0.01F, "saut de teinte à l'approche : " + before + " puis " + tint);
			}
			before = tint;
		}
		// En longeant la surface d'une arête à l'autre, nuit comprise, la teinte ne saute pas non plus.
		before = null;
		for (double x = -1200.0; x <= 1200.0; x += 4.0) {
			Vector3f tint = EarthLight.approachTint(above(layout, 40.0, x), SUN, 0.0F);
			assertTrue(tint.isFinite() && (before == null || before.distance(tint) < 0.05F), "saut de teinte en x = " + x + " : " + before + " puis " + tint);
			before = tint;
		}
	}

	/**
	 * Tout près de la surface, la teinte rendue neutre au point le plus proche vaut pour toute la Terre : où que soit l'œil, aucun point,
	 * même lointain, ne s'écarte du gris de plus d'un septième de bleu ni d'un vingtième de vert.
	 */
	@Test
	void distantPointsKeepTheirColorNearTheSurface() {
		EarthLayout layout = EarthLayout.DEFAULT;
		double reach = layout.halfSize() + 20.0;
		float widest = 0.0F;
		for (EarthFace face : EarthFace.values()) {
			for (int a = -4; a <= 4; a++) {
				for (int b = -4; b <= 4; b++) {
					Vector3f eye = face.point(a / 4.0F, b / 4.0F).mul((float) reach);
					Vector3f tint = EarthLight.approachTint(EarthMapping.imposter(layout, 0, layout.centerX() + eye.x, layout.centerY() + eye.y,
						layout.centerZ() + eye.z, 512.0), SUN, 0.0F);
					for (float f = -1.0F; f <= 1.0F; f += 0.05F) {
						int light = EarthLight.surface(f);
						float blue = ARGB.blue(light) * tint.z / (ARGB.red(light) * tint.x);
						float green = ARGB.green(light) * tint.y / (ARGB.red(light) * tint.x);
						widest = Math.max(widest, blue);
						assertTrue(blue > 0.85F && blue < 1.15F && green > 0.94F && green < 1.06F, "œil devant " + face + " (" + a + ", " + b
							+ "), point éclairé à " + f + " : vert ×" + green + ", bleu ×" + blue);
					}
				}
			}
		}
		assertTrue(widest > 1.05F, "aucun point lointain n'a changé : le test ne juge plus rien");
	}

	/** Voile d'atmosphère : bleu au milieu de la nuit, reflet chaud face au Soleil dans la première couche seulement, toujours léger. */
	@Test
	void atmosphereGlintsTowardTheSun() {
		int facingSun = EarthLight.atmosphere(0, 1.0F);
		assertTrue(ARGB.red(facingSun) > ARGB.blue(facingSun), "reflet chaud attendu : " + Integer.toHexString(facingSun));
		for (int layer = 0; layer < EarthShells.ATMOSPHERE_LAYERS; layer++) {
			float blueBefore = 0.0F;
			for (float f = -1.0F; f <= 1.0F; f += 0.01F) {
				int color = EarthLight.atmosphere(layer, f);
				assertTrue(ARGB.alpha(color) <= 100 && ARGB.alpha(color) > 0);
				// Le reflet s'ajoute au bleu de la couche, sans rien en retirer : à l'écran, il ne baisse jamais en allant vers le Soleil.
				float blue = ARGB.alpha(color) * ARGB.blue(color) / 255.0F;
				assertTrue(blue >= blueBefore - 1.0F, "couche " + layer + ", bleu perdu à " + f + " : " + blueBefore + " puis " + blue);
				blueBefore = Math.max(blueBefore, blue);
				if (layer > 0 || f < 0.45F) {
					assertEquals(0x6FB0FF, color & 0xFFFFFF, "couche " + layer + " à " + f);
				}
			}
		}
	}

	/** Imposteur vu de {@code height} blocs au-dessus du dessus, décalé de {@code x} blocs du centre vers l'est. */
	private static Imposter above(EarthLayout layout, double height, double x) {
		return EarthMapping.imposter(layout, 0, layout.centerX() + x, layout.centerY() + layout.halfSize() + height, layout.centerZ(), 512.0);
	}

	private static int center(EarthFace face) {
		return EarthLight.surface(facing(face, 1, 1, 2));
	}

	private static Vector3f grid(EarthFace face, float i, float j, int grid) {
		return face.point(2.0F * i / grid - 1.0F, 2.0F * j / grid - 1.0F);
	}

	private static float facing(EarthFace face, float i, float j, int grid) {
		Vector3f p = grid(face, i, j, grid);
		return EarthLight.facing(p.x, p.y, p.z, SUN);
	}

	private static int difference(int first, int second) {
		return Math.max(Math.abs(ARGB.red(first) - ARGB.red(second)),
			Math.max(Math.abs(ARGB.green(first) - ARGB.green(second)), Math.abs(ARGB.blue(first) - ARGB.blue(second))));
	}
}
