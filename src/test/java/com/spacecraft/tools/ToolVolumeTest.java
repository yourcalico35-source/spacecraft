package com.spacecraft.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Volume et ordonnancement des outils de vaisseau (P9_DESIGN §7.1, §7.2, étape L3.1/L3.2) : sphère de rayon 1,5 centrée
 * 1,5 bloc devant le centre du bloc (soudeuse, meuleuse), cases retenues par leur centre (strictement dans la sphère), ordre du
 * plus proche de la face avant ; zone de la foreuse (2026-10-28) : boîte de 3 × 3 × 2 devant la face avant, exactement 18
 * cases pour une tête alignée sur les axes à toute position, cases du monde dont le centre est dedans pour une tête tournée,
 * tunnel balayé sans trou à 45° ; avancement de la foreuse (temps déterministe {@code ⌈Σ dureté / débit⌉}, excédent reporté,
 * bloc entamé prioritaire, arrêt sur un bloc sans place sans perte de travail, refus).
 */
class ToolVolumeTest {
	private static final double RADIUS = 1.5;
	private static final double FORWARD = 1.0;
	/** Zone de la foreuse : demi-côté et profondeur ({@code BlockDefinitions.SHIP_DRILL} : rayon 1,5, avance 1,0). */
	private static final double HALF_WIDTH = 1.5;
	private static final double DEPTH = 2.0;

	@Test
	void sphereSitsInFrontOfEveryFace() {
		BlockPos tool = new BlockPos(10, 64, -3);
		for (Direction facing : Direction.values()) {
			Vec3 center = ToolVolume.center(tool, facing, FORWARD);
			Vec3 expected = Vec3.atCenterOf(tool).add(facing.getStepX() * 1.5, facing.getStepY() * 1.5, facing.getStepZ() * 1.5);
			assertTrue(center.distanceTo(expected) < 1.0e-12, facing + " : " + center);
			assertTrue(ToolVolume.front(tool, facing).distanceTo(Vec3.atCenterOf(tool).add(facing.getUnitVec3().scale(0.5))) < 1.0e-12);
			List<BlockPos> cells = ToolVolume.cells(center, RADIUS);
			assertEquals(10, cells.size(), facing + " : deux couches en croix de 5 cases");
			assertFalse(cells.contains(tool), "jamais l'outil lui-même (centre à exactement 1,5)");
			for (BlockPos cell : cells) {
				int along = (cell.getX() - tool.getX()) * facing.getStepX() + (cell.getY() - tool.getY()) * facing.getStepY()
					+ (cell.getZ() - tool.getZ()) * facing.getStepZ();
				assertTrue(along == 1 || along == 2, facing + " : couche " + along + " pour " + cell);
			}
		}
	}

	@Test
	void cellsAreThoseWhoseCenterIsStrictlyInside() {
		Vec3 center = new Vec3(0.3, -2.7, 5.1);
		Set<BlockPos> cells = new HashSet<>(ToolVolume.cells(center, RADIUS));
		for (int x = -4; x <= 4; x++) {
			for (int y = -7; y <= 2; y++) {
				for (int z = 1; z <= 9; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					boolean inside = Vec3.atCenterOf(pos).distanceToSqr(center) < RADIUS * RADIUS;
					assertEquals(inside, cells.contains(pos), pos.toShortString());
				}
			}
		}
	}

	/** Ordre : la case juste devant, ses quatre voisines latérales, puis la couche suivante ; égalités par position. */
	@Test
	void orderStartsAtTheFrontFace() {
		BlockPos tool = BlockPos.ZERO;
		List<BlockPos> ordered = ToolVolume.orderedCells(ToolVolume.center(tool, Direction.NORTH, FORWARD), RADIUS,
			ToolVolume.front(tool, Direction.NORTH));
		assertEquals(new BlockPos(0, 0, -1), ordered.get(0));
		for (int i = 1; i <= 4; i++) {
			assertEquals(-1, ordered.get(i).getZ(), "voisines de la première couche : " + ordered);
		}
		assertEquals(new BlockPos(0, 0, -2), ordered.get(5));
		List<BlockPos> again = ToolVolume.orderedCells(ToolVolume.center(tool, Direction.NORTH, FORWARD), RADIUS,
			ToolVolume.front(tool, Direction.NORTH));
		assertEquals(ordered, again, "ordre déterministe");
	}

