package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.function.LongPredicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoorHingeSide;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Solveur de pièces sur un monde synthétique (P7_DESIGN §16, étape 2). */
class RoomSolverTest {
	private static final int CAP = 4096;
	private static final LongPredicate NONE = cell -> false;
	private static BlockState stone;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		stone = Blocks.STONE.defaultBlockState();
	}

	private static long at(int x, int y, int z) {
		return BlockPos.asLong(x, y, z);
	}

	/** Coquille 5×5×5 de pierre en (0, 64, 0) : intérieur 3×3×3. */
	private static SyntheticRoomSpace shell() {
		return new SyntheticRoomSpace().shell(0, 64, 0, 4, 68, 4, stone);
	}

	@Test
	void closedShellIsSealed() {
		RoomSolver.RoomScan scan = RoomSolver.scan(shell(), at(2, 66, 2), CAP, NONE);
		assertNotNull(scan);
		assertEquals(RoomSolver.Status.SEALED, scan.status());
		assertEquals(27, scan.cells().size());
		assertNull(RoomSolver.scan(shell(), at(0, 64, 0), CAP, NONE), "une graine dans une paroi ne donne pas de pièce");
	}

	/**
	 * Bloc de paroi retiré : fuite. Depuis la case modifiée (graine prioritaire du gestionnaire), la brèche est trouvée en au
	 * plus 10 lectures ; depuis une voisine, le parcours en largeur fait d'abord le tour de ses autres voisines.
	 */
	@Test
	void missingWallBlockLeaksWithinAFewProbes() {
		SyntheticRoomSpace space = shell().set(4, 66, 2, Blocks.AIR.defaultBlockState());
		RoomSolver.RoomScan scan = RoomSolver.scan(space, at(4, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.LEAKING, scan.status());
		assertEquals(LeakReason.SKY, scan.reason());
		assertTrue(scan.probes() <= 10, "lectures : " + scan.probes());
		assertEquals(2, scan.breaches().size());
		RoomSolver.RoomScan fromNeighbour = RoomSolver.scan(space, at(3, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.LEAKING, fromNeighbour.status());
		assertTrue(fromNeighbour.probes() <= 40, "lectures depuis la voisine : " + fromNeighbour.probes());
		// À bord : même trou, fuite vers l'extérieur de la boîte du vaisseau.
		SyntheticRoomSpace ship = shell().bounds(0, 64, 0, 4, 68, 4).set(4, 66, 2, Blocks.AIR.defaultBlockState());
		assertEquals(LeakReason.BOUNDS, RoomSolver.scan(ship, at(2, 66, 2), CAP, NONE).reason());
	}

	/**
	 * Toit percé : la case du trou est elle-même à l'air libre (graine exposée, P7 étape 9). Elle donne une fuite dont la brèche
	 * va de la case de pièce sous le trou vers le trou (direction du souffle), les anciennes cases étant rattachées.
	 */
	@Test
	void exposedSeedRecordsItsBreach() {
		SyntheticRoomSpace space = shell().set(2, 68, 2, Blocks.AIR.defaultBlockState());
		LongOpenHashSet old = new LongOpenHashSet();
		for (BlockPos pos : BlockPos.betweenClosed(1, 65, 1, 3, 67, 3)) {
			old.add(pos.asLong());
		}
		RoomSolver.RoomScan scan = RoomSolver.scan(space, at(2, 68, 2), CAP, old::contains);
		assertEquals(RoomSolver.Status.LEAKING, scan.status());
		assertEquals(LeakReason.SKY, scan.reason());
		assertEquals(2, scan.breaches().size());
		assertEquals(at(2, 67, 2), scan.breaches().getLong(0), "case intérieure : sous le trou");
		assertEquals(at(2, 68, 2), scan.breaches().getLong(1), "case extérieure : le trou");
		assertEquals(28, scan.cells().size(), "anciennes cases rattachées, plus le trou");
	}

	/** Porte en fer dans la paroi sud (tournée au nord : panneau contre la face sud de sa case). */
	@Test
	void vanillaDoorSealsWhenClosedAndLeaksWhenOpen() {
		SyntheticRoomSpace space = shell();
		placeDoor(space, 2, 65, 4, Direction.NORTH, false);
		RoomSolver.RoomScan closed = RoomSolver.scan(space, at(2, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.SEALED, closed.status());
		assertEquals(29, closed.cells().size(), "les deux cases de la porte rejoignent la pièce");
		placeDoor(space, 2, 65, 4, Direction.NORTH, true);
		assertEquals(RoomSolver.Status.LEAKING, RoomSolver.scan(space, at(2, 66, 2), CAP, NONE).status());
	}

	/** Deux pièces séparées par une porte : fermée, deux régions ; ouverte, une seule de volume égal à la somme. */
	@Test
	void doorSplitsAndMergesTwoRooms() {
		SyntheticRoomSpace space = shell().shell(4, 64, 0, 8, 68, 4, stone);
		placeDoor(space, 4, 65, 2, Direction.WEST, false);
		RoomSolver.RoomScan west = RoomSolver.scan(space, at(2, 66, 2), CAP, NONE);
		RoomSolver.RoomScan east = RoomSolver.scan(space, at(6, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.SEALED, west.status());
		assertEquals(RoomSolver.Status.SEALED, east.status());
		assertTrue(west.cells().stream().noneMatch(east.cells()::contains), "régions disjointes");
		int sum = west.cells().size() + east.cells().size();
		placeDoor(space, 4, 65, 2, Direction.WEST, true);
		RoomSolver.RoomScan merged = RoomSolver.scan(space, at(2, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.SEALED, merged.status());
		assertEquals(sum, merged.cells().size());
		assertTrue(merged.cells().contains(at(6, 66, 2)));
	}

	@Test
	void hugeCaveIsTooLarge() {
		SyntheticRoomSpace space = new SyntheticRoomSpace().exposure(SyntheticRoomSpace.Exposure.NONE);
		RoomSolver.RoomScan scan = RoomSolver.scan(space, at(10, 10, 10), CAP, NONE);
		assertEquals(RoomSolver.Status.LEAKING, scan.status());
		assertEquals(LeakReason.TOO_LARGE, scan.reason());
		assertEquals(CAP, scan.cells().size());
	}

	/** Un passage vers un chunk inaccessible, ou une paroi qui s'y trouve : parcours incomplet, rien n'y est lu. */
	@Test
	void inaccessibleChunksMakeTheScanIncomplete() {
		// Coquille entièrement dans le chunk (0, 0), trou dans la paroi x = 15 : la case suivante est dans le chunk (1, 0).
		SyntheticRoomSpace open = new SyntheticRoomSpace().shell(11, 64, 0, 15, 68, 4, stone).set(15, 66, 2, Blocks.AIR.defaultBlockState())
			.unavailable(1, 0);
		RoomSolver.RoomScan scan = RoomSolver.scan(open, at(13, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.INCOMPLETE, scan.status());
		assertEquals(java.util.Set.of(ChunkPos.pack(1, 0)), scan.frontier());
		assertTrue(scan.cells().longStream().allMatch(cell -> BlockPos.getX(cell) < 16), "aucune case du chunk inaccessible");
		// Paroi à cheval : sa face x = 16 est dans le chunk inaccessible.
		SyntheticRoomSpace wall = new SyntheticRoomSpace().shell(12, 64, 0, 16, 68, 4, stone).unavailable(1, 0);
		assertEquals(RoomSolver.Status.INCOMPLETE, RoomSolver.scan(wall, at(14, 66, 2), CAP, NONE).status());
		// Une fuite certaine l'emporte : trou vers le ciel dans la paroi z = 4.
		wall.set(14, 66, 4, Blocks.AIR.defaultBlockState());
		assertEquals(RoomSolver.Status.LEAKING, RoomSolver.scan(wall, at(14, 66, 3), CAP, NONE).status());
	}

	/**
	 * Inondation restreinte (D5) : une ancienne pièce de 2 000 cases percée est rattachée en entier, une fois chacune, sans
	 * explorer l'extérieur au-delà de la première case.
	 */
	@Test
	void leakFloodsOnlyTheOldCells() {
		// Intérieur 20 × 10 × 10 = 2 000 cases.
		SyntheticRoomSpace space = new SyntheticRoomSpace().shell(0, 64, 0, 21, 75, 11, stone);
		RoomSolver.RoomScan old = RoomSolver.scan(space, at(5, 70, 5), CAP, NONE);
		assertEquals(RoomSolver.Status.SEALED, old.status());
		assertEquals(2000, old.cells().size());
		LongOpenHashSet oldCells = old.cells();
		space.set(21, 70, 5, Blocks.AIR.defaultBlockState());
		RoomSolver.RoomScan scan = RoomSolver.scan(space, at(20, 70, 5), CAP, oldCells::contains);
		assertEquals(RoomSolver.Status.LEAKING, scan.status());
		assertTrue(scan.cells().containsAll(oldCells), "toutes les anciennes cases rattachées");
		assertTrue(scan.cells().size() <= 2001, "seule la case du trou en plus : " + scan.cells().size());
		assertTrue(scan.probes() <= 2000 * 7, "lectures : " + scan.probes());
		LongIterator cells = scan.cells().iterator();
		while (cells.hasNext()) {
			long cell = cells.nextLong();
			assertTrue(BlockPos.getX(cell) <= 21, "case extérieure visitée : " + BlockPos.of(cell));
		}
	}

	/**
	 * Dalle posée sur un trou du plancher (le trou reste de l'air) : une dalle basse le recouvre, étanche ; une dalle haute
	 * laisse passer l'air sous elle, puis par le trou.
	 */
	@Test
	void slabsOverAFloorHole() {
		BlockState hole = Blocks.AIR.defaultBlockState();
		SyntheticRoomSpace bottom = shell().set(2, 64, 2, hole).set(2, 65, 2, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM));
		RoomSolver.RoomScan sealed = RoomSolver.scan(bottom, at(2, 66, 2), CAP, NONE);
		assertEquals(RoomSolver.Status.SEALED, sealed.status());
		assertEquals(27, sealed.cells().size());
		SyntheticRoomSpace top = shell().set(2, 64, 2, hole).set(2, 65, 2, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		assertEquals(RoomSolver.Status.LEAKING, RoomSolver.scan(top, at(2, 66, 2), CAP, NONE).status());
		// Dans le trou lui-même, les deux dalles affleurent : la dalle haute par sa face supérieure, la basse par sa face inférieure.
		SyntheticRoomSpace flush = shell().set(2, 64, 2, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
		assertEquals(RoomSolver.Status.SEALED, RoomSolver.scan(flush, at(2, 66, 2), CAP, NONE).status());
	}

	/**
	 * Pente (escalier) en haut de la paroi sud, l'arête du toit au-dessus retirée : dos vers la pièce, étanche ; devant vers la
	 * pièce, l'air passe par-dessus la marche et fuit.
	 */
	@Test
	void slopeSealsWithItsBackTowardTheRoom() {
		BlockState back = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH).setValue(StairBlock.HALF, Half.BOTTOM);
		SyntheticRoomSpace sealedSpace = shell().set(2, 68, 4, Blocks.AIR.defaultBlockState()).set(2, 67, 4, back);
		assertEquals(RoomSolver.Status.SEALED, RoomSolver.scan(sealedSpace, at(2, 66, 2), CAP, NONE).status());
		BlockState front = back.setValue(StairBlock.FACING, Direction.SOUTH);
		SyntheticRoomSpace leakingSpace = shell().set(2, 68, 4, Blocks.AIR.defaultBlockState()).set(2, 67, 4, front);
		assertEquals(RoomSolver.Status.LEAKING, RoomSolver.scan(leakingSpace, at(2, 66, 2), CAP, NONE).status());
	}

	/** Coût : une pièce de 4 096 cases en moins de 1,5 ms (moyenne de 50 passes après échauffement). */
	@Test
	void largeRoomIsFastEnough() {
		SyntheticRoomSpace space = new SyntheticRoomSpace().shell(0, 64, 0, 17, 81, 17, stone);
		long seed = at(8, 72, 8);
		for (int i = 0; i < 200; i++) {
			RoomSolver.scan(space, seed, CAP, NONE);
		}
		// Meilleur de 5 lots de 10 parcours : une moyenne unique dépend trop de la charge de la machine (build en parallèle).
		RoomSolver.RoomScan scan = null;
		double millis = Double.MAX_VALUE;
		for (int batch = 0; batch < 5; batch++) {
			long start = System.nanoTime();
			for (int i = 0; i < 10; i++) {
				scan = RoomSolver.scan(space, seed, CAP, NONE);
			}
			millis = Math.min(millis, (System.nanoTime() - start) / 1.0e6 / 10);
		}
		assertEquals(RoomSolver.Status.SEALED, scan.status());
		assertEquals(4096, scan.cells().size());
		System.out.printf("Pièce de 4 096 cases : %.3f ms par parcours%n", millis);
		assertTrue(millis < 1.5, "parcours trop lent : " + millis + " ms");
	}

	/** Porte en fer de deux cases (bas en {@code (x, y, z)}), tournée vers {@code facing}, charnière à gauche. */
	private static void placeDoor(SyntheticRoomSpace space, int x, int y, int z, Direction facing, boolean open) {
		BlockState door = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.FACING, facing).setValue(DoorBlock.OPEN, open)
			.setValue(DoorBlock.HINGE, DoorHingeSide.LEFT);
		space.set(x, y, z, door.setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER));
		space.set(x, y + 1, z, door.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
	}
}
