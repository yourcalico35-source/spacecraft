package com.spacecraft.ship.collision;

import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Cache de zone des collisions ({@link WorldRegionCache}) sur un vrai niveau : les sections décodées d'un coup donnent les mêmes boîtes, les
 * mêmes réponses d'occupation, les mêmes arêtes et les mêmes contacts que la lecture case par case de {@link LevelCollisionWorld}. Dans le
 * paquet du cache pour voir ses méthodes ; JUnit {@code WorldRegionCacheTest} et {@code WorldContactParityTest} : même contrôle contre la
 * version d'origine, et trajectoires.
 *
 * <p>Tout se passe en un tick, dans 3 × 3 × 3 sections vides en altitude, remplies par écriture directe dans les sections (comme un mod
 * qui ne passe pas par {@code setBlock}) puis vidées.
 */
public class WorldRegionGameTests {
	private static final int SIDE = 3;
	private static final double DT = 0.05;

	/** Sections remplies d'états au hasard (cubes, formes partielles ou dynamiques, palettes locales et globale), zones et poses au hasard. */
	@GameTest
	public void sectionsReadAtOnceMatchCellByCell(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		LevelChunk[] chunks = new LevelChunk[SIDE * SIDE];
		for (int i = 0; i < chunks.length; i++) {
			chunks[i] = level.getChunk(chunkX + i % SIDE, chunkZ + i / SIDE);
		}
		int bottom = emptySections(helper, chunks);
		int minX = chunkX << 4;
		int minY = level.getSectionYFromSectionIndex(bottom) << 4;
		int minZ = chunkZ << 4;
		int side = SIDE << 4;
		Random random = new Random(42);
		try {
			boolean global = false;
			for (int i = 0; i < SIDE * SIDE * SIDE; i++) {
				LevelChunkSection section = chunks[i % 9].getSection(bottom + i / 9);
				fill(section, i, random);
				global |= section.getStates().bitsPerEntry() > 8;
			}
			helper.assertTrue(global, "au moins une section à palette globale");
			helper.assertTrue(SectionStates.data(chunks[0].getSection(bottom).getStates()) != null, "stockage des sections lisible d'un coup");
			for (int zone = 0; zone < 10; zone++) {
				int x = minX - 4 + random.nextInt(side - 8);
				int y = minY - 4 + random.nextInt(side - 8);
				int z = minZ - 4 + random.nextInt(side - 8);
				compare(helper, level, random, x, y, z, x + 6 + random.nextInt(30), y + 6 + random.nextInt(24), z + 6 + random.nextInt(30));
			}
			int contacts = 0;
			for (int pose = 0; pose < 30; pose++) {
				// À plus de 12 blocs du bord : la zone balayée reste dans les chunks chargés plus haut.
				contacts += compareContacts(helper, level, random, new Vector3d(minX, minY, minZ).add(12 + random.nextInt(side - 24) + random.nextDouble(),
					random.nextDouble() * side, 12 + random.nextInt(side - 24) + random.nextDouble()));
			}
			helper.assertTrue(contacts > 1_000, "contacts comparés : " + contacts);
		} finally {
			BlockState air = Blocks.AIR.defaultBlockState();
			for (LevelChunk chunk : chunks) {
				for (int i = 0; i < SIDE * 4096; i++) {
					chunk.getSection(bottom + (i >> 12)).setBlockState(i & 15, i >> 8 & 15, i >> 4 & 15, air, false);
				}
			}
		}
		helper.succeed();
	}

	/** Bas et haut du monde, et bord de la zone chargée : cases vides hors du monde, inconnues dans un chunk absent. */
	@GameTest
	public void worldLimitsAndMissingChunksMatchCellByCell(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		Random random = new Random(7);
		int x = origin.getX() - 9;
		int z = origin.getZ() - 9;
		compare(helper, level, random, x, level.getMinY() - 5, z, x + 24, level.getMinY() + 14, z + 24);
		compare(helper, level, random, x, level.getMaxY() - 10, z, x + 24, level.getMaxY() + 7, z + 24);
		// Vers l'est jusqu'au premier chunk absent.
		int chunkX = origin.getX() >> 4;
		int chunkZ = origin.getZ() >> 4;
		int missing = chunkX;
		while (level.getChunkSource().getChunkNow(missing, chunkZ) != null) {
			missing++;
		}
		int edge = missing << 4;
		compare(helper, level, random, edge - 12, level.getMinY() - 3, chunkZ << 4, edge + 11, level.getMinY() + 12, (chunkZ << 4) + 15);
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		WorldRegionCache cache = new WorldRegionCache();
		helper.assertTrue(cache.fill(world, edge - 12, level.getMinY(), chunkZ << 4, edge + 11, level.getMinY() + 3, (chunkZ << 4) + 15), "zone au bord");
		helper.assertTrue(cache.boxesAt(edge, level.getMinY(), chunkZ << 4) == BlockBoxes.UNKNOWN, "chunk absent : inconnu, jamais chargé");
		helper.assertTrue(level.getChunkSource().getChunkNow(missing, chunkZ) == null, "la lecture ne charge aucun chunk");
		cache.clear();
		helper.succeed();
	}

