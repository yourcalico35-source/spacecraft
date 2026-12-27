package com.spacecraft.tools;

import com.spacecraft.blueprint.ProjectedPlan;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorIndex;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Blocs constructibles dans la sphère de travail d'une soudeuse ou d'une meuleuse de vaisseau (P9_DESIGN §7.3, §7.4) : blocs
 * du monde (grilles statiques, lecture non chargeante : {@code getChunkNow}, règle R5) et blocs de tous les vaisseaux dont la
 * boîte monde touche la sphère (centre ramené dans leur repère local : une rotation conserve les distances). Triés du plus
 * proche de la face avant de l'outil au plus lointain, positions en dernier recours (ordre déterministe).
 */
final class ToolTargetScan {
	/**
	 * Bloc candidat.
	 *
	 * @param context     contexte de la grille qui le porte (monde : grille statique à cette position)
	 * @param gridPos     position dans cette grille (monde : position monde ; vaisseau : position locale)
	 * @param ship        vaisseau qui le porte, ou null (monde)
	 * @param worldPos    case du monde qui contient son centre (événements de protection)
	 * @param worldCenter centre du bloc, repère monde (effets, ordre)
	 * @param distanceSqr carré de la distance de son centre à la face avant de l'outil
	 * @param ownGrid     bloc de la grille même de l'outil (son vaisseau, ou sa grille statique)
	 * @param key         clé des accords des protections
	 * @param projected   case libre d'une projection (P9, lot 5) : squelette à poser, pas un bloc à souder
	 * @param part        case projetée d'une partie mobile (§9.12), sa tête comprise : refusée si la place est prise
	 * @param head        case projetée où une partie mobile attend sa tête, à demander à sa base ({@code context} est la grille de celle-ci) ;
	 *                    null : un bloc comme un autre
	 */
	record Target(GridContext context, BlockPos gridPos, @Nullable ShipEntity ship, BlockPos worldPos, Vec3 worldCenter, double distanceSqr,
		boolean ownGrid, ShipToolBlockEntity.TargetKey key, boolean projected, boolean part, ProjectorIndex.@Nullable Head head) {
		Target(GridContext context, BlockPos gridPos, @Nullable ShipEntity ship, BlockPos worldPos, Vec3 worldCenter, double distanceSqr, boolean ownGrid,
			ShipToolBlockEntity.TargetKey key, boolean projected, boolean part) {
			this(context, gridPos, ship, worldPos, worldCenter, distanceSqr, ownGrid, key, projected, part, null);
		}

		BlockGrid grid() {
			return context.grid();
		}

		/**
		 * Même grille, autre case {@code cell} : case réellement modifiée (case principale d'une porte de 2 blocs visée par sa
		 * moitié haute, case à poser d'une projection). Accords des protections et dédoublonnage se font sur elle.
		 */
		Target at(BlockPos cell) {
			if (cell.equals(gridPos)) {
				return this;
			}
			Vec3 center = context.toWorld(Vec3.atCenterOf(cell));
			BlockPos world = ship == null ? cell.immutable() : BlockPos.containing(center);
			return new Target(context, cell.immutable(), ship, world, center, distanceSqr, ownGrid, new ShipToolBlockEntity.TargetKey(key.ship(),
				cell.asLong()), projected, part, head);
		}

		/** Impact monde « vu de l'outil » pour {@code UseBlockCallback} : centre du bloc, face tournée vers l'outil. */
		BlockHitResult hit(Vec3 toolFront) {
			Vec3 toward = toolFront.subtract(worldCenter);
			Direction face = toward.lengthSqr() < 1.0e-9 ? Direction.UP : Direction.getApproximateNearest(toward);
			return new BlockHitResult(worldCenter, face, worldPos, false);
		}
	}

	private ToolTargetScan() {
	}

	/** Centre de la face avant de l'outil, repère monde. */
	static Vec3 front(ShipToolBlockEntity tool, GridContext context) {
		return context.toWorld(ToolVolume.front(tool.gridPos(), tool.facing()));
	}

