package com.spacecraft.ship.assembly;

import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Morceau gardé dans l'entité à la scission ({@code ShipSplitter#compareForKeeping}) : la plus grande composante ; à égalité, celle de
 * la première passe d'une scission étalée (revue du lot D de l'audit du 2026-12-05 : le pilote peut changer de poste entre deux
 * passes), puis celle du poste du pilote, puis la plus petite position.
 */
class KeptPieceTest {
	private static LongOpenHashSet piece(BlockPos... positions) {
		LongOpenHashSet set = new LongOpenHashSet();
		for (BlockPos pos : positions) {
			set.add(pos.asLong());
		}
		return set;
	}

	private static final LongOpenHashSet A = piece(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0));
	private static final LongOpenHashSet B = piece(new BlockPos(10, 0, 0), new BlockPos(11, 0, 0));
	private static final long PILOT_IN_A = new BlockPos(1, 0, 0).asLong();
	private static final long ANCHOR_IN_B = new BlockPos(10, 0, 0).asLong();

	@Test
	void largerPieceAlwaysStays() {
		LongOpenHashSet bigger = piece(new BlockPos(20, 0, 0), new BlockPos(21, 0, 0), new BlockPos(22, 0, 0));
		assertTrue(ShipSplitter.compareForKeeping(bigger, A, PILOT_IN_A, true, PILOT_IN_A) < 0, "taille d'abord, ancre comprise");
	}

	@Test
	void pilotBreaksTiesWithoutAnchor() {
		assertTrue(ShipSplitter.compareForKeeping(A, B, ShipSplitter.NO_ANCHOR, true, PILOT_IN_A) < 0, "poste du pilote");
		assertTrue(ShipSplitter.compareForKeeping(B, A, ShipSplitter.NO_ANCHOR, false, 0L) > 0, "sans pilote : plus petite position");
	}

	@Test
	void firstPassAnchorWinsOverAPilotWhoMoved() {
		assertTrue(ShipSplitter.compareForKeeping(B, A, ANCHOR_IN_B, true, PILOT_IN_A) < 0, "morceau gardé à la première passe");
		assertTrue(ShipSplitter.compareForKeeping(A, B, ANCHOR_IN_B, true, PILOT_IN_A) > 0, "même réponse dans l'autre sens");
	}
}
