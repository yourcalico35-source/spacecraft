package com.spacecraft.ship.collision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.SpaceCraft;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Le cache de zone ({@link WorldRegionCache} : sections décodées d'un coup, masques de bits) répond exactement comme une lecture case par
 * case et comme sa version d'origine ({@link LegacyWorldContacts.Cache}) : mêmes boîtes, mêmes réponses d'occupation, mêmes arêtes dans
 * le même ordre. Zones au hasard dans un monde de vraies sections ({@link SectionTestWorld}) : toutes les formes de palette, blocs
 * partiels, décalés, à forme dynamique, chunk indisponible, limites du monde.
 */
class WorldRegionCacheTest {
	/** Monde de 4 × 4 × 4 sections autour de l'origine, du bas (y = −32) au haut (y = 31) du monde. */
	private static final int LOW = -2;
	private static final int HIGH = 1;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static SectionTestWorld world(Random random, Set<SectionTestWorld.Recipe> seen) {
		return world(random, seen, 0, 0);
	}

	/** Même monde, décalé de {@code baseX} et {@code baseZ} sections. */
	private static SectionTestWorld world(Random random, Set<SectionTestWorld.Recipe> seen, int baseX, int baseZ) {
		SectionTestWorld world = new SectionTestWorld(LOW << 4, (HIGH << 4) + 15);
		SectionTestWorld.Recipe[] recipes = SectionTestWorld.Recipe.values();
		for (int sx = LOW; sx <= HIGH; sx++) {
			for (int sy = LOW; sy <= HIGH; sy++) {
				for (int sz = LOW; sz <= HIGH; sz++) {
					SectionTestWorld.Recipe recipe = recipes[random.nextInt(recipes.length)];
					world.fill(baseX + sx, sy, baseZ + sz, recipe, random);
					seen.add(recipe);
				}
			}
		}
		if (random.nextInt(3) == 0) {
			world.markUnavailable(baseX + LOW + random.nextInt(4), baseZ + LOW + random.nextInt(4));
		}
		return world;
	}

	@Test
	void randomZonesMatchTheWorldAndTheOriginalCache() {
		Set<SectionTestWorld.Recipe> seen = EnumSet.noneOf(SectionTestWorld.Recipe.class);
		int beyondOriginal = 0;
		int features = 0;
		for (int seed = 0; seed < 40; seed++) {
			Random random = new Random(seed);
			SectionTestWorld world = world(random, seen);
			WorldRegionCache cache = new WorldRegionCache();
			LegacyWorldContacts original = new LegacyWorldContacts();
			for (int zone = 0; zone < 8; zone++) {
				String label = "graine " + seed + ", zone " + zone;
				// Une zone sur quatre dépasse les 65 536 cases du cache d'origine ; toutes peuvent déborder du monde.
				int span = zone % 4 == 3 ? 60 : 4 + random.nextInt(34);
				int minX = -36 + random.nextInt(30);
				int minY = -36 + random.nextInt(30);
				int minZ = -36 + random.nextInt(30);
				int maxX = minX + random.nextInt(span) + (span == 60 ? 12 : 0);
				int maxY = minY + random.nextInt(span) + (span == 60 ? 12 : 0);
				int maxZ = minZ + random.nextInt(span) + (span == 60 ? 12 : 0);
				world.cellByCell = zone % 4 == 2;
				features += assertSameZone(world, cache, original, random, label, minX, minY, minZ, maxX, maxY, maxZ);
				beyondOriginal += original.cache.active() ? 0 : 1;
				cache.clear();
			}
		}
		assertEquals(EnumSet.allOf(SectionTestWorld.Recipe.class), seen, "chaque forme de section doit être tirée");
		assertTrue(beyondOriginal > 20, "zones au-delà de l'ancienne limite : " + beyondOriginal);
		assertTrue(features > 10_000, "arêtes relevées : " + features);
	}

	/**
	 * Compare la zone du cache à la version d'origine (ou, au-delà de sa limite, à la lecture directe) : boîtes et voisinage de chaque
	 * case, bordure comprise, boîtes de cases au hasard, arêtes.
	 *
	 * @return nombre d'arêtes relevées
	 */
	private static int assertSameZone(SectionTestWorld world, WorldRegionCache cache, LegacyWorldContacts original, Random random, String label,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		assertTrue(cache.fill(world, minX, minY, minZ, maxX, maxY, maxZ), label);
		boolean comparable = original.cache.fill(world, minX, minY, minZ, maxX, maxY, maxZ);
		ShapeSource expected = comparable ? original.cache : world;
		for (int x = minX - 1; x <= maxX + 1; x++) {
			for (int y = minY - 1; y <= maxY + 1; y++) {
				for (int z = minZ - 1; z <= maxZ + 1; z++) {
					assertSameBoxes(expected.boxesAt(x, y, z), cache.boxesAt(x, y, z), label, x, y, z);
					if (!comparable && (x * 31 + y * 17 + z & 31) != 0) {
						// Réponse de référence lente (27 lectures) : une case sur 32.
						continue;
					}
					boolean around = comparable ? original.cache.anyBlocksAround(x, y, z)
						: anyBlocks(world, minX, minY, minZ, maxX, maxY, maxZ, x - 1, y - 1, z - 1, x + 1, y + 1, z + 1);
					if (around != cache.anyBlocksAround(x, y, z)) {
						throw new AssertionError(label + " : voisinage de " + x + ", " + y + ", " + z + ", attendu " + around);
					}
				}
			}
		}
		for (int question = 0; question < 400; question++) {
			int reach = question % 3 == 0 ? 40 : 12;
			int x0 = minX - 2 + random.nextInt(maxX - minX + 4);
			int y0 = minY - 2 + random.nextInt(maxY - minY + 4);
			int z0 = minZ - 2 + random.nextInt(maxZ - minZ + 4);
			int x1 = x0 - 1 + random.nextInt(reach);
			int y1 = y0 - 1 + random.nextInt(reach);
			int z1 = z0 - 1 + random.nextInt(reach);
			boolean any = comparable ? original.cache.anyBlocks(x0, y0, z0, x1, y1, z1)
				: anyBlocks(world, minX, minY, minZ, maxX, maxY, maxZ, x0, y0, z0, x1, y1, z1);
			assertEquals(any, cache.anyBlocks(x0, y0, z0, x1, y1, z1), () -> label + " : boîte " + x0 + ", " + y0 + ", " + z0 + " à " + x1 + ", "
				+ y1 + ", " + z1);
		}
		return assertSameFeatures(world, original, random, label, minX, minY, minZ, maxX, maxY, maxZ);
	}

	/** Même relevé d'arêtes par le cache, par la lecture directe et par la version d'origine : mêmes points, même ordre, mêmes clés. */
	private static int assertSameFeatures(SectionTestWorld world, LegacyWorldContacts original, Random random, String label, int minX, int minY, int minZ,
			int maxX, int maxY, int maxZ) {
		TestShip[] ships = new TestShip[3];
		double cx = (minX + maxX + 1) * 0.5;
		double cy = (minY + maxY + 1) * 0.5;
		double cz = (minZ + maxZ + 1) * 0.5;
		Quaterniond rotation = new Quaterniond().rotationXYZ(random.nextDouble() * 6.0, random.nextDouble() * 6.0, random.nextDouble() * 6.0);
		double reach = random.nextDouble() * 2.0;
		int size = 1 + random.nextInt(12);
		double[] bounds = new double[6];
		for (int i = 0; i < ships.length; i++) {
			ships[i] = new TestShip(world).box(0, 0, 0, size, 1, size, Blocks.STONE.defaultBlockState()).place(cx, cy, cz, new Quaterniond(rotation));
			assertTrue(ships[i].body.localBounds(bounds));
			ships[i].body.setBody(ships[i].state, ships[i].inverseMass, ships[i].inverseInertia, ships[i].centerOfMass);
			ships[i].body.refreshPose();
		}
		original.collectFeatures(ships[0].body, original.cache.active() ? original.cache : world, world, bounds, reach, minX, minY, minZ, maxX, maxY, maxZ);
		assertTrue(ships[1].body.regionCache.fill(world, minX, minY, minZ, maxX, maxY, maxZ));
		WorldContactGenerator.collectFeatures(ships[1].body, world, bounds, reach, minX, minY, minZ, maxX, maxY, maxZ);
		ships[1].body.regionCache.clear();
		WorldContactGenerator.collectFeatures(ships[2].body, world, bounds, reach, minX, minY, minZ, maxX, maxY, maxZ);
		for (int i = 1; i < 3; i++) {
			assertArrayEquals(ships[0].body.featureKeys.toLongArray(), ships[i].body.featureKeys.toLongArray(), label + " : clés des arêtes, voie " + i);
			assertArrayEquals(ships[0].body.worldFeatures.toDoubleArray(), ships[i].body.worldFeatures.toDoubleArray(), 0.0, label + " : arêtes, voie " + i);
		}
		return ships[0].body.featureKeys.size();
	}

	/** Réponse de référence : vrai si la boîte déborde de la zone, faux si elle est à l'envers, sinon exacte. */
	private static boolean anyBlocks(CollisionWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
			int x0, int y0, int z0, int x1, int y1, int z1) {
		if (x0 < minX || y0 < minY || z0 < minZ || x1 > maxX || y1 > maxY || z1 > maxZ) {
			return true;
		}
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if (!world.boxesAt(x, y, z).isEmpty()) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Mêmes boîtes ; les trois constantes doivent être la même instance (plein, vide et inconnu se comparent par identité). */
	private static void assertSameBoxes(BlockBoxes expected, BlockBoxes actual, String label, int x, int y, int z) {
		boolean same = expected == actual;
		if (!same && expected.count() == actual.count() && !expected.isEmpty() && !expected.isFull() && !actual.isFull()) {
			same = true;
			for (int box = 0; box < expected.count(); box++) {
				for (int k = 0; k < 6; k++) {
					same &= expected.get(box, k) == actual.get(box, k);
				}
			}
		}
		if (!same) {
			throw new AssertionError(label + " : boîtes différentes en " + x + ", " + y + ", " + z);
		}
	}

	/** Zone longue de cinq mots de 64 cases par rangée : un bloc seul est vu dans le premier mot, le dernier et tous ceux du milieu. */
	@Test
	void questionsAcrossManyWordsFindEveryBlock() {
		Random random = new Random(13);
		WorldRegionCache cache = new WorldRegionCache();
		LegacyWorldContacts.Cache original = new LegacyWorldContacts.Cache();
		int origin = -150 & ~15;
		int middle = 0;
		int missed = 0;
		for (int blockX = -150; blockX <= 150; blockX++) {
			int x = blockX;
			SectionTestWorld world = new SectionTestWorld(0, 15).set(x, 5, 5, Blocks.STONE.defaultBlockState());
			assertTrue(cache.fill(world, -150, 1, 1, 150, 12, 12));
			assertTrue(original.fill(world, -150, 1, 1, 150, 12, 12));
			for (int question = 0; question < 60; question++) {
				int x0 = -150 + random.nextInt(140);
				int x1 = 150 - random.nextInt(140);
				int first = x0 - origin >> 6;
				int last = x1 - origin >> 6;
				if (last - first < 2) {
					continue;
				}
				int y0 = 1 + random.nextInt(6);
				int z0 = 1 + random.nextInt(6);
				int y1 = y0 + random.nextInt(6);
				int z1 = z0 + random.nextInt(6);
				boolean expected = x >= x0 && x <= x1 && 5 >= y0 && 5 <= y1 && 5 >= z0 && 5 <= z1;
				assertEquals(expected, original.anyBlocks(x0, y0, z0, x1, y1, z1));
				assertEquals(expected, cache.anyBlocks(x0, y0, z0, x1, y1, z1), () -> "bloc en x = " + x + ", question de " + x0 + " à " + x1);
				int word = x - origin >> 6;
				middle += expected && word > first && word < last ? 1 : 0;
				missed += expected ? 0 : 1;
			}
			cache.clear();
		}
		assertTrue(middle > 500 && missed > 500, "blocs vus par un mot du milieu : " + middle + ", réponses négatives : " + missed);
	}

	/** Zones entières et leurs arêtes à un million puis près de 29 millions de blocs de l'origine, des deux côtés. */
	@Test
	void zonesFarFromTheOriginMatch() {
		for (int base : new int[] {62_500, -62_500, 1_800_000, -1_800_000}) {
			Random random = new Random(base);
			SectionTestWorld world = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class), base, -base);
			WorldRegionCache cache = new WorldRegionCache();
			LegacyWorldContacts original = new LegacyWorldContacts();
			int features = 0;
			for (int zone = 0; zone < 8; zone++) {
				int minX = (base << 4) - 34 + random.nextInt(30);
				int minY = -34 + random.nextInt(30);
				int minZ = (-base << 4) - 34 + random.nextInt(30);
				features += assertSameZone(world, cache, original, random, "base " + base + ", zone " + zone, minX, minY, minZ, minX + 4 + random.nextInt(30),
					minY + 4 + random.nextInt(30), minZ + 4 + random.nextInt(30));
				cache.clear();
			}
			assertTrue(features > 1_000, "base " + base + ", arêtes relevées : " + features);
		}
	}

	/** Une lecture qui échoue au milieu d'une zone (monde en panne) ne laisse rien derrière elle : ni zone active, ni tampon sale ou partagé. */
	@Test
	void failedFillLeavesCleanBuffers() {
		Random random = new Random(17);
		int failures = 0;
		for (int round = 0; round < 30; round++) {
			SectionTestWorld broken = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class));
			SectionTestWorld first = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class));
			SectionTestWorld second = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class));
			broken.cellByCell = round % 3 == 0;
			SpyWorld spy = new SpyWorld(broken);
			spy.failAt = 1 + random.nextInt(round % 3 == 0 ? 20_000 : 200);
			WorldRegionCache a = new WorldRegionCache();
			WorldRegionCache b = new WorldRegionCache();
			try {
				a.fill(spy, -30, -30, -30, 9, 9, 9);
			} catch (SpyWorld.Failure expected) {
				failures++;
				assertFalse(a.active(), "zone inactive après l'échec");
				assertTrue(a.anyBlocks(0, 0, 0, 1, 1, 1) && a.anyBlocksAround(0, 0, 0), "réponse prudente après l'échec");
			}
			if (round % 2 == 0) {
				a.clear();
			}
			assertTrue(a.fill(first, -25, -28, -20, 14, 6, 12));
			assertTrue(b.fill(second, -25, -28, -20, 14, 6, 12));
			for (int x = -25; x <= 14; x++) {
				for (int y = -28; y <= 6; y++) {
					for (int z = -20; z <= 12; z++) {
						assertSameBoxes(first.boxesAt(x, y, z), a.boxesAt(x, y, z), "après l'échec " + round, x, y, z);
						assertSameBoxes(second.boxesAt(x, y, z), b.boxesAt(x, y, z), "autre corps, après l'échec " + round, x, y, z);
					}
				}
			}
			a.clear();
			b.clear();
			assertSameZone(first, a, new LegacyWorldContacts(), random, "réutilisé après l'échec " + round, -25, -28, -20, 14, 6, 12);
			a.clear();
		}
		assertTrue(failures > 15, "échecs provoqués : " + failures);
	}

	/** Une tranche qui a moins de cases que la palette n'a d'états est lue case par case, au-delà la section est décodée : mêmes réponses. */
	@Test
	void smallSlicesOfARichPaletteAreReadCellByCell() {
		Random random = new Random(19);
		SectionTestWorld world = new SectionTestWorld(0, 15);
		world.fill(0, 0, 0, SectionTestWorld.Recipe.EIGHT_BITS, random);
		assertEquals(200, SectionStates.palette(SectionStates.data(world.statesAt(0, 0, 0))).getSize(), "états de la palette");
		SpyWorld spy = new SpyWorld(world);
		WorldRegionCache cache = new WorldRegionCache();
		int[][] sizes = {{3, 3, 3}, {11, 9, 2}, {2, 10, 10}, {9, 9, 9}};
		for (int[] size : sizes) {
			int cells = size[0] * size[1] * size[2];
			spy.boxReads = 0;
			assertTrue(cache.fill(spy, 2, 3, 4, 1 + size[0], 2 + size[1], 3 + size[2]));
			if (cells < 200) {
				assertEquals(cells, spy.boxReads, cells + " cases : lues une à une");
			} else {
				// Restent les états à forme dynamique, toujours demandés au monde.
				assertTrue(spy.boxReads < cells / 4, cells + " cases : section décodée, " + spy.boxReads + " lectures du monde");
			}
			cache.clear();
			assertSameZone(world, cache, new LegacyWorldContacts(), random, cells + " cases", 2, 3, 4, 1 + size[0], 2 + size[1], 3 + size[2]);
			cache.clear();
		}
	}

	/** Section d'un seul bloc partiel : ses boîtes viennent de la palette, sauf forme dynamique (le décalage dépend de la position). */
	@Test
	void uniformPartialSectionsAreReadFromTheirPalette() {
		Random random = new Random(23);
		WorldRegionCache cache = new WorldRegionCache();
		for (SectionTestWorld.Recipe recipe : new SectionTestWorld.Recipe[] {SectionTestWorld.Recipe.ONLY_SLAB, SectionTestWorld.Recipe.ONLY_BAMBOO}) {
			SectionTestWorld world = new SectionTestWorld(0, 15);
			world.fill(0, 0, 0, recipe, random);
			SpyWorld spy = new SpyWorld(world);
			assertTrue(cache.fill(spy, 0, 0, 0, 15, 15, 15));
			assertEquals(recipe == SectionTestWorld.Recipe.ONLY_SLAB ? 0 : 4096, spy.boxReads, recipe + " : cases demandées au monde");
			cache.clear();
			assertSameZone(world, cache, new LegacyWorldContacts(), random, recipe.toString(), -2, -2, -2, 17, 17, 17);
			cache.clear();
		}
	}

	/** Stockage d'un autre mod : mêmes réponses case par case, un seul avertissement qui nomme sa classe ; rien pour une palette globale. */
	@Test
	void unknownStorageIsReportedOnce() {
		List<String> warnings = new ArrayList<>();
		AbstractAppender appender = new AbstractAppender("spacecraft-region-cache", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				if (event.getMessage().getFormattedMessage().contains("Stockage de section inconnu")) {
					warnings.add(event.getMessage().getFormattedMessage());
				}
			}
		};
		appender.start();
		Logger logger = (Logger) LogManager.getLogger(SpaceCraft.MOD_ID);
		logger.addAppender(appender);
		try {
			Random random = new Random(29);
			SectionTestWorld world = new SectionTestWorld(0, 15);
			world.fill(0, 0, 0, SectionTestWorld.Recipe.GLOBAL, random);
			world.fill(1, 0, 0, SectionTestWorld.Recipe.MIXED, random);
			world.fill(2, 0, 0, SectionTestWorld.Recipe.LAYERS, random);
			WorldRegionCache cache = new WorldRegionCache();
			assertSameZone(world, cache, new LegacyWorldContacts(), random, "stockages vanilla", 1, 0, 0, 46, 15, 15);
			assertEquals(List.of(), warnings, "palette globale et stockages vanilla : cas normaux");
			world.replaceStorage(1, 0, 0);
			world.replaceStorage(2, 0, 0);
			for (int i = 0; i < 2; i++) {
				assertSameZone(world, cache, new LegacyWorldContacts(), random, "stockage inconnu", 1, 0, 0, 46, 15, 15);
			}
			cache.clear();
			assertEquals(1, warnings.size(), "un seul avertissement : " + warnings);
			assertTrue(warnings.getFirst().contains(SectionTestWorld.OtherStorage.class.getName()), warnings.getFirst());
		} finally {
			logger.removeAppender(appender);
			appender.stop();
		}
	}

	/** Monde qui compte les cases lues une à une, et tombe en panne au {@link #failAt}-ième appel. */
	private static final class SpyWorld implements CollisionWorld {
		private final CollisionWorld world;
		private int calls;
		int boxReads;
		int failAt = Integer.MAX_VALUE;

		SpyWorld(CollisionWorld world) {
			this.world = world;
		}

		static final class Failure extends RuntimeException {
			private static final long serialVersionUID = 1L;
		}

		private void call() {
			if (++calls == failAt) {
				throw new Failure();
			}
		}

		@Override
		public Region scan(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
			call();
			return world.scan(minX, minY, minZ, maxX, maxY, maxZ);
		}

		@Override
		public BlockBoxes boxesAt(int x, int y, int z) {
			call();
			boxReads++;
			return world.boxesAt(x, y, z);
		}

		@Override
		public @Nullable PalettedContainer<BlockState> statesAt(int x, int y, int z) {
			call();
			return world.statesAt(x, y, z);
		}
	}

	/** Les recettes donnent bien les palettes annoncées, et leur stockage est lisible d'un coup (sinon tout passerait case par case). */
	@Test
	void sectionsCoverEveryPaletteAndAreReadable() {
		SectionTestWorld world = new SectionTestWorld(0, 15);
		Random random = new Random(7);
		SectionTestWorld.Recipe[] recipes = {SectionTestWorld.Recipe.ONLY_STONE, SectionTestWorld.Recipe.LAYERS, SectionTestWorld.Recipe.FIVE_BITS,
			SectionTestWorld.Recipe.EIGHT_BITS, SectionTestWorld.Recipe.GLOBAL};
		int[] bits = new int[recipes.length];
		for (int i = 0; i < recipes.length; i++) {
			world.fill(i, 0, 0, recipes[i], random);
			bits[i] = world.bits(i, 0, 0);
			Object data = SectionStates.data(world.statesAt(i << 4, 0, 0));
			assertNotNull(data, "stockage lisible");
			assertEquals(bits[i], SectionStates.storage(data).getBits());
			assertSame(world.statesAt(i << 4, 0, 0).get(3, 2, 1), SectionStates.palette(data).valueFor(SectionStates.storage(data).get(2 << 8 | 1 << 4 | 3)));
		}
		assertEquals(0, bits[0], "une seule valeur");
		assertEquals(4, bits[1], "seize états au plus");
		assertEquals(5, bits[2], "plus de seize états");
		assertEquals(8, bits[3], "deux cents états");
		assertTrue(bits[4] > 8, "palette globale : " + bits[4]);
	}

	/** Deux corps du même îlot ont leurs zones en même temps : les tampons prêtés ne sont jamais partagés. */
	@Test
	void simultaneousZonesDoNotShareBuffers() {
		Random random = new Random(11);
		SectionTestWorld first = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class));
		SectionTestWorld second = world(random, EnumSet.noneOf(SectionTestWorld.Recipe.class));
		WorldRegionCache a = new WorldRegionCache();
		WorldRegionCache b = new WorldRegionCache();
		for (int round = 0; round < 3; round++) {
			assertTrue(a.fill(first, -30, -30, -30, 9, 9, 9));
			assertTrue(b.fill(second, -30, -30, -30, 9, 9, 9));
			for (int x = -30; x <= 9; x++) {
				for (int y = -30; y <= 9; y++) {
					for (int z = -30; z <= 9; z++) {
						assertSameBoxes(first.boxesAt(x, y, z), a.boxesAt(x, y, z), "premier corps", x, y, z);
						assertSameBoxes(second.boxesAt(x, y, z), b.boxesAt(x, y, z), "second corps", x, y, z);
					}
				}
			}
			// Rendus deux fois : un tampon ne doit pas être prêté à deux corps ensuite.
			a.clear();
			a.clear();
			b.clear();
		}
	}

	/** Clés des points d'un cube plein calculées en entiers : mêmes clés que par arrondi, jusqu'aux bords du monde. */
	@Test
	void integerKeysMatchRoundedKeys() {
		Random random = new Random(5);
		for (int i = 0; i < 100_000; i++) {
			int range = i % 2 == 0 ? 200 : 60_000_000;
			long hx = random.nextInt(2 * range + 1) - range;
			long hy = random.nextInt(8_001) - 4_000;
			long hz = random.nextInt(2 * range + 1) - range;
			assertEquals(HullSampler.key(hx * 0.5, hy * 0.5, hz * 0.5), HullSampler.keyOfHalves(hx, hy, hz));
		}
	}

	@Test
	void tooLargeZonesStayOutOfTheCache() {
		SectionTestWorld world = new SectionTestWorld(0, 15).uniform(0, 0, 0, Blocks.STONE.defaultBlockState());
		WorldRegionCache cache = new WorldRegionCache();
		assertFalse(cache.fill(world, 0, 0, 0, 127, 127, 64), "plus de " + WorldRegionCache.MAX_VOLUME + " cases");
		assertFalse(cache.active());
		assertTrue(cache.anyBlocks(100, 100, 40, 101, 101, 41), "réponse prudente hors cache");
		assertTrue(cache.anyBlocksAround(100, 100, 40), "réponse prudente hors cache");
		assertFalse(cache.fill(world, 0, 0, 0, 1, 255, 255), "deux cases de large : masques trop grands");
		assertTrue(cache.fill(world, 0, 0, 0, 127, 127, 63), "à la limite exacte");
		assertSame(BlockBoxes.FULL, cache.boxesAt(3, 3, 3));
		assertSame(BlockBoxes.EMPTY, cache.boxesAt(16, 3, 3));
		assertFalse(cache.anyBlocks(16, 0, 0, 127, 127, 63));
		assertTrue(cache.anyBlocks(15, 0, 0, 127, 127, 63));
		cache.clear();
		assertFalse(cache.active());
	}
}
