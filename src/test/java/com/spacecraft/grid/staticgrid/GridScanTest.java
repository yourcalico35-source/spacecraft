package com.spacecraft.grid.staticgrid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Parcours d'une grille : plafond, chunks inaccessibles, arrêt aux positions d'une autre grille. */
class GridScanTest {
	private static final int Y = 64;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void truncatedGridsNeverOverlap() {
		World world = new World();
		world.line(0, 7);

		GridScan.Result<String> first = GridScan.scan(at(0), 5, world);
		assertNotNull(first);
		assertTrue(first.truncated());
		assertEquals(5, first.members().size());
		world.claim(first, "A");

		// Seconde semence de l'autre côté : elle s'arrête au bord de A au lieu de recompter ses blocs (et ses BE).
		GridScan.Result<String> second = GridScan.scan(at(7), 5, world);
		assertNotNull(second);
		assertEquals(3, second.members().size());
		assertFalse(second.truncated());
		assertEquals(Set.of("A"), second.touched());
		for (int i = 0; i < second.members().size(); i++) {
			assertFalse(first.members().contains(second.members().getLong(i)), "position comptée dans deux grilles");
		}
	}

	@Test
	void inaccessibleChunkBecomesFrontier() {
		World world = new World();
		world.line(10, 20);
		world.inaccessibleChunks.add(ChunkPos.pack(1, 0));

		GridScan.Result<String> result = GridScan.scan(at(10), 100, world);

		assertNotNull(result);
		assertEquals(6, result.members().size(), "blocs 10 à 15 seulement (le chunk 1 n'est jamais lu)");
		assertEquals(Set.of(ChunkPos.pack(1, 0)), Set.copyOf(result.frontier()));
		assertEquals(Set.of(ChunkPos.pack(0, 0)), Set.copyOf(result.chunks()));
		assertFalse(result.truncated());
	}

	@Test
	void seedInInaccessibleChunkCreatesNoGrid() {
		World world = new World();
		world.line(0, 3);
		world.inaccessibleChunks.add(ChunkPos.pack(0, 0));

		assertNull(GridScan.scan(at(1), 100, world));
	}

	@Test
	void seedComesFirstAndNonMemberSeedStaysAlone() {
		World world = new World();
		world.line(1, 3);

		GridScan.Result<String> member = GridScan.scan(at(2), 100, world);
		assertNotNull(member);
		assertEquals(at(2), member.members().getLong(0));
		assertEquals(3, member.members().size());

		// Bloc fonctionnel retiré du tag par un pack de données : grille réduite à lui-même.
		GridScan.Result<String> alone = GridScan.scan(at(0), 100, world);
		assertNotNull(alone);
		assertEquals(1, alone.members().size());
		assertTrue(alone.touched().isEmpty());
	}

	private static long at(int x) {
		return BlockPos.asLong(x, Y, 0);
	}

	/** Monde factice : une ligne de blocs membres le long de X. */
	private static final class World implements GridScan.Probe<String> {
		final LongSet members = new LongOpenHashSet();
		final LongSet inaccessibleChunks = new LongOpenHashSet();
		final Long2ObjectMap<String> owners = new Long2ObjectOpenHashMap<>();

		void line(int fromX, int toX) {
			for (int x = fromX; x <= toX; x++) {
				members.add(at(x));
			}
		}

		void claim(GridScan.Result<String> result, String grid) {
			for (int i = 0; i < result.members().size(); i++) {
				owners.put(result.members().getLong(i), grid);
			}
		}

		@Override
		public int probe(long pos) {
			if (inaccessibleChunks.contains(GridScan.chunkOf(pos))) {
				return GridScan.INACCESSIBLE;
			}
			return members.contains(pos) ? GridScan.MEMBER : GridScan.NOT_MEMBER;
		}

		@Override
		public @Nullable String owner(long pos) {
			return owners.get(pos);
		}
	}
}
