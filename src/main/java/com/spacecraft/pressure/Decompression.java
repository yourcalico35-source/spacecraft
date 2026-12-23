package com.spacecraft.pressure;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Souffle d'une décompression (P7_DESIGN §10, étape 9), en coordonnées de grille (monde, ou locales au vaisseau) : pendant
 * {@link PressureSettings#blowoutTicks} ticks, les entités de la région qui vient de fuir sont poussées vers la brèche, avec
 * une intensité qui décroît linéairement depuis la pression perdue.
 *
 * <p>Direction : un champ d'écoulement calculé une fois (parcours en largeur depuis les cases intérieures des brèches, à
 * travers les cases de la région) ; une entité vise le centre de la case trois pas plus loin sur ce chemin. Elle contourne
 * ainsi un coin ou passe une porte au lieu d'être plaquée contre une paroi qui la sépare de la brèche en ligne droite.
 *
 * <p>Pur (aucun accès au monde) : l'application aux entités est faite par le gestionnaire ({@link RoomManager#applyBlowout}).
 */
public final class Decompression {
	private static final Direction[] DIRECTIONS = Direction.values();
	/** Pas suivis sur le chemin vers la brèche pour viser (lissage). */
	private static final int LOOK_AHEAD = 3;
	private static final long NONE = Long.MIN_VALUE;

	private final LongSet cells;
	private final long[] inside;
	private final long[] outside;
	/** Case suivante vers la brèche (case intérieure d'une brèche → sa case extérieure). */
	private final Long2LongOpenHashMap next = new Long2LongOpenHashMap();
	private final float strength0;
	private final int duration;
	private final AABB bounds;
	private int remaining;

	/**
	 * @param cells     cases de la région qui fuit (anciennes cases de la pièce et chemin jusqu'à la brèche)
	 * @param breaches  couples (case intérieure, case extérieure)
	 * @param strength0 pression perdue, de 0 à 1 (O2 perdu rapporté à la capacité des cases qui en contenaient)
	 * @param duration  durée en ticks
	 */
	public Decompression(LongSet cells, LongList breaches, float strength0, int duration) {
		if (breaches.size() < 2 || duration <= 0) {
			throw new IllegalArgumentException("décompression sans brèche ou sans durée");
		}
		this.cells = cells;
		int count = breaches.size() / 2;
		this.inside = new long[count];
		this.outside = new long[count];
		for (int i = 0; i < count; i++) {
			inside[i] = breaches.getLong(2 * i);
			outside[i] = breaches.getLong(2 * i + 1);
		}
		this.strength0 = Math.clamp(strength0, 0.0F, 1.0F);
		this.duration = duration;
		this.remaining = duration;
		this.next.defaultReturnValue(NONE);
		this.bounds = boundsOf(cells, outside);
		buildFlow();
	}

	private void buildFlow() {
		LongArrayFIFOQueue queue = new LongArrayFIFOQueue();
		for (int i = 0; i < inside.length; i++) {
			if (!isOutside(inside[i]) && next.putIfAbsent(inside[i], outside[i]) == NONE) {
				queue.enqueue(inside[i]);
			}
		}
		while (!queue.isEmpty()) {
			long cell = queue.dequeueLong();
			for (Direction direction : DIRECTIONS) {
				long neighbour = BlockPos.offset(cell, direction);
				// Une case extérieure peut faire partie de la région (graine exposée : trou du toit) ; elle ne renvoie jamais
				// vers l'intérieur.
				if (cells.contains(neighbour) && !next.containsKey(neighbour) && !isOutside(neighbour)) {
					next.put(neighbour, cell);
					queue.enqueue(neighbour);
				}
			}
		}
	}

	private static AABB boundsOf(LongSet cells, long[] outside) {
		int x0 = Integer.MAX_VALUE;
		int y0 = Integer.MAX_VALUE;
		int z0 = Integer.MAX_VALUE;
		int x1 = Integer.MIN_VALUE;
		int y1 = Integer.MIN_VALUE;
		int z1 = Integer.MIN_VALUE;
		LongIterator iterator = cells.iterator();
		while (iterator.hasNext()) {
			long cell = iterator.nextLong();
			x0 = Math.min(x0, BlockPos.getX(cell));
			y0 = Math.min(y0, BlockPos.getY(cell));
			z0 = Math.min(z0, BlockPos.getZ(cell));
			x1 = Math.max(x1, BlockPos.getX(cell));
			y1 = Math.max(y1, BlockPos.getY(cell));
			z1 = Math.max(z1, BlockPos.getZ(cell));
		}
		for (long cell : outside) {
			x0 = Math.min(x0, BlockPos.getX(cell));
			y0 = Math.min(y0, BlockPos.getY(cell));
			z0 = Math.min(z0, BlockPos.getZ(cell));
			x1 = Math.max(x1, BlockPos.getX(cell));
			y1 = Math.max(y1, BlockPos.getY(cell));
			z1 = Math.max(z1, BlockPos.getZ(cell));
		}
		return new AABB(x0, y0, z0, x1 + 1.0, y1 + 1.0, z1 + 1.0);
	}

	/** La case fait-elle partie de la région soufflée ? */
	public boolean contains(long cell) {
		return cells.contains(cell);
	}

	/** Une entité dont la case des pieds ou du centre est dans la région est soufflée. */
	public boolean containsEntityAt(double x, double feetY, double z, double height) {
		return containsPoint(x, feetY + 0.05, z) || containsPoint(x, feetY + height * 0.5, z);
	}