	// --- Zone de la foreuse (3 × 3) ----------------------------------------------------------------------------------

	/** Rotation (quaternion) d'une direction. */
	private static UnaryOperator<Vec3> rotation(Quaterniond rotation) {
		return v -> {
			Vector3d r = rotation.transform(new Vector3d(v.x, v.y, v.z));
			return new Vec3(r.x, r.y, r.z);
		};
	}

	/** Pose d'un point : rotation autour de {@code pivot}, puis décalage de {@code shift}. */
	private static UnaryOperator<Vec3> pose(Quaterniond rotation, Vec3 pivot, Vec3 shift) {
		UnaryOperator<Vec3> rotate = rotation(rotation);
		return v -> rotate.apply(v.subtract(pivot)).add(pivot).add(shift);
	}

	/** Composantes (le long de l'axe, en travers, au-dessus) de {@code point} dans le repère de la boîte. */
	private static double[] local(ToolVolume.DrillBox box, Vec3 point) {
		Vec3 d = point.subtract(box.front());
		return new double[] {d.dot(box.axis()), d.dot(box.side()), d.dot(box.up())};
	}

	/** Chaque face : deux couches de 3 × 3 cases, coins compris, jamais l'outil ; centre de la boîte = centre de l'ancienne sphère. */
	@Test
	void drillBoxIsThreeByThreeInFrontOfEveryFace() {
		BlockPos tool = new BlockPos(10, 64, -3);
		for (Direction facing : Direction.values()) {
			ToolVolume.DrillBox box = ToolVolume.drillBox(tool, facing, HALF_WIDTH, DEPTH);
			assertTrue(box.center().distanceTo(ToolVolume.center(tool, facing, FORWARD)) < 1.0e-12, facing + " : centre " + box.center());
			List<BlockPos> cells = box.cells();
			assertEquals(18, cells.size(), facing + " : deux couches de 3 × 3");
			assertEquals(18, new HashSet<>(cells).size(), facing + " : sans doublon");
			assertFalse(cells.contains(tool), facing + " : jamais l'outil lui-même");
			Set<String> seen = new HashSet<>();
			for (BlockPos cell : cells) {
				BlockPos d = cell.subtract(tool);
				int along = d.getX() * facing.getStepX() + d.getY() * facing.getStepY() + d.getZ() * facing.getStepZ();
				assertTrue(along == 1 || along == 2, facing + " : couche " + along + " pour " + cell);
				BlockPos across = d.offset(-along * facing.getStepX(), -along * facing.getStepY(), -along * facing.getStepZ());
				assertTrue(Math.abs(across.getX()) <= 1 && Math.abs(across.getY()) <= 1 && Math.abs(across.getZ()) <= 1,
					facing + " : hors du carré " + cell);
				seen.add(along + ":" + across.toShortString());
			}
			assertEquals(18, seen.size(), facing + " : les 9 cases de chaque couche");
		}
	}

