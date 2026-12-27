package com.spacecraft.ship.dock;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Contrôle de recouvrement d'un recalage (P8_DESIGN §5.5, étape 3) : aux poses visées, aucun bloc des vaisseaux déplacés ne doit pénétrer
 * le monde ni un autre vaisseau de plus de {@code tolerance} bloc. Deux examens :
 * <ul>
 *   <li>les blocs eux-mêmes ({@link GridOverlap}), dans le sens le plus court, donc aussi un petit obstacle au cœur d'une coque pleine ;</li>
 *   <li>les échantillons de coque, sur la vraie surface des formes d'armure. Un échantillon dans un chunk non chargé compte comme obstrué
 *       (on ne sait pas).</li>
 * </ul>
 *
 * <p>Coût (audit de sécurité de la 0.3.0), sans effet sur la réponse : une section ou une brique d'échantillons loin de tout bloc du monde et
 * de tout vaisseau est passée d'un coup ; le bloc ou la brique qui a buté au dernier essai de la même paire de connecteurs, puis du même
 * vaisseau, est examiné d'abord. Une demande refusée puis répétée ne refait donc pas l'examen tant que le même bloc gêne ; dès qu'il ne
 * gêne plus (retiré, autre pose, autre connecteur), l'examen est complet.
 */
final class DockObstruction {
	/** Marge des boîtes d'approche : l'arrondi d'un point au bord n'en écarte aucun à tort. */
	private static final double ROUNDING = 1.0e-6;

	/** Coût d'un essai, d'un vaisseau voisin, d'une section et d'une brique en plus de leurs points, en points (environ 0,04 µs chacun). */
	private static final int TRY_POINTS = 50;
	private static final int OBSTACLE_POINTS = 15;
	private static final int SECTION_POINTS = 400;
	private static final int BRICK_POINTS = 4;

	/**
	 * Autre vaisseau : pose, blocs, boîte monde, et boîte monde ({@code reach}) hors de laquelle un point n'y pénètre pas de plus que la
	 * tolérance.
	 */
	private record Obstacle(ShipTransform pose, ShipBlockStorage storage, ShipShapes shapes, AABB box, AABB reach) {
	}

	/** Vaisseau déplacé, à sa pose visée, sa boîte monde et les autres vaisseaux qu'il pourrait heurter. */
	private record Moved(int id, ShipTransform pose, ShipBlockStorage storage, ShipShapes shapes, AABB box, HullSamples hull, List<Obstacle> obstacles) {
	}

	/** Ce qui a buté, à examiner d'abord la fois suivante : bloc (ou, s'il est null, brique d'échantillons) du vaisseau déplacé. */
	private record Hint(int ship, @Nullable BlockPos block, int group) {
	}

	/** Indices gardés, les plus anciens oubliés au-delà. */
	private static final int MAX_HINTS = 4_096;

