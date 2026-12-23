package com.spacecraft.content.block.armor.shape;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/**
 * Les 47 tuiles des textures connectées : la table ({@link ConnectedTiles}) et les images de {@code textures/block/connected}
 * ({@code tools/gen_textures.py}), qui doivent parler du même numéro. Des surfaces de forme quelconque sont assemblées tuile par tuile,
 * puis comparées pixel par pixel à leur contour réel : un cadre troué, un trait du mauvais côté ou un pixel manquant dans un coin
 * intérieur font échouer.
 */
class ConnectedTilesTest {
	private static final Path TILES = Path.of(System.getProperty("spacecraft.buildDir", "build")).toAbsolutePath().getParent()
		.resolve("src/main/resources/assets/spacecraft/textures/block/connected");
	/** Les 47 masques utiles, écrits à la main (bits : haut 1, haut-droite 2, droite 4… dans le sens des aiguilles d'une montre). */
	private static final int[] MASKS = {0, 1, 4, 5, 7, 16, 17, 20, 21, 23, 28, 29, 31, 64, 65, 68, 69, 71, 80, 81, 84, 85, 87, 92, 93, 95, 112, 113, 116,
		117, 119, 124, 125, 127, 193, 197, 199, 209, 213, 215, 221, 223, 241, 245, 247, 253, 255};
	private static final int[][] AROUND = {{0, -1}, {1, -1}, {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}};
	private static final String[] TEXTURES = {"light_armor_block", "heavy_armor_block", "window_block"};
	/** Largeur du trait de chaque texture, et ses couleurs (RVB), du bord vers l'intérieur : côté éclairé (haut, gauche) puis ombré. */
	private static final int[] RIM = {1, 3, 2};
	private static final int[][] LIT = {{0xD6DBE0}, {0x232730, 0x6A737F, 0x5C6470}, {0x232730, 0xB1B8C0}};
	private static final int[][] DIM = {{0x6A737F}, {0x232730, 0x232730, 0x363C47}, {0x232730, 0x4E5662}};

	private static BufferedImage read(String name) throws IOException {
		Path file = TILES.resolve(name + ".png");
		assertTrue(Files.exists(file), "tuile absente : " + file + " (python tools/gen_textures.py --connected)");
		BufferedImage image = ImageIO.read(file.toFile());
		assertEquals(16, image.getWidth(), name);
		assertEquals(16, image.getHeight(), name);
		return image;
	}

	private static String tile(String texture, int index) {
		return String.format(Locale.ROOT, "%s_%02d", texture, index);
	}

	@Test
	void fortySevenMasks() {
		assertEquals(47, ConnectedTiles.COUNT);
		assertArrayEquals(MASKS, IntStream.range(0, ConnectedTiles.COUNT).map(ConnectedTiles::mask).toArray());
		for (int mask = 0; mask < 256; mask++) {
			int kept = mask;
			for (int corner = 1; corner < 8; corner += 2) {
				boolean before = (mask >> corner - 1 & 1) != 0;
				boolean after = (mask >> (corner + 1) % 8 & 1) != 0;
				if (!before || !after) {
					kept &= ~(1 << corner);
				}
			}
			assertEquals(kept, ConnectedTiles.mask(ConnectedTiles.index(mask)), "masque " + mask);
		}
	}

	@Test
	void onlyTheExpectedImages() throws IOException {
		Set<String> expected = new HashSet<>();
		for (String texture : TEXTURES) {
			for (int index = 0; index < 47; index++) {
				expected.add(tile(texture, index) + ".png");
				expected.add(tile(texture + "_damaged", index) + ".png");
			}
		}
		for (int index = 0; index < 47; index++) {
			expected.add(tile("window_block_painted", index) + ".png");
			expected.add(tile("window_block_painted_damaged", index) + ".png");
		}
		try (Stream<Path> files = Files.list(TILES)) {
			assertEquals(expected, new HashSet<>(files.map(file -> file.getFileName().toString()).toList()));
		}
	}

	/**
	 * Surfaces de 7 × 7 cases tirées au hasard, plus la forme en L de la planche de référence et un anneau. Attendu de chaque pixel,
	 * d'après la surface entière : à moins de {@code RIM} pixels du vide (diagonales comprises), la couleur de son rang ; ailleurs, aucune
	 * couleur de trait.
	 */
	@Test
	void bordersFollowTheOutline() throws IOException {
		Random random = new Random(47L);
		for (int t = 0; t < TEXTURES.length; t++) {
			BufferedImage[] images = new BufferedImage[47];
			for (int index = 0; index < 47; index++) {
				images[index] = read(tile(TEXTURES[t], index));
			}
			Set<Integer> used = new HashSet<>();
			for (int run = 0; run < 60; run++) {
				boolean[][] cells = new boolean[9][9];
				for (int x = 1; x < 8; x++) {
					for (int y = 1; y < 8; y++) {
						cells[x][y] = switch (run) {
							case 0 -> x <= 4 && y <= 4 || y >= 3 && y <= 4 && x <= 6;
							case 1 -> x != 4 || y != 4;
							default -> random.nextDouble() < 0.35 + 0.6 * run / 60.0;
						};
					}
				}
				for (int cx = 1; cx < 8; cx++) {
					for (int cy = 1; cy < 8; cy++) {
						if (!cells[cx][cy]) {
							continue;
						}
						int mask = 0;
						for (int i = 0; i < 8; i++) {
							mask |= cells[cx + AROUND[i][0]][cy + AROUND[i][1]] ? 1 << i : 0;
						}
						int index = ConnectedTiles.index(mask);
						used.add(index);
						for (int px = 0; px < 16; px++) {
							for (int py = 0; py < 16; py++) {
								checkPixel(cells, t, cx * 16 + px, cy * 16 + py, images[index].getRGB(px, py), "surface " + run + ", " + tile(TEXTURES[t], index)
									+ " (" + px + ", " + py + ")");
							}
						}
					}
				}
			}
			assertEquals(47, used.size(), "toutes les tuiles vues : " + used);
		}
	}

