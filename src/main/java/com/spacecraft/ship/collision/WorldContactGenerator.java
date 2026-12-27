package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipSettings;
import it.unimi.dsi.fastutil.bytes.ByteArrayList;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import org.joml.Vector3d;

/**
 * Génération des contacts vaisseau↔monde (ARCHITECTURE §4.1).
 *
 * <p><b>Une fois par tick</b> ({@link #beginTick}) : la boîte monde du corps (toutes ses parties), balayée par son
 * mouvement du tick, est examinée au grain des sections. Un chunk indisponible gèle le corps ; des sections toutes vides
 * ({@code hasOnlyAir}, cas courant en vol et dans l'espace) font sauter toute la phase étroite. Sinon la zone est relue
 * dans un cache ({@link WorldRegionCache}, si elle est assez petite) et on relève les points saillants du monde : les
 * arêtes convexes des blocs (marches, rebords), qui peuvent s'enfoncer dans une face du vaisseau entre deux échantillons.
 *
 * <p><b>À chaque sous-pas</b> ({@link #generate}) : pour chaque partie du corps, chaque brique d'échantillons dont la boîte
 * touche un bloc du monde est testée échantillon par échantillon (sauf ceux dont aucune case voisine n'est occupée) contre
 * les blocs du monde, puis les points saillants du monde contre les blocs de chaque partie (repère de la partie), avec
 * {@link ShapeCast}.
 */
public final class WorldContactGenerator {
	/** Marge minimale de la zone d'un tick (blocs) : accélérations modestes, arrondis. */
	static final double TICK_MARGIN = 0.25;
	/** Marge d'arrondi ajoutée au trajet dû à l'accélération (blocs). */
	static final double ACCELERATION_ROUNDING = 0.05;
	/** Marge d'un sous-pas (blocs) autour du déplacement prévu. */
	static final double STEP_MARGIN = 0.02;
	/** Au-delà de ce volume (blocs), on ne relève pas les points saillants du monde (vaisseau enfoui, cas anormal). */
	private static final int MAX_FEATURE_SCAN = 1 << 18;
	private static final Direction[] DIRECTIONS = Direction.values();

	private WorldContactGenerator() {
	}

