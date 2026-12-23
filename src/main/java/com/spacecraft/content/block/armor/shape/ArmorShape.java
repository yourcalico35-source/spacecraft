package com.spacecraft.content.block.armor.shape;

import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.block.Mirror;

/**
 * Catalogue des formes d'armure (ARMOR_SHAPES_DESIGN §4). Chaque forme : identifiant (suffixe des ids de bloc), part
 * Space Engineers (plaques / 25, qui fixe masse, composants et temps de soudure), géométrie canonique écrite comme
 * intersection du cube et de demi-espaces {@code a·x + b·y + c·z ≤ d} (repère : x = est, y = haut, z = sud ; « base » = face
 * DOWN, « dos » = face NORTH), volume et nombre de sommets attendus (vérifiés en JUnit contre la géométrie calculée).
 *
 * <p>Symétries et représentants canoniques des orientations : calculés à partir des sommets, une fois.
 */
public enum ArmorShape implements StringRepresentable {
	/** Pente 45° : prisme, normale inclinée (0,1,1)/√2 ; faces pleines : bas, nord. */
	SLOPE_1X1("slope_1x1", 13 / 25.0, 1 / 2.0, 6, part(h(0, 1, 1, 1))),
	/** Coin : tétraèdre trirectangle, normale (1,1,1)/√3 ; trois triangles posés, aucune face pleine. */
	CORNER("corner", 4 / 25.0, 1 / 6.0, 4, part(h(1, 1, 1, 1))),
	/** Coin inversé : cube moins le coin haut-nord-ouest, normale (−1,1,−1)/√3 ; faces pleines : bas, sud, est. */
	INV_CORNER("inv_corner", 21 / 25.0, 5 / 6.0, 7, part(h(-1, 1, -1, 0))),
	/** Demi-bloc : y ≤ ½ (dessus intérieur au cube) ; face pleine : bas. */
	HALF_BLOCK("half_block", 0.5, 1 / 2.0, 8, part(h(0, 1, 0, 0.5))),
	/** Pente 2×1, base : 2y + z ≤ 2, normale (0,2,1)/√5 ; flancs en trapèze ; faces pleines : bas, nord. */
	SLOPE_2X1_BASE("slope_2x1_base", 19 / 25.0, 3 / 4.0, 8, part(h(0, 2, 1, 2))),
	/** Pente 2×1, pointe (demi-pente de SE) : 2y + z ≤ 1, dos de hauteur ½ ; face pleine : bas. Se pose au sud de la base. */
	SLOPE_2X1_TIP("slope_2x1_tip", 7 / 25.0, 1 / 4.0, 6, part(h(0, 2, 1, 1))),
	// Lot 2 : la part est le volume (pas de valeur de SE vérifiée), les 24 orientations sont distinctes.
	/** Coin 2×1, base : x + y + z/2 ≤ 1, triangle plein au nord, demi-triangle au sud ; normale (2,2,1)/3. */
	CORNER_2X1_BASE("corner_2x1_base", 7 / 24.0, 7 / 24.0, 6, part(h(1, 1, 0.5, 1))),
	/** Coin 2×1, pointe : 2x + 2y + z ≤ 1, se pose au sud de la base. */
	CORNER_2X1_TIP("corner_2x1_tip", 1 / 24.0, 1 / 24.0, 4, part(h(2, 2, 1, 1))),
	/** Coin inversé 2×1, base : −2x + 2y + z ≤ 2 (cube moins un petit tétraèdre haut-sud-ouest). */
	INV_CORNER_2X1_BASE("inv_corner_2x1_base", 23 / 24.0, 23 / 24.0, 9, part(h(-2, 2, 1, 2))),
	/** Coin inversé 2×1, pointe : −2x + 2y + z ≤ 1, se pose au sud de la base. */
	INV_CORNER_2X1_TIP("inv_corner_2x1_tip", 17 / 24.0, 17 / 24.0, 8, part(h(-2, 2, 1, 1))),
	/**
	 * Coin incliné : pyramide de toit en croupe, sommet en haut-nord-ouest (x + y ≤ 1 et y + z ≤ 1) ; ses faces inclinées sont dans
	 * le plan des pentes voisines (dos à l'ouest et au nord).
	 */
	SLOPED_CORNER("sloped_corner", 1 / 3.0, 1 / 3.0, 5, part(h(1, 1, 0, 1), h(0, 1, 1, 1))),
	/**
	 * Noue (coin incliné inversé) : union de deux pentes, non convexe, y ≤ 1 − min(x, z) ; parties {x ≤ z, x + y ≤ 1} et
	 * {x ≥ z, y + z ≤ 1}, face commune x = z supprimée ; faces pleines : bas, ouest, nord.
	 */
	INV_SLOPED_CORNER("inv_sloped_corner", 2 / 3.0, 2 / 3.0, 7, part(h(1, 0, -1, 0), h(1, 1, 0, 1)), part(h(-1, 0, 1, 0), h(0, 1, 1, 1)));

