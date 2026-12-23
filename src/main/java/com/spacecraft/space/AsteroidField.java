package com.spacecraft.space;

import com.spacecraft.space.AsteroidMaterial.Ore;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;
import org.jspecify.annotations.Nullable;

/**
 * Champ d'astéroïdes d'une tranche de l'espace (P6C_DESIGN, « Répartition des astéroïdes v2 », 2026-10-15, qui remplace §F et
 * D4), procédural et déterministe (même graine, mêmes blocs), en Java pur.
 *
 * <p><b>Processus de groupes modulé</b> (type Neyman-Scott). L'espace est découpé en cellules cubiques de
 * {@value #CELL_SIZE} blocs en (x, <b>Y global</b>, z) : la clé (cx, cy, cz) ne dépend pas de la tranche, le champ est
 * continu sur toute la pile, et chaque tranche ne garde que les astéroïdes dont le centre lui appartient. Une cellule reçoit un
 * nombre de groupes tiré selon une loi de Poisson de moyenne μ·f (μ = {@value #GROUPS_PER_CELL}, plafond
 * {@value #MAX_GROUPS_PER_CELL}), aux positions uniformes dans la cellule, d'un générateur initialisé par le hachage de la
 * graine et de (cx, cy, cz). f est la modulation au centre de la cellule ({@link #density}) : bruit de gradient 3D à deux
 * octaves ({@value #DENSITY_WAVELENGTH} et {@value #DENSITY_DETAIL_WAVELENGTH} blocs de longueur d'onde), lissé dans
 * [{@value #DENSITY_MIN} ; {@value #DENSITY_MAX}] : des régions plus riches et d'autres plus clairsemées, sans vide de plusieurs
 * kilomètres. Densité moyenne ≈ 0,17 groupe par km³ partout (révision du 2026-10-15, demande du joueur : celle qu'avaient les
 * abords de la Terre avec l'ancien halo, retiré ; un groupe voisin à ≈ 0,95 km en moyenne). Un groupe peut déborder de sa
 * cellule jusqu'à {@value #MAX_GROUP_REACH} blocs : une requête consulte
 * les cellules qui recoupent sa boîte élargie d'autant (2 × 2 à l'horizontale et 5 à 6 en hauteur pour un chunk), et écarte un
 * groupe lointain sur son centre et la portée de son type, avant toute construction.
 *
 * <p><b>Un groupe</b> ({@link GroupKind}, tiré par le générateur de la cellule, ses astéroïdes par le sien) : astéroïde seul
 * (≈ 35 %, parfois 1 à 3 débris), petit amas de 2 à 5 (≈ 45 %, 3-4 le plus souvent, à 40-300 blocs les uns des autres), champ
 * de 6 à 12 dans ≈ 400 blocs (≈ 15 %), géant de rayon 100 à 150 (≈ 5 %, satellites éventuels). Le premier astéroïde d'un
 * groupe est rocheux (gisements), sauf un astéroïde seul de glace ; les autres sont de toutes familles. Dans un groupe, les
 * sphères de portée des astéroïdes sont disjointes (placement à essais bornés : un astéroïde qui ne trouve pas sa place est
 * abandonné) ; deux groupes voisins peuvent se recouper (rare) : là où deux astéroïdes se chevauchent, le dernier dans l'ordre
 * canonique l'emporte.
 *
 * <p><b>Filtrage par astéroïde, en coordonnées globales, après tous les tirages</b> (un réglage de marge ne change donc aucun
 * autre astéroïde) : il est gardé si sa sphère de portée est à {@value #SLICE_MARGIN} blocs au moins des bornes de blocs de
 * sa tranche (D5 : aucun bloc dans les bandes de frontière, aucune couture ; un groupe à cheval sur une frontière perd les
 * astéroïdes de la bande), à {@link EarthLayout#ASTEROID_CLEARANCE} + portée au moins de la surface de la Terre (marge
 * globale : elle vaut aussi dans les tranches ±1) et à {@value #START_CLEARANCE} + portée au moins du centre de départ.
 *
 * <p><b>Astéroïdes fixes</b> de départ, en tranche 0 seulement, exemptés du filtrage : un astéroïde rocheux centré en
 * (0, {@value #START_CENTER_Y}, 0) avec des gisements qui affleurent, et un petit astéroïde de glace voisin.
 *
 * <p><b>Anciens mondes</b> : pas de raccord avec le champ d'avant (cellules de 15 km, p = 0,54). Les chunks déjà générés
 * gardent leurs blocs ; un astéroïde qui chevauche la limite d'une zone déjà générée y est tranché à plat, et les LOD de Distant
 * Horizons déjà calculées montrent l'ancien champ tant qu'elles ne sont pas recalculées.
 *
 * <p>Sans état mutable : les cellules sont recalculées à chaque requête (un hachage, deux bruits et un tirage de Poisson par
 * cellule ; la plupart n'ont aucun groupe). Le champ est donc sûr depuis tous les fils de génération, Distant Horizons compris.
 */
public final class AsteroidField {
	// --- Grille et densité --------------------------------------------------------------------------------------------

	/** Côté (blocs) des cellules cubiques de la grille, en (x, Y global, z). */
	public static final int CELL_SIZE = 1024;
	/**
	 * μ : nombre moyen de groupes par cellule pour une modulation f = 1. 0,174 depuis le 2026-10-15 (0,045 avant, avec un halo de
	 * +3,5 autour de la Terre) : avec f moyen ≈ 1,05, ≈ 0,17 groupe par km³ partout, la densité mesurée près de la Terre avant.
	 */
	public static final double GROUPS_PER_CELL = 0.174;
	/** Plafond du tirage de Poisson d'une cellule. */
	public static final int MAX_GROUPS_PER_CELL = 6;
	/** Longueur d'onde (blocs) de l'octave principale du bruit de modulation. */
	public static final double DENSITY_WAVELENGTH = 10_000;
	/** Longueur d'onde (blocs) de l'octave de détail (bords irréguliers des régions). */
	public static final double DENSITY_DETAIL_WAVELENGTH = 4_000;
	/** Bornes du facteur de modulation f (régions clairsemées, régions riches) : ×0,5 à ×1,6 (×0,15 à ×2,5 avant le 2026-10-15). */
	public static final double DENSITY_MIN = 0.5;
	public static final double DENSITY_MAX = 1.6;
	/** Valeurs du bruit (somme pondérée des deux octaves) où f atteint ses bornes ; lissage entre les deux. */
	private static final double DENSITY_NOISE_LOW = -0.22;
	private static final double DENSITY_NOISE_HIGH = 0.22;
	private static final double DETAIL_WEIGHT = 0.3;

