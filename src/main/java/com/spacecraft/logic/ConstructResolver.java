package com.spacecraft.logic;

import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipGrid;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Résolution d'une construction (P9_DESIGN §4.2) : parcours en largeur depuis la grille de la source par les
 * {@link ConstructExtensions}, au plus {@link #MAX_MEMBERS} grilles. Thread du serveur.
 */
public final class ConstructResolver {
	/** Plafond de grilles d'une construction (une chaîne de connecteurs ne coûte jamais plus). */
	public static final int MAX_MEMBERS = 64;

	private ConstructResolver() {
	}

	/** Construction de la grille du contexte {@code source} (elle en premier). */
	public static Construct resolve(GridContext source) {
		List<GridContext> contexts = contexts(source);
		List<Construct.Member> members = new ArrayList<>(contexts.size());
		for (GridContext context : contexts) {
			members.add(new Construct.Member(context, GridIndexes.of(context.grid())));
		}
		return new Construct(members);
	}

	/**
	 * Contextes des grilles membres de la construction de {@code source} (elle en premier, même parcours et même ordre que
	 * {@link #resolve}), sans leurs index de blocs : pour qui ne lit que les grilles, sans refaire l'index d'une grille en chantier
	 * (liaison par antenne de la commande à distance, revue du lot 2, M-3).
	 */
	public static List<GridContext> contexts(GridContext source) {
		Set<BlockGrid> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<GridContext> members = new ArrayList<>();
		ArrayDeque<GridContext> queue = new ArrayDeque<>();
		queue.add(source);
		seen.add(source.grid());
		while (!queue.isEmpty() && members.size() < MAX_MEMBERS) {
			GridContext context = queue.poll();
			members.add(context);
			for (ConstructExtensions.Extension extension : ConstructExtensions.all()) {
				extension.linked(source.level(), context.grid(), linked -> {
					if (seen.add(linked)) {
						GridContext linkedContext = contextOf(linked);
						if (linkedContext != null) {
							queue.add(linkedContext);
						}
					}
				});
			}
		}
		return members;
	}

	/**
	 * La grille {@code other} est-elle reliée directement à celle de {@code source} (un pas du parcours de {@link #contexts}), donc
	 * membre de sa construction ? Même règle et même compte que le parcours (revue du lot 8) : reliée par une extension, contexte connu,
	 * et parmi les {@value #MAX_MEMBERS} premières grilles du parcours (la source, puis ses voisines distinctes qui ont un contexte, dans
	 * l'ordre des extensions ; une voisine vue deux fois, ou sans contexte, ne prend pas de place). Sans résoudre toute la
	 * construction : contrôle d'une vue liée dont l'antenne est sur un vaisseau amarré ou sur la station d'un vaisseau amarré.
	 */
	public static boolean linkedDirectly(GridContext source, BlockGrid other) {
		if (other == source.grid()) {
			return true;
		}
		if (contextOf(other) == null) {
			return false;
		}
		// Passe sans ensemble (contrôle des vues liées, toutes les 10 ticks par vue ; revue du lot 7, I-c) : les liens bruts qui précèdent
		// {@code other} (doublons et grilles sans contexte compris) majorent ses voisines distinctes à contexte ; sous le plafond, c'est
		// donc un membre. Au-delà (plus de {@value #MAX_MEMBERS} liens directs), le compte exact du parcours, ci-dessous.
		int[] before = {0};
		int[] at = {-1};
		for (ConstructExtensions.Extension extension : ConstructExtensions.all()) {
			extension.linked(source.level(), source.grid(), linked -> {
				if (at[0] >= 0) {
					return;
				}
				if (linked == other) {
					at[0] = before[0];
				} else if (linked != source.grid()) {
					before[0]++;
				}
			});
			if (at[0] >= 0) {
				break;
			}
		}
		if (at[0] < 0) {
			return false;
		}
		if (at[0] + 1 < MAX_MEMBERS) {
			return true;
		}
		// Voisines de la source seulement : ensemble des grilles vues comme dans le parcours, la source comprise.
		Set<BlockGrid> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		seen.add(source.grid());
		// La source est la première des {@value #MAX_MEMBERS} grilles, comme dans le parcours.
		int[] members = {1};
		boolean[] found = {false};
		for (ConstructExtensions.Extension extension : ConstructExtensions.all()) {
			extension.linked(source.level(), source.grid(), linked -> {
				if (found[0] || members[0] >= MAX_MEMBERS || !seen.add(linked)) {
					return;
				}
				if (linked == other) {
					found[0] = true;
				} else if (contextOf(linked) != null) {
					members[0]++;
				}
			});
			if (found[0]) {
				return true;
			}
		}
		return false;
	}

	/** Contexte d'une grille du serveur (vaisseau : celui de son hôte ; monde : celui de la grille statique), ou null. */
	public static @Nullable GridContext contextOf(BlockGrid grid) {
		if (grid instanceof ShipGrid shipGrid) {
			ShipEntity ship = shipGrid.ship();
			ShipBlockEntityHost host = ship.isRemoved() ? null : ship.blockEntityHost();
			return host == null || host.grid() != grid ? null : host.context();
		}
		if (grid instanceof StaticGrid staticGrid) {
			return staticGrid.context();
		}
		return null;
	}

	/**
	 * Extension du lot S : grilles reliées par une paire de la table des liens du niveau, connecteur P8 verrouillé ou articulation
	 * active du lot 1 (base ↔ tête ; une base du monde par la grille statique qui la contient).
	 */
	static void connectorLinks(Level level, BlockGrid grid, Consumer<BlockGrid> out) {
		GridLinkTable table = GridLinkTable.of(level);
		if (table == null) {
			return;
		}
		for (GridLinkTable.Side side : table.connectorsOn(grid)) {
			GridLinkTable.Side partner = table.partner(side);
			BlockGrid other = partner == null ? null : table.gridOf(partner);
			if (other != null) {
				out.accept(other);
			}
		}
	}
}
