package com.spacecraft.client.camera;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;

/**
 * Collisions de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 4, refaite après revue) : tout se décide au <b>point voulu</b>
 * W = pivot − avant·distance voulue, jamais à la valeur courante du ressort de distance (résultat indépendant du taux d'images).
 * <ul>
 *   <li>Segment pivot → W libre (terrain en forme visuelle, coques de tous les vaisseaux sauf la cible, porteur compris) et W
 *       libre : la caméra va où elle veut le long du segment.</li>
 *   <li>Segment obstrué : W n'est accepté que s'il est libre et <b>à l'air libre</b> — dans une dimension avec ciel, au-dessus de
 *       la heightmap {@code MOTION_BLOCKING} et sans bloc de vaisseau (autre que la cible) au-dessus de lui ; sans ciel (espace,
 *       Nether, End), dans le vide : au moins {@value #OPEN_SPACE_MISSES} des 6 rayons d'axe de {@value #OPEN_SPACE_RAY} blocs ne
 *       touchent ni terrain ni vaisseau. Derrière une montagne à l'air libre, la caméra reste donc où le joueur l'a mise (le halo
 *       montre la cible cachée). Sinon, <b>recul vanilla</b> : premier obstacle côté pivot, moins {@value #MARGIN} bloc. Une galerie
 *       de mine, une grotte fermée, une salle fermée d'un vaisseau (porteur compris) ne reçoivent jamais la caméra.</li>
 *   <li>Entre le premier obstacle côté pivot et le dernier côté W, la caméra ne s'arrête jamais : la plage obstruée est sautée
 *       pendant un zoom ou une orbite (pas de vue de l'intérieur de la roche ni des grottes qu'elle contient).</li>
 * </ul>
 * Le vaisseau cible (au poste) n'est jamais un obstacle : sa distance minimale ({@code OrbitLimits#vehicleMin}) place déjà la
 * caméra hors de sa sphère englobante. Sans allocation sur le chemin courant (segment libre, blocs pleins ou vides) ; les formes
 * partielles, les coques de vaisseau et le vide de l'espace allouent, sur des images rares.
 */
final class CameraCollision {
	/** Demi-côté du cube de sonde autour de la caméra (blocs), comme le décalage des rayons vanilla. */
	static final double PROBE = 0.1;
	/** Distance gardée avant un obstacle le long de la droite (blocs) : sonde, plan proche, marge. */
	static final double MARGIN = 0.2;
	/** Vide de l'espace : longueur des rayons d'axe et nombre de rayons qui ne touchent rien. */
	static final double OPEN_SPACE_RAY = 16.0;
	static final int OPEN_SPACE_MISSES = 5;
	/** Recherche d'un point libre le long de la droite près d'une paroi (blocs) : pas, portée, dichotomies. */
	private static final double NUDGE_STEP = 0.05;
	private static final double NUDGE_RANGE = 1.0;
	private static final int BISECTIONS = 6;
	/**
	 * Blocs de vaisseau qui obstruent ({@link CameraOccluders}) : les vitres laissent voir, comme le verre en forme visuelle ; les
	 * cases pleines d'un bloc à empreinte en relief ({@code noOcclusion} pour leur éclairage) obstruent, comme l'armure.
	 */
	private static final Predicate<BlockState> OCCLUDING = CameraOccluders::occludes;
	private static final double NONE = Double.POSITIVE_INFINITY;

	private static final BlockPos.MutableBlockPos CURSOR = new BlockPos.MutableBlockPos();
	private static final Vector3d LOCAL = new Vector3d();

	// --- Résultat de l'image ---------------------------------------------------------------------------
	/** Fin de la plage libre côté pivot : la caméra peut se tenir dans [0 ; near]. */
	private static double near;
	/** Début de la plage libre côté W (si W est accepté derrière un obstacle) : [far ; distance voulue]. */
	private static double far;
	private static boolean obstructed;
	private static boolean accepted;
	/** Compteurs (tests) : images au segment obstrué, dont W accepté à l'air libre ; sauts de la plage obstruée. */
	static int obstructedFrames;
	static int acceptedFrames;
	static int skips;

