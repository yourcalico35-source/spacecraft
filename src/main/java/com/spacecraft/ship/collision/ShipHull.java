package com.spacecraft.ship.collision;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

/**
 * Coque de collision incrémentale d'un stockage de vaisseau (P8_DESIGN §4.6, lot A).
 *
 * <ul>
 *   <li><b>Contributions par bloc</b> : chaque bloc apporte les clés de ses échantillons ({@link HullSampler#contribution}),
 *       qui ne dépendent que de son état et de la plénitude de ses six voisins. Un point partagé par plusieurs blocs (arête,
 *       sommet) a un compte de références : il existe tant qu'un bloc l'apporte. Le dédoublonnage est donc global, comme
 *       avec l'ancien rééchantillonnage complet, et l'ensemble obtenu ne dépend pas de l'ordre des modifications.</li>
 *   <li><b>Mise à jour</b> : le stockage tient un journal de ses modifications ({@link ShipBlockStorage#replayChangesSince}) ;
 *       à la lecture, seuls les blocs modifiés et leurs six voisins sont refaits (coût constant, quel que soit le vaisseau).
 *       Un journal dépassé (modification en masse) fait tout refaire.</li>
 *   <li><b>Groupes</b> : les échantillons sont rangés par brique de 4×4×4 blocs (point → brique de {@code floor(point)}),
 *       plus fines que les sections 16³ : la phase large écarte les briques loin du monde ou de l'autre vaisseau.
 *       L'instantané ({@link #samples()}) concatène les briques ; briques et points sont dans un ordre canonique mélangé
 *       ({@link #scrambled}) : identique à celui d'une coque refaite de zéro, sans biais spatial pour Gauss-Seidel.</li>
 *   <li><b>Trains d'atterrissage</b> : relevés au passage (position et face du patin), triés par position.</li>
 * </ul>
 *
 * Une coque peut être partagée entre plusieurs corps (partie d'un groupe amarré, lot B : même objet que celui du vaisseau
 * membre). Thread du stockage uniquement.
 */
public final class ShipHull {
	/** Briques de 2^2 = 4 blocs de côté. */
	static final int BRICK_SHIFT = 2;
	private static final long[] NO_KEYS = new long[0];
	private static final Direction[] DIRECTIONS = Direction.values();

	private final ShipBlockStorage storage;
	private final ShipShapes shapes;
	/** Version du stockage déjà prise en compte ; -1 : rien de construit. */
	private long seenModification = -1;
	/** Clés des échantillons apportés par chaque bloc ({@link BlockPos#asLong}) ; absent si aucun. */
	private final Long2ObjectOpenHashMap<long[]> contributions = new Long2ObjectOpenHashMap<>();
	/** Nombre de blocs qui apportent chaque point. */
	private final Long2IntOpenHashMap references = new Long2IntOpenHashMap();
	/** Briques non vides, par clé ({@link BlockPos#asLong} des coordonnées de brique). */
	private final Long2ObjectOpenHashMap<Brick> bricks = new Long2ObjectOpenHashMap<>();
	/** Trains d'atterrissage fonctionnels : position → face du patin. */
	private final Long2ByteOpenHashMap gears = new Long2ByteOpenHashMap();
	private @Nullable HullSamples snapshot;
	/** Nombre de reconstructions complètes et de mises à jour incrémentales (tests, mesures). */
	private int fullBuilds;
	private int incrementalUpdates;

	// Tampons réutilisés.
	private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
	private final LongArrayList scratch = new LongArrayList();
	private final LongOpenHashSet touched = new LongOpenHashSet();

	/** Échantillons d'une brique : clés (ensemble), puis triées et bornes à la demande. */
	private static final class Brick {
		final long key;
		final LongOpenHashSet points = new LongOpenHashSet();
		/** Clés des points dans l'ordre des échantillons ({@link #scrambled}). */
		long[] sorted = NO_KEYS;
		/** x, y, z des points, même ordre. */
		double[] coords = new double[0];
		final double[] bounds = new double[6];
		boolean dirty = true;

		Brick(long key) {
			this.key = key;
		}

		void refresh() {
			if (!dirty) {
				return;
			}
			sorted = scrambled(points.toLongArray());
			coords = new double[sorted.length * 3];
			bounds[0] = bounds[1] = bounds[2] = Double.POSITIVE_INFINITY;
			bounds[3] = bounds[4] = bounds[5] = Double.NEGATIVE_INFINITY;
			for (int i = 0; i < sorted.length; i++) {
				long point = sorted[i];
				double x = HullSampler.decodeX(point);
				double y = HullSampler.decodeY(point);
				double z = HullSampler.decodeZ(point);
				coords[i * 3] = x;
				coords[i * 3 + 1] = y;
				coords[i * 3 + 2] = z;
				bounds[0] = Math.min(bounds[0], x);
				bounds[1] = Math.min(bounds[1], y);
				bounds[2] = Math.min(bounds[2], z);
				bounds[3] = Math.max(bounds[3], x);
				bounds[4] = Math.max(bounds[4], y);
				bounds[5] = Math.max(bounds[5], z);
			}
			dirty = false;
		}
	}

