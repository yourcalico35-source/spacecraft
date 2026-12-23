package com.spacecraft.ship.thrust.sound;

import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.Arrays;
import java.util.List;

/**
 * Choix des vaisseaux audibles et budget des boucles (THRUSTER_SOUNDS_DESIGN §4.6), logique pure, sans allocation dans le cas courant
 * (candidats mutables réutilisés, tampons du {@link Result} agrandis seulement si les plafonds grandissent).
 * <ol>
 *   <li>Candidats : les vaisseaux qui ont au moins une voix audible ou une instance vivante ; leur distance est la plus petite sur ces
 *       voix ({@link Candidate#minDistance}).</li>
 *   <li>Rang : les vaisseaux d'appartenance d'abord, par distance ; puis les étrangers, par distance ×
 *       {@value ThrusterSoundTuning#SELECTED_DISTANCE_FACTOR} s'ils étaient retenus au tick précédent, par distance sinon (à égalité,
 *       le plus petit identifiant). On garde les {@code maxShips} premiers.</li>
 *   <li>Budget : {@code maxLoops} instances de boucle ; une voix d'appartenance en compte
 *       {@value ThrusterSoundTuning#OWN_LOOP_COST}, une étrangère {@value ThrusterSoundTuning#FOREIGN_LOOP_COST}. Seules les voix
 *       audibles des vaisseaux retenus sont allouées, celles d'appartenance d'abord, puis par niveau perçu décroissant ; une voix qui
 *       ne tient pas est sautée et l'on continue avec les suivantes.</li>
 * </ol>
 * Une voix non allouée vise 0, puis sa boucle est relâchée (§4.4) : c'est l'affaire du moteur client.
 */
public final class AudibleSelection {
	private AudibleSelection() {
	}

	/**
	 * Un vaisseau candidat, mutable et réutilisable : entrées posées par {@link #reset} et {@link #voice}, sorties écrites par
	 * {@link AudibleSelection#select} ({@link #selected}, {@link #allocated}).
	 */
	public static final class Candidate {
		private int ship;
		private boolean own;
		private final double[] level = new double[ThrusterAcoustics.VOICES];
		private final double[] distance = new double[ThrusterAcoustics.VOICES];
		private final boolean[] alive = new boolean[ThrusterAcoustics.VOICES];
		private boolean selected;
		private final boolean[] allocated = new boolean[ThrusterAcoustics.VOICES];

		public Candidate() {
			reset(0, false);
		}

		/** Réinitialise pour le vaisseau {@code ship} (identifiant d'entité) : aucune voix, ni sélection ni allocation. Renvoie ce candidat. */
		public Candidate reset(int ship, boolean own) {
			this.ship = ship;
			this.own = own;
			Arrays.fill(level, 0.0);
			Arrays.fill(distance, Double.POSITIVE_INFINITY);
			Arrays.fill(alive, false);
			clearOutputs();
			return this;
		}

		/**
		 * Pose la voix {@code v} ({@link ThrusterAcoustics#voice}) : niveau perçu visé ({@link ThrusterSoundLaws#level}, avec les
		 * poids de l'air), vraie distance à l'auditeur (blocs) et présence d'une instance de boucle vivante. Renvoie ce candidat.
		 */
		public Candidate voice(int v, double level, double distance, boolean alive) {
			this.level[v] = level > 0.0 ? level : 0.0;
			this.distance[v] = distance >= 0.0 ? distance : Double.POSITIVE_INFINITY;
			this.alive[v] = alive;
			return this;
		}

		public int ship() {
			return ship;
		}

		/** Vrai pour un vaisseau d'appartenance (§4.5). */
		public boolean own() {
			return own;
		}

		public double level(int v) {
			return level[v];
		}

		public double distance(int v) {
			return distance[v];
		}

		public boolean alive(int v) {
			return alive[v];
		}

		/** Vrai si la voix {@code v} est audible ({@link ThrusterSoundLaws#audible}). */
		public boolean audible(int v) {
			return ThrusterSoundLaws.audible(level[v]);
		}

		/** Vrai si le vaisseau est candidat : une voix audible ou une instance vivante. */
		public boolean eligible() {
			for (int v = 0; v < ThrusterAcoustics.VOICES; v++) {
				if (alive[v] || audible(v)) {
					return true;
				}
			}
			return false;
		}

		/** Plus petite distance sur les voix audibles ou vivantes (blocs) ; +∞ s'il n'y en a pas. */
		public double minDistance() {
			double min = Double.POSITIVE_INFINITY;
			for (int v = 0; v < ThrusterAcoustics.VOICES; v++) {
				if (alive[v] || audible(v)) {
					min = Math.min(min, distance[v]);
				}
			}
			return min;
		}

		/** Sortie : vrai si le vaisseau est retenu parmi les audibles à ce tick. */
		public boolean selected() {
			return selected;
		}

		/** Sortie : vrai si la voix {@code v} a reçu ses instances de boucle à ce tick. */
		public boolean allocated(int v) {
			return allocated[v];
		}

		private void clearOutputs() {
			selected = false;
			Arrays.fill(allocated, false);
		}
	}

	/** Résultat de {@link AudibleSelection#select}, réutilisable : vaisseaux retenus par rang et instances allouées. */
	public static final class Result {
		private int[] ships = new int[ThrusterSoundTuning.MAX_SHIPS];
		private int count;
		private int loops;
		// Tampons : candidats retenus (indices dans la liste), puis voix à allouer (candidat retenu, voix, rang).
		private int[] order = new int[ThrusterSoundTuning.MAX_SHIPS];
		private int[] voiceShip = new int[ThrusterSoundTuning.MAX_SHIPS * ThrusterAcoustics.VOICES];
		private int[] voiceIndex = new int[ThrusterSoundTuning.MAX_SHIPS * ThrusterAcoustics.VOICES];