	/**
	 * La case du point est-elle dans la région ? Garde de hauteur avant l'emballage ({@code BlockPos#asLong} code y sur 12 bits :
	 * une entité sous ou au-dessus de la hauteur de construction, comme dans le vide des tranches de l'espace, P6c §D.3,
	 * replierait sur une case de la région) : un point hors de la boîte de la région n'y est jamais, et toutes ses cases sont
	 * dans la hauteur de construction.
	 */
	private boolean containsPoint(double x, double y, double z) {
		return isInsideBounds(x, y, z) && cells.contains(BlockPos.asLong((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z)));
	}

	/** Le point est dans la boîte de la région (cases et cases extérieures des brèches) : son emballage est sans repli. */
	private boolean isInsideBounds(double x, double y, double z) {
		return x >= bounds.minX && x < bounds.maxX && y >= bounds.minY && y < bounds.maxY && z >= bounds.minZ && z < bounds.maxZ;
	}

	/**
	 * Direction unitaire (repère de grille) vers la brèche depuis le point donné : centre de la case trois pas plus loin sur le
	 * chemin d'écoulement ; à défaut (case hors du champ), centre de la case extérieure la plus proche ; dans la case extérieure
	 * d'une brèche, la direction de la brèche (vers le dehors).
	 */
	public Vec3 direction(double x, double y, double z) {
		if (!isInsideBounds(x, y, z)) {
			// Hors de la région (et peut-être de la hauteur de construction) : aucune case à emballer, vers la brèche la plus proche.
			return towards(nearestOutside(x, y, z), x, y, z);
		}
		long cell = BlockPos.asLong((int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
		for (int i = 0; i < outside.length; i++) {
			if (outside[i] == cell) {
				// Dans la brèche même : on continue vers l'extérieur.
				return breachDirection(i);
			}
		}
		long target = NONE;
		if (next.containsKey(cell)) {
			target = cell;
			for (int step = 0; step < LOOK_AHEAD; step++) {
				long following = next.get(target);
				if (following == NONE) {
					break;
				}
				target = following;
				if (isOutside(target)) {
					break;
				}
			}
		}
		if (target == NONE || target == cell) {
			target = nearestOutside(x, y, z);
		}
		return towards(target, x, y, z);
	}

	/** Direction unitaire du point vers le centre de la case {@code target} ; celle de la première brèche s'il y est déjà. */
	private Vec3 towards(long target, double x, double y, double z) {
		Vec3 to = new Vec3(BlockPos.getX(target) + 0.5 - x, BlockPos.getY(target) + 0.5 - y, BlockPos.getZ(target) + 0.5 - z);
		double length = to.length();
		if (length < 1.0E-6) {
			return breachDirection(0);
		}
		return to.scale(1.0 / length);
	}

	private boolean isOutside(long cell) {
		for (long out : outside) {
			if (out == cell) {
				return true;
			}
		}
		return false;
	}

	private long nearestOutside(double x, double y, double z) {
		long best = outside[0];
		double bestSq = Double.MAX_VALUE;
		for (long cell : outside) {
			double dx = BlockPos.getX(cell) + 0.5 - x;
			double dy = BlockPos.getY(cell) + 0.5 - y;
			double dz = BlockPos.getZ(cell) + 0.5 - z;
			double sq = dx * dx + dy * dy + dz * dz;
			if (sq < bestSq) {
				bestSq = sq;
				best = cell;
			}
		}
		return best;
	}

	/** Direction unitaire de la brèche {@code index}, de sa case intérieure vers sa case extérieure (jet de particules). */
	public Vec3 breachDirection(int index) {
		long in = inside[index];
		long out = outside[index];
		return new Vec3(BlockPos.getX(out) - BlockPos.getX(in), BlockPos.getY(out) - BlockPos.getY(in), BlockPos.getZ(out) - BlockPos.getZ(in))
			.normalize();
	}

	/** Nombre de brèches. */
	public int breachCount() {
		return outside.length;
	}

	/** Case extérieure de la brèche {@code index}. */
	public long breachOutside(int index) {
		return outside[index];
	}

	/** Case intérieure de la brèche {@code index}. */
	public long breachInside(int index) {
		return inside[index];
	}

	/** Boîte des cases de la région et des cases extérieures des brèches (repère de grille). */
	public AABB bounds() {
		return bounds;
	}

	/** Intensité de ce tick, de 0 à 1 : pression perdue × part restante de la durée. */
	public float strength() {
		return strength0 * remaining / (float) duration;
	}

	public float initialStrength() {
		return strength0;
	}

	/** Premier tick du souffle (son, bouffée de particules). */
	public boolean firstTick() {
		return remaining == duration;
	}

	public int remaining() {
		return remaining;
	}

	/** Passe au tick suivant ; faux quand le souffle est terminé. */
	boolean advance() {
		remaining--;
		return remaining > 0;
	}

	/**
	 * Impulsion à ajouter à une vitesse (blocs/tick) pour accélérer de {@code accel} selon {@code direction} (unitaire), sans
	 * dépasser {@code maxSpeed} dans cette direction : rien si la vitesse le long de la direction l'atteint déjà, et jamais de
	 * composante transverse. Borne la poussée cumulée d'un souffle, comme exigé par l'anticheat (vitesse imposée par le
	 * serveur, comme une explosion, mais plafonnée).
	 */
	public static Vec3 impulse(Vec3 velocity, Vec3 direction, double accel, double maxSpeed) {
		if (!(accel > 0.0) || direction.lengthSqr() < 1.0E-12) {
			return Vec3.ZERO;
		}
		double room = maxSpeed - velocity.dot(direction);
		if (!(room > 0.0)) {
			return Vec3.ZERO;
		}
		return direction.scale(Math.min(accel, room));
	}

	@Override
	public String toString() {
		return "Decompression[" + cells.size() + " cases, " + outside.length + " brèche(s), " + remaining + "/" + duration + " ticks, "
			+ String.format(java.util.Locale.ROOT, "%.2f", strength0) + "]";
	}
}
