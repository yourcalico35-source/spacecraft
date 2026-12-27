package com.spacecraft.ship.collision;

import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Vector3d;

/**
 * Copie figée des contacts vaisseau↔monde ({@link WorldContactGenerator}) et du cache de zone ({@link WorldRegionCache}) de la 0.3.0,
 * avant l'allègement du serveur (masques de bits, sections décodées d'un coup) : un tableau de boîtes et des sommes cumulées,
 * remplis case par case, et lecture directe du monde au-delà de 65 536 cases. Référence des tests d'identité bit à bit
 * ({@link WorldRegionCacheTest}, {@link WorldContactParityTest}). Ne pas modifier.
 *
 * <p>Une instance par corps (elle porte le cache). Le {@code regionCache} du corps reste inactif : roues et trains d'atterrissage lisent
 * alors le monde directement, comme le faisait un corps hors cache.
 */
final class LegacyWorldContacts {
	/** Au-delà de ce volume (blocs), on ne relève pas les points saillants du monde (vaisseau enfoui, cas anormal). */
	private static final int MAX_FEATURE_SCAN = 1 << 18;
	private static final Direction[] DIRECTIONS = Direction.values();

	final Cache cache = new Cache();

	/** Début de tick : examen de la zone balayée et relevé des points saillants du monde. */
	CollisionWorld.Region beginTick(CollisionBody body, CollisionWorld world, double dt) {
		body.world = world;
		body.worldFeatures.clear();
		body.featureKeys.clear();
		body.featureSeen.clear();
		body.regionCache.clear();
		cache.clear();
		double[] bounds = new double[6];
		if (!body.localBounds(bounds)) {
			return body.region = CollisionWorld.Region.EMPTY;
		}
		body.refreshPose();
		double[] box = new double[6];
		body.worldAabb(bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5], box);
		Vector3d v = body.state.velocity;
		double sweep = WorldContactGenerator.tickSweep(body.state.angularVelocity.length(), body.boundingRadius(), body.maxLinearAcceleration,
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
			if (volume <= MAX_FEATURE_SCAN) {
				ShapeSource source = cache.fill(world, minX, minY, minZ, maxX, maxY, maxZ) ? cache : world;
				collectFeatures(body, source, world, bounds, sweep + v.length() * dt, minX, minY, minZ, maxX, maxY, maxZ);
			}
		}
		return body.region;
	}

	// --- Points saillants du monde ------------------------------------------------------------

	void collectFeatures(CollisionBody body, ShapeSource source, CollisionWorld world, double[] bounds, double reach,
			int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		double[] local = new double[3];
		boolean[] neighborFull = new boolean[6];
		double[] point = new double[3];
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
					if (cache.active() ? !cache.anyBlocks(x0, y0, z0, x1, y1, z1)
						: world.scan(x0, y0, z0, x1, y1, z1) != CollisionWorld.Region.BLOCKS) {
						continue;
					}
					for (int x = x0; x <= x1; x++) {
						for (int y = y0; y <= y1; y++) {
							for (int z = z0; z <= z1; z++) {
								BlockBoxes boxes = source.boxesAt(x, y, z);
								if (boxes.isEmpty()) {
									continue;
								}
								body.toLocal(x + 0.5, y + 0.5, z + 0.5, local);
								if (local[0] < bounds[0] - margin || local[0] > bounds[3] + margin
									|| local[1] < bounds[1] - margin || local[1] > bounds[4] + margin
									|| local[2] < bounds[2] - margin || local[2] > bounds[5] + margin) {
									continue;
								}
								addConvexEdges(body, source, boxes, x, y, z, neighborFull, point);
							}
						}
					}
				}
			}
		}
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
		Direction face = Direction.fromAxisAndDirection(Direction.Axis.VALUES[axis],
			positive ? Direction.AxisDirection.POSITIVE : Direction.AxisDirection.NEGATIVE);
		return neighborFull[face.ordinal()] && HullSampler.onBlockBoundary(boxes, box, face);
	}

	private static void addFeature(CollisionBody body, double x, double y, double z) {
		long key = HullSampler.key(x, y, z) | Long.MIN_VALUE;
		if (body.featureSeen.add(key)) {
			body.worldFeatures.add(x);
			body.worldFeatures.add(y);
			body.worldFeatures.add(z);
			body.featureKeys.add(key);
		}
	}

	// --- Sous-pas -----------------------------------------------------------------------------

	/** Contacts du sous-pas de durée {@code h} à la pose courante (après {@link CollisionBody#refreshPose()}). */
	void generate(CollisionBody body, double h) {
		body.contactCount = 0;
		CollisionWorld world = body.world;
		if (world == null || body.region != CollisionWorld.Region.BLOCKS) {
			return;
		}
		ShapeSource source = cache.active() ? cache : world;
		Vector3d x = body.state.position;
		Vector3d v = body.state.velocity;
		Vector3d w = body.state.angularVelocity;
		double maxPointSpeed = v.length() + w.length() * body.boundingRadius();
		double reach = maxPointSpeed * h + WorldContactGenerator.STEP_MARGIN;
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
			BoundingBox bounds = part.hull.storage().bounds();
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

	// --- Cache de zone figé ---------------------------------------------------------------------

	static final class Cache implements ShapeSource {
		/** Volume maximal de la zone mise en cache (cases) ; au-delà, lecture directe du monde. */
		static final int MAX_VOLUME = 1 << 16;

		private ShapeSource world = (x, y, z) -> BlockBoxes.EMPTY;
		private boolean active;
		private int minX, minY, minZ;
		private int sizeX, sizeY, sizeZ;
		private BlockBoxes[] boxes = new BlockBoxes[0];
		/** Sommes cumulées des cases non vides, dimensions (sizeX+1)(sizeY+1)(sizeZ+1). */
		private int[] prefix = new int[0];

		boolean active() {
			return active;
		}

		void clear() {
			active = false;
		}

		/**
		 * Relit la zone {@code [min, max]} (bornes incluses), dont toutes les colonnes sont disponibles ; faux (cache inactif)
		 * si elle dépasse {@link #MAX_VOLUME}.
		 */
		boolean fill(CollisionWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
			this.world = world;
			long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
			if (volume > MAX_VOLUME || volume <= 0) {
				active = false;
				return false;
			}
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
			sizeX = maxX - minX + 1;
			sizeY = maxY - minY + 1;
			sizeZ = maxZ - minZ + 1;
			int cells = (int) volume;
			if (boxes.length < cells) {
				boxes = new BlockBoxes[Math.max(cells, boxes.length * 2)];
			}
			Arrays.fill(boxes, 0, cells, BlockBoxes.EMPTY);
			// Par section 16³ du monde : une section vide (cas courant) ne coûte aucune lecture de bloc.
			for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
				for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
					for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
						int x0 = Math.max(minX, sx << 4);
						int y0 = Math.max(minY, sy << 4);
						int z0 = Math.max(minZ, sz << 4);
						int x1 = Math.min(maxX, (sx << 4) + 15);
						int y1 = Math.min(maxY, (sy << 4) + 15);
						int z1 = Math.min(maxZ, (sz << 4) + 15);
						if (world.scan(x0, y0, z0, x1, y1, z1) == CollisionWorld.Region.EMPTY) {
							continue;
						}
						for (int x = x0; x <= x1; x++) {
							for (int y = y0; y <= y1; y++) {
								for (int z = z0; z <= z1; z++) {
									boxes[index(x, y, z)] = world.boxesAt(x, y, z);
								}
							}
						}
					}
				}
			}
			buildPrefix();
			active = true;
			return true;
		}

		private int index(int x, int y, int z) {
			return ((x - minX) * sizeY + (y - minY)) * sizeZ + (z - minZ);
		}

		private void buildPrefix() {
			int px = sizeX + 1;
			int py = sizeY + 1;
			int pz = sizeZ + 1;
			int cells = px * py * pz;
			if (prefix.length < cells) {
				prefix = new int[Math.max(cells, prefix.length * 2)];
			}
			Arrays.fill(prefix, 0, cells, 0);
			int strideX = py * pz;
			int strideY = pz;
			int cell = 0;
			for (int i = 0; i < sizeX; i++) {
				for (int j = 0; j < sizeY; j++) {
					for (int k = 0; k < sizeZ; k++, cell++) {
						int occupied = boxes[cell].isEmpty() ? 0 : 1;
						int at = (i + 1) * strideX + (j + 1) * strideY + (k + 1);
						prefix[at] = occupied
							+ prefix[at - strideX] + prefix[at - strideY] + prefix[at - 1]
							- prefix[at - strideX - strideY] - prefix[at - strideX - 1] - prefix[at - strideY - 1]
							+ prefix[at - strideX - strideY - 1];
					}
				}
			}
		}

		@Override
		public BlockBoxes boxesAt(int x, int y, int z) {
			if (active) {
				int i = x - minX;
				int j = y - minY;
				int k = z - minZ;
				if (i >= 0 && j >= 0 && k >= 0 && i < sizeX && j < sizeY && k < sizeZ) {
					return boxes[(i * sizeY + j) * sizeZ + k];
				}
			}
			return world.boxesAt(x, y, z);
		}

		/**
		 * Vrai si une case non vide du monde peut se trouver dans la boîte de cases {@code [min, max]} : exact dans la zone,
		 * prudent (vrai) si la boîte en déborde ou si le cache est inactif.
		 */
		boolean anyBlocks(int x0, int y0, int z0, int x1, int y1, int z1) {
			if (!active) {
				return true;
			}
			int i0 = x0 - minX;
			int j0 = y0 - minY;
			int k0 = z0 - minZ;
			int i1 = x1 - minX;
			int j1 = y1 - minY;
			int k1 = z1 - minZ;
			if (i0 < 0 || j0 < 0 || k0 < 0 || i1 >= sizeX || j1 >= sizeY || k1 >= sizeZ) {
				return true;
			}
			if (i0 > i1 || j0 > j1 || k0 > k1) {
				return false;
			}
			int py = sizeY + 1;
			int pz = sizeZ + 1;
			int strideX = py * pz;
			int a0 = i0 * strideX;
			int a1 = (i1 + 1) * strideX;
			int b0 = j0 * pz;
			int b1 = (j1 + 1) * pz;
			int c0 = k0;
			int c1 = k1 + 1;
			int sum = prefix[a1 + b1 + c1] - prefix[a0 + b1 + c1] - prefix[a1 + b0 + c1] - prefix[a1 + b1 + c0]
				+ prefix[a0 + b0 + c1] + prefix[a0 + b1 + c0] + prefix[a1 + b0 + c0] - prefix[a0 + b0 + c0];
			return sum > 0;
		}

		/** Même question pour une boîte continue (coordonnées monde). */
		boolean anyBlocks(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
			return anyBlocks(Mth.floor(minX), Mth.floor(minY), Mth.floor(minZ), Mth.floor(maxX), Mth.floor(maxY), Mth.floor(maxZ));
		}

		/** Vrai si une case non vide peut se trouver parmi les 27 cases autour de la case {@code (x, y, z)}. */
		boolean anyBlocksAround(int x, int y, int z) {
			return anyBlocks(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1);
		}
	}
}
