package com.spacecraft.logic.terminal;

import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.remote.autopilot.AutopilotActions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Commandes du terminal de grille pour plusieurs blocs choisis (2026-12-25) : leur marche/arrêt d'ensemble et les actions qu'ils ont en
 * commun. Règle partagée par l'écran (ce qui est proposé) et par {@link TerminalService#onAction} (ce qui est accepté). Logique pure,
 * testée en JUnit.
 */
public final class TerminalBatch {
	/** Actions de « Tout allumer » et de « Tout éteindre ». */
	public static final String ON = "on";
	public static final String OFF = "off";
	/** Actions communes de marche/arrêt : leurs boutons sont à part, pour un bloc comme pour plusieurs. */
	public static final Set<String> ON_OFF_ACTIONS = Set.of("onoff", ON, OFF);
	/** Actions qui donnent au joueur une vue ou des commandes : une à la fois, donc pour un bloc seul. */
	private static final Set<String> ONE_BLOCK_ACTIONS = Set.of("view", AutopilotActions.TAKE_CONTROL);
	/**
	 * Bascules et leurs deux actions nettes. Sur plusieurs blocs, une bascule inverse chacun : des états mélangés le restent, et une porte
	 * double, dont chaque bloc commande les deux, reviendrait à son état de départ. Les deux actions nettes la remplacent.
	 */
	private static final Map<String, List<String>> TOGGLES = Map.of(
		"toggle", List.of("open", "close"),
		"lock_toggle", List.of("lock", "unlock"),
		"use_toggle", List.of("use_on", "use_off"),
		"shoot_toggle", List.of("shoot_on", "shoot_off"),
		"requests_toggle", List.of("requests_on", "requests_off"),
		"blacklist_toggle", List.of("blacklist_on", "blacklist_off"),
		"autopilot_toggle", List.of("autopilot_on", "autopilot_off"));

	/** Marche/arrêt des blocs choisis qui en ont un : {@code on} allumés sur {@code total}, qu'ils fonctionnent ou non. */
	public record OnOff(int on, int total) {
		public boolean allOn() {
			return on == total;
		}

		public boolean allOff() {
			return on == 0;
		}
	}

	private TerminalBatch() {
	}

	/** Marche/arrêt d'ensemble de ces blocs, ceux qui n'en ont pas ignorés ; null si aucun n'en a. */
	public static @Nullable OnOff onOff(Collection<TerminalEntry> entries) {
		int on = 0;
		int total = 0;
		for (TerminalEntry entry : entries) {
			if (entry.has(TerminalEntry.ON_OFF)) {
				total++;
				on += entry.has(TerminalEntry.ENABLED) ? 1 : 0;
			}
		}
		return total == 0 ? null : new OnOff(on, total);
	}

	/** L'action {@code id} peut-elle être lancée sur plusieurs blocs de ce type : déclarée, sans argument, pas réservée à un bloc seul ? */
	public static boolean accepts(BlockEntityType<?> type, String id) {
		ActionDef def = BlockActions.find(type, id);
		return def != null && def.arg().kind() == ActionArg.Kind.NONE && !ONE_BLOCK_ACTIONS.contains(id);
	}

	/**
	 * Actions proposées pour des blocs de ces types : celles que tous acceptent, dans l'ordre du premier type, sans la marche/arrêt ni les
	 * bascules dont les deux actions nettes sont là ({@link #TOGGLES}).
	 */
	public static List<ActionDef> commonActions(Collection<BlockEntityType<?>> types) {
		Set<BlockEntityType<?>> distinct = new LinkedHashSet<>(types);
		if (distinct.isEmpty()) {
			return List.of();
		}
		List<ActionDef> common = new ArrayList<>(BlockActions.of(distinct.iterator().next()));
		common.removeIf(def -> ON_OFF_ACTIONS.contains(def.id()) || !distinct.stream().allMatch(type -> accepts(type, def.id())));
		Set<String> ids = common.stream().map(ActionDef::id).collect(Collectors.toSet());
		common.removeIf(def -> TOGGLES.containsKey(def.id()) && ids.containsAll(TOGGLES.get(def.id())));
		return common;
	}
}