	/** Premier étage de trois sections vides dans tous les chunks, en partant d'en haut. */
	private static int emptySections(GameTestHelper helper, LevelChunk[] chunks) {
		for (int bottom = chunks[0].getSectionsCount() - SIDE - 1; bottom > 0; bottom--) {
			boolean empty = true;
			for (LevelChunk chunk : chunks) {
				for (int i = 0; i < SIDE; i++) {
					empty &= chunk.getSection(bottom + i).hasOnlyAir();
				}
			}
			if (empty) {
				return bottom;
			}
		}
		throw helper.assertionException("aucune place vide au-dessus du test");
	}

	private static void fill(LevelChunkSection section, int recipe, Random random) {
		BlockState air = Blocks.AIR.defaultBlockState();
		BlockState stone = Blocks.STONE.defaultBlockState();
		BlockState slab = Blocks.STONE_SLAB.defaultBlockState();
		List<BlockState> states = switch (recipe % 9) {
			case 0 -> List.of(stone);
			case 1 -> List.of(air, Blocks.WATER.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState());
			case 2 -> List.of(air, air, air, stone, slab, Blocks.OAK_FENCE.defaultBlockState(), Blocks.HOPPER.defaultBlockState());
			case 3 -> List.of(air, stone, Blocks.BAMBOO.defaultBlockState(), Blocks.POINTED_DRIPSTONE.defaultBlockState(),
				Blocks.SHULKER_BOX.defaultBlockState(), Blocks.SCAFFOLDING.defaultBlockState());
			case 4 -> variety(24, random);
			case 5 -> variety(200, random);
			case 6 -> variety(500, random);
			case 7 -> List.of(stone, stone, stone, stone, stone, stone, stone, stone, stone, air);
			default -> List.of(air);
		};
		int height = recipe % 9 == 0 ? 9 : 16;
		for (int i = 0; i < height * 256; i++) {
			section.setBlockState(i & 15, i >> 8, i >> 4 & 15, i < states.size() ? states.get(i) : states.get(random.nextInt(states.size())), false);
		}
	}

