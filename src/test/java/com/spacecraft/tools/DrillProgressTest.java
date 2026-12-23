package com.spacecraft.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/**
 * Avancement d'une foreuse ({@link DrillProgress}) avec la borne de blocs cassés par tick (2026-12-16) : les blocs de dureté
 * nulle (herbes, fleurs) ne coûtent rien au débit, la borne les répartit sur plusieurs ticks sans en perdre ; l'excédent de
 * budget passe au bloc suivant ; un bloc retenu (cargo plein) reste foré ; un refus remet l'avancement à zéro.
 */
class DrillProgressTest {
	private static List<BlockPos> row(int size) {
		List<BlockPos> cells = new ArrayList<>();
		for (int i = 0; i < size; i++) {
			cells.add(new BlockPos(i, 0, 1));
		}
		return cells;
	}

	@Test
	void zeroHardnessBlocksAreCappedPerTick() {
		List<BlockPos> grass = row(18);
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress progress = new DrillProgress();
		List<Integer> perTick = new ArrayList<>();
		for (int tick = 0; tick < 10 && broken.size() < grass.size(); tick++) {
			List<BlockPos> remaining = grass.stream().filter(pos -> !broken.contains(pos)).toList();
			DrillProgress.Step step = progress.advance(remaining, pos -> 0.0, 0.8, 8, pos -> {
				broken.add(pos);
				return DrillProgress.Outcome.BROKEN;
			});
			perTick.add(step.broken());
			assertFalse(step.blocked());
		}
		assertEquals(List.of(8, 8, 2), perTick, "au plus 8 par tick");
		assertEquals(grass, broken, "tout est miné, dans l'ordre, rien de perdu");
		// Sans borne (ancienne signature), tout part en un tick.
		List<BlockPos> unbounded = new ArrayList<>();
		new DrillProgress().advance(grass, pos -> 0.0, 0.8, pos -> {
			unbounded.add(pos);
			return DrillProgress.Outcome.BROKEN;
		});
		assertEquals(18, unbounded.size());
	}

	@Test
	void budgetCarriesToTheNextBlock() {
		BlockPos a = new BlockPos(0, 0, 1);
		BlockPos b = new BlockPos(0, 0, 2);
		DrillProgress progress = new DrillProgress();
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress.Breaker breaker = pos -> {
			broken.add(pos);
			return DrillProgress.Outcome.BROKEN;
		};
		DrillProgress.Step step = progress.advance(List.of(a, b), pos -> 1.0, 1.5, 8, breaker);
		assertEquals(1, step.broken());
		assertEquals(List.of(a), broken);
		assertEquals(b, progress.current(), "b entamé avec l'excédent");
		assertEquals(0.5, progress.done(), 1.0e-12);
		step = progress.advance(List.of(b), pos -> 1.0, 1.5, 8, breaker);
		assertEquals(List.of(a, b), broken);
		assertNull(progress.current());
		// Borne atteinte : le budget restant est perdu, rien n'est entamé.
		DrillProgress capped = new DrillProgress();
		step = capped.advance(List.of(a, b), pos -> 0.5, 1.5, 1, pos -> DrillProgress.Outcome.BROKEN);
		assertEquals(1, step.broken());
		assertNull(capped.current(), "budget restant perdu à la borne");
	}

	@Test
	void blockedStopsAndKeepsTheBlockDrilled() {
		BlockPos a = new BlockPos(0, 0, 1);
		BlockPos b = new BlockPos(0, 0, 2);
		DrillProgress progress = new DrillProgress();
		boolean[] room = {false};
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress.Breaker breaker = pos -> {
			if (!room[0]) {
				return DrillProgress.Outcome.BLOCKED;
			}
			broken.add(pos);
			return DrillProgress.Outcome.BROKEN;
		};
		DrillProgress.Step step = progress.advance(List.of(a, b), pos -> 50.0, 60.0, 8, breaker);
		assertTrue(step.blocked(), "cargo plein");
		assertEquals(a, progress.current());
		assertEquals(50.0, progress.done(), 1.0e-12, "obsidienne entièrement forée, retenue");
		room[0] = true;
		step = progress.advance(List.of(a, b), pos -> 50.0, 1.0, 8, breaker);
		assertFalse(step.blocked());
		assertEquals(List.of(a), broken, "cassée sans nouveau budget dès que la place revient");
	}

	@Test
	void refusedResetsProgress() {
		BlockPos a = new BlockPos(0, 0, 1);
		BlockPos b = new BlockPos(0, 0, 2);
		DrillProgress progress = new DrillProgress();
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress.Step step = progress.advance(List.of(a, b), pos -> 0.5, 0.8, 8, pos -> {
			if (pos.equals(a)) {
				return DrillProgress.Outcome.REFUSED;
			}
			broken.add(pos);
			return DrillProgress.Outcome.BROKEN;
		});
		assertEquals(0, step.broken(), "a refusé, b entamé avec le reste");
		assertEquals(b, progress.current());
		assertEquals(0.3, progress.done(), 1.0e-9, "le budget de a est perdu");
		assertTrue(broken.isEmpty());
	}
}
