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
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Collisions de la caméra orbitale ({@code CAMERA_DESIGN.md} décision 4, refaite après revue) : tout se décide au <b>point voulu</b>
 * W = pivot − avant·distance voulue, jamais à la valeur courante du ressort de distance (résultat indépendant du taux d'images).
 * <ul>
 *   <li>Segment pivot → W libre (terrain en forme visuelle, coques de tous les vaisseaux sauf la cible, porteur compris) et W
 *       libre : la caméra va où elle veut le long du segment.</li>
 *   <li>Segment obstrué : W n'est accepté que s'il est libre et <b>à l'air libre</b> — dans une dimension avec ciel ou plafond de
 *       roche, au-dessus de la heightmap {@code MOTION_BLOCKING} (donc jamais sous le plafond du Nether) et sans bloc de vaisseau
 *       (autre que la cible) au-dessus de lui ; dans l'espace, dans le vide : au moins {@value #OPEN_SPACE_MISSES} des 6 rayons
 *       d'axe de {@value #OPEN_SPACE_RAY} blocs ne touchent ni terrain ni vaisseau. Derrière une montagne à l'air libre, la caméra
 *       reste donc où le joueur l'a mise (le halo montre la cible cachée). Sinon, <b>recul vanilla</b> : premier obstacle côté pivot, moins {@value #MARGIN} bloc. Une galerie
 *       de mine, une grotte fermée, une salle fermée d'un vaisseau (porteur compris) ne reçoivent jamais la caméra.</li>
 *   <li>Entre le premier obstacle côté pivot et le dernier côté W, la caméra ne s'arrête jamais : la plage obstruée est sautée
 *       pendant un zoom ou une orbite (pas de vue de l'intérieur de la roche ni des grottes qu'elle contient).</li>
 *   <li>W ne sort pas du terrain dessiné par le client ({@link DrawnTerrain}) sous la surface : il est ramené au bord avant d'être
 *       jugé. Un chunk absent se lit comme du vide à l'air libre et recevait la caméra des grands vaisseaux sous terre.</li>
 *   <li>Le recul part du pivot seulement si le pivot est relié à l'œil du joueur ou à l'air libre ({@link #anchorGap}) : le centre
 *       d'un vaisseau ou d'une base creusée peut être dans la roche. Sinon, il part du dernier point libre entre l'œil et lui.</li>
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
	/**
	 * Recherche d'un point libre le long de la droite près d'une paroi (blocs) : pas fin et sa portée, pas large au-delà (droite qui
	 * rase longtemps une paroi), dichotomies.
	 */
	private static final double NUDGE_STEP = 0.05;
	private static final double NUDGE_RANGE = 1.0;
	private static final double NUDGE_COARSE_STEP = 0.25;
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
	/** Distance jugée : la distance voulue, ou le bord du terrain dessiné ({@link DrawnTerrain}) s'il vient avant. */
	private static double judged;
	/** Le chunk de l'œil est dessiné (sinon tout charge encore autour du joueur : la portée du terrain dessiné n'est pas jugée). */
	private static boolean charted;
	/** Hauteur du terrain connu entre l'œil et le point de départ du recul, si ce trajet sort du terrain dessiné ; sinon −∞. */
	private static double anchorHeight = Double.NEGATIVE_INFINITY;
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
		DrawnTerrain.refresh();
		near = 0.0;
		far = 0.0;
		obstructed = false;
		accepted = true;
		judged = 0.0;
		charted = false;
		anchorHeight = Double.NEGATIVE_INFINITY;
	}

	/** Le segment pivot → point voulu de la dernière image était-il obstrué ? Le point voulu était-il accepté ? (tests) */
	static boolean obstructed() {
		return obstructed;
	}

	static boolean accepted() {
		return accepted;
	}

	/** Début d'image : cible et position de l'œil du joueur. À appeler avant {@link #adrift}, {@link #anchorGap} et {@link #evaluate}. */
	static void begin(Level level, OrbitTargets.Target target, Vec3 eye, float partialTicks) {
		targetShipId = target.shipId;
		lastPartialTicks = partialTicks;
		charted = DrawnTerrain.begin(level, eye.x, eye.z);
	}

	/**
	 * Le pivot, à plus de {@code limit} de l'œil, glisse-t-il vers une cible lointaine (vue déportée qui s'installe, vaisseau déplacé
	 * d'un coup) en passant sous terre ? Il faut alors le recaler sur sa cible : aucun point libre ne le relie à l'œil.
	 */
	static boolean adrift(Level level, Vec3 eye, double px, double py, double pz, double limit) {
		return eye.distanceToSqr(px, py, pz) > limit * limit && (terrainBlocked(level, px, py, pz) || !openAir(level, px, py, pz));
	}

	/**
	 * Distance dont le départ du recul doit être ramené du pivot {@code p} vers l'œil du joueur (0 : il part du pivot). Le pivot
	 * convient s'il est hors de la roche et relié à l'œil sans traverser de bloc plein, ou à l'air libre (vaisseau à cheval sur une
	 * crête). Sinon (base creusée dont le centre est dans la roche, vaisseau autour d'un pilier, pivot en retard qui passe dans un
	 * mur), le recul part du dernier point libre côté œil, et au pire de l'œil lui-même. Au-delà de {@code limit}, l'œil et le pivot
	 * ne sont pas liés (pivot qui glisse à l'air libre vers une cible lointaine) : le pivot est gardé.
	 */
	static double anchorGap(Level level, Vec3 eye, double px, double py, double pz, double limit) {
		anchorHeight = Double.NEGATIVE_INFINITY;
		double dx = px - eye.x;
		double dy = py - eye.y;
		double dz = pz - eye.z;
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (length > limit) {
			charted = DrawnTerrain.drawnAt(level, px, pz);
			return 0.0;
		}
		if (length < 1.0e-6) {
			return 0.0;
		}
		dx /= length;
		dy /= length;
		dz /= length;
		double hit = terrainHit(level, eye.x, eye.y, eye.z, px, py, pz, true);
		double keep = length;
		if (charted) {
			keep = DrawnTerrain.reach(level, eye.x, eye.y, eye.z, dx, dy, dz, length, anchorHeight, PROBE, hit != NONE, false);
			anchorHeight = DrawnTerrain.knownHeight();
		}
		if (keep >= length && !terrainBlocked(level, px, py, pz) && (hit == NONE || openAir(level, px, py, pz))) {
			return 0.0;
		}
		keep = Math.max(0.0, Math.min(keep, hit == NONE ? length : hit * length) - MARGIN);
		return length - nudge(level, eye.x, eye.y, eye.z, dx, dy, dz, keep, -1.0, 0.0, false);
	}

	/**
	 * Évalue le segment départ {@code p} (pivot, ou point ramené par {@link #anchorGap}) → point voulu {@code p − f·wanted} :
	 * obstruction, acceptation de W, plages libres. Puis {@link #allowed}, {@link #skipObstructed}, {@link #clear} pour le ressort de
	 * distance. {@code current} : distance du ressort ; les vaisseaux sont relevés jusqu'à elle ({@link #beyondClear}).
	 */
	static void evaluate(Level level, double px, double py, double pz, double fx, double fy, double fz, double wanted, double current) {
		double wx = px - fx * wanted;
		double wy = py - fy * wanted;
		double wz = pz - fz * wanted;
		double terrain = terrainHit(level, px, py, pz, wx, wy, wz, false);
		if (charted) {
			double reach = DrawnTerrain.reach(level, px, py, pz, -fx, -fy, -fz, wanted, anchorHeight, PROBE, terrain != NONE, true);
			if (reach < wanted) {
				double edge = Math.max(0.0, reach - MARGIN);
				// Le même premier bloc de terrain, rapporté au segment raccourci.
				terrain = edge < 1.0e-9 ? terrainHit(level, px, py, pz, px, py, pz, false)
					: terrain * wanted <= edge ? terrain * wanted / edge : NONE;
				wanted = edge;
				wx = px - fx * wanted;
				wy = py - fy * wanted;
				wz = pz - fz * wanted;
			}
		}
		judged = wanted;
		double span = Math.max(wanted, current);
		gatherShips(level, px, py, pz, px - fx * span, py - fy * span, pz - fz * span, wx, wy, wz, lastPartialTicks);
		double hit = Math.min(terrain, shipsHit(px, py, pz, wx, wy, wz));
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
		near = nudge(level, px, py, pz, -fx, -fy, -fz, near, -1.0, 0.0, true);
		accepted = wFree && openAir(level, wx, wy, wz);
		if (!accepted) {
			far = near;
			return;
		}
		acceptedFrames++;
		// Plage libre côté W : depuis W vers le pivot, jusqu'au premier obstacle, plus la marge.
		double back = firstObstacle(level, wx, wy, wz, px, py, pz);
		far = back == NONE ? near : Math.min(wanted, wanted - back * wanted + MARGIN);
		far = nudge(level, px, py, pz, -fx, -fy, -fz, Math.max(far, near), 1.0, wanted, true);
	}

	/**
	 * Distance permise par la dernière évaluation : la distance voulue (ou le bord du terrain dessiné) si W est accepté, sinon le recul
	 * vanilla.
	 */
	static double allowed(double wanted) {
		return accepted ? Math.min(wanted, judged) : near;
	}

	/**
	 * Le ressort est au-delà de la distance permise. Peut-il la rejoindre en glissant ? Oui si le point permis est le point voulu ou le
	 * bord de la zone dessinée (zoom avant, joueur qui avance), et si la place du ressort, que l'évaluation n'a pas jugée, est libre,
	 * reliée au point permis et dans la limite exacte de la zone dessinée. Sinon (roche, coque), la caméra s'y rend tout de suite.
	 */
	static boolean beyondClear(Level level, double px, double py, double pz, double fx, double fy, double fz, double distance) {
		if (!accepted) {
			return false;
		}
		double x = px - fx * distance;
		double y = py - fy * distance;
		double z = pz - fz * distance;
		if (blocked(level, x, y, z) || firstObstacle(level, px - fx * judged, py - fy * judged, pz - fz * judged, x, y, z) != NONE) {
			return false;
		}
		return !charted
			|| DrawnTerrain.reach(level, px, py, pz, -fx, -fy, -fz, distance, anchorHeight, PROBE, obstructed, false) >= distance;
	}

	/**
	 * Distance affichée pour celle du ressort : la même, sauf si le ressort passe là où la droite rase une paroi (cube de sonde dans un
	 * bloc plein) ; alors le point libre suivant vers le point permis.
	 */
	static double clear(Level level, double px, double py, double pz, double fx, double fy, double fz, double distance) {
		double bound = obstructed && !(accepted && distance >= far) ? near : judged;
		if (distance >= bound || !blocked(level, px - fx * distance, py - fy * distance, pz - fz * distance)) {
			return distance;
		}
		return nudge(level, px, py, pz, -fx, -fy, -fz, distance, 1.0, bound, true);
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
	 * W est-il à l'air libre ? Avec ciel ou plafond de roche : au-dessus de la heightmap {@code MOTION_BLOCKING} et sans bloc de
	 * vaisseau (autre que la cible) au-dessus de lui ; sous le plafond du Nether, une grande caverne voisine n'est donc pas du vide.
	 * Dans l'espace : au moins {@value #OPEN_SPACE_MISSES} des 6 rayons d'axe dans le vide.
	 */
	private static boolean openAir(Level level, double x, double y, double z) {
		if (level.dimensionType().hasSkyLight() || level.dimensionType().hasCeiling()) {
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
			if (terrainHit(level, x, y, z, tx, ty, tz, false) == NONE && anyShipHit(level, x, y, z, tx, ty, tz) == NONE) {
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
		return Math.min(terrainHit(level, ax, ay, az, bx, by, bz, false), shipsHit(ax, ay, az, bx, by, bz));
	}

	/** Première coque d'un vaisseau relevé sur le segment a → b, ou NONE. */
	private static double shipsHit(double ax, double ay, double az, double bx, double by, double bz) {
		double best = NONE;
		for (int i = 0; i < nearCount; i++) {
			best = Math.min(best, shipHit(NEAR_SHIPS[i], NEAR_POSES[i], ax, ay, az, bx, by, bz));
		}
		return best;
	}

	/**
	 * Premier bloc de terrain dont la forme visuelle coupe le segment a → b (paramètre ∈ [0 ; 1]), ou NONE : même sens que
	 * {@code ClipContext.Block.VISUAL} (verre, herbe, vitres ne masquent pas). Parcours de grille sans allocation pour les blocs
	 * vides et pleins ; une forme partielle (dalle, escalier) est coupée exactement. {@code solidOnly} : les blocs pleins
	 * ({@link CameraOccluders#fills}) seulement.
	 */
	static double terrainHit(Level level, double ax, double ay, double az, double bx, double by, double bz, boolean solidOnly) {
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
		LevelChunkSection section = null;
		int sectionX = 0;
		int sectionY = 0;
		int sectionZ = 0;
		for (int i = 0; i < budget && entry <= 1.0; i++) {
			if (i == 0 || x >> 4 != sectionX || y >> 4 != sectionY || z >> 4 != sectionZ) {
				sectionX = x >> 4;
				sectionY = y >> 4;
				sectionZ = z >> 4;
				section = filledSection(level, sectionX, sectionY, sectionZ);
			}
			if (section != null) {
				double t = visualHit(level, section.getBlockState(x & 15, y & 15, z & 15), x, y, z, entry, ax, ay, az, bx, by, bz, solidOnly);
				if (t != NONE) {
					return t;
				}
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

	/** Section de chunk à parcourir, lue une fois pour toutes ses cases ; null si elle n'a que de l'air ou n'est pas reçue. */
	private static @Nullable LevelChunkSection filledSection(Level level, int sectionX, int sectionY, int sectionZ) {
		int index = level.getSectionIndexFromSectionY(sectionY);
		if (index < 0 || index >= level.getSectionsCount()) {
			return null;
		}
		LevelChunk chunk = level.getChunkSource().getChunkNow(sectionX, sectionZ);
		LevelChunkSection section = chunk == null ? null : chunk.getSection(index);
		return section == null || section.hasOnlyAir() ? null : section;
	}

	/** Coupe du segment avec la forme visuelle de la case (x, y, z), entrée dans la case au paramètre {@code entry} ; ou NONE. */
	private static double visualHit(Level level, BlockState state, int x, int y, int z, double entry, double ax, double ay, double az, double bx,
		double by, double bz, boolean solidOnly) {
		if (state.isAir()) {
			return NONE;
		}
		if (CameraOccluders.fills(state)) {
			return entry;
		}
		if (solidOnly) {
			return NONE;
		}
		VoxelShape shape = state.getVisualShape(level, CURSOR.set(x, y, z), CollisionContext.empty());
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
	 * vers le pivot, +1 : vers W) sans dépasser {@code bound} : pas de {@value #NUDGE_STEP} sur {@value #NUDGE_RANGE} bloc, puis de
	 * {@value #NUDGE_COARSE_STEP}, puis dichotomie. {@code start} si son cube de sonde est libre ; la borne si rien n'est libre avant
	 * elle. {@code ships} : les vaisseaux relevés comptent aussi.
	 */
	private static double nudge(Level level, double px, double py, double pz, double dx, double dy, double dz, double start, double toward,
		double bound, boolean ships) {
		if (!blocked(level, px + dx * start, py + dy * start, pz + dz * start, ships)) {
			return start;
		}
		double blockedAt = start;
		for (double s = NUDGE_STEP;; s += s < NUDGE_RANGE ? NUDGE_STEP : NUDGE_COARSE_STEP) {
			double candidate = start + toward * s;
			// Négation voulue : une position non finie rend la borne au lieu de boucler.
			if (!(toward < 0.0 ? candidate > bound : candidate < bound)) {
				return bound;
			}
			if (!blocked(level, px + dx * candidate, py + dy * candidate, pz + dz * candidate, ships)) {
				double free = candidate;
				for (int k = 0; k < BISECTIONS; k++) {
					double mid = 0.5 * (blockedAt + free);
					if (blocked(level, px + dx * mid, py + dy * mid, pz + dz * mid, ships)) {
						blockedAt = mid;
					} else {
						free = mid;
					}
				}
				return free;
			}
			blockedAt = candidate;
		}
	}

	/**
	 * Un coin du cube de sonde autour du point est dans un bloc plein ({@link CameraOccluders#fills}) : terrain (cases distinctes lues une
	 * fois) ou vaisseau relevé (pas la cible).
	 */
	private static boolean blocked(Level level, double x, double y, double z) {
		return terrainBlocked(level, x, y, z) || shipBlocked(x, y, z);
	}

	private static boolean blocked(Level level, double x, double y, double z, boolean ships) {
		return terrainBlocked(level, x, y, z) || ships && shipBlocked(x, y, z);
	}

	private static boolean terrainBlocked(Level level, double x, double y, double z) {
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
		return false;
	}

	private static boolean shipBlocked(double x, double y, double z) {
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
				if (CameraOccluders.fills(ship.getStorage().getBlockState(Mth.floor(LOCAL.x), Mth.floor(LOCAL.y), Mth.floor(LOCAL.z)))) {
					return true;
				}
			}
		}
		return false;
	}

	/** Bloc de terrain plein à la case donnée. */
	private static boolean solidAt(Level level, int x, int y, int z) {
		return CameraOccluders.fills(level.getBlockState(CURSOR.set(x, y, z)));
	}

	// --- Vaisseaux proches -------------------------------------------------------------------------------------

	/**
	 * Vaisseaux (sauf la cible) dont l'AABB monde, avec sa marge, touche la boîte du segment p → q élargie de la sonde, et leur pose
	 * de rendu. Au-delà de {@value #MAX_NEAR}, on garde ceux qui contiennent W puis les plus proches de W.
	 */
	private static void gatherShips(Level level, double px, double py, double pz, double qx, double qy, double qz, double wx, double wy, double wz,
		float partialTicks) {
		clearShips();
		ShipManager ships = ShipManager.get(level);
		if (ships.size() == 0) {
			return;
		}
		double minX = Math.min(px, qx) - PROBE;
		double minY = Math.min(py, qy) - PROBE;
		double minZ = Math.min(pz, qz) - PROBE;
		double maxX = Math.max(px, qx) + PROBE;
		double maxY = Math.max(py, qy) + PROBE;
		double maxZ = Math.max(pz, qz) + PROBE;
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