	private static List<BlockState> variety(int count, Random random) {
		List<BlockState> pool = new ArrayList<>();
		for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
			if (state.getBlock() instanceof StairBlock || state.getBlock() instanceof SlabBlock) {
				pool.add(state);
			}
		}
		Collections.shuffle(pool, random);
		List<BlockState> states = new ArrayList<>(pool.subList(0, count - 2));
		states.add(Blocks.AIR.defaultBlockState());
		states.add(Blocks.STONE.defaultBlockState());
		return states;
	}

	/** Compare le cache de la zone à la lecture case par case : boîtes, occupation, voisinages, arêtes. */
	private static void compare(GameTestHelper helper, ServerLevel level, Random random, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		String zone = "zone " + minX + ", " + minY + ", " + minZ + " à " + maxX + ", " + maxY + ", " + maxZ;
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		CollisionBody cached = plate(random.nextInt(8) + 2, new Vector3d((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5), rotation(random));
		CollisionBody direct = plate(1, new Vector3d(), new Quaterniond());
		direct.setStorage(cached.part(0).hull.storage());
		direct.setBody(cached.state, cached.inverseMass, cached.inverseInertiaLocal, cached.centerOfMass);
		direct.refreshPose();
		WorldRegionCache cache = cached.regionCache;
		helper.assertTrue(cache.fill(new LevelCollisionWorld(level), minX, minY, minZ, maxX, maxY, maxZ), zone + " : dans le cache");
		for (int x = minX; x <= maxX; x++) {
			for (int y = minY; y <= maxY; y++) {
				for (int z = minZ; z <= maxZ; z++) {
					if (!same(world.boxesAt(x, y, z), cache.boxesAt(x, y, z))) {
						throw helper.assertionException(zone + " : boîtes différentes en " + x + ", " + y + ", " + z);
					}
				}
			}
		}
		for (int question = 0; question < 300; question++) {
			int x0 = minX - 1 + random.nextInt(maxX - minX + 2);
			int y0 = minY - 1 + random.nextInt(maxY - minY + 2);
			int z0 = minZ - 1 + random.nextInt(maxZ - minZ + 2);
			int x1 = x0 + random.nextInt(12);
			int y1 = y0 + random.nextInt(12);
			int z1 = z0 + random.nextInt(12);
			boolean outside = x0 < minX || y0 < minY || z0 < minZ || x1 > maxX || y1 > maxY || z1 > maxZ;
			if (cache.anyBlocks(x0, y0, z0, x1, y1, z1) != (outside || anyBlocks(world, x0, y0, z0, x1, y1, z1))) {
				throw helper.assertionException(zone + " : occupation de " + x0 + ", " + y0 + ", " + z0 + " à " + x1 + ", " + y1 + ", " + z1);
			}
			boolean border = x0 <= minX || y0 <= minY || z0 <= minZ || x0 >= maxX || y0 >= maxY || z0 >= maxZ;
			if (cache.anyBlocksAround(x0, y0, z0) != (border || anyBlocks(world, x0 - 1, y0 - 1, z0 - 1, x0 + 1, y0 + 1, z0 + 1))) {
				throw helper.assertionException(zone + " : voisinage de " + x0 + ", " + y0 + ", " + z0);
			}
		}
		double[] bounds = new double[6];
		cached.localBounds(bounds);
		WorldContactGenerator.collectFeatures(cached, world, bounds, 1.0, minX, minY, minZ, maxX, maxY, maxZ);
		WorldContactGenerator.collectFeatures(direct, world, bounds, 1.0, minX, minY, minZ, maxX, maxY, maxZ);
		helper.assertTrue(cached.featureKeys.equals(direct.featureKeys) && cached.worldFeatures.equals(direct.worldFeatures), zone + " : arêtes différentes, "
			+ cached.featureKeys.size() + " au lieu de " + direct.featureKeys.size());
		cache.clear();
	}

	/** Contacts d'un sous-pas d'une plaque lancée au hasard : par le cache, et par la lecture directe du monde. */
	private static int compareContacts(GameTestHelper helper, ServerLevel level, Random random, Vector3d position) {
		int size = 2 + random.nextInt(9);
		Quaterniond rotation = rotation(random);
		Vector3d velocity = new Vector3d(random.nextDouble() - 0.5, random.nextDouble() - 0.5, random.nextDouble() - 0.5).mul(60.0);
		CollisionBody[] bodies = new CollisionBody[2];
		for (int i = 0; i < 2; i++) {
			CollisionBody body = bodies[i] = plate(size, position, rotation);
			body.state.velocity.set(velocity);
			helper.assertTrue(ContactSolver.beginTick(body, new LevelCollisionWorld(level), DT), "corps simulable");
			if (i == 1) {
				body.regionCache.clear();
			}
			ContactSolver.generateContacts(body, DT / 4.0);
		}
		helper.assertTrue(bodies[0].contactCount == bodies[1].contactCount, "contacts : " + bodies[0].contactCount + " au lieu de " + bodies[1].contactCount);
		for (int i = 0; i < bodies[0].contactCount; i++) {
			Contact a = bodies[0].contact(i);
			Contact b = bodies[1].contact(i);
			helper.assertTrue(a.key == b.key && a.face == b.face && a.separation == b.separation && a.px == b.px && a.py == b.py && a.pz == b.pz,
				"contact " + i + " différent");
		}
		bodies[0].regionCache.clear();
		return bodies[0].contactCount;
	}

	private static Quaterniond rotation(Random random) {
		return new Quaterniond().rotationXYZ(random.nextDouble() * 6.0, random.nextDouble() * 6.0, random.nextDouble() * 6.0);
	}

	/** Plaque de pierre de {@code size} × 2 × {@code size}, centrée en {@code position}. */
	private static CollisionBody plate(int size, Vector3d position, Quaterniond rotation) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, size - 1, 1, size - 1)) {
			storage.setBlockState(pos.getX(), pos.getY(), pos.getZ(), Blocks.STONE.defaultBlockState());
		}
		RigidBodyState state = new RigidBodyState();
		state.position.set(position);
		state.rotation.set(rotation);
		CollisionBody body = new CollisionBody();
		body.setStorage(storage);
		body.setBody(state, 1.0e-3, new Matrix3d().scaling(1.0e-3), new Vector3d(size * 0.5, 1.0, size * 0.5));
		body.refreshPose();
		return body;
	}

	private static boolean anyBlocks(CollisionWorld world, int x0, int y0, int z0, int x1, int y1, int z1) {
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

	/** Mêmes boîtes ; plein, vide et inconnu se comparent par identité. */
	private static boolean same(BlockBoxes expected, BlockBoxes actual) {
		if (expected == actual) {
			return true;
		}
		if (expected.isEmpty() || expected.isFull() || actual.isFull() || expected.count() != actual.count()) {
			return false;
		}
		for (int box = 0; box < expected.count(); box++) {
			for (int k = 0; k < 6; k++) {
				if (expected.get(box, k) != actual.get(box, k)) {
					return false;
				}
			}
		}
		return true;
	}
}