	private static boolean inside(boolean[][] cells, int x, int y) {
		return cells[x >> 4][y >> 4];
	}

	private static void checkPixel(boolean[][] cells, int t, int x, int y, int argb, String where) {
		int rgb = argb & 0xFFFFFF;
		int rank = -1;
		boolean lit = false;
		boolean dim = false;
		for (int k = 1; k <= RIM[t] && rank < 0; k++) {
			boolean top = !inside(cells, x, y - k);
			boolean left = !inside(cells, x - k, y);
			boolean bottom = !inside(cells, x, y + k);
			boolean right = !inside(cells, x + k, y);
			if (top || left || bottom || right) {
				rank = k - 1;
				lit = top || left;
				dim = bottom || right;
			}
		}
		for (int k = 1; k <= RIM[t] && rank < 0; k++) {
			for (int i = -k; i <= k; i++) {
				if (!inside(cells, x + i, y - k) || !inside(cells, x + i, y + k) || !inside(cells, x - k, y + i) || !inside(cells, x + k, y + i)) {
					// Coin intérieur : la couleur dépend du trait prolongé, l'un ou l'autre.
					rank = k - 1;
					lit = true;
					dim = true;
				}
			}
		}
		if (rank < 0) {
			for (int k = 0; k < RIM[t]; k++) {
				assertNotEquals(LIT[t][k], rgb, where + " : couleur de trait hors du contour");
				assertNotEquals(DIM[t][k], rgb, where + " : couleur de trait hors du contour");
			}
			return;
		}
		assertTrue(lit && rgb == LIT[t][rank] || dim && rgb == DIM[t][rank], where + " : trait de rang " + rank + ", couleur " + Integer.toHexString(rgb));
		assertEquals(0xFF, argb >>> 24, where + " : trait opaque");
	}

	/** Une armure n'a aucun pixel transparent (elle cache ce qui est derrière) ; le verre reste translucide dans son cadre. */
	@Test
	void opacity() throws IOException {
		for (String texture : TEXTURES) {
			for (int index = 0; index < 47; index++) {
				for (String name : List.of(tile(texture, index), tile(texture + "_damaged", index))) {
					BufferedImage image = read(name);
					int clear = 0;
					for (int x = 0; x < 16; x++) {
						for (int y = 0; y < 16; y++) {
							clear += image.getRGB(x, y) >>> 24 < 0xFF ? 1 : 0;
						}
					}
					assertTrue(texture.startsWith("window") ? clear > 100 : clear == 0, name + " : " + clear + " pixels translucides");
				}
			}
		}
	}

	/** Vitre à peindre : la même que la vitre, transparence comprise, mais grise, pour que la teinte donne la couleur choisie. */
	@Test
	void paintedGlassIsNeutral() throws IOException {
		for (String stage : List.of("", "_damaged")) {
			for (int index = 0; index < 47; index++) {
				String name = tile("window_block_painted" + stage, index);
				BufferedImage glass = read(tile("window_block" + stage, index));
				BufferedImage painted = read(name);
				for (int x = 0; x < 16; x++) {
					for (int y = 0; y < 16; y++) {
						int argb = painted.getRGB(x, y);
						assertEquals(glass.getRGB(x, y) >>> 24, argb >>> 24, name + " : transparence");
						assertTrue((argb >> 16 & 0xFF) == (argb >> 8 & 0xFF) && (argb >> 8 & 0xFF) == (argb & 0xFF), name + " : gris");
					}
				}
			}
		}
	}

	/** Les dégâts ne sautent pas d'une tuile à l'autre : un pixel intact donné devient toujours le même pixel abîmé. */
	@Test
	void damageDoesNotMoveBetweenTiles() throws IOException {
		for (String texture : TEXTURES) {
			Map<Long, Integer> known = new HashMap<>();
			int changed = 0;
			for (int index = 0; index < 47; index++) {
				BufferedImage intact = read(tile(texture, index));
				BufferedImage damaged = read(tile(texture + "_damaged", index));
				for (int x = 0; x < 16; x++) {
					for (int y = 0; y < 16; y++) {
						long key = (long) (y * 16 + x) << 32 | intact.getRGB(x, y) & 0xFFFFFFFFL;
						Integer previous = known.putIfAbsent(key, damaged.getRGB(x, y));
						assertEquals(previous == null ? damaged.getRGB(x, y) : previous, damaged.getRGB(x, y), tile(texture + "_damaged", index) + " (" + x + ", " + y + ")");
						changed += damaged.getRGB(x, y) != intact.getRGB(x, y) ? 1 : 0;
					}
				}
			}
			assertTrue(changed > 47 * 20, texture + " : dégâts presque invisibles, " + changed + " pixels");
		}
	}
}