	/**
	 * Ordre de forage d'une tête alignée : première tranche (coins, bords, centre en dernier), puis la seconde de même ; une
	 * tête inclinée fore d'abord une case proche de la face avant loin de l'axe, avant la case du chemin un peu plus loin.
	 */
	@Test
	void drillOrderGoesSliceBySliceCenterLast() {
		BlockPos tool = new BlockPos(4, 10, -6);
		for (Direction facing : Direction.values()) {
			ToolVolume.DrillBox box = ToolVolume.drillBox(tool, facing, HALF_WIDTH, DEPTH);
			List<BlockPos> ordered = new ArrayList<>(box.cells());
			ordered.sort(box.order());
			for (int i = 0; i < ordered.size(); i++) {
				BlockPos d = ordered.get(i).subtract(tool);
				int along = d.getX() * facing.getStepX() + d.getY() * facing.getStepY() + d.getZ() * facing.getStepZ();
				BlockPos across = d.offset(-along * facing.getStepX(), -along * facing.getStepY(), -along * facing.getStepZ());
				int ring = Math.abs(across.getX()) + Math.abs(across.getY()) + Math.abs(across.getZ());
				int slot = i % 9;
				assertEquals(i < 9 ? 1 : 2, along, facing + " : tranche de la case " + i + " " + ordered);
				assertEquals(slot < 4 ? 2 : slot < 8 ? 1 : 0, ring, facing + " : coins, bords puis centre (case " + i + ") " + ordered);
			}
			List<BlockPos> again = new ArrayList<>(box.cells());
			Collections.reverse(again);
			again.sort(box.order());
			assertEquals(ordered, again, facing + " : ordre déterministe");
		}
		Quaterniond tilt = new Quaterniond().rotateZ(Math.PI / 4.0);
		ToolVolume.DrillBox tilted = ToolVolume.drillBox(BlockPos.ZERO, Direction.EAST, HALF_WIDTH, DEPTH)
			.transformed(pose(tilt, Vec3.atCenterOf(BlockPos.ZERO), Vec3.ZERO), rotation(tilt));
		List<BlockPos> cells = new ArrayList<>(tilted.cells());
		cells.sort(tilted.order());
		double[] first = local(tilted, Vec3.atCenterOf(cells.getFirst()));
		double[] last = local(tilted, Vec3.atCenterOf(cells.getLast()));
		assertTrue(first[0] < 1.0 && Math.hypot(first[1], first[2]) > 1.0, "incliné : d'abord une case de bord près de la face " + cells);
		assertTrue(last[0] > 1.0 && Math.hypot(last[1], last[2]) < 1.0, "incliné : en dernier une case du chemin, loin devant " + cells);
	}

	/**
	 * Tête alignée sur les axes du monde mais décalée d'une fraction de bloc (vaisseau libre) ou tournée d'un quart de tour :
	 * toujours 3 × 3 × 2 cases, y compris pile sur les bornes (décalage d'un demi-bloc).
	 */
	@Test
	void alignedDrillBoxKeepsEighteenCellsAtAnyOffset() {
		Random random = new Random(26L);
		BlockPos tool = new BlockPos(-7, 70, 12);
		Vec3 pivot = Vec3.atCenterOf(tool);
		List<Vec3> shifts = new ArrayList<>(List.of(Vec3.ZERO, new Vec3(0.5, 0.5, 0.5), new Vec3(-0.5, 0.0, 0.5), new Vec3(0.25, -0.5, 0.75)));
		for (int i = 0; i < 40; i++) {
			shifts.add(new Vec3(random.nextDouble() * 4.0 - 2.0, random.nextDouble() * 4.0 - 2.0, random.nextDouble() * 4.0 - 2.0));
		}
		for (int quarter = 0; quarter < 4; quarter++) {
			Quaterniond yaw = new Quaterniond().rotateY(quarter * Math.PI / 2.0);
			for (Direction facing : Direction.values()) {
				for (Vec3 shift : shifts) {
					ToolVolume.DrillBox box = ToolVolume.drillBox(tool, facing, HALF_WIDTH, DEPTH).transformed(pose(yaw, pivot, shift), rotation(yaw));
					assertEquals(18, box.cells().size(), facing + " tourné de " + quarter + " quart(s), décalé de " + shift);
				}
			}
		}
	}

