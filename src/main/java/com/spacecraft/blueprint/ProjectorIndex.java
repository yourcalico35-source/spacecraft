package com.spacecraft.blueprint;

import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Projections actives de chaque niveau (P9_DESIGN §9.4) : les projecteurs qui projettent s'y inscrivent à chaque tick
 * ({@link #update}), et en sortent à l'arrêt, au retrait ou au déchargement ; une entrée qui n'a pas été renouvelée depuis
 * {@value #STALE_TICKS} ticks (block entity déchargée, déplacée par une scission ou une fusion de vaisseau) est oubliée à la
 * lecture. Lu par les soudeuses (à main et de vaisseau), la synchronisation des clients et les tests. Thread du serveur.
 */
public final class ProjectorIndex {
	private static final long STALE_TICKS = 2;

	/**
	 * Projection d'un projecteur.
	 *
	 * @param ship          vaisseau qui porte le projecteur (null : grille statique du monde)
	 * @param projectorPos  position de grille du projecteur
	 * @param projection    plan placé dans le repère de la grille
	 */
	public record Entry(ProjectorBlockEntity projector, @Nullable ShipEntity ship, BlockPos projectorPos, ProjectedPlan projection, long tick) {
		/** La projection est-elle dans la grille de ce contexte (même vaisseau, ou le monde) ? */
		public boolean onGrid(GridContext context) {
			return context.isShip() ? ship != null && context.ship().orElse(null) == ship : ship == null;
		}

		/** Centre du projecteur, repère monde. */
		public Vec3 worldCenter() {
			Vec3 center = Vec3.atCenterOf(projectorPos);
			return ship == null ? center : ship.getTransform().toWorld(center);
		}
	}

	private static final Map<ServerLevel, LinkedHashMap<ProjectorBlockEntity, Entry>> LEVELS = new HashMap<>();

	private ProjectorIndex() {
	}

	public static void initialize() {
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> LEVELS.clear());
	}

	/** Inscrit ou renouvelle la projection du projecteur (tick du projecteur). */
	public static void update(ServerLevel level, ProjectorBlockEntity projector, @Nullable ShipEntity ship, ProjectedPlan projection, long now) {
		for (Map.Entry<ServerLevel, LinkedHashMap<ProjectorBlockEntity, Entry>> other : LEVELS.entrySet()) {
			if (other.getKey() != level) {
				other.getValue().remove(projector);
			}
		}
		LEVELS.computeIfAbsent(level, key -> new LinkedHashMap<>()).put(projector, new Entry(projector, ship, projector.gridPos(), projection, now));
	}

	public static void remove(ProjectorBlockEntity projector) {
		for (LinkedHashMap<ProjectorBlockEntity, Entry> entries : LEVELS.values()) {
			entries.remove(projector);
		}
	}

	/** Projections actives du niveau (entrées périmées retirées), dans l'ordre d'inscription. */
	public static List<Entry> entries(Level level) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return List.of();
		}
		LinkedHashMap<ProjectorBlockEntity, Entry> entries = LEVELS.get(serverLevel);
		if (entries == null || entries.isEmpty()) {
			return List.of();
		}
		long now = serverLevel.getGameTime();
		List<Entry> result = new ArrayList<>(entries.size());
		for (Iterator<Entry> it = entries.values().iterator(); it.hasNext(); ) {
			Entry entry = it.next();
			if (entry.projector().isRemoved() || now - entry.tick() > STALE_TICKS || (entry.ship() != null && entry.ship().isRemoved())) {
				it.remove();
				continue;
			}
			result.add(entry);
		}
		return result;
	}

	/** Projections actives dans la grille de ce contexte. */
	public static List<Entry> onGrid(GridContext context) {
		List<Entry> all = entries(context.level());
		if (all.isEmpty()) {
			return all;
		}
		List<Entry> result = new ArrayList<>();
		for (Entry entry : all) {
			if (entry.onGrid(context)) {
				result.add(entry);
			}
		}
		return result;
	}
}
