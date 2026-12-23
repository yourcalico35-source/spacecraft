package com.spacecraft.ship.wheel;

import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;

/**
 * Géométrie pure d'une roue (WHEELS_DESIGN §1 et « Blocs »), dans le repère où sont données ses données : coordonnées locales
 * de blocs du corps pour une roue de vaisseau, ou du monde pour un bloc posé. Aucune dépendance au monde ni au corps.
 *
 * <p>Repère d'une roue : centre {@code c} de son bloc de suspension, axe {@code a} (face de montage, unitaire : la roue est
 * hors du bloc, de ce côté), haut {@code up} (unitaire, ⟂ {@code a} : la suspension travaille le long de {@code u = −up}, le
 * −Y local du vaisseau), sens de roulement {@code f0 = a × up} au signe près (orienté vers l'avant du poste par
 * {@link WheelDrive}).
 * <ul>
 *   <li>centre de roue à pleine détente {@code E = c + a·(½ + jambe + largeur/2) − up·(axleDrop + hauteur)}, jambe de suspension de
 *       {@value #STRUT_GAP} bloc entre la face du carter et le flanc intérieur de la roue ;</li>
 *   <li>centre en butée haute {@code A = E + up·course} : la compression {@code x ∈ [0, course]} se mesure depuis la pleine
 *       détente (ressort au repos), {@code x = course} en butée ;</li>
 *   <li>hauteur réglée positive = roue plus basse (véhicule plus haut) ; une course réduite abaisse la butée haute, la pleine
 *       détente ne bouge pas.</li>
 * </ul>
 * Disposition lue dans {@link WheelLayout} (source unique du rendu et de la physique : {@code axleOffset = ½ + 0,375 + largeur/2},
 * {@code axleDepth = axleDrop + hauteur − compression}).
 */
public final class WheelGeometry {
	/** Positions des rayons d'une ligne le long du sens de roulement, en fractions du rayon (§1), centre d'abord. */
	static final double[] RAY_FRACTIONS = {0.0, 0.35, -0.35, 0.65, -0.65, 0.85, -0.85, 0.95, -0.95};
	/** Rayons par ligne. */
	public static final int RAYS_PER_LINE = RAY_FRACTIONS.length;
	/** Lignes de rayons aux deux bords de la bande de roulement, après les lignes réparties ({@link WheelSize#rayLines}). */
	public static final int EDGE_LINES = 2;
	/** Retrait (blocs) des lignes de bord depuis le flanc : une roue qui longe un bloc au ras de son flanc ne le touche pas. */
	static final double EDGE_INSET = 0.02;
	/** Rayons d'une roue de la plus grande taille (3 lignes réparties et 2 de bord). */
	public static final int MAX_RAYS = (3 + EDGE_LINES) * RAYS_PER_LINE;
	/** Recouvrement (blocs) en deçà duquel un bloc voisin effleure le volume balayé sans le gêner (faces jointives). */
	static final double OBSTRUCTION_EPSILON = 1.0e-6;
	/** Jambe de suspension entre la face du carter et le flanc intérieur de la roue (blocs) : {@link WheelLayout#STRUT_GAP}. */
	public static final double STRUT_GAP = WheelLayout.STRUT_GAP;

	private WheelGeometry() {
	}

	/** Grille vue par le test d'obstruction : vrai si la case {@code (x, y, z)} est occupée par un bloc de l'ensemble. */
	@FunctionalInterface
	public interface Occupancy {
		boolean occupied(int x, int y, int z);
	}

	/** Distance du centre de la roue au centre de son bloc, le long de l'axe : demi-bloc, jambe, demi-largeur ({@link WheelLayout#axleOffset}). */
	public static double lateralOffset(WheelSize size) {
		return WheelLayout.axleOffset(size);
	}

