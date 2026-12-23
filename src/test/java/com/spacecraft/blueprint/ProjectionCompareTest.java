package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ObserverBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Comparaison plan ↔ réalité (P9_DESIGN §9.4) sur une grille fictive : cases construites, à construire (avec ou sans appui),
 * indicatives, en conflit (autre bloc, autre orientation), non tournables, non chargées ; blocs en trop (et volume de
 * recherche) ; bilan « restants ». Le fer figure un bloc constructible, l'or un bloc vanilla.
 */
class ProjectionCompareTest {
	private static final BlockState IRON = Blocks.IRON_BLOCK.defaultBlockState();
	private static final BlockState GOLD = Blocks.GOLD_BLOCK.defaultBlockState();

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Grille fictive : cases posées, air ailleurs, cases « non chargées ». */
	private static final class FakeGrid implements ProjectionCompare.Reader {
		final Map<BlockPos, BlockState> blocks = new HashMap<>();
		final Set<BlockPos> unloaded = new HashSet<>();

		@Override
		public @Nullable BlockState get(BlockPos pos) {
			return unloaded.contains(pos) ? null : blocks.getOrDefault(pos.immutable(), Blocks.AIR.defaultBlockState());
		}
	}

	private static ProjectionCompare.Rules rules(long maxScan) {
		// « Constructible » : tout sauf l'or (bloc vanilla indicatif) ; en trop : tout bloc.
		return new ProjectionCompare.Rules(BlockState::isAir, state -> !state.is(Blocks.GOLD_BLOCK), state -> !state.isAir(), maxScan);
	}

	private static BlockState observer(Direction facing) {
		return Blocks.OBSERVER.defaultBlockState().setValue(ObserverBlock.FACING, facing);
	}

