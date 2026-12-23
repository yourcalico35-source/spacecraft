package com.spacecraft.ship.limit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tenue du registre des bases d'après les grilles observées ({@link BaseReconciler}), avec un monde factice : une table position →
 * grille, des chunks cachés, des blocs fonctionnels et un tick. Un cas de vie d'une base par test : création, reconstruction,
 * fusion, scission, casse, chargement en cours, déchargement complet ou partiel, morceaux tronqués, propriétaire majoritaire.
 */
class BaseReconcilerTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	/** Chunks (0, 0), (1, 0) et (5, 5). */
	private static final long CHUNK_A = ChunkPos.pack(0, 0);
	private static final long CHUNK_B = ChunkPos.pack(1, 0);
	private static final long CHUNK_C = ChunkPos.pack(5, 5);
	private static final BlockPos A1 = new BlockPos(2, 64, 2);
	private static final BlockPos A2 = new BlockPos(5, 64, 2);
	private static final BlockPos B1 = new BlockPos(20, 64, 2);
	private static final BlockPos C1 = new BlockPos(82, 64, 82);

	private BaseRegistry registry;
	private World world;
	private Long2LongOpenHashMap orphanSince;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@BeforeEach
	void setUp() {
		registry = new BaseRegistry();
		world = new World();
		orphanSince = new Long2LongOpenHashMap();
	}

	// --- Monde factice --------------------------------------------------------------------------------------------

	/** Grille factice : ses blocs fonctionnels (et leur poseur), sa frontière, ses morceaux tronqués liés. */
	private static final class Grid {
		final String name;
		final Map<BlockPos, @Nullable UUID> blocks = new HashMap<>();
		final LongOpenHashSet frontier = new LongOpenHashSet();
		final List<Object> linked = new ArrayList<>();
		boolean complete = true;
		/** Elle a aussi de l'armure : plus d'un bloc en tout. */
		boolean armored;

		Grid(String name) {
			this.name = name;
		}

		Grid with(BlockPos pos, @Nullable UUID placer) {
			blocks.put(pos, placer);
			return this;
		}

		Grid armored() {
			armored = true;
			return this;
		}

		Grid partial(long... frontierChunks) {
			complete = false;
			frontier.addAll(LongArrayList.wrap(frontierChunks));
			return this;
		}

		Grid linkedTo(Grid piece) {
			complete = false;
			linked.add(piece);
			return this;
		}

		@Override
		public String toString() {
			return name;
		}
	}

	private static final class World implements BaseReconciler.View {
		final Map<Long, Grid> index = new HashMap<>();
		final LongOpenHashSet hidden = new LongOpenHashSet();
		final LongOpenHashSet functionalBlocks = new LongOpenHashSet();
		/** Block entities suivies sans grille (reconstruction remise faute de budget). */
		final LongOpenHashSet awaiting = new LongOpenHashSet();
		final Map<Object, Long> bases = new IdentityHashMap<>();
		long tick;

		/** La grille est construite : elle indexe ses blocs, qui sont des blocs fonctionnels. */
		void build(Grid grid) {
			for (BlockPos pos : grid.blocks.keySet()) {
				index.put(pos.asLong(), grid);
				functionalBlocks.add(pos.asLong());
			}
		}

		/** La grille est dissoute (ses blocs restent). */
		void dissolve(Grid grid) {
			index.values().removeIf(indexed -> indexed == grid);
		}

		/** Le bloc est cassé. */
		void breakBlock(BlockPos pos) {
			index.remove(pos.asLong());
			functionalBlocks.remove(pos.asLong());
		}

		@Override
		public @Nullable Object gridAt(BlockPos pos) {
			return index.get(pos.asLong());
		}

		@Override
		public boolean complete(Object grid) {
			return ((Grid) grid).complete;
		}

		@Override
		public long baseOf(Object grid) {
			return bases.getOrDefault(grid, 0L);
		}

		@Override
		public boolean accessible(long chunk) {
			return !hidden.contains(chunk);
		}

		@Override
		public boolean mayHoldFunctional(BlockPos pos) {
			return functionalBlocks.contains(pos.asLong());
		}

		@Override
		public boolean awaitsGrid(BlockPos pos) {
			return awaiting.contains(pos.asLong());
		}

		@Override
		public long tick() {
			return tick;
		}
	}

	private static BaseReconciler.Observation observe(Grid grid) {
		LongOpenHashSet chunks = new LongOpenHashSet();
		LongArrayList functional = new LongArrayList();
		Map<UUID, Integer> placers = new HashMap<>();
		for (Map.Entry<BlockPos, @Nullable UUID> block : grid.blocks.entrySet()) {
			chunks.add(ChunkPos.pack(block.getKey().getX() >> 4, block.getKey().getZ() >> 4));
			functional.add(block.getKey().asLong());
			if (block.getValue() != null) {
				placers.merge(block.getValue(), 1, Integer::sum);
			}
		}
		return new BaseReconciler.Observation(grid, grid.complete, chunks, grid.frontier, functional, placers, grid.linked,
			!grid.armored && grid.blocks.size() == 1);
	}

	/** Un passage : les grilles construites ou revues, les chunks touchés (grilles dissoutes, chunks redevenus accessibles). */
	private void pass(List<Grid> observed, long... touched) {
		List<BaseReconciler.Observation> observations = new ArrayList<>();
		for (Grid grid : observed) {
			observations.add(observe(grid));
		}
		BaseReconciler.reconcile(registry, Level.OVERWORLD, world, observations, new LongOpenHashSet(touched), orphanSince, world.bases::put);
	}

	private Grid built(Grid grid) {
		world.build(grid);
		pass(List.of(grid));
		return grid;
	}

	private long baseOf(Grid grid) {
		Long id = world.bases.get(grid);
		assertNotNull(id, "grille rattachée : " + grid);
		return id;
	}

	private static Set<Long> ids(LongSet set) {
		return Set.copyOf(set);
	}

	// --- Cas -----------------------------------------------------------------------------------------------------

	@Test
	void completeGridCreatesABase() {
		Grid grid = built(new Grid("g").with(A1, A).with(A2, A));
		BaseRegistry.Base base = registry.get(baseOf(grid));
		assertEquals(1, registry.size());
		assertEquals(Optional.of(A), base.owner());
		assertEquals(2, base.functional());
		assertEquals(A1, base.anchor(), "ancre : la plus petite position");
		assertEquals(Set.of(CHUNK_A), ids(base.chunks()));
	}

	/**
	 * Base d'un seul bloc : notée comme telle, plus dès qu'elle a de l'armure, de nouveau quand elle la perd ; vue en partie,
	 * elle le reste.
	 */
	@Test
	void singleBlockFollowsTheObservations() {
		Grid grid = built(new Grid("g").with(A1, A));
		long id = baseOf(grid);
		assertTrue(registry.get(id).single());
		grid.armored = true;
		pass(List.of(grid));
		assertFalse(registry.get(id).single(), "armure ajoutée");
		grid.partial(CHUNK_B);
		grid.armored = false;
		pass(List.of(grid));
		assertFalse(registry.get(id).single(), "vue en partie : l'armure est peut-être plus loin");
		grid.complete = true;
		pass(List.of(grid));
		assertTrue(registry.get(id).single(), "armure retirée");
		grid.partial(CHUNK_B);
		pass(List.of(grid));
		assertTrue(registry.get(id).single(), "vue en partie : toujours un seul bloc");
	}

	/** Une base neuve vue en partie compte jusqu'à ce qu'on la voie entière ; deux bases d'un seul bloc réunies ne sont plus seules. */
	@Test
	void newPartialAndMergedBasesAreNotSingle() {
		Grid partial = built(new Grid("p").with(C1, A).partial(CHUNK_B));
		assertFalse(registry.get(baseOf(partial)).single());
		Grid left = built(new Grid("left").with(A1, A));
		Grid right = built(new Grid("right").with(A2, A));
		assertTrue(registry.get(baseOf(left)).single() && registry.get(baseOf(right)).single());
		world.dissolve(left);
		world.dissolve(right);
		Grid merged = new Grid("merged").with(A1, A).with(A2, A);
		world.build(merged);
		pass(List.of(merged), CHUNK_A);
		assertFalse(registry.get(baseOf(merged)).single());
	}

	@Test
	void rebuildKeepsTheId() {
		Grid first = built(new Grid("g1").with(A1, A).with(A2, A));
		world.dissolve(first);
		Grid second = new Grid("g2").with(A1, A).with(A2, A);
		world.build(second);
		pass(List.of(second), CHUNK_A);
		assertEquals(baseOf(first), baseOf(second));
		assertEquals(1, registry.size());
	}

	@Test
	void mergeRemovesABaseAndTieKeepsThePreviousOwner() {
		Grid left = built(new Grid("left").with(A1, B));
		Grid right = built(new Grid("right").with(A2, A));
		long kept = Math.min(baseOf(left), baseOf(right));
		world.dissolve(left);
		world.dissolve(right);
		Grid merged = new Grid("merged").with(A1, B).with(A2, A);
		world.build(merged);
		pass(List.of(merged), CHUNK_A);
		assertEquals(1, registry.size(), "fusion : une base de moins");
		assertEquals(kept, baseOf(merged), "la plus ancienne garde son identifiant");
		assertEquals(Optional.of(B), registry.get(kept).owner(), "égalité : le propriétaire de la base gardée");
	}

	@Test
	void splitAddsABase() {
		Grid whole = built(new Grid("whole").with(A1, A).with(B1, A));
		long id = baseOf(whole);
		world.dissolve(whole);
		Grid withAnchor = new Grid("anchor side").with(A1, A);
		Grid other = new Grid("other side").with(B1, A);
		world.build(withAnchor);
		world.build(other);
		pass(List.of(withAnchor, other), CHUNK_A, CHUNK_B);
		assertEquals(2, registry.size());
		assertEquals(id, baseOf(withAnchor), "le morceau qui a l'ancre garde la base");
		assertNotEquals(id, baseOf(other));
		assertEquals(2, registry.countOf(A));
	}

	@Test
	void brokenAnchorIsAbsorbedByTheRest() {
		Grid whole = built(new Grid("whole").with(A1, A).with(A2, A));
		long id = baseOf(whole);
		world.dissolve(whole);
		world.breakBlock(A1);
		Grid rest = new Grid("rest").with(A2, A);
		world.build(rest);
		pass(List.of(rest), CHUNK_A);
		assertEquals(1, registry.size());
		assertEquals(id, baseOf(rest));
		assertEquals(A2, registry.get(id).anchor(), "nouvelle ancre");
	}

	@Test
	void brokenBaseIsRemovedAtOnce() {
		Grid grid = built(new Grid("g").with(A1, A));
		world.dissolve(grid);
		world.breakBlock(A1);
		pass(List.of(), CHUNK_A);
		assertEquals(0, registry.size());
		assertTrue(orphanSince.isEmpty());
	}

	@Test
	void untrackedFunctionalBlockGetsAGracePeriod() {
		Grid grid = built(new Grid("g").with(A1, A));
		long id = baseOf(grid);
		world.dissolve(grid);
		pass(List.of(), CHUNK_A);
		assertNotNull(registry.get(id), "bloc encore là : gardée");
		assertEquals(BaseReconciler.GRACE_TICKS, BaseReconciler.nextCheckTick(orphanSince), "échéance notée");
		world.tick = BaseReconciler.GRACE_TICKS - 1;
		pass(List.of());
		assertNotNull(registry.get(id), "avant l'échéance : gardée");
		world.tick = BaseReconciler.GRACE_TICKS;
		pass(List.of());
		assertNull(registry.get(id), "toujours sans grille à l'échéance : retirée");
		assertEquals(Long.MAX_VALUE, BaseReconciler.nextCheckTick(orphanSince));
	}

	/**
	 * Revue 3, m11 : sous la file du budget des reconstructions (multijoueur), la block entity de l'ancre attend sa grille plus
	 * longtemps que la grâce. La base reste, avec son identifiant et son propriétaire (règle d'égalité), puis la grâce repart.
	 */
	@Test
	void deferredRebuildNeverRemovesTheBase() {
		// Base à B seul, puis une égalité avec A, plus petit UUID : seule une base gardée reste à B.
		Grid grid = built(new Grid("g").with(A1, B));
		long id = baseOf(grid);
		world.dissolve(grid);
		world.awaiting.add(A1.asLong());
		pass(List.of(), CHUNK_A);
		for (long tick = 1; tick <= 5; tick++) {
			world.tick = tick * 2 * BaseReconciler.GRACE_TICKS;
			pass(List.of());
			assertNotNull(registry.get(id), "reconstruction remise : gardée au tick " + world.tick);
		}
		assertEquals(world.tick + BaseReconciler.GRACE_TICKS, BaseReconciler.nextCheckTick(orphanSince), "grâce repartie");
		Grid again = new Grid("again").with(A1, B).with(A2, A);
		world.awaiting.clear();
		world.build(again);
		pass(List.of(again));
		assertEquals(id, baseOf(again), "même base");
		assertEquals(Optional.of(B), registry.get(id).owner(), "égalité : le propriétaire précédent la garde");

		// La file vidée sans grille (chargement) : la grâce normale s'applique de nouveau.
		world.dissolve(again);
		pass(List.of(), CHUNK_A);
		world.tick += BaseReconciler.GRACE_TICKS;
		pass(List.of());
		assertNull(registry.get(id), "sans attente : retirée à l'échéance");
	}

	@Test
	void gridBuiltBeforeTheDeadlineKeepsTheBase() {
		Grid grid = built(new Grid("g").with(A1, A));
		long id = baseOf(grid);
		world.dissolve(grid);
		pass(List.of(), CHUNK_A);
		world.tick = BaseReconciler.GRACE_TICKS / 2;
		Grid again = new Grid("again").with(A1, A);
		world.build(again);
		pass(List.of(again));
		assertEquals(id, baseOf(again));
		assertTrue(orphanSince.isEmpty(), "plus d'échéance");
		world.tick = 10 * BaseReconciler.GRACE_TICKS;
		pass(List.of());
		assertNotNull(registry.get(id));
	}

	@Test
	void fullyUnloadedBaseIsKept() {
		Grid grid = built(new Grid("g").with(A1, A));
		long id = baseOf(grid);
		world.dissolve(grid);
		world.hidden.add(CHUNK_A);
		pass(List.of(), CHUNK_A);
		assertNotNull(registry.get(id));
		assertTrue(orphanSince.isEmpty(), "rien à attendre : revue au chargement");
		assertEquals(1, registry.countOf(A));
	}

	@Test
	void partialUnloadWithTheAnchorLoadedIsAStrongLink() {
		Grid whole = built(new Grid("whole").with(A1, A).with(B1, A));
		long id = baseOf(whole);
		world.dissolve(whole);
		world.hidden.add(CHUNK_B);
		Grid loaded = new Grid("loaded").with(A1, A).partial(CHUNK_B);
		world.build(loaded);
		pass(List.of(loaded), CHUNK_A, CHUNK_B);
		assertEquals(1, registry.size());
		assertEquals(id, baseOf(loaded));
		assertEquals(Set.of(CHUNK_A, CHUNK_B), ids(registry.get(id).chunks()), "l'emprise garde la partie déchargée");
		assertEquals(Optional.of(A), registry.get(id).owner());
		assertEquals(2, registry.get(id).functional(), "vue partielle plus petite : rien ne change");
	}

	@Test
	void partialUnloadWithTheAnchorUnloadedIsAWeakLink() {
		Grid whole = built(new Grid("whole").with(A1, A).with(B1, A));
		long id = baseOf(whole);
		assertEquals(A1, registry.get(id).anchor());
		world.dissolve(whole);
		world.hidden.add(CHUNK_A);
		Grid loaded = new Grid("loaded").with(B1, A).partial(CHUNK_A);
		world.build(loaded);
		pass(List.of(loaded), CHUNK_A, CHUNK_B);
		assertEquals(1, registry.size());
		assertEquals(id, baseOf(loaded));
		assertEquals(A1, registry.get(id).anchor(), "ancre dans un chunk inaccessible : gardée");
	}

	@Test
	void loadedPartSeenOnlyThroughItsFrontierIsAWeakLink() {
		Grid grid = built(new Grid("g").with(A1, A));
		long id = baseOf(grid);
		world.dissolve(grid);
		world.hidden.add(CHUNK_A);
		Grid aside = new Grid("aside").with(B1, A).partial(CHUNK_A);
		world.build(aside);
		pass(List.of(aside), CHUNK_A);
		assertEquals(1, registry.size());
		assertEquals(id, baseOf(aside));
		assertEquals(Set.of(CHUNK_A, CHUNK_B), ids(registry.get(id).chunks()));
	}

	@Test
	void fullReloadKeepsTheIdWithTheExactFootprint() {
		Grid whole = built(new Grid("whole").with(A1, A).with(B1, A));
		long id = baseOf(whole);
		world.dissolve(whole);
		world.hidden.add(CHUNK_B);
		Grid loaded = new Grid("loaded").with(A1, A).partial(CHUNK_B);
		world.build(loaded);
		pass(List.of(loaded), CHUNK_A);
		world.dissolve(loaded);
		world.hidden.remove(CHUNK_B);
		world.breakBlock(B1);
		Grid again = new Grid("again").with(A1, A).with(A2, A);
		world.build(again);
		pass(List.of(again), CHUNK_A, CHUNK_B);
		assertEquals(1, registry.size());
		assertEquals(id, baseOf(again));
		assertEquals(Set.of(CHUNK_A), ids(registry.get(id).chunks()), "observation complète : emprise exacte");
	}

	@Test
	void lonePartialGridCreatesABase() {
		Grid grid = new Grid("lone").with(C1, B).partial(ChunkPos.pack(6, 5));
		built(grid);
		assertEquals(1, registry.size());
		assertEquals(Optional.of(B), registry.get(baseOf(grid)).owner());
	}

	@Test
	void partialGridOverTwoBasesJoinsTheOldestWithoutMerging() {
		Grid first = built(new Grid("first").with(A1, A));
		Grid second = built(new Grid("second").with(A2, B));
		long oldest = Math.min(baseOf(first), baseOf(second));
		world.dissolve(first);
		world.dissolve(second);
		world.hidden.add(CHUNK_A);
		Grid aside = new Grid("aside").with(B1, A).partial(CHUNK_A);
		world.build(aside);
		pass(List.of(aside), CHUNK_A);
		assertEquals(2, registry.size(), "rien n'est fusionné sur un lien faible");
		assertEquals(oldest, baseOf(aside));
	}

	@Test
	void truncatedPiecesAreOneBase() {
		Grid piece = new Grid("piece").with(A1, A).partial();
		Grid rest = new Grid("rest").with(B1, A).linkedTo(piece);
		world.build(piece);
		world.build(rest);
		pass(List.of(piece, rest));
		assertEquals(1, registry.size(), "morceaux construits dans le même passage : une base");
		assertEquals(baseOf(piece), baseOf(rest));

		// Morceau qui avait déjà sa propre base : fusionnée à celle du morceau tronqué.
		Grid alone = built(new Grid("alone").with(C1, A));
		long aloneId = baseOf(alone);
		world.dissolve(alone);
		Grid joined = new Grid("joined").with(C1, A).linkedTo(piece);
		world.build(joined);
		pass(List.of(joined));
		assertNull(registry.get(aloneId), "fusionnée");
		assertEquals(baseOf(piece), baseOf(joined));
		assertEquals(1, registry.size());
	}

	@Test
	void partialObservationMovesTheOwnerOnlyIfItSeesAsMuch() {
		Grid grid = built(new Grid("g").with(A1, A).with(A2, A));
		long id = baseOf(grid);
		world.dissolve(grid);

		Grid smaller = new Grid("smaller").with(A1, B).partial(CHUNK_B);
		world.build(smaller);
		pass(List.of(smaller));
		assertEquals(Optional.of(A), registry.get(id).owner(), "vue plus petite : propriétaire inchangé");
		world.dissolve(smaller);

		Grid larger = new Grid("larger").with(A1, B).with(A2, B).with(new BlockPos(7, 64, 2), A).partial(CHUNK_B);
		world.build(larger);
		pass(List.of(larger));
		assertEquals(Optional.of(B), registry.get(id).owner(), "vue au moins aussi grande : le propriétaire suit");
		assertEquals(3, registry.get(id).functional());
	}

	@Test
	void baseWithoutPlacerCountsForNobody() {
		Grid grid = built(new Grid("g").with(A1, null).with(A2, null));
		assertEquals(1, registry.size());
		assertEquals(Optional.empty(), registry.get(baseOf(grid)).owner());
		assertTrue(registry.ownedBy(A).isEmpty());
		assertTrue(registry.ownedBy(B).isEmpty());
	}
}