	public static final StringRepresentable.EnumCodec<ArmorShape> CODEC = StringRepresentable.fromEnum(ArmorShape::values);

	private final String id;
	private final double part;
	private final double expectedVolume;
	private final int expectedVertices;
	private final ShapeGeometry geometry;

	ArmorShape(String id, double part, double expectedVolume, int expectedVertices, double[][]... parts) {
		this.id = id;
		this.part = part;
		this.expectedVolume = expectedVolume;
		this.expectedVertices = expectedVertices;
		this.geometry = ShapeGeometry.of(parts);
	}

	private static double[] h(double a, double b, double c, double d) {
		return new double[] {a, b, c, d};
	}

	private static double[][] part(double[]... halfSpaces) {
		return halfSpaces;
	}

	/** Suffixe des identifiants de bloc ({@code light_armor_<id>}). */
	public String id() {
		return id;
	}

	/** Part du bloc plein (plaques de SE / 25) : masse, composants et temps en découlent ({@code ArmorMaterial}). */
	public double part() {
		return part;
	}

	public double expectedVolume() {
		return expectedVolume;
	}

	public int expectedVertices() {
		return expectedVertices;
	}

	/** Géométrie canonique (orientation {@link ShapeOrientation#NORTH_UP}). */
	public ShapeGeometry geometry() {
		return geometry;
	}

	/** Géométrie tournée par l'orientation (calculée une fois). */
	public ShapeGeometry geometry(ShapeOrientation orientation) {
		return Tables.ORIENTED[ordinal()][orientation.ordinal()];
	}

	/** Rotations qui laissent la forme inchangée (groupe de symétrie propre). */
	public List<AxisRotation> symmetries() {
		return Tables.SYMMETRIES[ordinal()];
	}

	/** Représentant canonique (ordinal le plus petit) de la classe de l'orientation. */
	public ShapeOrientation canonical(ShapeOrientation orientation) {
		return Tables.CANONICAL[ordinal()][orientation.ordinal()];
	}

	/** Orientations canoniques, dans l'ordre. */
	public List<ShapeOrientation> canonicalOrientations() {
		return Tables.DISTINCT[ordinal()];
	}

	/**
	 * Matrice d'une symétrie miroir de la forme (permutation signée de déterminant −1 autour du centre, qui la laisse
	 * inchangée) : sert au miroir des états, {@code T' = M·T·σ}.
	 */
	public int[][] mirrorSymmetry() {
		int[][] m = Tables.MIRROR[ordinal()];
		return new int[][] {m[0].clone(), m[1].clone(), m[2].clone()};
	}

	/** Orientation (canonique) de la forme vue dans le miroir {@code mirror}. */
	public ShapeOrientation mirrored(ShapeOrientation orientation, Mirror mirror) {
		if (mirror == Mirror.NONE) {
			return canonical(orientation);
		}
		int[][] product = multiply(multiply(ShapeOrientation.mirrorMatrix(mirror), orientation.rotation().matrix()), Tables.MIRROR[ordinal()]);
		AxisRotation rotation = AxisRotation.fromMatrix(product);
		if (rotation == null) {
			throw new IllegalStateException("miroir hors des rotations axiales : " + this + " " + orientation + " " + mirror);
		}
		return canonical(ShapeOrientation.of(rotation));
	}

	@Override
	public String getSerializedName() {
		return id;
	}

	@Override
	public String toString() {
		return name().toLowerCase(Locale.ROOT);
	}

	static int[][] multiply(int[][] a, int[][] b) {
		int[][] r = new int[3][3];
		for (int i = 0; i < 3; i++) {
			for (int j = 0; j < 3; j++) {
				for (int k = 0; k < 3; k++) {
					r[i][j] += a[i][k] * b[k][j];
				}
			}
		}
		return r;
	}