	/** Centre de la sphère de travail (soudeuse, meuleuse ; foreuse : centre de sa zone, voir {@code ShipDrill#zone}), repère monde. */
	static Vec3 center(ShipToolBlockEntity tool, GridContext context) {
		BlockDefinitions.ShipToolDefinition def = tool.kind().definition();
		return context.toWorld(ToolVolume.center(tool.gridPos(), tool.facing(), def.forward()));
	}

	/** Blocs constructibles de la sphère dont l'état passe {@code filter}, du plus proche au plus lointain. */
	static List<Target> constructibles(ShipToolBlockEntity tool, GridContext context, Predicate<BlockState> filter) {
		ServerLevel level = (ServerLevel) context.level();
		double radius = tool.kind().definition().radius();
		Vec3 center = center(tool, context);
		Vec3 front = front(tool, context);
		ShipEntity ownShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		List<Target> targets = new ArrayList<>();

		StaticGridManager grids = null;
		for (BlockPos cell : ToolVolume.cells(center, radius)) {
			LevelChunk chunk = level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4);
			if (chunk == null) {
				continue;
			}
			BlockState state = chunk.getBlockState(cell);
			if (state.isAir() || ConstructionDefinitions.get(state) == null || !filter.test(state)) {
				continue;
			}
			if (grids == null) {
				grids = StaticGridManager.get(level);
			}
			GridContext worldContext = grids.contextAt(cell);
			Vec3 worldCenter = Vec3.atCenterOf(cell);
			boolean own = !context.isShip() && worldContext.grid() == context.grid();
			targets.add(new Target(worldContext, cell, null, cell, worldCenter, worldCenter.distanceToSqr(front), own,
				new ShipToolBlockEntity.TargetKey(null, cell.asLong()), false, false));
		}

