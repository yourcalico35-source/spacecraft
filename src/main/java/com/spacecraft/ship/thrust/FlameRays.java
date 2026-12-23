package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.block.ship.ThrusterVisual;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Zone d'une flamme et ses rayons (THRUSTER_DAMAGE_DESIGN §3.2), logique pure : aucune lecture du jeu, les cases sont classées par un
 * échantillonneur injecté ({@link Sampler}), un par repère ({@link Frame}).
 *
 * <ul>
 *   <li><b>Départ</b> : rayons parallèles à l'axe {@code A} de la bouche, partant du plan de la face avant de l'empreinte, à
 *       {@code s0 = nozzle.z / 16} de l'origine {@code O} (fond de bouche), plus {@value #EPSILON} : le propulseur ne se touche jamais
 *       lui-même ;</li>
 *   <li><b>faisceau</b> ({@link Beam}) : rayon central seul si le rayon maximal de la zone {@code ρmax <} {@value #SINGLE_RAY_RADIUS} ;
 *       sinon un anneau de {@value #INNER_RING_RAYS} rayons à {@code 0,6·ρmax}, sur les diagonales ({@link #INNER_RING_PHASE}) ; si
 *       {@code ρmax ≥} {@value #OUTER_RING_RADIUS}, un second anneau à {@code 0,95·ρmax} de {@code max(6, ⌈2π·0,95ρmax / 0,8⌉)}
 *       rayons ; décalages dans la base ({@code U}, {@code A × U}) ;</li>
 *   <li><b>longueur</b> : le rayon {@code k} vit sur {@code [s0, min(L·t_k, portée)]}, {@code t_k} le plus grand {@code t} tel que
 *       {@code zoneRadius(t) ≥ δ_k} (précalculé par anneau : il ne dépend ni de {@code L} ni de la famille), la portée valant la zone
 *       dangereuse {@code s0 + D'} côté serveur (D19) et {@code L} pour l'occultation dessinée ; un rayon de longueur {@code ≤ s0} est
 *       sauté ;</li>
 *   <li><b>parcours</b> de cases (Amanatides-Woo) dans chaque repère, du plus proche au plus lointain, jusqu'au premier
 *       {@link Sample#HIT} ou {@link Sample#STOP} ; un rayon qui longe une frontière de cases (pas nul sur un axe, coordonnée entière
 *       sur cet axe à {@value #BOUNDARY} près) lit les deux colonnes voisines ; distance d'un arrêt : entrée dans la case pour un
 *       {@code STOP}, point de contact de la forme pour un {@code HIT} quand l'échantillonneur le donne ({@link Segment#hitAt}),
 *       sinon entrée dans la case ; l'arrêt le plus proche sur l'ensemble des repères gagne (à égalité, à {@link #tie} près, un
 *       {@code STOP} l'emporte sur un {@code HIT}) ; seules les cases {@link Sample#BURN} situées avant lui, plus le {@code HIT},
 *       sont rendues ; un repère n'est parcouru que jusqu'au meilleur arrêt déjà trouvé ;</li>
 *   <li><b>rendu</b> ({@link Result}) : cases touchées dédoublonnées par bloc propriétaire ({@link Sampler#owner}) et par repère, à la
 *       plus petite distance (la plus forte chaleur) ; longueur libre {@code F} = maximum, sur les rayons, de leur arrêt ou de leur bout
 *       (la portée s'il n'y a aucun arrêt) ; un résultat {@linkplain Result#freeLengthOnly() réduit à F} (occultation de la flamme
 *       dessinée, lot F) ne garde aucun bloc et saute les rayons qui ne peuvent plus allonger {@code F} ;</li>
 *   <li><b>entités</b> ({@link #contact}) : segment {@code O + A·[s0, min(D, F)]} contre la boîte, ou distance au point de l'axe au plus
 *       le rayon de la zone (profil de la flamme visible, {@code t = s / L}).</li>
 * </ul>
 * Les entités n'arrêtent pas les rayons.
 */
public final class FlameRays {
	/** Classement d'une case par un échantillonneur. */
	public enum Sample {
		/** Air : pas de dégât, le rayon continue. */
		EMPTY,
		/** Bloc sans forme de collision ni fluide, non immunisé (herbe haute, fleurs, torches) : dégât, le rayon continue. */
		BURN,
		/** Forme de collision touchée par le segment, non immunisée : dégât, le rayon s'arrête. */
		HIT,
		/** Fluide sans collision, bloc immunisé, chunk non chargé : pas de dégât, le rayon s'arrête. */
		STOP
	}

	/** Lecteur des cases d'un repère : la seule porte vers le jeu. */
	@FunctionalInterface
	public interface Sampler {
		/**
		 * Classe la case {@code (x, y, z)} du repère, traversée par le rayon {@code segment} (segment entier du rayon, dans ce repère :
		 * de quoi appeler {@code shape.clip(segment.from(), segment.to(), pos)}). Pour un {@link Sample#HIT}, l'échantillonneur peut
		 * donner le point de contact de la forme ({@link Segment#hitAt}) : l'arrêt est alors compté à ce point, pas à l'entrée dans la
		 * case.
		 */
		Sample classify(int x, int y, int z, Segment segment);

		/**
		 * Bloc propriétaire de la case (position {@link BlockPos#asLong}) : un bloc à empreinte est touché une seule fois par bouche.
		 * Appelé juste après un {@link #classify} de la même case qui a rendu {@link Sample#BURN} ou {@link Sample#HIT} (jamais pour un
		 * résultat {@link Result#freeLengthOnly}). Par défaut, la case elle-même.
		 */
		default long owner(int x, int y, int z) {
			return BlockPos.asLong(x, y, z);
		}
	}

	/** Passage du repère local du vaisseau porteur (celui des ancres) au repère d'un échantillonneur. Doit être rigide. */
	@FunctionalInterface
	public interface Transform {
		Transform IDENTITY = (x, y, z, dest) -> dest.set(x, y, z);

		Vector3d apply(double x, double y, double z, Vector3d dest);
	}

	/**
	 * Segment entier d'un rayon dans le repère d'un échantillonneur, réutilisé d'un rayon à l'autre : extrémités lues en nombres, ou
	 * en {@link Vec3} créés à la première demande seulement (une case d'air n'alloue rien). Ne pas le garder au-delà de l'appel.
	 */
	public static final class Segment {
		private double x0;
		private double y0;
		private double z0;
		private double x1;
		private double y1;
		private double z1;
		private @Nullable Vec3 from;
		private @Nullable Vec3 to;
		/** Part du segment au point de contact donné par l'échantillonneur ({@link #hitAt}), ou {@code NaN}. */
		private double hit = Double.NaN;

		void set(double x0, double y0, double z0, double x1, double y1, double z1) {
			this.x0 = x0;
			this.y0 = y0;
			this.z0 = z0;
			this.x1 = x1;
			this.y1 = y1;
			this.z1 = z1;
			from = null;
			to = null;
			hit = Double.NaN;
		}

		public double x0() {
			return x0;
		}

		public double y0() {
			return y0;
		}

		public double z0() {
			return z0;
		}

		public double x1() {
			return x1;
		}

		public double y1() {
			return y1;
		}

		public double z1() {
			return z1;
		}

		/** Début du segment (créé à la première demande). */
		public Vec3 from() {
			if (from == null) {
				from = new Vec3(x0, y0, z0);
			}
			return from;
		}

		/** Bout du segment (créé à la première demande). */
		public Vec3 to() {
			if (to == null) {
				to = new Vec3(x1, y1, z1);
			}
			return to;
		}

		/**
		 * Point de contact de la forme touchée ({@code shape.clip}) pour la case en cours de classement, à donner avec un
		 * {@link Sample#HIT} : l'arrêt et la chaleur sont comptés à ce point (projeté sur le segment, borné à ses extrémités).
		 */
		public void hitAt(Vec3 point) {
			hitAt(point.x, point.y, point.z);
		}

		/** {@link #hitAt(Vec3)} sans {@link Vec3} : point de contact {@code (x, y, z)} dans le repère de l'échantillonneur. */
		public void hitAt(double x, double y, double z) {
			double dx = x1 - x0;
			double dy = y1 - y0;
			double dz = z1 - z0;
			double lengthSquared = dx * dx + dy * dy + dz * dz;
			if (lengthSquared > 0.0 && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
				hit = Math.clamp(((x - x0) * dx + (y - y0) * dy + (z - z0) * dz) / lengthSquared, 0.0, 1.0);
			}
		}

		double takeHit() {
			double value = hit;
			hit = Double.NaN;
			return value;
		}
	}

	/** Un repère parcouru : son passage depuis le repère local du porteur et son échantillonneur. */
	public record Frame(Transform transform, Sampler sampler) {
		/** Repère local du porteur lui-même (cases alignées sur les axes). */
		public static Frame local(Sampler sampler) {
			return new Frame(Transform.IDENTITY, sampler);
		}
	}

	/**
	 * Bloc touché : indice du repère dans la liste passée à {@link #trace}, position du bloc propriétaire ({@link BlockPos#asLong}),
	 * distance {@code d} au fond de bouche (chaleur : {@link ThrusterFlame#heat}) : entrée du rayon dans la case la plus proche, ou
	 * point de contact de la forme pour un {@code HIT} dont l'échantillonneur l'a donné ({@link Segment#hitAt}).
	 */
	public record Touch(int frame, long pos, double distance) {
	}

	/** Recul du départ des rayons au-delà de la face avant (blocs). */
	public static final double EPSILON = 1.0e-4;
	/**
	 * Écart relatif de distance en deçà duquel deux arrêts de repères différents sont à égalité (bruit d'arrondi des passages de
	 * repère, proportionnel aux coordonnées) : à égalité, un {@code STOP} l'emporte sur un {@code HIT}, et un {@code BURN} au niveau
	 * de l'arrêt est écarté. Voir {@link #tie}.
	 */
	public static final double TIE = 1.0e-9;
	/**
	 * Écart (blocs) en deçà duquel la composante d'un rayon sur un axe est nulle et une coordonnée tombe sur une frontière de cases
	 * (bruit d'arrondi des passages de repère presque alignés) : le rayon longe alors la frontière et lit les deux colonnes voisines.
	 */
	public static final double BOUNDARY = 1.0e-9;
	/** En dessous de ce rayon de zone maximal (blocs), le rayon central suffit. */
	public static final double SINGLE_RAY_RADIUS = 0.25;
	/** À partir de ce rayon de zone maximal (blocs), un second anneau s'ajoute. */
	public static final double OUTER_RING_RADIUS = 0.5;
	/** Décalage du premier anneau, en part de {@code ρmax}. */
	public static final double INNER_RING = 0.6;
	/** Décalage du second anneau, en part de {@code ρmax}. */
	public static final double OUTER_RING = 0.95;
	public static final int INNER_RING_RAYS = 4;
	public static final int MIN_OUTER_RING_RAYS = 6;
	/** Écart visé entre deux rayons du second anneau (blocs). */
	public static final double OUTER_RING_SPACING = 0.8;
	/**
	 * Déphasage du premier anneau, en pas angulaire : ses rayons sont sur les diagonales de la base ({@code U}, {@code A × U}), entre
	 * les cases que le rayon central couvre déjà dans un repère aligné. Ainsi, une case dont le centre est dans la zone est visitée même
	 * là où le second anneau s'est éteint (gros hydrogène), quel que soit le décalage de la grille, et une flamme centrée sur un coin de
	 * case (grand atmosphérique) touche ses quatre cases.
	 */
	public static final double INNER_RING_PHASE = 0.5;
	/** {@code t_k} du rayon central : toute la flamme. */
	public static final double CENTRAL_FRACTION = 1.0;
	/** {@code t_k} du premier anneau : plus grand {@code t} où la zone est au moins {@code 0,6·ρmax} large (environ 0,605). */
	public static final double INNER_RING_FRACTION = lengthFraction(INNER_RING);
	/** {@code t_k} du second anneau : plus grand {@code t} où la zone est au moins {@code 0,95·ρmax} large (environ 0,151). */
	public static final double OUTER_RING_FRACTION = lengthFraction(OUTER_RING);

	private FlameRays() {
	}

	/** Tolérance d'égalité (blocs) entre deux arrêts autour de la distance {@code distance} : {@link #TIE} relatif, au moins {@link #TIE}. */
	public static double tie(double distance) {
		return TIE * Math.max(1.0, Math.abs(distance));
	}

	/** Profondeur {@code s0} (blocs) de la face avant devant le fond de bouche : {@code nozzle.z / 16}. */
	public static double start(ThrusterVisual.Nozzle nozzle) {
		return nozzle.z() / 16.0;
	}

	/**
	 * Plus grand {@code t} de {@code [0, 1]} où le profil de gaine vaut au moins {@code fraction × maximum} (décroissance après le coude,
	 * par dichotomie) ; 1 pour une fraction nulle.
	 */
	static double lengthFraction(double fraction) {
		double target = fraction * ThrusterFlame.SHEATH_PROFILE_MAX;
		if (target <= 0.0) {
			return 1.0;
		}
		double lo = ThrusterFlame.SHEATH_PROFILE_PEAK;
		double hi = 1.0;
		for (int i = 0; i < 100; i++) {
			double mid = 0.5 * (lo + hi);
			if (ThrusterFlame.sheathProfile(mid) >= target) {
				lo = mid;
			} else {
				hi = mid;
			}
		}
		return lo;
	}

	/**
	 * Faisceau d'une bouche : décalages des rayons dans la base ({@code U}, {@code A × U}) et {@code t_k} de chacun. Dépend de la
	 * famille et du rayon de bouche seulement (à mettre en cache par propulseur au besoin).
	 */
	public static final class Beam {
		private final double maxRadius;
		private final double[] alongUp;
		private final double[] alongSide;
		private final double[] offsets;
		private final double[] fractions;

		private Beam(double maxRadius, double[] alongUp, double[] alongSide, double[] offsets, double[] fractions) {
			this.maxRadius = maxRadius;
			this.alongUp = alongUp;
			this.alongSide = alongSide;
			this.offsets = offsets;
			this.fractions = fractions;
		}

		/** Rayon maximal de la zone {@code ρmax} (blocs). */
		public double maxRadius() {
			return maxRadius;
		}

		/** Nombre de rayons (1, 5 ou 1 + 4 + n). */
		public int rays() {
			return offsets.length;
		}

		/** Décalage radial {@code δ_k} du rayon {@code k} (blocs). */
		public double offset(int k) {
			return offsets[k];
		}

		/** Composante du décalage du rayon {@code k} le long du haut {@code U} de la bouche (blocs). */
		public double alongUp(int k) {
			return alongUp[k];
		}

		/** Composante du décalage du rayon {@code k} le long de {@code A × U} (blocs). */
		public double alongSide(int k) {
			return alongSide[k];
		}

		/** {@code t_k} du rayon {@code k}, part de la longueur visible : il vit jusqu'à {@code L·t_k} (borné par la portée). */
		public double fraction(int k) {
			return fractions[k];
		}
	}

	/** Faisceau d'une bouche de rayon {@code radius} (blocs) de la famille {@code type}. */
	public static Beam beam(ThrusterType type, double radius) {
		double maxRadius = ThrusterFlame.maxZoneRadius(type, radius);
		int outer = maxRadius >= OUTER_RING_RADIUS
			? Math.max(MIN_OUTER_RING_RAYS, (int) Math.ceil(2.0 * Math.PI * OUTER_RING * maxRadius / OUTER_RING_SPACING))
			: 0;
		int inner = maxRadius >= SINGLE_RAY_RADIUS ? INNER_RING_RAYS : 0;
		int count = 1 + inner + outer;
		double[] alongUp = new double[count];
		double[] alongSide = new double[count];
		double[] offsets = new double[count];
		double[] fractions = new double[count];
		fractions[0] = CENTRAL_FRACTION;
		ring(alongUp, alongSide, offsets, fractions, 1, inner, INNER_RING * maxRadius, INNER_RING_FRACTION, INNER_RING_PHASE);
		ring(alongUp, alongSide, offsets, fractions, 1 + inner, outer, OUTER_RING * maxRadius, OUTER_RING_FRACTION, 0.0);
		return new Beam(maxRadius, alongUp, alongSide, offsets, fractions);
	}

	/** Rayons {@code first …} : {@code count} rayons à {@code offset} du centre, aux angles {@code 2π·(j + phase) / count} depuis {@code U}. */
	private static void ring(double[] alongUp, double[] alongSide, double[] offsets, double[] fractions, int first, int count, double offset,
			double t, double phase) {
		for (int j = 0; j < count; j++) {
			double angle = 2.0 * Math.PI * (j + phase) / count;
			// Cosinus et sinus nuls exacts (axes) : le rayon reste parallèle aux axes d'un repère aligné, sa coordonnée sur l'axe nul est
			// exactement celle du centre de la bouche plus le décalage. Si elle tombe sur une frontière de cases (bouche entre deux
			// rangées), le parcours lit les deux colonnes voisines (BOUNDARY) : aucune n'est oubliée.
			alongUp[first + j] = clean(Math.cos(angle)) * offset;
			alongSide[first + j] = clean(Math.sin(angle)) * offset;
			offsets[first + j] = offset;
			fractions[first + j] = t;
		}
	}

	private static double clean(double value) {
		return Math.abs(value) < 1.0e-12 ? 0.0 : value;
	}

	/** {@link #trace(ThrusterAnchors.Mouth, double, Beam, double, double, List, Result)} dans un nouveau résultat. */
	public static Result trace(ThrusterAnchors.Mouth mouth, double start, Beam beam, double length, double reach, List<Frame> frames) {
		return trace(mouth, start, beam, length, reach, frames, new Result());
	}

	/**
	 * Lance le faisceau d'une bouche dans les repères {@code frames} (le premier est en général le porteur lui-même, puis le monde, puis
	 * les autres vaisseaux).
	 *
	 * @param mouth  bouche dans le repère local du porteur (origine {@code O}, axe {@code A}, haut {@code U})
	 * @param start  profondeur {@code s0} de la face avant devant {@code O} ({@link #start(ThrusterVisual.Nozzle)})
	 * @param length longueur visible {@code L} ({@link ThrusterFlame#length(ThrusterType, double, double)}), qui fixe {@code L·t_k}
	 * @param reach  portée depuis {@code O} : {@code s0 + D'} pour les dégâts (D19, {@link ThrusterFlame#dangerReach}), {@code L} pour
	 *               l'occultation dessinée
	 * @param out    résultat réutilisé (vidé d'abord)
	 * @return {@code out} ; une longueur, une portée ou une profondeur non finie (NaN, infinie) ne lance aucun rayon et donne
	 *         {@code F = 0} : rien n'est touché, aucune entité non plus
	 */
	public static Result trace(ThrusterAnchors.Mouth mouth, double start, Beam beam, double length, double reach, List<Frame> frames,
			Result out) {
		out.clear();
		if (!Double.isFinite(length) || !Double.isFinite(reach) || !Double.isFinite(start)) {
			return out;
		}
		Direction axis = mouth.axis();
		Direction up = mouth.up();
		double ax = axis.getStepX();
		double ay = axis.getStepY();
		double az = axis.getStepZ();
		double ux = up.getStepX();
		double uy = up.getStepY();
		double uz = up.getStepZ();
		// E = A × U.
		double ex = ay * uz - az * uy;
		double ey = az * ux - ax * uz;
		double ez = ax * uy - ay * ux;
		double from = start + EPSILON;
		double free = Double.NEGATIVE_INFINITY;
		for (int k = 0; k < beam.rays(); k++) {
			double end = Math.min(length * beam.fraction(k), reach);
			if (!(end > from) || !out.collect && !(end > free)) {
				// Rayon trop court, ou (longueur libre seule) qui ne peut plus allonger F : le maximum des arrêts et des bouts est déjà au
				// moins à son bout.
				continue;
			}
			double px = mouth.x() + ux * beam.alongUp(k) + ex * beam.alongSide(k);
			double py = mouth.y() + uy * beam.alongUp(k) + ey * beam.alongSide(k);
			double pz = mouth.z() + uz * beam.alongUp(k) + ez * beam.alongSide(k);
			free = Math.max(free, out.ray(frames, px + ax * from, py + ay * from, pz + az * from, px + ax * end, py + ay * end, pz + az * end,
				from, end));
		}
		out.freeLength = out.rays == 0 ? reach : free;
		return out;
	}

	/**
	 * Contact d'une boîte (une entité) avec la zone d'une bouche, dans un même repère (le monde) : la distance {@code s*} au fond de
	 * bouche du contact, ou {@code NaN} sans contact. Le segment {@code O + A·[s0, min(D, F)]} traverse la boîte ({@code s*} au point
	 * d'entrée) ou passe à une distance au plus {@code zoneRadius(s* / L)} de son point {@code P = O + A·s*}, {@code s*} étant la
	 * projection du centre de la boîte bornée à {@code [s0, min(D, F)]}. Prudence : une boîte dont la projection sur l'axe ne recoupe
	 * pas {@code [s0, min(D, F)]} n'est jamais touchée (ni derrière la face avant, ni au-delà du bout de la zone).
	 *
	 * @param ax     axe de sortie (unitaire ; normalisé au besoin)
	 * @param start  {@code s0}
	 * @param length longueur visible {@code L} (profil de largeur)
	 * @param danger portée de la zone dangereuse depuis {@code O} : {@code s0 + D'} ({@link ThrusterFlame#dangerReach})
	 * @param free   longueur libre {@code F} de la dernière évaluation des rayons
	 * @param radius rayon de la bouche (blocs)
	 */
	public static double contact(double ox, double oy, double oz, double ax, double ay, double az, double start, double length, double danger,
			double free, ThrusterType type, double radius, AABB box) {
		double norm = Math.sqrt(ax * ax + ay * ay + az * az);
		double end = Math.min(danger, free);
		if (!(norm > 1.0e-9) || !(end > start) || !(length > 0.0)) {
			return Double.NaN;
		}
		ax /= norm;
		ay /= norm;
		az /= norm;
		double cx = 0.5 * (box.minX + box.maxX);
		double cy = 0.5 * (box.minY + box.maxY);
		double cz = 0.5 * (box.minZ + box.maxZ);
		double along = (cx - ox) * ax + (cy - oy) * ay + (cz - oz) * az;
		double halfAlong = 0.5 * ((box.maxX - box.minX) * Math.abs(ax) + (box.maxY - box.minY) * Math.abs(ay) + (box.maxZ - box.minZ) * Math.abs(az));
		if (along + halfAlong < start || along - halfAlong > end) {
			return Double.NaN;
		}
		// Segment contre la boîte (méthode des dalles) : entrée dans [s0, min(D, F)].
		// Une dalle par axe, déroulée (aucune allocation : appelé pour chaque entité proche de chaque bouche).
		double enter = start;
		double exit = end;
		if (Math.abs(ax) < 1.0e-12) {
			if (ox < box.minX || ox > box.maxX) {
				exit = Double.NEGATIVE_INFINITY;
			}
		} else {
			double t1 = (box.minX - ox) / ax;
			double t2 = (box.maxX - ox) / ax;
			enter = Math.max(enter, Math.min(t1, t2));
			exit = Math.min(exit, Math.max(t1, t2));
		}
		if (Math.abs(ay) < 1.0e-12) {
			if (oy < box.minY || oy > box.maxY) {
				exit = Double.NEGATIVE_INFINITY;
			}
		} else {
			double t1 = (box.minY - oy) / ay;
			double t2 = (box.maxY - oy) / ay;
			enter = Math.max(enter, Math.min(t1, t2));
			exit = Math.min(exit, Math.max(t1, t2));
		}
		if (Math.abs(az) < 1.0e-12) {
			if (oz < box.minZ || oz > box.maxZ) {
				exit = Double.NEGATIVE_INFINITY;
			}
		} else {
			double t1 = (box.minZ - oz) / az;
			double t2 = (box.maxZ - oz) / az;
			enter = Math.max(enter, Math.min(t1, t2));
			exit = Math.min(exit, Math.max(t1, t2));
		}
		if (enter <= exit) {
			return enter;
		}
		// Distance du point de l'axe à la boîte, au plus le rayon de la zone à cet endroit.
		double s = Math.clamp(along, start, end);
		double px = ox + ax * s;
		double py = oy + ay * s;
		double pz = oz + az * s;
		double dx = Math.max(0.0, Math.max(box.minX - px, px - box.maxX));
		double dy = Math.max(0.0, Math.max(box.minY - py, py - box.maxY));
		double dz = Math.max(0.0, Math.max(box.minZ - pz, pz - box.maxZ));
		double zone = ThrusterFlame.zoneRadius(type, radius, s / length);
		return dx * dx + dy * dy + dz * dz <= zone * zone ? s : Double.NaN;
	}

	/**
	 * Boîte du segment {@code O + A·[from, to]} élargie de {@code inflate} dans toutes les directions (rayons : {@link Beam#maxRadius},
	 * entités : {@link ThrusterFlame#maxZoneRadius}), dans le repère de {@code O} et {@code A}.
	 */
	public static AABB bounds(double ox, double oy, double oz, double ax, double ay, double az, double from, double to, double inflate) {
		double x0 = ox + ax * from;
		double y0 = oy + ay * from;
		double z0 = oz + az * from;
		double x1 = ox + ax * to;
		double y1 = oy + ay * to;
		double z1 = oz + az * to;
		return new AABB(Math.min(x0, x1) - inflate, Math.min(y0, y1) - inflate, Math.min(z0, z1) - inflate, Math.max(x0, x1) + inflate,
			Math.max(y0, y1) + inflate, Math.max(z0, z1) + inflate);
	}

	/**
	 * Résultat de l'évaluation d'une bouche, réutilisable ({@link #trace(ThrusterAnchors.Mouth, double, Beam, double, double, List, Result)}
	 * le vide d'abord) : blocs touchés, longueur libre, cases lues et rayons lancés. {@link #freeLengthOnly()} : la longueur libre seule.
	 */
	public static final class Result {
		/** Faux pour un résultat réduit à la longueur libre ({@link #freeLengthOnly}). */
		private final boolean collect;
		private final List<Touch> touches = new ArrayList<>();
		private final List<Touch> touchesView = Collections.unmodifiableList(touches);
		/** Par repère : bloc propriétaire → indice dans {@link #touches}. */
		private final List<Long2IntOpenHashMap> index = new ArrayList<>();
		/** Cases {@code BURN} du rayon en cours (repère, propriétaire, distance), gardées si elles précèdent l'arrêt retenu. */
		private final IntArrayList burnFrames = new IntArrayList();
		private final LongArrayList burnOwners = new LongArrayList();
		private final DoubleArrayList burnDistances = new DoubleArrayList();
		private final Vector3d a = new Vector3d();
		private final Vector3d b = new Vector3d();
		private final Segment segment = new Segment();
		private double freeLength;
		private int cellVisits;
		private int rays;
		// Arrêt retenu du rayon en cours.
		private double best;
		private int bestFrame;
		private boolean bestHit;
		private long bestOwner;

		/** Résultat complet : blocs touchés et longueur libre (dégâts). */
		public Result() {
			this(true);
		}

		private Result(boolean collect) {
			this.collect = collect;
		}

		/**
		 * Résultat réduit à la longueur libre {@code F} (occultation de la flamme dessinée, lot F) : aucun bloc gardé ni propriétaire
		 * demandé ({@link #touches} reste vide, rien n'est alloué par case), et les rayons dont le bout ne dépasse pas la longueur libre
		 * déjà trouvée sont sautés (ils ne peuvent pas l'allonger) : à l'air libre, le rayon central seul est lancé. {@code F} est la même
		 * qu'avec un résultat complet ; {@link #rays} et {@link #cellVisits} comptent ce qui a vraiment été lancé et lu.
		 */
		public static Result freeLengthOnly() {
			return new Result(false);
		}

		/** Blocs touchés, un par bloc propriétaire et par repère, à la plus petite distance. */
		public List<Touch> touches() {
			return touchesView;
		}

		/** Longueur libre {@code F} (blocs, depuis le fond de bouche) : la portée sans aucun arrêt. */
		public double freeLength() {
			return freeLength;
		}

		/** Cases classées (appels à {@link Sampler#classify}), tous repères confondus. */
		public int cellVisits() {
			return cellVisits;
		}

		/** Rayons lancés (ceux de longueur {@code ≤ s0} sont sautés). */
		public int rays() {
			return rays;
		}

		void clear() {
			touches.clear();
			for (Long2IntOpenHashMap map : index) {
				map.clear();
			}
			freeLength = 0.0;
			cellVisits = 0;
			rays = 0;
		}

		/** Un rayon du repère local, de {@code (x0, y0, z0)} (distance {@code from}) à {@code (x1, y1, z1)} ({@code end}) : sa longueur libre. */
		double ray(List<Frame> frames, double x0, double y0, double z0, double x1, double y1, double z1, double from, double end) {
			rays++;
			best = end;
			bestFrame = -1;
			bestHit = false;
			bestOwner = 0L;
			burnFrames.clear();
			burnOwners.clear();
			burnDistances.clear();
			for (int f = 0; f < frames.size(); f++) {
				Frame frame = frames.get(f);
				frame.transform().apply(x0, y0, z0, a);
				frame.transform().apply(x1, y1, z1, b);
				walk(f, frame.sampler(), a.x, a.y, a.z, b.x, b.y, b.z, from, end);
			}
			if (collect) {
				for (int i = 0; i < burnFrames.size(); i++) {
					double distance = burnDistances.getDouble(i);
					if (bestFrame < 0 || distance < best - tie(best)) {
						touch(burnFrames.getInt(i), burnOwners.getLong(i), distance);
					}
				}
				if (bestHit) {
					touch(bestFrame, bestOwner, best);
				}
			}
			return bestFrame < 0 ? end : best;
		}

		/**
		 * Segment {@code (x0, y0, z0) → (x1, y1, z1)} d'un repère, distances {@code from → end} au fond de bouche. Une composante plus
		 * petite que {@link #BOUNDARY} est nulle ; sur un axe de composante nulle, une coordonnée à {@link #BOUNDARY} près d'un entier
		 * longe la frontière de deux cases : les deux colonnes voisines sont parcourues (jusqu'à quatre si deux axes sont dans ce cas).
		 */
		private void walk(int frame, Sampler sampler, double x0, double y0, double z0, double x1, double y1, double z1, double from, double end) {
			if (!Double.isFinite(x0) || !Double.isFinite(y0) || !Double.isFinite(z0) || !Double.isFinite(x1) || !Double.isFinite(y1)
				|| !Double.isFinite(z1)) {
				return;
			}
			segment.set(x0, y0, z0, x1, y1, z1);
			double dx = Math.abs(x1 - x0) < BOUNDARY ? 0.0 : x1 - x0;
			double dy = Math.abs(y1 - y0) < BOUNDARY ? 0.0 : y1 - y0;
			double dz = Math.abs(z1 - z0) < BOUNDARY ? 0.0 : z1 - z0;
			int columnsX = dx == 0.0 && onBoundary(x0) ? 2 : 1;
			int columnsY = dy == 0.0 && onBoundary(y0) ? 2 : 1;
			int columnsZ = dz == 0.0 && onBoundary(z0) ? 2 : 1;
			int baseX = columnsX == 2 ? (int) Math.round(x0) - 1 : startCell(x0, dx);
			int baseY = columnsY == 2 ? (int) Math.round(y0) - 1 : startCell(y0, dy);
			int baseZ = columnsZ == 2 ? (int) Math.round(z0) - 1 : startCell(z0, dz);
			for (int i = 0; i < columnsX; i++) {
				for (int j = 0; j < columnsY; j++) {
					for (int k = 0; k < columnsZ; k++) {
						column(frame, sampler, x0, y0, z0, dx, dy, dz, baseX + i, baseY + j, baseZ + k, from, end);
					}
				}
			}
		}

		private static boolean onBoundary(double coordinate) {
			return Math.abs(coordinate - Math.rint(coordinate)) < BOUNDARY;
		}

		/** Case de départ sur un axe : celle où entre le segment (en marche arrière, un départ sur une frontière est dans la case d'en dessous). */
		private static int startCell(double coordinate, double delta) {
			return delta < 0.0 ? (int) Math.ceil(coordinate) - 1 : (int) Math.floor(coordinate);
		}

		/**
		 * Parcours de cases (Amanatides-Woo) d'une colonne du segment, depuis la case {@code (x, y, z)}, jusqu'au premier arrêt ou au-delà
		 * de l'arrêt déjà retenu.
		 */
		private void column(int frame, Sampler sampler, double x0, double y0, double z0, double dx, double dy, double dz, int x, int y, int z,
				double from, double end) {
			int stepX = dx > 0.0 ? 1 : dx < 0.0 ? -1 : 0;
			int stepY = dy > 0.0 ? 1 : dy < 0.0 ? -1 : 0;
			int stepZ = dz > 0.0 ? 1 : dz < 0.0 ? -1 : 0;
			double deltaX = stepX == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dx);
			double deltaY = stepY == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dy);
			double deltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : 1.0 / Math.abs(dz);
			double nextX = stepX > 0 ? (x + 1 - x0) * deltaX : stepX < 0 ? (x0 - x) * deltaX : Double.POSITIVE_INFINITY;
			double nextY = stepY > 0 ? (y + 1 - y0) * deltaY : stepY < 0 ? (y0 - y) * deltaY : Double.POSITIVE_INFINITY;
			double nextZ = stepZ > 0 ? (z + 1 - z0) * deltaZ : stepZ < 0 ? (z0 - z) * deltaZ : Double.POSITIVE_INFINITY;
			int steps = (int) Math.min(1.0e6, Math.abs(dx) + Math.abs(dy) + Math.abs(dz) + 4.0);
			double u = 0.0;
			for (int step = 0; step < steps; step++) {
				double distance = from + u * (end - from);
				if (distance > best + tie(best)) {
					return;
				}
				cellVisits++;
				segment.takeHit();
				Sample sample = sampler.classify(x, y, z, segment);
				switch (sample) {
					case EMPTY -> {
					}
					case BURN -> {
						if (collect) {
							burnFrames.add(frame);
							burnOwners.add(sampler.owner(x, y, z));
							burnDistances.add(distance);
						}
					}
					case HIT, STOP -> {
						double fraction = segment.takeHit();
						if (sample == Sample.HIT && !Double.isNaN(fraction)) {
							// Point de contact de la forme : jamais avant l'entrée dans la case.
							distance = Math.max(distance, from + fraction * (end - from));
						}
						boolean wins = bestFrame < 0 || distance < best - tie(best) || sample == Sample.STOP && bestHit && distance <= best + tie(best);
						if (wins) {
							best = distance;
							bestFrame = frame;
							bestHit = sample == Sample.HIT;
							bestOwner = bestHit && collect ? sampler.owner(x, y, z) : 0L;
						}
						return;
					}
				}
				if (nextX <= nextY && nextX <= nextZ) {
					u = nextX;
					x += stepX;
					nextX += deltaX;
				} else if (nextY <= nextZ) {
					u = nextY;
					y += stepY;
					nextY += deltaY;
				} else {
					u = nextZ;
					z += stepZ;
					nextZ += deltaZ;
				}
				if (u >= 1.0) {
					return;
				}
			}
		}

		private void touch(int frame, long owner, double distance) {
			while (index.size() <= frame) {
				Long2IntOpenHashMap map = new Long2IntOpenHashMap();
				map.defaultReturnValue(-1);
				index.add(map);
			}
			Long2IntOpenHashMap map = index.get(frame);
			int i = map.get(owner);
			if (i < 0) {
				map.put(owner, touches.size());
				touches.add(new Touch(frame, owner, distance));
			} else if (distance < touches.get(i).distance()) {
				touches.set(i, new Touch(frame, owner, distance));
			}
		}
	}
}