		/** Vaisseaux retenus. */
		public int size() {
			return count;
		}

		/** Identifiant du vaisseau retenu de rang {@code i}, dans [0, {@link #size}). */
		public int ship(int i) {
			if (i < 0 || i >= count) {
				throw new IndexOutOfBoundsException(i);
			}
			return ships[i];
		}

		/** Vrai si le vaisseau {@code ship} est retenu. */
		public boolean contains(int ship) {
			for (int i = 0; i < count; i++) {
				if (ships[i] == ship) {
					return true;
				}
			}
			return false;
		}

		/** Instances de boucle allouées (au plus {@code maxLoops}). */
		public int loops() {
			return loops;
		}

		/** Vide {@code dest}, puis y met les vaisseaux retenus : l'ensemble {@code previous} du tick suivant. */
		public void copyTo(IntSet dest) {
			dest.clear();
			for (int i = 0; i < count; i++) {
				dest.add(ships[i]);
			}
		}

		private void ensure(int maxShips) {
			if (order.length < maxShips) {
				ships = new int[maxShips];
				order = new int[maxShips];
				voiceShip = new int[maxShips * ThrusterAcoustics.VOICES];
				voiceIndex = new int[maxShips * ThrusterAcoustics.VOICES];
			}
		}
	}

	/**
	 * Choisit les vaisseaux audibles et alloue les boucles (voir la classe). {@code candidates} : un candidat par vaisseau qui a des
	 * propulseurs, parcouru par indice ; leurs sorties ({@link Candidate#selected}, {@link Candidate#allocated}) sont réécrites.
	 * {@code previous} : identifiants retenus au tick précédent (hystérésis), lu seulement. {@code maxShips}, {@code maxLoops} ≥ 0 :
	 * d'ordinaire {@link ThrusterSoundTuning#MAX_SHIPS} et {@link ThrusterSoundTuning#MAX_LOOPS}. Écrit le résultat dans {@code out}
	 * et le renvoie.
	 */
	public static Result select(List<Candidate> candidates, IntSet previous, int maxShips, int maxLoops, Result out) {
		int n = candidates.size();
		for (int i = 0; i < n; i++) {
			candidates.get(i).clearOutputs();
		}
		out.ensure(maxShips);
		// 1 et 2 : les maxShips meilleurs, par sélections successives (n × maxShips comparaisons, sans tri ni allocation).
		int count = 0;
		while (count < maxShips) {
			int best = -1;
			double bestKey = 0.0;
			for (int i = 0; i < n; i++) {
				Candidate c = candidates.get(i);
				if (c.selected || !c.eligible()) {
					continue;
				}
				double key = rankKey(c, previous);
				if (best < 0 || ranksBefore(c, key, candidates.get(best), bestKey)) {
					best = i;
					bestKey = key;
				}
			}
			if (best < 0) {
				break;
			}
			Candidate chosen = candidates.get(best);
			chosen.selected = true;
			out.order[count] = best;
			out.ships[count] = chosen.ship;
			count++;
		}
		out.count = count;
		// 3 : voix audibles des retenus, appartenance d'abord puis niveau décroissant (tri par insertion : 24 voix au plus d'ordinaire).
		int voices = 0;
		for (int s = 0; s < count; s++) {
			Candidate c = candidates.get(out.order[s]);
			for (int v = 0; v < ThrusterAcoustics.VOICES; v++) {
				if (!c.audible(v)) {
					continue;
				}
				int at = voices++;
				while (at > 0 && allocatesBefore(c, v, candidates.get(out.order[out.voiceShip[at - 1]]), out.voiceIndex[at - 1])) {
					out.voiceShip[at] = out.voiceShip[at - 1];
					out.voiceIndex[at] = out.voiceIndex[at - 1];
					at--;
				}
				out.voiceShip[at] = s;
				out.voiceIndex[at] = v;
			}
		}
		int loops = 0;
		for (int i = 0; i < voices; i++) {
			Candidate c = candidates.get(out.order[out.voiceShip[i]]);
			int cost = c.own ? ThrusterSoundTuning.OWN_LOOP_COST : ThrusterSoundTuning.FOREIGN_LOOP_COST;
			if (loops + cost <= maxLoops) {
				c.allocated[out.voiceIndex[i]] = true;
				loops += cost;
			}
		}
		out.loops = loops;
		return out;
	}

	/** Clé de rang : distance, réduite pour un étranger déjà retenu. */
	private static double rankKey(Candidate c, IntSet previous) {
		double d = c.minDistance();
		return !c.own && previous.contains(c.ship) ? d * ThrusterSoundTuning.SELECTED_DISTANCE_FACTOR : d;
	}

	private static boolean ranksBefore(Candidate a, double keyA, Candidate b, double keyB) {
		if (a.own != b.own) {
			return a.own;
		}
		if (keyA != keyB) {
			return keyA < keyB;
		}
		return a.ship < b.ship;
	}

	/** Vrai si la voix {@code va} de {@code a} passe strictement avant la voix {@code vb} de {@code b} (tri stable sinon). */
	private static boolean allocatesBefore(Candidate a, int va, Candidate b, int vb) {
		if (a.own != b.own) {
			return a.own;
		}
		return a.level[va] > b.level[vb];
	}
}