	/**
	 * Position, le long de l'axe de roue, de la ligne de rayons {@code line} : les {@code size.rayLines()} premières sont réparties sur
	 * la largeur de la bande, les {@link #EDGE_LINES} suivantes sont à ses bords ({@link #EDGE_INSET} en retrait des flancs).
	 */
	public static double lineOffset(WheelSize size, int line) {
		int lines = size.rayLines();
		double width = size.definition().width();
		if (line >= lines) {
			return line == lines ? EDGE_INSET - width * 0.5 : width * 0.5 - EDGE_INSET;
		}
		return width * ((line + 0.5) / lines - 0.5);
	}

	/** Demi-cordes {@code √(r² − x_k²)} des rayons d'une ligne, par taille : relues à chaque rayon de chaque sous-pas. */
	private static final double[][] HALF_CHORDS = halfChords();

	private static double[][] halfChords() {
		WheelSize[] sizes = WheelSize.values();
		double[][] chords = new double[sizes.length][RAYS_PER_LINE];
		for (WheelSize size : sizes) {
			double r = size.definition().radius();
			for (int k = 0; k < RAYS_PER_LINE; k++) {
				double along = RAY_FRACTIONS[k] * r;
				chords[size.ordinal()][k] = Math.sqrt(Math.max(0.0, r * r - along * along));
			}
		}
		return chords;
	}

	/** Demi-corde de la roue au rayon {@code ray} d'une ligne : distance de son départ au bas de la roue en butée haute (blocs). */
	static double halfChord(WheelSize size, int ray) {
		return HALF_CHORDS[size.ordinal()][ray];
	}

	/** Position du rayon {@code ray} ({@code 0 ≤ ray < RAYS_PER_LINE}) le long du sens de roulement (blocs). */
	public static double rayOffset(WheelSize size, int ray) {
		return RAY_FRACTIONS[ray] * size.definition().radius();
	}

	/**
	 * Centre de roue en butée haute (point A, §1) d'une roue de centre de bloc {@code c}, d'axe {@code a} et de haut {@code up}
	 * (unitaires), pour une course et une hauteur réglées : {@code out = x, y, z}.
	 */
	public static void topCenter(double cx, double cy, double cz, double ax, double ay, double az, double upX, double upY, double upZ,
			WheelSize size, double travel, double height, double[] out) {
		center(cx, cy, cz, ax, ay, az, upX, upY, upZ, size, WheelLayout.axleDepth(size, height, travel), out);
	}

