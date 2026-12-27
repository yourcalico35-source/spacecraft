package com.spacecraft.space.sky;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Dessin du Soleil ({@link LavaSun}) : déterministe, cube opaque et chaud au centre, couronne qui s'éteint avant le bord du quad ;
 * cube uni du repli à la même place et de la même couleur, face par face.
 */
class LavaSunTest {
	private static final int SIZE = LavaSun.SIZE;
	private static final int[] PIXELS = LavaSun.paint();

	@Test
	void sameDrawingEveryTime() {
		assertArrayEquals(PIXELS, LavaSun.paint());
	}

	@Test
	void cubeIsOpaqueAndHot() {
		int opaque = 0;
		for (int pixel : PIXELS) {
			opaque += pixel >>> 24 == 255 ? 1 : 0;
			assertTrue(((pixel >> 16) & 0xFF) >= 0xE8 && ((pixel >> 16) & 0xFF) >= (pixel & 0xFF), "teinte froide : " + Integer.toHexString(pixel));
		}
		// Le milieu de l'image est dans le cube, dont la silhouette couvre à peu près un dixième du quad.
		for (int j = SIZE * 2 / 5; j < SIZE * 3 / 5; j++) {
			for (int i = SIZE * 2 / 5; i < SIZE * 3 / 5; i++) {
				assertEquals(255, PIXELS[j * SIZE + i] >>> 24, "cube percé en (" + i + ", " + j + ")");
			}
		}
		assertTrue(opaque > PIXELS.length / 12 && opaque < PIXELS.length / 6, "surface du cube : " + opaque + " texels");
	}

	/** Le cube uni du repli couvre le cube dessiné, et chaque face a la couleur moyenne de la vraie : rien ne saute quand il lui cède la place. */
	@Test
	void plainCubeMatchesTheDrawing() {
		long[][] sums = new long[LavaSun.PLAIN_FACES][4];
		int outside = 0;
		int hollow = 0;
		for (int j = 0; j < SIZE; j++) {
			for (int i = 0; i < SIZE; i++) {
				int pixel = PIXELS[j * SIZE + i];
				int face = plainFace((2.0 * (i + 0.5) / SIZE - 1.0) * LavaSun.HALF_SIZE, (1.0 - 2.0 * (j + 0.5) / SIZE) * LavaSun.HALF_SIZE);
				outside += face < 0 && pixel >>> 24 == 255 ? 1 : 0;
				hollow += face >= 0 && pixel >>> 24 < 230 ? 1 : 0;
				if (face >= 0) {
					sums[face][0] += (pixel >> 16) & 0xFF;
					sums[face][1] += (pixel >> 8) & 0xFF;
					sums[face][2] += pixel & 0xFF;
					sums[face][3]++;
				}
			}
		}
		assertTrue(outside == 0 && hollow == 0, "cube uni décalé : " + outside + " texels du cube dessiné hors de lui, " + hollow + " texels vides en lui");
		for (int face = 0; face < sums.length; face++) {
			int color = LavaSun.plainColor(face);
			int mean = 0xFF000000 | Math.round((float) sums[face][0] / sums[face][3]) << 16 | Math.round((float) sums[face][1] / sums[face][3]) << 8
				| Math.round((float) sums[face][2] / sums[face][3]);
			assertEquals(Integer.toHexString(mean), Integer.toHexString(color), "couleur moyenne de la face " + face);
		}
	}

	/** Face du cube uni vue au point (x, y) du plan du quad, ou −1. */
	private static int plainFace(double x, double y) {
		for (int face = 0; face < LavaSun.PLAIN_FACES; face++) {
			boolean inside = true;
			for (int corner = 0; corner < 4; corner++) {
				double[] a = projected(LavaSun.plainCorner(face, corner));
				double[] b = projected(LavaSun.plainCorner(face, (corner + 1) % 4));
				// Sens direct vu de l'œil : l'intérieur est à gauche de chaque côté.
				inside &= (b[0] - a[0]) * (y - a[1]) - (b[1] - a[1]) * (x - a[0]) >= 0.0;
			}
			if (inside) {
				return face;
			}
		}
		return -1;
	}

	private static double[] projected(double[] corner) {
		double k = LavaSun.DISTANCE / (LavaSun.DISTANCE - corner[2]);
		return new double[] {corner[0] * k, corner[1] * k};
	}

	/** Ni bord ni coin du quad visible : transparent sur les bords et hors du cercle inscrit, en s'éteignant sans marche. */
	@Test
	void coronaFadesOutBeforeTheEdge() {
		for (int j = 0; j < SIZE; j++) {
			for (int i = 0; i < SIZE; i++) {
				double r = Math.hypot(i + 0.5 - SIZE / 2.0, j + 0.5 - SIZE / 2.0) / (SIZE / 2.0);
				int alpha = PIXELS[j * SIZE + i] >>> 24;
				assertTrue(r < 0.99 || alpha == 0, "opacité " + alpha + " en (" + i + ", " + j + ")");
				assertTrue(r < 0.9 || alpha <= 3, "couronne encore visible près du bord : " + alpha + " en (" + i + ", " + j + ")");
			}
		}
	}
}