		for (ShipEntity ship : ShipManager.get(level).intersecting(AABB.ofSize(center, 2.0 * radius, 2.0 * radius, 2.0 * radius))) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			GridContext shipContext = ship.gridContext();
			if (shipContext == null) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			for (BlockPos cell : ToolVolume.cells(pose.toLocal(center), radius)) {
				BlockState state = ship.getBlockState(cell);
				if (state.isAir() || ConstructionDefinitions.get(state) == null || !filter.test(state)) {
					continue;
				}
				Vec3 worldCenter = pose.toWorld(Vec3.atCenterOf(cell));
				targets.add(new Target(shipContext, cell, ship, BlockPos.containing(worldCenter), worldCenter, worldCenter.distanceToSqr(front),
					ship == ownShip, new ShipToolBlockEntity.TargetKey(ship.getUUID(), cell.asLong()), false, false));
			}
		}
		targets.sort(ORDER);
		return targets;
	}

	/** Ordre de travail : distance à la face avant de l'outil, puis vaisseau, puis position (déterministe). */
	static final Comparator<Target> ORDER = Comparator.comparingDouble(Target::distanceSqr)
		.thenComparing(target -> target.ship() == null ? "" : target.ship().getStringUUID())
		.thenComparingLong(target -> target.gridPos().asLong());

	/**
	 * Reprend le balayage des cases de parties mobiles à {@code resume}, la première que le tick précédent n'a pas pu examiner : celles qui la
	 * précèdent passent en fin de liste, toutes les autres cibles gardent leur rang. {@code resume} absente : ordre inchangé.
	 */
	static List<Target> resumeAt(List<Target> targets, ShipToolBlockEntity.TargetKey resume) {
		List<Target> seen = new ArrayList<>();
		List<Target> ordered = new ArrayList<>(targets.size());
		boolean found = false;
		for (Target target : targets) {
			found |= target.part() && target.key().equals(resume);
			(target.part() && !found ? seen : ordered).add(target);
		}
		if (!found) {
			return targets;
		}
		ordered.addAll(seen);
		return ordered;
	}

	/**
	 * Cases projetées constructibles de la sphère (P9, lot 5, §9.4) : pour chaque projection active du niveau dont la boîte
	 * touche la sphère (dans le repère de sa grille : le monde, ou le vaisseau qui porte le projecteur), les cases de la sphère
	 * où {@link ProjectionService#buildableAt} accepte un squelette, couches masquées exclues. Lecture non chargeante.
	 */
	static List<Target> projected(ShipToolBlockEntity tool, GridContext context) {
		List<ProjectorIndex.Entry> entries = ProjectorIndex.entries(context.level());
		if (entries.isEmpty()) {
			return List.of();
		}
		ServerLevel level = (ServerLevel) context.level();
		double radius = tool.kind().definition().radius();
		Vec3 center = center(tool, context);
		Vec3 front = front(tool, context);
		ShipEntity ownShip = context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
		List<Target> targets = new ArrayList<>();
		StaticGridManager grids = null;
		for (ProjectorIndex.Entry entry : entries) {
			ShipEntity ship = entry.ship();
			GridContext gridContext;
			Vec3 localCenter;
			if (ship == null) {
				if (grids == null) {
					grids = StaticGridManager.get(level);
				}
				gridContext = null;
				localCenter = center;
			} else {
				if (ship.isUnreadable() || ship.gridContext() == null) {
					continue;
				}
				gridContext = ship.gridContext();
				localCenter = ship.getTransform().toLocal(center);
			}
			BoundingBox bounds = entry.projection().gridBounds();
			if (localCenter.x + radius < bounds.minX() || localCenter.x - radius > bounds.maxX() + 1
				|| localCenter.y + radius < bounds.minY() || localCenter.y - radius > bounds.maxY() + 1
				|| localCenter.z + radius < bounds.minZ() || localCenter.z - radius > bounds.maxZ() + 1) {
				continue;
			}
			// Une case projetée secondaire (cellule d'un assembleur, moitié haute d'une porte) se pose par sa case principale, même
			// hors de la sphère : chaque bloc n'est proposé qu'une fois, à la distance de sa case la plus proche dans la sphère.
			LongOpenHashSet seen = null;
			for (BlockPos cell : ToolVolume.cells(localCenter, radius)) {
				ProjectedPlan.Cell planned = entry.projection().cellAt(cell);
				if (planned == null || !entry.shows(cell, planned)) {
					continue;
				}
				GridContext cellContext = gridContext != null ? gridContext : grids.contextAt(cell);
				BlockPos placed = ProjectionService.placementCell(cellContext, cell);
				if (seen == null) {
					seen = new LongOpenHashSet();
				}
				if (!seen.add(placed.asLong()) || ProjectionService.buildableAt(cellContext, placed) == null) {
					continue;
				}
				Vec3 worldCenter = ship == null ? Vec3.atCenterOf(cell) : ship.getTransform().toWorld(Vec3.atCenterOf(cell));
				boolean own = ship != null ? ship == ownShip : !context.isShip() && cellContext.grid() == context.grid();
				Target target = new Target(cellContext, cell, ship, BlockPos.containing(worldCenter), worldCenter, worldCenter.distanceToSqr(front), own,
					new ShipToolBlockEntity.TargetKey(ship == null ? null : ship.getUUID(), cell.asLong()), true, entry.projection().index() != 0);
				targets.add(target.at(placed));
			}
		}
		addHeads(level, context, center, front, radius, targets);
		return targets;
	}

	/** Têtes qu'attendent des parties mobiles (P9_DESIGN §9.12), dans la sphère : base là, en état et sans tête. */
	private static void addHeads(ServerLevel level, GridContext context, Vec3 center, Vec3 front, double radius, List<Target> targets) {
		for (ProjectorIndex.Head head : ProjectorIndex.heads(level)) {
			ShipEntity ship = head.holder().ship();
			Vec3 cell = Vec3.atCenterOf(head.cell());
			Vec3 worldCenter = ship == null ? cell : ship.getTransform().toWorld(cell);
			if (worldCenter.distanceToSqr(center) >= radius * radius || ship != null && ship.isUnreadable()) {
				continue;
			}
			ProjectionService.HeadSlot slot = ProjectionService.headSlot(head);
			GridContext grid = slot == null || !slot.base().isFunctional() ? null : slot.base().gridContext();
			if (grid == null) {
				continue;
			}
			boolean own = ship != null ? context.ship().orElse(null) == ship : !context.isShip() && grid.grid() == context.grid();
			targets.add(new Target(grid, head.cell(), ship, BlockPos.containing(worldCenter), worldCenter, worldCenter.distanceToSqr(front), own,
				new ShipToolBlockEntity.TargetKey(ship == null ? null : ship.getUUID(), head.cell().asLong()), true, true, head));
		}
	}
}
