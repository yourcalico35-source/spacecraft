package com.spacecraft.grid.construction;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Propagation de l'énergie d'un choc dans la coque d'un vaisseau (COLLISION_DAMAGE.md §2.3). Pur (aucun accès au monde :
 * les blocs sont lus par une {@link BlockView}), déterministe, coût borné par appel ({@link #run}).
 *
 * <p>Les graines ({@link #seed}) déposent une énergie (J) et une direction d'impact (repère local, de l'obstacle vers
 * l'intérieur) sur des blocs. Le traitement avance par couches, chaque couche dans l'ordre croissant des clés de bloc :
 * <ul>
 *   <li>un bloc qui <b>absorbe</b> (bloc constructible, ou bloc vanilla embarqué sur sa résistance à bord, chantier vanilla-armor)
 *       perd {@code min(E / Q_b, intégrité restante)} points ; le surplus (non nul seulement s'il est détruit) passe aux suivants,
 *       multiplié par l'atténuation ;</li>
 *   <li>un bloc <b>inerte</b> (immunisé : bedrock, barrière…), l'<b>air</b> d'une graine tombée sur une arête ou un bloc déjà
 *       détruit par ce choc transmettent toute l'énergie reçue, atténuée ;</li>
 *   <li>les cases d'un <b>bloc de plusieurs cases</b> ({@link BlockView#owner}) partagent une seule cellule : l'énergie reçue par
 *       n'importe laquelle est absorbée sur l'intégrité commune, comptée une fois, et les dégâts sont rendus sur la case qui la
 *       porte ; chaque case reçoit et transmet depuis sa propre position ; détruit par ce choc, le bloc reste un conduit pour la
 *       fin du calcul (ses cases transmettent, atténué, au lieu d'être des vides) : le surplus traverse sa profondeur jusqu'aux
 *       blocs derrière lui, comme d'un bloc d'une case à son voisin ;</li>
 *   <li>suivants : {@code (1 − cône)} vers l'avant, réparti entre les voisins {@code b + signe(d_i)·e_i} au prorata de
 *       {@code d_i²}, et {@code cône} aux 4 voisins perpendiculaires à l'axe dominant, à parts égales ; seuls les voisins
 *       présents et intacts comptent (poids renormalisés ; un bloc détruit est un vide), sans voisin l'énergie est perdue ; la
 *       direction est transmise telle quelle.</li>
 * </ul>
 * Arrêt : énergie transmise sous {@link Settings#minEnergy()}, profondeur {@link Settings#maxDepth()}, ou budget de blocs
 * épuisé : le front de vague est alors gardé et {@link #run} reprend au même point. Chaque appel relit les blocs (une scission
 * ou une soudure entre deux ticks est vue) : les dégâts décidés doivent être rendus ({@link #drainDamage}) et appliqués entre
 * deux appels ; le résultat est alors celui d'un calcul d'un seul tenant. Non thread-safe.
 */
public final class CrashPropagation {
	/** Résultat de {@link BlockView#integrity} : pas de bloc. */
	public static final double AIR = -1.0;
	/**
	 * Résultat de {@link BlockView#integrity} : bloc présent mais immunisé (bedrock, barrière, bloc incassable : transmet sans absorber).
	 * Un bloc vanilla embarqué abîmable n'est plus inerte : il absorbe sur sa résistance à bord (chantier vanilla-armor).
	 */
	public static final double INERT = 0.0;
	/** Intégrité restante sous laquelle un bloc est détruit (même ordre que {@code ConstructionRules}). */
	private static final double DESTROYED = 1.0e-4;
	/** Composante de direction négligée (axe sans voisin avant). */
	private static final double AXIS_EPSILON = 1.0e-9;

	/** Lecture des blocs du vaisseau, repère local ; appelée au plus une fois par bloc et par appel de {@link #run}. */
	public interface BlockView {
		/**
		 * Intégrité restante (> 0) d'un bloc qui absorbe (constructible, ou vanilla abîmable), {@link #INERT} pour un bloc immunisé,
		 * {@link #AIR} sinon.
		 */
		double integrity(int x, int y, int z);

		/** Énergie (J) qui retire un point d'intégrité à ce bloc (> 0). */
		double energyPerPoint(int x, int y, int z);

		/**
		 * Case (clé {@link BlockPos#asLong}) qui porte l'intégrité du bloc de (x, y, z) : la case principale d'un bloc de plusieurs
		 * cases, sinon la case elle-même (défaut). {@link #integrity} et {@link #energyPerPoint} ne sont lus que pour elle.
		 */
		default long owner(int x, int y, int z) {
			return BlockPos.asLong(x, y, z);
		}
	}

	/** Dégâts d'un bloc à appliquer. */
	@FunctionalInterface
	public interface DamageSink {
		/**
		 * @param points    points nouvellement décidés (depuis le dernier {@link #drainDamage})
		 * @param total     points décidés en tout pour ce bloc par ce choc
		 * @param destroyed le bloc est détruit
		 */
		void accept(int x, int y, int z, double points, double total, boolean destroyed);
	}

	/**
	 * Réglages : énergie minimale transmise (J), atténuation (fraction du surplus transmise), part du cône, profondeur
	 * maximale (couches).
	 */
	public record Settings(double minEnergy, double attenuation, double coneShare, int maxDepth) {
		/** Réglages courants ({@link ConstructionSettings}). */
		public static Settings current() {
			return new Settings(ConstructionSettings.impactEnergyPerPoint, ConstructionSettings.impactAttenuation,
				ConstructionSettings.impactConeShare, ConstructionSettings.impactMaxDepth);
		}
	}

	/**
	 * Bloc lu (partagé par toutes les cases d'un bloc de plusieurs cases) : case qui porte l'intégrité, nature, intégrité virtuelle
	 * restante, énergie par point, points décidés et déjà rendus.
	 */
	private static final class Cell {
		final long key;
		/** Cellule partagée par plusieurs cases (bloc de plusieurs cases). */
		boolean shared;
		double remaining;
		double energyPerPoint;
		double damage;
		double drained;
		final boolean constructible;
		final boolean present;

		Cell(long key, double integrity, double energyPerPoint) {
			this.key = key;
			this.present = integrity != AIR;
			this.constructible = integrity > 0.0;
			this.remaining = Math.max(0.0, integrity);
			this.energyPerPoint = energyPerPoint;
		}

		boolean destroyed() {
			return constructible && remaining <= DESTROYED;
		}
	}

	/** Énergie en route vers un bloc : somme, direction pondérée par l'énergie, plus petite profondeur. */
	private static final class Wave {
		double energy;
		double dx;
		double dy;
		double dz;
		int depth;

		Wave(int depth) {
			this.depth = depth;
		}

		void add(double e, double x, double y, double z, int d) {
			energy += e;
			dx += e * x;
			dy += e * y;
			dz += e * z;
			depth = Math.min(depth, d);
		}
	}

	private final Settings settings;
	/** Blocs lus pendant l'appel en cours de {@link #run} (relus à l'appel suivant). */
	private final Long2ObjectOpenHashMap<Cell> cells = new Long2ObjectOpenHashMap<>();
	/** Blocs dont les dégâts ont changé depuis le dernier {@link #drainDamage}. */
	private final LongArrayList touched = new LongArrayList();
	private Long2ObjectOpenHashMap<Wave> current = new Long2ObjectOpenHashMap<>();
	private Long2ObjectOpenHashMap<Wave> next = new Long2ObjectOpenHashMap<>();
	/** Clés triées de la couche en cours, et position dans cette couche (null : aucune couche entamée). */
	private long @Nullable [] order;
	private int cursor;
	private int processed;
	private long processedTotal;
	private double seededEnergy;
	private double lostEnergy;
	private double absorbedEnergy;
	private int destroyedCount;

	public CrashPropagation(Settings settings) {
		if (!(settings.attenuation() >= 0.0 && settings.attenuation() <= 1.0) || !(settings.coneShare() >= 0.0 && settings.coneShare() <= 1.0)
			|| !(settings.minEnergy() > 0.0) || settings.maxDepth() < 1) {
			throw new IllegalArgumentException("réglages de propagation invalides : " + settings);
		}
		this.settings = settings;
	}

	/**
	 * Dépose {@code energy} (J) sur le bloc local (x, y, z), direction d'impact {@code (dx, dy, dz)} (normalisée ici ; nulle :
	 * l'énergie est absorbée par ce bloc seul). Pendant une couche entamée, la graine part à la couche suivante.
	 */
	public void seed(int x, int y, int z, double energy, double dx, double dy, double dz) {
		if (!(energy > 0.0) || !Double.isFinite(energy)) {
			return;
		}
		double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
		double nx = length > 0.0 && Double.isFinite(length) ? dx / length : 0.0;
		double ny = length > 0.0 && Double.isFinite(length) ? dy / length : 0.0;
		double nz = length > 0.0 && Double.isFinite(length) ? dz / length : 0.0;
		Long2ObjectOpenHashMap<Wave> target = order == null ? current : next;
		target.computeIfAbsent(BlockPos.asLong(x, y, z), key -> new Wave(Integer.MAX_VALUE)).add(energy, nx, ny, nz, 0);
		seededEnergy += energy;
	}

	/** Abandonne l'énergie encore en route (vaisseau retiré ou illisible). */
	public void abandon() {
		order = null;
		current.clear();
		next.clear();
	}

	/** Vrai s'il ne reste aucune énergie en route. */
	public boolean finished() {
		return order == null && current.isEmpty() && next.isEmpty();
	}

	/**
	 * Avance la propagation d'au plus {@code budget} blocs traités. Renvoie vrai si elle est terminée, faux si le budget est
	 * épuisé (reprendre plus tard avec un nouvel appel).
	 */
	public boolean run(BlockView view, int budget) {
		processed = 0;
		// Blocs relus à chaque appel : les dégâts rendus ont été appliqués entre-temps.
		cells.clear();
		touched.clear();
		while (true) {
			if (order == null) {
				if (current.isEmpty()) {
					if (next.isEmpty()) {
						return true;
					}
					Long2ObjectOpenHashMap<Wave> swap = current;
					current = next;
					next = swap;
				}
				order = current.keySet().toLongArray();
				Arrays.sort(order);
				cursor = 0;
			}
			while (cursor < order.length) {
				if (processed >= budget) {
					return false;
				}
				long key = order[cursor++];
				Wave wave = current.remove(key);
				if (wave != null) {
					process(view, key, wave);
					processed++;
					processedTotal++;
				}
			}
			order = null;
			current.clear();
		}
	}

	private void process(BlockView view, long key, Wave wave) {
		Cell cell = cell(view, key);
		double surplus = wave.energy;
		if (cell.constructible && !cell.destroyed()) {
			double absorbed = Math.min(wave.energy / cell.energyPerPoint, cell.remaining);
			cell.remaining -= absorbed;
			if (cell.damage == 0.0 && absorbed > 0.0) {
				touched.add(cell.key);
			}
			cell.damage += absorbed;
			absorbedEnergy += absorbed * cell.energyPerPoint;
			if (cell.remaining <= DESTROYED) {
				cell.remaining = 0.0;
				destroyedCount++;
			}
			surplus = Math.max(0.0, wave.energy - absorbed * cell.energyPerPoint);
		}
		double transmitted = surplus * settings.attenuation();
		lostEnergy += surplus - transmitted;
		int depth = wave.depth + 1;
		double length = Math.sqrt(wave.dx * wave.dx + wave.dy * wave.dy + wave.dz * wave.dz);
		if (transmitted < settings.minEnergy() || depth > settings.maxDepth() || !(length > 0.0)) {
			lostEnergy += transmitted;
			return;
		}
		spread(view, key, transmitted, wave.dx / length, wave.dy / length, wave.dz / length, depth);
	}

	/** Répartit {@code energy} entre les voisins avant et latéraux présents de {@code key}. */
	private void spread(BlockView view, long key, double energy, double dx, double dy, double dz, int depth) {
		int x = BlockPos.getX(key);
		int y = BlockPos.getY(key);
		int z = BlockPos.getZ(key);
		double[] direction = {dx, dy, dz};
		int main = Math.abs(dx) >= Math.abs(dy) ? (Math.abs(dx) >= Math.abs(dz) ? 0 : 2) : (Math.abs(dy) >= Math.abs(dz) ? 1 : 2);
		long[] targets = new long[7];
		double[] weights = new double[7];
		int count = 0;
		double total = 0.0;
		double forward = 1.0 - settings.coneShare();
		for (int axis = 0; axis < 3; axis++) {
			double component = direction[axis];
			if (component * component < AXIS_EPSILON) {
				continue;
			}
			int step = component > 0.0 ? 1 : -1;
			long neighbor = BlockPos.asLong(x + (axis == 0 ? step : 0), y + (axis == 1 ? step : 0), z + (axis == 2 ? step : 0));
			if (receives(cell(view, neighbor))) {
				targets[count] = neighbor;
				weights[count] = forward * component * component;
				total += weights[count];
				count++;
			}
		}
		double lateral = settings.coneShare() / 4.0;
		if (lateral > 0.0) {
			for (int axis = 0; axis < 3; axis++) {
				if (axis == main) {
					continue;
				}
				for (int step = -1; step <= 1; step += 2) {
					long neighbor = BlockPos.asLong(x + (axis == 0 ? step : 0), y + (axis == 1 ? step : 0), z + (axis == 2 ? step : 0));
					if (receives(cell(view, neighbor))) {
						targets[count] = neighbor;
						weights[count] = lateral;
						total += lateral;
						count++;
					}
				}
			}
		}
		if (!(total > 0.0)) {
			lostEnergy += energy;
			return;
		}
		for (int i = 0; i < count; i++) {
			double share = energy * weights[i] / total;
			next.computeIfAbsent(targets[i], k -> new Wave(Integer.MAX_VALUE)).add(share, dx, dy, dz, depth);
		}
	}

	/**
	 * Un voisin reçoit de l'énergie s'il est présent et n'a pas été détruit par ce choc (sinon c'est un vide, comme l'air) ; une case
	 * d'un bloc de plusieurs cases détruit reste un conduit.
	 */
	private static boolean receives(Cell cell) {
		return cell.present && (!cell.destroyed() || cell.shared);
	}

	private Cell cell(BlockView view, long key) {
		Cell cell = cells.get(key);
		if (cell == null) {
			long owner = view.owner(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key));
			if (owner != key) {
				// Case secondaire : la cellule de sa case principale, lue une fois pour tout le bloc.
				cell = cells.get(owner);
				if (cell == null) {
					cell = read(view, owner);
					cells.put(owner, cell);
				}
				cell.shared = true;
			} else {
				cell = read(view, key);
			}
			cells.put(key, cell);
		}
		return cell;
	}

	private Cell read(BlockView view, long key) {
		int x = BlockPos.getX(key);
		int y = BlockPos.getY(key);
		int z = BlockPos.getZ(key);
		double integrity = view.integrity(x, y, z);
		if (!Double.isFinite(integrity)) {
			integrity = INERT;
		}
		double perPoint = 0.0;
		if (integrity > 0.0) {
			perPoint = view.energyPerPoint(x, y, z);
			if (!(perPoint > 0.0) || !Double.isFinite(perPoint)) {
				perPoint = settings.minEnergy();
			}
		}
		return new Cell(key, integrity, perPoint);
	}

	/**
	 * Rend les dégâts décidés depuis le dernier appel, blocs dans l'ordre croissant des clés : un bloc détruit est rendu
	 * dès qu'il l'est ; un bloc seulement abîmé, quand ses points cumulés atteignent {@code minPoints} (sinon gardés pour
	 * plus tard).
	 */
	public void drainDamage(double minPoints, DamageSink sink) {
		long[] keys = touched.toLongArray();
		touched.clear();
		Arrays.sort(keys);
		for (long key : keys) {
			Cell cell = cells.get(key);
			if (cell == null) {
				continue;
			}
			double fresh = cell.damage - cell.drained;
			if (!(fresh > 0.0)) {
				continue;
			}
			boolean destroyed = cell.destroyed();
			if (!destroyed && cell.damage < minPoints) {
				// Trop peu pour laisser une trace : oublié (un choc suivant repartira de l'état réel du bloc).
				continue;
			}
			cell.drained = cell.damage;
			sink.accept(BlockPos.getX(key), BlockPos.getY(key), BlockPos.getZ(key), fresh, cell.damage, destroyed);
		}
	}

	/** Blocs traités par le dernier {@link #run}. */
	public int processed() {
		return processed;
	}

	/** Blocs traités depuis le début. */
	public long processedTotal() {
		return processedTotal;
	}

	/** Énergie déposée par les graines (J). */
	public double seededEnergy() {
		return seededEnergy;
	}

	/** Énergie perdue (atténuation, bout de structure, arrêt) jusqu'ici (J). */
	public double lostEnergy() {
		return lostEnergy;
	}

	/** Énergie absorbée par les blocs (constructibles et vanilla abîmables) jusqu'ici (J). */
	public double absorbedEnergy() {
		return absorbedEnergy;
	}

	/** Blocs détruits jusqu'ici. */
	public int destroyedCount() {
		return destroyedCount;
	}
}
