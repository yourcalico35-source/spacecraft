package com.spacecraft.space.earth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.ClassReferences;
import com.spacecraft.space.earth.EarthMapFormat.Texel;
import com.spacecraft.space.earth.EarthMapping.OverworldPoint;
import java.util.Arrays;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

/**
 * Format de la carte de la Terre (P6C_DESIGN §G, étape 7) : disposition des octets, correspondance texel ↔ Overworld
 * (formules, allers-retours, couverture de la carte), compression aller-retour et décodeur borné (bombe, flux tronqué,
 * plus court, plus long, illisible), vérification de la palette. Sans amorçage de Minecraft.
 */
class EarthMapFormatTest {
	private static final EarthLayout GAME = EarthLayout.DEFAULT.withAnchor(1234.0, -5678.0);
	private static final EarthLayout SMALL = new EarthLayout(40.0, 100.0, -24.0, 16.0, 8.0, -300.0, 77.0);

	@Test
	void bytesAreLaidOutFaceByFace() {
		assertEquals(512 * 512 + 5 * 256 * 256, EarthMapFormat.RAW_SIZE);
		int expected = 0;
		for (EarthFace face : EarthFace.values()) {
			assertEquals(expected, EarthMapFormat.offset(face), face.name());
			int n = EarthMapFormat.resolution(face);
			assertEquals(face == EarthFace.TOP ? 512 : 256, n);
			assertEquals(expected + 3 * n + 5, EarthMapFormat.index(face, 5, 3));
			expected += n * n;
		}
		assertEquals(EarthMapFormat.RAW_SIZE, expected);
		assertThrows(IndexOutOfBoundsException.class, () -> EarthMapFormat.index(EarthFace.EAST, 256, 0));
		assertThrows(IndexOutOfBoundsException.class, () -> EarthMapFormat.index(EarthFace.TOP, 0, -1));
	}

	/** Dessus : 4 blocs de face par texel, donc 32 blocs d'Overworld ; centre du texel (i, j) = ancre − 8192 + 32·i + 16. */
	@Test
	void topTexelsSampleTheirCentre() {
		for (int[] texel : new int[][] {{0, 0}, {255, 256}, {511, 511}, {17, 403}}) {
			OverworldPoint point = EarthMapFormat.texelToOverworld(GAME, EarthFace.TOP, texel[0], texel[1]);
			assertEquals(1234.0 - 8192.0 + 32.0 * texel[0] + 16.0, point.x(), 1.0e-9);
			assertEquals(-5678.0 - 8192.0 + 32.0 * texel[1] + 16.0, point.z(), 1.0e-9);
		}
		// Face est : premier texel de colonne (bord du dessus) juste après L/2 = 8192 ; 64 blocs d'Overworld par texel.
		OverworldPoint east = EarthMapFormat.texelToOverworld(GAME, EarthFace.EAST, 0, 128);
		assertEquals(1234.0 + 8192.0 + 32.0, east.x(), 1.0e-9);
		assertEquals(-5678.0 + 32.0, east.z(), 1.0e-9);
	}

	/** Aller-retour texel → Overworld → texel, sur toutes les faces, pour les deux dispositions. */
	@Test
	void texelRoundTripIsExact() {
		SplittableRandom random = new SplittableRandom(42);
		for (EarthLayout layout : new EarthLayout[] {GAME, SMALL}) {
			for (EarthFace face : EarthFace.values()) {
				int n = EarthMapFormat.resolution(face);
				for (int k = 0; k < 2000; k++) {
					int i = random.nextInt(n);
					int j = random.nextInt(n);
					OverworldPoint point = EarthMapFormat.texelToOverworld(layout, face, i, j);
					assertEquals(new Texel(face, i, j), EarthMapFormat.overworldToTexel(layout, point.x(), point.z()),
						face + " (" + i + ", " + j + ")");
				}
				// Coins de la face.
				for (int[] corner : new int[][] {{0, 0}, {n - 1, 0}, {0, n - 1}, {n - 1, n - 1}}) {
					OverworldPoint point = EarthMapFormat.texelToOverworld(layout, face, corner[0], corner[1]);
					assertEquals(new Texel(face, corner[0], corner[1]), EarthMapFormat.overworldToTexel(layout, point.x(), point.z()));
				}
			}
		}
	}

