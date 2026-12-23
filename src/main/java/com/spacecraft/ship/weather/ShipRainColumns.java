package com.spacecraft.ship.weather;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Cases d'un vaisseau qui arrêtent la pluie et la neige, et rayon vertical exact contre elles (chantier « weather »).
 *
 * <p>Une case arrête la pluie avec le prédicat de la carte des hauteurs {@code MOTION_BLOCKING} de vanilla
 * ({@link #blocksRain}) ; sa forme est la case entière, comme dans cette carte.
 *
 * <p><b>Cartes de colonnes.</b> Pour chaque axe local (construit à la demande), une carte des colonnes perpendiculaires garde la
 * coordonnée la plus haute et la plus basse d'une case qui arrête la pluie, ou « vide ». Elle est tenue à jour par le journal du
 * stockage ({@link ShipBlockStorage#replayChangesSince}) : seules les colonnes des positions rejouées sont revues. Les cartes
 * couvrent un <em>cadre</em> : les bornes du stockage à la dernière reconstruction. Des bornes qui rétrécissent (bloc du bord meulé
 * ou détruit) ou regrandissent dans ce cadre le gardent ; une position rejouée hors du cadre est forcément de l'air et n'appartient
 * à aucune carte (revue C1 : un bloc posé puis retiré hors des bornes entre deux lectures). Toutes les cartes sont jetées (et
 * refaites à la demande) si l'instance de stockage change, si les bornes sortent du cadre ou si le journal ne remonte pas assez
 * loin. Mémoire : deux entiers par colonne et par axe construit (un seul axe pour un vaisseau droit), au plus 8 Mio par axe
 * ({@link #MAX_COLUMNS}). Les cartes ne servent qu'à accélérer : le résultat de {@link #castDown} est exact case par case pour toute
 * rotation.
 *
 * <p><b>Rayon.</b> {@link #castDown} ramène la verticale monde dans le repère local et choisit l'axe local le plus aligné avec elle
 * (au plus 54,7° d'écart). Il parcourt en 2D les colonnes de cet axe traversées par la projection du segment : une colonne dont
 * {@code [bas, haut]} ne recoupe pas la plage parcourue est sautée en O(1), un rayon qui entre au-dessus du sommet d'une colonne la
 * touche aussitôt ; sinon les cases de la plage commune sont testées une à une, dans l'ordre du rayon. Coût : O(1 + H·tanθ)
 * colonnes, où H est la hauteur du vaisseau parcourue ; O(1) pour un vaisseau droit. Aucune allocation.
 *
 * <p>Pas thread-safe : une instance n'est lue que par le fil du niveau de son vaisseau ({@link ShipEntity#rainColumns}, une par
 * entité, donc une par côté).
 */
public final class ShipRainColumns {
	/** Au-delà de ce nombre de colonnes, l'axe n'a pas de carte : chaque colonne est vue comme pleine (rayon case par case, exact). */
	static final int MAX_COLUMNS = 1 << 20;
	/** Épaisseur de toit mesurée au plus (cases) : {@link Hit#runBottom}. */
	static final int MAX_RUN = 4;
	private static final int EMPTY = -1;
	private static final Predicate<BlockState> BLOCKS_RAIN = ShipRainColumns::blocksRain;

	/** Résultat de {@link #castDown}, réutilisable (aucune allocation par rayon). */
	public static final class Hit {
		/** Ordonnée monde de l'entrée du rayon dans la première case touchée (dessus du toit). */
		public double top;
		/** Ordonnée monde de la sortie de la suite de cases bloquantes qui suit, sur {@link #MAX_RUN} cases au plus (dessous du toit). */
		public double runBottom;
		/** Tangente de l'inclinaison, sur la verticale, de l'axe local parcouru. */
		public double tanTilt;
		/** Case locale touchée. */
		public int cellX;
		public int cellY;
		public int cellZ;
		/** Coût du dernier rayon : colonnes visitées et cases testées une à une. */
		public int columnVisits;
		public int voxelTests;
	}

	private @Nullable ShipBlockStorage storage;
	private long seen;
	/**
	 * Cadre des cartes : bornes du stockage à la dernière reconstruction (null : stockage vide). Contient toujours les bornes
	 * actuelles ({@link #sync}) ; {@link #min} et {@link #size} le décrivent.
	 */
	private @Nullable BoundingBox bounds;
	private final int[] min = new int[3];
	private final int[] size = new int[3];
	/** Par axe (0 = X, 1 = Y, 2 = Z) : coordonnée relative la plus haute et la plus basse par colonne ; null : pas encore construit. */
	private final int[] @Nullable [] tops = new int[3][];
	private final int[] @Nullable [] bottoms = new int[3][];
	/** Axe sans carte (trop de colonnes) : chaque colonne couvre toute la boîte. */
	private final boolean[] unmapped = new boolean[3];
	private final LongArrayList replayed = new LongArrayList();
	private final Vector3d origin = new Vector3d();
	private final Vector3d direction = new Vector3d();
	private final double[] o = new double[3];
	private final double[] d = new double[3];
	private final int[] cell = new int[3];

	private long rebuilds;
	private long incrementalUpdates;

	/** Même prédicat que la carte des hauteurs {@code MOTION_BLOCKING} de vanilla ({@code Heightmap.Types}). */
	public static boolean blocksRain(BlockState state) {
		return state.blocksMotion() || !state.getFluidState().isEmpty();
	}

	// --- Tenue à jour ------------------------------------------------------------------------------------------------------

	/**
	 * Met les cartes à jour pour {@code storage} : rien si rien n'a changé ; les colonnes des positions du journal sinon ; tout est
	 * jeté (refait à la demande) si l'instance ou les bornes ont changé, ou si le journal ne remonte pas assez loin.
	 */
	public void sync(ShipBlockStorage storage) {
		if (storage != this.storage) {
			reset(storage);
			return;
		}
		long count = storage.modificationCount();
		if (count == seen) {
			return;
		}
		BoundingBox current = storage.bounds();
		if (!insideFrame(current)) {
			reset(storage);
			return;
		}
		replayed.clear();
		if (!storage.replayChangesSince(seen, replayed::add)) {
			reset(storage);
			return;
		}
		seen = count;
		incrementalUpdates++;
		if (bounds == null) {
			return;
		}
		for (int i = 0; i < replayed.size(); i++) {
			long packed = replayed.getLong(i);
			int x = BlockPos.getX(packed);
			int y = BlockPos.getY(packed);
			int z = BlockPos.getZ(packed);
			if (!inFrame(x, y, z)) {
				// Posé puis retiré hors du cadre entre deux lectures : de l'air aujourd'hui (les bornes sont dans le cadre).
				continue;
			}
			boolean blocks = blocksRain(storage.getBlockState(x, y, z));
			for (int axis = 0; axis < 3; axis++) {
				if (tops[axis] != null) {
					updateColumn(axis, x, y, z, blocks);
				}
			}
		}
	}

	/** Oublie les cartes : nouvelle instance, nouvelles bornes ou journal dépassé. */
	private void reset(ShipBlockStorage storage) {
		this.storage = storage;
		this.seen = storage.modificationCount();
		BoundingBox box = storage.bounds();
		this.bounds = box;
		for (int axis = 0; axis < 3; axis++) {
			tops[axis] = null;
			bottoms[axis] = null;
			unmapped[axis] = false;
		}
		if (box != null) {
			min[0] = box.minX();
			min[1] = box.minY();
			min[2] = box.minZ();
			size[0] = box.maxX() - box.minX() + 1;
			size[1] = box.maxY() - box.minY() + 1;
			size[2] = box.maxZ() - box.minZ() + 1;
		}
		rebuilds++;
	}

	/** Les bornes actuelles tiennent dans le cadre (ou sont nulles comme lui) : les cartes restent valables. */
	private boolean insideFrame(@Nullable BoundingBox current) {
		if (current == null || bounds == null) {
			return current == bounds;
		}
		return current.minX() >= bounds.minX() && current.minY() >= bounds.minY() && current.minZ() >= bounds.minZ()
			&& current.maxX() <= bounds.maxX() && current.maxY() <= bounds.maxY() && current.maxZ() <= bounds.maxZ();
	}

	/** La case {@code (x, y, z)} est dans le cadre des cartes. */
	private boolean inFrame(int x, int y, int z) {
		return x >= min[0] && y >= min[1] && z >= min[2] && x - min[0] < size[0] && y - min[1] < size[1] && z - min[2] < size[2];
	}

	/** Axes perpendiculaires {@code u < v} de l'axe {@code a}. */
	private static int uAxis(int a) {
		return a == 0 ? 1 : 0;
	}

	private static int vAxis(int a) {
		return a == 2 ? 1 : 2;
	}

	/**
	 * Construit la carte de l'axe {@code a} (0 = X, 1 = Y, 2 = Z) si besoin ({@link #castDown} le fait à la demande) ; faux si l'axe
	 * n'a pas de carte (trop de colonnes) ou si le stockage est vide.
	 */
	public boolean ensureAxis(int a) {
		if (tops[a] != null) {
			return true;
		}
		if (unmapped[a] || bounds == null || storage == null) {
			return false;
		}
		int u = uAxis(a);
		int v = vAxis(a);
		long columns = (long) size[u] * size[v];
		if (columns > MAX_COLUMNS) {
			unmapped[a] = true;
			return false;
		}
		int[] top = new int[(int) columns];
		int[] bottom = new int[(int) columns];
		java.util.Arrays.fill(top, EMPTY);
		java.util.Arrays.fill(bottom, EMPTY);
		int[] p = new int[3];
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			ShipSection section = storage.section(key);
			if (section == null || !section.maybeHas(BLOCKS_RAIN)) {
				continue;
			}
			int ox = SectionPos.x(key) << 4;
			int oy = SectionPos.y(key) << 4;
			int oz = SectionPos.z(key) << 4;
			for (int y = 0; y < ShipSection.SIZE; y++) {
				for (int z = 0; z < ShipSection.SIZE; z++) {
					for (int x = 0; x < ShipSection.SIZE; x++) {
						if (blocksRain(section.get(x, y, z))) {
							p[0] = ox + x;
							p[1] = oy + y;
							p[2] = oz + z;
							int index = (p[u] - min[u]) * size[v] + (p[v] - min[v]);
							int rel = p[a] - min[a];
							if (top[index] < rel) {
								top[index] = rel;
							}
							if (bottom[index] == EMPTY || bottom[index] > rel) {
								bottom[index] = rel;
							}
						}
					}
				}
			}
		}
		tops[a] = top;
		bottoms[a] = bottom;
		return true;
	}

	/** Colonne de l'axe {@code a} qui passe par la case modifiée {@code (x, y, z)} (dans le cadre), dont l'état bloque ou non. */
	private void updateColumn(int a, int x, int y, int z, boolean blocks) {
		int[] p = cell;
		p[0] = x;
		p[1] = y;
		p[2] = z;
		int u = uAxis(a);
		int v = vAxis(a);
		int index = (p[u] - min[u]) * size[v] + (p[v] - min[v]);
		int rel = p[a] - min[a];
		int[] top = tops[a];
		int[] bottom = bottoms[a];
		if (blocks) {
			if (top[index] < rel) {
				top[index] = rel;
			}
			if (bottom[index] == EMPTY || bottom[index] > rel) {
				bottom[index] = rel;
			}
		} else if (rel == top[index] || rel == bottom[index]) {
			rescanColumn(a, x, y, z, index);
		}
	}

	/** Relit toute une colonne du cadre (une extrémité a été retirée) ; hors des bornes actuelles, le stockage rend de l'air. */
	private void rescanColumn(int a, int x, int y, int z, int index) {
		int[] p = cell;
		p[0] = x;
		p[1] = y;
		p[2] = z;
		int top = EMPTY;
		int bottom = EMPTY;
		for (int rel = size[a] - 1; rel >= 0; rel--) {
			p[a] = min[a] + rel;
			if (blocksRain(storage.getBlockState(p[0], p[1], p[2]))) {
				top = rel;
				break;
			}
		}
		if (top != EMPTY) {
			for (int rel = 0; rel <= top; rel++) {
				p[a] = min[a] + rel;
				if (blocksRain(storage.getBlockState(p[0], p[1], p[2]))) {
					bottom = rel;
					break;
				}
			}
		}
		tops[a][index] = top;
		bottoms[a][index] = bottom;
	}

	// --- Rayon -------------------------------------------------------------------------------------------------------------

	/**
	 * Rayon vertical descendant en {@code (x, z)} monde, de {@code yHigh} à {@code yLow}, contre les cases du vaisseau à la pose
	 * {@code pose} ({@link #sync} appelé avant). Vrai si une case qui arrête la pluie est touchée : {@code hit} reçoit l'entrée,
	 * l'épaisseur du toit, l'inclinaison et la case. Les compteurs de coût de {@code hit} sont remis à zéro à chaque appel.
	 */
	public boolean castDown(ShipTransform pose, double x, double z, double yHigh, double yLow, Hit hit) {
		hit.columnVisits = 0;
		hit.voxelTests = 0;
		if (bounds == null || storage == null || !(yHigh > yLow)) {
			return false;
		}
		pose.worldToLocal(x, yHigh, z, origin);
		pose.rotation().transformInverse(0.0, -1.0, 0.0, direction);
		o[0] = origin.x;
		o[1] = origin.y;
		o[2] = origin.z;
		d[0] = direction.x;
		d[1] = direction.y;
		d[2] = direction.z;
		// Découpe du segment [0, longueur] par la boîte locale [min, min + taille[ (demi-ouverte, comme les cases).
		double t0 = 0.0;
		double t1 = yHigh - yLow;
		for (int i = 0; i < 3; i++) {
			double lo = min[i];
			double hi = min[i] + size[i];
			if (d[i] == 0.0) {
				if (o[i] < lo || o[i] >= hi) {
					return false;
				}
			} else {
				double ta = (lo - o[i]) / d[i];
				double tb = (hi - o[i]) / d[i];
				if (ta > tb) {
					double swap = ta;
					ta = tb;
					tb = swap;
				}
				t0 = Math.max(t0, ta);
				t1 = Math.min(t1, tb);
			}
		}
		if (!(t0 < t1)) {
			return false;
		}
		// Axe local le plus aligné avec la verticale.
		int a = 1;
		if (Math.abs(d[0]) > Math.abs(d[a])) {
			a = 0;
		}
		if (Math.abs(d[2]) > Math.abs(d[a])) {
			a = 2;
		}
		int u = uAxis(a);
		int v = vAxis(a);
		boolean mapped = ensureAxis(a);
		int[] top = tops[a];
		int[] bottom = bottoms[a];
		double da = d[a];
		double du = d[u];
		double dv = d[v];
		// Colonne de départ (bornée : le point d'entrée est sur une face de la boîte, aux arrondis près).
		double tCur = t0;
		int cu = clampCell(Math.floor(o[u] + du * tCur), u);
		int cv = clampCell(Math.floor(o[v] + dv * tCur), v);
		int stepU = du > 0.0 ? 1 : -1;
		int stepV = dv > 0.0 ? 1 : -1;
		double tNextU = du == 0.0 ? Double.POSITIVE_INFINITY : ((du > 0.0 ? cu + 1 : cu) - o[u]) / du;
		double tNextV = dv == 0.0 ? Double.POSITIVE_INFINITY : ((dv > 0.0 ? cv + 1 : cv) - o[v]) / dv;
		while (true) {
			double tExit = Math.min(t1, Math.min(tNextU, tNextV));
			if (tExit > tCur) {
				hit.columnVisits++;
				int lowCell;
				int highCell;
				if (mapped) {
					int index = (cu - min[u]) * size[v] + (cv - min[v]);
					if (top[index] == EMPTY) {
						lowCell = 1;
						highCell = 0;
					} else {
						lowCell = min[a] + bottom[index];
						highCell = min[a] + top[index];
					}
				} else {
					lowCell = min[a];
					highCell = min[a] + size[a] - 1;
				}
				if (lowCell <= highCell && scanColumn(a, u, v, cu, cv, lowCell, highCell, mapped, tCur, tExit, hit)) {
					finishHit(yHigh, a, hit);
					return true;
				}
			}
			if (tExit >= t1) {
				return false;
			}
			if (tNextU <= tNextV) {
				cu += stepU;
				tCur = tNextU;
				if (cu < min[u] || cu >= min[u] + size[u]) {
					return false;
				}
				tNextU = ((stepU > 0 ? cu + 1 : cu) - o[u]) / du;
			} else {
				cv += stepV;
				tCur = tNextV;
				if (cv < min[v] || cv >= min[v] + size[v]) {
					return false;
				}
				tNextV = ((stepV > 0 ? cv + 1 : cv) - o[v]) / dv;
			}
		}
	}

	private int clampCell(double coordinate, int axis) {
		int c = (int) coordinate;
		return Math.max(min[axis], Math.min(min[axis] + size[axis] - 1, c));
	}

	/**
	 * Colonne {@code (cu, cv)} de l'axe {@code a}, parcourue de {@code tc0} à {@code tc1}, cases bloquantes entre {@code lowCell} et
	 * {@code highCell} : vrai si l'une est touchée ({@code cell} et {@code hit.top} provisoire en paramètre de rayon). Avec une carte
	 * ({@code exact}), les deux extrémités arrêtent la pluie : un rayon qui entre au-delà de l'une la touche sans test ; sans carte,
	 * la plage couvre toute la boîte et chaque case est testée.
	 */
	private boolean scanColumn(int a, int u, int v, int cu, int cv, int lowCell, int highCell, boolean exact, double tc0, double tc1,
			Hit hit) {
		double da = d[a];
		double aStart = o[a] + da * tc0;
		double aEnd = o[a] + da * tc1;
		cell[u] = cu;
		cell[v] = cv;
		if (da < 0.0) {
			if (!(aEnd < highCell + 1 && aStart > lowCell)) {
				return false;
			}
			if (exact && aStart >= highCell + 1) {
				// Entrée au-dessus du sommet de la colonne : la case du sommet est touchée.
				cell[a] = highCell;
				hit.top = Math.max(tc0, (highCell + 1 - o[a]) / da);
				return true;
			}
			int first = Math.min(highCell, (int) Math.ceil(aStart) - 1);
			int last = Math.max(lowCell, (int) Math.floor(aEnd));
			for (int k = first; k >= last; k--) {
				hit.voxelTests++;
				cell[a] = k;
				if (blocksRain(storage.getBlockState(cell[0], cell[1], cell[2]))) {
					hit.top = Math.max(tc0, (k + 1 - o[a]) / da);
					return true;
				}
			}
		} else {
			if (!(aEnd > lowCell && aStart < highCell + 1)) {
				return false;
			}
			if (exact && aStart <= lowCell) {
				cell[a] = lowCell;
				hit.top = Math.max(tc0, (lowCell - o[a]) / da);
				return true;
			}
			int first = Math.max(lowCell, (int) Math.floor(aStart));
			int last = Math.min(highCell, (int) Math.ceil(aEnd) - 1);
			for (int k = first; k <= last; k++) {
				hit.voxelTests++;
				cell[a] = k;
				if (blocksRain(storage.getBlockState(cell[0], cell[1], cell[2]))) {
					hit.top = Math.max(tc0, (k - o[a]) / da);
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Touché en {@code cell}, à la distance {@code hit.top} : ordonnées monde de l'entrée et de la sortie de la suite de cases
	 * bloquantes (parcours case par case, {@link #MAX_RUN} cases au plus), inclinaison de l'axe.
	 */
	private void finishHit(double yHigh, int a, Hit hit) {
		double tEntry = hit.top;
		hit.cellX = cell[0];
		hit.cellY = cell[1];
		hit.cellZ = cell[2];
		double tExit = tEntry;
		for (int run = 1; ; run++) {
			// Sortie de la case courante : premier plan de face franchi.
			tExit = Double.POSITIVE_INFINITY;
			int exitAxis = -1;
			for (int i = 0; i < 3; i++) {
				if (d[i] != 0.0) {
					double t = ((d[i] > 0.0 ? cell[i] + 1 : cell[i]) - o[i]) / d[i];
					if (t < tExit) {
						tExit = t;
						exitAxis = i;
					}
				}
			}
			if (run >= MAX_RUN || exitAxis < 0) {
				break;
			}
			cell[exitAxis] += d[exitAxis] > 0.0 ? 1 : -1;
			if (cell[exitAxis] < min[exitAxis] || cell[exitAxis] >= min[exitAxis] + size[exitAxis]) {
				break;
			}
			hit.voxelTests++;
			if (!blocksRain(storage.getBlockState(cell[0], cell[1], cell[2]))) {
				break;
			}
		}
		hit.top = yHigh - tEntry;
		hit.runBottom = yHigh - tExit;
		double cos = Math.min(1.0, Math.abs(d[a]));
		hit.tanTilt = Math.sqrt(Math.max(0.0, 1.0 - cos * cos)) / cos;
	}

	// --- Tests et mesures --------------------------------------------------------------------------------------------------

	/** Carte construite de l'axe (coordonnées relatives aux bornes, −1 : vide), ou null ; non copiée (tests). */
	int @Nullable [] tops(int axis) {
		return tops[axis];
	}

	int @Nullable [] bottoms(int axis) {
		return bottoms[axis];
	}

	/** Cadre des cartes (cases couvertes, bornes comprises), ou null sans bloc (tests). */
	@Nullable BoundingBox frame() {
		if (bounds == null) {
			return null;
		}
		return new BoundingBox(min[0], min[1], min[2], min[0] + size[0] - 1, min[1] + size[1] - 1, min[2] + size[2] - 1);
	}

	/** Reconstructions complètes (instance, bornes ou journal) depuis la création (tests, mesures). */
	public long rebuilds() {
		return rebuilds;
	}

	/** Mises à jour par le journal depuis la création (tests, mesures). */
	public long incrementalUpdates() {
		return incrementalUpdates;
	}
}