	/** Point A d'une roue de spécification {@code spec} (repère du corps). */
	public static void topCenter(WheelSet.Spec spec, double[] out) {
		topCenter(spec.x(), spec.y(), spec.z(), spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), spec.size(),
			spec.travel(), spec.height(), out);
	}

	/** Centre de roue à pleine détente (point E, compression nulle) d'une roue de spécification {@code spec}. */
	public static void fullExtensionCenter(WheelSet.Spec spec, double[] out) {
		center(spec, 0.0, out);
	}

	/**
	 * Centre de roue à la compression {@code compression} (0 : pleine détente, point E ; la course : butée haute, point A) d'une roue
	 * de spécification {@code spec} : là où la roue est, pour la physique comme pour le rendu.
	 */
	public static void center(WheelSet.Spec spec, double compression, double[] out) {
		center(spec.x(), spec.y(), spec.z(), spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), spec.size(),
			WheelLayout.axleDepth(spec.size(), spec.height(), compression), out);
	}

	private static void center(double cx, double cy, double cz, double ax, double ay, double az, double upX, double upY, double upZ,
			WheelSize size, double drop, double[] out) {
		double lateral = lateralOffset(size);
		out[0] = cx + ax * lateral - upX * drop;
		out[1] = cy + ay * lateral - upY * drop;
		out[2] = cz + az * lateral - upZ * drop;
	}

	/** Sens de roulement non orienté {@code a × up} (unitaire si {@code a} et {@code up} le sont et sont orthogonaux). */
	public static void rollingDirection(double ax, double ay, double az, double upX, double upY, double upZ, double[] out) {
		out[0] = ay * upZ - az * upY;
		out[1] = az * upX - ax * upZ;
		out[2] = ax * upY - ay * upX;
	}

	/**
	 * Sens de roulement orienté vers l'avant du poste {@code forward} (WHEELS_DESIGN, « Commandes ») : {@code f0 = ±(a × up)}
	 * avec {@code f0·forward > 0} ; une roue « en crabe » (axe parallèle à l'avant : {@code |f0·forward| < |f0·right|}, droite
	 * {@code right = forward × up}) est orientée vers la droite. Renvoie vrai pour une roue en crabe.
	 */
	public static boolean orientedRolling(double ax, double ay, double az, double upX, double upY, double upZ, double forwardX,
			double forwardY, double forwardZ, double rightX, double rightY, double rightZ, double[] out) {
		rollingDirection(ax, ay, az, upX, upY, upZ, out);
		double alongForward = out[0] * forwardX + out[1] * forwardY + out[2] * forwardZ;
		double alongRight = out[0] * rightX + out[1] * rightY + out[2] * rightZ;
		boolean crab = Math.abs(alongForward) < Math.abs(alongRight);
		double reference = crab ? alongRight : alongForward;
		if (reference < 0.0) {
			out[0] = -out[0];
			out[1] = -out[1];
			out[2] = -out[2];
		}
		return crab;
	}

	/**
	 * Volume balayé par la roue (§« Blocs », encombrement) : la roue sur toute sa course et, si elle braque, sur tout son
	 * braquage autour de {@code up}, plus sa jambe, depuis la face de montage. Boîte alignée sur les axes du repère des données,
	 * {@code out = minX, minY, minZ, maxX, maxY, maxZ}. Braquée, la roue (rectangle {@code 2r × largeur} vu de dessus) tourne
	 * autour de son centre : la boîte couvre exactement l'union des rectangles tournés de {@code ±maxSteer} (au plus 45°) le long du
	 * roulement ; le long de l'axe, elle va de la face de montage (jambe comprise) au flanc extérieur le plus loin.
	 */
	public static void sweptBox(double cx, double cy, double cz, double ax, double ay, double az, double upX, double upY, double upZ,
			WheelSize size, double travel, double height, double maxSteer, double[] out) {
		WheelDefinition definition = size.definition();
		double r = definition.radius();
		double halfWidth = definition.width() * 0.5;
		double steer = Math.clamp(maxSteer, 0.0, Math.PI / 4.0);
		double rolling = steer > 0.0 ? rollingExtent(r, halfWidth, steer) : r;
		double axial = steer > 0.0 ? axialExtent(r, halfWidth, steer) : halfWidth;
		double lateral = lateralOffset(size);
		// Repère de la roue relatif au centre du bloc : le long de f0 [−rolling, rolling], de l'axe [a0, a1], de up [u0, u1].
		double a0 = 0.5;
		double a1 = lateral + axial;
		double drop = definition.axleDrop() + height;
		double u0 = -drop - r;
		double u1 = -drop + travel + r;
		double am = (a0 + a1) * 0.5;
		double um = (u0 + u1) * 0.5;
		double ah = (a1 - a0) * 0.5;
		double uh = (u1 - u0) * 0.5;
		double[] f = new double[3];
		rollingDirection(ax, ay, az, upX, upY, upZ, f);
		double mx = cx + ax * am + upX * um;
		double my = cy + ay * am + upY * um;
		double mz = cz + az * am + upZ * um;
		double ex = Math.abs(f[0]) * rolling + Math.abs(ax) * ah + Math.abs(upX) * uh;
		double ey = Math.abs(f[1]) * rolling + Math.abs(ay) * ah + Math.abs(upY) * uh;
		double ez = Math.abs(f[2]) * rolling + Math.abs(az) * ah + Math.abs(upZ) * uh;
		out[0] = mx - ex;
		out[1] = my - ey;
		out[2] = mz - ez;
		out[3] = mx + ex;
		out[4] = my + ey;
		out[5] = mz + ez;
	}

	/** Volume balayé d'une roue de spécification {@code spec} (braquage compris si elle braque). */
	public static void sweptBox(WheelSet.Spec spec, double[] out) {
		sweptBox(spec.x(), spec.y(), spec.z(), spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), spec.size(),
			spec.travel(), spec.height(), spec.steering() ? spec.maxSteer() : 0.0, out);
	}

	/** Demi-étendue le long de f0 de l'union des rectangles tournés de 0 à {@code steer} : {@code max r·cos φ + w/2·sin φ}. */
	static double rollingExtent(double r, double halfWidth, double steer) {
		double peak = Math.atan2(halfWidth, r);
		return steer >= peak ? Math.hypot(r, halfWidth) : r * Math.cos(steer) + halfWidth * Math.sin(steer);
	}

	/** Demi-étendue le long de l'axe de la même union : {@code max r·sin φ + w/2·cos φ}. */
	static double axialExtent(double r, double halfWidth, double steer) {
		double peak = Math.atan2(r, halfWidth);
		return steer >= peak ? Math.hypot(r, halfWidth) : r * Math.sin(steer) + halfWidth * Math.cos(steer);
	}

	/**
	 * Vrai si un bloc de l'ensemble ({@code occupied}) recoupe le volume balayé {@code box} (au-delà de
	 * {@link #OBSTRUCTION_EPSILON}), le bloc de suspension {@code (ownX, ownY, ownZ)} excepté. Avertissement seulement : une roue
	 * gênée fonctionne (le terrain n'est jamais une gêne).
	 */
	public static boolean obstructed(double[] box, int ownX, int ownY, int ownZ, Occupancy occupied) {
		int x0 = (int) Math.floor(box[0] + OBSTRUCTION_EPSILON);
		int y0 = (int) Math.floor(box[1] + OBSTRUCTION_EPSILON);
		int z0 = (int) Math.floor(box[2] + OBSTRUCTION_EPSILON);
		int x1 = (int) Math.floor(box[3] - OBSTRUCTION_EPSILON);
		int y1 = (int) Math.floor(box[4] - OBSTRUCTION_EPSILON);
		int z1 = (int) Math.floor(box[5] - OBSTRUCTION_EPSILON);
		for (int x = x0; x <= x1; x++) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if ((x != ownX || y != ownY || z != ownZ) && occupied.occupied(x, y, z)) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Obstruction du volume balayé d'une roue de spécification {@code spec} par les blocs de son ensemble. */
	public static boolean obstructed(WheelSet.Spec spec, Occupancy occupied) {
		double[] box = new double[6];
		sweptBox(spec, box);
		return obstructed(box, (int) Math.floor(spec.x()), (int) Math.floor(spec.y()), (int) Math.floor(spec.z()), occupied);
	}

	/** Vrai si deux volumes balayés se recoupent (au-delà de {@link #OBSTRUCTION_EPSILON}) : deux roues qui se gênent. */
	public static boolean overlaps(double[] a, double[] b) {
		for (int axis = 0; axis < 3; axis++) {
			if (a[axis] >= b[axis + 3] - OBSTRUCTION_EPSILON || b[axis] >= a[axis + 3] - OBSTRUCTION_EPSILON) {
				return false;
			}
		}
		return true;
	}

	/** Vrai si les volumes balayés de deux roues se recoupent. */
	public static boolean overlaps(WheelSet.Spec a, WheelSet.Spec b) {
		double[] boxA = new double[6];
		double[] boxB = new double[6];
		sweptBox(a, boxA);
		sweptBox(b, boxB);
		return overlaps(boxA, boxB);
	}
}