	// --- Groupes ------------------------------------------------------------------------------------------------------

	/** R_max : distance maximale entre le centre d'un groupe et l'un de ses blocs, tous types confondus. */
	public static final int MAX_GROUP_REACH = 460;
	/** D5 (M_b) : aucun bloc naturel à moins de cette distance des bords de blocs de la tranche. */
	public static final int SLICE_MARGIN = 256;
	/** Écart minimal (blocs) entre les sphères de portée de deux astéroïdes d'un même groupe. */
	public static final double MIN_SEPARATION = 6;
	/** Essais de placement d'un astéroïde dans son groupe avant de l'abandonner. */
	private static final int PLACEMENT_ATTEMPTS = 10;
	/** Part des astéroïdes rocheux allongés, en « cacahuète » (la moitié pour les membres secondaires d'un amas). */
	private static final double ELONGATED_CHANCE = 0.2;

	/** Astéroïde seul : rayon voulu (petits et moyens surtout), part de glace, portée. */
	public static final double SINGLE_MIN_RADIUS = 12;
	public static final double SINGLE_MAX_RADIUS = 70;
	private static final double SINGLE_ICE_CHANCE = 0.18;
	private static final double SINGLE_REACH = 170;
	/** Débris autour d'un astéroïde seul (une fois sur deux, 1 à 3). */
	private static final double DEBRIS_CHANCE = 0.5;
	private static final int MAX_DEBRIS = 3;
	private static final double DEBRIS_MIN_RADIUS = 3;
	private static final double DEBRIS_MAX_RADIUS = 7;
	private static final double DEBRIS_REACH = 14;

	/** Petit amas : nombre d'astéroïdes (poids de 2, 3, 4 et 5), rayons du premier et des suivants, écarts entre voisins. */
	private static final int[] CLUSTER_SIZE_WEIGHTS = {15, 35, 35, 15};
	public static final int CLUSTER_MIN_SIZE = 2;
	public static final int CLUSTER_MAX_SIZE = CLUSTER_MIN_SIZE + CLUSTER_SIZE_WEIGHTS.length - 1;
	private static final double CLUSTER_FIRST_MIN_RADIUS = 16;
	private static final double CLUSTER_FIRST_MAX_RADIUS = 56;
	private static final double CLUSTER_FIRST_REACH = 140;
	private static final double CLUSTER_MEMBER_MIN_RADIUS = 6;
	private static final double CLUSTER_MEMBER_MAX_RADIUS = 34;
	private static final double CLUSTER_MEMBER_REACH = 90;
	private static final double CLUSTER_MIN_GAP = 20;
	private static final double CLUSTER_GAP_SPREAD = 170;

	/** Champ : 6 à 12 astéroïdes dans une boule de {@value #FIELD_SPREAD} blocs, parfois aplatie ; 1 ou 2 moyens, des petits. */
	public static final int FIELD_MIN_SIZE = 6;
	public static final int FIELD_MAX_SIZE = 12;
	private static final double FIELD_SPREAD = 360;
	private static final double FIELD_MEDIUM_MIN_RADIUS = 14;
	private static final double FIELD_MEDIUM_MAX_RADIUS = 38;
	private static final double FIELD_MEDIUM_REACH = 100;
	private static final double FIELD_SMALL_MIN_RADIUS = 3;
	private static final double FIELD_SMALL_MAX_RADIUS = 18;
	private static final double FIELD_SMALL_REACH = 30;

	/** Géant : rayon voulu, portée, satellites éventuels. */
	public static final double GIANT_MIN_RADIUS = 100;
	public static final double GIANT_MAX_RADIUS = 150;
	private static final double GIANT_REACH = 230;
	private static final double GIANT_SATELLITE_CHANCE = 0.65;
	private static final int GIANT_MAX_SATELLITES = 4;
	private static final double SATELLITE_MIN_RADIUS = 5;
	private static final double SATELLITE_MAX_RADIUS = 25;
	private static final double SATELLITE_REACH = 40;
	private static final double SATELLITE_MIN_GAP = 15;
	private static final double SATELLITE_GAP_SPREAD = 160;

	// --- Départ -------------------------------------------------------------------------------------------------------

	/** Centre de l'astéroïde de départ, tranche 0 (son sommet est vers y = 1115). */
	public static final int START_CENTER_Y = 1100;
	/**
	 * Aucun astéroïde n'approche le centre de départ à moins de cette distance (plus sa portée), en coordonnées globales : une
	 * zone de construction dégagée autour du départ, au-delà de laquelle des groupes peuvent être en vue (1 500 avant la v2, où
	 * cette marge ne rejetait jamais rien).
	 */
	public static final double START_CLEARANCE = 512;
	/**
	 * Hauteur d'où l'on cherche le sol d'arrivée en descendant la colonne (0, 0) : au-dessus de l'astéroïde de départ et de
	 * son compagnon de glace.
	 */
	public static final int ARRIVAL_SCAN_TOP = START_CENTER_Y + 40;
	/** Centre de l'astéroïde de départ (tranche 0, coordonnées globales) : marge du champ, audit de la Terre. */
	public static final double START_X = 0.5;
	public static final double START_Y = START_CENTER_Y + 0.5;
	public static final double START_Z = 0.5;

	// --- Gisements ----------------------------------------------------------------------------------------------------

	/**
	 * Volume (blocs) par gisement de taille de base : avec les grains épars, ≈ 5 % de minerai dans la roche,
	 * contre ≈ 1 % sous terre. Au-delà de {@value #DEPOSIT_SCALE_RADIUS} blocs de rayon, les gisements grossissent
	 * avec l'astéroïde au lieu de se multiplier.
	 */
	private static final double VOLUME_PER_DEPOSIT = 3000;
	private static final double DEPOSIT_SCALE_RADIUS = 16;
	private static final int MAX_DEPOSITS = 16;
	private static final long CELL_SALT = 0xA54FF53A5F1D36F1L;
	private static final long DENSITY_SALT = 0x9B05688C2B3E6C1FL;
	private static final long DETAIL_SALT = 0x1F83D9ABFB41BD6BL;
	private static final long START_SALT = 0x510E527FADE682D1L;

