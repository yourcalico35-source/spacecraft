package com.spacecraft.space.earth;

import com.spacecraft.space.slice.SpaceSlices;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Correspondance Terre ↔ Overworld et géométrie du cube (fonctions pures, P6C_DESIGN §B et §H). Toutes les positions de
 * l'espace sont dans le repère de la tranche 0 (repère global) ; celles de l'Overworld sont des (x, z) de blocs.
 *
 * <p><b>Patron en croix plus les coins sous la Terre.</b> Le carré {@code [−1,5L ; 1,5L]²} autour de l'ancre
 * ({@code a = x − sx}, {@code b = z − sz}) est découpé en 3×3 cases : la case centrale va sur le dessus, les cases N, S, E,
 * O sur les faces latérales (1:k), les 4 coins sur les 4 quadrants du dessous (1:2k). En coordonnées de face
 * {@code (u, v) ∈ [−h ; h]²} ({@link EarthFace}) :
 *
 * <table>
 *   <caption>Face → Overworld (L = 2·h·k)</caption>
 *   <tr><th>Face</th><th>a</th><th>b</th></tr>
 *   <tr><td>dessus</td><td>k·u</td><td>k·v</td></tr>
 *   <tr><td>est / ouest</td><td>±L + k·u</td><td>k·v</td></tr>
 *   <tr><td>sud / nord</td><td>k·u</td><td>±L + k·v</td></tr>
 *   <tr><td>dessous</td><td>2k·u ± L/2 (signe de u)</td><td>2k·v ± L/2 (signe de v)</td></tr>
 * </table>
 *
 * <p>C'est la table du plan ({@code a = L/2 + k·d} avec {@code d = (cy + h) − y} sur la face est, etc.) réécrite dans le
 * repère des faces : la correspondance est affine par morceaux, continue sur les 4 arêtes du dessus, et suit la rotation
 * {@code R_f} (un déplacement δ dans le plan d'une face devient {@code k·(R_f·δ)} en (x, z) ; 2k sous la Terre). Elle est
 * bijective hors des coutures, de mesure nulle : arêtes verticales et arêtes du dessous (un même point du cube y a deux
 * images, une par face) et axes centraux du dessous (u = 0 ou v = 0, rattachés au côté positif ; leur image est aussi
 * celle d'une arête latérale, et l'inverse rend la face latérale). Comme t_v = −Z sous la Terre (rotation propre), le
 * quadrant sud-est du dessous porte le coin nord-est de la carte, et ainsi de suite (miroir nord-sud des coins ; aucune
 * continuité n'est demandée sur ces arêtes).
 *
 * <p><b>Inverse.</b> Bornage à ±1,5L avec drapeau « hors carte » ; dessus si |a| et |b| ≤ L/2, face latérale si l'un des
 * deux dépasse, dessous si les deux dépassent ; sur une frontière exacte, le côté du centre.
 */
public final class EarthMapping {
	private static final double SQRT_3 = Math.sqrt(3.0);

	private EarthMapping() {
	}

	/**
	 * Point de la surface de la Terre.
	 *
	 * @param position   point sur la face (repère de la tranche 0)
	 * @param outsideMap la position d'Overworld d'origine était hors de la carte et a été ramenée sur son bord (« Hors de
	 *                   la carte orbitale ») ; toujours faux pour un point venu de l'espace
	 */
	public record SurfacePoint(EarthFace face, Vec3 position, boolean outsideMap) {
		/** Point à cette distance de la surface le long de la normale extérieure (arrivée d'une montée). */
		public Vec3 above(double distance) {
			Vec3 n = face.normal();
			return position.add(n.x * distance, n.y * distance, n.z * distance);
		}
	}

	/** Position horizontale dans l'Overworld (blocs). */
	public record OverworldPoint(double x, double z) {
	}

	/**
	 * Imposteur de la Terre pour une caméra (§H) : le cube unité {@code [−1 ; 1]³} est dessiné avec la matrice
	 * {@code T(offset)·S(halfSize)} dans le repère de la caméra (origine à l'œil, axes du monde). C'est une homothétie de
	 * centre la caméra et de rapport {@code scale} ≤ 1 : chaque point garde sa direction exacte, et tout le cube tient à moins
	 * de la distance D ({@link #imposterDistance}).
	 *
	 * @param offsetX      centre de l'imposteur relatif à la caméra (s·r)
	 * @param halfSize     demi-arête de l'imposteur (s·h)
	 * @param scale        rapport s = min(1, D/(|r| + h√3))
	 * @param visibleFaces masque des faces tournées vers la caméra ({@link EarthFace#bit()}), jamais vide
	 */
	public record Imposter(double offsetX, double offsetY, double offsetZ, double halfSize, double scale, int visibleFaces) {
		public boolean isVisible(EarthFace face) {
			return (visibleFaces & face.bit()) != 0;
		}
	}

	// --- Coordonnées de face ------------------------------------------------------------------------------------------

	/** Point {@code C + h·n + u·t_u + v·t_v} de la face, {@code (u, v)} en blocs depuis son centre. */
	public static Vec3 surfacePoint(EarthLayout layout, EarthFace face, double u, double v) {
		double h = layout.halfSize();
		Vec3 n = face.normal();
		Vec3 tu = face.tangentU();
		Vec3 tv = face.tangentV();
		return new Vec3(layout.centerX() + h * n.x + u * tu.x + v * tv.x,
			layout.centerY() + h * n.y + u * tu.y + v * tv.y,
			layout.centerZ() + h * n.z + u * tu.z + v * tv.z);
	}

	/** Coordonnée u d'un point (projection sur t_u depuis le centre, non bornée). */
	public static double faceU(EarthLayout layout, EarthFace face, double x, double y, double z) {
		return dot(face.tangentU(), x - layout.centerX(), y - layout.centerY(), z - layout.centerZ());
	}

	/** Coordonnée v d'un point (projection sur t_v depuis le centre, non bornée). */
	public static double faceV(EarthLayout layout, EarthFace face, double x, double y, double z) {
		return dot(face.tangentV(), x - layout.centerX(), y - layout.centerY(), z - layout.centerZ());
	}

	/** Projection du point sur le plan de la face, bornée au carré de la face. */
	public static SurfacePoint project(EarthLayout layout, EarthFace face, double x, double y, double z) {
		double h = layout.halfSize();
		double u = Math.clamp(faceU(layout, face, x, y, z), -h, h);
		double v = Math.clamp(faceV(layout, face, x, y, z), -h, h);
		return new SurfacePoint(face, surfacePoint(layout, face, u, v), false);
	}

	// --- Face → Overworld -------------------------------------------------------------------------------------------

	/**
	 * Position d'Overworld d'un point de la face {@code face} : le point est d'abord projeté sur la face et borné à son carré
	 * (un point au-dessus de la face donne celui qu'il surplombe).
	 */
	public static OverworldPoint toOverworld(EarthLayout layout, EarthFace face, double x, double y, double z) {
		double h = layout.halfSize();
		double k = layout.scale();
		double span = layout.faceSpan();
		double u = Math.clamp(faceU(layout, face, x, y, z), -h, h);
		double v = Math.clamp(faceV(layout, face, x, y, z), -h, h);
		double a = switch (face) {
			case TOP, SOUTH, NORTH -> k * u;
			case EAST -> span + k * u;
			case WEST -> -span + k * u;
			case BOTTOM -> corner(u, k, span);
		};
		double b = switch (face) {
			case TOP, EAST, WEST -> k * v;
			case SOUTH -> span + k * v;
			case NORTH -> -span + k * v;
			case BOTTOM -> corner(v, k, span);
		};
		return new OverworldPoint(layout.anchorX() + a, layout.anchorZ() + b);
	}

	public static OverworldPoint toOverworld(EarthLayout layout, EarthFace face, Vec3 point) {
		return toOverworld(layout, face, point.x, point.y, point.z);
	}

	/** Position d'Overworld d'un point de surface (point d'entrée noté, arrivée affichée au HUD). */
	public static OverworldPoint toOverworld(EarthLayout layout, SurfacePoint point) {
		return toOverworld(layout, point.face(), point.position());
	}

	/** Dessous : quadrant de coordonnée t ∈ [−h ; h] → |a| ∈ [L/2 ; 1,5L], au 1:2k, couture t = 0 du côté positif. */
	private static double corner(double t, double k, double span) {
		return 2.0 * k * t + (t < 0.0 ? -0.5 * span : 0.5 * span);
	}

	// --- Overworld → face -------------------------------------------------------------------------------------------

	/**
	 * Point de surface correspondant à une position (x, z) de l'Overworld, borné au carré de la carte (drapeau
	 * {@link SurfacePoint#outsideMap()} ; une coordonnée NaN compte comme hors carte et est ramenée sur l'ancre).
	 */
	public static SurfacePoint toEarth(EarthLayout layout, double x, double z) {
		double k = layout.scale();
		double span = layout.faceSpan();
		double half = 0.5 * span;
		double max = layout.mapHalfExtent();
		double a = x - layout.anchorX();
		double b = z - layout.anchorZ();
		boolean outside = !(Math.abs(a) <= max && Math.abs(b) <= max);
		a = clampToMap(a, max);
		b = clampToMap(b, max);
		boolean pastA = Math.abs(a) > half;
		boolean pastB = Math.abs(b) > half;
		EarthFace face;
		double u;
		double v;
		if (!pastA && !pastB) {
			face = EarthFace.TOP;
			u = a / k;
			v = b / k;
		} else if (!pastB) {
			face = a > 0.0 ? EarthFace.EAST : EarthFace.WEST;
			u = (a - Math.copySign(span, a)) / k;
			v = b / k;
		} else if (!pastA) {
			face = b > 0.0 ? EarthFace.SOUTH : EarthFace.NORTH;
			u = a / k;
			v = (b - Math.copySign(span, b)) / k;
		} else {
			face = EarthFace.BOTTOM;
			u = (a - Math.copySign(half, a)) / (2.0 * k);
			v = (b - Math.copySign(half, b)) / (2.0 * k);
		}
		return new SurfacePoint(face, surfacePoint(layout, face, u, v), outside);
	}

	private static double clampToMap(double value, double max) {
		return Double.isNaN(value) ? 0.0 : Math.clamp(value, -max, max);
	}

	// --- Entrée dans la Terre ---------------------------------------------------------------------------------------

	/**
	 * Face d'entrée d'un point (centre de masse) : l'axe du plus grand écart {@code |p_i − c_i|}, du côté de son signe ;
	 * en cas d'égalité, Y, puis X, puis Z (le centre exact donne le dessus). Pour un point dans le cube, c'est la face la
	 * plus proche (sortie d'une entité prise dans la Terre).
	 */
	public static EarthFace entryFace(EarthLayout layout, double x, double y, double z) {
		double dx = x - layout.centerX();
		double dy = y - layout.centerY();
		double dz = z - layout.centerZ();
		double ax = Math.abs(dx);
		double ay = Math.abs(dy);
		double az = Math.abs(dz);
		if (ay >= ax && ay >= az) {
			return dy < 0.0 ? EarthFace.BOTTOM : EarthFace.TOP;
		}
		if (ax >= az) {
			return dx < 0.0 ? EarthFace.WEST : EarthFace.EAST;
		}
		return dz < 0.0 ? EarthFace.NORTH : EarthFace.SOUTH;
	}

	public static EarthFace entryFace(EarthLayout layout, Vec3 point) {
		return entryFace(layout, point.x, point.y, point.z);
	}

	/**
	 * Point d'entrée d'un point (centre de masse) : sa face d'entrée, et le point projeté sur cette face et borné. À noter
	 * au premier déclenchement : il ne doit pas dériver pendant une attente.
	 */
	public static SurfacePoint entryPoint(EarthLayout layout, Vec3 point) {
		return project(layout, entryFace(layout, point), point.x, point.y, point.z);
	}

	/**
	 * Pénétration d'une boîte (bornes monde) par une face : profondeur dont la boîte dépasse le plan de la face vers
	 * l'intérieur du cube ; négative (moins la distance au plan) si elle est encore devant ;
	 * {@link Double#NEGATIVE_INFINITY} si sa projection sur le plan ne recouvre pas la face (recouvrement strict : une boîte
	 * qui ne fait que toucher une arête n'entre pas par cette face).
	 */
	public static double penetration(EarthLayout layout, EarthFace face, double minX, double minY, double minZ,
		double maxX, double maxY, double maxZ) {
		int axis = face.axis();
		double h = layout.halfSize();
		for (int tangent = 1; tangent <= 2; tangent++) {
			int t = (axis + tangent) % 3;
			double c = layout.center(t);
			if (!(component(t, minX, minY, minZ) < c + h && component(t, maxX, maxY, maxZ) > c - h)) {
				return Double.NEGATIVE_INFINITY;
			}
		}
		double plane = layout.center(axis) + face.sign() * h;
		return face.sign() > 0 ? plane - component(axis, minX, minY, minZ) : component(axis, maxX, maxY, maxZ) - plane;
	}

	public static double penetration(EarthLayout layout, EarthFace face, Vec3 min, Vec3 max) {
		return penetration(layout, face, min.x, min.y, min.z, max.x, max.y, max.z);
	}

	/** Pénétration d'une boîte par la face d'entrée de son centre. */
	public static double penetration(EarthLayout layout, Vec3 min, Vec3 max) {
		EarthFace face = entryFace(layout, 0.5 * (min.x + max.x), 0.5 * (min.y + max.y), 0.5 * (min.z + max.z));
		return penetration(layout, face, min, max);
	}

	/** Déclencheur d'entrée : la boîte pénètre d'au moins {@link EarthLayout#entryPenetration} par la face d'entrée de son centre. */
	public static boolean entersEarth(EarthLayout layout, Vec3 min, Vec3 max) {
		return penetration(layout, min, max) >= EarthLayout.entryPenetration;
	}

	// --- Distances et rayon -----------------------------------------------------------------------------------------

	/** Distance signée d'un point à la surface du cube : positive dehors (euclidienne), négative dedans. */
	public static double distanceToSurface(EarthLayout layout, double x, double y, double z) {
		double h = layout.halfSize();
		double qx = Math.abs(x - layout.centerX()) - h;
		double qy = Math.abs(y - layout.centerY()) - h;
		double qz = Math.abs(z - layout.centerZ()) - h;
		double ox = Math.max(qx, 0.0);
		double oy = Math.max(qy, 0.0);
		double oz = Math.max(qz, 0.0);
		return Math.sqrt(ox * ox + oy * oy + oz * oz) + Math.min(Math.max(qx, Math.max(qy, qz)), 0.0);
	}

	public static double distanceToSurface(EarthLayout layout, Vec3 point) {
		return distanceToSurface(layout, point.x, point.y, point.z);
	}

	/** Distance euclidienne (≥ 0) entre une boîte et le cube ; 0 s'ils se touchent ou se recoupent. */
	public static double distance(EarthLayout layout, Vec3 min, Vec3 max) {
		double gx = Math.max(0.0, Math.max(min.x - layout.maxX(), layout.minX() - max.x));
		double gy = Math.max(0.0, Math.max(min.y - layout.maxY(), layout.minY() - max.y));
		double gz = Math.max(0.0, Math.max(min.z - layout.maxZ(), layout.minZ() - max.z));
		return Math.sqrt(gx * gx + gy * gy + gz * gz);
	}

	/** Tolérance de {@link #clearanceShift} : une boîte déjà sortie à un arrondi près n'est pas déplacée de nouveau. */
	public static final double CLEARANCE_TOLERANCE = 1.0e-6;

	/**
	 * Sortie d'une boîte prise dans la Terre ou trop près d'elle (P6C_DESIGN §I, {@code EarthClearance}) : translation le long
	 * de la normale extérieure de la face la plus proche ({@link #entryFace} du centre de la boîte), juste assez longue pour
	 * que la boîte soit à {@code margin} blocs du plan de cette face, donc à {@code margin} au moins du cube. Null si la boîte
	 * en est déjà à {@code margin} ou plus ({@link #distance}, à {@link #CLEARANCE_TOLERANCE} près) ; sinon la translation est
	 * strictement positive le long de la normale et nulle sur les deux autres axes.
	 *
	 * @param min    coin bas de la boîte (repère de la tranche 0)
	 * @param max    coin haut de la boîte
	 * @param margin distance voulue entre la boîte et la surface (blocs, &gt; 0)
	 */
	public static @Nullable Vec3 clearanceShift(EarthLayout layout, Vec3 min, Vec3 max, double margin) {
		if (!(distance(layout, min, max) < margin - CLEARANCE_TOLERANCE)) {
			return null;
		}
		EarthFace face = entryFace(layout, 0.5 * (min.x + max.x), 0.5 * (min.y + max.y), 0.5 * (min.z + max.z));
		double amount = clearanceAlong(layout, face, min, max, margin);
		Vec3 n = face.normal();
		return new Vec3(n.x * amount, n.y * amount, n.z * amount);
	}

	/**
	 * Longueur dont il faut déplacer la boîte le long de la normale extérieure de {@code face} pour qu'elle soit tout entière à
	 * {@code margin} blocs devant le plan de cette face (donc à {@code margin} au moins du cube) ; négative ou nulle si elle
	 * l'est déjà. Sert à sortir plusieurs boîtes du même décalage (groupe amarré : la plus exigeante fixe la longueur).
	 */
	public static double clearanceAlong(EarthLayout layout, EarthFace face, Vec3 min, Vec3 max, double margin) {
		int axis = face.axis();
		double plane = layout.center(axis) + face.sign() * layout.halfSize();
		double gap = face.sign() > 0 ? component(axis, min.x, min.y, min.z) - plane : plane - component(axis, max.x, max.y, max.z);
		return margin - gap;
	}

	/**
	 * Rayon {@code o + t·d} (t ≥ 0) contre le cube fermé : plus petit t du premier contact, en unités de la longueur de
	 * d ; 0 si l'origine est dans le cube ; {@link Double#POSITIVE_INFINITY} s'il le manque (ou si une donnée est NaN).
	 * Méthode des dalles ; une composante nulle de d est traitée à part (rayon parallèle aux faces).
	 */
	public static double rayDistance(EarthLayout layout, double ox, double oy, double oz, double dx, double dy, double dz) {
		double h = layout.halfSize();
		double near = 0.0;
		double far = Double.POSITIVE_INFINITY;
		for (int axis = 0; axis < 3; axis++) {
			double o = component(axis, ox, oy, oz);
			double d = component(axis, dx, dy, dz);
			double low = layout.center(axis) - h;
			double high = layout.center(axis) + h;
			if (Double.isNaN(o) || Double.isNaN(d)) {
				return Double.POSITIVE_INFINITY;
			}
			if (d == 0.0) {
				if (o < low || o > high) {
					return Double.POSITIVE_INFINITY;
				}
				continue;
			}
			double t1 = (low - o) / d;
			double t2 = (high - o) / d;
			near = Math.max(near, Math.min(t1, t2));
			far = Math.min(far, Math.max(t1, t2));
			if (near > far) {
				return Double.POSITIVE_INFINITY;
			}
		}
		return near;
	}

	public static double rayDistance(EarthLayout layout, Vec3 origin, Vec3 direction) {
		return rayDistance(layout, origin.x, origin.y, origin.z, direction.x, direction.y, direction.z);
	}

	/**
	 * Masquage par la Terre (P6C_DESIGN étape 13) : vrai si le segment de la caméra au point {@code (x, y, z)} touche le cube de
	 * la Terre avant d'atteindre le point, la caméra étant hors du cube. Les deux points sont dans le repère local de la tranche
	 * {@code slice} (décalage de tranche appliqué au cube, comme {@link #imposter}). La Terre est dessinée dans la passe du ciel,
	 * sous tout le reste : un objet ainsi masqué ne doit pas être dessiné par-dessus. Faux si la caméra est dans le cube fermé
	 * (aucune face n'est dessinée) ou si le point est la caméra.
	 */
	public static boolean hides(EarthLayout layout, int slice, double camX, double camY, double camZ, double x, double y, double z) {
		double globalCamY = SpaceSlices.toGlobalY(slice, camY);
		if (!(distanceToSurface(layout, camX, globalCamY, camZ) > 0.0)) {
			return false;
		}
		return rayDistance(layout, camX, globalCamY, camZ, x - camX, y - camY, z - camZ) < 1.0;
	}

	/**
	 * La boîte (repère local de la tranche {@code slice}, bornes incluses) est entièrement cachée par la Terre : ses huit coins le
	 * sont ({@link #hides}). Le domaine caché par un cube depuis un point extérieur est convexe (si {@code P + t₁·d₁} et
	 * {@code P + t₂·d₂} sont dans le cube, avec t₁, t₂ ∈ ]0 ; 1], tout point {@code P + λ·d₁ + (1 − λ)·d₂} est caché, au paramètre
	 * {@code t₁·t₂ / ((1 − λ)·t₁ + λ·t₂)} ≤ 1) : la boîte, enveloppe convexe de ses coins, l'est donc tout entière. Faux si la
	 * caméra est dans le cube fermé.
	 */
	public static boolean hidesBox(EarthLayout layout, int slice, double camX, double camY, double camZ, double minX, double minY, double minZ,
		double maxX, double maxY, double maxZ) {
		for (int corner = 0; corner < 8; corner++) {
			double x = (corner & 1) == 0 ? minX : maxX;
			double y = (corner & 2) == 0 ? minY : maxY;
			double z = (corner & 4) == 0 ? minZ : maxZ;
			if (!hides(layout, slice, camX, camY, camZ, x, y, z)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Masque de profondeur de la Terre (client, P6C_DESIGN « Masque de profondeur de la Terre ») : décalage du centre du vrai
	 * cube depuis la caméra, à l'échelle 1, dans le repère local de la tranche {@code slice} (décalage de tranche appliqué, comme
	 * {@link #imposter}) ; null si la caméra est dans le cube fermé (aucune face ne la regarde, rien à masquer), exactement quand
	 * {@link #imposter} l'est. Le vrai cube, dessiné en profondeur seulement avant le terrain, cache au pixel près tout ce qui
	 * est derrière l'imposteur.
	 */
	public static @Nullable Vec3 maskOffset(EarthLayout layout, int slice, double camX, double camY, double camZ) {
		double rx = layout.centerX() - camX;
		double ry = layout.centerY() - SpaceSlices.toGlobalY(slice, camY);
		double rz = layout.centerZ() - camZ;
		double h = layout.halfSize();
		if (!(Math.abs(rx) > h || Math.abs(ry) > h || Math.abs(rz) > h)) {
			return null;
		}
		return new Vec3(rx, ry, rz);
	}

	// --- Imposteur du ciel (§H) -------------------------------------------------------------------------------------

	/** Distance D de l'imposteur : {@code clamp(facteur × depthFar ; minimum ; maximum)} ({@link EarthLayout}). */
	public static double imposterDistance(double depthFar) {
		return Math.clamp(EarthLayout.imposterDepthFactor * depthFar, EarthLayout.imposterMinDistance, EarthLayout.imposterMaxDistance);
	}

	/**
	 * Imposteur de la Terre vue depuis une caméra de la tranche {@code slice}, avec le décalage de tranche :
	 * {@code r = (C − (0, PITCH·n, 0)) − P} en double, {@code s = min(1, D/(|r| + h√3))}. Faces visibles : celles dont la
	 * caméra est du côté extérieur du plan ({@code (P − C)·n > h}), invariant par l'homothétie. Null si la caméra est dans le
	 * cube fermé (aucune face visible) : rien à dessiner.
	 *
	 * @param camX     position de la caméra (repère local de la tranche {@code slice})
	 * @param depthFar distance de vue lointaine de la caméra (blocs)
	 */
	public static @Nullable Imposter imposter(EarthLayout layout, int slice, double camX, double camY, double camZ, double depthFar) {
		double rx = layout.centerX() - camX;
		double ry = layout.centerY() - SpaceSlices.toGlobalY(slice, camY);
		double rz = layout.centerZ() - camZ;
		double h = layout.halfSize();
		int visible = 0;
		visible |= -rx > h ? EarthFace.EAST.bit() : 0;
		visible |= rx > h ? EarthFace.WEST.bit() : 0;
		visible |= -ry > h ? EarthFace.TOP.bit() : 0;
		visible |= ry > h ? EarthFace.BOTTOM.bit() : 0;
		visible |= -rz > h ? EarthFace.SOUTH.bit() : 0;
		visible |= rz > h ? EarthFace.NORTH.bit() : 0;
		if (visible == 0) {
			return null;
		}
		double length = Math.sqrt(rx * rx + ry * ry + rz * rz);
		double s = Math.min(1.0, imposterDistance(depthFar) / (length + h * SQRT_3));
		return new Imposter(s * rx, s * ry, s * rz, s * h, s, visible);
	}

	// --- Outils -------------------------------------------------------------------------------------------------------

	private static double dot(Vec3 axis, double x, double y, double z) {
		return axis.x * x + axis.y * y + axis.z * z;
	}

	private static double component(int axis, double x, double y, double z) {
		return axis == 0 ? x : axis == 1 ? y : z;
	}
}
