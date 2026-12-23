package com.spacecraft.space.slice;

import com.spacecraft.SpaceCraft;
import java.util.OptionalInt;

/**
 * Tranches de l'espace (P6C_DESIGN §A, §E, décisions D1 et D1b) : dimensions empilées verticalement au pas
 * {@value #PITCH}, la tranche 0 étant {@code spacecraft:space} (Terre et astéroïde de départ), les autres
 * {@code spacecraft:space_up<n>} au-dessus et {@code spacecraft:space_down<n>} au-dessous.
 *
 * <p>Partie pure : constantes, indice ↔ nom de clé, conversions Y local ↔ global, tranche propriétaire d'un Y global.
 * Java pur, sans état, sans autre classe Minecraft que {@code Vec3} (contrôlé par {@code SliceMappingTest}). L'indice d'une
 * dimension, la plage des tranches présentes, leurs niveaux et la surcharge de test sont dans {@link SpaceSliceLevels}.
 *
 * <ul>
 *   <li>Y global = y local + {@value #PITCH}·n ; la tranche n possède les Y globaux
 *       {@code [PITCH·n − HALF_PITCH ; PITCH·n + HALF_PITCH)}.</li>
 *   <li>Blocs de chaque tranche sur {@code [BLOCK_MIN_Y ; BLOCK_MAX_Y]} (D1b) : 96 blocs sans bloc autour de chaque
 *       frontière, le point d'arrivée d'un passage est hors de la hauteur de construction.</li>
 *   <li>Passage ({@link SliceMapping}) quand l'y local dépasse ±{@value #THRESHOLD}, arrivée à ∓{@value #ARRIVAL_Y} :
 *       bande morte de {@value #DEAD_BAND} blocs, plus le délai {@code OrbitSettings#transitCooldownTicks}.</li>
 *   <li>Boucle verticale ({@link Range}) : au-dessus de la tranche la plus haute vient la plus basse, et inversement ; le Y
 *       global saute alors de {@link Range#loopHeight()}.</li>
 * </ul>
 */
public final class SpaceSlices {
	/** Pas vertical entre deux tranches (blocs) : écart de Y global entre leurs origines. */
	public static final int PITCH = 4064;
	/** Frontière de propriété : la tranche possède les y locaux de {@code −HALF_PITCH} (inclus) à {@code HALF_PITCH} (exclu). */
	public static final int HALF_PITCH = PITCH / 2;
	/** Plus bas bloc d'une tranche (D1b, multiple de 16) : {@code min_y} du type de dimension. */
	public static final int BLOCK_MIN_Y = -1984;
	/** Hauteur de construction d'une tranche (D1b, multiple de 16) : {@code height} du type de dimension. */
	public static final int BLOCK_HEIGHT = 3968;
	/** Plus haut bloc d'une tranche (inclus). */
	public static final int BLOCK_MAX_Y = BLOCK_MIN_Y + BLOCK_HEIGHT - 1;
	/** Seuil de passage (y local, comparaison stricte) : vers le haut au-dessus de +seuil, vers le bas sous −seuil. */
	public static final int THRESHOLD = 2048;
	/** Y local d'arrivée d'un passage, au signe près ({@code THRESHOLD − PITCH} en montant) : 2016. */
	public static final int ARRIVAL_Y = PITCH - THRESHOLD;
	/** Distance à parcourir en sens inverse, depuis l'arrivée, avant un passage de retour : 32 blocs. */
	public static final int DEAD_BAND = 2 * THRESHOLD - PITCH;
	/** Tranches de part et d'autre de la tranche 0 générées par le datagen (D1 : 7, soit 15 tranches). */
	public static final int SLICES_PER_SIDE = 7;
	/** Plage par défaut, celle du datagen : −7 à +7. */
	public static final Range DEFAULT_RANGE = new Range(-SLICES_PER_SIDE, SLICES_PER_SIDE);

	/** Espace de noms des clés de tranche. */
	public static final String NAMESPACE = SpaceCraft.MOD_ID;
	/** Chemin de la tranche 0 (clé historique, conservée : dossiers, registres et GPS restent valides). */
	public static final String BASE_PATH = "space";
	public static final String UP_PREFIX = BASE_PATH + "_up";
	public static final String DOWN_PREFIX = BASE_PATH + "_down";

	private SpaceSlices() {
	}