	/** Orientation quelconque : {@link ToolVolume.DrillBox#cells} = cases dont le centre est dans la boîte, rien d'oublié. */
	@Test
	void tiltedDrillBoxCellsAreThoseWhoseCenterIsInside() {
		Random random = new Random(45L);
		BlockPos tool = new BlockPos(3, -20, 8);
		Vec3 pivot = Vec3.atCenterOf(tool);
		for (int i = 0; i < 60; i++) {
			Quaterniond rotation = new Quaterniond().rotateYXZ(random.nextDouble() * 6.3, random.nextDouble() * 6.3, random.nextDouble() * 6.3);
			Vec3 shift = new Vec3(random.nextDouble(), random.nextDouble(), random.nextDouble());
			ToolVolume.DrillBox box = ToolVolume.drillBox(tool, Direction.values()[i % 6], HALF_WIDTH, DEPTH)
				.transformed(pose(rotation, pivot, shift), rotation(rotation));
			Set<BlockPos> cells = new HashSet<>(box.cells());
			for (BlockPos pos : BlockPos.betweenClosed(tool.offset(-5, -5, -5), tool.offset(5, 5, 5))) {
				Vec3 center = Vec3.atCenterOf(pos);
				double[] l = local(box, center);
				boolean inside = l[0] >= 0.0 && l[0] < DEPTH && l[1] >= -HALF_WIDTH && l[1] < HALF_WIDTH && l[2] >= -HALF_WIDTH && l[2] < HALF_WIDTH;
				assertEquals(box.contains(center), cells.contains(pos), "rotation " + i + " : " + pos.toShortString());
				assertEquals(inside, cells.contains(pos), "rotation " + i + ", repère local : " + pos.toShortString());
			}
			// Volume 18 : une boîte tournée prend une vingtaine de cases, jamais une poignée ni le double.
			assertTrue(cells.size() >= 10 && cells.size() <= 30, "rotation " + i + " : " + cells.size() + " cases");
		}
	}