	/** Dernier indice de chaque essai ({@code attempt} de {@link #obstructed}) et de chaque vaisseau déplacé (identifiant d'entité). */
	private final Map<Object, Hint> hints = new LinkedHashMap<>(16, 0.75F, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Object, Hint> eldest) {
			return size() > MAX_HINTS;
		}
	};

	private long examined;
	private @Nullable BlockPos blocking;
	/** Bloc de la source du dernier recouvrement trouvé par {@link #anyHit}. */
	private BlockPos hitSource = BlockPos.ZERO;

	/** Points de coque examinés depuis la création, essais et blocs compris : mesure du travail fait, pour en borner la suite. */
	long examined() {
		return examined;
	}

	/** Case du monde du bloc qui a obstrué le dernier essai (bloc du monde ou d'un autre vaisseau) ; null : zone pas chargée. */
	@Nullable BlockPos blocking() {
		return blocking;
	}

	/**
	 * Vrai si une coque des vaisseaux {@code moved}, aux poses {@code poses}, pénètre le monde ou un autre vaisseau. {@code attempt} : ce
	 * qu'on essaie (paire de connecteurs), pour commencer la fois suivante par le bloc qui a gêné.
	 */
	boolean obstructed(ServerLevel level, List<ShipEntity> moved, List<ShipTransform> poses, double tolerance, Object attempt) {
		Hint hint = search(level, moved, poses, tolerance, attempt);
		if (hint == null) {
			hints.remove(attempt);
			return false;
		}
		hints.put(attempt, hint);
		hints.put(hint.ship(), hint);
		return true;
	}

	/** Premier bloc ou première brique qui bute, ou null. */
	private @Nullable Hint search(ServerLevel level, List<ShipEntity> moved, List<ShipTransform> poses, double tolerance, Object attempt) {
		examined += TRY_POINTS;
		blocking = null;
		Set<ShipEntity> movedSet = Collections.newSetFromMap(new IdentityHashMap<>());
		movedSet.addAll(moved);
		LevelCollisionWorld world = new LevelCollisionWorld(level);
		List<Moved> hulls = new ArrayList<>();
		for (int i = 0; i < moved.size(); i++) {
			ShipEntity ship = moved.get(i);
			ShipTransform pose = poses.get(i);
			var bounds = ship.getStorage().bounds();
			if (bounds == null) {
				continue;
			}
			AABB box = worldBox(pose, bounds, 0.0);
			List<Obstacle> obstacles = new ArrayList<>();
			for (ShipEntity other : ShipManager.get(level).intersecting(box.inflate(0.5))) {
				var blocks = other.getStorage().bounds();
				if (!movedSet.contains(other) && blocks != null) {
					ShipTransform otherPose = other.getTransform();
					obstacles.add(new Obstacle(otherPose, other.getStorage(), new ShipShapes(other.getStorage()), worldBox(otherPose, blocks, 0.0),
						worldBox(otherPose, blocks, tolerance - ROUNDING)));
				}
			}
			// Coque propre du vaisseau (partie 0) : sans défaire les parties du corps d'un groupe dont il est le repère.
			examined += (long) OBSTACLE_POINTS * obstacles.size();
			hulls.add(new Moved(ship.getId(), pose, ship.getStorage(), new ShipShapes(ship.getStorage()), box, ClusterBody.ownHull(ship), obstacles));
		}
		Hint last = hints.get(attempt);
		for (Moved ship : hulls) {
			if (last != null && last.ship() == ship.id() && stillHits(world, ship, last, tolerance)) {
				return last;
			}
		}
		for (Moved ship : hulls) {
			Hint latest = hints.get(ship.id());
			if (latest != null && !latest.equals(last) && stillHits(world, ship, latest, tolerance)) {
				return latest;
			}
		}
		for (Moved ship : hulls) {
			BlockPos block = overlapsWorld(world, ship, tolerance);
			for (int i = 0; block == null && i < ship.obstacles().size(); i++) {
				block = overlaps(ship, ship.obstacles().get(i), tolerance);
			}
			if (block != null) {
				return new Hint(ship.id(), block, -1);
			}
		}
		for (Moved ship : hulls) {
			for (int group = 0; group < ship.hull().groupCount(); group++) {
				if (hits(world, ship, group, tolerance)) {
					return new Hint(ship.id(), null, group);
				}
			}
		}
		return null;
	}

	/** Ce qui avait buté bute-t-il encore, aux poses de cet essai ? */
	private boolean stillHits(LevelCollisionWorld world, Moved ship, Hint hint, double tolerance) {
		return hint.block() != null ? blockHits(world, ship, hint.block(), tolerance)
			: hint.group() < ship.hull().groupCount() && hits(world, ship, hint.group(), tolerance);
	}

	/** Boîte monde de blocs locaux, rentrés de {@code inset}. */
	private static AABB worldBox(ShipTransform pose, BoundingBox blocks, double inset) {
		return pose.toWorldAabb(blocks.minX() + inset, blocks.minY() + inset, blocks.minZ() + inset, blocks.maxX() + 1 - inset,
			blocks.maxY() + 1 - inset, blocks.maxZ() + 1 - inset);
	}

	private static BlockPos cellOf(ShipTransform pose, BlockPos block) {
		Vector3d center = pose.localToWorld(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5, new Vector3d());
		return BlockPos.containing(center.x, center.y, center.z);
	}

	/** Le bloc {@code block} du vaisseau déplacé entre-t-il dans un bloc du monde ou d'un autre vaisseau ? */
	private boolean blockHits(LevelCollisionWorld world, Moved ship, BlockPos block, double tolerance) {
		BlockState state = ship.shapes().stateAt(block.getX(), block.getY(), block.getZ());
		if (state.isAir()) {
			return false;
		}
		GridOverlap ground = new GridOverlap(ship.pose(), ShipTransform.IDENTITY, world::stateAt, null, tolerance);
		boolean found = ground.hits(state, block.getX(), block.getY(), block.getZ());
		examined += ground.examined();
		if (found) {
			blocking = ground.hit();
			return true;
		}
		AABB around = ship.pose().toWorldAabb(block.getX(), block.getY(), block.getZ(), block.getX() + 1, block.getY() + 1, block.getZ() + 1);
		for (Obstacle obstacle : ship.obstacles()) {
			if (!obstacle.box().intersects(around)) {
				continue;
			}
			GridOverlap other = new GridOverlap(ship.pose(), obstacle.pose(), obstacle.shapes()::stateAt, obstacle.storage().bounds(), tolerance);
			found = other.hits(state, block.getX(), block.getY(), block.getZ());
			examined += other.examined();
			if (found) {
				blocking = cellOf(obstacle.pose(), other.hit());
				return true;
			}
		}
		return false;
	}

	/**
	 * Premier bloc du vaisseau entré dans un bloc du monde, ou null. Parcourt les blocs du monde qui sont dans ses bornes, ou ses propres
	 * blocs s'ils sont moins nombreux : dans les deux sens, chacun coûte la lecture de ses voisines.
	 */
	private @Nullable BlockPos overlapsWorld(LevelCollisionWorld world, Moved ship, double tolerance) {
		GridOverlap blocks = new GridOverlap(ship.pose(), ShipTransform.IDENTITY, world::stateAt, null, tolerance);
		GridOverlap ground = new GridOverlap(ShipTransform.IDENTITY, ship.pose(), ship.shapes()::stateAt, ship.storage().bounds(), tolerance);
		LongList cells = groundCells(world, ship, ground, tolerance, blocks.cellsPerBlock());
		if (cells == null) {
			boolean found = anyHit(ship.storage(), ship.pose(), blocks,
				section -> world.scan(Mth.floor(section.minX), Mth.floor(section.minY), Mth.floor(section.minZ), Mth.floor(section.maxX),
					Mth.floor(section.maxY), Mth.floor(section.maxZ)) != CollisionWorld.Region.EMPTY);
			blocking = found ? blocks.hit() : null;
			return found ? hitSource : null;
		}
		BlockPos block = null;
		for (int i = 0; i < cells.size() && block == null; i++) {
			BlockPos cell = BlockPos.of(cells.getLong(i));
			BlockState state = world.stateAt(cell.getX(), cell.getY(), cell.getZ());
			if (state != null && ground.hits(state, cell.getX(), cell.getY(), cell.getZ())) {
				block = ground.hit();
				blocking = cell;
			}
		}
		examined += ground.examined();
		return block;
	}

	/**
	 * Cases pleines du monde dans les bornes du vaisseau, à sa pose ; null si ses blocs, {@code cellsPerBlock} cases chacun, coûtent moins
	 * cher à parcourir. Les sections vides sont passées, et chaque rangée n'est lue qu'entre les bornes (vaisseau de biais dans sa boîte).
	 */
	private @Nullable LongList groundCells(LevelCollisionWorld world, Moved ship, GridOverlap ground, double tolerance, int cellsPerBlock) {
		// Au bord, une case ne peut pas être pénétrée de plus que la tolérance.
		AABB box = ship.box().deflate(tolerance);
		BlockPos min = BlockPos.containing(box.minX, box.minY, box.minZ);
		BlockPos max = BlockPos.containing(box.maxX, box.maxY, box.maxZ);
		int limit = ship.storage().blockCount();
		// Une case lue seulement pour voir si elle est pleine coûte environ un demi-point, une rangée ou une section un de plus.
		long most = examined + (long) limit * (1 + cellsPerBlock);
		LongList cells = new LongArrayList();
		int[] range = new int[2];
		for (int sx = min.getX() >> 4; sx <= max.getX() >> 4; sx++) {
			for (int sz = min.getZ() >> 4; sz <= max.getZ() >> 4; sz++) {
				for (int sy = min.getY() >> 4; sy <= max.getY() >> 4; sy++) {
					examined++;
					if (examined > most) {
						return null;
					}
					if (!ground.sectionInBounds(sx << 4, sy << 4, sz << 4)) {
						continue;
					}
					int minX = Math.max(min.getX(), sx << 4);
					int minY = Math.max(min.getY(), sy << 4);
					int minZ = Math.max(min.getZ(), sz << 4);
					int maxX = Math.min(max.getX(), (sx << 4) + 15);
					int maxY = Math.min(max.getY(), (sy << 4) + 15);
					int maxZ = Math.min(max.getZ(), (sz << 4) + 15);
					if (world.scan(minX, minY, minZ, maxX, maxY, maxZ) == CollisionWorld.Region.EMPTY) {
						continue;
					}
					for (int x = minX; x <= maxX; x++) {
						for (int y = minY; y <= maxY; y++) {
							examined++;
							if (!ground.rowInBounds(x, y, minZ, maxZ - minZ + 1, range)) {
								continue;
							}
							examined += (range[1] - range[0] + 1) / 2;
							for (int z = minZ + range[0]; z <= minZ + range[1]; z++) {
								BlockState state = world.stateAt(x, y, z);
								if (state != null && !state.isAir()) {
									cells.add(BlockPos.asLong(x, y, z));
								}
							}
							if (cells.size() > limit || examined > most) {
								return null;
							}
						}
					}
				}
			}
		}
		return cells;
	}

	/** Premier bloc du vaisseau entré dans un bloc de {@code obstacle}, ou null. Parcourt celui des deux qui a le moins de blocs. */
	private @Nullable BlockPos overlaps(Moved ship, Obstacle obstacle, double tolerance) {
		if (!ship.box().deflate(tolerance).intersects(obstacle.box())) {
			return null;
		}
		if (ship.storage().blockCount() <= obstacle.storage().blockCount()) {
			GridOverlap overlap = new GridOverlap(ship.pose(), obstacle.pose(), obstacle.shapes()::stateAt, obstacle.storage().bounds(), tolerance);
			if (anyHit(ship.storage(), ship.pose(), overlap, section -> section.deflate(tolerance).intersects(obstacle.box()))) {
				blocking = cellOf(obstacle.pose(), overlap.hit());
				return hitSource;
			}
			return null;
		}
		GridOverlap overlap = new GridOverlap(obstacle.pose(), ship.pose(), ship.shapes()::stateAt, ship.storage().bounds(), tolerance);
		if (anyHit(obstacle.storage(), obstacle.pose(), overlap, section -> section.deflate(tolerance).intersects(ship.box()))) {
			blocking = cellOf(obstacle.pose(), hitSource);
			return overlap.hit();
		}
		return null;
	}

	/** Un bloc de {@code source} entre-t-il dans la cible ? Seules les sections dont la boîte monde vérifie {@code near} sont lues. */
	private boolean anyHit(ShipBlockStorage source, ShipTransform pose, GridOverlap overlap, Predicate<AABB> near) {
		long before = overlap.examined();
		try {
			for (LongIterator keys = source.sectionKeys().iterator(); keys.hasNext();) {
				long key = keys.nextLong();
				int ox = SectionPos.sectionToBlockCoord(SectionPos.x(key));
				int oy = SectionPos.sectionToBlockCoord(SectionPos.y(key));
				int oz = SectionPos.sectionToBlockCoord(SectionPos.z(key));
				examined += BRICK_POINTS;
				ShipSection section = source.section(key);
				if (section == null || !near.test(pose.toWorldAabb(ox, oy, oz, ox + 16, oy + 16, oz + 16))) {
					continue;
				}
				examined += SECTION_POINTS;
				for (int index = 0; index < 4_096; index++) {
					int x = index & 15;
					int y = index >> 8;
					int z = index >> 4 & 15;
					BlockState state = section.get(x, y, z);
					if (!state.isAir() && overlap.hits(state, ox + x, oy + y, oz + z)) {
						hitSource = new BlockPos(ox + x, oy + y, oz + z);
						return true;
					}
				}
			}
			return false;
		} finally {
			examined += overlap.examined() - before;
		}
	}

	/** Un échantillon de la brique {@code group} pénètre-t-il le monde ou un autre vaisseau ? */
	private boolean hits(LevelCollisionWorld world, Moved ship, int group, double tolerance) {
		HullSamples hull = ship.hull();
		examined += BRICK_POINTS;
		AABB around = ship.pose().toWorldAabb(hull.groupBound(group, 0), hull.groupBound(group, 1), hull.groupBound(group, 2),
			hull.groupBound(group, 3), hull.groupBound(group, 4), hull.groupBound(group, 5)).inflate(ROUNDING);
		boolean nearWorld = world.scan(Mth.floor(around.minX), Mth.floor(around.minY), Mth.floor(around.minZ), Mth.floor(around.maxX),
			Mth.floor(around.maxY), Mth.floor(around.maxZ)) != CollisionWorld.Region.EMPTY;
		List<Obstacle> obstacles = new ArrayList<>(ship.obstacles());
		obstacles.removeIf(obstacle -> !obstacle.reach().intersects(around));
		if (!nearWorld && obstacles.isEmpty()) {
			return false;
		}
		Vector3d point = new Vector3d();
		Vector3d local = new Vector3d();
		for (int sample = hull.groupStart(group); sample < hull.groupEnd(group); sample++) {
			examined++;
			ship.pose().localToWorld(hull.x(sample), hull.y(sample), hull.z(sample), point);
			if (nearWorld) {
				int x = Mth.floor(point.x);
				int y = Mth.floor(point.y);
				int z = Mth.floor(point.z);
				BlockBoxes boxes = world.boxesAt(x, y, z);
				if (boxes == BlockBoxes.UNKNOWN || depth(boxes, point.x - x, point.y - y, point.z - z) > tolerance) {
					blocking = boxes == BlockBoxes.UNKNOWN ? null : new BlockPos(x, y, z);
					return true;
				}
			}
			for (Obstacle obstacle : obstacles) {
				obstacle.pose().worldToLocal(point, local);
				int lx = Mth.floor(local.x);
				int ly = Mth.floor(local.y);
				int lz = Mth.floor(local.z);
				BlockBoxes boxes = obstacle.shapes().boxesAt(lx, ly, lz);
				if (depth(boxes, local.x - lx, local.y - ly, local.z - lz) > tolerance) {
					blocking = cellOf(obstacle.pose(), new BlockPos(lx, ly, lz));
					return true;
				}
			}
		}
		return false;
	}

	/** Profondeur du point (repère de la case) dans les boîtes : distance à la face la plus proche de la boîte la plus profonde. */
	static double depth(BlockBoxes boxes, double u, double v, double w) {
		double deepest = 0.0;
		for (int i = 0; i < boxes.count(); i++) {
			double minX = boxes.get(i, 0);
			double minY = boxes.get(i, 1);
			double minZ = boxes.get(i, 2);
			double maxX = boxes.get(i, 3);
			double maxY = boxes.get(i, 4);
			double maxZ = boxes.get(i, 5);
			if (u < minX || u > maxX || v < minY || v > maxY || w < minZ || w > maxZ) {
				continue;
			}
			double d = Math.min(Math.min(Math.min(u - minX, maxX - u), Math.min(v - minY, maxY - v)), Math.min(w - minZ, maxZ - w));
			deepest = Math.max(deepest, d);
		}
		return deepest;
	}
}