	/**
	 * Couverture : tout point de la carte est montré par un texel dont le centre est à moins d'une demi-cellule d'Overworld
	 * sur chaque axe (16 blocs sur le dessus, 32 sur les côtés, 64 sous la Terre) ; hors de la carte, le bord.
	 */
	@Test
	void everyMapPointIsShownByANearbyTexel() {
		SplittableRandom random = new SplittableRandom(7);
		double max = GAME.mapHalfExtent();
		for (int k = 0; k < 20_000; k++) {
			double x = GAME.anchorX() + random.nextDouble(-max, max);
			double z = GAME.anchorZ() + random.nextDouble(-max, max);
			Texel texel = EarthMapFormat.overworldToTexel(GAME, x, z);
			OverworldPoint centre = EarthMapFormat.texelToOverworld(GAME, texel.face(), texel.i(), texel.j());
			double half = GAME.scale() * GAME.halfSize() / EarthMapFormat.resolution(texel.face()) * (texel.face() == EarthFace.BOTTOM ? 2.0 : 1.0);
			assertTrue(Math.abs(centre.x() - x) <= half + 1.0e-6 && Math.abs(centre.z() - z) <= half + 1.0e-6,
				"(" + x + ", " + z + ") → " + texel + ", centre " + centre);
		}
		Texel outside = EarthMapFormat.overworldToTexel(GAME, GAME.anchorX() + 10 * max, GAME.anchorZ());
		assertEquals(EarthFace.EAST, outside.face());
		assertEquals(255, outside.i(), "hors carte : ramené sur le bord");
	}

	@Test
	void compressionRoundTrips() {
		byte[] raw = biomeLikeMap(3);
		byte[] compressed = EarthMapFormat.compress(raw);
		assertTrue(compressed.length < raw.length / 4, "compression efficace : " + compressed.length);
		assertTrue(compressed.length <= EarthMapFormat.MAX_COMPRESSED);
		assertArrayEquals(raw, EarthMapFormat.decompress(compressed, EarthMapFormat.RAW_SIZE));
		// Pire cas (octets aléatoires) : toujours sous la limite du paquet.
		byte[] noise = new byte[EarthMapFormat.RAW_SIZE];
		new SplittableRandom(1).nextBytes(noise);
		byte[] worst = EarthMapFormat.compress(noise);
		assertTrue(worst.length <= EarthMapFormat.MAX_COMPRESSED, "pire cas : " + worst.length);
		assertArrayEquals(noise, EarthMapFormat.decompress(worst, EarthMapFormat.RAW_SIZE));
	}

	@Test
	void decoderIsBounded() {
		// Bombe : 16 Mio de zéros tiennent en quelques Kio ; le décodeur s'arrête à la taille attendue et refuse le reste.
		byte[] bomb = EarthMapFormat.compress(new byte[16 * EarthMapFormat.RAW_SIZE]);
		assertTrue(bomb.length < 100_000);
		IllegalArgumentException longer = assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(bomb, EarthMapFormat.RAW_SIZE));
		assertTrue(longer.getMessage().contains("plus longue"), longer.getMessage());
		// Plus court que prévu.
		byte[] shorter = EarthMapFormat.compress(new byte[EarthMapFormat.RAW_SIZE - 1]);
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(shorter, EarthMapFormat.RAW_SIZE));
		// Tronqué.
		byte[] good = EarthMapFormat.compress(biomeLikeMap(5));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(Arrays.copyOf(good, good.length / 2), EarthMapFormat.RAW_SIZE));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(Arrays.copyOf(good, good.length - 1), EarthMapFormat.RAW_SIZE));
		// Illisible, vide.
		byte[] garbage = new byte[4096];
		new SplittableRandom(9).nextBytes(garbage);
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(garbage, EarthMapFormat.RAW_SIZE));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(new byte[0], EarthMapFormat.RAW_SIZE));
		// Bornes de l'appel.
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(good, EarthMapFormat.RAW_SIZE + 1));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.decompress(new byte[EarthMapFormat.MAX_COMPRESSED + 1], 16));
	}

	@Test
	void validationChecksPaletteAndIndices() {
		byte[] raw = biomeLikeMap(2);
		int[] palette = new int[20];
		EarthMapFormat.validate(palette, raw);
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.validate(new int[0], raw));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.validate(new int[257], raw));
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.validate(new int[5], raw), "indice 19 hors d'une palette de 5");
		assertThrows(IllegalArgumentException.class, () -> EarthMapFormat.validate(palette, new byte[100]));
	}

	@Test
	void formatIsPure() {
		assertEquals(Set.of("net/minecraft/world/phys/Vec3"), ClassReferences.minecraftClasses(EarthMapFormat.class));
	}

	/** Carte vraisemblable : grandes plages de 20 catégories (indices 0 à 19), bords irréguliers. */
	private static byte[] biomeLikeMap(long seed) {
		SplittableRandom random = new SplittableRandom(seed);
		byte[] raw = new byte[EarthMapFormat.RAW_SIZE];
		for (EarthFace face : EarthFace.values()) {
			int n = EarthMapFormat.resolution(face);
			int offset = EarthMapFormat.offset(face);
			for (int j = 0; j < n; j++) {
				for (int i = 0; i < n; i++) {
					int region = ((i / 37 + j / 29) * 7 + face.ordinal()) % 20;
					raw[offset + j * n + i] = (byte) (random.nextInt(50) == 0 ? (region + 1) % 20 : region);
				}
			}
		}
		raw[EarthMapFormat.RAW_SIZE - 1] = 19;
		return raw;
	}
}