	private final long cellSeed;
	private final long densitySeed;
	private final long detailSeed;
	/** Décalage du bruit de modulation (blocs) : aucun nœud du réseau (où le bruit vaut 0) sur l'origine ni sur ses multiples. */
	private final double noiseOffsetX;
	private final double noiseOffsetY;
	private final double noiseOffsetZ;
	private final int slice;
	private final int minY;
	private final int maxY;
	/** Astéroïdes fixes présents (ceux du départ en tranche 0, aucun ailleurs). */
	private final List<Asteroid> fixed;

	/**
	 * @param seed  graine du champ, commune à toutes les tranches (dérivée de celle du monde)
	 * @param slice indice de la tranche (0 : {@code spacecraft:space}, Terre et départ)
	 * @param minY  plus bas bloc de la tranche
	 * @param maxY  plus haut bloc de la tranche (inclus)
	 */
	public AsteroidField(long seed, int slice, int minY, int maxY) {
		this.cellSeed = AsteroidNoise.mix(seed ^ CELL_SALT);
		this.densitySeed = AsteroidNoise.mix(seed ^ DENSITY_SALT);
		this.detailSeed = AsteroidNoise.mix(seed ^ DETAIL_SALT);
		this.noiseOffsetX = AsteroidNoise.unit(AsteroidNoise.mix(densitySeed + 1)) * DENSITY_WAVELENGTH;
		this.noiseOffsetY = AsteroidNoise.unit(AsteroidNoise.mix(densitySeed + 2)) * DENSITY_WAVELENGTH;
		this.noiseOffsetZ = AsteroidNoise.unit(AsteroidNoise.mix(densitySeed + 3)) * DENSITY_WAVELENGTH;
		this.slice = slice;
		this.minY = minY;
		this.maxY = maxY;
		long startSeed = AsteroidNoise.mix(seed ^ START_SALT);
		this.fixed = slice == 0 ? List.of(startAsteroid(startSeed), iceCompanion(AsteroidNoise.mix(startSeed))) : List.of();
	}

	/** Reçoit les blocs pleins d'un remplissage. */
	@FunctionalInterface
	public interface VoxelSink {
		void accept(int x, int y, int z, int material);
	}

	/** Types de groupe, avec leur part et la distance maximale entre le centre du groupe et l'un de ses blocs. */
	public enum GroupKind {
		/** Un astéroïde (glace une fois sur six environ), une fois sur deux entouré de 1 à 3 débris. */
		SINGLE(0.35, 250),
		/** Petit amas de 2 à 5 astéroïdes, 3-4 le plus souvent, le premier le plus gros. */
		CLUSTER(0.45, 420),
		/** Champ de 6 à 12 astéroïdes, dont un ou deux moyens. */
		FIELD(0.15, 420),
		/** Géant de rayon 100 à 150, satellites éventuels. */
		GIANT(0.05, MAX_GROUP_REACH);

		private static final GroupKind[] VALUES = values();
		/** Part des groupes de ce type. */
		public final double share;
		/** Distance maximale entre le centre du groupe et l'un de ses blocs (≤ {@link #MAX_GROUP_REACH}). */
		public final int maxReach;

		GroupKind(double share, int maxReach) {
			this.share = share;
			this.maxReach = maxReach;
		}

		/** Type tiré selon les parts ({@code roll} uniforme dans [0, 1)). */
		static GroupKind pick(double roll) {
			double target = roll;
			for (GroupKind kind : VALUES) {
				target -= kind.share;
				if (target < 0) {
					return kind;
				}
			}
			return VALUES[VALUES.length - 1];
		}
	}

	/**
	 * Groupe d'astéroïdes vu depuis une tranche.
	 *
	 * @param cellX   cellule (x, Y global, z) qui l'a tiré, et son rang dans la cellule
	 * @param centerX centre du groupe (repère local de la tranche), celui de son premier astéroïde
	 * @param radius  distance maximale entre le centre et l'un des blocs de ses astéroïdes tirés (gardés ou non)
	 * @param drawn   nombre d'astéroïdes tirés, avant le filtrage (frontières, Terre, départ)
	 * @param members astéroïdes gardés dans cette tranche, dans l'ordre des tirages (ordre de remplissage) ; jamais vide
	 */
	public record Group(int cellX, int cellY, int cellZ, int index, GroupKind kind, int slice, double centerX, double centerY, double centerZ,
		double radius, int drawn, List<Asteroid> members) {
		/** Y global du centre. */
		public double globalY() {
			return SpaceSlices.toGlobalY(slice, centerY);
		}

		/** Distance entre le centre du groupe et un point du repère de sa tranche. */
		public double distanceTo(double x, double y, double z) {
			double dx = centerX - x;
			double dy = centerY - y;
			double dz = centerZ - z;
			return Math.sqrt(dx * dx + dy * dy + dz * dz);
		}

		/** Astéroïde gardé de plus grand rayon. */
		public Asteroid largest() {
			return members.stream().max(Comparator.comparingDouble(Asteroid::radius)).orElseThrow();
		}
	}

	/** Tirage brut d'un groupe dans sa cellule : position (Y global), type et graine de ses astéroïdes. */
	private record Seed(int cellX, int cellY, int cellZ, int index, GroupKind kind, double x, double globalY, double z, long seed) {
	}

	/** Indice de la tranche du champ. */
	public int slice() {
		return slice;
	}

	public int minY() {
		return minY;
	}

	public int maxY() {
		return maxY;
	}

	/** Cellule d'une coordonnée de bloc (x, z, ou Y global entier). */
	public static int cellOf(int coordinate) {
		return Math.floorDiv(coordinate, CELL_SIZE);
	}

	/** Cellule d'un Y global (ou de toute coordonnée réelle). */
	public static int cellOf(double coordinate) {
		return (int) Math.floor(coordinate / CELL_SIZE);
	}

	/** Astéroïdes fixes de la zone de départ ; le premier est celui d'arrivée. Vide hors de la tranche 0. */
	public List<Asteroid> startAsteroids() {
		return fixed;
	}

