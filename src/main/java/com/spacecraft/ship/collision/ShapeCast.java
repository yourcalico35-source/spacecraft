package com.spacecraft.ship.collision;

import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

/**
 * Phase étroite d'un point contre une grille de blocs ({@link ShapeSource}), dans le repère de la grille.
 *
 * <ul>
 *   <li>Point à l'intérieur d'une boîte : <em>pénétration</em>. La face de sortie est la moins profonde parmi
 *       celles qui s'opposent au déplacement du point et qu'il a pu franchir pendant ce déplacement (il est entré par
 *       l'une d'elles), en écartant les faces collées à un bloc plein voisin (intérieures à la matière) ; à défaut, la
 *       face libre la moins profonde. La face du contact précédent du même point,
 *       si elle est fournie, est gardée : un point qui rebondit ne doit pas changer de face. Sans face d'entrée, un point à
 *       fleur d'une face libre (moins de {@link #SHALLOW_DEPTH}) sort par elle.</li>
 *   <li>Sinon, le déplacement du sous-pas est parcouru case par case (DDA) : la première boîte rencontrée donne
 *       un contact <em>spéculatif</em> (écart positif) ; le solveur ne laisse alors le point approcher que de cet
 *       écart, ce qui empêche tout passage à travers un bloc.</li>
 * </ul>
 *
 * Résultat dans {@link #face} (normale sortante de la boîte, côté point) et {@link #separation}
 * (distance signée du point à cette face : négative en pénétration). Objet réutilisable, non thread-safe.
 */
final class ShapeCast {
	/** Une face « s'oppose » au déplacement si celui-ci entre dans la boîte avec un angle d'au plus ~84° de sa normale. */
	private static final double OPPOSING_COSINE = 0.1;
	/**
	 * Profondeur (blocs) en deçà de laquelle un point en pénétration sort par la face libre la plus proche, sans tenir compte
	 * de son mouvement (P8 lot A : un échantillon qui tourne vite contre un mur d'un bloc d'épaisseur).
	 */
	static final double SHALLOW_DEPTH = 0.05;
	/**
	 * Peau de contact (blocs) : recouvrement sous une face libre en deçà duquel un point frôle cette face (deux surfaces en
	 * appui se recouvrent d'environ la tolérance de Baumgarte, {@code ContactSolver.SLOP}).
	 */
	static final double CONTACT_SKIN = 0.02;
	/** Marge (blocs) au-delà du déplacement du sous-pas pour qu'une face opposée au mouvement compte comme face d'entrée. */
	static final double ENTRY_MARGIN = 0.1;
	/**
	 * Un point à moins de cette distance (blocs) d'une face d'une boîte est « en surface », pas en pénétration : il est traité
	 * par le parcours du déplacement (contact spéculatif d'écart nul ou rien). Sans cela, un échantillon posé exactement sur une
	 * arête de l'autre grille passe dedans ou dehors au gré du bruit numérique et peut recevoir une normale latérale.
	 */
	static final double SURFACE_EPSILON = 1.0e-6;
	/** Déplacement (blocs) sous lequel le sens du mouvement n'est que du bruit : il ne désigne aucune face d'entrée. */
	static final double MOTION_EPSILON = 1.0e-6;
	/** Écart relatif de paramètre sous lequel deux plans sont franchis « au même instant » (arête, sommet). */
	private static final double TIE_EPSILON = 1.0e-9;
	/** Le parcours s'arrête après ce nombre de cases (déplacements anormalement longs). */
	private static final int MAX_CELLS = 32;
	private static final Direction[] DIRECTIONS = Direction.values();

	Direction face = Direction.UP;
	double separation;

	// Tampons réutilisés (un ShapeCast par corps, thread serveur).
	private final double[] point = new double[3];
	private final double[] motion = new double[3];
	private final int[] cell = new int[3];
	private final double[] entry = new double[3];
	/** Profondeur sous chaque face et face libre (pénétration), par ordinal de {@link Direction}. */
	private final double[] faceDepths = new double[6];
	private final boolean[] faceFree = new boolean[6];

