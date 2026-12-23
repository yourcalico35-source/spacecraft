package com.spacecraft.grid.link;

import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.grid.power.PowerReading;
import com.spacecraft.grid.power.PowerReport;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Énergie partagée par les connecteurs verrouillés (P8_DESIGN §5.7, D7). Remplace {@code grid.power().resolve()} chez
 * les hôtes de grilles (vaisseau : {@code ShipBlockEntityHost#tick} ; monde : {@code StaticGridManager}).
 *
 * <ul>
 *   <li>Grille sans connecteur verrouillé : résolution habituelle de son réseau.</li>
 *   <li>Grille reliée, pas encore résolue pour la clé de tick : réseau combiné reconstruit à chaque tick
 *       ({@link PowerNetwork#combine}, concaténation des nœuds) avec les membres qui ont tické à cette clé ou à la
 *       précédente et ne sont pas déjà résolus, résolu une fois ; son bilan est adopté par chaque membre inclus
 *       ({@link PowerNetwork#adoptReport}). Les autres membres sautent ensuite leur résolution.</li>
 *   <li>Un membre qui n'a pas tické n'est pas inclus : ses nœuds, datés ({@code SuppliedPower}), retombent à 0.</li>
 * </ul>
 * Clé de tick : {@code server.getTickCount()} (les grilles statiques sont résolues au début du tick du niveau, avant
 * l'avance de l'horloge du jeu ; les vaisseaux pendant le tick des entités, après). Thread du serveur.
 */
public final class PowerLinks {
	/** Clés de la dernière inscription ({@code [0]}) et de la dernière résolution ({@code [1]}) de chaque grille. */
	private static final Map<BlockGrid, long[]> STATES = new WeakHashMap<>();
	private static final long NEVER = Long.MIN_VALUE / 2;

	/** Résolutions combinées effectuées (tests, débogage). */
	public static int combinedResolutions;

	private PowerLinks() {
	}

	/** Résout le réseau électrique de {@code grid} pour le tick {@code tickKey}, combiné avec ses grilles reliées. */
	public static void resolve(Level level, BlockGrid grid, long tickKey) {
		resolve(GridLinkTable.of(level), grid, tickKey, level.getGameTime());
	}

	/** {@link #resolve(LinkGraph, BlockGrid, long, long)} avec la clé de tick pour horloge du jeu (tests). */
	public static <K> void resolve(@Nullable LinkGraph<K> graph, BlockGrid grid, long tickKey) {
		resolve(graph, grid, tickKey, tickKey);
	}

	/**
	 * Cœur de {@link #resolve(Level, BlockGrid, long)} sur un graphe de liens quelconque (null : aucun lien). {@code now} : tick de jeu,
	 * qui date les relevés demandés ({@link PowerNetwork#requestReading}) comme les nœuds datent leur énergie ; ce n'est pas la clé de
	 * tick. Réseau combiné : un seul relevé, remis à chaque membre inclus qui en avait demandé un.
	 */
	public static <K> void resolve(@Nullable LinkGraph<K> graph, BlockGrid grid, long tickKey, long now) {
		long[] state = state(grid);
		state[0] = tickKey;
		if (graph == null || graph.connectorsOn(grid).isEmpty()) {
			grid.power().resolve(PowerNetwork.TICK_HOURS, now);
			state[1] = tickKey;
			return;
		}
		if (state[1] == tickKey) {
			return;
		}
		List<BlockGrid> component = component(graph, grid);
		List<PowerNetwork> networks = new ArrayList<>(component.size());
		List<BlockGrid> included = new ArrayList<>(component.size());
		for (BlockGrid member : component) {
			long[] memberState = state(member);
			if (member == grid || memberState[1] != tickKey && memberState[0] >= tickKey - 1) {
				included.add(member);
				networks.add(member.power());
			}
		}
		if (included.size() == 1) {
			grid.power().resolve(PowerNetwork.TICK_HOURS, now);
			state[1] = tickKey;
			return;
		}
		PowerNetwork combined = PowerNetwork.combine(networks);
		for (PowerNetwork network : networks) {
			if (network.readingRequested()) {
				combined.requestReading();
				break;
			}
		}
		PowerReport report = combined.resolve(PowerNetwork.TICK_HOURS, now);
		PowerReading reading = combined.reading(now);
		combinedResolutions++;
		for (BlockGrid member : included) {
			member.power().adoptReport(report);
			member.power().adoptReading(reading);
			state(member)[1] = tickKey;
		}
	}

	/**
	 * Grilles qui partagent l'énergie de {@code grid}, elle en premier : les mêmes liens que la résolution (connecteurs verrouillés,
	 * bases et têtes d'articulations), chargées seulement. Un membre qui n'a pas tické est rendu aussi, contrairement à la
	 * résolution : une grille du monde tout juste reconstruite n'a pas encore été inscrite. Ne charge aucun chunk.
	 */
	public static List<BlockGrid> sharing(Level level, BlockGrid grid) {
		GridLinkTable table = GridLinkTable.of(level);
		return table == null || table.connectorsOn(grid).isEmpty() ? List.of(grid) : component(table, grid);
	}

	/** Grilles reliées à {@code start} par des connecteurs verrouillés (parcours en largeur), {@code start} compris. */
	public static <K> List<BlockGrid> component(LinkGraph<K> graph, BlockGrid start) {
		Set<BlockGrid> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<BlockGrid> result = new ArrayList<>();
		ArrayDeque<BlockGrid> queue = new ArrayDeque<>();
		queue.add(start);
		seen.add(start);
		while (!queue.isEmpty()) {
			BlockGrid current = queue.poll();
			result.add(current);
			for (K connector : graph.connectorsOn(current)) {
				K partner = graph.partner(connector);
				BlockGrid other = partner == null ? null : graph.gridOf(partner);
				if (other != null && seen.add(other)) {
					queue.add(other);
				}
			}
		}
		return result;
	}

	/** Clés d'inscription et de résolution de la grille (créées à la demande). */
	private static long[] state(BlockGrid grid) {
		return STATES.computeIfAbsent(grid, key -> new long[] {NEVER, NEVER});
	}

	/** Oublie tout (arrêt du serveur, tests). */
	public static void clear() {
		STATES.clear();
		combinedResolutions = 0;
	}
}