	// --- Densité ------------------------------------------------------------------------------------------------------

	/**
	 * Modulation f au point (x, Y global, z), dans [{@value #DENSITY_MIN} ; {@value #DENSITY_MAX}] : deux octaves de bruit de
	 * gradient, lissées entre deux seuils. La même dans toutes les tranches (coordonnées globales) ; aucun surplus local (le halo
	 * de la Terre est retiré depuis le 2026-10-15).
	 */
	public double density(double x, double globalY, double z) {
		double main = AsteroidNoise.gradient(densitySeed, (x + noiseOffsetX) / DENSITY_WAVELENGTH, (globalY + noiseOffsetY) / DENSITY_WAVELENGTH,
			(z + noiseOffsetZ) / DENSITY_WAVELENGTH);
		double detail = AsteroidNoise.gradient(detailSeed, (x - noiseOffsetZ) / DENSITY_DETAIL_WAVELENGTH,
			(globalY - noiseOffsetX) / DENSITY_DETAIL_WAVELENGTH, (z - noiseOffsetY) / DENSITY_DETAIL_WAVELENGTH);
		double noise = (1.0 - DETAIL_WEIGHT) * main + DETAIL_WEIGHT * detail;
		double t = Math.clamp((noise - DENSITY_NOISE_LOW) / (DENSITY_NOISE_HIGH - DENSITY_NOISE_LOW), 0.0, 1.0);
		return DENSITY_MIN + (DENSITY_MAX - DENSITY_MIN) * t * t * (3.0 - 2.0 * t);
	}

	/** Moyenne du tirage de Poisson de la cellule : μ·f au centre de la cellule. */
	public double meanGroups(int cellX, int cellY, int cellZ) {
		double half = CELL_SIZE / 2.0;
		return GROUPS_PER_CELL * density((double) cellX * CELL_SIZE + half, (double) cellY * CELL_SIZE + half, (double) cellZ * CELL_SIZE + half);
	}

	/** Nombre de tirages {@code u} uniformes dans [0, 1) → loi de Poisson de moyenne {@code mean}, plafonnée (inverse de la répartition). */
	static int poisson(double u, double mean) {
		double probability = Math.exp(-mean);
		double cumulative = probability;
		int count = 0;
		while (u >= cumulative && count < MAX_GROUPS_PER_CELL) {
			count++;
			probability *= mean / count;
			cumulative += probability;
		}
		return count;
	}

	/**
	 * Tirages bruts de la cellule, dans un ordre fixe : nombre de groupes, puis pour chacun position (x, Y global, z), type et
	 * graine. Rien n'est construit ; la plupart des cellules s'arrêtent au premier tirage (aucun groupe).
	 */
	private List<Seed> seeds(int cellX, int cellY, int cellZ) {
		SplittableRandom random = new SplittableRandom(AsteroidNoise.hash(cellSeed, cellX, cellY, cellZ));
		int count = poisson(random.nextDouble(), meanGroups(cellX, cellY, cellZ));
		if (count == 0) {
			return List.of();
		}
		List<Seed> seeds = new ArrayList<>(count);
		for (int index = 0; index < count; index++) {
			double x = (cellX + random.nextDouble()) * CELL_SIZE;
			double globalY = (cellY + random.nextDouble()) * CELL_SIZE;
			double z = (cellZ + random.nextDouble()) * CELL_SIZE;
			GroupKind kind = GroupKind.pick(random.nextDouble());
			seeds.add(new Seed(cellX, cellY, cellZ, index, kind, x, globalY, z, random.nextLong()));
		}
		return seeds;
	}

	/** Nombre de groupes tirés dans la cellule, avant toute construction ni filtrage (tests : loi de Poisson). */
	int drawnGroups(int cellX, int cellY, int cellZ) {
		return seeds(cellX, cellY, cellZ).size();
	}

	// --- Groupes ------------------------------------------------------------------------------------------------------

	/** Groupes de la cellule (cx, cy, cz) (cy en Y global) qui ont au moins un astéroïde dans cette tranche, après le filtrage. */
	public List<Group> groups(int cellX, int cellY, int cellZ) {
		return groups(cellX, cellY, cellZ, true);
	}

	/** Groupes de la cellule sans les rejets de la Terre et du départ (bandes de frontière appliquées) : tests des marges. */
	List<Group> candidates(int cellX, int cellY, int cellZ) {
		return groups(cellX, cellY, cellZ, false);
	}

	private List<Group> groups(int cellX, int cellY, int cellZ, boolean rejections) {
		List<Group> result = new ArrayList<>();
		for (Seed seed : seeds(cellX, cellY, cellZ)) {
			Group group = build(seed, rejections);
			if (group != null) {
				result.add(group);
			}
		}
		return result;
	}

	/**
	 * Groupes de cette tranche dont le centre est à moins de {@code distance} du point (repère local), du plus proche au plus
	 * lointain (F3, tests, captures).
	 */
	public List<Group> groupsNear(double x, double localY, double z, double distance) {
		double globalY = SpaceSlices.toGlobalY(slice, localY);
		List<Group> result = new ArrayList<>();
		for (int cellX = cellOf(x - distance); cellX <= cellOf(x + distance); cellX++) {
			for (int cellY = cellOf(globalY - distance); cellY <= cellOf(globalY + distance); cellY++) {
				for (int cellZ = cellOf(z - distance); cellZ <= cellOf(z + distance); cellZ++) {
					for (Seed seed : seeds(cellX, cellY, cellZ)) {
						double dx = seed.x() - x;
						double dy = seed.globalY() - globalY;
						double dz = seed.z() - z;
						if (dx * dx + dy * dy + dz * dz > distance * distance) {
							continue;
						}
						Group group = build(seed, true);
						if (group != null) {
							result.add(group);
						}
					}
				}
			}
		}
		result.sort(Comparator.comparingDouble(group -> group.distanceTo(x, localY, z)));
		return result;
	}