	/**
	 * Vaisseaux proches du segment pivot → W de l'image et leur pose de rendu (la caméra suit la pose de rendu), relevés une fois par
	 * image dans des tableaux préalloués : ceux dont l'AABB contient W d'abord, puis les plus proches de W.
	 */
	private static final int MAX_NEAR = 16;
	private static final ShipEntity[] NEAR_SHIPS = new ShipEntity[MAX_NEAR];
	private static final ShipTransform[] NEAR_POSES = new ShipTransform[MAX_NEAR];
	private static final double[] NEAR_SCORES = new double[MAX_NEAR];
	private static int nearCount;
	private static int targetShipId = -1;

	private CameraCollision() {
	}

	/** Oubli de l'image précédente et des vaisseaux relevés (entrée, changement de niveau, déconnexion : pas de niveau retenu). */
	static void reset() {
		clearShips();
		near = 0.0;
		far = 0.0;
		obstructed = false;
		accepted = true;
	}

	/** Le segment pivot → point voulu de la dernière image était-il obstrué ? Le point voulu était-il accepté ? (tests) */
	static boolean obstructed() {
		return obstructed;
	}

	static boolean accepted() {
		return accepted;
	}

	/**
	 * Évalue le segment pivot {@code p} → point voulu {@code p − f·wanted} : obstruction, acceptation de W, plages libres. Puis
	 * {@link #allowed}, {@link #near()}, {@link #far()} pour le ressort de distance.
	 */
	static void evaluate(Level level, OrbitTargets.Target target, double px, double py, double pz, double fx, double fy, double fz,
		double wanted, float partialTicks) {
		targetShipId = target.shipId;
		lastPartialTicks = partialTicks;
		double wx = px - fx * wanted;
		double wy = py - fy * wanted;
		double wz = pz - fz * wanted;
		gatherShips(level, px, py, pz, wx, wy, wz, partialTicks);
		double hit = firstObstacle(level, px, py, pz, wx, wy, wz);
		boolean wFree = !blocked(level, wx, wy, wz);
		if (hit == NONE && wFree) {
			obstructed = false;
			accepted = true;
			near = wanted;
			far = wanted;
			return;
		}
		obstructedFrames++;
		obstructed = true;
		// Plage libre côté pivot : jusqu'au premier obstacle, moins la marge, cube de sonde libre.
		near = hit == NONE ? wanted : Math.max(0.0, hit * wanted - MARGIN);
		near = nudge(level, px, py, pz, -fx, -fy, -fz, near, -1.0, 0.0);
		accepted = wFree && openAir(level, wx, wy, wz);
		if (!accepted) {
			far = near;
			return;
		}
		acceptedFrames++;
		// Plage libre côté W : depuis W vers le pivot, jusqu'au premier obstacle, plus la marge.
		double back = firstObstacle(level, wx, wy, wz, px, py, pz);
		far = back == NONE ? near : Math.min(wanted, wanted - back * wanted + MARGIN);
		far = nudge(level, px, py, pz, -fx, -fy, -fz, Math.max(far, near), 1.0, wanted);
	}

	/** Distance permise par la dernière évaluation : la distance voulue si W est accepté, sinon le recul vanilla. */
	static double allowed(double wanted) {
		return accepted ? wanted : near;
	}

	/**
	 * Distance du ressort ramenée hors de la plage obstruée ]near ; far[ : en s'éloignant ({@code moving} positif), elle saute au
	 * début de la plage libre côté W ; en se rapprochant, à la fin de la plage côté pivot.
	 */
	static double skipObstructed(double distance, double previous) {
		if (!obstructed || !accepted || distance <= near || distance >= far) {
			return distance;
		}
		skips++;
		return distance >= previous ? far : near;
	}