	/** Début de tick : examen de la zone balayée et relevé des points saillants du monde. */
	static CollisionWorld.Region beginTick(CollisionBody body, CollisionWorld world, double dt) {
		body.world = world;
		body.worldFeatures.clear();
		body.featureKeys.clear();
		body.featureSeen.clear();
		body.regionCache.clear();
		double[] bounds = new double[6];
		if (!body.localBounds(bounds)) {
			return body.region = CollisionWorld.Region.EMPTY;
		}
		body.refreshPose();
		double[] box = new double[6];
		body.worldAabb(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5], box);
		Vector3d v = body.state.velocity;
		double sweep = tickSweep(body.state.angularVelocity.length(), body.boundingRadius(), body.maxLinearAcceleration,
			body.maxAngularAcceleration, dt);
		int minX = Mth.floor(box[0] + Math.min(0.0, v.x * dt) - sweep);
		int minY = Mth.floor(box[1] + Math.min(0.0, v.y * dt) - sweep);
		int minZ = Mth.floor(box[2] + Math.min(0.0, v.z * dt) - sweep);
		int maxX = Mth.floor(box[3] + Math.max(0.0, v.x * dt) + sweep);
		int maxY = Mth.floor(box[4] + Math.max(0.0, v.y * dt) + sweep);
		int maxZ = Mth.floor(box[5] + Math.max(0.0, v.z * dt) + sweep);
		body.region = world.scan(minX, minY, minZ, maxX, maxY, maxZ);
		if (body.region == CollisionWorld.Region.BLOCKS && !body.hullEmpty()) {
			long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
			body.regionCache.fill(world, minX, minY, minZ, maxX, maxY, maxZ);
			if (volume <= MAX_FEATURE_SCAN) {
				collectFeatures(body, world, bounds, sweep + v.length() * dt, minX, minY, minZ, maxX, maxY, maxZ);
			}
		}
		return body.region;
	}

	/**
	 * Marge (blocs) ajoutée dans toutes les directions à la boîte balayée d'un tick : trajet des extrémités dû à la
	 * rotation, vitesse angulaire atteignable pendant le tick comprise ({@code min(|ω| + α·dt, ω_max)·R·dt}), plus le
	 * trajet supplémentaire dû à l'accélération linéaire. En Euler semi-implicite à {@code n} sous-pas, ce dernier vaut
	 * {@code a·dt²·(n+1)/(2n) ≤ a·dt²}. Au moins {@value #TICK_MARGIN} : un petit vaisseau à pleine poussée (≈ 290 m/s²)
	 * parcourt 0,7 bloc de plus en un tick, au-delà de l'ancienne marge fixe.
	 */
	public static double tickSweep(double angularSpeed, double boundingRadius, double maxLinearAcceleration, double maxAngularAcceleration,
			double dt) {
		double reachableAngularSpeed = Math.max(angularSpeed, Math.min(angularSpeed + maxAngularAcceleration * dt, ShipSettings.maxAngularSpeed));
		double linear = Math.max(TICK_MARGIN, maxLinearAcceleration * dt * dt + ACCELERATION_ROUNDING);
		return reachableAngularSpeed * boundingRadius * dt + linear;
	}

	// --- Points saillants du monde ------------------------------------------------------------

	/**
	 * Relevé des arêtes convexes de la zone, section par section puis case par case (x, y, z croissants : l'ordre des points est celui
	 * des contacts). Avec le cache, seules les cases qui peuvent en avoir une sont visitées ({@link WorldRegionCache#edgeCandidates}).
	 */
	static void collectFeatures(CollisionBody body, CollisionWorld world, double[] bounds, double reach,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		WorldRegionCache cache = body.regionCache;
		double[] local = new double[3];
		boolean[] neighborFull = new boolean[6];
		double[] point = new double[3];
		int[] columns = new int[256];
		// Un bloc dont le centre est à plus de √3/2 + portée des blocs du corps ne peut pas le toucher ce tick.
		double margin = 0.87 + reach;
		for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
			for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
				for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
					int x0 = Math.max(minX, sx << 4);
					int y0 = Math.max(minY, sy << 4);
					int z0 = Math.max(minZ, sz << 4);
					int x1 = Math.min(maxX, (sx << 4) + 15);
					int y1 = Math.min(maxY, (sy << 4) + 15);
					int z1 = Math.min(maxZ, (sz << 4) + 15);
					if (cache.active()) {
						if (!cache.edgeCandidates(x0, y0, z0, x1, y1, z1, columns)) {
							continue;
						}
						for (int x = x0; x <= x1; x++) {
							for (int y = y0; y <= y1; y++) {
								int column = (x & 15) << 4 | y & 15;
								for (int left = columns[column]; left != 0; left &= left - 1) {
									int z = (sz << 4) + Integer.numberOfTrailingZeros(left);
									if (!inReach(body, x, y, z, bounds, margin, local)) {
										continue;
									}
									BlockBoxes boxes = cache.boxesAt(x, y, z);
									if (boxes.isFull()) {
										addFullBlockEdges(body, x, y, z, cache.fullNeighbors(x, y, z));
									} else {
										addConvexEdges(body, cache, boxes, x, y, z, neighborFull, point);
									}
								}
								columns[column] = 0;
							}
						}
						continue;
					}
					if (world.scan(x0, y0, z0, x1, y1, z1) != CollisionWorld.Region.BLOCKS) {
						continue;
					}
					for (int x = x0; x <= x1; x++) {
						for (int y = y0; y <= y1; y++) {
							for (int z = z0; z <= z1; z++) {
								BlockBoxes boxes = world.boxesAt(x, y, z);
								if (!boxes.isEmpty() && inReach(body, x, y, z, bounds, margin, local)) {
									addConvexEdges(body, world, boxes, x, y, z, neighborFull, point);
								}
							}
						}
					}
				}
			}
		}
	}

	/** Vrai si le centre du bloc est à moins de {@code margin} de la boîte des blocs du corps ({@code bounds}, repère du corps). */
	private static boolean inReach(CollisionBody body, int x, int y, int z, double[] bounds, double margin, double[] local) {
		body.toLocal(x + 0.5, y + 0.5, z + 0.5, local);
		return !(local[0] < bounds[0] - margin || local[0] > bounds[3] + margin
			|| local[1] < bounds[1] - margin || local[1] > bounds[4] + margin
			|| local[2] < bounds[2] - margin || local[2] > bounds[5] + margin);
	}

	/**
	 * Arêtes convexes d'un bloc : arêtes de ses boîtes dont les deux faces adjacentes sont libres (pas collées à un
	 * bloc plein voisin). Points tous les 0,5 bloc au plus, extrémités comprises.
	 */
	private static void addConvexEdges(CollisionBody body, ShapeSource world, BlockBoxes boxes, int x, int y, int z, boolean[] neighborFull,
			double[] point) {
		boolean anyFree = false;
		for (Direction direction : DIRECTIONS) {
			boolean full = world.boxesAt(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ()).isFull();
			neighborFull[direction.ordinal()] = full;
			anyFree |= !full;
		}
		if (!anyFree && boxes.isFull()) {
			return;
		}
		for (int box = 0; box < boxes.count(); box++) {
			for (int a = 0; a < 3; a++) {
				for (int b = a + 1; b < 3; b++) {
					int c = 3 - a - b;
					for (int signs = 0; signs < 4; signs++) {
						boolean positiveA = (signs & 1) != 0;
						boolean positiveB = (signs & 2) != 0;
						if (isBlocked(boxes, box, a, positiveA, neighborFull) || isBlocked(boxes, box, b, positiveB, neighborFull)) {
							continue;
						}
						double c0 = boxes.get(box, c);
						double c1 = boxes.get(box, c + 3);
						int segments = Math.max(1, (int) Math.ceil((c1 - c0) / HullSampler.SPACING - 1.0e-9));
						point[a] = boxes.get(box, positiveA ? a + 3 : a);
						point[b] = boxes.get(box, positiveB ? b + 3 : b);
						for (int i = 0; i <= segments; i++) {
							point[c] = c0 + (c1 - c0) * i / segments;
							addFeature(body, x + point[0], y + point[1], z + point[2]);
						}
					}
				}
			}
		}
	}

	private static boolean isBlocked(BlockBoxes boxes, int box, int axis, boolean positive, boolean[] neighborFull) {
		Direction face = face(axis, positive);
		return neighborFull[face.ordinal()] && HullSampler.onBlockBoundary(boxes, box, face);
	}

	private static Direction face(int axis, boolean positive) {
		return Direction.fromAxisAndDirection(Direction.Axis.VALUES[axis],
			positive ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE);
	}

	/**
	 * {@link #addConvexEdges} pour un cube plein (presque tous les blocs du terrain) : mêmes points, dans le même ordre, tirés d'une table
	 * ({@link #FULL_BLOCK_POINTS}). Sommets et milieux d'arêtes : des demi-blocs, exacts, dont la clé se calcule en entiers.
	 *
	 * @param fullNeighbors voisins pleins, un bit par ordinal de {@link Direction}
	 */
	private static void addFullBlockEdges(CollisionBody body, int x, int y, int z, int fullNeighbors) {
		byte[] halves = FULL_BLOCK_POINTS[fullNeighbors];
		for (int i = 0; i < halves.length; i += 3) {
			long hx = 2L * x + halves[i];
			long hy = 2L * y + halves[i + 1];
			long hz = 2L * z + halves[i + 2];
			addFeature(body, HullSampler.keyOfHalves(hx, hy, hz) | Long.MIN_VALUE, hx * 0.5, hy * 0.5, hz * 0.5);
		}
	}

	/** Points des arêtes convexes d'un cube plein (x, y, z en demi-blocs), sans doublon, par ensemble de voisins pleins. */
	private static final byte[][] FULL_BLOCK_POINTS = fullBlockPoints();

	private static byte[][] fullBlockPoints() {
		byte[][] table = new byte[64][];
		for (int neighbors = 0; neighbors < table.length; neighbors++) {
			// Même parcours que addConvexEdges ; un point déjà donné par une autre arête du bloc ne compte qu'à sa première place.
			ByteArrayList points = new ByteArrayList();
			boolean[] seen = new boolean[27];
			int[] half = new int[3];
			for (int a = 0; a < 3; a++) {
				for (int b = a + 1; b < 3; b++) {
					int c = 3 - a - b;
					for (int signs = 0; signs < 4; signs++) {
						boolean positiveA = (signs & 1) != 0;
						boolean positiveB = (signs & 2) != 0;
						if ((neighbors >> face(a, positiveA).ordinal() & 1) != 0 || (neighbors >> face(b, positiveB).ordinal() & 1) != 0) {
							continue;
						}
						half[a] = positiveA ? 2 : 0;
						half[b] = positiveB ? 2 : 0;
						for (half[c] = 0; half[c] <= 2; half[c]++) {
							int index = (half[0] * 3 + half[1]) * 3 + half[2];
							if (!seen[index]) {
								seen[index] = true;
								points.add((byte) half[0]);
								points.add((byte) half[1]);
								points.add((byte) half[2]);
							}
						}
					}
				}
			}
			table[neighbors] = points.toByteArray();
		}
		return table;
	}

	private static void addFeature(CollisionBody body, double x, double y, double z) {
		addFeature(body, HullSampler.key(x, y, z) | Long.MIN_VALUE, x, y, z);
	}

	private static void addFeature(CollisionBody body, long key, double x, double y, double z) {
		if (body.featureSeen.add(key)) {
			body.worldFeatures.add(x);
			body.worldFeatures.add(y);
			body.worldFeatures.add(z);
			body.featureKeys.add(key);
		}
	}

	// --- Sous-pas -----------------------------------------------------------------------------

	/** Contacts du sous-pas de durée {@code h} à la pose courante (après {@link CollisionBody#refreshPose()}). */
	static void generate(CollisionBody body, double h) {
		body.contactCount = 0;
		CollisionWorld world = body.world;
		if (world == null || body.region != CollisionWorld.Region.BLOCKS) {
			return;
		}
		WorldRegionCache cache = body.regionCache;
		ShapeSource source = cache.active() ? cache : world;
		Vector3d x = body.state.position;
		Vector3d v = body.state.velocity;
		Vector3d w = body.state.angularVelocity;
		double maxPointSpeed = v.length() + w.length() * body.boundingRadius();
		double reach = maxPointSpeed * h + STEP_MARGIN;
		// Un point qui parcourt moins d'une case ne peut toucher que les 27 cases autour de la sienne.
		boolean cullSamples = cache.active() && reach < 1.0;
		double[] point = new double[3];
		double[] bodyPoint = new double[3];
		double[] box = new double[6];
		double[] bodyBox = new double[6];
		ShapeCast cast = body.cast;

		// Échantillons de coque contre les blocs du monde.
		for (int partIndex = 0; partIndex < body.partCount(); partIndex++) {
			CollisionBody.Part part = body.part(partIndex);
			HullSamples hull = part.hull.samples();
			for (int group = 0; group < hull.groupCount(); group++) {
				part.boxToBody(hull.groupBound(group, 0), hull.groupBound(group, 1), hull.groupBound(group, 2),
					hull.groupBound(group, 3), hull.groupBound(group, 4), hull.groupBound(group, 5), bodyBox);
				body.worldAabb(bodyBox[0], bodyBox[1], bodyBox[2], bodyBox[3], bodyBox[4], bodyBox[5], box);
				// Seule une zone vide est sautée : une zone indisponible (chunk non chargé, par exemple derrière un vaisseau
				// rapide) n'empêche pas de tester les blocs connus, devant lui. Ses blocs inconnus comptent pour vides.
				if (cache.active()
					? !cache.anyBlocks(box[0] - reach, box[1] - reach, box[2] - reach, box[3] + reach, box[4] + reach, box[5] + reach)
					: world.scan(Mth.floor(box[0] - reach), Mth.floor(box[1] - reach), Mth.floor(box[2] - reach),
						Mth.floor(box[3] + reach), Mth.floor(box[4] + reach), Mth.floor(box[5] + reach)) == CollisionWorld.Region.EMPTY) {
					continue;
				}
				for (int sample = hull.groupStart(group); sample < hull.groupEnd(group); sample++) {
					if (part.identity) {
						body.toWorld(hull.x(sample), hull.y(sample), hull.z(sample), point);
					} else {
						part.toBody(hull.x(sample), hull.y(sample), hull.z(sample), bodyPoint);
						body.toWorld(bodyPoint[0], bodyPoint[1], bodyPoint[2], point);
					}
					if (cullSamples && !cache.anyBlocksAround(Mth.floor(point[0]), Mth.floor(point[1]), Mth.floor(point[2]))) {
						continue;
					}
					double rx = point[0] - x.x;
					double ry = point[1] - x.y;
					double rz = point[2] - x.z;
					// Vitesse du point : v + ω × r.
					double vx = v.x + w.y * rz - w.z * ry;
					double vy = v.y + w.z * rx - w.x * rz;
					double vz = v.z + w.x * ry - w.y * rx;
					long key = CollisionBody.partKey(hull.key(sample), partIndex);
					Contact previous = body.previous.get(key);
					if (cast.cast(source, point[0], point[1], point[2], vx * h, vy * h, vz * h, previous == null ? null : previous.face)) {
						Contact contact = body.nextContact();
						contact.key = key;
						contact.part = partIndex;
						contact.face = cast.face;
						contact.px = point[0];
						contact.py = point[1];
						contact.pz = point[2];
						contact.nx = cast.face.getStepX();
						contact.ny = cast.face.getStepY();
						contact.nz = cast.face.getStepZ();
						contact.separation = cast.separation;
						contact.localX = hull.x(sample);
						contact.localY = hull.y(sample);
						contact.localZ = hull.z(sample);
					}
				}
			}
		}

		// Points saillants du monde contre les blocs de chaque partie (repère de la partie).
		if (body.worldFeatures.isEmpty()) {
			return;
		}
		double[] local = new double[3];
		double[] partLocal = new double[3];
		double[] d = new double[3];
		double[] partD = new double[3];
		double[] normal = new double[3];
		double[] bodyNormal = new double[3];
		double[] features = body.worldFeatures.elements();
		for (int partIndex = 0; partIndex < body.partCount(); partIndex++) {
			CollisionBody.Part part = body.part(partIndex);
			net.minecraft.world.level.levelgen.structure.BoundingBox bounds = part.hull.storage().bounds();
			if (bounds == null) {
				continue;
			}
			ShapeSource shapes = part.hull.shapes();
			for (int i = 0, count = body.featureKeys.size(); i < count; i++) {
				double qx = features[i * 3];
				double qy = features[i * 3 + 1];
				double qz = features[i * 3 + 2];
				body.toLocal(qx, qy, qz, local);
				if (part.identity) {
					partLocal[0] = local[0];
					partLocal[1] = local[1];
					partLocal[2] = local[2];
				} else {
					part.toPart(local[0], local[1], local[2], partLocal);
				}
				if (partLocal[0] < bounds.minX() - reach || partLocal[0] > bounds.maxX() + 1 + reach
					|| partLocal[1] < bounds.minY() - reach || partLocal[1] > bounds.maxY() + 1 + reach
					|| partLocal[2] < bounds.minZ() - reach || partLocal[2] > bounds.maxZ() + 1 + reach) {
					continue;
				}
				double rx = qx - x.x;
				double ry = qy - x.y;
				double rz = qz - x.z;
				double vx = v.x + w.y * rz - w.z * ry;
				double vy = v.y + w.z * rx - w.x * rz;
				double vz = v.z + w.x * ry - w.y * rx;
				// Vu du vaisseau, le point du monde se déplace de −v_p·h : on le ramène dans le repère de la partie.
				body.rotateToLocal(-vx * h, -vy * h, -vz * h, d);
				if (!part.identity) {
					part.dirToPart(d[0], d[1], d[2], partD);
					d[0] = partD[0];
					d[1] = partD[1];
					d[2] = partD[2];
				}
				long key = CollisionBody.partKey(body.featureKeys.getLong(i), partIndex);
				Contact previous = body.previous.get(key);
				if (cast.cast(shapes, partLocal[0], partLocal[1], partLocal[2], d[0], d[1], d[2], previous == null ? null : previous.face)) {
					Contact contact = body.nextContact();
					contact.key = key;
					contact.part = partIndex;
					contact.face = cast.face;
					contact.px = qx;
					contact.py = qy;
					contact.pz = qz;
					// La face (sortante du bloc du vaisseau) pousse le point du monde dehors : le vaisseau part en sens inverse.
					if (part.identity) {
						body.rotateToWorld(-cast.face.getStepX(), -cast.face.getStepY(), -cast.face.getStepZ(), normal);
					} else {
						part.dirToBody(-cast.face.getStepX(), -cast.face.getStepY(), -cast.face.getStepZ(), bodyNormal);
						body.rotateToWorld(bodyNormal[0], bodyNormal[1], bodyNormal[2], normal);
					}
					contact.nx = normal[0];
					contact.ny = normal[1];
					contact.nz = normal[2];
					contact.separation = cast.separation;
					contact.localX = partLocal[0];
					contact.localY = partLocal[1];
					contact.localZ = partLocal[2];
				}
			}
		}
	}
}