	/**
	 * Un astéroïde centré en (x, y local, z) de portée {@code radius} dans la tranche {@code slice} est-il hors des marges de la
	 * Terre et du départ ? Les distances sont prises en coordonnées globales.
	 */
	public static boolean clearOfEarthAndStart(int slice, double x, double localY, double z, double radius) {
		double globalY = SpaceSlices.toGlobalY(slice, localY);
		if (EarthMapping.distanceToSurface(EarthLayout.DEFAULT, x, globalY, z) < EarthLayout.ASTEROID_CLEARANCE + radius) {
			return false;
		}
		double dx = x - START_X;
		double dy = globalY - START_Y;
		double dz = z - START_Z;
		double clearance = START_CLEARANCE + radius;
		return dx * dx + dy * dy + dz * dz >= clearance * clearance;
	}

	/**
	 * Construit le groupe d'un tirage vu depuis cette tranche : astéroïdes tirés par le générateur du groupe, puis gardés un à
	 * un (sphère de portée hors des bandes de frontière, et, si {@code rejections}, hors des marges de la Terre et du départ).
	 * Null si aucun n'est gardé.
	 */
	private @Nullable Group build(Seed seed, boolean rejections) {
		List<Draft> drafts = compose(seed.kind(), new SplittableRandom(seed.seed()));
		double centerY = SpaceSlices.toLocalY(slice, seed.globalY());
		double low = minY + SLICE_MARGIN;
		double high = maxY + 1.0 - SLICE_MARGIN;
		double radius = 0.0;
		List<Asteroid> members = new ArrayList<>(drafts.size());
		for (Draft draft : drafts) {
			radius = Math.max(radius, Math.sqrt(draft.dx * draft.dx + draft.dy * draft.dy + draft.dz * draft.dz) + draft.reach);
			double x = seed.x() + draft.dx;
			double y = centerY + draft.dy;
			double z = seed.z() + draft.dz;
			if (y - draft.reach < low || y + draft.reach >= high) {
				continue;
			}
			if (rejections && !clearOfEarthAndStart(slice, x, y, z, draft.reach)) {
				continue;
			}
			members.add(draft.build(seed.x(), centerY, seed.z()));
		}
		if (members.isEmpty()) {
			return null;
		}
		return new Group(seed.cellX(), seed.cellY(), seed.cellZ(), seed.index(), seed.kind(), slice, seed.x(), centerY, seed.z(), radius,
			drafts.size(), List.copyOf(members));
	}

	// --- Requêtes de blocs --------------------------------------------------------------------------------------------

	/**
	 * Nombre de cellules consultées par une requête sur la boîte donnée (bornes incluses) : celles qui recoupent la boîte,
	 * ramenée en y à la hauteur permise de la tranche, élargie de {@value #MAX_GROUP_REACH} blocs (0 si la boîte est dans une
	 * bande de frontière). Coût et tests.
	 */
	public int cellsConsulted(int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
		int low = Math.max(fromY, minY + SLICE_MARGIN);
		int high = Math.min(toY, maxY - SLICE_MARGIN);
		if (low > high) {
			return 0;
		}
		int columns = (cellOf(toX + MAX_GROUP_REACH) - cellOf(fromX - MAX_GROUP_REACH) + 1)
			* (cellOf(toZ + MAX_GROUP_REACH) - cellOf(fromZ - MAX_GROUP_REACH) + 1);
		return columns * (cellOf(SpaceSlices.toGlobalY(slice, high + 1) + MAX_GROUP_REACH) - cellOf(SpaceSlices.toGlobalY(slice, low) - MAX_GROUP_REACH) + 1);
	}

	/**
	 * Astéroïdes dont la boîte englobante coupe la boîte donnée (bornes incluses), dans un ordre canonique : fixes, puis
	 * cellules par x, Y global puis z croissants, groupes dans l'ordre de leur cellule, astéroïdes de chaque groupe dans leur
	 * ordre. Là où deux astéroïdes se chevauchent, le dernier l'emporte. Un groupe dont le centre est à plus de la portée de son
	 * type de la boîte est écarté avant d'être construit.
	 */
	public List<Asteroid> intersecting(int fromX, int fromY, int fromZ, int toX, int toY, int toZ) {
		List<Asteroid> result = new ArrayList<>();
		for (Asteroid asteroid : fixed) {
			if (asteroid.intersects(fromX, fromY, fromZ, toX, toY, toZ)) {
				result.add(asteroid);
			}
		}
		int low = Math.max(fromY, minY + SLICE_MARGIN);
		int high = Math.min(toY, maxY - SLICE_MARGIN);
		if (low > high) {
			// La boîte est entièrement dans une bande de frontière (ou hors de la tranche) : aucun astéroïde n'y entre.
			return result;
		}
		double globalLow = SpaceSlices.toGlobalY(slice, low);
		double globalHigh = SpaceSlices.toGlobalY(slice, high + 1);
		int cellY0 = cellOf(globalLow - MAX_GROUP_REACH);
		int cellY1 = cellOf(globalHigh + MAX_GROUP_REACH);
		for (int cellX = cellOf(fromX - MAX_GROUP_REACH); cellX <= cellOf(toX + MAX_GROUP_REACH); cellX++) {
			for (int cellY = cellY0; cellY <= cellY1; cellY++) {
				for (int cellZ = cellOf(fromZ - MAX_GROUP_REACH); cellZ <= cellOf(toZ + MAX_GROUP_REACH); cellZ++) {
					for (Seed seed : seeds(cellX, cellY, cellZ)) {
						int reach = seed.kind().maxReach;
						if (seed.x() + reach < fromX || seed.x() - reach > toX + 1 || seed.z() + reach < fromZ || seed.z() - reach > toZ + 1
							|| seed.globalY() + reach < globalLow || seed.globalY() - reach > globalHigh) {
							continue;
						}
						Group group = build(seed, true);
						if (group == null) {
							continue;
						}
						for (Asteroid asteroid : group.members()) {
							if (asteroid.intersects(fromX, fromY, fromZ, toX, toY, toZ)) {
								result.add(asteroid);
							}
						}
					}
				}
			}
		}
		return result;
	}

