package com.spacecraft.logic.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.spacecraft.logic.terminal.EnergyTable.Kind;
import com.spacecraft.logic.terminal.EnergyTable.Line;
import com.spacecraft.logic.terminal.TerminalUsage.BlockUsage;
import com.spacecraft.logic.terminal.TerminalUsage.MemberPower;
import com.spacecraft.logic.terminal.TerminalUsage.TypeUsage;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.List;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Onglet « Énergie » du terminal ({@link EnergyTable}) : total égal à la somme des lignes, type égal à la somme de ses appareils (« non
 * listés » compris), ordre du plus gourmand au moins gourmand, ordre gardé sous le curseur, filtre d'une grille, somme d'une sélection.
 */
class EnergyTableTest {
	/** Construction de deux grilles : fours (1 à 3) et fonderie (4) sur la première, four (5) et fumoir (6) sur la seconde. */
	private static final List<MemberPower> MEMBERS = List.of(new MemberPower(900, 5_000, 0, 1_600, 2_000, 8_000, 0, 0),
		new MemberPower(500, 500, 100, 0, 1_000, 4_000, 40, 80));
	private static List<TypeUsage> types;
	private static final IntPredicate ALL = member -> true;
	private static final Predicate<Block> CLOSED = block -> false;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		// Trois fours : un seul est dans la liste du terminal côté grille 0 pour 1 000 W, les deux autres au-delà de la troncature ou à 0.
		types = List.of(new TypeUsage(0, Blocks.FURNACE, 4, 2, 1_500, 4_000), new TypeUsage(0, Blocks.BLAST_FURNACE, 1, 1, 700, 900),
			new TypeUsage(1, Blocks.FURNACE, 1, 0, 0, 1_000), new TypeUsage(1, Blocks.SMOKER, 1, 1, 160, 160));
	}

	private static TerminalEntry entry(long id, int member, Block block, String name) {
		return new TerminalEntry(id, member, new BlockPos((int) id, 0, 0), block, BlockEntityTypes.FURNACE, name, 0, TerminalEntry.ENABLED, "",
			Float.NaN);
	}

	private static List<TerminalEntry> entries() {
		return List.of(entry(1, 0, Blocks.FURNACE, "b"), entry(2, 0, Blocks.FURNACE, "A"), entry(3, 0, Blocks.FURNACE, "a"),
			entry(4, 0, Blocks.BLAST_FURNACE, ""), entry(5, 1, Blocks.FURNACE, "c"), entry(6, 1, Blocks.SMOKER, ""), entry(7, 0, Blocks.CHEST, "sans énergie"));
	}

	private static Long2ObjectOpenHashMap<BlockUsage> usage() {
		Long2ObjectOpenHashMap<BlockUsage> usage = new Long2ObjectOpenHashMap<>();
		// Le quatrième four de la grille 0 (500 W, 1 000 W au plus) n'est pas dans la liste.
		for (BlockUsage block : List.of(new BlockUsage(1, 1_000, 1_000), new BlockUsage(2, 0, 1_000), new BlockUsage(3, 0, 1_000),
			new BlockUsage(4, 700, 900), new BlockUsage(5, 0, 1_000), new BlockUsage(6, 160, 160))) {
			usage.put(block.blockId(), block);
		}
		return usage;
	}

	private static List<Line> lines(IntPredicate shown, Predicate<Block> open) {
		return EnergyTable.lines(MEMBERS, types, usage(), entries(), shown, open,
			block -> block == null ? "combinaisons" : BuiltInRegistries.BLOCK.getKey(block).getPath(), TerminalEntry::name);
	}

	private static long now(List<Line> lines) {
		return lines.stream().mapToLong(Line::nowW).sum();
	}

	private static long max(List<Line> lines) {
		return lines.stream().mapToLong(Line::maxW).sum();
	}

	@Test
	void totalIsSumOfLines() {
		for (IntPredicate shown : List.<IntPredicate>of(ALL, member -> member == 0, member -> member == 1, member -> false)) {
			EnergyTable.Totals totals = EnergyTable.totals(MEMBERS, types, shown);
			List<Line> lines = lines(shown, CLOSED);
			assertEquals(now(lines), totals.usedW());
			assertEquals(max(lines), totals.usedMaxW());
		}
		EnergyTable.Totals totals = EnergyTable.totals(MEMBERS, types, ALL);
		assertEquals(new EnergyTable.Totals(1_400, 5_500, 2_400, 6_140, 100, 1_600, 3_000, 12_000), totals);
		assertEquals(-1_500, totals.batteryFlowW());
		assertEquals(0.25, totals.chargeRatio(), 1.0E-12);
		assertEquals(0.0, EnergyTable.totals(List.of(), List.of(), ALL).chargeRatio(), "sans batterie");
	}

	@Test
	void sortedByPowerThenMaximumThenName() {
		List<Line> lines = lines(ALL, CLOSED);
		assertEquals(java.util.Arrays.asList(Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.SMOKER, null), lines.stream().map(Line::block).toList());
		Line furnaces = lines.getFirst();
		assertEquals(new Line(Kind.TYPE, Blocks.FURNACE, null, 5, 2, 1_500, 5_000), furnaces, "un type est regroupé sur toutes les grilles");
		assertEquals(new Line(Kind.SUITS, null, null, 0, 0, 40, 80), lines.getLast());

		// Même puissance du moment : le plus grand maximum d'abord, puis l'ordre alphabétique.
		List<TypeUsage> idle = List.of(new TypeUsage(0, Blocks.SMOKER, 1, 0, 0, 10), new TypeUsage(0, Blocks.FURNACE, 1, 0, 0, 20),
			new TypeUsage(0, Blocks.BLAST_FURNACE, 1, 0, 0, 10));
		List<Line> tied = EnergyTable.lines(List.of(), idle, usage(), List.of(), ALL, CLOSED, block -> BuiltInRegistries.BLOCK.getKey(block).getPath(),
			TerminalEntry::name);
		assertEquals(List.of(Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.SMOKER), tied.stream().map(Line::block).toList());
	}

	@Test
	void openTypeIsSumOfItsDevices() {
		List<Line> lines = lines(ALL, block -> block == Blocks.FURNACE);
		assertEquals(List.of(Kind.TYPE, Kind.DEVICE, Kind.DEVICE, Kind.DEVICE, Kind.DEVICE, Kind.UNLISTED, Kind.TYPE, Kind.TYPE, Kind.SUITS),
			lines.stream().map(Line::kind).toList());
		List<Line> devices = lines.subList(1, 6);
		assertEquals(lines.getFirst().nowW(), now(devices));
		assertEquals(lines.getFirst().maxW(), max(devices));
		// Le plus gourmand, puis par nom sans casse, à égalité par identifiant (« A » = 2, « a » = 3), puis « c ».
		assertEquals(List.of(1L, 2L, 3L, 5L), devices.subList(0, 4).stream().map(line -> line.entry().blockId()).toList());
		assertEquals(new Line(Kind.UNLISTED, Blocks.FURNACE, null, 1, 0, 500, 1_000), devices.getLast());

		// Filtré sur la seconde grille : son seul four, sans « non listés ».
		List<Line> second = lines(member -> member == 1, block -> true);
		assertEquals(List.of(Kind.TYPE, Kind.DEVICE, Kind.SUITS, Kind.TYPE, Kind.DEVICE), second.stream().map(Line::kind).toList());
		assertEquals(5L, second.getLast().entry().blockId());
	}

	@Test
	void keptOrderTakesNewValuesOnly() {
		List<Line> before = lines(ALL, block -> block == Blocks.FURNACE);
		// Réception suivante : la fonderie passe devant les fours, et le four 3 devant les autres.
		List<Line> sorted = new java.util.ArrayList<>(before.subList(6, 7));
		sorted.set(0, new Line(Kind.TYPE, Blocks.BLAST_FURNACE, null, 1, 1, 9_000, 9_000));
		sorted.add(before.get(0));
		Line third = new Line(Kind.DEVICE, Blocks.FURNACE, before.get(3).entry(), 1, 1, 1_000, 1_000);
		sorted.add(third);
		sorted.addAll(before.subList(1, 3));
		sorted.addAll(before.subList(4, 6));
		sorted.addAll(before.subList(7, 9));
		List<Line> kept = EnergyTable.keepOrder(before, sorted);
		assertEquals(before.stream().map(Line::block).toList(), kept.stream().map(Line::block).toList());
		assertEquals(third, kept.get(3), "valeur neuve à l'ancienne place");
		assertEquals(9_000, kept.get(6).nowW());
		assertEquals(now(sorted), now(kept), "aucune ligne perdue ni doublée");

		// Une ligne de plus, de moins, ou une autre : l'ordre neuf.
		List<Line> shorter = sorted.subList(0, 8);
		assertEquals(shorter, EnergyTable.keepOrder(before, shorter));
		List<Line> other = new java.util.ArrayList<>(sorted);
		other.set(0, new Line(Kind.TYPE, Blocks.CHEST, null, 1, 1, 1, 1));
		assertEquals(other, EnergyTable.keepOrder(before, other));
	}

	@Test
	void selectionSum() {
		List<TerminalEntry> entries = entries();
		assertEquals(new BlockUsage(0, 1_700, 1_900), EnergyTable.sum(usage(), List.of(entries.get(0), entries.get(3), entries.get(6))));
		assertEquals(new BlockUsage(1, 1_000, 1_000), EnergyTable.sum(usage(), List.of(entries.get(0))));
		assertNull(EnergyTable.sum(usage(), List.of(entries.get(6))), "coffre : pas de consommation");
		assertNull(EnergyTable.sum(usage(), List.of()));
	}
}
