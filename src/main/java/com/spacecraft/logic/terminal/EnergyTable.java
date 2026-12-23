package com.spacecraft.logic.terminal;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.function.Predicate;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Onglet « Énergie » du terminal de grille (2026-12-22) : bilan et lignes affichés, tirés des valeurs du serveur
 * ({@link TerminalUsage}) sans en recalculer aucune, seulement additionnées et triées. Logique pure, testée en JUnit ; dessinée côté
 * client.
 *
 * <p>Deux égalités, exactes au watt près : la consommation du bilan est la somme des lignes de premier niveau (types, et recharge des
 * combinaisons) ; un type déplié est la somme de ses appareils et de sa ligne « non listés » (blocs au-delà de la liste tronquée).
 */
public final class EnergyTable {
	/**
	 * Bilan des grilles montrées, en W et en Wh : production du moment et disponible, consommation du moment et au plus, recharge et
	 * décharge des batteries, stock et capacité. Production + décharge = consommation + recharge si tous les blocs du réseau sont à ce
	 * joueur et montrés.
	 */
	public record Totals(long producedW, long availableW, long usedW, long usedMaxW, long chargeW, long dischargeW, long storedWh,
		long capacityWh) {
		/** Remplissage des batteries (0–1), 0 sans batterie. */
		public double chargeRatio() {
			return capacityWh > 0 ? (double) storedWh / capacityWh : 0.0;
		}

		/** Flux net des batteries (W) : positif en recharge, négatif en décharge. */
		public long batteryFlowW() {
			return chargeW - dischargeW;
		}
	}

	/** Ligne de la liste : un type, la recharge des combinaisons, un appareil d'un type déplié, ses appareils non listés. */
	public enum Kind {
		TYPE, SUITS, DEVICE, UNLISTED
	}

	/**
	 * Ligne affichée. {@code block} : type (null pour les combinaisons) ; {@code entry} : le bloc d'un appareil (null sinon) ;
	 * {@code count} : nombre d'appareils (type, non listés) ; {@code active} : ceux qui tirent de l'énergie (type).
	 */
	public record Line(Kind kind, @Nullable Block block, @Nullable TerminalEntry entry, int count, int active, long nowW, long maxW) {
	}

	private static final Comparator<Line> BY_POWER = Comparator.comparingLong(Line::nowW).reversed()
		.thenComparing(Comparator.comparingLong(Line::maxW).reversed());

	private EnergyTable() {
	}

	/** Bilan des membres retenus par {@code shown} (filtre d'une grille ; tous : bilan de la construction). */
	public static Totals totals(List<TerminalUsage.MemberPower> members, List<TerminalUsage.TypeUsage> types, IntPredicate shown) {
		long produced = 0;
		long available = 0;
		long used = 0;
		long usedMax = 0;
		long charge = 0;
		long discharge = 0;
		long stored = 0;
		long capacity = 0;
		for (int m = 0; m < members.size(); m++) {
			if (!shown.test(m)) {
				continue;
			}
			TerminalUsage.MemberPower member = members.get(m);
			produced += member.producedW();
			available += member.availableW();
			used += member.suitsW();
			usedMax += member.suitsMaxW();
			charge += member.chargeW();
			discharge += member.dischargeW();
			stored += member.storedWh();
			capacity += member.capacityWh();
		}
		for (TerminalUsage.TypeUsage type : types) {
			if (shown.test(type.member())) {
				used += type.nowW();
				usedMax += type.maxW();
			}
		}
		return new Totals(produced, available, used, usedMax, charge, discharge, stored, capacity);
	}