	/**
	 * Passe chaque bloc plein de la boîte [fromX, toX] × [fromY, toY] × [fromZ, toZ] au {@code sink},
	 * astéroïde par astéroïde dans l'ordre canonique, y croissant à l'intérieur de chacun. Un bloc partagé
	 * par deux astéroïdes est livré deux fois : le dernier matériau livré est celui de {@link #sample}.
	 */
	public void fill(int fromX, int fromZ, int toX, int toZ, int fromY, int toY, VoxelSink sink) {
		int y0 = Math.max(fromY, minY);
		int y1 = Math.min(toY, maxY);
		if (y0 > y1) {
			return;
		}
		for (Asteroid asteroid : intersecting(fromX, y0, fromZ, toX, y1, toZ)) {
			int ax0 = Math.max(fromX, asteroid.minX());
			int ax1 = Math.min(toX, asteroid.maxX());
			int az0 = Math.max(fromZ, asteroid.minZ());
			int az1 = Math.min(toZ, asteroid.maxZ());
			int ay1 = Math.min(y1, asteroid.maxY());
			for (int y = Math.max(y0, asteroid.minY()); y <= ay1; y++) {
				for (int x = ax0; x <= ax1; x++) {
					for (int z = az0; z <= az1; z++) {
						int material = asteroid.material(x, y, z);
						if (material != AsteroidMaterial.EMPTY) {
							sink.accept(x, y, z, material);
						}
					}
				}
			}
		}
	}

	/** Matériau d'un bloc, {@link AsteroidMaterial#EMPTY} dans le vide. */
	public int sample(int x, int y, int z) {
		if (y < minY || y > maxY) {
			return AsteroidMaterial.EMPTY;
		}
		int result = AsteroidMaterial.EMPTY;
		for (Asteroid asteroid : intersecting(x, y, z, x, y, z)) {
			int material = asteroid.material(x, y, z);
			if (material != AsteroidMaterial.EMPTY) {
				result = material;
			}
		}
		return result;
	}

	/** Plus haut bloc plein de la colonne (x, z), ou {@link Integer#MIN_VALUE} si elle est vide. */
	public int topSolidY(int x, int z) {
		return topSolidY(x, z, minY, maxY);
	}

	/** Plus haut bloc plein de la colonne (x, z) entre {@code fromY} et {@code toY} inclus, ou {@link Integer#MIN_VALUE}. */
	public int topSolidY(int x, int z, int fromY, int toY) {
		int low = Math.max(fromY, minY);
		int high = Math.min(toY, maxY);
		int best = Integer.MIN_VALUE;
		if (low > high) {
			return best;
		}
		for (Asteroid asteroid : intersecting(x, low, z, x, high, z)) {
			int bottom = Math.max(low, asteroid.minY());
			for (int y = Math.min(high, asteroid.maxY()); y >= bottom && y > best; y--) {
				if (asteroid.material(x, y, z) != AsteroidMaterial.EMPTY) {
					best = y;
					break;
				}
			}
		}
		return best;
	}

	// --- Composition d'un groupe --------------------------------------------------------------------------------------

	/**
	 * Astéroïdes d'un groupe, centres relatifs à celui du groupe (le premier au centre), tirés dans un ordre fixe par le
	 * générateur du groupe. Toute portée est bornée par celle du type ({@link GroupKind#maxReach}).
	 */
	private static List<Draft> compose(GroupKind kind, SplittableRandom random) {
		List<Draft> drafts = new ArrayList<>(FIELD_MAX_SIZE);
		switch (kind) {
			case SINGLE -> single(random, drafts);
			case CLUSTER -> cluster(random, drafts);
			case FIELD -> field(random, drafts);
			case GIANT -> giant(random, drafts);
		}
		return drafts;
	}

	/** Astéroïde seul (rocheux, ou de glace une fois sur six environ), une fois sur deux 1 à 3 débris à quelques dizaines de blocs. */
	private static void single(SplittableRandom random, List<Draft> drafts) {
		boolean ice = random.nextDouble() < SINGLE_ICE_CHANCE;
		AsteroidKind family = ice ? AsteroidKind.ICE : AsteroidKind.pickRock(random.nextDouble());
		Draft main = draft(random, family, SINGLE_MIN_RADIUS + (SINGLE_MAX_RADIUS - SINGLE_MIN_RADIUS) * Math.pow(random.nextDouble(), 1.7),
			!ice && random.nextDouble() < ELONGATED_CHANCE, SINGLE_REACH);
		drafts.add(main);
		if (random.nextDouble() < DEBRIS_CHANCE) {
			int count = 1 + random.nextInt(MAX_DEBRIS);
			for (int i = 0; i < count; i++) {
				Draft debris = draft(random, AsteroidKind.pick(random.nextDouble()),
					DEBRIS_MIN_RADIUS + (DEBRIS_MAX_RADIUS - DEBRIS_MIN_RADIUS) * random.nextDouble(), false, DEBRIS_REACH);
				attach(random, drafts, main, debris, 4, 50, GroupKind.SINGLE.maxReach);
			}
		}
	}

	/**
	 * Petit amas : 2 à 5 astéroïdes (3-4 le plus souvent), le premier rocheux et le plus gros ; chaque suivant est accroché à un
	 * astéroïde déjà placé, tiré au hasard, à 20-190 blocs de sa sphère de portée (soit 40 à 300 blocs entre centres voisins).
	 */
	private static void cluster(SplittableRandom random, List<Draft> drafts) {
		int count = clusterSize(random.nextDouble());
		drafts.add(draft(random, AsteroidKind.pickRock(random.nextDouble()),
			CLUSTER_FIRST_MIN_RADIUS + (CLUSTER_FIRST_MAX_RADIUS - CLUSTER_FIRST_MIN_RADIUS) * Math.pow(random.nextDouble(), 1.3),
			random.nextDouble() < ELONGATED_CHANCE, CLUSTER_FIRST_REACH));
		for (int i = 1; i < count; i++) {
			Draft member = draft(random, AsteroidKind.pick(random.nextDouble()),
				CLUSTER_MEMBER_MIN_RADIUS + (CLUSTER_MEMBER_MAX_RADIUS - CLUSTER_MEMBER_MIN_RADIUS) * Math.pow(random.nextDouble(), 1.4),
				random.nextDouble() < ELONGATED_CHANCE / 2, CLUSTER_MEMBER_REACH);
			Draft anchor = drafts.get(random.nextInt(drafts.size()));
			attach(random, drafts, anchor, member, CLUSTER_MIN_GAP, CLUSTER_GAP_SPREAD, GroupKind.CLUSTER.maxReach);
		}
	}