	/** Ligne de 6 blocs en x (fer, sauf observateur en 4 et or en 5), projetée telle quelle en (100, 64, 0). */
	private static ProjectedPlan line(AxisRotation rotation) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 4; x++) {
			storage.setBlockState(new BlockPos(x, 0, 0), IRON);
		}
		storage.setBlockState(new BlockPos(4, 0, 0), observer(Direction.EAST));
		storage.setBlockState(new BlockPos(5, 0, 0), GOLD);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "ligne", null, "", 0L, storage, state -> false);
		return new ProjectedPlan(plan, new BlueprintTransform(new BlockPos(100, 64, 0), rotation, new BlockPos(0, 0, 0)));
	}

	@Test
	void statusesOfEveryKind() {
		ProjectedPlan projection = line(AxisRotation.IDENTITY);
		FakeGrid grid = new FakeGrid();
		BlockPos origin = new BlockPos(100, 64, 0);
		grid.blocks.put(origin, IRON);                                    // construite
		grid.blocks.put(origin.east(2), GOLD);                            // conflit : autre bloc
		grid.blocks.put(origin.east(4), observer(Direction.WEST));        // conflit : mauvaise orientation
		grid.blocks.put(origin.east(10), IRON);                           // hors de la boîte : ignoré
		Map<BlockPos, ProjectionCompare.Status> seen = new HashMap<>();
		ProjectionCompare.Report report = ProjectionCompare.compare(projection, grid, rules(1_000), new ProjectionCompare.Visitor() {
			@Override
			public void cell(BlockPos gridPos, ProjectedPlan.Cell cell, ProjectionCompare.Status status) {
				seen.put(gridPos.immutable(), status);
			}
		});
		assertEquals(ProjectionCompare.Status.BUILT, seen.get(origin));
		assertEquals(ProjectionCompare.Status.MISSING, seen.get(origin.east(1)), "appui : le bloc construit voisin");
		assertEquals(ProjectionCompare.Status.CONFLICT, seen.get(origin.east(2)));
		assertEquals(ProjectionCompare.Status.MISSING, seen.get(origin.east(3)), "appui : le bloc en conflit voisin (case occupée)");
		assertEquals(ProjectionCompare.Status.CONFLICT, seen.get(origin.east(4)), "orientation différente");
		assertEquals(ProjectionCompare.Status.INDICATIVE, seen.get(origin.east(5)), "bloc vanilla : indicatif");
		assertEquals(6, report.total());
		assertEquals(1, report.built());
		assertEquals(2, report.missing());
		assertEquals(2, report.conflicts());
		assertEquals(1, report.indicative());
		assertEquals(4, report.remaining(), "à construire + conflits (l'indicatif n'est pas compté)");
		assertFalse(report.complete());
	}

	@Test
	void floatingUntilSupportedThenComplete() {
		ProjectedPlan projection = line(AxisRotation.IDENTITY);
		FakeGrid grid = new FakeGrid();
		ProjectionCompare.Report empty = ProjectionCompare.compare(projection, grid, rules(1_000), null);
		assertEquals(5, empty.floating(), "rien autour : aucun appui");
		assertEquals(0, empty.missing());
		// Un seul bloc d'appui sous la première case : elle devient posable, ses voisines attendent.
		BlockPos origin = new BlockPos(100, 64, 0);
		grid.blocks.put(origin.below(), Blocks.STONE.defaultBlockState());
		ProjectionCompare.Report supported = ProjectionCompare.compare(projection, grid, rules(0), null);
		assertEquals(1, supported.missing());
		assertEquals(4, supported.floating());
		assertFalse(supported.extrasCounted(), "volume de recherche nul : blocs en trop non cherchés");
		// Tout construit : achevé (l'or reste indicatif).
		for (int x = 0; x < 4; x++) {
			grid.blocks.put(origin.east(x), IRON);
		}
		grid.blocks.put(origin.east(4), observer(Direction.EAST).setValue(ObserverBlock.POWERED, true));
		ProjectionCompare.Report done = ProjectionCompare.compare(projection, grid, rules(0), null);
		assertEquals(5, done.built());
		assertTrue(done.complete(), "achevé malgré l'or indicatif et l'observateur alimenté");
	}

	@Test
	void extrasAreCountedInsideTheBoxOnly() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), IRON);
		storage.setBlockState(new BlockPos(2, 2, 2), IRON);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "creux", null, "", 0L, storage, state -> false);
		ProjectedPlan projection = new ProjectedPlan(plan, new BlueprintTransform(BlockPos.ZERO, AxisRotation.IDENTITY, BlockPos.ZERO));
		FakeGrid grid = new FakeGrid();
		grid.blocks.put(new BlockPos(1, 1, 1), GOLD);          // en trop (dans la boîte, hors plan)
		grid.blocks.put(new BlockPos(0, 0, 0), IRON);          // construit : pas en trop
		grid.blocks.put(new BlockPos(5, 5, 5), GOLD);          // hors boîte
		List<BlockPos> extras = new ArrayList<>();
		ProjectionCompare.Report report = ProjectionCompare.compare(projection, grid, rules(27), new ProjectionCompare.Visitor() {
			@Override
			public void cell(BlockPos gridPos, ProjectedPlan.Cell cell, ProjectionCompare.Status status) {
			}

			@Override
			public void extra(BlockPos gridPos, BlockState real) {
				extras.add(gridPos);
			}
		});
		assertTrue(report.extrasCounted());
		assertEquals(1, report.extras());
		assertEquals(List.of(new BlockPos(1, 1, 1)), extras);
		assertFalse(ProjectionCompare.compare(projection, grid, rules(26), null).extrasCounted(), "boîte de 27 cases > 26");
	}

	@Test
	void unrotatableAndUnloadedCells() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.FACING, Direction.NORTH));
		storage.setBlockState(new BlockPos(1, 0, 0), IRON);
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "escalier", null, "", 0L, storage, state -> false);
		AxisRotation tilt = BlueprintTransform.align(Direction.NORTH, Direction.UP);
		ProjectedPlan projection = new ProjectedPlan(plan, new BlueprintTransform(new BlockPos(0, 64, 0), tilt, BlockPos.ZERO));
		FakeGrid grid = new FakeGrid();
		BlockPos ironCell = projection.transform().toGrid(new BlockPos(1, 0, 0));
		grid.unloaded.add(ironCell);
		ProjectionCompare.Report report = ProjectionCompare.compare(projection, grid, rules(0), null);
		assertEquals(1, report.unrotatable(), "escalier basculé : non tournable");
		assertEquals(1, report.unknown(), "case non chargée");
		assertFalse(report.complete());
		ProjectedPlan.Cell cell = projection.cellAt(new BlockPos(0, 64, 0));
		assertTrue(cell != null && !cell.rotatable());
	}
}
