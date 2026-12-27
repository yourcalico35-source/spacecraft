package com.spacecraft.space.earth;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Matrix3dc;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Faces de la Terre et leur repère (P6C_DESIGN §B) : normale extérieure n, tangentes t_u et t_v avec
 * {@code t_u × t_v = −n}, pour que la rotation de passage soit propre (déterminant 1).
 *
 * <table>
 *   <caption>Repères</caption>
 *   <tr><th>Face</th><th>n</th><th>t_u</th><th>t_v</th><th>R_f (espace → Overworld)</th></tr>
 *   <tr><td>{@link #TOP}</td><td>+Y</td><td>+X</td><td>+Z</td><td>identité</td></tr>
 *   <tr><td>{@link #EAST}</td><td>+X</td><td>−Y</td><td>+Z</td><td>+90° autour de Z</td></tr>
 *   <tr><td>{@link #WEST}</td><td>−X</td><td>+Y</td><td>+Z</td><td>−90° autour de Z</td></tr>
 *   <tr><td>{@link #SOUTH}</td><td>+Z</td><td>+X</td><td>−Y</td><td>−90° autour de X</td></tr>
 *   <tr><td>{@link #NORTH}</td><td>−Z</td><td>+X</td><td>+Y</td><td>+90° autour de X</td></tr>
 *   <tr><td>{@link #BOTTOM}</td><td>−Y</td><td>+X</td><td>−Z</td><td>180° autour de X</td></tr>
 * </table>
 *
 * <p>Rotation de passage {@code R_f = [X Z −Y]·[t_u t_v −n]ᵀ} : t_u → X, t_v → Z, −n → −Y. Un vaisseau qui entre dans
 * la face (vers −n) descend donc dans l'Overworld, et ses déplacements le long de la face suivent les axes de la carte
 * (a le long de t_u, b le long de t_v, {@link EarthMapping}). Elle s'applique à l'orientation, à la vitesse et à la vitesse
 * angulaire (norme conservée) ; {@link #toSpace()} = R_fᵀ pour la montée. Les matrices et quaternions exposés sont
 * partagés : types en lecture seule, à ne pas modifier par transtypage.
 *
 * <p>Point d'une face en coordonnées de face {@code (u, v) ∈ [−h ; h]²} : {@code C + h·n + u·t_u + v·t_v}
 * ({@link EarthMapping#surfacePoint}). Les textures de la carte suivront le même repère (u vers la droite, v vers le
 * bas : nord en haut sur le dessus). L'ordre des constantes est celui du masque {@link #bit()} et des encodages : ne pas
 * le changer.
 *
 * <p>Coins des cubes du ciel de l'espace et du masque de profondeur de la Terre ({@link #corner}) : 4 sommets par face,
 * {@code n + a·t_u + b·t_v} pour (a, b) = (−1, −1), (−1, 1), (1, 1), (1, −1), dans le sens direct vu de l'extérieur (on avance
 * le long de t_v, puis de t_u : {@code t_v × t_u = n}). Le pipeline élimine les faces arrière sur cet enroulement ; un seul ordre
 * pour le rendu et les tests ({@code ImposterCullingTest}). Les faces éclairées du ciel sont découpées en cases ({@link #point}),
 * dont les sommets se suivent dans le même ordre.
 */
public enum EarthFace {
	TOP(1, 1, 1, 0, 0, 0, 0, 1),
	EAST(0, 1, 0, -1, 0, 0, 0, 1),
	WEST(0, -1, 0, 1, 0, 0, 0, 1),
	SOUTH(2, 1, 1, 0, 0, 0, -1, 0),
	NORTH(2, -1, 1, 0, 0, 0, 1, 0),
	BOTTOM(1, -1, 1, 0, 0, 0, 0, -1);

	private static final EarthFace[] VALUES = values();
	/** Sommets par face d'un cube ({@link #corner}). */
	public static final int CORNERS = 4;

	private final int axis;
	private final int sign;
	private final Vec3 normal;
	private final Vec3 tangentU;
	private final Vec3 tangentV;
	private final Matrix3dc toOverworld;
	private final Matrix3dc toSpace;
	private final Quaterniondc rotationToOverworld;
	private final Quaterniondc rotationToSpace;
	private final Vector3fc[] corners = new Vector3fc[CORNERS];

	/**
	 * @param axis axe de la normale (0 : x, 1 : y, 2 : z)
	 * @param sign signe de la normale (±1)
	 */
	EarthFace(int axis, int sign, int ux, int uy, int uz, int vx, int vy, int vz) {
		this.axis = axis;
		this.sign = sign;
		this.normal = new Vec3(axis == 0 ? sign : 0, axis == 1 ? sign : 0, axis == 2 ? sign : 0);
		this.tangentU = new Vec3(ux, uy, uz);
		this.tangentV = new Vec3(vx, vy, vz);
		// R_f = A·Bᵀ, colonnes A = [X Z −Y] et B = [t_u t_v −n] : coefficients entiers, produit exact.
		Matrix3d world = new Matrix3d(new Vector3d(1, 0, 0), new Vector3d(0, 0, 1), new Vector3d(0, -1, 0));
		Matrix3d face = new Matrix3d(new Vector3d(ux, uy, uz), new Vector3d(vx, vy, vz),
			new Vector3d(-normal.x, -normal.y, -normal.z));
		Matrix3d rotation = world.mul(face.transpose(new Matrix3d()), new Matrix3d());
		this.toOverworld = rotation;
		this.toSpace = rotation.transpose(new Matrix3d());
		this.rotationToOverworld = new Quaterniond().setFromNormalized(rotation).normalize();
		this.rotationToSpace = new Quaterniond(rotationToOverworld).conjugate();
		for (int corner = 0; corner < CORNERS; corner++) {
			corners[corner] = point(cornerA(corner), cornerB(corner));
		}
	}

	/** Face de normale de signe {@code sign} le long de l'axe {@code axis} (0 : x, 1 : y, 2 : z). */
	public static EarthFace of(int axis, int sign) {
		return switch (axis) {
			case 0 -> sign > 0 ? EAST : WEST;
			case 1 -> sign > 0 ? TOP : BOTTOM;
			case 2 -> sign > 0 ? SOUTH : NORTH;
			default -> throw new IllegalArgumentException("Axe invalide : " + axis);
		};
	}

	/** Face d'indice {@link #ordinal()} (décodage réseau ou de sauvegarde), ou null si l'indice est hors bornes. */
	public static @Nullable EarthFace byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : null;
	}

	/** Axe de la normale (0 : x, 1 : y, 2 : z). */
	public int axis() {
		return axis;
	}

	/** Signe de la normale le long de {@link #axis()} (±1). */
	public int sign() {
		return sign;
	}

	/** Bit de la face dans un masque de faces ({@link EarthMapping.Imposter#visibleFaces()}). */
	public int bit() {
		return 1 << ordinal();
	}

	/** Normale extérieure n (unitaire). */
	public Vec3 normal() {
		return normal;
	}

	/** Tangente t_u (unitaire) : sens croissant de a (x de l'Overworld) sur la carte. */
	public Vec3 tangentU() {
		return tangentU;
	}

	/** Tangente t_v (unitaire) : sens croissant de b (z de l'Overworld) sur la carte. */
	public Vec3 tangentV() {
		return tangentV;
	}

	/** R_f : rotation de l'espace vers l'Overworld (descente), pour les vitesses et vitesses angulaires. */
	public Matrix3dc toOverworld() {
		return toOverworld;
	}

	/** R_fᵀ : rotation de l'Overworld vers l'espace (montée). */
	public Matrix3dc toSpace() {
		return toSpace;
	}

	/** R_f en quaternion unitaire : nouvelle orientation = R_f·q. */
	public Quaterniondc rotationToOverworld() {
		return rotationToOverworld;
	}

	/** R_fᵀ en quaternion unitaire (conjugué de {@link #rotationToOverworld()}) : orientation à la montée = R_fᵀ·q. */
	public Quaterniondc rotationToSpace() {
		return rotationToSpace;
	}

	/** Coordonnée a (le long de t_u, ±1) du coin {@code corner} (0 à {@value #CORNERS} − 1) d'une face. */
	public static int cornerA(int corner) {
		return Corners.A[corner];
	}

	/** Coordonnée b (le long de t_v, ±1) du coin {@code corner} d'une face. */
	public static int cornerB(int corner) {
		return Corners.B[corner];
	}

	/**
	 * Coordonnées (a, b) des coins, dans l'ordre des sommets : (−1, −1), (−1, 1), (1, 1), (1, −1). À part, car les champs statiques
	 * d'une énumération ne sont initialisés qu'après ses constantes, dont le constructeur lit cette table.
	 */
	private static final class Corners {
		static final int[] A = {-1, -1, 1, 1};
		static final int[] B = {-1, 1, 1, -1};
	}

	/**
	 * Point {@code n + a·t_u + b·t_v} de cette face du cube {@code [−1 ; 1]³}, a et b dans [−1 ; 1]. Une seule des trois valeurs
	 * compte par axe : aucun arrondi, un point d'une arête est le même vu de ses deux faces.
	 */
	public Vector3f point(float a, float b) {
		return new Vector3f((float) (normal.x + a * tangentU.x + b * tangentV.x), (float) (normal.y + a * tangentU.y + b * tangentV.y),
			(float) (normal.z + a * tangentU.z + b * tangentV.z));
	}

	/**
	 * Coin {@code corner} (0 à {@value #CORNERS} − 1) de cette face du cube {@code [−1 ; 1]³} : {@code n + a·t_u + b·t_v}, dans le
	 * sens direct vu de l'extérieur (voir l'en-tête). Partagé : en lecture seule.
	 */
	public Vector3fc corner(int corner) {
		return corners[corner];
	}
}