	/**
	 * @param px point (repère de la source)
	 * @param dx déplacement du point pendant le sous-pas, relatif à la source
	 * @param preferredFace face du contact précédent de ce point, ou null
	 * @return vrai si un contact (pénétration ou spéculatif) a été trouvé
	 */
	boolean cast(ShapeSource source, double px, double py, double pz, double dx, double dy, double dz, @Nullable Direction preferredFace) {
		int x = Mth.floor(px);
		int y = Mth.floor(py);
		int z = Mth.floor(pz);
		BlockBoxes boxes = source.boxesAt(x, y, z);
		if (!boxes.isEmpty()) {
			int box = boxes.boxContaining(px - x, py - y, pz - z, SURFACE_EPSILON);
			if (box >= 0) {
				penetration(source, boxes, box, x, y, z, px, py, pz, dx, dy, dz, preferredFace);
				if (-separation > SHALLOW_DEPTH) {
					acrossCellBoundary(source, px, py, pz, dx, dy, dz, preferredFace, x, y, z);
				}
				return true;
			}
		}
		if (dx * dx + dy * dy + dz * dz < 1.0e-18) {
			return false;
		}
		// Parcours des cases traversées par le segment p → p + d (Amanatides et Woo).
		int stepX = dx > 0 ? 1 : dx < 0 ? -1 : 0;
		int stepY = dy > 0 ? 1 : dy < 0 ? -1 : 0;
		int stepZ = dz > 0 ? 1 : dz < 0 ? -1 : 0;
		double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dx);
		double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dy);
		double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dz);
		double tMaxX = boundary(px, dx, x, stepX);
		double tMaxY = boundary(py, dy, y, stepY);
		double tMaxZ = boundary(pz, dz, z, stepZ);
		for (int visited = 0; visited < MAX_CELLS; visited++) {
			if (!boxes.isEmpty() && hitCell(source, boxes, x, y, z, px, py, pz, dx, dy, dz)) {
				return true;
			}
			if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
				if (tMaxX > 1.0) {
					return false;
				}
				x += stepX;
				tMaxX += tDeltaX;
			} else if (tMaxY <= tMaxZ) {
				if (tMaxY > 1.0) {
					return false;
				}
				y += stepY;
				tMaxY += tDeltaY;
			} else {
				if (tMaxZ > 1.0) {
					return false;
				}
				z += stepZ;
				tMaxZ += tDeltaZ;
			}
			boxes = source.boxesAt(x, y, z);
		}
		return false;
	}

	/**
	 * Pénétration profonde d'un point proche de la limite de sa case (à moins de {@link #SHALLOW_DEPTH}) du côté d'un bloc plein
	 * voisin : selon le bruit numérique (vaisseau posé à une position entière), il tombe dans l'une ou l'autre case. Dans un bloc
	 * d'angle (sol et mur : faces libres toutes deux au fond), la sortie trouvée serait fausse. On réessaie depuis la case
	 * voisine (point poussé au-delà de la limite) et on garde la sortie la moins profonde, distance à la limite comprise
	 * ({@link #face}, {@link #separation}).
	 */
	private void acrossCellBoundary(ShapeSource source, double px, double py, double pz, double dx, double dy, double dz,
			@Nullable Direction preferredFace, int x, int y, int z) {
		Direction bestFace = face;
		double bestSeparation = separation;
		double[] start = {px, py, pz};
		int[] home = {x, y, z};
		for (int axis = 0; axis < 3; axis++) {
			double offset = start[axis] - home[axis];
			int step = offset < SHALLOW_DEPTH ? -1 : offset > 1.0 - SHALLOW_DEPTH ? 1 : 0;
			if (step == 0) {
				continue;
			}
			double distance = step < 0 ? offset : 1.0 - offset;
			if (distance - bestSeparation >= 0.0 && -bestSeparation <= distance) {
				continue;
			}
			double[] moved = start.clone();
			moved[axis] = step < 0 ? home[axis] - 2.0 * SURFACE_EPSILON : home[axis] + 1.0 + 2.0 * SURFACE_EPSILON;
			int nx = Mth.floor(moved[0]);
			int ny = Mth.floor(moved[1]);
			int nz = Mth.floor(moved[2]);
			BlockBoxes neighbor = source.boxesAt(nx, ny, nz);
			int box = neighbor.isEmpty() ? -1 : neighbor.boxContaining(moved[0] - nx, moved[1] - ny, moved[2] - nz);
			if (box < 0) {
				continue;
			}
			penetration(source, neighbor, box, nx, ny, nz, moved[0], moved[1], moved[2], dx, dy, dz, preferredFace);
			double total = distance - separation;
			if (total < -bestSeparation) {
				bestFace = face;
				bestSeparation = -total;
			}
		}
		face = bestFace;
		separation = bestSeparation;
	}

	/** Paramètre t où le segment quitte la case sur un axe. */
	private static double boundary(double start, double delta, int cell, int step) {
		if (step > 0) {
			return (cell + 1 - start) / delta;
		}
		if (step < 0) {
			return (cell - start) / delta;
		}
		return Double.POSITIVE_INFINITY;
	}

	/**
	 * Première entrée du segment dans une boîte de la case (méthode des dalles). Un point posé sur une arête ou un sommet de
	 * la boîte franchit plusieurs plans au même instant : on préfère alors une face libre à une face collée à un bloc plein
	 * voisin (intérieure à la matière), sans quoi un échantillon posé à plat au bord d'un bloc du sol serait repoussé de côté
	 * (P8 lot A).
	 */
	private boolean hitCell(ShapeSource source, BlockBoxes boxes, int cx, int cy, int cz, double px, double py, double pz,
			double dx, double dy, double dz) {
		double bestT = Double.POSITIVE_INFINITY;
		int bestAxis = -1;
		double[] p = load(point, px, py, pz);
		double[] d = load(motion, dx, dy, dz);
		int[] c = load(cell, cx, cy, cz);
		double[] entries = entry;
		for (int box = 0; box < boxes.count(); box++) {
			double tNear = Double.NEGATIVE_INFINITY;
			double tFar = Double.POSITIVE_INFINITY;
			int nearAxis = -1;
			boolean miss = false;
			for (int axis = 0; axis < 3 && !miss; axis++) {
				entries[axis] = Double.NEGATIVE_INFINITY;
				double lo = c[axis] + boxes.get(box, axis);
				double hi = c[axis] + boxes.get(box, axis + 3);
				if (Math.abs(d[axis]) < 1.0e-12) {
					// Déplacement parallèle aux faces de cet axe : il faut déjà être entre elles.
					miss = p[axis] <= lo || p[axis] >= hi;
					continue;
				}
				double t1 = (lo - p[axis]) / d[axis];
				double t2 = (hi - p[axis]) / d[axis];
				if (t1 > t2) {
					double swap = t1;
					t1 = t2;
					t2 = swap;
				}
				entries[axis] = t1;
				if (t1 > tNear) {
					tNear = t1;
					nearAxis = axis;
				}
				tFar = Math.min(tFar, t2);
			}
			// Un point déjà franchi de moins de SURFACE_EPSILON (« en surface », écarté de la pénétration) entre encore : contact
			// d'écart légèrement négatif, au lieu d'aucun contact.
			if (miss || nearAxis < 0 || tNear > tFar || tFar <= 0.0 || tNear > 1.0
				|| tNear < -1.0e-9 && tNear * Math.abs(d[nearAxis]) < -SURFACE_EPSILON) {
				continue;
			}
			if (tNear < bestT) {
				if (entryBlocked(source, boxes, box, cx, cy, cz, nearAxis, d)) {
					for (int axis = 0; axis < 3; axis++) {
						if (axis != nearAxis && entries[axis] >= tNear - TIE_EPSILON && !entryBlocked(source, boxes, box, cx, cy, cz, axis, d)) {
							nearAxis = axis;
							break;
						}
					}
				}
				bestT = tNear;
				bestAxis = nearAxis;
				// Face d'entrée : celle que le déplacement aborde de face.
				boolean positive = d[nearAxis] < 0;
				double plane = c[nearAxis] + boxes.get(box, positive ? nearAxis + 3 : nearAxis);
				separation = positive ? p[nearAxis] - plane : plane - p[nearAxis];
				face = faceOf(nearAxis, positive);
				skim(source, boxes, box, c, p, d, Math.max(tNear, 0.0), nearAxis);
			}
		}
		return bestAxis >= 0;
	}

	/**
	 * Peau de contact (P8 lot A) : un point qui entre par un côté de la boîte alors qu'il ne la recouvre, sur un autre axe, que
	 * de moins de {@link #CONTACT_SKIN} sous une face libre, frôle cette face (recouvrement de repos toléré par Baumgarte entre
	 * deux surfaces en appui) : le contact est pris sur elle, pas sur le côté. Sinon, un vaisseau qui glisse sous un autre posé
	 * sur lui le pousserait comme un mur au lieu de frotter.
	 */
	private void skim(ShapeSource source, BlockBoxes boxes, int box, int[] c, double[] p, double[] d, double t, int entryAxis) {
		double best = CONTACT_SKIN;
		for (int axis = 0; axis < 3; axis++) {
			if (axis == entryAxis) {
				continue;
			}
			double at = p[axis] + d[axis] * t;
			double low = at - (c[axis] + boxes.get(box, axis));
			double high = c[axis] + boxes.get(box, axis + 3) - at;
			for (int side = 0; side < 2; side++) {
				boolean positive = side == 1;
				double overlap = positive ? high : low;
				// Un point sur le plan de la face (recouvrement nul) ne la frôle pas : il est au bord, l'entrée reste la bonne face.
				if (overlap <= SURFACE_EPSILON || overlap > best) {
					continue;
				}
				Direction candidate = faceOf(axis, positive);
				if (HullSampler.onBlockBoundary(boxes, box, candidate)
					&& source.boxesAt(c[0] + candidate.getStepX(), c[1] + candidate.getStepY(), c[2] + candidate.getStepZ()).isFull()) {
					continue;
				}
				best = overlap;
				face = candidate;
				separation = -overlap;
			}
		}
	}

	/** Vrai si la face d'entrée de la boîte sur cet axe (selon le sens du déplacement) est collée à un bloc plein voisin. */
	private static boolean entryBlocked(ShapeSource source, BlockBoxes boxes, int box, int cx, int cy, int cz, int axis, double[] d) {
		Direction candidate = faceOf(axis, d[axis] < 0);
		return HullSampler.onBlockBoundary(boxes, box, candidate)
			&& source.boxesAt(cx + candidate.getStepX(), cy + candidate.getStepY(), cz + candidate.getStepZ()).isFull();
	}

	private void penetration(ShapeSource source, BlockBoxes boxes, int box, int cx, int cy, int cz,
			double px, double py, double pz, double dx, double dy, double dz, @Nullable Direction preferredFace) {
		double[] p = load(point, px, py, pz);
		double[] d = load(motion, dx, dy, dz);
		int[] c = load(cell, cx, cy, cz);
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		Direction best = null;
		int bestRank = Integer.MAX_VALUE;
		double bestDepth = Double.POSITIVE_INFINITY;
		Direction shallowest = null;
		double shallowestDepth = Double.POSITIVE_INFINITY;
		Direction preferred = null;
		double preferredDepth = 0.0;
		for (Direction candidate : DIRECTIONS) {
			int axis = candidate.getAxis().ordinal();
			boolean positive = candidate.getAxisDirection() == Direction.AxisDirection.POSITIVE;
			double depth = positive
				? c[axis] + boxes.get(box, axis + 3) - p[axis]
				: p[axis] - (c[axis] + boxes.get(box, axis));
			boolean blocked = HullSampler.onBlockBoundary(boxes, box, candidate)
				&& source.boxesAt(cx + candidate.getStepX(), cy + candidate.getStepY(), cz + candidate.getStepZ()).isFull();
			faceDepths[candidate.ordinal()] = depth;
			faceFree[candidate.ordinal()] = !blocked;
			if (candidate == preferredFace && !blocked) {
				preferred = candidate;
				preferredDepth = depth;
			}
			if (!blocked && depth < shallowestDepth) {
				shallowest = candidate;
				shallowestDepth = depth;
			}
			double along = positive ? d[axis] : -d[axis];
			// Face d'entrée vraisemblable : opposée au mouvement et assez proche pour avoir été franchie par ce mouvement (P8 lot A :
			// la face lointaine d'un bloc mince, libre des deux côtés, ne l'est pas).
			boolean opposing = length > MOTION_EPSILON && along < -OPPOSING_COSINE * length && depth <= length + ENTRY_MARGIN;
			// Préférences : face libre d'entrée, face libre la moins profonde, face bloquée d'entrée, n'importe laquelle.
			int rank = blocked ? (opposing ? 2 : 3) : (opposing ? 0 : 1);
			if (rank < bestRank || rank == bestRank && depth < bestDepth) {
				best = candidate;
				bestRank = rank;
				bestDepth = depth;
			}
		}
		boolean shallow = shallowest != null && shallowestDepth <= SHALLOW_DEPTH;
		int skinFaces = 0;
		for (int i = 0; i < 6; i++) {
			if (faceFree[i] && faceDepths[i] <= CONTACT_SKIN) {
				skinFaces++;
			}
		}
		if (preferred != null && (preferredDepth <= 0.5 || !shallow) && !(preferredDepth > CONTACT_SKIN && skinFaces > 0)) {
			// Même face que le contact précédent du point (un point qui rebondit ne change pas de face), sauf si elle est au
			// fond du bloc alors qu'une face libre est à fleur.
			face = preferred;
			separation = -preferredDepth;
			return;
		}
		if (skinFaces >= 2) {
			// Plusieurs faces libres dans la peau de contact (bord d'une surface en appui) : celle que le mouvement longe (la plus
			// perpendiculaire au déplacement), pour qu'un point qui glisse sous une surface ne la prenne pas par le côté.
			Direction chosen = null;
			double chosenAlong = Double.POSITIVE_INFINITY;
			double chosenDepth = 0.0;
			for (Direction candidate : DIRECTIONS) {
				double depth = faceDepths[candidate.ordinal()];
				if (depth > CONTACT_SKIN || !faceFree[candidate.ordinal()]) {
					continue;
				}
				double along = Math.abs(d[candidate.getAxis().ordinal()]);
				if (along < chosenAlong - 1.0e-12 || along <= chosenAlong + 1.0e-12 && depth < chosenDepth) {
					chosen = candidate;
					chosenAlong = along;
					chosenDepth = depth;
				}
			}
			face = chosen;
			separation = -chosenDepth;
			return;
		}
		if (shallow) {
			// Une face libre à fleur : le point en sort par là, quel que soit son mouvement (un point qui tourne vite peut
			// s'éloigner de la face par laquelle il est entré ; la face opposée d'un bloc mince le ferait traverser).
			face = shallowest;
			separation = -shallowestDepth;
			return;
		}
		face = best;
		separation = -bestDepth;
	}

	private static double[] load(double[] buffer, double x, double y, double z) {
		buffer[0] = x;
		buffer[1] = y;
		buffer[2] = z;
		return buffer;
	}

	private static int[] load(int[] buffer, int x, int y, int z) {
		buffer[0] = x;
		buffer[1] = y;
		buffer[2] = z;
		return buffer;
	}

	private static Direction faceOf(int axis, boolean positive) {
		return switch (axis) {
			case 0 -> positive ? Direction.EAST : Direction.WEST;
			case 1 -> positive ? Direction.UP : Direction.DOWN;
			default -> positive ? Direction.SOUTH : Direction.NORTH;
		};
	}
}
