package com.spacecraft.ship.math;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Rotation;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Une des 24 rotations « axiales » (matrices de permutation signée de déterminant +1).
 * Sert au désassemblage : l'orientation libre du vaisseau est ramenée à la plus proche de ces rotations.
 *
 * <p>{@code m[ligne][colonne]} : l'image du vecteur unité local {@code e_j} est la colonne {@code j}.
 */
public final class AxisRotation {
	public static final List<AxisRotation> ALL = buildAll();
	public static final AxisRotation IDENTITY = ALL.getFirst();

	private final int[][] m;

	private AxisRotation(int[][] m) {
		this.m = m;
	}

	/** Rotation axiale la plus proche (norme de Frobenius) de l'orientation donnée. */
	public static AxisRotation nearest(Quaterniondc rotation) {
		Matrix3d r = rotation.get(new Matrix3d());
		AxisRotation best = IDENTITY;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (AxisRotation candidate : ALL) {
			// trace(Mᵀ·R) = Σ M_ij·R_ij ; maximiser revient à minimiser ‖M − R‖.
			double score = 0.0;
			for (int i = 0; i < 3; i++) {
				for (int j = 0; j < 3; j++) {
					score += candidate.m[i][j] * r.get(j, i);
				}
			}
			if (score > bestScore) {
				bestScore = score;
				best = candidate;
			}
		}
		return best;
	}

	public int get(int row, int column) {
		return m[row][column];
	}

	/** Rotation inverse (transposée), elle aussi l'une des 24 (P8 lot C : relocalisations d'une fusion). */
	public AxisRotation inverse() {
		for (AxisRotation candidate : ALL) {
			boolean transposed = true;
			for (int i = 0; i < 3 && transposed; i++) {
				for (int j = 0; j < 3; j++) {
					if (candidate.m[i][j] != m[j][i]) {
						transposed = false;
						break;
					}
				}
			}
			if (transposed) {
				return candidate;
			}
		}
		throw new IllegalStateException("rotation axiale sans inverse : " + this);
	}

	/** Composée {@code this · other} (appliquer {@code other} puis {@code this}), elle aussi l'une des 24. */
	public AxisRotation compose(AxisRotation other) {
		int[][] product = new int[3][3];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				int sum = 0;
				for (int k = 0; k < 3; k++) {
					sum += m[i][k] * other.m[k][j];
				}
				product[i][j] = sum;
			}
		}
		for (AxisRotation candidate : ALL) {
			if (java.util.Arrays.deepEquals(candidate.m, product)) {
				return candidate;
			}
		}
		throw new IllegalStateException("composée hors des rotations axiales : " + this + " · " + other);
	}

	/**
	 * Quart de tour (+90°) autour de l'axe orienté {@code axis}, règle de la main droite : vu depuis la pointe de l'axe, le
	 * sens antihoraire (autour de {@code UP} : l'est va au nord). Sert à l'outil de construction des formes d'armure.
	 */
	public static AxisRotation quarterTurn(Direction axis) {
		// Matrice de Rodrigues pour θ = 90° : R = a·aᵀ + [a]ₓ (cos = 0, sin = 1).
		int[] a = {axis.getStepX(), axis.getStepY(), axis.getStepZ()};
		int[][] r = new int[3][3];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				r[i][j] = a[i] * a[j];
			}
		}
		r[0][1] -= a[2];
		r[0][2] += a[1];
		r[1][0] += a[2];
		r[1][2] -= a[0];
		r[2][0] -= a[1];
		r[2][1] += a[0];
		AxisRotation result = fromMatrix(r);
		if (result == null) {
			throw new IllegalStateException("quart de tour hors des rotations axiales : " + axis);
		}
		return result;
	}

	/** Rotation dont la matrice est {@code m} ({@code m[ligne][colonne]}), ou null si ce n'est pas l'une des 24. */
	public static @Nullable AxisRotation fromMatrix(int[][] m) {
		for (AxisRotation candidate : ALL) {
			if (java.util.Arrays.deepEquals(candidate.m, m)) {
				return candidate;
			}
		}
		return null;
	}

	/** Copie de la matrice ({@code [ligne][colonne]}). */
	public int[][] matrix() {
		return new int[][] {m[0].clone(), m[1].clone(), m[2].clone()};
	}

	/** Rang dans {@link #ALL} (0 : identité), stable : sert de codage compact (registre, réseau). */
	public int index() {
		return ALL.indexOf(this);
	}

	/** Rotation de rang {@code index} dans {@link #ALL} ; l'identité hors de [0, 23]. */
	public static AxisRotation byIndex(int index) {
		return index >= 0 && index < ALL.size() ? ALL.get(index) : IDENTITY;
	}

	/** Image d'un vecteur entier (déplacement entre blocs). */
	public BlockPos apply(int x, int y, int z) {
		return new BlockPos(
			m[0][0] * x + m[0][1] * y + m[0][2] * z,
			m[1][0] * x + m[1][1] * y + m[1][2] * z,
			m[2][0] * x + m[2][1] * y + m[2][2] * z);
	}

	/** Image d'un vecteur réel. */
	public Vector3d transform(double x, double y, double z, Vector3d dest) {
		return dest.set(
			m[0][0] * x + m[0][1] * y + m[0][2] * z,
			m[1][0] * x + m[1][1] * y + m[1][2] * z,
			m[2][0] * x + m[2][1] * y + m[2][2] * z);
	}

	public Direction apply(Direction direction) {
		BlockPos v = apply(direction.getStepX(), direction.getStepY(), direction.getStepZ());
		return Direction.getNearest(v.getX(), v.getY(), v.getZ(), direction);
	}

	public Direction.Axis apply(Direction.Axis axis) {
		return apply(Direction.fromAxisAndDirection(axis, Direction.AxisDirection.POSITIVE)).getAxis();
	}

	/** Vrai si la verticale est conservée (rotation autour de Y uniquement). */
	public boolean isYawOnly() {
		return m[1][1] == 1;
	}

	/** Rotation vanilla équivalente si {@link #isYawOnly()}, sinon null. */
	public Rotation asYawRotation() {
		if (!isYawOnly()) {
			return null;
		}
		Direction north = apply(Direction.NORTH);
		for (Rotation rotation : Rotation.values()) {
			if (rotation.rotate(Direction.NORTH) == north) {
				return rotation;
			}
		}
		return null;
	}

	public Quaterniond toQuaternion() {
		// Matrix3d(m00, m01, m02, ...) prend les colonnes : m<colonne><ligne>.
		Matrix3d matrix = new Matrix3d(
			m[0][0], m[1][0], m[2][0],
			m[0][1], m[1][1], m[2][1],
			m[0][2], m[1][2], m[2][2]);
		return new Quaterniond().setFromNormalized(matrix).normalize();
	}

	private static List<AxisRotation> buildAll() {
		List<AxisRotation> result = new ArrayList<>(24);
		int[][] permutations = {{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}};
		for (int[] perm : permutations) {
			for (int signs = 0; signs < 8; signs++) {
				int[][] matrix = new int[3][3];
				for (int row = 0; row < 3; row++) {
					matrix[row][perm[row]] = ((signs >> row) & 1) == 0 ? 1 : -1;
				}
				if (determinant(matrix) == 1) {
					result.add(new AxisRotation(matrix));
				}
			}
		}
		return List.copyOf(result);
	}

	private static int determinant(int[][] a) {
		return a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1])
			- a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
			+ a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]);
	}

	@Override
	public String toString() {
		return "AxisRotation" + java.util.Arrays.deepToString(m);
	}
}
