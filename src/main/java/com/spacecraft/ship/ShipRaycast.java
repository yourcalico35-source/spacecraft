package com.spacecraft.ship;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Lancer de rayon contre les blocs d'un vaisseau : le segment monde est ramené dans le repère local (où les
 * blocs sont alignés sur la grille), puis parcouru voxel par voxel (DDA d'Amanatides et Woo) à l'intérieur de la
 * boîte des blocs. Chaque bloc rencontré est testé avec sa forme de contour exacte (dalle, escalier, vitre…).
 *
 * <p>Surcharges filtrées (caméra, lot 5 : halo) : seuls les blocs acceptés par le filtre arrêtent le rayon (les vitres,
 * {@code !canOcclude()}, ne masquent pas le joueur) ; les autres sont traversés.
 *
 * <p>Variante des projectiles vanilla ({@link #clipLocalColliders}, docs/PROJECTILES_DESIGN.md) : formes de <b>collision</b>
 * (comme {@code ClipContext.Block.COLLIDER} des flèches et objets lancés), formes vides traversées, départ intérieur signalé.
 */
public final class ShipRaycast {
	/** Filtre neutre des surcharges sans filtre : tout bloc non vide arrête le rayon. */
	private static final Predicate<BlockState> ANY_BLOCK = state -> true;

	private ShipRaycast() {
	}

	/**
	 * Bloc de vaisseau touché : position locale, point d'impact monde, distance depuis l'origine du rayon, face touchée
	 * (repère local) et point d'impact local.
	 */
	public record Hit(ShipEntity ship, BlockPos localPos, Vec3 location, double distance, Direction face, Vec3 localLocation) {
	}

	/** Premier bloc du vaisseau touché par le segment monde {@code [from, to]}, ou null. */
	public static @Nullable Hit clip(ShipEntity ship, Vec3 from, Vec3 to) {
		return clip(ship, from, to, ANY_BLOCK);
	}

	/**
	 * Premier bloc du vaisseau accepté par {@code filter} touché par le segment monde {@code [from, to]}, ou null ; les blocs
	 * refusés sont traversés.
	 */
	public static @Nullable Hit clip(ShipEntity ship, Vec3 from, Vec3 to, Predicate<BlockState> filter) {
		ShipBlockStorage storage = ship.getStorage();
		if (storage.bounds() == null || from.distanceTo(to) < 1.0e-9) {
			return null;
		}
		AABB worldBox = ship.getWorldBounds();
		if (!worldBox.contains(from) && worldBox.clip(from, to).isEmpty()) {
			return null;
		}
		ShipTransform pose = ship.getTransform();
		LocalHit hit = clipLocal(storage, pose.toLocal(from), pose.toLocal(to), filter);
		if (hit == null) {
			return null;
		}
		return new Hit(ship, hit.pos(), pose.toWorld(hit.location()), hit.t() * from.distanceTo(to), hit.face(), hit.location());
	}

	/**
	 * Bloc local touché le long d'un segment local : position, point d'impact local, face (repère local), paramètre
	 * {@code t ∈ [0, 1]} le long du segment et départ intérieur ({@code inside} : le segment part dans la forme du bloc, impact à
	 * {@code t = 0}, face opposée au mouvement ; seulement pour {@link #clipLocalColliders}).
	 */
	public record LocalHit(BlockPos pos, Vec3 location, Direction face, double t, boolean inside) {
		/** Impact sur une face, segment parti hors du bloc. */
		public LocalHit(BlockPos pos, Vec3 location, Direction face, double t) {
			this(pos, location, face, t, false);
		}
	}

	/**
	 * Premier bloc du stockage touché par le segment <b>local</b> {@code [start, end]} (P9, lot 4 : balayage relatif des
	 * projectiles, dont les extrémités sont ramenées par deux poses différentes), ou null.
	 */
	public static @Nullable LocalHit clipLocal(ShipBlockStorage storage, Vec3 start, Vec3 end) {
		return clipLocal(storage, start, end, ANY_BLOCK);
	}

	/** Comme {@link #clipLocal(ShipBlockStorage, Vec3, Vec3)}, seuls les blocs acceptés par {@code filter} arrêtent le rayon. */
	public static @Nullable LocalHit clipLocal(ShipBlockStorage storage, Vec3 start, Vec3 end, Predicate<BlockState> filter) {
		return traverse(storage, start, end, filter, false, false);
	}

	/**
	 * Premier bloc du stockage touché par le segment local {@code [start, end]}, formes de <b>collision</b> (projectiles vanilla,
	 * docs/PROJECTILES_DESIGN.md), ou null. Les formes de collision vides (fleurs, torches, panneaux…) sont traversées. Un segment
	 * qui part dans la forme d'un bloc (test vanilla de {@code VoxelShape.clip} : point à 0,001 du segment) : impact intérieur à
	 * {@code t = 0} ({@link LocalHit#inside}), ou bloc ignoré si {@code skipStartInside} (premier tick d'un projectile, parti dans
	 * un bloc : il n'y reste pas coincé, il en sort).
	 */
	public static @Nullable LocalHit clipLocalColliders(ShipBlockStorage storage, Vec3 start, Vec3 end, boolean skipStartInside) {
		return traverse(storage, start, end, ANY_BLOCK, true, skipStartInside);
	}

	/**
	 * Parcours commun : DDA dans la boîte des blocs, chaque bloc non vide accepté par {@code filter} testé avec sa forme de contour
	 * (surcharge d'interaction comprise) ou, {@code colliders}, sa forme de collision.
	 */
	private static @Nullable LocalHit traverse(ShipBlockStorage storage, Vec3 start, Vec3 end, Predicate<BlockState> filter, boolean colliders,
		boolean skipStartInside) {
		BoundingBox bounds = storage.bounds();
		double worldLength = start.distanceTo(end);
		if (bounds == null || worldLength < 1.0e-9) {
			return null;
		}
		Vec3 delta = end.subtract(start);

		// Entrée dans la boîte locale des blocs (paramètre t ∈ [0, 1] le long du segment).
		AABB localBox = new AABB(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1, bounds.maxY() + 1, bounds.maxZ() + 1);
		double tEnter = 0.0;
		if (!localBox.contains(start)) {
			Vec3 entry = localBox.clip(start, end).orElse(null);
			if (entry == null) {
				return null;
			}
			tEnter = entry.distanceTo(start) / worldLength;
		}
		Vec3 entryPoint = start.add(delta.scale(tEnter));
		int x = Mth.clamp(Mth.floor(entryPoint.x), bounds.minX(), bounds.maxX());
		int y = Mth.clamp(Mth.floor(entryPoint.y), bounds.minY(), bounds.maxY());
		int z = Mth.clamp(Mth.floor(entryPoint.z), bounds.minZ(), bounds.maxZ());

		int stepX = (int) Math.signum(delta.x);
		int stepY = (int) Math.signum(delta.y);
		int stepZ = (int) Math.signum(delta.z);
		double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(delta.x);
		double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(delta.y);
		double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(delta.z);
		double tMaxX = boundaryParameter(start.x, delta.x, x, stepX);
		double tMaxY = boundaryParameter(start.y, delta.y, y, stepY);
		double tMaxZ = boundaryParameter(start.z, delta.z, z, stepZ);

		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		while (x >= bounds.minX() && x <= bounds.maxX() && y >= bounds.minY() && y <= bounds.maxY()
				&& z >= bounds.minZ() && z <= bounds.maxZ()) {
			BlockState state = storage.getBlockState(x, y, z);
			if (!state.isAir() && filter.test(state)) {
				cursor.set(x, y, z);
				if (colliders) {
					VoxelShape shape = state.getCollisionShape(EmptyBlockGetter.INSTANCE, cursor);
					BlockHitResult hit = shape.isEmpty() ? null : shape.clip(start, end, cursor);
					if (hit != null && !(hit.isInside() && skipStartInside)) {
						double t = hit.isInside() ? 0.0 : hit.getLocation().distanceTo(start) / worldLength;
						return new LocalHit(cursor.immutable(), hit.getLocation(), hit.getDirection(), t, hit.isInside());
					}
				} else {
					VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, cursor);
					// Surcharge d'interaction comme le lancer de rayon vanilla : impact sur la vraie forme, face de la forme
					// d'interaction si elle est touchée avant (formes d'armure : face du cube par où le rayon entre).
					BlockHitResult hit = EmptyBlockGetter.INSTANCE.clipWithInteractionOverride(start, end, cursor, shape, state);
					if (hit != null) {
						double t = hit.getLocation().distanceTo(start) / worldLength;
						return new LocalHit(cursor.immutable(), hit.getLocation(), hit.getDirection(), t);
					}
				}
			}
			if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
				if (tMaxX > 1.0) {
					return null;
				}
				x += stepX;
				tMaxX += tDeltaX;
			} else if (tMaxY <= tMaxZ) {
				if (tMaxY > 1.0) {
					return null;
				}
				y += stepY;
				tMaxY += tDeltaY;
			} else {
				if (tMaxZ > 1.0) {
					return null;
				}
				z += stepZ;
				tMaxZ += tDeltaZ;
			}
		}
		return null;
	}

	/** Paramètre t où le segment quitte la cellule {@code cell} sur un axe (infini si pas de mouvement sur cet axe). */
	private static double boundaryParameter(double start, double delta, int cell, int step) {
		if (step > 0) {
			return (cell + 1 - start) / delta;
		}
		if (step < 0) {
			return (cell - start) / delta;
		}
		return Double.POSITIVE_INFINITY;
	}
}
