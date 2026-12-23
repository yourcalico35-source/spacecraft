package com.spacecraft.logic.terminal;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;

/**
 * Couleurs des grilles d'un terminal ouvert (2026-10-22) : la grille de l'ancre (premier membre de la construction) a
 * l'emplacement {@link #ROOT} (blanc), chaque autre grille le prochain emplacement libre, dans l'ordre où elle apparaît, et le
 * garde tant que le menu est ouvert : déconnectée puis reconnectée, elle retrouve sa couleur, et un emplacement n'est jamais
 * redonné à une autre grille ({@link GridPalette} : emplacement → couleur, côté client).
 *
 * <p>Identité d'une grille : un vaisseau par son UUID ; une grille du monde, reconstruite à chaque changement de topologie
 * (nouvel objet, nouvel identifiant d'exécution), par quelques blocs témoins ({@link #WITNESSES} identifiants stables de ses
 * blocs, relevés à chaque instantané) retrouvés dans la nouvelle grille. Son identifiant court ({@link Slot#tag}) est tiré à
 * la première vue (plus petit identifiant de ses blocs) et ne change plus. Deux grilles d'un même instantané n'ont jamais le
 * même emplacement (scission : la seconde en prend un nouveau).
 *
 * <p>Une instance par menu ({@link ConstructView}) ; au plus {@link #MAX_KNOWN} grilles retenues (au-delà, celles absentes de
 * l'instantané sont oubliées : revenues, elles prennent un nouvel emplacement). Logique pure, testée en JUnit. Thread du
 * serveur.
 */
public final class GridSlots {
	/** Emplacement de la grille de l'ancre (blanc). */
	public static final int ROOT = 0;
	/** Blocs témoins retenus par grille du monde. */
	static final int WITNESSES = 4;
	/** Grilles retenues au plus (vaisseaux et grilles du monde). */
	static final int MAX_KNOWN = 256;

	/**
	 * Grille d'un instantané : vaisseau ({@code ship} non nul), ou grille du monde : identifiants de quelques-uns de ses blocs
	 * ({@code witnesses}), test d'appartenance d'un identifiant de bloc ({@code contains}) et identifiant court à la première
	 * vue ({@code tag}, calculé seulement pour une grille inconnue).
	 */
	public record Grid(@Nullable UUID ship, long[] witnesses, LongPredicate contains, LongSupplier tag) {
		public static Grid ship(UUID ship) {
			return new Grid(ship, new long[0], id -> false, () -> 0L);
		}

		public static Grid world(long[] witnesses, LongPredicate contains, LongSupplier tag) {
			return new Grid(null, witnesses, contains, tag);
		}
	}

	/** Emplacement attribué et identifiant court (grille du monde ; 0 pour un vaisseau). */
	public record Slot(int index, long tag) {
	}

	/** Grille du monde retenue : emplacement, identifiant court, derniers témoins. */
	private static final class World {
		final int slot;
		final long tag;
		long[] witnesses;

		World(int slot, long tag, long[] witnesses) {
			this.slot = slot;
			this.tag = tag;
			this.witnesses = witnesses;
		}
	}

	private final Map<UUID, Integer> ships = new HashMap<>();
	private final List<World> worlds = new ArrayList<>();
	private int next = ROOT + 1;

	/** Emplacements des grilles d'un instantané, dans l'ordre (la première est la grille de l'ancre). */
	public List<Slot> assign(List<Grid> grids) {
		List<Slot> result = new ArrayList<>(grids.size());
		IntOpenHashSet used = new IntOpenHashSet();
		for (int i = 0; i < grids.size(); i++) {
			Grid grid = grids.get(i);
			Slot slot = grid.ship() != null ? ship(grid.ship(), i == 0, used) : world(grid, i == 0, used);
			used.add(slot.index());
			result.add(slot);
		}
		if (ships.size() + worlds.size() > MAX_KNOWN) {
			ships.values().removeIf(slot -> !used.contains(slot.intValue()));
			worlds.removeIf(world -> !used.contains(world.slot));
		}
		return result;
	}

	/** Prochain emplacement à attribuer à une nouvelle grille (tests). */
	public int nextSlot() {
		return next;
	}

	private Slot ship(UUID ship, boolean root, IntOpenHashSet used) {
		Integer known = ships.get(ship);
		int index = root ? ROOT : known != null && known != ROOT && !used.contains(known.intValue()) ? known : next++;
		ships.put(ship, index);
		return new Slot(index, 0L);
	}

	private Slot world(Grid grid, boolean root, IntOpenHashSet used) {
		World match = null;
		for (World world : worlds) {
			// La grille de l'ancre ne reprend que l'identité de l'ancre (identifiant court) ; une autre, une identité libre.
			if ((world.slot == ROOT) != root || used.contains(world.slot)) {
				continue;
			}
			if (containsAny(grid, world.witnesses)) {
				match = world;
				break;
			}
		}
		if (match == null) {
			if (root) {
				worlds.removeIf(world -> world.slot == ROOT);
			}
			match = new World(root ? ROOT : next++, grid.tag().getAsLong(), grid.witnesses().clone());
			worlds.add(match);
		} else if (grid.witnesses().length > 0) {
			match.witnesses = grid.witnesses().clone();
		}
		return new Slot(match.slot, match.tag);
	}

	private static boolean containsAny(Grid grid, long[] witnesses) {
		for (long witness : witnesses) {
			if (witness != 0L && grid.contains().test(witness)) {
				return true;
			}
		}
		return false;
	}

	/** Identifiants retenus (tests). */
	int known() {
		return ships.size() + worlds.size();
	}
}
