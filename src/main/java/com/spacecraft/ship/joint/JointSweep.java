package com.spacecraft.ship.joint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.dock.ClusterBody;
import com.spacecraft.ship.dock.ClusterJoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;

/**
 * Obstruction d'un pas articulaire (P9_DESIGN §5.5, étape 5, D3) : <b>l'articulation s'arrête, elle ne pousse pas</b>. La
 * sous-arborescence mobile est balayée de θ à θ' (côté base supposé fixe pendant le pas), en {@code k} segments d'au plus
 * {@value #STEP_BLOCKS} bloc de déplacement pour l'échantillon le plus éloigné de l'axe ; à chaque segment, chaque
 * échantillon de coque d'un membre mobile est testé contre :
 * <ul>
 *   <li>le monde, lu sans chargement (un chunk absent compte comme obstacle : on ne sait pas) ;</li>
 *   <li>les autres vaisseaux et les membres du groupe hors de la sous-arborescence (formes de leurs blocs) ;</li>
 *   <li>les boîtes des joueurs attachés à un membre hors de la sous-arborescence.</li>
 * </ul>
 * Pénétration tolérée {@value #TOLERANCE} bloc (une face qui affleure une face n'est pas un contact). Paire exemptée : les
 * échantillons de la case de la tête contre la case de la base (la charnière tourne dans sa case). Au premier segment
 * obstrué, recherche par dichotomie de la dernière valeur libre ({@value #REFINE_STEPS} itérations). Au-delà de
 * {@link JointSettings#sweepMaxSamples} échantillons par segment, un échantillon sur {@code n} est testé (journalisé une
 * fois). Les entités non attachées ne bloquent pas : {@code ShipPusher} les écarte après le mouvement.
 */
public final class JointSweep {
	/** Déplacement maximal d'un échantillon par segment (blocs). */
	static final double STEP_BLOCKS = 0.25;
	/** Pénétration tolérée (blocs). */
	public static final double TOLERANCE = 0.01;
	static final int REFINE_STEPS = 6;
	private static boolean warnedSamples;

	private JointSweep() {
	}

	/** Membre mobile : vaisseau, transformation vers l'enfant de l'articulation, échantillons de coque. */
	private record Moving(ShipEntity ship, LocalTransform toChild, HullSamples hull, int stride) {
	}

	/**
	 * Valeur la plus proche de {@code to}, entre {@code from} et {@code to}, que la sous-arborescence {@code moving} peut
	 * atteindre sans obstruction ; {@code to} si le chemin est libre, {@code from} si le premier segment est obstrué.
	 *
	 * @param parentWorld repère local du parent de l'enfant de l'articulation → monde (identité pour une base du monde)
	 */
	public static double sweep(ServerLevel level, ShipCluster cluster, ClusterJoint joint, List<ShipEntity> moving, LocalTransform parentWorld,
			double from, double to) {
		if (from == to || moving.isEmpty()) {
			return to;
		}
		ShipEntity child = joint.child() != null ? joint.child() : joint.head();
		LocalTransform childTransform = cluster.transformOf(child);
		List<Moving> members = new ArrayList<>(moving.size());
		int totalSamples = 0;
		double reach = 0.0;
		for (ShipEntity ship : moving) {
			HullSamples hull = ClusterBody.ownHull(ship);
			if (hull.isEmpty()) {
				continue;
			}
			LocalTransform toChild = childTransform.inverse().compose(cluster.transformOf(ship));
			members.add(new Moving(ship, toChild, hull, 1));
			totalSamples += hull.size();
			reach = Math.max(reach, reach(joint, toChild, ship));
		}
		if (members.isEmpty()) {
			return to;
		}
		int stride = 1;
		if (totalSamples > JointSettings.sweepMaxSamples) {
			stride = Mth.ceil((double) totalSamples / JointSettings.sweepMaxSamples);
			if (!warnedSamples) {
				warnedSamples = true;
				SpaceCraft.LOGGER.info("Articulation {} : {} échantillons de coque à balayer, un sur {} testé (réglage sweepMaxSamples = {})", joint,
					totalSamples, stride, JointSettings.sweepMaxSamples);
			}
			List<Moving> strided = new ArrayList<>(members.size());
			for (Moving member : members) {
				strided.add(new Moving(member.ship(), member.toChild(), member.hull(), stride));
			}
			members = strided;
		}
		double delta = to - from;
		double travel = joint.axis().kind().rotates() ? Math.abs(delta) * reach : Math.abs(delta);
		int segments = Math.max(1, Mth.ceil(travel / STEP_BLOCKS));
		Obstacles obstacles = Obstacles.collect(level, cluster, joint, moving, members, parentWorld, from, to);
		double free = from;
		for (int segment = 1; segment <= segments; segment++) {
			double value = from + delta * segment / segments;
			if (obstacles.hit(members, joint, parentWorld, value)) {
				double hit = value;
				for (int i = 0; i < REFINE_STEPS; i++) {
					double middle = 0.5 * (free + hit);
					if (obstacles.hit(members, joint, parentWorld, middle)) {
						hit = middle;
					} else {
						free = middle;
					}
				}
				return free;
			}
			free = value;
		}
		return to;
	}

