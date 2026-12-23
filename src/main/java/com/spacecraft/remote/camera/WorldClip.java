package com.spacecraft.remote.camera;

import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Lancer de rayon d'une caméra contre les blocs du monde (REMOTE_CONTROL_DESIGN, lot 6, étape 2), sans jamais charger de chunk : seuls
 * les chunks déjà chargés sont lus ({@code getChunkNow}, règle R5), et une section vide est sautée d'un coup.
 *
 * <p><b>Zones non chargées (Q2).</b> Dans une dimension spatiale ({@code SpaceRules#isSpaceLike}, {@code throughUnloaded}), le vide est
 * vide : le rayon traverse un chunk non chargé comme de l'air. Ailleurs, il s'arrête à l'entrée du premier chunk non chargé et le
 * résultat le dit ({@link Stop#UNLOADED}). Au-dessus et au-dessous des hauteurs du niveau, il n'y a jamais de bloc : le rayon y passe
 * partout.
 *
 * <p>Formes : celles de collision ({@code ClipContext.Block.COLLIDER} vanilla), fluides ignorés. Les blocs refusés par
 * {@code ignored} (cases de la construction de la caméra) sont traversés. Parcours en deux niveaux : sections de 16 blocs le long du
 * rayon, puis blocs dans chaque section non vide ; un rayon de 2 km dans l'espace ne lit que quelques centaines de sections.
 * Chaque forme est découpée sur le seul segment du bloc ({@code VoxelShape#clip} teste son point de départ à 1/1000 du segment :
 * sur 2 km, ce serait 2 m). Thread du serveur.
 */
public final class WorldClip {
	/** Pourquoi le rayon s'est arrêté. */
	public enum Stop {
		/** Un bloc du monde (ou d'une base). */
		BLOCK,
		/** Rien jusqu'au bout du segment. */
		CLEAR,
		/** Entrée dans un chunk non chargé, hors d'une dimension spatiale. */
		UNLOADED
	}

	/** Arrêt du rayon : genre, distance à l'origine (m), case touchée (null sauf {@link Stop#BLOCK}) et point d'arrêt. */
	public record Result(Stop stop, double distance, @Nullable BlockPos pos, Vec3 point) {
	}

	/** Marge (m) autour du segment d'un bloc donné à la découpe de sa forme. */
	private static final double SHAPE_MARGIN = 0.01;
	/** Pas (m) pour entrer dans la cellule suivante sans tomber sur sa face. */
	private static final double NUDGE = 1.0e-7;

	/** Sections lues par le dernier rayon (mesures). */
	private static int lastSections;

	private WorldClip() {
	}

	/**
	 * Premier bloc du monde touché par le segment {@code [from, to]} du niveau {@code level}, ou l'arrêt du rayon. {@code throughUnloaded}
	 * : traverser les chunks non chargés (dimensions spatiales, Q2) ; {@code ignored} : cases traversées (null : aucune).
	 */
	public static Result clip(ServerLevel level, Vec3 from, Vec3 to, boolean throughUnloaded, @Nullable Predicate<BlockPos> ignored) {
		double dx = to.x - from.x;
		double dy = to.y - from.y;
		double dz = to.z - from.z;
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		lastSections = 0;
		if (!(length > 1.0e-9) || !Double.isFinite(length)) {
			return new Result(Stop.CLEAR, 0.0, null, from);
		}
		double ux = dx / length;
		double uy = dy / length;
		double uz = dz / length;
		ServerChunkCache chunks = level.getChunkSource();
		int minSection = level.getMinSectionY();
		int maxSection = level.getMaxSectionY();
		int sx = Mth.floor(from.x) >> 4;
		int sy = Mth.floor(from.y) >> 4;
		int sz = Mth.floor(from.z) >> 4;
		int stepX = ux > 0.0 ? 1 : ux < 0.0 ? -1 : 0;
		int stepY = uy > 0.0 ? 1 : uy < 0.0 ? -1 : 0;
		int stepZ = uz > 0.0 ? 1 : uz < 0.0 ? -1 : 0;
		double tMaxX = boundary(from.x, ux, stepX, sx, 16);
		double tMaxY = boundary(from.y, uy, stepY, sy, 16);
		double tMaxZ = boundary(from.z, uz, stepZ, sz, 16);
		double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(ux);
		double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(uy);
		double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(uz);
		double t = 0.0;
		int chunkX = Integer.MIN_VALUE;
		int chunkZ = Integer.MIN_VALUE;
		LevelChunk chunk = null;
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		while (true) {
			double exit = Math.min(Math.min(tMaxX, tMaxY), Math.min(tMaxZ, length));
			boolean inHeight = sy >= minSection && sy <= maxSection;
			if (inHeight) {
				lastSections++;
				if (sx != chunkX || sz != chunkZ) {
					chunkX = sx;
					chunkZ = sz;
					chunk = chunks.getChunkNow(sx, sz);
				}
				if (chunk == null) {
					if (!throughUnloaded) {
						return new Result(Stop.UNLOADED, t, null, at(from, ux, uy, uz, t));
					}
				} else {
					LevelChunkSection section = chunk.getSection(sy - minSection);
					if (!section.hasOnlyAir()) {
						Result hit = clipSection(level, section, sx << 4, sy << 4, sz << 4, from, ux, uy, uz, t, exit, length, ignored, cursor);
						if (hit != null) {
							return hit;
						}
					}
				}
			}
			if (exit >= length) {
				return new Result(Stop.CLEAR, length, null, to);
			}
			if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
				sx += stepX;
				t = tMaxX;
				tMaxX += tDeltaX;
			} else if (tMaxY <= tMaxZ) {
				sy += stepY;
				t = tMaxY;
				tMaxY += tDeltaY;
			} else {
				sz += stepZ;
				t = tMaxZ;
				tMaxZ += tDeltaZ;
			}
		}
	}

	/** Premier bloc touché dans la section d'origine {@code (bx0, by0, bz0)}, entre les distances {@code t0} et {@code t1}, ou null. */
	private static @Nullable Result clipSection(ServerLevel level, LevelChunkSection section, int bx0, int by0, int bz0, Vec3 from,
		double ux, double uy, double uz, double t0, double t1, double length, @Nullable Predicate<BlockPos> ignored,
		BlockPos.MutableBlockPos cursor) {
		double start = t0 + NUDGE;
		int bx = Math.clamp(Mth.floor(from.x + ux * start), bx0, bx0 + 15);
		int by = Math.clamp(Mth.floor(from.y + uy * start), by0, by0 + 15);
		int bz = Math.clamp(Mth.floor(from.z + uz * start), bz0, bz0 + 15);
		int stepX = ux > 0.0 ? 1 : ux < 0.0 ? -1 : 0;
		int stepY = uy > 0.0 ? 1 : uy < 0.0 ? -1 : 0;
		int stepZ = uz > 0.0 ? 1 : uz < 0.0 ? -1 : 0;
		double tMaxX = boundary(from.x, ux, stepX, bx, 1);
		double tMaxY = boundary(from.y, uy, stepY, by, 1);
		double tMaxZ = boundary(from.z, uz, stepZ, bz, 1);
		double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(ux);
		double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(uy);
		double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(uz);
		double t = t0;
		while (t <= t1) {
			double out = Math.min(Math.min(tMaxX, tMaxY), tMaxZ);
			BlockState state = section.getBlockState(bx & 15, by & 15, bz & 15);
			if (!state.isAir()) {
				cursor.set(bx, by, bz);
				if (ignored == null || !ignored.test(cursor)) {
					VoxelShape shape = state.getCollisionShape(level, cursor);
					if (!shape.isEmpty()) {
						BlockPos pos = cursor.immutable();
						BlockHitResult hit = shape.clip(at(from, ux, uy, uz, t - SHAPE_MARGIN), at(from, ux, uy, uz, out + SHAPE_MARGIN), pos);
						if (hit != null) {
							Vec3 point = hit.getLocation();
							double distance = Math.max(0.0, (point.x - from.x) * ux + (point.y - from.y) * uy + (point.z - from.z) * uz);
							if (distance <= length) {
								return new Result(Stop.BLOCK, distance, pos, point);
							}
						}
					}
				}
			}
			if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
				bx += stepX;
				t = tMaxX;
				tMaxX += tDeltaX;
			} else if (tMaxY <= tMaxZ) {
				by += stepY;
				t = tMaxY;
				tMaxY += tDeltaY;
			} else {
				bz += stepZ;
				t = tMaxZ;
				tMaxZ += tDeltaZ;
			}
			if (bx < bx0 || bx > bx0 + 15 || by < by0 || by > by0 + 15 || bz < bz0 || bz > bz0 + 15) {
				return null;
			}
		}
		return null;
	}

	/** Distance le long du rayon jusqu'à la prochaine frontière de cellule (taille {@code size}) sur un axe. */
	private static double boundary(double origin, double u, int step, int cell, int size) {
		if (step > 0) {
			return ((double) (cell + 1) * size - origin) / u;
		}
		if (step < 0) {
			return ((double) cell * size - origin) / u;
		}
		return Double.POSITIVE_INFINITY;
	}

	private static Vec3 at(Vec3 from, double ux, double uy, double uz, double t) {
		return new Vec3(from.x + ux * t, from.y + uy * t, from.z + uz * t);
	}

	/** Sections lues par le dernier rayon (mesures, tests). */
	public static int lastSections() {
		return lastSections;
	}
}
