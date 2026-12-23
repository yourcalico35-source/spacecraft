package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.ship.control.ShipThrust;
import net.minecraft.core.Direction;

/**
 * Géométrie commune d'une flamme de propulseur (THRUSTER_DAMAGE_DESIGN §3.1), logique pure : les constantes et formules vivent ici,
 * une seule fois ; le rendu ({@link PlumeStyle}, {@link PlumeGeometry}) et le serveur (dégâts, {@link FlameRays}) les lisent.
 *
 * <ul>
 *   <li><b>Longueur</b> visible {@code L = r × k × (0,2 + 0,8·√I)}, sans scintillement (le rendu y ajoute le sien), nulle sous
 *       {@link PlumeGeometry#MIN_INTENSITY} ;</li>
 *   <li><b>profil de gaine</b> {@code (1 − t)^0,6 × (0,35 + 0,65·min(1, 6t + 0,55))} le long de la flamme ({@code t = d / L}) ;</li>
 *   <li><b>zone</b> (D4) : rayon {@code ½ × largeur de gaine × r × profil(t)}, la largeur perçue d'une gaine aux bords transparents ;</li>
 *   <li><b>zone dangereuse</b> (D19), comptée depuis la face avant (sortie de tuyère, à {@code s0} du fond de bouche, là où la flamme
 *       sort) : {@code D'(I) = (L(I) − s0) × min(1, 4 / (L(1) − s0))}, au plus {@value #MAX_DANGER_LENGTH} blocs au-delà de la face à
 *       pleine poussée, raccourcie avec la poussée dans la même proportion que la partie visible de la flamme ; portée depuis le fond de
 *       bouche {@code s0 + D'} ; la flamme dessinée garde sa longueur {@code L} ;</li>
 *   <li><b>chaleur</b> (D5) : {@code h = 0,25 + 0,75·clamp((D' − d') / 4, 0, 1)} si {@code d' < D'}, 0 au-delà, {@code d' = d − s0}
 *       compté depuis la face avant (relecture des lots B : comptée depuis le fond de bouche, la chaleur plafonnait à 0,85 à la sortie
 *       du gros hydrogène) ;</li>
 *   <li>le <b>profil de largeur</b> reste celui de la flamme dessinée, {@code t = d / L}, {@code d} depuis le fond de bouche.</li>
 * </ul>
 * À longueur de flamme égale, les trois familles brûlent pareil (D1) : seule la longueur dépend de la famille.
 */
public final class ThrusterFlame {
	/** Réglages d'une famille : facteur de longueur {@code k} (en rayons de bouche) et largeur dessinée de la gaine (en rayons de bouche). */
	public record Profile(double lengthFactor, double sheathWidth) {
	}

	public static final Profile ION = new Profile(6.0, 1.25);
	public static final Profile HYDROGEN = new Profile(8.0, 1.4);
	/** Flamme blanche de l'atmosphérique retourné (D17) : posée ici, le style dessiné vient au lot D. */
	public static final Profile ATMOSPHERIC = new Profile(10.88, 4.0);

	/** Zone dangereuse maximale à pleine poussée (D19), en blocs au-delà de la face avant. */
	public static final double MAX_DANGER_LENGTH = 4.0;
	/** Part de la largeur dessinée qui compte pour la zone (D4) : la largeur perçue d'une gaine aux bords transparents. */
	public static final double PERCEIVED_WIDTH = 0.5;
	/** Plancher de chaleur (D5) : toute la zone dangereuse brûle, au moins à ce taux. */
	public static final double HEAT_FLOOR = 0.25;
	/** Longueur de référence de la chaleur (D5), en blocs : une zone de cette longueur brûle à plein à la face avant. */
	public static final double HEAT_REFERENCE_LENGTH = 4.0;

	/** Maximum du profil de gaine sur {@code [0, 1]} (au coude {@code t = 0,075}, environ 0,954). */
	public static final double SHEATH_PROFILE_MAX;
	/** Valeur de {@code t} où le profil de gaine atteint {@link #SHEATH_PROFILE_MAX} : croissant avant, décroissant après. */
	public static final double SHEATH_PROFILE_PEAK;

	static {
		// Profil unimodal (croissant jusqu'au coude, décroissant ensuite) : recherche ternaire.
		double lo = 0.0;
		double hi = 1.0;
		for (int i = 0; i < 200; i++) {
			double a = lo + (hi - lo) / 3.0;
			double b = hi - (hi - lo) / 3.0;
			if (sheathProfile(a) < sheathProfile(b)) {
				lo = a;
			} else {
				hi = b;
			}
		}
		SHEATH_PROFILE_PEAK = 0.5 * (lo + hi);
		SHEATH_PROFILE_MAX = sheathProfile(SHEATH_PROFILE_PEAK);
	}

	private ThrusterFlame() {
	}

	/** Réglages de la famille {@code type}. */
	public static Profile of(ThrusterType type) {
		return switch (type) {
			case ION -> ION;
			case HYDROGEN -> HYDROGEN;
			case ATMOSPHERIC -> ATMOSPHERIC;
		};
	}

	/** Longueur visible (blocs) de la flamme d'une bouche de rayon {@code radius} à l'intensité {@code intensity}, sans scintillement. */
	public static double length(ThrusterType type, double radius, double intensity) {
		return length(of(type).lengthFactor(), radius, intensity);
	}