	/** Plus grande distance à l'axe d'un coin des blocs d'un membre (repère de la base). */
	private static double reach(ClusterJoint joint, LocalTransform toChild, ShipEntity ship) {
		BoundingBox bounds = ship.getStorage().bounds();
		if (bounds == null) {
			return 0.0;
		}
		LocalTransform toBase = joint.childIsHead() || joint.child() == null ? joint.headToBase(0.0).compose(toChild)
			: toChild;
		Vector3d corner = new Vector3d();
		Vector3d axis = new Vector3d(joint.axis().axis());
		double best = 0.0;
		for (int i = 0; i < 8; i++) {
			toBase.apply((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
				(i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1, corner);
			corner.sub(joint.axis().origin());
			double along = corner.dot(axis);
			best = Math.max(best, Math.sqrt(Math.max(0.0, corner.lengthSquared() - along * along)));
		}
		return best + 1.0;
	}

	/** Repère local de l'enfant → monde à la valeur {@code value}. */
	static LocalTransform childWorld(ClusterJoint joint, LocalTransform parentWorld, double value) {
		return parentWorld.compose(joint.child() == null ? joint.headToBase(value) : joint.childToParent(value));
	}

	/** Obstacles d'un pas : monde, vaisseaux (autres et membres fixes du groupe), joueurs attachés aux membres fixes. */
	private static final class Obstacles {
		private final CollisionWorld world;
		private final boolean worldBlocks;
		private final List<ShipEntity> ships;
		private final List<AABB> players;
		private final ShipEntity head;
		private final BlockPos headPos;
		private final ShipEntity base;
		private final BlockPos basePos;
		private final boolean unavailable;
		/** Formes des vaisseaux obstacles, créées au premier test (petits caches de sections). */
		private @org.jspecify.annotations.Nullable List<ShipShapes> shapes;

		private Obstacles(CollisionWorld world, boolean worldBlocks, boolean unavailable, List<ShipEntity> ships, List<AABB> players, ClusterJoint joint) {
			this.world = world;
			this.worldBlocks = worldBlocks;
			this.unavailable = unavailable;
			this.ships = ships;
			this.players = players;
			this.head = joint.head();
			this.headPos = joint.headPos();
			this.base = joint.base();
			this.basePos = joint.basePos();
		}

		static Obstacles collect(ServerLevel level, ShipCluster cluster, ClusterJoint joint, List<ShipEntity> moving, List<Moving> members,
				LocalTransform parentWorld, double from, double to) {
			// Boîte balayée : boîtes des membres mobiles aux deux extrémités et au milieu, élargies d'un bloc.
			AABB swept = null;
			for (double value : new double[] {from, 0.5 * (from + to), to}) {
				LocalTransform childWorld = childWorld(joint, parentWorld, value);
				for (Moving member : members) {
					BoundingBox bounds = member.ship().getStorage().bounds();
					if (bounds == null) {
						continue;
					}
					LocalTransform world = childWorld.compose(member.toChild());
					AABB box = worldAabb(world, bounds);
					swept = swept == null ? box : swept.minmax(box);
				}
			}
			if (swept == null) {
				return new Obstacles(LevelCollisionWorld.forSimulation(level), false, false, List.of(), List.of(), joint);
			}
			double margin = joint.axis().kind().rotates() ? 1.0 + Math.abs(to - from) * 2.0 : 1.0;
			swept = swept.inflate(margin);
			// Comme pour la physique : un chunk dont les entités ne sont pas encore chargées compte comme obstacle (une tête qui y
			// entrerait serait masquée par vanilla et perdue pour son groupe).
			LevelCollisionWorld world = LevelCollisionWorld.forSimulation(level);
			CollisionWorld.Region region = world.scan(Mth.floor(swept.minX), Mth.floor(swept.minY), Mth.floor(swept.minZ), Mth.floor(swept.maxX),
				Mth.floor(swept.maxY), Mth.floor(swept.maxZ));
			Set<ShipEntity> movingSet = Collections.newSetFromMap(new IdentityHashMap<>());
			movingSet.addAll(moving);
			List<ShipEntity> ships = new ArrayList<>();
			for (ShipEntity other : ShipManager.get(level).intersecting(swept)) {
				if (!movingSet.contains(other) && !other.isRemoved() && !other.getStorage().isEmpty()) {
					ships.add(other);
				}
			}
			List<AABB> players = new ArrayList<>();
			for (ShipEntity member : cluster.members()) {
				if (movingSet.contains(member)) {
					continue;
				}
				for (ServerPlayer player : ServerShipAttachments.attachedTo(member)) {
					if (player.getBoundingBox().intersects(swept)) {
						players.add(player.getBoundingBox().deflate(TOLERANCE));
					}
				}
			}
			return new Obstacles(world, region == CollisionWorld.Region.BLOCKS, region == CollisionWorld.Region.UNAVAILABLE, ships, players, joint);
		}

		private static AABB worldAabb(LocalTransform transform, BoundingBox bounds) {
			Vector3d corner = new Vector3d();
			double minX = Double.MAX_VALUE;
			double minY = Double.MAX_VALUE;
			double minZ = Double.MAX_VALUE;
			double maxX = -Double.MAX_VALUE;
			double maxY = -Double.MAX_VALUE;
			double maxZ = -Double.MAX_VALUE;
			for (int i = 0; i < 8; i++) {
				transform.apply((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
					(i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1, corner);
				minX = Math.min(minX, corner.x);
				minY = Math.min(minY, corner.y);
				minZ = Math.min(minZ, corner.z);
				maxX = Math.max(maxX, corner.x);
				maxY = Math.max(maxY, corner.y);
				maxZ = Math.max(maxZ, corner.z);
			}
			return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
		}

		/** Un échantillon d'un membre mobile pénètre un obstacle à la valeur {@code value}. */
		boolean hit(List<Moving> members, ClusterJoint joint, LocalTransform parentWorld, double value) {
			if (unavailable) {
				return true;
			}
			if (!worldBlocks && ships.isEmpty() && players.isEmpty()) {
				return false;
			}
			LocalTransform childWorld = childWorld(joint, parentWorld, value);
			Vector3d point = new Vector3d();
			Vector3d local = new Vector3d();
			if (shapes == null) {
				shapes = new ArrayList<>(ships.size());
				for (ShipEntity ship : ships) {
					shapes.add(new ShipShapes(ship.getStorage()));
				}
			}
			for (Moving member : members) {
				LocalTransform world = childWorld.compose(member.toChild());
				HullSamples hull = member.hull();
				boolean isHead = member.ship() == head;
				for (int sample = 0; sample < hull.size(); sample += member.stride()) {
					double sx = hull.x(sample);
					double sy = hull.y(sample);
					double sz = hull.z(sample);
					// Échantillon de la case de la tête (faces comprises : un échantillon de coque est sur la surface du bloc) :
					// exempté contre la case de la base.
					boolean headCell = isHead && inCell(sx, headPos.getX()) && inCell(sy, headPos.getY()) && inCell(sz, headPos.getZ());
					world.apply(sx, sy, sz, point);
					if (worldBlocks) {
						int x = Mth.floor(point.x);
						int y = Mth.floor(point.y);
						int z = Mth.floor(point.z);
						BlockBoxes boxes = world(x, y, z);
						if (boxes == BlockBoxes.UNKNOWN) {
							return true;
						}
						if (!(headCell && base == null && x == basePos.getX() && y == basePos.getY() && z == basePos.getZ())
							&& depth(boxes, point.x - x, point.y - y, point.z - z) > TOLERANCE) {
							return true;
						}
					}
					for (int i = 0; i < ships.size(); i++) {
						ShipEntity other = ships.get(i);
						other.getTransform().worldToLocal(point, local);
						int lx = Mth.floor(local.x);
						int ly = Mth.floor(local.y);
						int lz = Mth.floor(local.z);
						if (headCell && other == base && lx == basePos.getX() && ly == basePos.getY() && lz == basePos.getZ()) {
							continue;
						}
						if (depth(shapes.get(i).boxesAt(lx, ly, lz), local.x - lx, local.y - ly, local.z - lz) > TOLERANCE) {
							return true;
						}
					}
					for (AABB player : players) {
						if (player.contains(point.x, point.y, point.z)) {
							return true;
						}
					}
				}
			}
			return false;
		}

		private BlockBoxes world(int x, int y, int z) {
			return world.boxesAt(x, y, z);
		}

		private static boolean inCell(double coordinate, int cell) {
			return coordinate >= cell - 1.0e-9 && coordinate <= cell + 1.0 + 1.0e-9;
		}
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