	// --- Point voulu à l'air libre -------------------------------------------------------------------------

	/**
	 * W est-il à l'air libre ? Avec ciel : au-dessus de la heightmap {@code MOTION_BLOCKING} et sans bloc de vaisseau (autre que la
	 * cible) au-dessus de lui. Sans ciel : au moins {@value #OPEN_SPACE_MISSES} des 6 rayons d'axe dans le vide.
	 */
	private static boolean openAir(Level level, double x, double y, double z) {
		if (level.dimensionType().hasSkyLight()) {
			if (y < level.getHeight(Heightmap.Types.MOTION_BLOCKING, Mth.floor(x), Mth.floor(z))) {
				return false;
			}
			return !shipAbove(level, x, y, z);
		}
		int misses = 0;
		for (int axis = 0; axis < 6; axis++) {
			double ray = ((axis & 1) == 0 ? 1.0 : -1.0) * OPEN_SPACE_RAY;
			double tx = x + (axis < 2 ? ray : 0.0);
			double ty = y + (axis >= 2 && axis < 4 ? ray : 0.0);
			double tz = z + (axis >= 4 ? ray : 0.0);
			if (terrainHit(level, x, y, z, tx, ty, tz) == NONE && anyShipHit(level, x, y, z, tx, ty, tz) == NONE) {
				misses++;
			} else if (axis + 1 - misses > 6 - OPEN_SPACE_MISSES) {
				return false;
			}
		}
		return misses >= OPEN_SPACE_MISSES;
	}

