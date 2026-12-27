package com.spacecraft.grid.link;

import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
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
 * Convoyeurs et gaz partagés par les connecteurs verrouillés (P8_DESIGN §5.7, D7) et les articulations opérationnelles (P9) : {@code BlockGrid#conveyorNetwork(pos)}
 * renvoie {@link #view} du réseau propre de la grille à cette position.
 *
 * <ul>
 *   <li>Réseau propre relié à aucun connecteur verrouillé : lui-même.</li>
 *   <li>Sinon, un {@link ConveyorNetwork} combiné ({@link ConveyorNetwork#combine} : extrémités et nœuds de gaz
 *       concaténés ; une vue par construction, qui n'a que ses propres puits) des réseaux reliés de proche en proche par les connecteurs (le connecteur est un nœud du réseau de sa
 *       grille, lu à sa position), en cache. Le cache est validé à chaque lecture : chaque réseau membre, relu à la
 *       position de son connecteur sur sa grille courante, doit être identique (identité) à celui mémorisé ; sinon il est
 *       reconstruit (O(liens)). Un cache par table de liens : il disparaît avec elle. La réserve de gaz combinée est donc
 *       stable tant que rien ne change (même identité pour tous les membres, d'une construction à l'autre aussi).</li>
 * </ul>
 * Aucune duplication possible par une grille en attente de reconstruction : {@code ConveyorNetwork} écarte déjà les block
 * entities retirées ou non fonctionnelles. Thread du serveur.
 */
public final class ConveyorLinks {
	/** Réseaux combinés mémorisés, par table de liens (clés faibles) puis par réseau propre membre (identité). */
	private static final Map<LinkGraph<?>, Map<ConveyorNetwork, Cached<?>>> CACHES = new WeakHashMap<>();

	/** Réseaux combinés construits (tests, débogage). */
	public static int combinedBuilds;

	private record Member<K>(K connector, ConveyorNetwork network) {
	}

	private record Cached<K>(List<Member<K>> members, ConveyorNetwork combined) {
		@SuppressWarnings("unchecked")
		boolean valid(LinkGraph<?> graph) {
			LinkGraph<K> typed = (LinkGraph<K>) graph;
			for (Member<K> member : members) {
				BlockGrid grid = typed.gridOf(member.connector());
				if (grid == null || grid.ownConveyorNetwork(typed.posOf(member.connector())) != member.network()) {
					return false;
				}
			}
			return true;
		}
	}

	private ConveyorLinks() {
	}

	/** Réseau vu à cette position : le réseau propre, ou le réseau combiné de ses grilles reliées. */
	public static @Nullable ConveyorNetwork view(Level level, BlockGrid grid, @Nullable ConveyorNetwork own) {
		if (own == null) {
			return null;
		}
		GridLinkTable table = GridLinkTable.of(level);
		// Seules les paires qui partagent les convoyeurs (articulations : réglage JointSettings.shareConveyors, et opérationnelles).
		return view(table == null ? null : table.conveyorView(), grid, own);
	}

	/** Cœur de {@link #view(Level, BlockGrid, ConveyorNetwork)} sur un graphe de liens quelconque (null : aucun lien). */
	public static <K> ConveyorNetwork view(@Nullable LinkGraph<K> graph, BlockGrid grid, ConveyorNetwork own) {
		if (graph == null) {
			return own;
		}
		List<K> connectors = graph.connectorsOn(grid);
		if (connectors.isEmpty()) {
			return own;
		}
		boolean linked = false;
		for (K connector : connectors) {
			if (grid.ownConveyorNetwork(graph.posOf(connector)) == own && graph.partner(connector) != null) {
				linked = true;
				break;
			}
		}
		if (!linked) {
			return own;
		}
		Map<ConveyorNetwork, Cached<?>> cache = CACHES.computeIfAbsent(graph, key -> new IdentityHashMap<>());
		Cached<?> cached = cache.get(own);
		if (cached != null && cached.valid(graph)) {
			return cached.combined();
		}
		return build(graph, cache, grid, own);
	}

	/** Réseaux reliés de proche en proche depuis {@code own}, combinés et mis en cache pour chacun d'eux. */
	private static <K> ConveyorNetwork build(LinkGraph<K> graph, Map<ConveyorNetwork, Cached<?>> cache, BlockGrid grid, ConveyorNetwork own) {
		// Entrées périmées (réseaux remplacés) : retirées, pour ne pas retenir d'anciens réseaux.
		cache.values().removeIf(entry -> !entry.valid(graph));
		Set<ConveyorNetwork> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<ConveyorNetwork> networks = new ArrayList<>();
		List<Member<K>> members = new ArrayList<>();
		// Réseaux reliés à chacun par une articulation : la même construction.
		Map<ConveyorNetwork, List<ConveyorNetwork>> jointed = new IdentityHashMap<>();
		ArrayDeque<BlockGrid> grids = new ArrayDeque<>();
		ArrayDeque<ConveyorNetwork> queue = new ArrayDeque<>();
		grids.add(grid);
		queue.add(own);
		seen.add(own);
		while (!queue.isEmpty()) {
			BlockGrid currentGrid = grids.poll();
			ConveyorNetwork current = queue.poll();
			networks.add(current);
			for (K connector : graph.connectorsOn(currentGrid)) {
				if (currentGrid.ownConveyorNetwork(graph.posOf(connector)) != current) {
					continue;
				}
				members.add(new Member<>(connector, current));
				K partner = graph.partner(connector);
				BlockGrid partnerGrid = partner == null ? null : graph.gridOf(partner);
				ConveyorNetwork partnerNetwork = partnerGrid == null ? null : partnerGrid.ownConveyorNetwork(graph.posOf(partner));
				if (partnerNetwork == null) {
					continue;
				}
				members.add(new Member<>(partner, partnerNetwork));
				if (graph.sameConstruction(connector)) {
					jointed.computeIfAbsent(current, key -> new ArrayList<>()).add(partnerNetwork);
				}
				if (seen.add(partnerNetwork)) {
					grids.add(partnerGrid);
					queue.add(partnerNetwork);
				}
			}
		}
		List<List<ConveyorNetwork>> constructions = constructions(networks, jointed);
		List<ConveyorNetwork> views = networks.size() == 1 ? networks : ConveyorNetwork.combine(constructions);
		List<Member<K>> checked = List.copyOf(members);
		for (int index = 0; index < constructions.size(); index++) {
			Cached<K> cached = new Cached<>(checked, views.get(index));
			for (ConveyorNetwork network : constructions.get(index)) {
				cache.put(network, cached);
			}
		}
		combinedBuilds++;
		return cache.get(own).combined();
	}

	/** Réseaux groupés par construction : reliés de proche en proche par des articulations, sans passer par un amarrage. */
	private static List<List<ConveyorNetwork>> constructions(List<ConveyorNetwork> networks, Map<ConveyorNetwork, List<ConveyorNetwork>> jointed) {
		Set<ConveyorNetwork> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<List<ConveyorNetwork>> constructions = new ArrayList<>();
		for (ConveyorNetwork start : networks) {
			if (!seen.add(start)) {
				continue;
			}
			List<ConveyorNetwork> construction = new ArrayList<>(List.of(start));
			for (int index = 0; index < construction.size(); index++) {
				for (ConveyorNetwork next : jointed.getOrDefault(construction.get(index), List.of())) {
					if (seen.add(next)) {
						construction.add(next);
					}
				}
			}
			constructions.add(construction);
		}
		return constructions;
	}

	/** Oublie les caches (arrêt du serveur, tests). */
	public static void clear() {
		CACHES.clear();
		combinedBuilds = 0;
	}
}
