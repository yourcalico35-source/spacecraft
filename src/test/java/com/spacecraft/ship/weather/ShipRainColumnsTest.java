package com.spacecraft.ship.weather;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Cases de vaisseau qui arrêtent la pluie (chantier « weather ») : prédicat identique à la carte {@code MOTION_BLOCKING} de vanilla,
 * cartes de colonnes sur les trois axes (construction, tenue par le journal égale à une construction neuve, débordement du journal,
 * changement d'instance), rayon exact comparé à un parcours case par case sans carte, quelle que soit la rotation, et coût compté
 * (colonnes visitées, cases testées), pas mesuré en millisecondes.
 */
class ShipRainColumnsTest {
	/** États d'essai, lus après l'amorçage des registres. */
	private static BlockState STONE;
	private static BlockState GLASS;
	private static BlockState TORCH;
	private static BlockState AIR;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		STONE = Blocks.STONE.defaultBlockState();
		GLASS = Blocks.GLASS.defaultBlockState();
		TORCH = Blocks.TORCH.defaultBlockState();
		AIR = Blocks.AIR.defaultBlockState();
	}

	// --- Prédicat -----------------------------------------------------------------------------------------------------------

	@Test
	void predicateMatchesTheMotionBlockingHeightmapForEveryState() {
		int blocking = 0;
		int total = 0;
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			boolean expected = Heightmap.Types.MOTION_BLOCKING.isOpaque().test(state);
			assertEquals(expected, ShipRainColumns.blocksRain(state), state.toString());
			blocking += expected ? 1 : 0;
			total++;
		}
		assertTrue(total > 10_000 && blocking > 1_000 && blocking < total, total + " états, " + blocking + " bloquants");
	}

	// --- Construction --------------------------------------------------------------------------------------------------------

	/** Coque creuse de 9 × 5 × 9 (toutes les faces), trou dans le toit en (4, 4, 4), porte de 2 cases en (0, 1..2, 4). */
	private static ShipBlockStorage hollowCabin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		shell(storage, 0, 0, 0, 8, 4, 8, STONE);
		storage.setBlockState(4, 4, 4, AIR);
		storage.setBlockState(0, 1, 4, AIR);
		storage.setBlockState(0, 2, 4, AIR);
		// Une torche (ne bloque pas) et du verre (bloque) à l'intérieur.
		storage.setBlockState(2, 1, 2, TORCH);
		storage.setBlockState(6, 2, 6, GLASS);
		return storage;
	}

	private static void shell(ShipBlockStorage storage, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state) {
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if (x == x0 || x == x1 || y == y0 || y == y1 || z == z0 || z == z1) {
						storage.setBlockState(x, y, z, state);
					}
				}
			}
		}
	}

	/** Cartes attendues, par force brute : {@code [0]} sommets, {@code [1]} bases (relatifs aux bornes, −1 : vide). */
	/** Cartes attendues de l'axe {@code a}, dans le cadre {@code b} (les bornes du stockage, ou un cadre plus grand qui les contient). */
	private static int[][] expected(ShipBlockStorage storage, BoundingBox b, int a) {
		int[] min = {b.minX(), b.minY(), b.minZ()};
		int[] size = {b.maxX() - b.minX() + 1, b.maxY() - b.minY() + 1, b.maxZ() - b.minZ() + 1};
		int u = a == 0 ? 1 : 0;
		int v = a == 2 ? 1 : 2;
		int[] top = new int[size[u] * size[v]];
		int[] bottom = new int[size[u] * size[v]];
		int[] p = new int[3];
		for (int i = 0; i < size[u]; i++) {
			for (int j = 0; j < size[v]; j++) {
				int index = i * size[v] + j;
				top[index] = -1;
				bottom[index] = -1;
				for (int k = 0; k < size[a]; k++) {
					p[u] = min[u] + i;
					p[v] = min[v] + j;
					p[a] = min[a] + k;
					if (ShipRainColumns.blocksRain(storage.getBlockState(p[0], p[1], p[2]))) {
						if (bottom[index] < 0) {
							bottom[index] = k;
						}
						top[index] = k;
					}
				}
			}
		}
		return new int[][] {top, bottom};
	}

	private static ShipRainColumns built(ShipBlockStorage storage) {
		ShipRainColumns columns = new ShipRainColumns();
		columns.sync(storage);
		for (int axis = 0; axis < 3; axis++) {
			assertTrue(columns.ensureAxis(axis), "axe " + axis);
		}
		return columns;
	}

	private static void assertSameMaps(ShipRainColumns columns, ShipBlockStorage storage, String what) {
		BoundingBox frame = columns.frame();
		BoundingBox bounds = storage.bounds();
		assertNotNull(frame, what + " : pas de cadre");
		assertTrue(frame.minX() <= bounds.minX() && frame.minY() <= bounds.minY() && frame.minZ() <= bounds.minZ()
			&& frame.maxX() >= bounds.maxX() && frame.maxY() >= bounds.maxY() && frame.maxZ() >= bounds.maxZ(),
			what + " : cadre " + frame + " ne contient pas les bornes " + bounds);
		for (int axis = 0; axis < 3; axis++) {
			int[][] expected = expected(storage, frame, axis);
			assertNotNull(columns.tops(axis), what + " : carte " + axis + " jetée");
			assertArrayEquals(expected[0], columns.tops(axis), what + " : sommets, axe " + axis);
			assertArrayEquals(expected[1], columns.bottoms(axis), what + " : bases, axe " + axis);
		}
	}

	@Test
	void hollowCabinMapsOnAllThreeAxes() {
		ShipBlockStorage storage = hollowCabin();
		ShipRainColumns columns = built(storage);
		assertSameMaps(columns, storage, "cabine");
		// Quelques valeurs à la main : axe Y, colonne (x, z) ; index x × 9 + z.
		int[] topY = columns.tops(1);
		int[] bottomY = columns.bottoms(1);
		assertEquals(4, topY[2 * 9 + 2], "toit au-dessus de la torche");
		assertEquals(0, bottomY[2 * 9 + 2], "plancher sous la torche");
		assertEquals(0, topY[4 * 9 + 4], "trou du toit : seul le plancher");
		assertEquals(4, topY[6 * 9 + 6], "toit au-dessus du verre");
		// Axe X, colonne (y, z) ; index y × 9 + z : la porte laisse seulement le mur d'en face.
		assertEquals(8, columns.bottoms(0)[1 * 9 + 4], "porte : mur est seulement");
		assertEquals(8, columns.tops(0)[1 * 9 + 4], "porte : mur est seulement");
		assertEquals(0, columns.bottoms(0)[3 * 9 + 4], "au-dessus de la porte : mur ouest");
	}

	// --- Tenue par le journal ------------------------------------------------------------------------------------------------

	@Test
	void incrementalMapsEqualFreshBuildsAfterRandomEdits() {
		ShipBlockStorage storage = new ShipBlockStorage();
		// Coins fixes : les bornes ne bougent pas, les lots passent par le journal.
		for (int corner = 0; corner < 8; corner++) {
			storage.setBlockState((corner & 1) == 0 ? -6 : 13, (corner & 2) == 0 ? -3 : 8, (corner & 4) == 0 ? -6 : 13, STONE);
		}
		Random random = new Random(20261216L);
		for (int i = 0; i < 600; i++) {
			storage.setBlockState(random.nextInt(18) - 5, random.nextInt(10) - 2, random.nextInt(18) - 5, random.nextBoolean() ? STONE : GLASS);
		}
		ShipRainColumns columns = built(storage);
		long rebuildsBefore = columns.rebuilds();
		BlockState[] palette = {STONE, GLASS, TORCH, AIR};
		for (int batch = 0; batch < 40; batch++) {
			for (int i = 0; i < 50; i++) {
				storage.setBlockState(random.nextInt(18) - 5, random.nextInt(10) - 2, random.nextInt(18) - 5, palette[random.nextInt(palette.length)]);
			}
			columns.sync(storage);
			assertSameMaps(columns, storage, "lot " + batch);
		}
		assertEquals(rebuildsBefore, columns.rebuilds(), "aucune reconstruction : tout est passé par le journal");
		assertTrue(columns.incrementalUpdates() >= 40, "mises à jour par le journal : " + columns.incrementalUpdates());

		// Journal dépassé (plus de 1 024 retouches entre deux lectures) : tout est refait, juste.
		for (int i = 0; i < 1500; i++) {
			storage.setBlockState(random.nextInt(18) - 5, random.nextInt(10) - 2, random.nextInt(18) - 5, palette[random.nextInt(palette.length)]);
		}
		columns.sync(storage);
		assertEquals(rebuildsBefore + 1, columns.rebuilds(), "journal dépassé : reconstruction");
		for (int axis = 0; axis < 3; axis++) {
			assertFalse(columns.tops(axis) != null, "cartes jetées après le débordement");
			columns.ensureAxis(axis);
		}
		assertSameMaps(columns, storage, "après débordement");

		// Bornes changées : reconstruction.
		storage.setBlockState(20, 0, 0, STONE);
		columns.sync(storage);
		assertEquals(rebuildsBefore + 2, columns.rebuilds(), "bornes changées : reconstruction");

		// Autre instance de stockage : reconstruction.
		ShipBlockStorage other = hollowCabin();
		columns.sync(other);
		assertEquals(rebuildsBefore + 3, columns.rebuilds(), "nouvelle instance : reconstruction");
		for (int axis = 0; axis < 3; axis++) {
			columns.ensureAxis(axis);
		}
		assertSameMaps(columns, other, "nouvelle instance");
		// Rien de changé : rien à faire.
		long incremental = columns.incrementalUpdates();
		columns.sync(other);
		assertEquals(incremental, columns.incrementalUpdates());
	}

	/**
	 * Revue C1 : un bloc posé hors des bornes puis retiré entre deux lectures laisse les bornes identiques, mais sa position reste
	 * dans le journal. Elle ne doit ni faire déborder un tableau, ni retomber sur une autre colonne : sur chaque axe, dans les deux
	 * sens, et hors des bornes sur deux axes à la fois. Les cartes restent égales à une construction neuve, sans reconstruction.
	 */
	@Test
	void outOfBoundsEditsReplayedFromTheJournalAreIgnored() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int corner = 0; corner < 8; corner++) {
			storage.setBlockState((corner & 1) == 0 ? -6 : 13, (corner & 2) == 0 ? -3 : 8, (corner & 4) == 0 ? -6 : 13, STONE);
		}
		Random random = new Random(16122026L);
		for (int i = 0; i < 300; i++) {
			storage.setBlockState(random.nextInt(18) - 5, random.nextInt(10) - 2, random.nextInt(18) - 5, STONE);
		}
		ShipRainColumns columns = built(storage);
		long rebuildsBefore = columns.rebuilds();
		int[][] outside = {
			{14, 0, 0}, {-7, 0, 0}, {0, 9, 0}, {0, -4, 0}, {0, 0, 14}, {0, 0, -7},
			{14, 9, 0}, {-7, 0, -7}, {0, -4, 14}, {40, 3, 2}, {2, 3, -40}
		};
		for (int[] p : outside) {
			String what = "(" + p[0] + ", " + p[1] + ", " + p[2] + ")";
			storage.setBlockState(p[0], p[1], p[2], STONE);
			storage.setBlockState(p[0], p[1], p[2], AIR);
			// Une retouche dans les bornes dans le même lot : le journal doit quand même être relu.
			storage.setBlockState(random.nextInt(18) - 5, random.nextInt(10) - 2, random.nextInt(18) - 5, random.nextBoolean() ? STONE : AIR);
			assertDoesNotThrow(() -> columns.sync(storage), what);
			assertSameMaps(columns, storage, "posé et retiré en " + what);
		}
		assertEquals(rebuildsBefore, columns.rebuilds(), "aucune reconstruction : bornes inchangées");
	}

	/**
	 * Revue M10 : des bornes qui rétrécissent (bloc du bord meulé, détruit) gardent le cadre des cartes, mises à jour par le journal
	 * sans reconstruction ; elles peuvent regrandir dans ce cadre de même. Seules des bornes qui en sortent refont tout. Les rayons
	 * restent exacts dans le cadre élargi.
	 */
	@Test
	void shrinkingBoundsKeepTheFrame() {
		Random random = new Random(31122026L);
		ShipBlockStorage storage = randomFill(random);
		ShipRainColumns columns = built(storage);
		BoundingBox frame = columns.frame();
		long rebuildsBefore = columns.rebuilds();
		// Coins retirés, puis tout le bord x = 9 : les bornes rétrécissent.
		storage.setBlockState(-4, -3, -5, AIR);
		storage.setBlockState(9, 6, 7, AIR);
		columns.sync(storage);
		assertSameMaps(columns, storage, "coins retirés");
		for (int y = -3; y < 7; y++) {
			for (int z = -5; z < 8; z++) {
				storage.setBlockState(9, y, z, AIR);
			}
		}
		columns.sync(storage);
		assertTrue(storage.bounds().maxX() < 9, "bornes rétrécies : " + storage.bounds());
		assertSameMaps(columns, storage, "bord retiré");
		assertEquals(frame, columns.frame(), "cadre gardé");
		assertEquals(rebuildsBefore, columns.rebuilds(), "rétrécir ne refait rien");
		assertRaysMatch(columns, storage, frame, random, "bornes rétrécies");
		// Regrandir dans le cadre : toujours par le journal.
		storage.setBlockState(9, 0, 0, STONE);
		columns.sync(storage);
		assertSameMaps(columns, storage, "regrandi dans le cadre");
		assertEquals(rebuildsBefore, columns.rebuilds(), "regrandir dans le cadre ne refait rien");
		// Sortir du cadre : reconstruction, nouveau cadre aux bornes.
		storage.setBlockState(10, 0, 0, STONE);
		columns.sync(storage);
		assertEquals(rebuildsBefore + 1, columns.rebuilds(), "bornes hors du cadre : reconstruction");
		for (int axis = 0; axis < 3; axis++) {
			columns.ensureAxis(axis);
		}
		assertEquals(storage.bounds(), columns.frame(), "nouveau cadre aux bornes");
		assertSameMaps(columns, storage, "après reconstruction");
	}

	/** 2 000 rayons de rotations quelconques dans la boîte {@code box} : même case et même dessus que la référence. */
	private static void assertRaysMatch(ShipRainColumns columns, ShipBlockStorage storage, BoundingBox box, Random random, String what) {
		ShipRainColumns.Hit hit = new ShipRainColumns.Hit();
		Vector3d com = new Vector3d(1.3, 0.7, -0.4);
		for (int ray = 0; ray < 2000; ray++) {
			Quaterniond rotation = ray % 5 == 0 ? new Quaterniond() : uniform(random);
			ShipTransform pose = new ShipTransform(new Vector3d(10.0, 70.0, 10.0), rotation, com);
			AABB world = pose.toWorldAabb(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
			double x = world.minX + random.nextDouble() * (world.maxX - world.minX);
			double z = world.minZ + random.nextDouble() * (world.maxZ - world.minZ);
			Reference expected = reference(storage, pose, x, z, world.maxY + 0.5, world.minY - 0.5);
			boolean touched = columns.castDown(pose, x, z, world.maxY + 0.5, world.minY - 0.5, hit);
			String where = String.format(Locale.ROOT, "%s, rayon %d en (%.4f, %.4f)", what, ray, x, z);
			assertEquals(expected.hit(), touched, where);
			if (touched) {
				assertEquals(new BlockPos(expected.x(), expected.y(), expected.z()), new BlockPos(hit.cellX, hit.cellY, hit.cellZ), where);
				assertEquals(expected.top(), hit.top, 1.0e-9, where);
			}
		}
	}

	// --- Exactitude ----------------------------------------------------------------------------------------------------------

	/** Résultat du parcours de référence. */
	private record Reference(boolean hit, int x, int y, int z, double top) {
	}

	/**
	 * Parcours de référence sans carte : toutes les cases traversées par le segment, dans l'ordre (Amanatides et Woo), entrée de chaque
	 * case recalculée par la formule du plan franchi ; la première qui arrête la pluie.
	 */
	private static Reference reference(ShipBlockStorage storage, ShipTransform pose, double x, double z, double yHigh, double yLow) {
		BoundingBox b = storage.bounds();
		Vector3d origin = pose.worldToLocal(x, yHigh, z, new Vector3d());
		Vector3d dir = pose.rotation().transformInverse(0.0, -1.0, 0.0, new Vector3d());
		double[] o = {origin.x, origin.y, origin.z};
		double[] d = {dir.x, dir.y, dir.z};
		int[] lo = {b.minX(), b.minY(), b.minZ()};
		int[] hi = {b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1};
		double t0 = 0.0;
		double t1 = yHigh - yLow;
		for (int i = 0; i < 3; i++) {
			if (d[i] == 0.0) {
				if (o[i] < lo[i] || o[i] >= hi[i]) {
					return new Reference(false, 0, 0, 0, 0.0);
				}
			} else {
				double ta = (lo[i] - o[i]) / d[i];
				double tb = (hi[i] - o[i]) / d[i];
				t0 = Math.max(t0, Math.min(ta, tb));
				t1 = Math.min(t1, Math.max(ta, tb));
			}
		}
		if (!(t0 < t1)) {
			return new Reference(false, 0, 0, 0, 0.0);
		}
		// Case de départ : au milieu du premier petit pas, pour ne pas dépendre de l'arrondi sur la face d'entrée.
		int[] c = new int[3];
		double[] next = new double[3];
		double tProbe = t0 + Math.min(1.0e-9, (t1 - t0) * 0.5);
		for (int i = 0; i < 3; i++) {
			c[i] = Math.max(lo[i], Math.min(hi[i] - 1, (int) Math.floor(o[i] + d[i] * tProbe)));
			next[i] = d[i] == 0.0 ? Double.POSITIVE_INFINITY : ((d[i] > 0.0 ? c[i] + 1 : c[i]) - o[i]) / d[i];
		}
		double tCur = t0;
		while (tCur < t1) {
			if (ShipRainColumns.blocksRain(storage.getBlockState(c[0], c[1], c[2]))) {
				return new Reference(true, c[0], c[1], c[2], yHigh - tCur);
			}
			int axis = next[0] <= next[1] && next[0] <= next[2] ? 0 : next[1] <= next[2] ? 1 : 2;
			tCur = next[axis];
			c[axis] += d[axis] > 0.0 ? 1 : -1;
			if (c[axis] < lo[axis] || c[axis] >= hi[axis]) {
				break;
			}
			next[axis] = ((d[axis] > 0.0 ? c[axis] + 1 : c[axis]) - o[axis]) / d[axis];
		}
		return new Reference(false, 0, 0, 0, 0.0);
	}

	/** Quaternion uniforme (Shoemake). */
	private static Quaterniond uniform(Random random) {
		double u1 = random.nextDouble();
		double u2 = random.nextDouble() * 2.0 * Math.PI;
		double u3 = random.nextDouble() * 2.0 * Math.PI;
		double a = Math.sqrt(1.0 - u1);
		double b = Math.sqrt(u1);
		return new Quaterniond(a * Math.sin(u2), a * Math.cos(u2), b * Math.sin(u3), b * Math.cos(u3)).normalize();
	}

	private static ShipBlockStorage randomFill(Random random) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = -4; x < 10; x++) {
			for (int y = -3; y < 7; y++) {
				for (int z = -5; z < 8; z++) {
					double roll = random.nextDouble();
					storage.setBlockState(x, y, z, roll < 0.3 ? STONE : roll < 0.35 ? TORCH : AIR);
				}
			}
		}
		// Coins : bornes fixes, pleines.
		storage.setBlockState(-4, -3, -5, STONE);
		storage.setBlockState(9, 6, 7, STONE);
		return storage;
	}

	private static ShipBlockStorage lShape() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 14; x++) {
			for (int z = 0; z < 4; z++) {
				for (int y = 0; y < 3; y++) {
					storage.setBlockState(x, y, z, STONE);
				}
			}
		}
		for (int z = 4; z < 12; z++) {
			for (int x = 0; x < 4; x++) {
				for (int y = 0; y < 9; y++) {
					storage.setBlockState(x, y, z, GLASS);
				}
			}
		}
		return storage;
	}

	@Test
	void castDownMatchesTheReferenceForAnyRotation() {
		Random random = new Random(1216L);
		ShipBlockStorage[] storages = {randomFill(random), hollowCabin(), lShape()};
		String[] names = {"remplissage à 30 %", "coque creuse", "forme en L"};
		ShipRainColumns.Hit hit = new ShipRainColumns.Hit();
		for (int s = 0; s < storages.length; s++) {
			ShipBlockStorage storage = storages[s];
			ShipRainColumns columns = new ShipRainColumns();
			columns.sync(storage);
			BoundingBox b = storage.bounds();
			Vector3d com = new Vector3d((b.minX() + b.maxX() + 1) * 0.5, (b.minY() + b.maxY() + 1) * 0.5, (b.minZ() + b.maxZ() + 1) * 0.5);
			int hits = 0;
			for (int ray = 0; ray < 5000; ray++) {
				// Une rotation sur cinq est droite ou à quart de tour (cas les plus fréquents, rayons alignés sur les cases).
				Quaterniond rotation = ray % 5 == 0 ? new Quaterniond().rotateY(Math.PI * 0.5 * random.nextInt(4)) : uniform(random);
				ShipTransform pose = new ShipTransform(new Vector3d(100.3, 64.7, -50.2), rotation, com);
				AABB box = pose.toWorldAabb(b.minX(), b.minY(), b.minZ(), b.maxX() + 1, b.maxY() + 1, b.maxZ() + 1);
				double x = box.minX + random.nextDouble() * (box.maxX - box.minX);
				double z = box.minZ + random.nextDouble() * (box.maxZ - box.minZ);
				double yHigh = box.maxY + 0.5;
				double yLow = random.nextInt(3) == 0 ? box.minY + random.nextDouble() * (box.maxY - box.minY) : box.minY - 0.5;
				Reference expected = reference(storage, pose, x, z, yHigh, yLow);
				boolean touched = columns.castDown(pose, x, z, yHigh, yLow, hit);
				String where = String.format(Locale.ROOT, "%s, rayon %d en (%.4f, %.4f), %s", names[s], ray, x, z, rotation);
				assertEquals(expected.hit(), touched, where);
				if (touched) {
					hits++;
					assertEquals(new BlockPos(expected.x(), expected.y(), expected.z()), new BlockPos(hit.cellX, hit.cellY, hit.cellZ), where);
					assertEquals(expected.top(), hit.top, 1.0e-9, where);
					assertTrue(hit.runBottom < hit.top, where + " : épaisseur " + hit.top + " → " + hit.runBottom);
					assertTrue(hit.top - hit.runBottom <= ShipRainColumns.MAX_RUN * Math.sqrt(3.0) + 1.0e-9, where);
				}
			}
			assertTrue(hits > 1000, names[s] + " : " + hits + " rayons touchés seulement");
		}
	}

	@Test
	void unmappedAxisStaysExact() {
		// Une ligne de 1 100 × 1 000 cases : la carte de l'axe Y dépasserait MAX_COLUMNS, le rayon reste exact case par case.
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 1100; x++) {
			storage.setBlockState(x, 0, 0, STONE);
		}
		for (int z = 0; z < 1000; z++) {
			storage.setBlockState(0, 3, z, STONE);
		}
		ShipRainColumns columns = new ShipRainColumns();
		columns.sync(storage);
		assertFalse(columns.ensureAxis(1), "axe Y sans carte");
		ShipTransform pose = new ShipTransform(new Vector3d(0.0, 100.0, 0.0), new Quaterniond(), new Vector3d());
		ShipRainColumns.Hit hit = new ShipRainColumns.Hit();
		assertTrue(columns.castDown(pose, 500.5, 0.5, 120.0, 90.0, hit));
		assertEquals(100.0 + 1.0, hit.top, 1.0e-9, "ligne en x : dessus en y local 1");
		assertTrue(columns.castDown(pose, 0.5, 500.5, 120.0, 90.0, hit));
		assertEquals(100.0 + 4.0, hit.top, 1.0e-9, "ligne en z : dessus en y local 4");
		assertFalse(columns.castDown(pose, 500.5, 500.5, 120.0, 90.0, hit), "entre les deux lignes : rien");
	}

	// --- Coût compté -----------------------------------------------------------------------------------------------------------

	/** Coque creuse de 64 × 32 × 64, 441 rayons centrés (21 × 21 colonnes), à la pose donnée : colonnes et cases, total et pire. */
	private static int[] hollowHullCost(Quaterniond rotation) {
		ShipBlockStorage storage = new ShipBlockStorage();
		shell(storage, 0, 0, 0, 63, 31, 63, STONE);
		ShipRainColumns columns = new ShipRainColumns();
		columns.sync(storage);
		ShipTransform pose = new ShipTransform(new Vector3d(0.5, 200.0, 0.5), rotation, new Vector3d(32.0, 16.0, 32.0));
		AABB box = pose.toWorldAabb(0, 0, 0, 64, 32, 64);
		ShipRainColumns.Hit hit = new ShipRainColumns.Hit();
		int[] cost = new int[4];
		for (int i = -10; i <= 10; i++) {
			for (int j = -10; j <= 10; j++) {
				assertTrue(columns.castDown(pose, i + 0.5, j + 0.5, box.maxY + 1.0, box.minY - 1.0, hit), "rayon " + i + ", " + j);
				cost[0] += hit.columnVisits;
				cost[1] += hit.voxelTests;
				cost[2] = Math.max(cost[2], hit.columnVisits);
				cost[3] = Math.max(cost[3], hit.voxelTests);
			}
		}
		return cost;
	}

	private static void report(String what, int[] cost) {
		System.out.printf(Locale.ROOT, "[ShipRainColumnsTest] coque 64 × 32 × 64, %s : %.2f colonnes et %.2f cases par rayon en moyenne, "
			+ "%d colonnes et %d cases au pire%n", what, cost[0] / 441.0, cost[1] / 441.0, cost[2], cost[3]);
	}

	@Test
	void uprightHullCostsOneColumnPerRay() {
		int[] cost = hollowHullCost(new Quaterniond().rotateY(0.7));
		report("droit", cost);
		assertTrue(cost[2] <= 1, "vaisseau droit : " + cost[2] + " colonnes au pire");
		assertTrue(cost[1] <= 2 * 441, "vaisseau droit : " + cost[1] / 441.0 + " cases par rayon en moyenne");
	}

	@Test
	void tiltedHullCostStaysBounded() {
		double tilt = Math.toRadians(30.0);
		int[] cost = hollowHullCost(new Quaterniond().rotateZ(tilt).rotateY(0.4));
		int worstAllowed = 2 * (int) Math.ceil(32 * Math.tan(tilt)) + 4;
		report("incliné de 30°", cost);
		assertTrue(cost[0] <= 12 * 441, "incliné : " + cost[0] / 441.0 + " colonnes par rayon en moyenne");
		assertTrue(cost[1] <= 6 * 441, "incliné : " + cost[1] / 441.0 + " cases par rayon en moyenne");
		assertTrue(cost[2] <= worstAllowed, "incliné : " + cost[2] + " colonnes au pire (borne " + worstAllowed + ")");
	}
}