	/** Taille d'un petit amas selon les poids {@link #CLUSTER_SIZE_WEIGHTS} ({@code roll} uniforme dans [0, 1)). */
	private static int clusterSize(double roll) {
		int total = 0;
		for (int weight : CLUSTER_SIZE_WEIGHTS) {
			total += weight;
		}
		double target = roll * total;
		for (int i = 0; i < CLUSTER_SIZE_WEIGHTS.length; i++) {
			target -= CLUSTER_SIZE_WEIGHTS[i];
			if (target < 0) {
				return CLUSTER_MIN_SIZE + i;
			}
		}
		return CLUSTER_MAX_SIZE;
	}

	/**
	 * Champ : 6 à 12 astéroïdes, les un ou deux premiers moyens et rocheux (le premier au centre), les autres petits, de toutes
	 * familles, uniformes dans une boule de {@value #FIELD_SPREAD} blocs écrasée le long d'un axe au hasard (facteur 0,4 à 1 :
	 * parfois un disque, parfois une boule).
	 */
	private static void field(SplittableRandom random, List<Draft> drafts) {
		int count = FIELD_MIN_SIZE + random.nextInt(FIELD_MAX_SIZE - FIELD_MIN_SIZE + 1);
		int mediums = 1 + random.nextInt(2);
		double[] axis = new double[3];
		unitVector(random, axis, 0, 1.0);
		double squash = 0.4 + 0.6 * random.nextDouble();
		double[] point = new double[3];
		for (int i = 0; i < count; i++) {
			Draft member = i < mediums
				? draft(random, AsteroidKind.pickRock(random.nextDouble()),
					FIELD_MEDIUM_MIN_RADIUS + (FIELD_MEDIUM_MAX_RADIUS - FIELD_MEDIUM_MIN_RADIUS) * random.nextDouble(),
					random.nextDouble() < ELONGATED_CHANCE, FIELD_MEDIUM_REACH)
				: draft(random, AsteroidKind.pick(random.nextDouble()),
					FIELD_SMALL_MIN_RADIUS + (FIELD_SMALL_MAX_RADIUS - FIELD_SMALL_MIN_RADIUS) * Math.pow(random.nextDouble(), 1.6), false,
					FIELD_SMALL_REACH);
			if (i == 0) {
				drafts.add(member);
				continue;
			}
			for (int attempt = 0; attempt < PLACEMENT_ATTEMPTS; attempt++) {
				unitVector(random, point, 0, FIELD_SPREAD * Math.cbrt(random.nextDouble()));
				double along = (squash - 1.0) * (point[0] * axis[0] + point[1] * axis[1] + point[2] * axis[2]);
				double x = point[0] + along * axis[0];
				double y = point[1] + along * axis[1];
				double z = point[2] + along * axis[2];
				if (fits(drafts, x, y, z, member.reach, GroupKind.FIELD.maxReach)) {
					drafts.add(member.offset(x, y, z));
					break;
				}
			}
		}
	}

	/** Géant rocheux (rayon 100 à 150, jamais allongé), deux fois sur trois 1 à 4 satellites à 15-175 blocs de sa portée. */
	private static void giant(SplittableRandom random, List<Draft> drafts) {
		Draft giant = draft(random, AsteroidKind.pickRock(random.nextDouble()),
			GIANT_MIN_RADIUS + (GIANT_MAX_RADIUS - GIANT_MIN_RADIUS) * random.nextDouble(), false, GIANT_REACH);
		drafts.add(giant);
		if (random.nextDouble() < GIANT_SATELLITE_CHANCE) {
			int count = 1 + random.nextInt(GIANT_MAX_SATELLITES);
			for (int i = 0; i < count; i++) {
				Draft satellite = draft(random, AsteroidKind.pick(random.nextDouble()),
					SATELLITE_MIN_RADIUS + (SATELLITE_MAX_RADIUS - SATELLITE_MIN_RADIUS) * Math.pow(random.nextDouble(), 1.3), false, SATELLITE_REACH);
				attach(random, drafts, giant, satellite, SATELLITE_MIN_GAP, SATELLITE_GAP_SPREAD, GroupKind.GIANT.maxReach);
			}
		}
	}

	/**
	 * Place {@code member} près de {@code anchor} (déjà placé) : centre à portée(anchor) + portée(member) + écart, écart dans
	 * [gap ; gap + spread] (plus souvent petit), direction uniforme ; essai refusé s'il recoupe un astéroïde du groupe ou sort de
	 * la portée du groupe. Abandonné après {@value #PLACEMENT_ATTEMPTS} essais.
	 */
	private static void attach(SplittableRandom random, List<Draft> drafts, Draft anchor, Draft member, double gap, double spread, double maxReach) {
		double[] direction = new double[3];
		for (int attempt = 0; attempt < PLACEMENT_ATTEMPTS; attempt++) {
			double distance = anchor.reach + member.reach + gap + spread * Math.pow(random.nextDouble(), 1.3);
			unitVector(random, direction, 0, distance);
			double x = anchor.dx + direction[0];
			double y = anchor.dy + direction[1];
			double z = anchor.dz + direction[2];
			if (fits(drafts, x, y, z, member.reach, maxReach)) {
				drafts.add(member.offset(x, y, z));
				return;
			}
		}
	}

