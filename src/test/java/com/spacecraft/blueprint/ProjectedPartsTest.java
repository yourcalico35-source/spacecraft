package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.blueprint.ProjectionCompare.Report;
import com.spacecraft.blueprint.ProjectionCompare.Status;
import com.spacecraft.blueprint.ProjectionLayers.Mode;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.ship.math.AxisRotation;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Parties mobiles projetées (P9_DESIGN §9.12), logique pure : couches comptées au repos quelle que soit l'orientation de la tête, case de tête
 * jamais en conflit, partie en attente comptée dans ce qui reste. Le plan est la tour de {@link BlueprintPartsTest#tower} : rotor, grand
 * piston de deux cases, rotor.
 */
class ProjectedPartsTest {
	private static final BlockPos ORIGIN = new BlockPos(40, -20, 7);
	private static final ProjectionCompare.Rules RULES = new ProjectionCompare.Rules(BlockState::isAir,
		state -> !(state.getBlock() instanceof JointHeadBlock), state -> !state.isAir(), 100_000L);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlueprintTransform placement(BlueprintData plan, AxisRotation rotation) {
		return new BlueprintTransform(ORIGIN, rotation, plan.anchor());
	}

	/** Partie {@code index} dans la grille d'une tête en (9, 2, −4) dont les axes sont tournés de {@code head}. */
	private static ProjectedPlan onHead(BlueprintData plan, int index, BlueprintTransform main, AxisRotation head) {
		return new ProjectedPlan(plan, index, new BlueprintTransform(new BlockPos(9, 2, -4), head, plan.parts().get(index - 1).head()),
			plan.atRest(index, main));
	}

	@Test
	void layersAreCountedAtRestForEveryPlanAndHeadRotation() {
		BlueprintData plan = BlueprintPartsTest.tower();
		for (AxisRotation rotation : AxisRotation.ALL) {
			BlueprintTransform main = placement(plan, rotation);
			int lowest = Integer.MAX_VALUE;
			int highest = Integer.MIN_VALUE;
			for (int index = 0; index <= plan.parts().size(); index++) {
				BlockPos rest = plan.restOffset(index);
				int[] span = {Integer.MAX_VALUE, Integer.MIN_VALUE};
				plan.grid(index).forEachBlock((x, y, z, state) -> {
					int height = main.toGrid(x + rest.getX(), y + rest.getY(), z + rest.getZ()).getY();
					span[0] = Math.min(span[0], height);
					span[1] = Math.max(span[1], height);
				});
				lowest = Math.min(lowest, span[0]);
				highest = Math.max(highest, span[1]);
			}
			int count = highest - lowest + 1;
			int first = lowest;
			assertEquals(count, new ProjectedPlan(plan, main).layerCount(), "couches de tout le plan, rotation " + rotation);
			for (int index = 1; index <= plan.parts().size(); index++) {
				ProjectedPlan still = new ProjectedPlan(plan, index, plan.atRest(index, main), plan.atRest(index, main));
				for (AxisRotation head : AxisRotation.ALL) {
					String label = "partie " + index + ", rotation " + rotation + ", tête " + head;
					ProjectedPlan part = onHead(plan, index, main, head);
					assertEquals(count, part.layerCount(), label + " : même compte pour toutes les grilles");
					BlockPos rest = plan.restOffset(index);
					part.forEachCell((cell, content) -> {
						BlockPos planned = part.transform().toPlan(cell).offset(rest);
						assertEquals(main.toGrid(planned).getY() - first + 1, part.layerAt(cell), label + " : case " + planned.toShortString());
					});
					for (int layer = 1; layer <= count; layer++) {
						ProjectionLayers single = new ProjectionLayers(Mode.SINGLE, layer);
						assertEquals(shown(still, single), shown(part, single), label + " : mêmes blocs dans la couche " + layer);
					}
				}
			}
		}
	}

	/** Une partie en attente, montrée dans la grille d'un ancêtre à la tête tournée n'importe comment : à sa place au repos, à sa couche. */
	@Test
	void waitingPartRestsInTheGridOfItsAncestor() {
		BlueprintData plan = BlueprintPartsTest.tower();
		BlueprintTransform main = placement(plan, AxisRotation.byIndex(7));
		int shown = 0;
		for (int index = 1; index <= plan.parts().size(); index++) {
			ProjectedPlan still = new ProjectedPlan(plan, index, plan.atRest(index, main), plan.atRest(index, main));
			for (int ancestor = plan.parts().get(index - 1).parent(); ; ancestor = plan.parts().get(ancestor - 1).parent()) {
				BlockPos shift = plan.restOffset(index).subtract(plan.restOffset(ancestor));
				for (AxisRotation head : AxisRotation.ALL) {
					ProjectedPlan holder = ancestor == 0 ? new ProjectedPlan(plan, main) : onHead(plan, ancestor, main, head);
					ProjectedPlan waiting = holder.atRest(index);
					String label = "partie " + index + " dans la grille " + ancestor + ", tête " + head;
					waiting.forEachCell((cell, content) -> {
						BlockPos planned = waiting.transform().toPlan(cell);
						assertEquals(holder.transform().toGrid(planned.offset(shift)), cell, label);
						assertEquals(still.layerAt(still.transform().toGrid(planned)), waiting.layerAt(cell), label + " : couche");
						assertEquals(holder.project(content.planState()), content.projected(), label + " : même sens que son support");
					});
					shown++;
				}
				if (ancestor == 0) {
					break;
				}
			}
		}
		assertTrue(shown > plan.parts().size() * AxisRotation.ALL.size(), "préparation : au moins une partie portée par une autre");
	}

	/** Cases du plan montrées, dans le repère de la partie ; le piston de deux cases reste d'un seul tenant. */
	private static Set<BlockPos> shown(ProjectedPlan projection, ProjectionLayers layers) {
		ProjectionLayers.Filter filter = layers.filter(projection);
		Set<BlockPos> cells = new HashSet<>();
		projection.forEachCell((cell, content) -> {
			if (filter.cell(cell, content)) {
				cells.add(projection.transform().toPlan(cell));
			}
		});
		return cells;
	}

	@Test
	void planWithoutPartsKeepsItsLayers() {
		BlueprintData plan = BlueprintPartsTest.tower();
		BlueprintData alone = plan.withParts(List.of());
		assertSame(plan.grid(0), alone.grid(0), "grille principale partagée");
		assertEquals(alone.bounds(), alone.restBounds(), "boîte au repos : celle de la grille");
		for (AxisRotation rotation : AxisRotation.ALL) {
			ProjectedPlan projection = new ProjectedPlan(alone, placement(alone, rotation));
			assertEquals(ProjectionLayers.count(projection.gridBounds()), projection.layerCount(), "couches, rotation " + rotation);
		}
	}

	@Test
	void headCellIsNeverAConflict() {
		BlueprintData plan = BlueprintPartsTest.tower();
		ProjectedPlan part = onHead(plan, 1, placement(plan, AxisRotation.IDENTITY), AxisRotation.IDENTITY);
		Map<BlockPos, BlockState> grid = new HashMap<>();
		part.forEachCell((cell, content) -> grid.put(cell.immutable(), content.projected()));
		BlockPos head = part.transform().origin();
		assertTrue(part.cellAt(head).head(), "case de la tête");
		Map<BlockPos, Status> seen = new HashMap<>();
		for (int roll = 0; roll < 4; roll++) {
			grid.put(head, TestJoints.facing(TestJoints.ROTOR_HEAD, Direction.UP, roll));
			seen.clear();
			Report report = ProjectionCompare.compare(part, pos -> grid.getOrDefault(pos.immutable(), Blocks.AIR.defaultBlockState()), RULES,
				(cell, content, status) -> seen.put(cell.immutable(), status));
			assertEquals(Status.BUILT, seen.get(head), "tête rattachée au roulis " + roll);
			assertTrue(report.complete() && report.conflicts() == 0, "roulis " + roll + " : " + report);
		}
		grid.put(head, Blocks.AIR.defaultBlockState());
		assertEquals(Status.WELD, ProjectionCompare.status(part.cellAt(head), head, pos -> grid.getOrDefault(pos.immutable(),
			Blocks.AIR.defaultBlockState()), RULES), "pas de tête : à finir, jamais posable");
		assertEquals(Status.UNKNOWN, ProjectionCompare.status(part.cellAt(head), head, pos -> null, RULES), "pas chargée");
	}

	@Test
	void waitingPartsCountInWhatIsLeft() {
		BlueprintData plan = BlueprintPartsTest.tower();
		BlueprintTransform main = placement(plan, AxisRotation.IDENTITY);
		Report total = Report.unread(plan.blockCount());
		assertFalse(total.complete(), "rien de lu");
		for (int index = 1; index <= plan.parts().size(); index++) {
			BlueprintTransform rest = plan.atRest(index, main);
			int[] waiting = {0};
			// Le fer joue le bloc vanilla : il reste indicatif, avant comme après l'arrivée de la tête.
			Report report = ProjectionCompare.waiting(new ProjectedPlan(plan, index, rest, rest), state -> !state.is(Blocks.IRON_BLOCK),
				(cell, content, status) -> {
					assertEquals(content.head() || !content.planState().is(Blocks.IRON_BLOCK) ? Status.WAITING : Status.INDICATIVE, status);
					waiting[0] += status == Status.WAITING ? 1 : 0;
				});
			assertTrue(waiting[0] > 0 && waiting[0] < plan.grid(index).blockCount(), "les deux sortes de cases");
			assertEquals(waiting[0], report.waiting());
			assertEquals(waiting[0], report.remaining(), "compté dans ce qui reste");
			assertEquals(plan.grid(index).blockCount() - waiting[0], report.indicative());
			assertEquals(1, report.waitingParts());
			assertFalse(report.complete());
			total = total.plus(report);
		}
		assertEquals(plan.totalBlockCount(), total.total(), "tout le plan");
		assertEquals(plan.parts().size(), total.waitingParts());
		assertFalse(Status.WAITING.displayed(), "dessinée à part, en gris");
	}

	@Test
	void onlyTheHeadOfThePartIsMarked() {
		BlueprintData plan = BlueprintPartsTest.tower();
		BlueprintTransform main = placement(plan, AxisRotation.byIndex(5));
		new ProjectedPlan(plan, main).forEachCell((cell, content) -> assertFalse(content.head(), "grille principale : aucune tête"));
		for (int index = 1; index <= plan.parts().size(); index++) {
			ProjectedPlan part = onHead(plan, index, main, AxisRotation.byIndex(11));
			int[] heads = {0};
			part.forEachCell((cell, content) -> {
				assertEquals(content.head(), part.cellAt(cell).head());
				if (content.head()) {
					heads[0]++;
					assertTrue(content.planState().getBlock() instanceof JointHeadBlock && cell.equals(part.transform().origin()));
				}
			});
			assertEquals(1, heads[0], "partie " + index);
		}
	}
}