	public ShipHull(ShipBlockStorage storage) {
		this.storage = storage;
		this.shapes = new ShipShapes(storage);
		references.defaultReturnValue(0);
		gears.defaultReturnValue((byte) -1);
	}

	public ShipBlockStorage storage() {
		return storage;
	}

	/** Blocs du stockage vus comme une grille de collision (repère local). */
	public ShipShapes shapes() {
		return shapes;
	}

	/** Force une reconstruction complète à la prochaine lecture. */
	public void invalidate() {
		seenModification = -1;
	}

	/** Instantané des échantillons à jour (immuable ; le même objet tant que le stockage ne change pas). */
	public HullSamples samples() {
		sync();
		if (snapshot == null) {
			snapshot = buildSnapshot();
		}
		return snapshot;
	}

	/** Reconstructions complètes depuis la création (tests). */
	public int fullBuilds() {
		return fullBuilds;
	}

	/** Mises à jour incrémentales depuis la création (tests). */
	public int incrementalUpdates() {
		return incrementalUpdates;
	}

	/**
	 * Vrai si une brique porteuse d'échantillons recoupe la boîte locale donnée, élargie d'un bloc (un échantillon d'une face
	 * de bord appartient à la brique voisine) : un point extérieur à cette zone ne peut toucher aucun bloc de la coque sans
	 * avoir d'abord traversé sa surface. Prudent (vrai) pour une boîte très étendue. La coque est d'abord mise à jour.
	 */
	boolean anyBrickNear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		sync();
		int x0 = Mth.floor(minX - 1.0) >> BRICK_SHIFT;
		int y0 = Mth.floor(minY - 1.0) >> BRICK_SHIFT;
		int z0 = Mth.floor(minZ - 1.0) >> BRICK_SHIFT;
		int x1 = Mth.floor(maxX + 1.0) >> BRICK_SHIFT;
		int y1 = Mth.floor(maxY + 1.0) >> BRICK_SHIFT;
		int z1 = Mth.floor(maxZ + 1.0) >> BRICK_SHIFT;
		if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > 216) {
			return true;
		}
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if (bricks.containsKey(BlockPos.asLong(x, y, z))) {
						return true;
					}
				}
			}
		}
		return false;
	}

	// --- Mise à jour ----------------------------------------------------------------------------

	private void sync() {
		long modification = storage.modificationCount();
		if (modification == seenModification) {
			return;
		}
		touched.clear();
		if (seenModification < 0 || !storage.replayChangesSince(seenModification, this::collectTouched)) {
			rebuild();
		} else {
			for (LongIterator it = touched.iterator(); it.hasNext(); ) {
				long block = it.nextLong();
				update(BlockPos.getX(block), BlockPos.getY(block), BlockPos.getZ(block));
			}
			incrementalUpdates++;
		}
		touched.clear();
		seenModification = modification;
	}

	/** Un bloc modifié change sa contribution et celle de ses six voisins (plénitude de la face commune). */
	private void collectTouched(long position) {
		if (!touched.add(position)) {
			return;
		}
		int x = BlockPos.getX(position);
		int y = BlockPos.getY(position);
		int z = BlockPos.getZ(position);
		for (Direction direction : DIRECTIONS) {
			touched.add(BlockPos.asLong(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ()));
		}
	}

	private void rebuild() {
		contributions.clear();
		references.clear();
		bricks.clear();
		gears.clear();
		snapshot = null;
		for (LongIterator keys = storage.sectionKeys().iterator(); keys.hasNext(); ) {
			long key = keys.nextLong();
			ShipSection section = storage.section(key);
			if (section == null) {
				continue;
			}
			int ox = SectionPos.x(key) << 4;
			int oy = SectionPos.y(key) << 4;
			int oz = SectionPos.z(key) << 4;
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						if (!section.get(x, y, z).isAir()) {
							update(ox + x, oy + y, oz + z);
						}
					}
				}
			}
		}
		fullBuilds++;
	}

	/** Refait la contribution du bloc et le relevé de train d'atterrissage. */
	private void update(int x, int y, int z) {
		long block = BlockPos.asLong(x, y, z);
		HullSampler.contribution(storage, cursor, x, y, z, scratch);
		long[] previous = contributions.get(block);
		if (previous == null) {
			previous = NO_KEYS;
		}
		int size = scratch.size();
		if (!sameKeys(previous, scratch.elements(), size)) {
			long[] fresh = size == 0 ? NO_KEYS : Arrays.copyOf(scratch.elements(), size);
			for (long point : previous) {
				release(point);
			}
			for (long point : fresh) {
				retain(point);
			}
			if (fresh.length == 0) {
				contributions.remove(block);
			} else {
				contributions.put(block, fresh);
			}
			snapshot = null;
		}
		BlockState state = storage.getBlockState(x, y, z);
		int facing = state.isAir() ? -1 : HullSampler.gearFacing(state);
		if (facing != gears.get(block)) {
			if (facing < 0) {
				gears.remove(block);
			} else {
				gears.put(block, (byte) facing);
			}
			snapshot = null;
		}
	}

	private static boolean sameKeys(long[] a, long[] b, int bSize) {
		if (a.length != bSize) {
			return false;
		}
		for (int i = 0; i < bSize; i++) {
			if (a[i] != b[i]) {
				return false;
			}
		}
		return true;
	}

	private void retain(long point) {
		if (references.addTo(point, 1) == 0) {
			long brickKey = brickOf(point);
			Brick brick = bricks.get(brickKey);
			if (brick == null) {
				brick = new Brick(brickKey);
				bricks.put(brickKey, brick);
			}
			brick.points.add(point);
			brick.dirty = true;
		}
	}

	private void release(long point) {
		int count = references.addTo(point, -1);
		if (count <= 1) {
			references.remove(point);
			long brickKey = brickOf(point);
			Brick brick = bricks.get(brickKey);
			if (brick != null) {
				brick.points.remove(point);
				brick.dirty = true;
				if (brick.points.isEmpty()) {
					bricks.remove(brickKey);
				}
			}
		}
	}

	/**
	 * Ordre canonique mais sans structure spatiale : tri par clé (indépendant de l'histoire des modifications), puis par
	 * mélange de la clé. Les contacts sont résolus dans l'ordre des échantillons (Gauss-Seidel) : un ordre spatial (x croissant)
	 * biaise le frottement selon le sens du glissement et fait basculer un vaisseau qui glisse au sol.
	 */
	static long[] scrambled(long[] keys) {
		Arrays.sort(keys);
		if (keys.length < 2) {
			return keys;
		}
		if (keys.length > 0xFFFF) {
			return keys;
		}
		long[] packed = new long[keys.length];
		for (int i = 0; i < keys.length; i++) {
			packed[i] = (CollisionBody.mix(keys[i]) & 0xFFFFFFFFFFFF0000L) | i;
		}
		Arrays.sort(packed);
		long[] out = new long[keys.length];
		for (int i = 0; i < keys.length; i++) {
			out[i] = keys[(int) (packed[i] & 0xFFFF)];
		}
		return out;
	}

	/** Brique propriétaire d'un point : celle de la case {@code floor(point)}. */
	private static long brickOf(long point) {
		int x = Mth.floor(HullSampler.decodeX(point)) >> BRICK_SHIFT;
		int y = Mth.floor(HullSampler.decodeY(point)) >> BRICK_SHIFT;
		int z = Mth.floor(HullSampler.decodeZ(point)) >> BRICK_SHIFT;
		return BlockPos.asLong(x, y, z);
	}

	// --- Instantané -----------------------------------------------------------------------------

	private HullSamples buildSnapshot() {
		if (bricks.isEmpty() && gears.isEmpty()) {
			return HullSamples.EMPTY;
		}
		long[] brickKeys = scrambled(bricks.keySet().toLongArray());
		int total = 0;
		for (long brickKey : brickKeys) {
			Brick brick = bricks.get(brickKey);
			brick.refresh();
			total += brick.sorted.length;
		}
		double[] points = new double[total * 3];
		long[] keys = new long[total];
		int[] groupStarts = new int[brickKeys.length + 1];
		double[] groupBounds = new double[brickKeys.length * 6];
		int sample = 0;
		for (int group = 0; group < brickKeys.length; group++) {
			Brick brick = bricks.get(brickKeys[group]);
			groupStarts[group] = sample;
			System.arraycopy(brick.bounds, 0, groupBounds, group * 6, 6);
			System.arraycopy(brick.coords, 0, points, sample * 3, brick.coords.length);
			System.arraycopy(brick.sorted, 0, keys, sample, brick.sorted.length);
			sample += brick.sorted.length;
		}
		groupStarts[brickKeys.length] = sample;
		long[] gearKeys = gears.keySet().toLongArray();
		Arrays.sort(gearKeys);
		int[] gearData = new int[gearKeys.length * 4];
		for (int i = 0; i < gearKeys.length; i++) {
			gearData[i * 4] = BlockPos.getX(gearKeys[i]);
			gearData[i * 4 + 1] = BlockPos.getY(gearKeys[i]);
			gearData[i * 4 + 2] = BlockPos.getZ(gearKeys[i]);
			gearData[i * 4 + 3] = gears.get(gearKeys[i]);
		}
		return new HullSamples(points, keys, groupStarts, groupBounds, gearData);
	}
}
