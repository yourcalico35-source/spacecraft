package com.spacecraft.grid.link;

import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipGrid;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Table des connecteurs verrouillés d'un niveau qui partagent leurs réseaux (P8_DESIGN §5.7, D7) : paires de connecteurs
 * dont les deux extrémités sont chargées, concordantes et fonctionnelles, et paires base/tête des articulations actives (P9 ;
 * énergie toujours, convoyeurs seulement si l'articulation est opérationnelle, voir {@code DockingService}). Remplacée (immuable, nouvelle version) par
 * {@code DockingService} à chaque changement ; lue par {@link PowerLinks} et {@link ConveyorLinks} ({@link LinkGraph}).
 * Les liens de patins (trains, plaques) n'y figurent pas : ils ne partagent rien. Thread du serveur.
 */
public final class GridLinkTable implements LinkGraph<GridLinkTable.Side> {
	/** Connecteur d'un vaisseau ({@code ship}, position locale) ou du monde ({@code ship} null, position monde). */
	public record Side(@Nullable ShipEntity ship, BlockPos pos) {
		public Side {
			pos = pos.immutable();
		}
	}

	/**
	 * Deux connecteurs verrouillés, ou la base et la tête d'une articulation (P9, lot 1) ; {@code conveyors} : la paire partage
	 * aussi les convoyeurs (connecteurs ; articulations selon {@code JointSettings#shareConveyors}, vrai par défaut, et seulement
	 * base fonctionnelle et tête soudée). L'énergie est toujours partagée. {@code joint} : articulation, les deux côtés sont une même
	 * construction ; faux pour deux connecteurs.
	 */
	public record Pair(Side a, Side b, boolean conveyors, boolean joint) {
	}

	private static final Map<Level, GridLinkTable> TABLES = new IdentityHashMap<>();
	private static int nextVersion = 1;

	private final Level level;
	private final List<Pair> pairs;
	private final int version;
	private final Map<ShipEntity, List<Side>> shipSides = new IdentityHashMap<>();
	private final List<Side> worldSides = new ArrayList<>();
	private final Map<Side, Side> partners = new HashMap<>();
	private final Map<Side, Pair> pairOf = new HashMap<>();
	/** Vue des seules paires qui partagent les convoyeurs ({@link ConveyorLinks}), créée à la demande ; elle-même si toutes. */
	private @Nullable GridLinkTable conveyorView;

	public GridLinkTable(Level level, List<Pair> pairs) {
		this.level = level;
		this.pairs = List.copyOf(pairs);
		this.version = nextVersion++;
		for (Pair pair : this.pairs) {
			index(pair.a());
			index(pair.b());
			partners.put(pair.a(), pair.b());
			partners.put(pair.b(), pair.a());
			pairOf.put(pair.a(), pair);
			pairOf.put(pair.b(), pair);
		}
	}

	/**
	 * Paires qui partagent aussi les convoyeurs (P9 : une articulation ne les partage que si {@code JointSettings#shareConveyors})
	 * : cette table si toutes le font, sinon une table restreinte (même niveau), créée une fois.
	 */
	public GridLinkTable conveyorView() {
		if (conveyorView == null) {
			List<Pair> shared = pairs.stream().filter(Pair::conveyors).toList();
			conveyorView = shared.size() == pairs.size() ? this : new GridLinkTable(level, shared);
		}
		return conveyorView;
	}

	private void index(Side side) {
		if (side.ship() != null) {
			shipSides.computeIfAbsent(side.ship(), ship -> new ArrayList<>()).add(side);
		} else {
			worldSides.add(side);
		}
	}

	/** Table du niveau, ou null s'il n'a aucun connecteur verrouillé actif. */
	public static @Nullable GridLinkTable of(Level level) {
		return TABLES.get(level);
	}

	/** Pose la table du niveau (null ou vide : aucune). */
	public static void set(Level level, @Nullable GridLinkTable table) {
		if (table == null || table.isEmpty()) {
			TABLES.remove(level);
		} else {
			TABLES.put(level, table);
		}
	}

	/** Oublie le niveau (déchargement). */
	public static void forget(Level level) {
		TABLES.remove(level);
	}

	/** Oublie tout (arrêt du serveur). */
	public static void clear() {
		TABLES.clear();
	}

	public boolean isEmpty() {
		return pairs.isEmpty();
	}

	public List<Pair> pairs() {
		return pairs;
	}

	/** Même ensemble de paires (dans n'importe quel ordre). */
	public boolean samePairs(List<Pair> other) {
		if (other.size() != pairs.size()) {
			return false;
		}
		for (Pair pair : other) {
			if (partners.get(pair.a()) == null || !partners.get(pair.a()).equals(pair.b()) || pairOf.get(pair.a()).conveyors() != pair.conveyors()
				|| pairOf.get(pair.a()).joint() != pair.joint()) {
				return false;
			}
		}
		return true;
	}

	@Override
	public int version() {
		return version;
	}

	@Override
	public List<Side> connectorsOn(BlockGrid grid) {
		if (grid instanceof ShipGrid shipGrid) {
			return shipSides.getOrDefault(shipGrid.ship(), List.of());
		}
		if (grid instanceof StaticGrid && !worldSides.isEmpty()) {
			List<Side> result = null;
			for (Side side : worldSides) {
				if (grid.contains(side.pos())) {
					if (result == null) {
						result = new ArrayList<>(2);
					}
					result.add(side);
				}
			}
			return result == null ? List.of() : result;
		}
		return List.of();
	}

	@Override
	public @Nullable Side partner(Side side) {
		return partners.get(side);
	}

	@Override
	public boolean sameConstruction(Side side) {
		Pair pair = pairOf.get(side);
		return pair != null && pair.joint();
	}

	/** Grille du connecteur (celle du vaisseau, ou la grille statique qui contient le bloc), ou null. */
	@Override
	public @Nullable BlockGrid gridOf(Side side) {
		if (side.ship() != null) {
			if (side.ship().isRemoved()) {
				return null;
			}
			ShipBlockEntityHost host = side.ship().blockEntityHost();
			return host == null ? null : host.grid();
		}
		return level instanceof ServerLevel serverLevel ? StaticGridManager.get(serverLevel).gridAt(side.pos()) : null;
	}

	@Override
	public BlockPos posOf(Side side) {
		return side.pos();
	}
}
