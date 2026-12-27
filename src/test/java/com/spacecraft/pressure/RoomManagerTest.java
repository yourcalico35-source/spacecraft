package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Gestionnaire de pièces (P7_DESIGN §5, étape 3) : vue synthétique, enregistrements en mémoire, horloge factice. */
class RoomManagerTest {
	private static BlockState stone;
	private static BlockState air;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
		air = Blocks.AIR.defaultBlockState();
	}

	/** Enregistrements en mémoire. */
	private static final class MemoryStore implements OxygenStore {
		final Long2DoubleOpenHashMap records = new Long2DoubleOpenHashMap();
		/** Enregistrements d'avant la 0.4.0. */
		final LongOpenHashSet old = new LongOpenHashSet();

		@Override
		public void write(long seed, double litres, boolean old) {
			records.put(seed, litres);
			if (old) {
				this.old.add(seed);
			} else {
				this.old.remove(seed);
			}
		}

		@Override
		public void erase(long seed) {
			records.remove(seed);
			old.remove(seed);
		}

		double total() {
			return records.values().doubleStream().sum();
		}
	}

	private static final class TestManager extends RoomManager {
		final SyntheticRoomSpace space;
		final MemoryStore store;
		/** Les mêmes cases avec la règle d'avant la 0.4.0. */
		SyntheticRoomSpace before;

		TestManager(SyntheticRoomSpace space, MemoryStore store) {
			super(store);
			this.space = space;
			this.before = space;
			this.store = store;
		}

		@Override
		protected RoomSpace openSpace() {
			return space;
		}

		@Override
		protected RoomSpace openOldSpace() {
			return before;
		}

		/** Pose un bloc et prévient le gestionnaire, comme M11. */
		void set(int x, int y, int z, BlockState state, long now) {
			BlockState previous = space.get(x, y, z);
			space.set(x, y, z, state);
			onBlockChanged(new BlockPos(x, y, z), previous, state, now);
		}

		/** Le chunk (x, 0) devient accessible : ses enregistrements deviennent des dépôts, comme dans {@code WorldRoomManager}. */
		void load(int chunkX, long now) {
			long chunk = ChunkPos.pack(chunkX, 0);
			space.available(chunkX, 0);
			before.available(chunkX, 0);
			for (Long2DoubleMap.Entry entry : new Long2DoubleOpenHashMap(store.records).long2DoubleEntrySet()) {
				long seed = entry.getLongKey();
				Room live = roomAt(seed);
				if (space.chunkOf(seed) == chunk && (live == null || live.seed() != seed)) {
					putDeposit(seed, entry.getDoubleValue(), store.old.contains(seed));
				}
			}
			onChunkAccessible(chunk, now);
		}

		/** O2 des pièces et des dépôts. */
		double total() {
			return rooms().stream().mapToDouble(Room::oxygen).sum() + deposits().values().doubleStream().sum();
		}
	}

	private static TestManager shellManager() {
		return new TestManager(new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone), new MemoryStore());
	}

	private static long at(int x, int y, int z) {
		return BlockPos.asLong(x, y, z);
	}

	/** Un changement au tick t : recalcul à t + 4 exactement ; cinq changements dans la fenêtre : un seul parcours. */
	@Test
	void recomputeIsDelayedAndNeverPushedBack() {
		TestManager manager = shellManager();
		Room room = manager.computeNow(at(2, 66, 2), 0);
		assertNotNull(room);
		long scans = manager.stats().scans;
		manager.set(1, 65, 1, stone, 10);
		manager.set(3, 65, 1, stone, 11);
		manager.set(1, 65, 3, stone, 12);
		manager.set(3, 65, 3, stone, 13);
		manager.set(2, 67, 2, stone, 13);
		for (long tick = 11; tick < 14; tick++) {
			manager.tick(tick);
			assertSame(room, manager.roomAt(at(2, 66, 2)), "recalcul avant l'échéance (tick " + tick + ")");
		}
		manager.tick(14);
		Room recomputed = manager.roomAt(at(2, 66, 2));
		assertNotSame(room, recomputed);
		assertEquals(22, recomputed.volume());
		assertEquals(scans + 1, manager.stats().scans, "un seul parcours");
	}

	/** Trois pièces sales de 4 000 cases avec un budget de 8 192 : deux ce tick, la troisième au suivant. */
	@Test
	void budgetDefersTheThirdRoom() {
		SyntheticRoomSpace space = new SyntheticRoomSpace();
		for (int i = 0; i < 3; i++) {
			// Intérieur 20 × 10 × 20 = 4 000 cases.
			space.shell(i * 30, 64, 0, i * 30 + 21, 75, 21, stone);
		}
		TestManager manager = new TestManager(space, new MemoryStore());
		Room[] rooms = new Room[3];
		for (int i = 0; i < 3; i++) {
			rooms[i] = manager.computeNow(at(i * 30 + 5, 70, 5), 0);
			assertEquals(4000, rooms[i].volume());
		}
		manager.setCellBudget(8192);
		manager.markAllDirty(5);
		manager.tick(5);
		int replaced = 0;
		for (int i = 0; i < 3; i++) {
			if (manager.roomAt(at(i * 30 + 5, 70, 5)) != rooms[i]) {
				replaced++;
			}
		}
		assertEquals(2, replaced, "deux recalculs ce tick");
		manager.tick(6);
		for (int i = 0; i < 3; i++) {
			assertNotSame(rooms[i], manager.roomAt(at(i * 30 + 5, 70, 5)));
		}
	}

	/** Même profil d'étanchéité (torche posée sur de l'air) : aucune pièce sale. */
	@Test
	void identicalProfilesDoNotDirty() {
		TestManager manager = shellManager();
		Room room = manager.computeNow(at(2, 66, 2), 0);
		manager.set(2, 65, 2, Blocks.TORCH.defaultBlockState(), 1);
		assertFalse(room.isDirty());
		manager.set(2, 65, 2, stone, 2);
		assertTrue(room.isDirty());
	}

	/** Dépôt : absorbé par une région étanche, perdu si elle fuit, gardé si le parcours est incomplet puis absorbé. */
	@Test
	void depositsAreAbsorbedLostOrKept() {
		TestManager sealed = shellManager();
		sealed.store.write(at(1, 65, 1), 500.0, false);
		sealed.putDeposit(at(1, 65, 1), 500.0);
		sealed.tick(1);
		Room room = sealed.roomAt(at(2, 66, 2));
		assertNotNull(room);
		assertEquals(500.0, room.oxygen(), 1.0E-9);
		assertTrue(sealed.deposits().isEmpty());
		assertEquals(500.0, sealed.store.records.get(room.seed()), 1.0E-9);

		TestManager leaking = new TestManager(new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone).set(4, 66, 2, air), new MemoryStore());
		leaking.store.write(at(1, 65, 1), 500.0, false);
		leaking.putDeposit(at(1, 65, 1), 500.0);
		leaking.tick(1);
		assertEquals(RoomStatus.LEAKING, leaking.roomAt(at(1, 65, 1)).status());
		assertTrue(leaking.deposits().isEmpty());
		assertTrue(leaking.store.records.isEmpty(), "enregistrement supprimé");
		assertEquals(500.0, leaking.stats().lostLitres, 1.0E-9);

		// Coquille à cheval sur le chunk (1, 0), inaccessible.
		SyntheticRoomSpace space = new SyntheticRoomSpace().shell(12, 64, 0, 16, 68, 4, stone).unavailable(1, 0);
		TestManager waiting = new TestManager(space, new MemoryStore());
		waiting.putDeposit(at(13, 65, 1), 700.0);
		waiting.tick(1);
		assertNull(waiting.roomAt(at(13, 65, 1)));
		assertEquals(700.0, waiting.deposits().get(at(13, 65, 1)), 1.0E-9);
		space.available(1, 0);
		waiting.onChunkAccessible(ChunkPos.pack(1, 0), 2);
		waiting.tick(2);
		assertEquals(700.0, waiting.roomAt(at(13, 65, 1)).oxygen(), 1.0E-9);
		assertTrue(waiting.deposits().isEmpty());
	}

	/**
	 * O2 écrit avant la 0.4.0 : une pièce d'alors, coupée en deux par la règle d'aujourd'hui, partage son O2 au prorata des
	 * cases, sans rien créer ni perdre ; un dépôt récent reste où il est ; un volume d'un seul tenant ne change pas.
	 */
	@Test
	void oldDepositsAreSharedBetweenTheRoomsOfToday() {
		// Intérieur 4 × 3 × 3 ; aujourd'hui, une cloison en x = 2 : 9 cases à l'ouest, 18 à l'est.
		SyntheticRoomSpace today = new SyntheticRoomSpace().shell(0, 64, 0, 5, 68, 4, stone).fill(2, 65, 1, 2, 67, 3, stone);
		SyntheticRoomSpace before = new SyntheticRoomSpace().shell(0, 64, 0, 5, 68, 4, stone);
		long seed = at(1, 65, 1);
		TestManager manager = new TestManager(today, new MemoryStore());
		manager.before = before;
		manager.store.write(seed, 2700.0, true);
		manager.putDeposit(seed, 2700.0, true);
		manager.tick(1);
		Room west = manager.roomAt(at(1, 66, 2));
		Room east = manager.roomAt(at(4, 66, 2));
		assertNotSame(west, east);
		assertEquals(900.0, west.oxygen(), 1.0E-9);
		assertEquals(1800.0, east.oxygen(), 1.0E-9);
		assertEquals(0.0, manager.stats().lostLitres, 1.0E-9);
		assertEquals(2700.0, manager.store.total(), 1.0E-9, "enregistrements");

		// Un dépôt d'aujourd'hui n'est jamais partagé : l'autre pièce ne se remplit pas à chaque chargement.
		TestManager recent = new TestManager(today, new MemoryStore());
		recent.before = before;
		recent.putDeposit(seed, 600.0);
		recent.tick(1);
		assertEquals(600.0, recent.roomAt(seed).oxygen(), 1.0E-9);
		assertNull(recent.roomAt(at(4, 66, 2)));

		// D'un seul tenant : la pièce relue garde tout.
		TestManager whole = shellManager();
		whole.putDeposit(at(1, 65, 1), 500.0, true);
		whole.tick(1);
		assertEquals(500.0, whole.roomAt(at(2, 66, 2)).oxygen(), 1.0E-9);
		assertTrue(whole.deposits().isEmpty());
	}

	/** Qui demande la pièce de l'ouest pendant que l'autre chunk manque : personne, une bouche à chaque tick, une commande. */
	private enum Asker {
		NOBODY, VENT, COMMAND;

		void ask(TestManager manager, long cell, long now) {
			if (this == VENT) {
				manager.requestSeed(cell, now);
			} else if (this == COMMAND) {
				manager.computeNow(cell, now);
			}
		}
	}

	/**
	 * Base d'avant la 0.4.0 à cheval sur les chunks (0, 0) et (1, 0), d'un seul tenant alors ; aujourd'hui une cloison de deux cases
	 * la coupe en une pièce de 18 cases, toute dans le premier chunk, et une de 27, toute dans le second.
	 */
	private static TestManager straddling(MemoryStore store) {
		SyntheticRoomSpace today = new SyntheticRoomSpace().shell(12, 64, 0, 20, 68, 4, stone).fill(15, 65, 1, 16, 67, 3, stone);
		TestManager manager = new TestManager(today.unavailable(0, 0).unavailable(1, 0), store);
		manager.before = new SyntheticRoomSpace().shell(12, 64, 0, 20, 68, 4, stone).unavailable(0, 0).unavailable(1, 0);
		return manager;
	}

	private static final long WEST = BlockPos.asLong(13, 65, 1);
	private static final long EAST = BlockPos.asLong(17, 65, 1);
	/** Une autre case de chaque pièce, où l'on demande : sortie de bouche, commande. */
	private static final long WEST_VENT = BlockPos.asLong(14, 66, 2);
	private static final long EAST_VENT = BlockPos.asLong(18, 66, 2);
	/** O2 écrit par la 0.3.0 : le double de ce que tient la pièce de l'ouest. */
	private static final double OLD_LITRES = 3600.0;

	private static MemoryStore oldRecord() {
		MemoryStore store = new MemoryStore();
		store.write(WEST, OLD_LITRES, true);
		return store;
	}

	private static void run(TestManager manager, Asker asker, long cell, long from, long to) {
		for (long tick = from; tick <= to; tick++) {
			asker.ask(manager, cell, tick);
			manager.tick(tick);
		}
	}

	private static void assertShared(TestManager manager, double west, double east, String order) {
		assertEquals(west, manager.roomAt(WEST).oxygen(), 1.0E-9, order + " : ouest");
		assertEquals(east, manager.roomAt(EAST).oxygen(), 1.0E-9, order + " : est");
		assertEquals(west + east, manager.total(), 1.0E-9, order + " : total");
		manager.writeExactRecords();
		assertEquals(west + east, manager.store.total(), 1.0E-9, order + " : enregistrements");
		assertTrue(manager.store.old.isEmpty(), order + " : règle d'aujourd'hui");
	}

	/**
	 * Dépôt d'avant la 0.4.0 à cheval sur un chunk inaccessible : gardé entier, quoi qu'on demande à la pièce de sa graine, qui
	 * attend avec lui (sinon elle prendrait tout et perdrait le surplus) ; partagé quand le chunk arrive.
	 */
	@Test
	void oldDepositsWaitForTheirWholeRoom() {
		for (Asker asker : Asker.values()) {
			TestManager manager = straddling(oldRecord());
			manager.load(0, 1);
			run(manager, asker, WEST_VENT, 1, 30);
			assertNull(manager.roomAt(WEST), asker + " : pièce calculée sans l'autre moitié");
			assertEquals(OLD_LITRES, manager.deposits().get(WEST), 1.0E-9, asker + " : dépôt");
			manager.writeExactRecords();
			assertEquals(OLD_LITRES, manager.store.records.get(WEST), 1.0E-9, asker + " : enregistrement");
			assertTrue(manager.store.old.contains(WEST), asker + " : règle d'alors");
			manager.load(1, 31);
			run(manager, asker, WEST_VENT, 31, 31);
			assertShared(manager, 1440.0, 2160.0, asker.toString());
			assertEquals(0.0, manager.stats().lostLitres, 1.0E-9);
		}
	}

	/** O2 exact dans tous les ordres : l'est d'abord, les deux ensemble, l'ouest seul puis sauvegardé et relu. */
	@Test
	void oldOxygenIsExactInEveryLoadingOrder() {
		for (Asker asker : Asker.values()) {
			TestManager eastFirst = straddling(oldRecord());
			eastFirst.load(1, 1);
			run(eastFirst, asker, EAST_VENT, 1, 5);
			eastFirst.load(0, 6);
			run(eastFirst, asker, WEST_VENT, 6, 6);
			assertShared(eastFirst, 1440.0, 2160.0, "est puis ouest, " + asker);

			TestManager together = straddling(oldRecord());
			together.load(0, 1);
			together.load(1, 1);
			run(together, asker, WEST_VENT, 1, 1);
			assertShared(together, 1440.0, 2160.0, "ensemble, " + asker);

			MemoryStore store = oldRecord();
			TestManager westOnly = straddling(store);
			westOnly.load(0, 1);
			run(westOnly, asker, WEST_VENT, 1, 25);
			westOnly.writeExactRecords();
			for (int restart = 1; restart <= 2; restart++) {
				TestManager reloaded = straddling(store);
				reloaded.load(0, 1);
				run(reloaded, asker, WEST_VENT, 1, 1);
				reloaded.load(1, 2);
				run(reloaded, asker, WEST_VENT, 2, 2);
				assertShared(reloaded, 1440.0, 2160.0, "ouest seul, relu " + restart + " fois, " + asker);
			}
		}
	}

	/** Le chunk n'arrive jamais : rien n'est perdu, et une bouche ne fait reparcourir la pièce qu'une fois toutes les 20 ticks. */
	@Test
	void aWaitingRoomIsNotScannedEveryTick() {
		TestManager manager = straddling(oldRecord());
		manager.load(0, 1);
		run(manager, Asker.VENT, WEST_VENT, 1, 1);
		int probes = manager.space.probes + manager.before.probes;
		run(manager, Asker.VENT, WEST_VENT, 2, 20);
		assertEquals(probes, manager.space.probes + manager.before.probes, "cases relues avant l'échéance");
		run(manager, Asker.VENT, WEST_VENT, 21, 401);
		assertEquals(21, manager.stats().scans, "parcours en 400 ticks");
		assertEquals(OLD_LITRES, manager.total(), 1.0E-9);
		assertEquals(OLD_LITRES, manager.store.records.get(WEST), 1.0E-9);
	}

	/**
	 * Le dépôt arrive dans une pièce déjà vivante (désassemblage) : elle garde son O2 et continue ; recalculée, elle se fige en
	 * attendant le chunk ; sauvegardés, les deux O2 s'additionnent ; le partage ne perd rien.
	 */
	@Test
	void aLiveRoomWaitsWithItsOldDeposit() {
		MemoryStore store = new MemoryStore();
		TestManager manager = straddling(store);
		manager.load(0, 0);
		Room west = manager.computeNow(WEST, 0);
		manager.setOxygen(west, 300.0);
		manager.addDeposit(WEST, OLD_LITRES, true);
		assertEquals(3900.0, store.records.get(WEST), 1.0E-9, "enregistré aussitôt");
		run(manager, Asker.VENT, WEST_VENT, 1, 1);
		int probes = manager.space.probes + manager.before.probes;
		run(manager, Asker.VENT, WEST_VENT, 2, 20);
		assertSame(west, manager.roomAt(WEST));
		assertEquals(probes, manager.space.probes + manager.before.probes, "cases relues avant l'échéance");
		assertEquals(RoomStatus.SEALED, west.status());
		manager.markAllDirty(21);
		run(manager, Asker.VENT, WEST_VENT, 21, 21);
		assertEquals(RoomStatus.PENDING, west.status());
		probes = manager.space.probes + manager.before.probes;
		run(manager, Asker.VENT, WEST_VENT, 22, 40);
		assertEquals(probes, manager.space.probes + manager.before.probes, "cases relues avant l'échéance (en attente)");
		assertEquals(300.0, west.oxygen(), 1.0E-9);
		manager.writeExactRecords();
		assertEquals(3900.0, store.total(), 1.0E-9);
		assertTrue(store.old.contains(WEST));

		// Relu à ce moment-là : un seul dépôt, partagé en entier.
		MemoryStore copy = new MemoryStore();
		copy.write(WEST, store.records.get(WEST), true);
		TestManager reloaded = straddling(copy);
		reloaded.load(0, 1);
		reloaded.load(1, 1);
		reloaded.tick(1);
		assertShared(reloaded, 1560.0, 2340.0, "relu");

		manager.load(1, 41);
		run(manager, Asker.VENT, WEST_VENT, 41, 41);
		assertShared(manager, 1740.0, 2160.0, "sur place");
	}

	/** Une part déposée sous la graine d'une pièce vivante, pas encore absorbée : la sauvegarde écrit la somme, jamais l'une pour l'autre. */
	@Test
	void savingKeepsADepositOfTheSameSeed() {
		TestManager manager = shellManager();
		Room room = manager.computeNow(at(2, 66, 2), 0);
		long seed = room.seed();
		manager.setOxygen(room, 300.0);
		manager.addDeposit(seed, 200.0, false);
		manager.writeExactRecords();
		manager.writeExactRecords();
		assertEquals(500.0, manager.store.records.get(seed), 1.0E-9, "sauvegarde");
		manager.addOxygen(room, 100.0);
		assertEquals(600.0, manager.store.records.get(seed), 1.0E-9, "en cours de jeu");

		TestManager reloaded = new TestManager(new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone), new MemoryStore());
		reloaded.store.write(seed, manager.store.records.get(seed), false);
		reloaded.load(0, 1);
		reloaded.tick(1);
		assertEquals(600.0, reloaded.total(), 1.0E-9, "relue");

		manager.tick(1);
		assertEquals(600.0, manager.roomAt(seed).oxygen(), 1.0E-9);
		assertTrue(manager.deposits().isEmpty());
		assertEquals(600.0, manager.store.total(), 1.0E-9, "absorbée");

		// Pièce vidée (assemblée en vaisseau) : la part reste enregistrée.
		manager.addDeposit(seed, 50.0, false);
		manager.setOxygen(manager.roomAt(seed), 0.0);
		assertEquals(50.0, manager.store.records.get(seed), 1.0E-9, "pièce vidée");
	}

	/** Pièce étanche vide, sans bouche : retirée 40 ticks après sa création ; une bouche la garde. */
	@Test
	void emptyRoomsWithoutVentAreDropped() {
		TestManager manager = shellManager();
		manager.computeNow(at(2, 66, 2), 0);
		for (long tick = 1; tick < PressureSettings.ventGraceTicks; tick++) {
			manager.tick(tick);
			assertNotNull(manager.roomAt(at(2, 66, 2)), "retirée trop tôt (tick " + tick + ")");
		}
		manager.tick(PressureSettings.ventGraceTicks);
		assertNull(manager.roomAt(at(2, 66, 2)));

		// Une bouche (sortie dans la pièce) entretient la pièce, qu'elle soit vide ou non.
		for (long tick = 100; tick < 200; tick++) {
			manager.requestSeed(at(2, 66, 2), tick);
			manager.tick(tick);
		}
		assertNotNull(manager.roomAt(at(2, 66, 2)));
	}

	/** Enregistrement réécrit au quantum ; une graine qui change supprime l'ancien. */
	@Test
	void recordsFollowTheQuantumAndTheSeed() {
		TestManager manager = shellManager();
		Room room = manager.computeNow(at(2, 66, 2), 0);
		manager.setOxygen(room, 1000.0);
		assertEquals(1000.0, manager.store.records.get(room.seed()), 1.0E-9);
		manager.addOxygen(room, 30.0);
		assertEquals(1000.0, manager.store.records.get(room.seed()), 1.0E-9, "sous le quantum (50 L)");
		manager.addOxygen(room, 25.0);
		assertEquals(1055.0, manager.store.records.get(room.seed()), 1.0E-9);
		long oldSeed = room.seed();
		assertEquals(at(1, 65, 1), oldSeed);
		manager.set(1, 65, 1, stone, 10);
		manager.tick(10 + PressureSettings.recomputeDelayTicks);
		Room recomputed = manager.roomAt(at(2, 66, 2));
		assertNotSame(room, recomputed);
		assertFalse(manager.store.records.containsKey(oldSeed), "ancien enregistrement supprimé");
		// 26 cases : capacité 2 600 L, l'O2 tient.
		assertEquals(1055.0, manager.store.records.get(recomputed.seed()), 1.0E-9);
		assertEquals(1, manager.store.records.size());
	}

	/**
	 * Une case modifiée séparée de la pièce par une face fermée (toit remplacé par une dalle basse, au milieu d'une immense
	 * grotte) n'est pas une graine : le recalcul ne parcourt que la pièce, pas la grotte jusqu'au plafond.
	 */
	@Test
	void changedCellsBehindAClosedFaceAreNotSeeds() {
		TestManager manager = new TestManager(new SyntheticRoomSpace().exposure(SyntheticRoomSpace.Exposure.NONE).shell(0, 64, 0, 4, 68, 4, stone),
			new MemoryStore());
		manager.computeNow(at(2, 66, 2), 0);
		long cells = manager.stats().cells;
		manager.set(2, 68, 2, Blocks.STONE_SLAB.defaultBlockState(), 1);
		manager.tick(1 + PressureSettings.recomputeDelayTicks);
		Room room = manager.roomAt(at(2, 66, 2));
		assertEquals(RoomStatus.SEALED, room.status());
		assertEquals(27, room.volume());
		assertTrue(manager.stats().cells - cells <= 27, "cases parcourues : " + (manager.stats().cells - cells));
	}

	/**
	 * Toute la coquille retirée d'un coup (98 cases modifiées, toutes reliées à la pièce) : un seul parcours inonde les
	 * anciennes cases, les autres cases modifiées ne relancent rien (sinon 98 inondations de la pièce).
	 */
	@Test
	void manySimultaneousBreachesCostOneFlood() {
		TestManager manager = shellManager();
		manager.computeNow(at(2, 66, 2), 0);
		long cells = manager.stats().cells;
		for (int x = 0; x <= 4; x++) {
			for (int y = 64; y <= 68; y++) {
				for (int z = 0; z <= 4; z++) {
					if (x == 0 || x == 4 || y == 64 || y == 68 || z == 0 || z == 4) {
						manager.set(x, y, z, air, 1);
					}
				}
			}
		}
		manager.tick(1 + PressureSettings.recomputeDelayTicks);
		assertEquals(RoomStatus.LEAKING, manager.roomAt(at(2, 66, 2)).status());
		assertTrue(manager.stats().cells - cells <= 200, "cases parcourues : " + (manager.stats().cells - cells));
	}

	/** Une porte qui s'ouvre fusionne deux pièces (somme) ; refermée, l'O2 se répartit au prorata des volumes. */
	@Test
	void doorMergeAndSplitConserveOxygen() {
		TestManager manager = new TestManager(new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone).shell(4, 64, 0, 8, 68, 4, stone),
			new MemoryStore());
		Room west = manager.computeNow(at(2, 66, 2), 0);
		Room east = manager.computeNow(at(6, 66, 2), 0);
		manager.setOxygen(west, 2000.0);
		manager.setOxygen(east, 700.0);
		manager.set(4, 66, 2, air, 1);
		manager.tick(1 + PressureSettings.recomputeDelayTicks);
		Room merged = manager.roomAt(at(2, 66, 2));
		assertSame(merged, manager.roomAt(at(6, 66, 2)));
		assertEquals(55, merged.volume());
		assertEquals(2700.0, merged.oxygen(), 1.0E-9);
		manager.set(4, 66, 2, stone, 20);
		manager.tick(20 + PressureSettings.recomputeDelayTicks);
		Room a = manager.roomAt(at(2, 66, 2));
		Room b = manager.roomAt(at(6, 66, 2));
		assertNotSame(a, b);
		assertEquals(2700.0, a.oxygen() + b.oxygen(), 1.0E-9);
		// Prorata des cases communes : 27 et 27 (la case refermée n'est plus de l'air).
		assertEquals(1350.0, a.oxygen(), 1.0E-9);
	}
}