	/**
	 * Une sphère de portée {@code reach} centrée en (x, y, z) (relatif au groupe) tient dans la portée du groupe et reste à
	 * {@value #MIN_SEPARATION} blocs au moins de celles des astéroïdes déjà placés.
	 */
	private static boolean fits(List<Draft> drafts, double x, double y, double z, double reach, double maxReach) {
		if (Math.sqrt(x * x + y * y + z * z) + reach > maxReach) {
			return false;
		}
		for (Draft other : drafts) {
			double dx = x - other.dx;
			double dy = y - other.dy;
			double dz = z - other.dz;
			double clearance = reach + other.reach + MIN_SEPARATION;
			if (dx * dx + dy * dy + dz * dz < clearance * clearance) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Tirages d'un astéroïde (forme, orientation, gisements, cratères), centre relatif à celui du groupe : il n'est construit
	 * que s'il est gardé dans la tranche.
	 *
	 * @param reach distance maximale entre son centre et l'un de ses blocs, relief compris
	 */
	private record Draft(double dx, double dy, double dz, double radius, double axisX, double axisY, double axisZ, double yaw,
		double pitch, double roll, double roughness, AsteroidKind kind, long noiseSeed, double[] deposits, Ore[] depositOres,
		double[] craters, double reach) {
		Draft offset(double x, double y, double z) {
			return new Draft(x, y, z, radius, axisX, axisY, axisZ, yaw, pitch, roll, roughness, kind, noiseSeed, deposits, depositOres,
				craters, reach);
		}

		Asteroid build(double centerX, double centerY, double centerZ) {
			return new Asteroid(centerX + dx, centerY + dy, centerZ + dz, radius, axisX, axisY, axisZ, yaw, pitch, roll, roughness, kind,
				noiseSeed, deposits, depositOres, craters);
		}
	}

	/** Tire un astéroïde de rayon voulu {@code wanted}, plafonné pour que relief compris aucun bloc ne dépasse {@code maxReach}. */
	private static Draft draft(SplittableRandom random, AsteroidKind kind, double wanted, boolean elongated, double maxReach) {
		double axisX;
		double axisY;
		double axisZ;
		if (elongated) {
			axisX = 1.45 + 0.6 * random.nextDouble();
			axisY = 0.75 + 0.15 * random.nextDouble();
			axisZ = 0.75 + 0.15 * random.nextDouble();
		} else {
			axisX = 0.85 + 0.3 * random.nextDouble();
			axisY = 0.85 + 0.3 * random.nextDouble();
			axisZ = 0.85 + 0.3 * random.nextDouble();
		}
		double maxAxis = Math.max(axisX, Math.max(axisY, axisZ));
		// (r·(1+f) + 1)·axe ≤ portée maximale.
		double radius = Math.min(wanted, (maxReach / maxAxis - 1.0) / (1.0 + kind.roughness));
		double roughness = radius * kind.roughness + 1.0;
		double yaw = random.nextDouble() * Math.PI * 2;
		double pitch = random.nextDouble() * Math.PI * 2;
		double roll = random.nextDouble() * Math.PI * 2;
		long noiseSeed = random.nextLong();

		double[] deposits = new double[0];
		Ore[] depositOres = new Ore[0];
		if (kind.hasOres()) {
			double volume = 4.0 / 3.0 * Math.PI * radius * radius * radius * axisX * axisY * axisZ;
			double scale = Math.max(1.0, radius / DEPOSIT_SCALE_RADIUS);
			int count = Math.clamp((int) (volume / (VOLUME_PER_DEPOSIT * scale * scale * scale) + random.nextDouble()), 1, MAX_DEPOSITS);
			deposits = new double[count * 4];
			depositOres = new Ore[count];
			for (int i = 0; i < count; i++) {
				double distance = radius * (0.2 + 0.75 * random.nextDouble());
				unitVector(random, deposits, i * 4, distance);
				deposits[i * 4 + 3] = Math.min((1.6 + 2.6 * random.nextDouble()) * scale, radius * 0.45);
				depositOres[i] = kind.pickOre(random.nextDouble());
			}
		}
		double[] craters = new double[0];
		if (radius >= 10) {
			int count = random.nextInt(radius >= 40 ? 6 : 4);
			craters = new double[count * 4];
			for (int i = 0; i < count; i++) {
				unitVector(random, craters, i * 4, radius * (1.0 + 0.12 * random.nextDouble()));
				craters[i * 4 + 3] = radius * (0.22 + 0.18 * random.nextDouble());
			}
		}
		double reach = (radius + roughness) * maxAxis;
		return new Draft(0.0, 0.0, 0.0, radius, axisX, axisY, axisZ, yaw, pitch, roll, roughness, kind, noiseSeed, deposits, depositOres,
			craters, reach);
	}

	/** Écrit dans {@code out[offset..offset+2]} un vecteur de direction uniforme et de norme {@code length}. */
	private static void unitVector(SplittableRandom random, double[] out, int offset, double length) {
		double z = random.nextDouble() * 2 - 1;
		double angle = random.nextDouble() * Math.PI * 2;
		double horizontal = Math.sqrt(1 - z * z);
		out[offset] = horizontal * Math.cos(angle) * length;
		out[offset + 1] = horizontal * Math.sin(angle) * length;
		out[offset + 2] = z * length;
	}

	// --- Départ (tranche 0) ------------------------------------------------------------------------------------------

	/**
	 * Astéroïde d'arrivée : roche commune un peu aplatie (dessus large et praticable), sans cratère, centré
	 * sous l'origine. Trois gisements affleurent sur le dessus (nickel, fer, silicium) et trois sont dans la
	 * masse (cobalt, magnésium, argent). Positions données en décalages monde, converties en repère normalisé.
	 */
	private static Asteroid startAsteroid(long noiseSeed) {
		double axisX = 1.15;
		double axisY = 0.85;
		double axisZ = 1.0;
		double[][] deposits = {
			{5.3, 14.3, 4.2, 3.2},
			{-6.4, 13.8, -5.3, 3.0},
			{1.1, 13.2, -9.5, 2.8},
			{0, 0, 0, 4.0},
			{6, -4, -3, 3.0},
			{-5, -7, 6, 2.5}
		};
		Ore[] ores = {Ore.NICKEL, Ore.IRON, Ore.SILICON, Ore.COBALT, Ore.MAGNESIUM, Ore.SILVER};
		double[] normalized = new double[deposits.length * 4];
		for (int i = 0; i < deposits.length; i++) {
			normalized[i * 4] = deposits[i][0] / axisX;
			normalized[i * 4 + 1] = deposits[i][1] / axisY;
			normalized[i * 4 + 2] = deposits[i][2] / axisZ;
			normalized[i * 4 + 3] = deposits[i][3];
		}
		return new Asteroid(START_X, START_Y, START_Z, 18, axisX, axisY, axisZ, 0, 0, 0, 2.8, AsteroidKind.STONE, noiseSeed,
			normalized, ores, new double[0]);
	}

	/** Petit astéroïde de glace visible depuis l'arrivée, vers l'est, défini relativement à celui de départ. */
	private static Asteroid iceCompanion(long noiseSeed) {
		return new Asteroid(START_X + 38.0, START_Y + 22.0, START_Z - 26.0, 8, 1.15, 0.9, 1.0, 0.6, 0.3, 0, 2.0, AsteroidKind.ICE, noiseSeed,
			new double[0], new Ore[0], new double[0]);
	}
}