	/**
	 * Plage contiguë d'indices de tranches présentes, {@code lowest ≤ 0 ≤ highest}, refermée en <b>boucle verticale</b>
	 * (P6C_DESIGN, « Boucle verticale ») : au-dessus de la plus haute vient la plus basse, au-dessous de la plus basse la plus
	 * haute. Le passage par la boucle est, en coordonnées locales, un passage ordinaire ; seuls l'indice et le Y global changent
	 * (le Y global saute de {@link #loopHeight()}). Il faut au moins deux tranches ({@link #loops()}) : une pile d'une seule
	 * tranche serait sa propre voisine, elle reste sans passage. Seule source du voisinage : passages, fantômes et GPS s'en
	 * servent tous, avec le nombre de tranches présentes (correspondance de test comprise).
	 */
	public record Range(int lowest, int highest) {
		public Range {
			if (lowest > 0 || highest < 0) {
				throw new IllegalArgumentException("La plage de tranches doit contenir la tranche 0 : [" + lowest + " ; " + highest + "]");
			}
		}

		public boolean contains(int slice) {
			return slice >= lowest && slice <= highest;
		}

		/** Nombre de tranches. */
		public int count() {
			return highest - lowest + 1;
		}

		/** La pile se referme en boucle : au moins deux tranches, chacune a une voisine au-dessus et une au-dessous. */
		public boolean loops() {
			return highest > lowest;
		}

		/** La tranche existe et a des voisines, au-dessus et au-dessous (boucle comprise) : ses deux seuils ont un passage. */
		public boolean hasNeighbours(int slice) {
			return contains(slice) && loops();
		}

		/**
		 * Voisine de la tranche {@code slice} dans le sens {@code step} (+1 au-dessus, −1 au-dessous), boucle comprise :
		 * au-dessus de la plus haute, la plus basse ; au-dessous de la plus basse, la plus haute.
		 *
		 * @throws IllegalArgumentException si la tranche n'a pas de voisine ({@link #hasNeighbours} faux) ou si {@code step}
		 *                                  n'est pas ±1
		 */
		public int neighbour(int slice, int step) {
			if (!hasNeighbours(slice) || (step != 1 && step != -1)) {
				throw new IllegalArgumentException("Pas de voisine " + step + " pour la tranche " + slice + " dans " + this);
			}
			return lowest + Math.floorMod(slice - lowest + step, count());
		}

		/**
		 * Le passage d'un pas depuis {@code slice} dans le sens {@code step} traverse la boucle (plus haute → plus basse, ou
		 * l'inverse). Outil de test et de diagnostic : le jeu passe par {@link #neighbour} et {@link #wrap}.
		 */
		public boolean crossesLoop(int slice, int step) {
			return hasNeighbours(slice) && (step > 0 ? slice == highest : slice == lowest);
		}

		/** Les deux tranches présentes sont distinctes et voisines (boucle comprise). */
		public boolean adjacent(int a, int b) {
			return a != b && contains(b) && hasNeighbours(a) && (neighbour(a, 1) == b || neighbour(a, -1) == b);
		}

		/**
		 * Côté où se trouve la voisine {@code to} vue de la tranche {@code from} : +1 au-dessus, −1 au-dessous, 0 si ce sont la
		 * même tranche ou si elles ne sont pas voisines. Avec deux tranches, l'autre est des deux côtés : c'est alors la frontière
		 * dont est proche le point de {@code from} au y local {@code localY} qui décide (y ≥ 0 : la frontière haute). Un fantôme
		 * est toujours dans la bande d'une frontière de sa tranche (R_g ≤ 512 ≪ 2 032) : son y local suffit.
		 */
		public int sideOf(int from, int to, double localY) {
			if (!adjacent(from, to)) {
				return 0;
			}
			boolean above = neighbour(from, 1) == to;
			boolean below = neighbour(from, -1) == to;
			if (above && below) {
				return localY >= 0.0 ? 1 : -1;
			}
			return above ? 1 : -1;
		}

		/**
		 * Y local dans la tranche voisine {@code to} d'un point au y local {@code localY} de la tranche {@code from} (fantômes,
		 * relais) : {@code y − côté·PITCH} ({@link #sideOf}), boucle comprise ; inchangé dans la même tranche (ou si elles ne
		 * sont pas voisines). Pour deux tranches voisines dans la pile, c'est {@link SpaceSlices#convertY}.
		 */
		public double toNeighbourY(int from, int to, double localY) {
			return localY - sideOf(from, to, localY) * (double) PITCH;
		}

		/** Hauteur de la boucle (blocs) : {@code count·PITCH}, 60 960 pour 15 tranches ; saut du Y global au passage de la boucle. */
		public double loopHeight() {
			return (double) PITCH * count();
		}

		/**
		 * Écart vertical global ({@code Y global visé − Y global de l'observateur}) ramené au chemin le plus court à travers la
		 * boucle, dans {@code [−loopHeight/2 ; loopHeight/2)} ({@code [−30 480 ; 30 480)} pour 15 tranches) ; inchangé sans
		 * boucle. NaN reste NaN.
		 */
		public double shortestGap(double gap) {
			if (!loops()) {
				return gap;
			}
			double period = loopHeight();
			return gap - period * Math.floor((gap + period / 2.0) / period);
		}