	/** Les 48 permutations signées (24 rotations, 24 symétries impropres). */
	static List<int[][]> signedPermutations() {
		List<int[][]> result = new ArrayList<>(48);
		int[][] permutations = {{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}};
		for (int[] perm : permutations) {
			for (int signs = 0; signs < 8; signs++) {
				int[][] matrix = new int[3][3];
				for (int row = 0; row < 3; row++) {
					matrix[row][perm[row]] = ((signs >> row) & 1) == 0 ? 1 : -1;
				}
				result.add(matrix);
			}
		}
		return result;
	}

	static int determinant(int[][] a) {
		return a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1])
			- a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
			+ a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]);
	}

	/**
	 * La matrice (autour du centre du cube) laisse-t-elle la forme inchangée ? On compare les ensembles de faces (chaque face :
	 * ensemble de ses sommets) : les sommets seuls ne suffisent pas pour une forme non convexe (la noue a les sommets d'un coin
	 * inversé).
	 */
	static boolean preserves(ShapeGeometry geometry, int[][] m) {
		Set<Set<Long>> faces = faceKeys(geometry, null);
		return faces.equals(faceKeys(geometry, m));
	}

	/** Faces de la géométrie (ensembles de clés de sommets), transformées par {@code m} autour du centre si non nul. */
	public static Set<Set<Long>> faceKeys(ShapeGeometry geometry, int @org.jspecify.annotations.Nullable [][] m) {
		Set<Set<Long>> faces = new HashSet<>();
		for (ShapeGeometry.Face face : geometry.faces()) {
			Set<Long> keys = new HashSet<>();
			for (double[] v : face.vertices()) {
				if (m == null) {
					keys.add(ShapeGeometry.key(v));
					continue;
				}
				double x = v[0] - 0.5;
				double y = v[1] - 0.5;
				double z = v[2] - 0.5;
				keys.add(ShapeGeometry.key(new double[] {
					m[0][0] * x + m[0][1] * y + m[0][2] * z + 0.5,
					m[1][0] * x + m[1][1] * y + m[1][2] * z + 0.5,
					m[2][0] * x + m[2][1] * y + m[2][2] * z + 0.5}));
			}
			faces.add(keys);
		}
		return faces;
	}

	/** Tables calculées au premier accès (après la construction des valeurs et des orientations). */
	private static final class Tables {
		static final ArmorShape[] SHAPES = values();
		static final ShapeGeometry[][] ORIENTED = new ShapeGeometry[SHAPES.length][ShapeOrientation.values().length];
		@SuppressWarnings("unchecked")
		static final List<AxisRotation>[] SYMMETRIES = new List[SHAPES.length];
		static final ShapeOrientation[][] CANONICAL = new ShapeOrientation[SHAPES.length][ShapeOrientation.values().length];
		@SuppressWarnings("unchecked")
		static final List<ShapeOrientation>[] DISTINCT = new List[SHAPES.length];
		static final int[][][] MIRROR = new int[SHAPES.length][][];

		static {
			for (ArmorShape shape : SHAPES) {
				int s = shape.ordinal();
				List<AxisRotation> symmetries = new ArrayList<>();
				for (AxisRotation rotation : AxisRotation.ALL) {
					if (preserves(shape.geometry, rotation.matrix())) {
						symmetries.add(rotation);
					}
				}
				SYMMETRIES[s] = List.copyOf(symmetries);
				for (int[][] m : signedPermutations()) {
					if (determinant(m) == -1 && preserves(shape.geometry, m)) {
						MIRROR[s] = m;
						break;
					}
				}
				if (MIRROR[s] == null) {
					throw new IllegalStateException("forme sans plan de symétrie : " + shape);
				}
				List<ShapeOrientation> distinct = new ArrayList<>();
				for (ShapeOrientation orientation : ShapeOrientation.values()) {
					ORIENTED[s][orientation.ordinal()] = shape.geometry.rotated(orientation.rotation());
					// Classe de T : {T·S, S symétrie} ; représentant = ordinal le plus petit.
					ShapeOrientation best = orientation;
					for (AxisRotation symmetry : symmetries) {
						ShapeOrientation candidate = ShapeOrientation.of(orientation.rotation().compose(symmetry));
						if (candidate.ordinal() < best.ordinal()) {
							best = candidate;
						}
					}
					CANONICAL[s][orientation.ordinal()] = best;
					if (best == orientation) {
						distinct.add(orientation);
					}
				}
				DISTINCT[s] = List.copyOf(distinct);
			}
		}
	}
}