	/**
	 * Longueur visible pour un facteur de longueur {@code lengthFactor} : {@code r × k × (0,2 + 0,8·√I)}, intensité bornée à 1 ; 0 si
	 * {@code I <} {@link PlumeGeometry#MIN_INTENSITY} (ou non finie) ou si le rayon n'est pas positif.
	 */
	public static double length(double lengthFactor, double radius, double intensity) {
		if (!(intensity >= PlumeGeometry.MIN_INTENSITY) || !(radius > 0.0)) {
			return 0.0;
		}
		return radius * lengthFactor * (0.2 + 0.8 * Math.sqrt(Math.min(1.0, intensity)));
	}

	/**
	 * Profil de largeur de la gaine le long de la flamme, {@code t = d / L} : {@code (1 − t)^0,6 × (0,35 + 0,65·min(1, 6t + 0,55))}
	 * (déplacé de {@link PlumeGeometry}, valeurs identiques) ; {@code t} est ramené à 0 en deçà, 0 au-delà de 1 (ou non fini).
	 */
	public static double sheathProfile(double t) {
		if (!(t < 1.0)) {
			return 0.0;
		}
		double u = Math.max(0.0, t);
		return Math.pow(1.0 - u, 0.6) * (0.35 + 0.65 * Math.min(1.0, u * 6.0 + 0.55));
	}

	/** Rayon de la zone (blocs) à {@code t = d / L} : la moitié de la largeur dessinée de la gaine (D4). */
	public static double zoneRadius(ThrusterType type, double radius, double t) {
		return PERCEIVED_WIDTH * of(type).sheathWidth() * radius * sheathProfile(t);
	}

	/** Rayon maximal de la zone (blocs), au coude du profil : il fixe le faisceau de {@link FlameRays}. */
	public static double maxZoneRadius(ThrusterType type, double radius) {
		return PERCEIVED_WIDTH * of(type).sheathWidth() * radius * SHEATH_PROFILE_MAX;
	}

	/**
	 * Zone dangereuse (blocs) au-delà de la face avant, à {@code start} ({@code s0}) du fond de bouche, à l'intensité {@code intensity}
	 * (D19) : {@code D'(I) = (L(I) − s0) × min(1, }{@value #MAX_DANGER_LENGTH}{@code  / (L(1) − s0))}, 0 si la flamme ne dépasse pas la
	 * face avant (ou si une valeur n'est pas finie). Égale à la partie visible de la flamme tant qu'elle ne dépasse pas
	 * {@value #MAX_DANGER_LENGTH} blocs à pleine poussée ; sinon, la même proportion de cette partie à toute poussée (gros hydrogène :
	 * 9,656 au-delà de la face → 4, facteur 0,414).
	 */
	public static double dangerLength(ThrusterType type, double radius, double start, double intensity) {
		double beyond = length(type, radius, intensity) - start;
		double full = length(type, radius, 1.0) - start;
		if (!(beyond > 0.0) || !(full > 0.0)) {
			return 0.0;
		}
		return beyond * Math.min(1.0, MAX_DANGER_LENGTH / full);
	}

	/** Portée de la zone dangereuse depuis le fond de bouche : {@code s0 + D'} ({@link #dangerLength}), {@code s0} sans zone. */
	public static double dangerReach(ThrusterType type, double radius, double start, double intensity) {
		return start + dangerLength(type, radius, start, intensity);
	}

	/**
	 * Chaleur (D5) à la distance {@code d'} de la face avant ({@code d − s0}), pour une zone dangereuse {@code dangerLength} ({@code D'},
	 * comptée elle aussi depuis la face avant), dans [0, 1].
	 */
	public static double heat(double dangerLength, double d) {
		return heat(dangerLength, d, HEAT_FLOOR, HEAT_REFERENCE_LENGTH);
	}

	/**
	 * Chaleur (D5) avec un plancher {@code floor} et une longueur de référence {@code referenceLength} :
	 * {@code floor + (1 − floor)·clamp((D' − d') / référence, 0, 1)} si {@code d' < D'}, 0 au-delà (ou si une valeur n'est pas finie) ;
	 * {@code D'} et {@code d'} depuis la face avant.
	 */
	public static double heat(double dangerLength, double d, double floor, double referenceLength) {
		if (!(d < dangerLength) || !(referenceLength > 0.0)) {
			return 0.0;
		}
		return floor + (1.0 - floor) * Math.clamp((dangerLength - d) / referenceLength, 0.0, 1.0);
	}

	/**
	 * Intensité d'un propulseur de la famille {@code type} poussant vers {@code push} (sens de la force, opposé à la tuyère), lue dans
	 * la pose quantifiée {@code thrust} : {@code commande[push] × facteur[famille]}, la valeur que reçoivent les clients, sans lissage.
	 * Les propulseurs muets (arrêtés, hors service, hydrogène sans carburant) sont à exclure par l'appelant, qui multiplie aussi par la
	 * limite de puissance d'un propulseur bridé.
	 */
	public static double intensity(ShipThrust thrust, ThrusterType type, Direction push) {
		return thrust.throttleFraction(push.ordinal()) * thrust.factorFraction(type);
	}
}
