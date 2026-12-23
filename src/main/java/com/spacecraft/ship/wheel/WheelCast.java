package com.spacecraft.ship.wheel;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.collision.ShapeSource;
import java.util.Arrays;
import net.minecraft.util.Mth;
import org.joml.Matrix3dc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Profil d'une roue par rayons contre une grille de blocs (WHEELS_DESIGN §1), dans le repère monde.
 *
 * <p>Pour chaque ligne de la bande de roulement (1, 2 ou 3 selon la taille, puis 2 lignes de bord) et chaque position {@code x_k} le long du sens de
 * roulement braqué {@code f} ({@link WheelGeometry#RAY_FRACTIONS}), un rayon part de {@code A + f·x_k} (A : centre de roue en
 * butée haute) le long de la suspension {@code u} sur {@code course + √(r² − x_k²)}. Écart du rayon
 * {@code c_k = t_k − √(r² − x_k²)} : ce que la roue peut encore descendre depuis la butée avant de toucher à cet endroit ;
 * {@code c = min c_k}. La roue touche si {@code c ≤ course} ; {@code c_k < 0} : la jante touche (contact dur). Un rayon qui
 * part dans un bloc vaut {@code t_k = −(distance jusqu'à sa face de sortie le long de −u)} (jusqu'à la face haute de la pile
 * de boîtes traversée).
 *
 * <p><b>Lignes de bord</b> : les lignes réparties laissent un bord de bande sans rayon (0,25 bloc de chaque côté pour la 1×1, qui n'a
 * que sa ligne médiane) ; une roue dont seul ce bord recouvrait un bloc y descendait. Une ligne de bord ne compte que si elle touche
 * nettement ({@link #EDGE_MARGIN}) avant toutes les lignes réparties : sur un sol uniforme en travers, le profil est exactement
 * celui des lignes réparties, sans contact « jante » de plus. Un rayon de bord ne compte que s'il entre par une face d'appui
 * ({@link #edgeSupport}) : parti dans un bloc plus haut que le centre de la roue en butée, ou entré par la face verticale d'un mur
 * (véhicule qui tangue devant un montant de porte), il a trouvé un flanc, qui ne doit pas soulever le véhicule. Un obstacle plus bas
 * que ce centre et mordu par le bord de la bande agit, lui, comme s'il l'était par le milieu : la roue y monte ou y bute.
 *
 * <p><b>Murs</b> ({@link #walls}) : les rayons verticaux ne voient un mur qu'une fois la roue entrée dedans, et le prennent pour un
 * appui (ressort écrasé à fond, véhicule soulevé, jusqu'à se retourner). Des rayons horizontaux, un peu au-dessus du centre de la roue
 * ({@link #WALL_RISE}), cherchent la face du mur des deux côtés, devant et derrière : elle donne un contact dur ({@code WheelSolver}),
 * et les rayons verticaux passés derrière elle ne comptent plus. Un obstacle plus bas reste un appui. Sans bloc à cette hauteur près de
 * la roue, le profil est exactement celui des rayons verticaux.
 *
 * <p>Rayons propres plutôt que {@code ShapeCast#cast} (écart au plan, voir le bilan R0) : le parcours de cases est le même
 * (Amanatides et Woo), mais un rayon veut la distance le long de sa direction et la première boîte entrée, sans les règles de
 * face d'un échantillon de coque (face préférée, peau de contact, sortie la moins profonde) qui fausseraient {@code t_k}.
 *
 * <p>Objet réutilisable (un par {@link WheelSet}), non thread-safe.
 */
public final class WheelCast {
	/** Contact des roues d'un corps avec le monde, à sa pose courante ({@link #contact}). */
	public enum WheelContact {
		/** Au moins une roue touche le sol. */
		TOUCHING,
		/** Aucune roue ne touche, et tous les rayons ont parcouru des chunks disponibles. */
		FREE,
		/** Aucune roue ne touche, mais un rayon a traversé un chunk indisponible : on ne sait pas. */
		UNKNOWN
	}

	/** Bande (blocs) des rayons dont la normale entre dans la normale de support : pas de bascule sur une arête. */
	static final double NORMAL_BAND = 0.02;
	/** Cosinus de l'inclinaison maximale de la normale de support autour de {@code −u} (45°). */
	static final double MAX_TILT_COS = Math.sqrt(0.5);
	/** Marge (blocs) des contacts « jante » spéculatifs, en plus du trajet du sous-pas vers le sol. */
	static final double RIM_MARGIN = 0.02;
	/**
	 * Enfoncement (blocs) au plus d'un contact « jante », sous le seuil de chevauchement des contacts
	 * ({@code ContactSolver.OVERLAP_DEPTH}) : sortie par la correction de position, sans masquer les chocs.
	 */
	static final double RIM_MAX_DEPTH = 0.05;
	/**
	 * Contacts « jante » gardés au plus par ligne de rayons et par sous-pas (les plus enfoncés ; à égalité, dans l'ordre des rayons :
	 * centre, puis ±0,35·r, symétriques) : ils s'ajoutent après le plafond des contacts du corps, 15 × 64 au plus par corps.
	 */
	static final int RIM_CONTACTS_PER_LINE = 3;
	/** Marque des clés de contact « jante » : quantification de y = 16 384 blocs, hors d'atteinte des échantillons et du monde. */
	static final long RIM_KEY_MARKER = 0x100000L;
	/** Avance (blocs) d'une ligne de bord sur les lignes réparties pour qu'elle compte (arrondis ; sur sol plat, roulis de plus d'un degré). */
	static final double EDGE_MARGIN = 0.005;
	/**
	 * Hauteur des rayons de mur au-dessus du centre de la roue, en fraction du rayon : un obstacle qui l'atteint est un mur. Une roue
	 * posée au sol prend pour mur ce qui dépasse 1,25 rayon (0,62 / 1,25 / 1,87 bloc) : entre ce qu'elle franchit (0,5 / 1 / 1,5) et le
	 * demi-bloc suivant (1 / 1,5 / 2).
	 */
	static final double WALL_RISE = 0.25;
	/**
	 * Positions des rayons d'un flanc le long du sens de roulement, en fractions du rayon : un bloc de large n'y échappe à aucune taille.
	 */
	static final double[] FLANK_FRACTIONS = {0.0, 0.5, -0.5, 0.95, -0.95};
	/** Rayons de mur par direction au plus ({@code +axe, −axe}, puis {@code +f, −f} : un par ligne répartie). */
	static final int WALL_RAYS = FLANK_FRACTIONS.length;
	/** Directions des rayons de mur. */
	static final int WALL_SIDES = 4;
	/**
	 * Cosinus minimal entre un rayon de mur et la normale de la face. De face, 45° ; de côté, 70° : le coin d'une roue qui aborde le mur
	 * de biais n'est vu que par les rayons du flanc (ceux de l'avant sont sur les lignes réparties).
	 */
	private static final double FRONT_FACING = 0.7;
	private static final double FLANK_FACING = 0.35;
	/** Bande (blocs) des rayons de mur qui comptent dans le point de contact, au-delà du plus enfoncé. */
	private static final double WALL_BAND = 0.02;
	/** Enfoncement (blocs) au plus d'un contact de mur, sous le seuil de chevauchement des contacts (voir {@link #RIM_MAX_DEPTH}). */
	static final double WALL_MAX_DEPTH = 0.09;
	/** Rayon vertical le plus loin du centre, en fraction du rayon. */
	private static final double MAX_RAY_FRACTION = 0.95;
	/** Rayons d'une ligne (les premiers : 0 et ±0,35·r) dont l'écart donne la hauteur du centre de la roue pour les murs. */
	private static final int CENTER_RAYS = 3;
	/** Position supposée d'une roue pendue au-dessus du vide, en fraction de sa course depuis la butée haute ({@link #ground}). */
	private static final double HANGING_FRACTION = 0.25;
	/** Cosinus minimal (65°) entre {@code u} et la verticale pour que celle-ci soit le « bas » de la recherche des murs. */
	private static final double GROUND_COS = 0.42;
	/** Écart (blocs) sous la butée au-delà duquel une ligne n'est pas portée par le sol, mais entrée dans un obstacle plus haut. */
	private static final double CENTER_MIN_GAP = -0.1;
	/** Cases parcourues au plus par un rayon (le plus long, 3×3 : 2,4 blocs). */
	private static final int MAX_CELLS = 12;
	/** Boîtes empilées traversées au plus pour sortir d'un départ dans un bloc. */
	private static final int MAX_EXITS = 4;
	/** Pas (blocs) au-delà d'une face de sortie pour tester la boîte suivante de la pile. */
	private static final double EXIT_NUDGE = 1.0e-6;

	// --- Repère monde de la roue profilée (frame) ---------------------------------------------------
	double topX, topY, topZ;
	/** Suspension {@code u} (vers le sol), unitaire. */
	double uX, uY, uZ;
	/** Sens de roulement braqué, unitaire. */
	double fX, fY, fZ;
	/** Axe de roue braqué : direction des lignes. */
	double axleX, axleY, axleZ;

	// --- Profil (profile) ---------------------------------------------------------------------------
	/** Écart {@code c_k} de chaque rayon, indice {@code ligne·9 + k} (+∞ : aucun bloc). */
	final double[] gaps = new double[WheelGeometry.MAX_RAYS];
	/** Rayons du dernier profil. */
	int rays;
	/** Plus petit écart et indice du rayon dominant. */
	double gap;
	int dominant;
	/** Case du bloc touché par le rayon dominant (surface). */
	int hitX, hitY, hitZ;
	/** Un rayon du dernier profil a traversé un chunk indisponible. */
	boolean unknown;
	/**
	 * Face d'entrée de chaque rayon : axe (0, 1, 2 ; −1 sans face : aucun bloc, ou départ dans un bloc), sens de sa normale
	 * sortante et coordonnée de son plan (monde).
	 */
	final int[] faceAxes = new int[WheelGeometry.MAX_RAYS];
	/** Rayons retenus pour les contacts « jante » d'une ligne ({@link #RIM_CONTACTS_PER_LINE}), tampon réutilisé. */
	final int[] rimRays = new int[RIM_CONTACTS_PER_LINE];
	final boolean[] facePositive = new boolean[WheelGeometry.MAX_RAYS];
	final double[] facePlanes = new double[WheelGeometry.MAX_RAYS];

	// --- Murs (walls) : indice direction·WALL_RAYS + k ----------------------------------------------------
	/** Distance du centre de la roue à sa position en butée haute, le long de {@code u}. */
	private double depth;
	/** La même, pour la hauteur seulement ({@link #ground}). */
	private double center;
	/** Axe (0, 1, 2) de la grille qui porte la roue : ses faces ne sont pas des murs. */
	private int up;
	/** Dépassement (blocs) sous lequel un mur est vu quelle que soit la portée demandée : seuls ces murs écartent des rayons verticaux. */
	private double wallNear;
	/** « Haut » de la grille dans le plan de la roue, unitaire : la hauteur d'un obstacle ne dépend pas du tangage du véhicule. */
	private double riseX, riseY, riseZ;
	/** Enveloppe des boîtes de collision autour de la roue, à la hauteur des rayons de mur (monde). */
	private double nearX0, nearY0, nearZ0, nearX1, nearY1, nearZ1;
	/** Écart (blocs, le long de la normale de la face) entre la roue et le mur ; +∞ : aucun. */
	final double[] wallGaps = new double[WALL_SIDES * WALL_RAYS];
	/** Face du mur : axe, sens de sa normale sortante, coordonnée de son plan (monde). */
	final int[] wallAxes = new int[WALL_SIDES * WALL_RAYS];
	final boolean[] wallPositive = new boolean[WALL_SIDES * WALL_RAYS];
	final double[] wallPlanes = new double[WALL_SIDES * WALL_RAYS];
	/** Point de la roue au bout du rayon (monde). */
	final double[] wallX = new double[WALL_SIDES * WALL_RAYS];
	final double[] wallY = new double[WALL_SIDES * WALL_RAYS];
	final double[] wallZ = new double[WALL_SIDES * WALL_RAYS];
	/** Point de contact avec le mur ({@link #wallPoint}). */
	double pushX, pushY, pushZ;
	/** Dépassement de chaque rayon au-delà de la roue jusqu'au mur, le long du rayon. */
	private final double[] wallOvershoots = new double[WALL_SIDES * WALL_RAYS];
	/** Rayon le plus enfoncé de chaque direction ; −1 : aucun mur. */
	final int[] wallRays = {-1, -1, -1, -1};
	/** Le même, parmi les murs à moins de {@link #wallNear}. */
	private final int[] nearRays = {-1, -1, -1, -1};

	// --- Rayon courant (ray) --------------------------------------------------------------------------
	private int cellX, cellY, cellZ;
	private boolean rayUnknown;
	private int rayFaceAxis;
	private boolean rayFacePositive;
	private double rayFacePlane;

	/** Repère monde de la roue {@code state} à la pose rafraîchie du corps ({@link CollisionBody#refreshPose}). */
	void frame(CollisionBody body, WheelState state) {
		Matrix3dc r = body.rotation();
		Vector3d x = body.state().position;
		Vector3dc c = body.centerOfMass();
		double lx = state.topX - c.x();
		double ly = state.topY - c.y();
		double lz = state.topZ - c.z();
		topX = x.x + r.m00() * lx + r.m10() * ly + r.m20() * lz;
		topY = x.y + r.m01() * lx + r.m11() * ly + r.m21() * lz;
		topZ = x.z + r.m02() * lx + r.m12() * ly + r.m22() * lz;
		uX = -(r.m00() * state.upX + r.m10() * state.upY + r.m20() * state.upZ);
		uY = -(r.m01() * state.upX + r.m11() * state.upY + r.m21() * state.upZ);
		uZ = -(r.m02() * state.upX + r.m12() * state.upY + r.m22() * state.upZ);
		fX = r.m00() * state.fX + r.m10() * state.fY + r.m20() * state.fZ;
		fY = r.m01() * state.fX + r.m11() * state.fY + r.m21() * state.fZ;
		fZ = r.m02() * state.fX + r.m12() * state.fY + r.m22() * state.fZ;
		axleX = r.m00() * state.axleX + r.m10() * state.axleY + r.m20() * state.axleZ;
		axleY = r.m01() * state.axleX + r.m11() * state.axleY + r.m21() * state.axleZ;
		axleZ = r.m02() * state.axleX + r.m12() * state.axleY + r.m22() * state.axleZ;
	}

	/**
	 * Profil de la roue {@code spec} dans le repère posé par {@link #frame} : écarts de tous les rayons ({@link #gaps}), plus petit
	 * écart ({@link #gap}), rayon dominant et son bloc. Vrai si la roue touche ({@code c ≤ course}).
	 */
	boolean profile(ShapeSource source, WheelSet.Spec spec) {
		return profile(source, spec, RIM_MARGIN);
	}

	/**
	 * Profil dont les rayons de mur dépassent la roue de {@code reach} (au moins {@link #RIM_MARGIN}) : contacts spéculatifs du solveur.
	 * Les écarts des rayons verticaux n'en dépendent pas ({@link #wallNear}) : le rendu voit la roue où la physique la met.
	 */
	boolean profile(ShapeSource source, WheelSet.Spec spec, double reach) {
		WheelSize size = spec.size();
		double r = size.definition().radius();
		double travel = spec.travel();
		int spread = size.rayLines();
		int lines = spread + WheelGeometry.EDGE_LINES;
		rays = lines * WheelGeometry.RAYS_PER_LINE;
		gap = Double.POSITIVE_INFINITY;
		dominant = -1;
		unknown = false;
		// Écart sous lequel une ligne de bord compte : fixé une fois les lignes réparties profilées.
		double edgeGap = Double.POSITIVE_INFINITY;
		for (int line = 0; line < lines; line++) {
			boolean edge = line >= spread;
			if (line == spread) {
				if (walls(source, size, travel, reach)) {
					dropRaysInWalls(source, size);
				}
				edgeGap = gap - EDGE_MARGIN;
			}
			if (edge && edgeGap < Double.POSITIVE_INFINITY && !edgeLeads(source, size, line, edgeGap)) {
				// Le bord ne touche pas avant le reste de la bande : la ligne ne compte ni pour la normale ni pour la jante.
				int start = line * WheelGeometry.RAYS_PER_LINE;
				Arrays.fill(gaps, start, start + WheelGeometry.RAYS_PER_LINE, Double.POSITIVE_INFINITY);
				continue;
			}
			double lateral = WheelGeometry.lineOffset(size, line);
			double ox = topX + axleX * lateral;
			double oy = topY + axleY * lateral;
			double oz = topZ + axleZ * lateral;
			for (int k = 0; k < WheelGeometry.RAYS_PER_LINE; k++) {
				double along = WheelGeometry.RAY_FRACTIONS[k] * r;
				double half = WheelGeometry.halfChord(size, k);
				double t = ray(source, ox + fX * along, oy + fY * along, oz + fZ * along, uX, uY, uZ, travel + half);
				double c = edge && (!edgeSupport() || inWall(-1, t, lateral, along, r)) ? Double.POSITIVE_INFINITY : t - half;
				int index = line * WheelGeometry.RAYS_PER_LINE + k;
				gaps[index] = c;
				faceAxes[index] = rayFaceAxis;
				facePositive[index] = rayFacePositive;
				facePlanes[index] = rayFacePlane;
				unknown |= rayUnknown;
				if (c < gap && (!edge || c < edgeGap)) {
					gap = c;
					dominant = index;
					hitX = cellX;
					hitY = cellY;
					hitZ = cellZ;
				}
			}
		}
		return gap <= travel;
	}

	/**
	 * Un rayon de la ligne de bord {@code line} touche avant l'écart {@code edgeGap}. Rayons arrêtés à cet écart : sur sol plat (cas
	 * courant), rien ne dépasse du sol que le reste de la bande touche déjà, et quelques cases lues suffisent à le dire ; la ligne n'est
	 * lancée en entier que si elle compte.
	 */
	private boolean edgeLeads(ShapeSource source, WheelSize size, int line, double edgeGap) {
		double r = size.definition().radius();
		double lateral = WheelGeometry.lineOffset(size, line);
		double deepest = edgeGap + r;
		if (deepest <= 0.0) {
			return false;
		}
		double ox = topX + axleX * lateral;
		double oy = topY + axleY * lateral;
		double oz = topZ + axleZ * lateral;
		double span = MAX_RAY_FRACTION * r;
		if (!anyBlocks(source, ox + Math.min(0.0, uX * deepest) - Math.abs(fX) * span, oy + Math.min(0.0, uY * deepest) - Math.abs(fY) * span,
			oz + Math.min(0.0, uZ * deepest) - Math.abs(fZ) * span, ox + Math.max(0.0, uX * deepest) + Math.abs(fX) * span,
			oy + Math.max(0.0, uY * deepest) + Math.abs(fY) * span, oz + Math.max(0.0, uZ * deepest) + Math.abs(fZ) * span)) {
			return false;
		}
		for (int k = 0; k < WheelGeometry.RAYS_PER_LINE; k++) {
			double along = WheelGeometry.RAY_FRACTIONS[k] * r;
			double length = edgeGap + WheelGeometry.halfChord(size, k);
			if (length <= 0.0) {
				continue;
			}
			double t = ray(source, ox + fX * along, oy + fY * along, oz + fZ * along, uX, uY, uZ, length);
			if (t < length && edgeSupport() && !inWall(-1, t, lateral, along, r)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Murs autour de la roue, {@link #WALL_RISE} au-dessus de son centre : rayons partant de son plan médian vers chaque flanc, et de sous
	 * son axe vers l'avant et l'arrière. Une roue est un disque : ses rayons suivent la grille, pas le tangage du véhicule, sans quoi une
	 * marche prise nez vers le bas passerait pour un mur. Vrai s'il y a un mur assez près pour écarter des rayons ({@link #nearRays}).
	 */
	private boolean walls(ShapeSource source, WheelSize size, double travel, double reach) {
		Arrays.fill(wallRays, -1);
		double r = size.definition().radius();
		double half = size.definition().width() * 0.5;
		ground(size, travel);
		// Axe de la grille qui porte la roue, ramené dans son plan ; puis l'avant, à angle droit.
		double sense = along(up) > 0.0 ? -1.0 : 1.0;
		double lean = sense * (up == 0 ? axleX : up == 1 ? axleY : axleZ);
		double scale = 1.0 / Math.sqrt(1.0 - lean * lean);
		riseX = ((up == 0 ? sense : 0.0) - lean * axleX) * scale;
		riseY = ((up == 1 ? sense : 0.0) - lean * axleY) * scale;
		riseZ = ((up == 2 ? sense : 0.0) - lean * axleZ) * scale;
		double pitch = fX * riseX + fY * riseY + fZ * riseZ;
		scale = 1.0 / Math.sqrt(1.0 - pitch * pitch);
		double aheadX = (fX - pitch * riseX) * scale;
		double aheadY = (fY - pitch * riseY) * scale;
		double aheadZ = (fZ - pitch * riseZ) * scale;
		// Centre de la roue, à la hauteur voulue mais là où sa détente l'avance vraiment.
		double sunk = uX * aheadX + uY * aheadY + uZ * aheadZ;
		double advance = sunk * (depth - center);
		double ox = topX + uX * center + aheadX * advance + riseX * WALL_RISE * r;
		double oy = topY + uY * center + aheadY * advance + riseY * WALL_RISE * r;
		double oz = topZ + uZ * center + aheadZ * advance + riseZ * WALL_RISE * r;
		// Murs qui peuvent écarter un rayon vertical : à moins de RIM_MARGIN, même vus par le rayon le plus oblique, ou devant lesquels un
		// rayon vertical est déjà passé, parti de la butée haute que l'inclinaison du véhicule avance vers eux.
		wallNear = Math.max(RIM_MARGIN / FLANK_FACING, Math.max(center * Math.abs(lean) / Math.sqrt(1.0 - lean * lean),
			depth * Math.abs(sunk) - r + MAX_RAY_FRACTION * r * Math.sqrt(1.0 - pitch * pitch)));
		reach = Math.max(reach, wallNear);
		// Aucun bloc à cette hauteur autour de la roue (cas courant) : quelques cases lues, aucun rayon.
		double along = r + reach;
		double across = half + reach;
		double ex = Math.abs(aheadX) * along + Math.abs(axleX) * across;
		double ey = Math.abs(aheadY) * along + Math.abs(axleY) * across;
		double ez = Math.abs(aheadZ) * along + Math.abs(axleZ) * across;
		Arrays.fill(nearRays, -1);
		if (!nearBlocks(source, ox - ex, oy - ey, oz - ez, ox + ex, oy + ey, oz + ez)) {
			return false;
		}
		for (int side = 0; side < WALL_SIDES; side++) {
			boolean flank = side < 2;
			double sign = side % 2 == 0 ? 1.0 : -1.0;
			double dx = sign * (flank ? axleX : aheadX);
			double dy = sign * (flank ? axleY : aheadY);
			double dz = sign * (flank ? axleZ : aheadZ);
			double extent = flank ? half : r;
			Arrays.fill(wallGaps, side * WALL_RAYS, (side + 1) * WALL_RAYS, Double.POSITIVE_INFINITY);
			// Même question pour cette direction seule, sans relire les cases : d'un mur le long d'un flanc, elle seule lance des rayons.
			double reached = extent + reach;
			double spreadX = flank ? Math.abs(aheadX) * r : Math.abs(axleX) * half;
			double spreadY = flank ? Math.abs(aheadY) * r : Math.abs(axleY) * half;
			double spreadZ = flank ? Math.abs(aheadZ) * r : Math.abs(axleZ) * half;
			if (ox + Math.min(0.0, dx * reached) - spreadX > nearX1 || ox + Math.max(0.0, dx * reached) + spreadX < nearX0
				|| oy + Math.min(0.0, dy * reached) - spreadY > nearY1 || oy + Math.max(0.0, dy * reached) + spreadY < nearY0
				|| oz + Math.min(0.0, dz * reached) - spreadZ > nearZ1 || oz + Math.max(0.0, dz * reached) + spreadZ < nearZ0) {
				continue;
			}
			int count = flank ? WALL_RAYS : size.rayLines();
			for (int k = 0; k < count; k++) {
				int index = side * WALL_RAYS + k;
				double offset = flank ? FLANK_FRACTIONS[k] * r : WheelGeometry.lineOffset(size, k);
				double px = ox + offset * (flank ? aheadX : axleX);
				double py = oy + offset * (flank ? aheadY : axleY);
				double pz = oz + offset * (flank ? aheadZ : axleZ);
				double t = ray(source, px, py, pz, dx, dy, dz, reached);
				if (t < 0.0 && flank) {
					// Le mur a passé le milieu de la roue (véhicule assemblé dedans) : sa face est cherchée depuis l'autre flanc.
					t = ray(source, px - dx * half, py - dy * half, pz - dz * half, dx, dy, dz, half) - half;
				}
				if (rayFaceAxis < 0) {
					continue;
				}
				double facing = Math.abs(rayFaceAxis == 0 ? dx : rayFaceAxis == 1 ? dy : dz);
				if (facing < (flank ? FLANK_FACING : FRONT_FACING) || rayFaceAxis == up) {
					continue;
				}
				wallGaps[index] = (t - extent) * facing;
				wallOvershoots[index] = t - extent;
				wallAxes[index] = rayFaceAxis;
				wallPositive[index] = rayFacePositive;
				wallPlanes[index] = rayFacePlane;
				wallX[index] = px + dx * extent;
				wallY[index] = py + dy * extent;
				wallZ[index] = pz + dz * extent;
			}
			wallRays[side] = deepest(side, Double.POSITIVE_INFINITY);
		}
		for (int side = 0; side < 2; side++) {
			keepNearestFace(side, 2);
			keepNearestFace(side, 3);
		}
		boolean near = false;
		for (int side = 0; side < WALL_SIDES; side++) {
			nearRays[side] = deepest(side, wallNear);
			near |= nearRays[side] >= 0;
		}
		return near;
	}

	/**
	 * Ce qui porte la roue, d'après les rayons du milieu des lignes réparties (une marche devant la roue ne la soulève pas encore) :
	 * <ul>
	 * <li>{@link #depth} : écart de la première ligne qui porte. Une ligne très au-dessus de la butée est entrée dans un obstacle, elle ne
	 * porte pas ; si toutes le sont, la roue est en butée.</li>
	 * <li>{@link #center} : le même, sauf pour une roue pendue au-dessus du vide, dont la hauteur est comptée près de sa butée, là où la
	 * rive d'en face la remontera ; à pleine détente, une rive franchissable passerait pour un mur.</li>
	 * <li>{@link #up} : la verticale tant que {@code u} en est à 65° au plus, sinon l'axe de la grille le plus proche de {@code u} (véhicule
	 * sur le flanc). Un mur vu nez levé et un sol vu nez vers le bas ont la même géométrie : seule la pesanteur les distingue.</li>
	 * </ul>
	 */
	private void ground(WheelSize size, double travel) {
		up = Math.abs(uY) >= GROUND_COS ? 1 : Math.abs(uX) >= Math.abs(uZ) ? 0 : 2;
		boolean clear = false;
		double nearest = Double.POSITIVE_INFINITY;
		for (int line = 0; line < size.rayLines(); line++) {
			int start = line * WheelGeometry.RAYS_PER_LINE;
			double lineGap = Double.POSITIVE_INFINITY;
			for (int index = start; index < start + CENTER_RAYS; index++) {
				lineGap = Math.min(lineGap, gaps[index]);
			}
			if (lineGap >= CENTER_MIN_GAP) {
				clear = true;
				nearest = Math.min(nearest, lineGap);
			}
		}
		depth = !clear ? 0.0 : Math.min(Math.max(nearest, 0.0), travel);
		center = nearest > travel && clear ? travel * HANGING_FRACTION : depth;
	}

	/** Composante de {@code u} sur l'axe {@code axis} de la grille. */
	private double along(int axis) {
		return axis == 0 ? uX : axis == 1 ? uY : uZ;
	}

	/** Rayon de mur le plus enfoncé de la direction {@code side}, parmi ceux qui dépassent la roue de {@code limit} au plus ; −1 : aucun. */
	private int deepest(int side, double limit) {
		int best = -1;
		for (int index = side * WALL_RAYS; index < (side + 1) * WALL_RAYS; index++) {
			if (wallGaps[index] < (best < 0 ? Double.POSITIVE_INFINITY : wallGaps[best]) && wallOvershoots[index] <= limit) {
				best = index;
			}
		}
		return best;
	}

	/**
	 * Coin de mur entré dans la roue par son bout {@code front} et son côté {@code flank} : deux faces du même bloc, chacune derrière le
	 * plan de l'autre, dont une seule repousse la roue, celle dont elle est la moins loin. Les rayons de l'autre qui ont trouvé ce bloc
	 * ne comptent plus ; ceux qui ont trouvé un autre mur (ressaut le long d'un mur de face, coin rentrant) restent.
	 */
	private void keepNearestFace(int flank, int front) {
		int a = wallRays[flank];
		int b = wallRays[front];
		if (a < 0 || b < 0 || wallGaps[a] >= RIM_MARGIN || wallGaps[b] >= RIM_MARGIN || !behind(a, b) || !behind(b, a)) {
			return;
		}
		int kept = wallGaps[a] > wallGaps[b] ? a : b;
		int dropped = kept == a ? front : flank;
		for (int index = dropped * WALL_RAYS; index < (dropped + 1) * WALL_RAYS; index++) {
			if (wallGaps[index] < Double.POSITIVE_INFINITY && behind(index, kept)) {
				wallGaps[index] = Double.POSITIVE_INFINITY;
			}
		}
		wallRays[dropped] = deepest(dropped, Double.POSITIVE_INFINITY);
	}

	/** Vrai si le point de la roue au bout du rayon de mur {@code ray} est derrière la face trouvée par le rayon {@code face}. */
	private boolean behind(int ray, int face) {
		return behind(face, wallX[ray], wallY[ray], wallZ[ray]);
	}

	private boolean behind(int face, double x, double y, double z) {
		double p = wallAxes[face] == 0 ? x : wallAxes[face] == 1 ? y : z;
		return wallPositive[face] ? p < wallPlanes[face] : p > wallPlanes[face];
	}

	/**
	 * Point de contact ({@link #pushX}…) de la roue avec le mur de la direction {@code side} ({@link #wallRays}) : centre de ce qui appuie
	 * sur la face, rayons pondérés selon leur avance. Au milieu de la roue quand elle est à plat contre le mur, au bout quand elle le prend
	 * de biais, sans saut de l'un à l'autre.
	 */
	void wallPoint(int side) {
		int first = wallRays[side];
		double total = 0.0;
		pushX = 0.0;
		pushY = 0.0;
		pushZ = 0.0;
		for (int index = side * WALL_RAYS; index < (side + 1) * WALL_RAYS; index++) {
			double weight = 1.0 - (wallGaps[index] - wallGaps[first]) / WALL_BAND;
			if (weight > 0.0 && wallAxes[index] == wallAxes[first] && wallPositive[index] == wallPositive[first]) {
				total += weight;
				pushX += weight * wallX[index];
				pushY += weight * wallY[index];
				pushZ += weight * wallZ[index];
			}
		}
		pushX /= total;
		pushY /= total;
		pushZ /= total;
	}

	/** Boîtes de collision qui recoupent la boîte donnée, bords compris : leur enveloppe va dans {@code near*} ; faux s'il n'y en a pas. */
	private boolean nearBlocks(ShapeSource source, double x0, double y0, double z0, double x1, double y1, double z1) {
		nearX0 = nearY0 = nearZ0 = Double.POSITIVE_INFINITY;
		nearX1 = nearY1 = nearZ1 = Double.NEGATIVE_INFINITY;
		int maxX = Mth.floor(x1);
		int maxY = Mth.floor(y1);
		int maxZ = Mth.floor(z1);
		for (int x = Mth.floor(x0); x <= maxX; x++) {
			for (int y = Mth.floor(y0); y <= maxY; y++) {
				for (int z = Mth.floor(z0); z <= maxZ; z++) {
					BlockBoxes boxes = source.boxesAt(x, y, z);
					for (int box = 0; box < boxes.count(); box++) {
						double bx0 = x + boxes.get(box, 0);
						double by0 = y + boxes.get(box, 1);
						double bz0 = z + boxes.get(box, 2);
						double bx1 = x + boxes.get(box, 3);
						double by1 = y + boxes.get(box, 4);
						double bz1 = z + boxes.get(box, 5);
						if (bx0 <= x1 && bx1 >= x0 && by0 <= y1 && by1 >= y0 && bz0 <= z1 && bz1 >= z0) {
							nearX0 = Math.min(nearX0, bx0);
							nearY0 = Math.min(nearY0, by0);
							nearZ0 = Math.min(nearZ0, bz0);
							nearX1 = Math.max(nearX1, bx1);
							nearY1 = Math.max(nearY1, by1);
							nearZ1 = Math.max(nearZ1, bz1);
						}
					}
				}
			}
		}
		return nearX0 < Double.POSITIVE_INFINITY;
	}

	/** Vrai si une boîte de collision recoupe la boîte donnée, bords compris (coordonnées monde) : aucun rayon qu'elle contient ne la manque. */
	private static boolean anyBlocks(ShapeSource source, double x0, double y0, double z0, double x1, double y1, double z1) {
		int maxX = Mth.floor(x1);
		int maxY = Mth.floor(y1);
		int maxZ = Mth.floor(z1);
		for (int x = Mth.floor(x0); x <= maxX; x++) {
			for (int y = Mth.floor(y0); y <= maxY; y++) {
				for (int z = Mth.floor(z0); z <= maxZ; z++) {
					BlockBoxes boxes = source.boxesAt(x, y, z);
					for (int box = 0; box < boxes.count(); box++) {
						if (x + boxes.get(box, 0) <= x1 && x + boxes.get(box, 3) >= x0 && y + boxes.get(box, 1) <= y1
							&& y + boxes.get(box, 4) >= y0 && z + boxes.get(box, 2) <= z1 && z + boxes.get(box, 5) >= z0) {
							return true;
						}
					}
				}
			}
		}
		return false;
	}

	/** Retire du profil les rayons des lignes réparties passés derrière un mur ({@link #inWall}), et refait le plus petit écart. */
	private void dropRaysInWalls(ShapeSource source, WheelSize size) {
		double r = size.definition().radius();
		int count = size.rayLines() * WheelGeometry.RAYS_PER_LINE;
		boolean dropped = false;
		for (int index = 0; index < count; index++) {
			double along = WheelGeometry.RAY_FRACTIONS[index % WheelGeometry.RAYS_PER_LINE] * r;
			double half = WheelGeometry.halfChord(size, index % WheelGeometry.RAYS_PER_LINE);
			if (inWall(index, gaps[index] + half, WheelGeometry.lineOffset(size, index / WheelGeometry.RAYS_PER_LINE), along, r)) {
				gaps[index] = Double.POSITIVE_INFINITY;
				dropped = true;
			}
		}
		if (!dropped) {
			return;
		}
		gap = Double.POSITIVE_INFINITY;
		dominant = -1;
		for (int index = 0; index < count; index++) {
			if (gaps[index] < gap) {
				gap = gaps[index];
				dominant = index;
			}
		}
		if (dominant >= 0) {
			// Case du nouveau rayon dominant : il est relancé.
			double lateral = WheelGeometry.lineOffset(size, dominant / WheelGeometry.RAYS_PER_LINE);
			double along = WheelGeometry.RAY_FRACTIONS[dominant % WheelGeometry.RAYS_PER_LINE] * r;
			ray(source, topX + axleX * lateral + fX * along, topY + axleY * lateral + fY * along, topZ + axleZ * lateral + fZ * along, uX, uY, uZ,
				Math.max(0.0, gap) + 2.0 * r);
			hitX = cellX;
			hitY = cellY;
			hitZ = cellZ;
		}
	}

	/**
	 * Le rayon vertical {@code index} (−1 : ligne de bord), parti de {@code (lateral, along)} et qui touche à la distance {@code t}, a
	 * trouvé un mur, pas un appui : il est parti derrière sa face et le bloc touché monte au moins à la hauteur des rayons de mur, ou il
	 * y est entré par cette face (véhicule en dévers le long du mur).
	 */
	private boolean inWall(int index, double t, double lateral, double along, double r) {
		for (int wall : nearRays) {
			if (wall < 0) {
				continue;
			}
			if (index >= 0 && wallGaps[wall] < RIM_MARGIN && faceAxes[index] == wallAxes[wall] && facePositive[index] == wallPositive[wall]
				&& Math.abs(facePlanes[index] - wallPlanes[wall]) < 1.0e-6) {
				return true;
			}
			// Hauteur du point touché au-dessus du centre de la roue.
			double height = along * (fX * riseX + fY * riseY + fZ * riseZ) + (t - center) * (uX * riseX + uY * riseY + uZ * riseZ);
			if (height >= WALL_RISE * r && behind(wall, topX + axleX * lateral + fX * along, topY + axleY * lateral + fY * along,
				topZ + axleZ * lateral + fZ * along)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Le rayon courant est entré dans un bloc par une face qui peut porter la roue : normale à 45° au plus de {@code −u}
	 * ({@link #MAX_TILT_COS}). Faux sans bloc, pour un départ dans un bloc et pour une face de mur.
	 */
	private boolean edgeSupport() {
		if (rayFaceAxis < 0) {
			return false;
		}
		double along = rayFaceAxis == 0 ? uX : rayFaceAxis == 1 ? uY : uZ;
		return (rayFacePositive ? -along : along) >= MAX_TILT_COS;
	}

	/**
	 * Rayon dominant si la roue repose sur la face qu'il touche (contact sur un plan), sinon −1 (contact sur une arête : normale
	 * du cercle). La roue repose sur un plan quand le rayon le plus proche de son point de tangence avec ce plan
	 * ({@code x_t = −r·(F·f)} le long du sens de roulement, F normale de la face) touche le même plan : sol plat sous un véhicule
	 * qui tangue, par exemple. Sur un nez de marche, le rayon sous le centre touche plus bas : arête.
	 */
	int planeSupport(double radius) {
		int ray = dominant;
		if (ray < 0 || faceAxes[ray] < 0) {
			return -1;
		}
		double sign = facePositive[ray] ? 1.0 : -1.0;
		int axis = faceAxes[ray];
		double along = axis == 0 ? fX : axis == 1 ? fY : fZ;
		double tangent = -radius * sign * along;
		int lineStart = ray - ray % WheelGeometry.RAYS_PER_LINE;
		int nearest = lineStart;
		double best = Double.POSITIVE_INFINITY;
		for (int k = 0; k < WheelGeometry.RAYS_PER_LINE; k++) {
			double distance = Math.abs(WheelGeometry.RAY_FRACTIONS[k] * radius - tangent);
			if (distance < best) {
				best = distance;
				nearest = lineStart + k;
			}
		}
		return samePlane(nearest, ray) ? ray : -1;
	}

	/** Vrai si deux rayons du profil sont entrés par le même plan (même axe, même sens, même coordonnée). */
	boolean samePlane(int a, int b) {
		return faceAxes[a] >= 0 && faceAxes[a] == faceAxes[b] && facePositive[a] == facePositive[b]
			&& Math.abs(facePlanes[a] - facePlanes[b]) < 1.0e-6;
	}

	/**
	 * Distance le long de la direction unitaire {@code u} de {@code p} à la première boîte de collision rencontrée, au plus
	 * {@code length} ; +∞ si aucune. Départ à l'intérieur d'une boîte : {@code −(distance jusqu'à la sortie le long de −u)}, à
	 * travers les boîtes empilées. Note la case touchée et le passage par un chunk indisponible (compté comme vide).
	 */
	double ray(ShapeSource source, double px, double py, double pz, double ux, double uy, double uz, double length) {
		rayUnknown = false;
		rayFaceAxis = -1;
		int x = Mth.floor(px);
		int y = Mth.floor(py);
		int z = Mth.floor(pz);
		BlockBoxes boxes = lookup(source, x, y, z);
		if (!boxes.isEmpty()) {
			int box = boxes.boxContaining(px - x, py - y, pz - z);
			if (box >= 0) {
				cellX = x;
				cellY = y;
				cellZ = z;
				return -exitDistance(source, boxes, box, x, y, z, px, py, pz, ux, uy, uz);
			}
		}
		int stepX = ux > 0.0 ? 1 : ux < 0.0 ? -1 : 0;
		int stepY = uy > 0.0 ? 1 : uy < 0.0 ? -1 : 0;
		int stepZ = uz > 0.0 ? 1 : uz < 0.0 ? -1 : 0;
		double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(ux);
		double deltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(uy);
		double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(uz);
		double nextX = stepX > 0 ? (x + 1 - px) / ux : stepX < 0 ? (x - px) / ux : Double.POSITIVE_INFINITY;
		double nextY = stepY > 0 ? (y + 1 - py) / uy : stepY < 0 ? (y - py) / uy : Double.POSITIVE_INFINITY;
		double nextZ = stepZ > 0 ? (z + 1 - pz) / uz : stepZ < 0 ? (z - pz) / uz : Double.POSITIVE_INFINITY;
		for (int visited = 0; visited < MAX_CELLS; visited++) {
			if (!boxes.isEmpty()) {
				double t = entry(boxes, x, y, z, px, py, pz, ux, uy, uz, length);
				if (t < Double.POSITIVE_INFINITY) {
					cellX = x;
					cellY = y;
					cellZ = z;
					return t;
				}
			}
			if (nextX <= nextY && nextX <= nextZ) {
				if (nextX > length) {
					return Double.POSITIVE_INFINITY;
				}
				x += stepX;
				nextX += deltaX;
			} else if (nextY <= nextZ) {
				if (nextY > length) {
					return Double.POSITIVE_INFINITY;
				}
				y += stepY;
				nextY += deltaY;
			} else {
				if (nextZ > length) {
					return Double.POSITIVE_INFINITY;
				}
				z += stepZ;
				nextZ += deltaZ;
			}
			boxes = lookup(source, x, y, z);
		}
		return Double.POSITIVE_INFINITY;
	}

	private BlockBoxes lookup(ShapeSource source, int x, int y, int z) {
		BlockBoxes boxes = source.boxesAt(x, y, z);
		if (boxes == BlockBoxes.UNKNOWN) {
			rayUnknown = true;
		}
		return boxes;
	}

	/**
	 * Plus petite entrée {@code t ∈ [0, length]} du rayon dans une boîte de la case (méthode des dalles), +∞ sinon ; note la face
	 * d'entrée (axe, sens, plan).
	 */
	private double entry(BlockBoxes boxes, int cx, int cy, int cz, double px, double py, double pz, double ux, double uy, double uz,
			double length) {
		double best = Double.POSITIVE_INFINITY;
		for (int box = 0; box < boxes.count(); box++) {
			double near = Double.NEGATIVE_INFINITY;
			double far = length;
			int nearAxis = -1;
			double nearPlane = 0.0;
			boolean nearPositive = false;
			boolean miss = false;
			for (int axis = 0; axis < 3 && !miss; axis++) {
				double p = axis == 0 ? px : axis == 1 ? py : pz;
				double d = axis == 0 ? ux : axis == 1 ? uy : uz;
				int c = axis == 0 ? cx : axis == 1 ? cy : cz;
				double lo = c + boxes.get(box, axis);
				double hi = c + boxes.get(box, axis + 3);
				if (Math.abs(d) < 1.0e-12) {
					miss = p <= lo || p >= hi;
					continue;
				}
				double t1 = (lo - p) / d;
				double t2 = (hi - p) / d;
				if (t1 > t2) {
					double swap = t1;
					t1 = t2;
					t2 = swap;
				}
				if (t1 > near) {
					near = t1;
					nearAxis = axis;
					// Face d'entrée : celle que le rayon aborde, normale sortante opposée à sa direction.
					nearPositive = d < 0.0;
					nearPlane = d < 0.0 ? hi : lo;
				}
				far = Math.min(far, t2);
				miss = Math.max(near, 0.0) > far;
			}
			if (!miss && nearAxis >= 0 && Math.max(near, 0.0) < best) {
				best = Math.max(near, 0.0);
				rayFaceAxis = nearAxis;
				rayFacePositive = nearPositive;
				rayFacePlane = nearPlane;
			}
		}
		return best;
	}

	/** Distance de sortie le long de {@code −u} d'un point intérieur à une boîte, à travers les boîtes empilées au-delà. */
	private double exitDistance(ShapeSource source, BlockBoxes boxes, int box, int cx, int cy, int cz, double px, double py, double pz,
			double ux, double uy, double uz) {
		double total = 0.0;
		for (int exits = 0; exits < MAX_EXITS; exits++) {
			double t = Double.POSITIVE_INFINITY;
			for (int axis = 0; axis < 3; axis++) {
				double p = axis == 0 ? px : axis == 1 ? py : pz;
				double d = axis == 0 ? -ux : axis == 1 ? -uy : -uz;
				int c = axis == 0 ? cx : axis == 1 ? cy : cz;
				if (d > 1.0e-12) {
					t = Math.min(t, (c + boxes.get(box, axis + 3) - p) / d);
				} else if (d < -1.0e-12) {
					t = Math.min(t, (c + boxes.get(box, axis) - p) / d);
				}
			}
			if (!Double.isFinite(t)) {
				return total;
			}
			total += t;
			px -= ux * (t + EXIT_NUDGE);
			py -= uy * (t + EXIT_NUDGE);
			pz -= uz * (t + EXIT_NUDGE);
			cx = Mth.floor(px);
			cy = Mth.floor(py);
			cz = Mth.floor(pz);
			boxes = lookup(source, cx, cy, cz);
			box = boxes.isEmpty() ? -1 : boxes.boxContaining(px - cx, py - cy, pz - cz);
			if (box < 0) {
				return total;
			}
			total += EXIT_NUDGE;
		}
		return total;
	}

	/**
	 * Clé du contact « jante » du rayon {@code ray} de la roue {@code wheel} : quantification du point de coque de y = 16 384
	 * blocs (marque {@link #RIM_KEY_MARKER}), qu'aucun échantillon de la partie 0 (vaisseau de moins de 16 384 blocs) ni point du
	 * monde (hauteur bornée) n'atteint ; la roue en x, le rayon en z. Les clés des autres parties sont mélangées
	 * ({@code CollisionBody#partKey}) : recouvrement de l'ordre de 1e-13 par sous-pas, comme entre parties.
	 */
	static long rimKey(int wheel, int ray) {
		return ((long) wheel & 0x1FFFFFL) << 42 | RIM_KEY_MARKER << 21 | ((long) ray & 0x1FFFFFL);
	}

	/** Clé du contact avec le mur de la direction {@code side} : à la suite des rayons du profil de la roue ({@link #rimKey}). */
	static long wallKey(int wheel, int side) {
		return rimKey(wheel, WheelGeometry.MAX_RAYS + side);
	}

	/**
	 * Contact des roues du corps avec {@code world} à sa pose courante (état et centre de masse posés), braquage courant : une
	 * roue au sol ({@code c ≤ course}) suffit. Distingue « libre » d'« inconnu » : un véhicule garé au-dessus d'un chunk pas
	 * encore chargé ne doit pas être libéré (vérification au chargement, comme {@code LandingGears#contact}).
	 */
	public static WheelContact contact(CollisionBody body, ShapeSource world) {
		WheelSet wheels = body.wheels();
		if (wheels == null || wheels.size() == 0) {
			return WheelContact.FREE;
		}
		body.refreshPose();
		WheelCast cast = wheels.cast;
		boolean unknown = false;
		for (int i = 0; i < wheels.size(); i++) {
			cast.frame(body, wheels.states[i]);
			if (cast.profile(world, wheels.spec(i))) {
				return WheelContact.TOUCHING;
			}
			unknown |= cast.unknown;
		}
		return unknown ? WheelContact.UNKNOWN : WheelContact.FREE;
	}

	/**
	 * Compression de chaque roue du corps contre {@code world} à sa pose courante (état et centre de masse posés) et à son braquage
	 * courant (lot R3 : rendu des roues d'un vaisseau qui n'est pas prédit) : {@code clamp(course − c, 0, course)} si la roue touche,
	 * 0 sinon ; {@code touching[i]} vrai si elle touche. Lecture seule : ni contrainte, ni démarrage à chaud touchés.
	 */
	public static void compressions(CollisionBody body, ShapeSource world, double[] compression, boolean[] touching) {
		WheelSet wheels = body.wheels();
		if (wheels == null) {
			return;
		}
		body.refreshPose();
		WheelCast cast = wheels.cast;
		for (int i = 0; i < wheels.size() && i < compression.length && i < touching.length; i++) {
			WheelSet.Spec spec = wheels.spec(i);
			cast.frame(body, wheels.states[i]);
			boolean hit = cast.profile(world, spec);
			touching[i] = hit;
			compression[i] = hit ? Math.clamp(spec.travel() - cast.gap, 0.0, spec.travel()) : 0.0;
		}
	}

	/**
	 * Compression d'une roue posée dans le monde (grille statique, lot R3) : spécification {@code spec} en coordonnées du monde,
	 * roue droite, profil lancé depuis sa butée haute le long de {@code −up}. Rien ne charge la suspension d'un bloc du monde : la
	 * roue pend à pleine détente et ne remonte que si le terrain la touche.
	 */
	public static double compression(ShapeSource world, WheelSet.Spec spec) {
		WheelCast cast = new WheelCast();
		double[] point = new double[3];
		WheelGeometry.topCenter(spec, point);
		cast.topX = point[0];
		cast.topY = point[1];
		cast.topZ = point[2];
		cast.uX = -spec.upX();
		cast.uY = -spec.upY();
		cast.uZ = -spec.upZ();
		WheelGeometry.rollingDirection(spec.axisX(), spec.axisY(), spec.axisZ(), spec.upX(), spec.upY(), spec.upZ(), point);
		cast.fX = point[0];
		cast.fY = point[1];
		cast.fZ = point[2];
		cast.axleX = spec.upY() * cast.fZ - spec.upZ() * cast.fY;
		cast.axleY = spec.upZ() * cast.fX - spec.upX() * cast.fZ;
		cast.axleZ = spec.upX() * cast.fY - spec.upY() * cast.fX;
		return cast.profile(world, spec) ? Math.clamp(spec.travel() - cast.gap, 0.0, spec.travel()) : 0.0;
	}
}