		/**
		 * Indice ramené dans la plage modulo le nombre de tranches : un point au-delà de la pile y revient par la boucle (saut
		 * direct d'une entité restée loin dans l'ancien vide, {@code SliceMapping#steps}).
		 */
		public int wrap(long slice) {
			return lowest + (int) Math.floorMod(slice - lowest, (long) count());
		}
	}

	// --- Indice ↔ nom de clé -----------------------------------------------------------------------------------------

	/** Chemin de la clé de la tranche (espace de noms {@link #NAMESPACE}) : {@code space}, {@code space_up3}, {@code space_down7}. */
	public static String path(int slice) {
		if (slice == 0) {
			return BASE_PATH;
		}
		return slice > 0 ? UP_PREFIX + slice : DOWN_PREFIX + -(long) slice;
	}

	/** Nom complet de la clé de la tranche : {@code spacecraft:space_up3}. */
	public static String keyName(int slice) {
		return NAMESPACE + ":" + path(slice);
	}

	/**
	 * Indice de la tranche d'une clé, d'après son nom ; vide si la clé n'est pas un nom canonique de tranche ({@code
	 * space_up0}, {@code space_up03}, {@code space_up+1} ou un autre espace de noms sont refusés). Ne dit rien de la présence
	 * de la tranche dans le registre.
	 */
	public static OptionalInt indexOf(String namespace, String path) {
		return NAMESPACE.equals(namespace) ? indexOfPath(path) : OptionalInt.empty();
	}

	/** {@link #indexOf} sans l'espace de noms (supposé {@link #NAMESPACE}). */
	public static OptionalInt indexOfPath(String path) {
		if (BASE_PATH.equals(path)) {
			return OptionalInt.of(0);
		}
		if (path.startsWith(UP_PREFIX)) {
			long n = parseCanonical(path.substring(UP_PREFIX.length()));
			return n >= 1 && n <= Integer.MAX_VALUE ? OptionalInt.of((int) n) : OptionalInt.empty();
		}
		if (path.startsWith(DOWN_PREFIX)) {
			long n = parseCanonical(path.substring(DOWN_PREFIX.length()));
			return n >= 1 && -n >= Integer.MIN_VALUE ? OptionalInt.of((int) -n) : OptionalInt.empty();
		}
		return OptionalInt.empty();
	}

	/** Entier décimal positif sans signe ni zéro de tête (au plus 10 chiffres), ou −1. */
	private static long parseCanonical(String digits) {
		int length = digits.length();
		if (length == 0 || length > 10 || digits.charAt(0) == '0') {
			return -1;
		}
		long value = 0;
		for (int i = 0; i < length; i++) {
			char c = digits.charAt(i);
			if (c < '0' || c > '9') {
				return -1;
			}
			value = value * 10 + (c - '0');
		}
		return value;
	}

	// --- Repères ------------------------------------------------------------------------------------------------------

	/** Y global d'un y local de la tranche {@code slice}. */
	public static double toGlobalY(int slice, double localY) {
		return localY + (double) PITCH * slice;
	}

	/** Y local dans la tranche {@code slice} d'un Y global. */
	public static double toLocalY(int slice, double globalY) {
		return globalY - (double) PITCH * slice;
	}

	/**
	 * Y local dans la tranche {@code to} d'un y local de la tranche {@code from}, par le Y global continu ({@code y − PITCH·Δn}),
	 * <b>sans la boucle</b> : juste pour deux tranches voisines dans la pile. À travers la boucle (−7 et +7) ou avec deux tranches,
	 * voisines des deux côtés, il faut {@link Range#toNeighbourY} (fantômes) ou {@link Range#shortestGap} (GPS).
	 */
	public static double convertY(int from, int to, double localY) {
		return localY + (double) PITCH * (from - to);
	}

	/**
	 * Tranche qui possède le Y global, sans tenir compte de la plage ({@link Range#wrap} pour les tranches présentes) :
	 * {@code floor((Y + HALF_PITCH) / PITCH)}, corrigé pour que l'intervalle demi-ouvert soit exact aux frontières (la somme
	 * s'arrondit : {@code nextDown(2032) + 2032 = 4064}). NaN donne 0.
	 */
	public static int ownerOf(double globalY) {
		long slice = (long) Math.floor((globalY + HALF_PITCH) / PITCH);
		if (globalY < (double) PITCH * slice - HALF_PITCH) {
			slice--;
		} else if (globalY >= (double) PITCH * slice + HALF_PITCH) {
			slice++;
		}
		return Math.clamp(slice, Integer.MIN_VALUE, Integer.MAX_VALUE);
	}

	/** L'y local est dans la hauteur de construction d'une tranche. */
	public static boolean isInBlockRange(double localY) {
		return localY >= BLOCK_MIN_Y && localY < BLOCK_MAX_Y + 1;
	}
}
