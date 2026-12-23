package com.spacecraft.space.earth;

import com.spacecraft.space.slice.SpaceSlices;

/**
 * Disposition de la Terre (P6C_DESIGN §A, §B, décision D2), immuable : un cube de centre {@code (centerX, centerY,
 * centerZ)} et de demi-arête {@code halfSize} dans la tranche 0 de l'espace (dont le repère local est le repère global,
 * {@link SpaceSlices}), dont la surface est une carte réduite au 1:{@code scale} du carré de l'Overworld centré sur
 * l'ancre {@code (anchorX, anchorZ)} (le point d'apparition persisté).
 *
 * <p>Une face couvre {@link #faceSpan()} = L = 2·h·k blocs d'Overworld ; la carte entière couvre le carré
 * {@code [−1,5L ; 1,5L]²} autour de l'ancre ({@link #mapHalfExtent()}), découpé en 3×3 cases (correspondance :
 * {@link EarthMapping}).
 *
 * <p>Une instance plutôt que des champs statiques : la disposition est envoyée aux clients (ancre comprise) et les tests
 * en imposent une réduite (h = 16 dans les GameTests). Les constantes de disposition fixent le monde (carte, marge sans
 * astéroïde) : un changement impose de régénérer la carte. Les réglages de transit et d'imposteur sont des champs
 * statiques modifiables, comme {@code OrbitSettings}, en attendant le fichier de configuration. Java pur, sûr entre fils.
 *
 * @param centerX  centre du cube (blocs, repère de la tranche 0)
 * @param centerY  centre du cube
 * @param centerZ  centre du cube
 * @param halfSize demi-arête h (blocs, &gt; 0)
 * @param scale    échelle k de la carte (blocs d'Overworld par bloc de face latérale ou du dessus, &gt; 0) ; le dessous est
 *                 au 1:2k
 * @param anchorX  ancre de la carte dans l'Overworld (x du point d'apparition)
 * @param anchorZ  ancre de la carte dans l'Overworld (z du point d'apparition)
 */
public record EarthLayout(double centerX, double centerY, double centerZ, double halfSize, double scale, double anchorX, double anchorZ) {
	// --- Disposition (D2 : constantes, elles fixent la carte et le champ d'astéroïdes) ----------------------------------

	/** Centre de la Terre : emprise x, z ∈ [−3072 ; −1024], y ∈ [−1536 ; 512] avec {@link #HALF_SIZE}. */
	public static final double CENTER_X = -2048.0;
	public static final double CENTER_Y = -512.0;
	public static final double CENTER_Z = -2048.0;
	/** Demi-arête h : cube de 2 km. */
	public static final double HALF_SIZE = 1024.0;
	/** Échelle k : L = 2·h·k = 16 384 blocs d'Overworld par face, le dessus couvre ±8,2 km autour de l'ancre. */
	public static final double MAP_SCALE = 8.0;
	/**
	 * Marge sans astéroïde autour de la Terre (blocs, distance signée à sa surface, plus la portée de l'astéroïde, en
	 * coordonnées globales). 2 048 avant le 2026-10-15 : elle tenait les blocs de chunk hors de portée de vue derrière
	 * l'imposteur, rôle repris par le masque de profondeur de la Terre (client, {@code EarthDepthMask}). Elle ne garde plus que
	 * des abords propres : entrée dans la Terre (2 blocs) et sortie des entités ({@link #CLEARANCE_MARGIN}), arrivée d'une
	 * montée ({@link #spaceArrivalGap} plus le dépassement, ≤ 112 blocs, plus la coque du vaisseau), silhouette du cube dégagée.
	 * Elle ne touche plus les tranches ±1, dont les blocs sont à plus de 800 blocs de la Terre.
	 */
	public static final double ASTEROID_CLEARANCE = 256.0;
	/** Une entité chargée à moins de cette distance de la surface (ou dedans) est sortie par la face la plus proche. */
	public static final double CLEARANCE_MARGIN = 32.0;

	/** Disposition du jeu, ancre à l'origine tant que le point d'apparition n'est pas connu ({@link #withAnchor}). */
	public static final EarthLayout DEFAULT = new EarthLayout(CENTER_X, CENTER_Y, CENTER_Z, HALF_SIZE, MAP_SCALE, 0.0, 0.0);

	// --- Réglages de transit (§A ; tranche 0 seulement) --------------------------------------------------------------

	/** Déclencheur d'entrée : la boîte du vaisseau (ou du joueur) dépasse la face d'au moins cette profondeur (blocs). */
	public static double entryPenetration = 2.0;
	/** Arrivée dans l'Overworld : y = arrivée de la descente − min(pénétration, ce plafond). */
	public static double maxArrivalPenetration = 24.0;
	/** Montée : écart entre la face et la boîte du vaisseau à l'arrivée, avant le dépassement du seuil (blocs). */
	public static double spaceArrivalGap = 48.0;
	/** Montée : dépassement du seuil de l'Overworld reporté au-delà de {@link #spaceArrivalGap}, au plus (blocs). */
	public static double maxArrivalOvershoot = 64.0;

	// --- Réglages de l'imposteur du ciel (§H) -----------------------------------------------------------------------

	/** Distance de l'imposteur : D = clamp(ce facteur × distance de vue lointaine ; minimum ; maximum). */
	public static double imposterDepthFactor = 0.8;
	public static double imposterMinDistance = 96.0;
	public static double imposterMaxDistance = 1536.0;

	public EarthLayout {
		if (!(halfSize > 0.0) || !Double.isFinite(halfSize)) {
			throw new IllegalArgumentException("Demi-arête de la Terre invalide : " + halfSize);
		}
		if (!(scale > 0.0) || !Double.isFinite(scale)) {
			throw new IllegalArgumentException("Échelle de la carte invalide : " + scale);
		}
		if (!Double.isFinite(centerX) || !Double.isFinite(centerY) || !Double.isFinite(centerZ)
			|| !Double.isFinite(anchorX) || !Double.isFinite(anchorZ)) {
			throw new IllegalArgumentException("Centre ou ancre de la Terre non fini");
		}
	}

	/** Même disposition, ancrée sur un autre point de l'Overworld. */
	public EarthLayout withAnchor(double x, double z) {
		return new EarthLayout(centerX, centerY, centerZ, halfSize, scale, x, z);
	}

	/** L : blocs d'Overworld couverts par une face (côté du carré central de la carte). */
	public double faceSpan() {
		return 2.0 * halfSize * scale;
	}

	/** Demi-côté (1,5L) du carré de l'Overworld couvert par la carte, autour de l'ancre. */
	public double mapHalfExtent() {
		return 1.5 * faceSpan();
	}

	public double minX() {
		return centerX - halfSize;
	}

	public double maxX() {
		return centerX + halfSize;
	}

	public double minY() {
		return centerY - halfSize;
	}

	public double maxY() {
		return centerY + halfSize;
	}

	public double minZ() {
		return centerZ - halfSize;
	}

	public double maxZ() {
		return centerZ + halfSize;
	}

	/** Coordonnée du centre sur un axe (0 : x, 1 : y, 2 : z). */
	public double center(int axis) {
		return switch (axis) {
			case 0 -> centerX;
			case 1 -> centerY;
			case 2 -> centerZ;
			default -> throw new IllegalArgumentException("Axe invalide : " + axis);
		};
	}

	/** Le point (repère de la tranche 0) est dans le cube fermé. */
	public boolean contains(double x, double y, double z) {
		return Math.abs(x - centerX) <= halfSize && Math.abs(y - centerY) <= halfSize && Math.abs(z - centerZ) <= halfSize;
	}
}