	/**
	 * Tunnel d'une tête tournée de 45° en lacet, inclinée de 45°, les deux, ou quelconque, qui avance de 0,1 bloc par pas sur
	 * 6 blocs : l'union des zones contient toute case dont le centre est dans le prisme balayé (aucun trou) et aucune case dont
	 * le centre est à plus de 1,5 bloc de l'axe (rien hors du carré).
	 */
	@Test
	void tiltedTunnelHasNoHoles() {
		BlockPos tool = BlockPos.ZERO;
		Vec3 pivot = Vec3.atCenterOf(tool);
		List<Quaterniond> rotations = List.of(new Quaterniond().rotateY(Math.PI / 4.0), new Quaterniond().rotateZ(Math.PI / 4.0),
			new Quaterniond().rotateY(Math.PI / 4.0).rotateZ(Math.PI / 4.0), new Quaterniond().rotateYXZ(0.4, 1.1, -0.7));
		double length = 6.0;
		double step = 0.1;
		for (Quaterniond rotation : rotations) {
			ToolVolume.DrillBox start = ToolVolume.drillBox(tool, Direction.EAST, HALF_WIDTH, DEPTH).transformed(pose(rotation, pivot, Vec3.ZERO),
				rotation(rotation));
			Set<BlockPos> tunnel = new HashSet<>();
			for (int i = 0; i * step <= length + 1.0e-9; i++) {
				Vec3 shift = start.axis().scale(i * step);
				tunnel.addAll(ToolVolume.drillBox(tool, Direction.EAST, HALF_WIDTH, DEPTH).transformed(pose(rotation, pivot, shift), rotation(rotation))
					.cells());
			}
			int surelyInside = 0;
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(-10, -10, -10), new BlockPos(10, 10, 10))) {
				double[] l = local(start, Vec3.atCenterOf(pos));
				boolean surely = l[0] > 0.01 && l[0] < length + DEPTH - 0.01 && Math.abs(l[1]) < HALF_WIDTH - 0.01 && Math.abs(l[2]) < HALF_WIDTH - 0.01;
				boolean outside = l[0] < -0.01 || l[0] > length + DEPTH + 0.01 || Math.abs(l[1]) > HALF_WIDTH + 0.01 || Math.abs(l[2]) > HALF_WIDTH + 0.01;
				if (surely) {
					surelyInside++;
					assertTrue(tunnel.contains(pos), rotation + " : trou en " + pos.toShortString());
				} else if (outside) {
					assertFalse(tunnel.contains(pos), rotation + " : hors du tunnel " + pos.toShortString());
				}
			}
			// Volume balayé 3 × 3 × 8 = 72 : autant de cases, à quelques bords près.
			assertTrue(surelyInside >= 55 && tunnel.size() <= 90, rotation + " : " + surelyInside + " cases sûres, " + tunnel.size() + " forées");
		}
	}

	/** Pierre (1,5), deepslate (3), glace (0,5), pierre : 6,5 de dureté à 1,2 par tick → 6 ticks, rien de perdu. */
	@Test
	void drillTimeIsTheSumOfHardnessOverTheRate() {
		List<BlockPos> blocks = List.of(new BlockPos(0, 0, 1), new BlockPos(0, 0, 2), new BlockPos(1, 0, 1), new BlockPos(0, 1, 1));
		Map<BlockPos, Double> hardness = new HashMap<>(Map.of(blocks.get(0), 1.5, blocks.get(1), 3.0, blocks.get(2), 0.5, blocks.get(3), 1.5));
		DrillProgress progress = new DrillProgress();
		List<BlockPos> broken = new ArrayList<>();
		int ticks = 0;
		while (broken.size() < blocks.size() && ticks < 100) {
			List<BlockPos> remaining = blocks.stream().filter(pos -> !broken.contains(pos)).toList();
			progress.advance(remaining, hardness::get, 1.2, pos -> {
				broken.add(pos);
				return DrillProgress.Outcome.BROKEN;
			});
			ticks++;
		}
		assertEquals(6, ticks, "⌈6,5 / 1,2⌉ ticks");
		assertEquals(blocks, broken, "dans l'ordre donné");
		assertNull(progress.current());
	}

	/**
	 * Bloc entièrement foré mais sans place pour son butin : arrêt sans dépenser le budget suivant ; dès que la place revient,
	 * il est cassé sans nouveau budget et le reste du tick passe au suivant.
	 */
	@Test
	void blockedBlockKeepsItsProgress() {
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
		DrillProgress.Step step = progress.advance(List.of(a, b), pos -> 1.0, 1.2, breaker);
		assertTrue(step.blocked());
		assertEquals(a, progress.current());
		assertEquals(1.0, progress.done(), 1.0e-12, "entièrement foré");
		for (int i = 0; i < 5; i++) {
			assertTrue(progress.advance(List.of(a, b), pos -> 1.0, 1.2, breaker).blocked(), "toujours sans place");
		}
		assertTrue(broken.isEmpty());
		room[0] = true;
		step = progress.advance(List.of(a, b), pos -> 1.0, 1.2, breaker);
		assertFalse(step.blocked());
		assertEquals(List.of(a, b), broken, "a cassé sans budget, b avec le tick entier");
	}

	/** Un vaisseau qui avance change l'ordre : le bloc entamé reste prioritaire, son travail n'est pas perdu. */
	@Test
	void startedBlockStaysFirst() {
		BlockPos a = new BlockPos(0, 0, 1);
		BlockPos b = new BlockPos(1, 0, 1);
		DrillProgress progress = new DrillProgress();
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress.Breaker breaker = pos -> {
			broken.add(pos);
			return DrillProgress.Outcome.BROKEN;
		};
		progress.advance(List.of(a, b), pos -> 2.0, 1.2, breaker);
		assertEquals(a, progress.current());
		progress.advance(List.of(b, a), pos -> 2.0, 1.2, breaker);
		assertEquals(List.of(a), broken, "a fini d'abord malgré l'ordre inversé");
		assertEquals(b, progress.current());
		assertEquals(0.4, progress.done(), 1.0e-9, "l'excédent est passé à b");
		progress.advance(List.of(), pos -> 2.0, 1.2, breaker);
		assertNull(progress.current(), "bloc entamé disparu des candidats : avancement oublié");
	}

	/** Refus d'un mod de protection : le budget dépensé est perdu, le suivant est attaqué avec le reste. */
	@Test
	void refusedBlockIsSkipped() {
		BlockPos a = new BlockPos(0, 0, 1);
		BlockPos b = new BlockPos(0, 0, 2);
		DrillProgress progress = new DrillProgress();
		List<BlockPos> broken = new ArrayList<>();
		DrillProgress.Step step = progress.advance(List.of(a, b), pos -> 0.5, 1.2, pos -> {
			if (pos.equals(a)) {
				return DrillProgress.Outcome.REFUSED;
			}
			broken.add(pos);
			return DrillProgress.Outcome.BROKEN;
		});
		assertEquals(1, step.broken());
		assertEquals(List.of(b), broken);
	}
}
