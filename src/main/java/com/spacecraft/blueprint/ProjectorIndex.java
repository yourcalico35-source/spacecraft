package com.spacecraft.blueprint;

import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Projections actives de chaque niveau (P9_DESIGN §9.4) : les projecteurs qui projettent s'y inscrivent à chaque tick
 * ({@link #update}), et en sortent à l'arrêt, au retrait ou au déchargement ; une entrée qui n'a pas été renouvelée depuis
 * {@value #STALE_TICKS} ticks (block entity déchargée, déplacée par une scission ou une fusion de vaisseau) est oubliée à la
 * lecture. Lu par les soudeuses (à main et de vaisseau), la synchronisation des clients et les tests. Thread du serveur.
 *
 * <p>Un projecteur a une entrée pour la grille principale de son plan, puis une par partie mobile dont la tête est là
 * ({@link ProjectedParts}) : pour les soudeuses, chacune est une projection de plus, dans la grille du vaisseau de la tête. Une partie à qui
 * seule sa tête manque n'a que la case de cette tête ({@link #heads}) : ce n'est pas un bloc à poser, sa base la crée.
 */
public final class ProjectorIndex {
	private static final long STALE_TICKS = 2;

	/**
	 * Projection d'une grille du plan d'un projecteur.
	 *
	 * @param carrier       vaisseau qui porte le projecteur (null : grille statique du monde)
	 * @param projectorPos  position de grille du projecteur
	 * @param ship          vaisseau où les blocs se posent (null : monde) : {@code carrier}, ou celui de la tête pour une partie mobile
	 * @param projection    plan placé dans le repère de cette grille
	 * @param shown         cases montrées (couches du projecteur, P9_DESIGN §9.11)
	 * @param link          partie mobile : lien de sa tête (null : grille principale)
	 */
	public record Entry(ProjectorBlockEntity projector, @Nullable ShipEntity carrier, BlockPos projectorPos, @Nullable ShipEntity ship,
		ProjectedPlan projection, ProjectionLayers.Filter shown, @Nullable DockLink link) {
		/** La projection est-elle dans la grille de ce contexte (même vaisseau, ou le monde) ? */
		public boolean onGrid(GridContext context) {
			return context.isShip() ? ship != null && context.ship().orElse(null) == ship : ship == null;
		}

		/** La case {@code cell} du plan, en {@code gridPos}, est-elle montrée ? Masquée, aucune soudeuse ne la commence. */
		public boolean shows(BlockPos gridPos, ProjectedPlan.Cell cell) {
			return shown.cell(gridPos, cell);
		}

		/** Centre du projecteur, repère monde. */
		public Vec3 worldCenter() {
			Vec3 center = Vec3.atCenterOf(projectorPos);
			return carrier == null ? center : carrier.getTransform().toWorld(center);
		}

		/** La grille est-elle toujours là, et la partie mobile toujours sur sa tête ? Un détachement vaut tout de suite, avant le tick suivant. */
		private boolean alive() {
			return ship == null || !ship.isRemoved() && (link == null || ship.dock().linkAt(DockLink.Kind.JOINT, link.selfPos()) == link);
		}
	}

	/**
	 * Tête qu'attend une partie mobile, montrée par les couches du projecteur.
	 *
	 * @param holder projection qui porte sa base
	 * @param base   case de la base, dans la grille de {@code holder}
	 * @param cell   case où naît la tête, devant la base
	 * @param state  tête prévue (état du plan, non tourné)
	 */
	public record Head(Entry holder, BlockPos base, BlockPos cell, BlockState state) {
	}

	/** Projections d'un projecteur, renouvelées à ce tick : grille principale, puis parties mobiles dont la tête est là, puis têtes attendues. */
	private record Listing(Entry main, List<Entry> parts, List<Head> heads, long tick) {
	}

	private static final Map<ServerLevel, LinkedHashMap<ProjectorBlockEntity, Listing>> LEVELS = new HashMap<>();

	private ProjectorIndex() {
	}

	public static void initialize() {
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	/** Inscrit ou renouvelle les projections du projecteur (tick du projecteur, couches changées). */
	static void update(ServerLevel level, Entry main, List<Entry> parts, List<Head> heads) {
		ProjectorBlockEntity projector = main.projector();
		for (Map.Entry<ServerLevel, LinkedHashMap<ProjectorBlockEntity, Listing>> other : LEVELS.entrySet()) {
			if (other.getKey() != level) {
				other.getValue().remove(projector);
			}
		}
		LEVELS.computeIfAbsent(level, key -> new LinkedHashMap<>()).put(projector, new Listing(main, parts, heads, level.getGameTime()));
	}

	public static void remove(ProjectorBlockEntity projector) {
		for (LinkedHashMap<ProjectorBlockEntity, Listing> listings : LEVELS.values()) {
			listings.remove(projector);
		}
	}

	/** Projections actives du niveau (entrées périmées retirées), dans l'ordre d'inscription ; la grille principale avant ses parties. */
	public static List<Entry> entries(Level level) {
		return entries(level, null);
	}

	/** Projections actives dans la grille de ce contexte. */
	public static List<Entry> onGrid(GridContext context) {
		return entries(context.level(), context);
	}

	/** Têtes attendues par les projections actives du niveau. */
	public static List<Head> heads(Level level) {
		List<Head> result = List.of();
		for (Listing listing : listings(level)) {
			for (Head head : listing.heads()) {
				if (head.holder().alive()) {
					result = result.isEmpty() ? new ArrayList<>() : result;
					result.add(head);
				}
			}
		}
		return result;
	}

	/** Projecteurs actifs du niveau, entrées périmées retirées. */
	private static Collection<Listing> listings(Level level) {
		LinkedHashMap<ProjectorBlockEntity, Listing> listings = level instanceof ServerLevel serverLevel ? LEVELS.get(serverLevel) : null;
		if (listings == null || listings.isEmpty()) {
			return List.of();
		}
		long now = level.getGameTime();
		listings.values().removeIf(listing -> listing.main().projector().isRemoved() || now - listing.tick() > STALE_TICKS || !listing.main().alive());
		return listings.values();
	}

	private static List<Entry> entries(Level level, @Nullable GridContext grid) {
		Collection<Listing> listings = listings(level);
		if (listings.isEmpty()) {
			return List.of();
		}
		List<Entry> result = new ArrayList<>();
		for (Listing listing : listings) {
			Entry main = listing.main();
			if (grid == null || main.onGrid(grid)) {
				result.add(main);
			}
			for (Entry part : listing.parts()) {
				if ((grid == null || part.onGrid(grid)) && part.alive()) {
					result.add(part);
				}
			}
		}
		return result;
	}
}
