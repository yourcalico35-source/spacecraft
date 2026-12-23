package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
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

		@Override
		public void write(long seed, double litres) {
			records.put(seed, litres);
		}

		@Override
		public void erase(long seed) {
			records.remove(seed);
		}
	}

	private static final class TestManager extends RoomManager {
		final SyntheticRoomSpace space;
		final MemoryStore store;

		TestManager(SyntheticRoomSpace space, MemoryStore store) {
			super(store);
			this.space = space;
			this.store = store;
		}

		@Override
		protected RoomSpace openSpace() {
			return space;
		}

		/** Pose un bloc et prévient le gestionnaire, comme M11. */
		void set(int x, int y, int z, BlockState state, long now) {
			BlockState previous = space.get(x, y, z);
			space.set(x, y, z, state);
			onBlockChanged(new BlockPos(x, y, z), previous, state, now);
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
		sealed.store.write(at(1, 65, 1), 500.0);
		sealed.putDeposit(at(1, 65, 1), 500.0);
		sealed.tick(1);
		Room room = sealed.roomAt(at(2, 66, 2));
		assertNotNull(room);
		assertEquals(500.0, room.oxygen(), 1.0E-9);
		assertTrue(sealed.deposits().isEmpty());
		assertEquals(500.0, sealed.store.records.get(room.seed()), 1.0E-9);

		TestManager leaking = new TestManager(new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone).set(4, 66, 2, air), new MemoryStore());
		leaking.store.write(at(1, 65, 1), 500.0);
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
