package com.spacecraft.blueprint;

import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Placement d'un plan dans le repère d'une grille (P9_DESIGN §9.4), pur : {@code g = origine + R·(p − ancre)}, avec
 * {@code R} une des 24 rotations axiales. Positions de grille : monde pour une grille statique, locales pour un vaisseau
 * (la projection d'un projecteur de bord suit donc le vaisseau sans calcul).
 *
 * <p>Construit par {@link #of} depuis le projecteur : origine = position du projecteur + décalage (non tourné, repère de la
 * grille) ; {@code R = R_joueur · R_alignement}, où {@code R_alignement} amène l'orientation du projecteur d'ancre du plan
 * sur celle du projecteur réel (identité pour un plan sans projecteur, ou des orientations égales). Un vaisseau capturé
 * puis projeté par son propre projecteur, sans réglage, coïncide donc exactement avec lui-même.
 */
public final class BlueprintTransform {
	public static final BlueprintTransform IDENTITY = new BlueprintTransform(BlockPos.ZERO, AxisRotation.IDENTITY, BlockPos.ZERO);

	private final BlockPos origin;
	private final AxisRotation rotation;
	private final AxisRotation inverse;
	private final BlockPos anchor;

	public BlueprintTransform(BlockPos origin, AxisRotation rotation, BlockPos anchor) {
		this.origin = origin.immutable();
		this.rotation = rotation;
		this.inverse = rotation.inverse();
		this.anchor = anchor.immutable();
	}

	/**
	 * Placement du plan {@code anchor}/{@code anchorFacing} par un projecteur en {@code projector} orienté {@code facing},
	 * avec le décalage et la rotation choisis par le joueur.
	 */
	public static BlueprintTransform of(BlockPos projector, Direction facing, BlockPos anchor, @Nullable Direction anchorFacing, BlockPos offset,
		AxisRotation userRotation) {
		return new BlueprintTransform(projector.offset(offset), userRotation.compose(alignment(facing, anchorFacing)), anchor);
	}

	/** {@code R_alignement} : identité pour un plan sans projecteur. */
	private static AxisRotation alignment(Direction facing, @Nullable Direction anchorFacing) {
		return anchorFacing == null ? AxisRotation.IDENTITY : align(anchorFacing, facing);
	}

	/**
	 * Rotation du joueur à régler quand toute la grille tourne de {@code grid}, projecteur compris (il était orienté {@code facing}),
	 * pour que la projection tourne avec elle : {@code R_joueur' = G · R_joueur · R_alignement · R_alignement'⁻¹}. Elle peut différer de
	 * l'identité même si le joueur n'avait rien tourné : l'alignement ne voit que la face du projecteur, pas le tour fait autour d'elle.
	 */
	public static AxisRotation turnedUserRotation(Direction facing, @Nullable Direction anchorFacing, AxisRotation userRotation, AxisRotation grid) {
		return grid.compose(userRotation).compose(alignment(facing, anchorFacing)).compose(alignment(grid.apply(facing), anchorFacing).inverse());
	}

	/** Rotation axiale qui amène {@code from} sur {@code to}, la plus proche de l'identité (trace maximale). */
	public static AxisRotation align(Direction from, Direction to) {
		AxisRotation best = AxisRotation.IDENTITY;
		int bestTrace = Integer.MIN_VALUE;
		for (AxisRotation candidate : AxisRotation.ALL) {
			if (candidate.apply(from) != to) {
				continue;
			}
			int trace = candidate.get(0, 0) + candidate.get(1, 1) + candidate.get(2, 2);
			if (trace > bestTrace) {
				bestTrace = trace;
				best = candidate;
			}
		}
		return best;
	}

	public BlockPos origin() {
		return origin;
	}

	public AxisRotation rotation() {
		return rotation;
	}

	public BlockPos anchor() {
		return anchor;
	}

	/** Case de grille de la case de plan {@code plan}. */
	public BlockPos toGrid(BlockPos plan) {
		return toGrid(plan.getX(), plan.getY(), plan.getZ());
	}

	/**
	 * Case de grille de la case de plan (x, y, z). Calcul en {@code long}, ramené aux bornes d'un {@code int} : aucun débordement,
	 * même pour une ancre ou des cases extrêmes (un plan relu est déjà borné, {@code BlueprintData#impossibleGeometry}).
	 */
	public BlockPos toGrid(int x, int y, int z) {
		return apply(rotation, (long) x - anchor.getX(), (long) y - anchor.getY(), (long) z - anchor.getZ(), origin);
	}

	/** Case de plan de la case de grille {@code grid} (réciproque exacte de {@link #toGrid}, sans débordement). */
	public BlockPos toPlan(BlockPos grid) {
		return apply(inverse, (long) grid.getX() - origin.getX(), (long) grid.getY() - origin.getY(), (long) grid.getZ() - origin.getZ(), anchor);
	}

	/** {@code base + R·(dx, dy, dz)} en {@code long}, chaque coordonnée ramenée aux bornes d'un {@code int}. */
	private static BlockPos apply(AxisRotation rotation, long dx, long dy, long dz, BlockPos base) {
		return new BlockPos(
			clamp(base.getX() + rotation.get(0, 0) * dx + rotation.get(0, 1) * dy + rotation.get(0, 2) * dz),
			clamp(base.getY() + rotation.get(1, 0) * dx + rotation.get(1, 1) * dy + rotation.get(1, 2) * dz),
			clamp(base.getZ() + rotation.get(2, 0) * dx + rotation.get(2, 1) * dy + rotation.get(2, 2) * dz));
	}

	private static int clamp(long value) {
		return (int) Math.clamp(value, Integer.MIN_VALUE, Integer.MAX_VALUE);
	}

	/**
	 * Volume d'une boîte (cases), saturé à {@link Long#MAX_VALUE} : portées calculées en {@code long} (une boîte de
	 * {@code Integer.MIN_VALUE} à {@code Integer.MAX_VALUE} ne déborde pas), produit sans débordement. Sert à comparer à une borne
	 * ({@code BlueprintSettings#maxScanVolume}) avant tout parcours.
	 */
	public static long volume(BoundingBox box) {
		long x = (long) box.maxX() - box.minX() + 1L;
		long y = (long) box.maxY() - box.minY() + 1L;
		long z = (long) box.maxZ() - box.minZ() + 1L;
		if (x <= 0L || y <= 0L || z <= 0L) {
			return 0L;
		}
		try {
			return Math.multiplyExact(Math.multiplyExact(x, y), z);
		} catch (ArithmeticException e) {
			return Long.MAX_VALUE;
		}
	}

	/** Direction de plan vue dans la grille. */
	public Direction toGrid(Direction planDirection) {
		return rotation.apply(planDirection);
	}

	/** Boîte de grille d'une boîte de plan (bornes comprises). */
	public BoundingBox toGrid(BoundingBox plan) {
		BlockPos a = toGrid(plan.minX(), plan.minY(), plan.minZ());
		BlockPos b = toGrid(plan.maxX(), plan.maxY(), plan.maxZ());
		return BoundingBox.fromCorners(a, b);
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof BlueprintTransform that && origin.equals(that.origin) && rotation == that.rotation && anchor.equals(that.anchor);
	}

	@Override
	public int hashCode() {
		return (origin.hashCode() * 31 + rotation.index()) * 31 + anchor.hashCode();
	}

	@Override
	public String toString() {
		return "BlueprintTransform[origine " + origin.toShortString() + ", rotation " + rotation.index() + ", ancre " + anchor.toShortString() + "]";
	}
}