	/** Un bloc occultant d'un vaisseau autre que la cible est-il à la verticale au-dessus de W ? */
	private static boolean shipAbove(Level level, double x, double y, double z) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return false;
		}
		for (ShipEntity ship : ships.ships()) {
			AABB box = ship.getWorldBounds();
			double m = margin(ship);
			if (ship.isRemoved() || ship.getId() == targetShipId || box.maxY + m < y || x < box.minX - m || x > box.maxX + m || z < box.minZ - m
				|| z > box.maxZ + m) {
				continue;
			}
			ShipTransform pose = framePose(ship);
			Vec3 from = pose.toLocal(new Vec3(x, y, z));
			Vec3 to = pose.toLocal(new Vec3(x, box.maxY + m + 1.0, z));
			if (ShipRaycast.clipLocal(ship.getStorage(), from, to, OCCLUDING) != null) {
				return true;
			}
		}
		return false;
	}

	// --- Obstacles le long d'un segment ----------------------------------------------------------------------

	/** Premier obstacle (paramètre ∈ [0 ; 1]) du segment a → b : terrain en forme visuelle, coques des vaisseaux relevés ; ou NONE. */
	private static double firstObstacle(Level level, double ax, double ay, double az, double bx, double by, double bz) {
		double best = terrainHit(level, ax, ay, az, bx, by, bz);
		for (int i = 0; i < nearCount; i++) {
			best = Math.min(best, shipHit(NEAR_SHIPS[i], NEAR_POSES[i], ax, ay, az, bx, by, bz));
		}
		return best;
	}

	/**
	 * Premier bloc de terrain dont la forme visuelle coupe le segment a → b (paramètre ∈ [0 ; 1]), ou NONE : même sens que
	 * {@code ClipContext.Block.VISUAL} (verre, herbe, vitres ne masquent pas). Parcours de grille sans allocation pour les blocs
	 * vides et pleins ; une forme partielle (dalle, escalier) est coupée exactement.
	 */
	static double terrainHit(Level level, double ax, double ay, double az, double bx, double by, double bz) {
		double dx = bx - ax;
		double dy = by - ay;
		double dz = bz - az;
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (length < 1.0e-9) {
			return solidAt(level, Mth.floor(ax), Mth.floor(ay), Mth.floor(az)) ? 0.0 : NONE;
		}
		int x = Mth.floor(ax);
		int y = Mth.floor(ay);
		int z = Mth.floor(az);
		int stepX = dx > 0.0 ? 1 : dx < 0.0 ? -1 : 0;
		int stepY = dy > 0.0 ? 1 : dy < 0.0 ? -1 : 0;
		int stepZ = dz > 0.0 ? 1 : dz < 0.0 ? -1 : 0;
		double deltaX = stepX == 0 ? NONE : 1.0 / Math.abs(dx);
		double deltaY = stepY == 0 ? NONE : 1.0 / Math.abs(dy);
		double deltaZ = stepZ == 0 ? NONE : 1.0 / Math.abs(dz);
		double nextX = stepX == 0 ? NONE : ((stepX > 0 ? x + 1 : x) - ax) / dx;
		double nextY = stepY == 0 ? NONE : ((stepY > 0 ? y + 1 : y) - ay) / dy;
		double nextZ = stepZ == 0 ? NONE : ((stepZ > 0 ? z + 1 : z) - az) / dz;
		double entry = 0.0;
		int budget = (int) Math.ceil(length) * 3 + 3;
		for (int i = 0; i < budget && entry <= 1.0; i++) {
			double t = visualHit(level, x, y, z, entry, ax, ay, az, bx, by, bz);
			if (t != NONE) {
				return t;
			}
			if (nextX <= nextY && nextX <= nextZ) {
				entry = nextX;
				x += stepX;
				nextX += deltaX;
			} else if (nextY <= nextZ) {
				entry = nextY;
				y += stepY;
				nextY += deltaY;
			} else {
				entry = nextZ;
				z += stepZ;
				nextZ += deltaZ;
			}
		}
		return NONE;
	}

	/** Coupe du segment avec la forme visuelle de la case (x, y, z), entrée dans la case au paramètre {@code entry} ; ou NONE. */
	private static double visualHit(Level level, int x, int y, int z, double entry, double ax, double ay, double az, double bx, double by,
		double bz) {
		BlockState state = level.getBlockState(CURSOR.set(x, y, z));
		if (state.isAir()) {
			return NONE;
		}
		if (state.isSolidRender()) {
			return entry;
		}
		VoxelShape shape = state.getVisualShape(level, CURSOR, CollisionContext.empty());
		if (shape.isEmpty()) {
			return NONE;
		}
		if (shape == Shapes.block()) {
			return entry;
		}
		Vec3 from = new Vec3(ax, ay, az);
		BlockHitResult hit = shape.clip(from, new Vec3(bx, by, bz), CURSOR);
		if (hit == null) {
			return NONE;
		}
		double length = Math.sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay) + (bz - az) * (bz - az));
		return hit.getLocation().distanceTo(from) / length;
	}

	/** Premier bloc occultant du vaisseau (pose de rendu donnée) coupé par le segment monde a → b (paramètre), ou NONE. */
	private static double shipHit(ShipEntity ship, ShipTransform pose, double ax, double ay, double az, double bx, double by, double bz) {
		ShipRaycast.LocalHit hit = ShipRaycast.clipLocal(ship.getStorage(), pose.toLocal(new Vec3(ax, ay, az)), pose.toLocal(new Vec3(bx, by, bz)),
			OCCLUDING);
		return hit == null ? NONE : hit.t();
	}

	/** Premier bloc occultant de n'importe quel vaisseau (sauf la cible) sur le segment a → b, ou NONE (vide de l'espace). */
	private static double anyShipHit(Level level, double ax, double ay, double az, double bx, double by, double bz) {
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return NONE;
		}
		double best = NONE;
		AABB segment = new AABB(ax, ay, az, bx, by, bz);
		for (ShipEntity ship : ships.ships()) {
			if (ship.isRemoved() || ship.getId() == targetShipId || !ship.getWorldBounds().inflate(margin(ship)).intersects(segment)) {
				continue;
			}
			best = Math.min(best, shipHit(ship, framePose(ship), ax, ay, az, bx, by, bz));
		}
		return best;
	}

	// --- Cube de sonde -----------------------------------------------------------------------------------------

	/**
	 * Distance libre la plus proche de {@code start} le long de la droite pivot + sens·s, en allant dans le sens {@code toward} (−1 :
	 * vers le pivot, +1 : vers W) sans dépasser {@code bound} : pas de {@value #NUDGE_STEP} sur {@value #NUDGE_RANGE} bloc au plus,
	 * puis dichotomie. {@code start} si son cube de sonde est libre ; la borne si rien n'est libre dans la portée.
	 */
	private static double nudge(Level level, double px, double py, double pz, double dx, double dy, double dz, double start, double toward,
		double bound) {
		if (!blocked(level, px + dx * start, py + dy * start, pz + dz * start)) {
			return start;
		}
		double blockedAt = start;
		for (double s = NUDGE_STEP; s <= NUDGE_RANGE + 1.0e-9; s += NUDGE_STEP) {
			double candidate = start + toward * s;
			if (toward < 0.0 ? candidate <= bound : candidate >= bound) {
				return bound;
			}
			if (!blocked(level, px + dx * candidate, py + dy * candidate, pz + dz * candidate)) {
				double free = candidate;
				for (int k = 0; k < BISECTIONS; k++) {
					double mid = 0.5 * (blockedAt + free);
					if (blocked(level, px + dx * mid, py + dy * mid, pz + dz * mid)) {
						blockedAt = mid;
					} else {
						free = mid;
					}
				}
				return free;
			}
			blockedAt = candidate;
		}
		return toward < 0.0 ? Math.max(bound, start - NUDGE_RANGE) : Math.min(bound, start + NUDGE_RANGE);
	}

	/**
	 * Un coin du cube de sonde autour du point est dans un bloc plein : terrain {@code isSolidRender} (cases distinctes lues une fois)
	 * ou bloc plein d'un vaisseau relevé (pas la cible).
	 */
	private static boolean blocked(Level level, double x, double y, double z) {
		int x0 = Mth.floor(x - PROBE);
		int x1 = Mth.floor(x + PROBE);
		int y0 = Mth.floor(y - PROBE);
		int y1 = Mth.floor(y + PROBE);
		int z0 = Mth.floor(z - PROBE);
		int z1 = Mth.floor(z + PROBE);
		for (int bx = x0; bx <= x1; bx++) {
			for (int by = y0; by <= y1; by++) {
				for (int bz = z0; bz <= z1; bz++) {
					if (solidAt(level, bx, by, bz)) {
						return true;
					}
				}
			}
		}
		for (int i = 0; i < nearCount; i++) {
			ShipEntity ship = NEAR_SHIPS[i];
			if (!near(ship.getWorldBounds(), x, y, z, margin(ship) + PROBE)) {
				continue;
			}
			for (int c = 0; c < 8; c++) {
				double cx = x + ((c & 1) == 0 ? -PROBE : PROBE);
				double cy = y + ((c & 2) == 0 ? -PROBE : PROBE);
				double cz = z + ((c & 4) == 0 ? -PROBE : PROBE);
				NEAR_POSES[i].worldToLocal(cx, cy, cz, LOCAL);
				if (ship.getStorage().getBlockState(Mth.floor(LOCAL.x), Mth.floor(LOCAL.y), Mth.floor(LOCAL.z)).isSolidRender()) {
					return true;
				}
			}
		}
		return false;
	}

	/** Bloc de terrain plein (rendu opaque) à la case donnée. */
	private static boolean solidAt(Level level, int x, int y, int z) {
		return level.getBlockState(CURSOR.set(x, y, z)).isSolidRender();
	}

	// --- Vaisseaux proches -------------------------------------------------------------------------------------

	/**
	 * Vaisseaux (sauf la cible) dont l'AABB monde, avec sa marge, touche la boîte du segment p → w élargie de la sonde, et leur pose
	 * de rendu. Au-delà de {@value #MAX_NEAR}, on garde ceux qui contiennent W puis les plus proches de W.
	 */
	private static void gatherShips(Level level, double px, double py, double pz, double wx, double wy, double wz, float partialTicks) {
		clearShips();
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return;
		}
		double minX = Math.min(px, wx) - PROBE;
		double minY = Math.min(py, wy) - PROBE;
		double minZ = Math.min(pz, wz) - PROBE;
		double maxX = Math.max(px, wx) + PROBE;
		double maxY = Math.max(py, wy) + PROBE;
		double maxZ = Math.max(pz, wz) + PROBE;
		for (ShipEntity ship : ships.ships()) {
			AABB box = ship.getWorldBounds();
			double m = margin(ship);
			if (ship.isRemoved() || ship.getId() == targetShipId || box.maxX + m < minX || box.minX - m > maxX || box.maxY + m < minY
				|| box.minY - m > maxY || box.maxZ + m < minZ || box.minZ - m > maxZ) {
				continue;
			}
			double score = distanceToBox(box, m, wx, wy, wz);
			int slot = nearCount;
			if (nearCount == MAX_NEAR) {
				if (score >= NEAR_SCORES[MAX_NEAR - 1]) {
					continue;
				}
				slot = MAX_NEAR - 1;
			} else {
				nearCount++;
			}
			// Insertion triée par score croissant (0 : l'AABB contient W).
			while (slot > 0 && NEAR_SCORES[slot - 1] > score) {
				NEAR_SHIPS[slot] = NEAR_SHIPS[slot - 1];
				NEAR_POSES[slot] = NEAR_POSES[slot - 1];
				NEAR_SCORES[slot] = NEAR_SCORES[slot - 1];
				slot--;
			}
			NEAR_SHIPS[slot] = ship;
			NEAR_POSES[slot] = framePose(ship, partialTicks);
			NEAR_SCORES[slot] = score;
		}
	}

	private static void clearShips() {
		for (int i = 0; i < MAX_NEAR; i++) {
			NEAR_SHIPS[i] = null;
			NEAR_POSES[i] = null;
		}
		nearCount = 0;
	}

	/** Fraction d'image de la dernière évaluation, pour les poses de rendu des chemins rares. */
	private static float lastPartialTicks = 1.0F;

	/** Pose de rendu d'un vaisseau à la fraction d'image donnée (pose du tick sans état client). */
	private static ShipTransform framePose(ShipEntity ship, float partialTicks) {
		return ship.getClientExtension() instanceof ClientShipState state ? state.renderTransform(partialTicks) : ship.getTransform();
	}

	/** Pose de rendu de l'image d'un vaisseau hors des relevés (chemins rares) : celle déjà relevée s'il l'est. */
	private static ShipTransform framePose(ShipEntity ship) {
		for (int i = 0; i < nearCount; i++) {
			if (NEAR_SHIPS[i] == ship) {
				return NEAR_POSES[i];
			}
		}
		return framePose(ship, lastPartialTicks);
	}

	/** Distance d'un point à une boîte élargie de {@code margin} (0 dedans). */
	private static double distanceToBox(AABB box, double margin, double x, double y, double z) {
		double dx = Math.max(Math.max(box.minX - margin - x, 0.0), x - box.maxX - margin);
		double dy = Math.max(Math.max(box.minY - margin - y, 0.0), y - box.maxY - margin);
		double dz = Math.max(Math.max(box.minZ - margin - z, 0.0), z - box.maxZ - margin);
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	/** Marge de l'AABB monde (pose du tick) pour la pose de rendu, en retard d'au plus un tick. */
	private static double margin(ShipEntity ship) {
		return 0.5 + ship.getVelocity().length() * 0.1;
	}

	private static boolean near(AABB box, double x, double y, double z, double margin) {
		return x >= box.minX - margin && x <= box.maxX + margin && y >= box.minY - margin && y <= box.maxY + margin && z >= box.minZ - margin
			&& z <= box.maxZ + margin;
	}

}