	/**
	 * Lignes de la liste : une par type de bloc, tous membres retenus confondus, et une pour la recharge des combinaisons s'il y a un
	 * poste qui les recharge ; de la plus grande puissance du moment à la plus petite, puis par puissance au plus, puis par nom. Un type
	 * de {@code open} est suivi de ses appareils (même ordre, par grille avant le nom), puis de ceux que la liste tronquée du terminal n'a pas.
	 *
	 * @param usage    consommation des blocs de la liste, par identifiant
	 * @param entries  blocs de la liste du terminal
	 * @param typeName nom affiché d'un type (null : recharge des combinaisons)
	 * @param name     nom affiché d'un appareil
	 */
	public static List<Line> lines(List<TerminalUsage.MemberPower> members, List<TerminalUsage.TypeUsage> types,
		Long2ObjectMap<TerminalUsage.BlockUsage> usage, Collection<TerminalEntry> entries, IntPredicate shown, Predicate<Block> open,
		Function<@Nullable Block, String> typeName, Function<TerminalEntry, String> name) {
		Map<Block, Line> byBlock = new LinkedHashMap<>();
		for (TerminalUsage.TypeUsage type : types) {
			if (shown.test(type.member())) {
				byBlock.merge(type.block(), new Line(Kind.TYPE, type.block(), null, type.count(), type.active(), type.nowW(), type.maxW()),
					(a, b) -> new Line(Kind.TYPE, a.block(), null, a.count() + b.count(), a.active() + b.active(), a.nowW() + b.nowW(), a.maxW() + b.maxW()));
			}
		}
		List<Line> tops = new ArrayList<>(byBlock.values());
		long suits = 0;
		long suitsMax = 0;
		for (int m = 0; m < members.size(); m++) {
			if (shown.test(m)) {
				suits += members.get(m).suitsW();
				suitsMax += members.get(m).suitsMaxW();
			}
		}
		if (suitsMax > 0) {
			tops.add(new Line(Kind.SUITS, null, null, 0, 0, suits, suitsMax));
		}
		tops.sort(BY_POWER.thenComparing(line -> typeName.apply(line.block()), String.CASE_INSENSITIVE_ORDER));

		List<Line> lines = new ArrayList<>(tops.size());
		for (Line top : tops) {
			lines.add(top);
			if (top.kind() == Kind.TYPE && open.test(top.block())) {
				lines.addAll(devices(top, usage, entries, shown, name));
			}
		}
		return lines;
	}

	/** Ce qui désigne une ligne d'une réception à l'autre : tout sauf ses valeurs. */
	private record Key(Kind kind, @Nullable Block block, long blockId) {
		static Key of(Line line) {
			return new Key(line.kind(), line.block(), line.entry() == null ? 0L : line.entry().blockId());
		}
	}

	/**
	 * {@code lines} dans l'ordre de {@code before}, quand ce sont les mêmes lignes avec d'autres valeurs : sous le curseur, deux appareils
	 * de puissance voisine ne s'échangent pas entre la lecture et le clic. Une ligne de plus ou de moins : {@code lines} tel quel.
	 */
	public static List<Line> keepOrder(List<Line> before, List<Line> lines) {
		if (before.size() != lines.size()) {
			return lines;
		}
		Map<Key, Line> byKey = new HashMap<>();
		for (Line line : lines) {
			byKey.put(Key.of(line), line);
		}
		List<Line> kept = new ArrayList<>(lines.size());
		for (Line old : before) {
			Line line = byKey.get(Key.of(old));
			if (line == null) {
				return lines;
			}
			kept.add(line);
		}
		return kept;
	}

	/** Appareils du type {@code top}, puis une ligne « non listés » pour ceux qui manquent à la liste du terminal. */
	private static List<Line> devices(Line top, Long2ObjectMap<TerminalUsage.BlockUsage> usage, Collection<TerminalEntry> entries,
		IntPredicate shown, Function<TerminalEntry, String> name) {
		List<Line> devices = new ArrayList<>();
		long now = 0;
		long max = 0;
		for (TerminalEntry entry : entries) {
			TerminalUsage.BlockUsage block = entry.block() == top.block() && shown.test(entry.member()) ? usage.get(entry.blockId()) : null;
			if (block != null) {
				devices.add(new Line(Kind.DEVICE, entry.block(), entry, 1, block.nowW() > 0 ? 1 : 0, block.nowW(), block.maxW()));
				now += block.nowW();
				max += block.maxW();
			}
		}
		// À puissance égale : par grille, par nom, puis par identifiant (propulseurs jamais nommés), stable d'une réception à l'autre.
		devices.sort(BY_POWER.thenComparingInt(line -> line.entry().member()).thenComparing((Line line) -> name.apply(line.entry()), String.CASE_INSENSITIVE_ORDER)
			.thenComparingLong(line -> line.entry().blockId()));
		if (top.count() > devices.size()) {
			devices.add(new Line(Kind.UNLISTED, top.block(), null, top.count() - devices.size(), 0, Math.max(0, top.nowW() - now),
				Math.max(0, top.maxW() - max)));
		}
		return devices;
	}

	/** Somme des blocs choisis (null : aucun d'eux n'a de consommation). */
	public static TerminalUsage.@Nullable BlockUsage sum(Long2ObjectMap<TerminalUsage.BlockUsage> usage, Collection<TerminalEntry> picked) {
		long now = 0;
		long max = 0;
		boolean any = false;
		for (TerminalEntry entry : picked) {
			TerminalUsage.BlockUsage block = usage.get(entry.blockId());
			if (block != null) {
				any = true;
				now += block.nowW();
				max += block.maxW();
			}
		}
		return any ? new TerminalUsage.BlockUsage(picked.size() == 1 ? picked.iterator().next().blockId() : 0L, now, max) : null;
	}
}
