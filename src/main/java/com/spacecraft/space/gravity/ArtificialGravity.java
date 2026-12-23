package com.spacecraft.space.gravity;

import com.spacecraft.core.definition.BlockDefinitions;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Gravité artificielle des générateurs (P6B_DESIGN §6) : calculs purs, communs au client et au serveur.
 * <ul>
 *   <li><b>Générateur du monde</b> (station) : seule la composante verticale compte ({@link #verticalSum}), ajoutée au facteur
 *       naturel, total ≥ 0 ({@link #entityFactor}) : un générateur couché n'agit pas, un générateur retourné réduit la gravité sans
 *       l'inverser.</li>
 *   <li><b>Générateur d'un vaisseau</b> : vecteur dans le repère local de ce vaisseau ({@link #addLocalSum}), qui agit sur tout ce que
 *       contient sa boîte, à bord ou non.</li>
 * </ul>
 * Les deux se réunissent avec la gravité naturelle dans {@link #combine}, la seule formule, à bord comme au dehors. La somme des champs
 * est bornée à 1 g en norme (choix de conception). Elle est atténuée par la gravité naturelle ({@link #attenuation}) : nulle à partir
 * de 0,5 g, pour que le générateur reste un objet de l'espace.
 */
public final class ArtificialGravity {
	/** Plafond de la somme des champs artificiels (g). */
	public static final double MAX_TOTAL = 1.0;
	/** Atténuation par la gravité naturelle (règle de SE, de mémoire : non vérifiée), désactivable. */
	public static boolean naturalAttenuation = true;

	private ArtificialGravity() {
	}

	/** Atténuation d'un champ artificiel sous une gravité naturelle {@code natural} (facteur, 1 au sol) : 1 − 2n borné. */
	public static double attenuation(double natural) {
		return naturalAttenuation ? Mth.clamp(1.0 - 2.0 * natural, 0.0, 1.0) : 1.0;
	}

	/** Composante verticale (vers le bas, en g) d'un champ : sa force s'il tire vers le bas, son opposé vers le haut. */
	public static double vertical(GravityFieldSpec spec) {
		return switch (spec.down()) {
			case DOWN -> spec.strength();
			case UP -> -spec.strength();
			default -> 0.0;
		};
	}

	/** Somme des composantes verticales des champs actifs qui contiennent le point, bornée à [−1, 1]. */
	public static double verticalSum(Iterable<GravityFieldSpec> specs, double x, double y, double z) {
		double sum = 0.0;
		for (GravityFieldSpec spec : specs) {
			if (spec.active() && spec.contains(x, y, z)) {
				sum += vertical(spec);
			}
		}
		return Mth.clamp(sum, -MAX_TOTAL, MAX_TOTAL);
	}

	/** Facteur de gravité d'une entité du monde : naturel plus artificiel vertical atténué, jamais négatif. */
	public static double entityFactor(double natural, double verticalArtificial) {
		return Math.max(0.0, natural + verticalArtificial * attenuation(natural));
	}

	/** Vecteur unitaire d'une direction de grille. */
	public static Vec3 unit(Direction direction) {
		return new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}

	/**
	 * Ajoute à {@code out} la somme vectorielle (en g, repère de la grille) des champs actifs qui contiennent le point :
	 * {@code force × bas}, norme bornée à {@link #MAX_TOTAL} pour cette grille. Faux, {@code out} inchangé, hors de tout champ. Sans
	 * allocation : lu pour chaque entité à chaque tick.
	 */
	public static boolean addLocalSum(List<GravityFieldSpec> specs, double x, double y, double z, Vector3d out) {
		double gx = 0.0;
		double gy = 0.0;
		double gz = 0.0;
		boolean any = false;
		for (int i = 0; i < specs.size(); i++) {
			GravityFieldSpec spec = specs.get(i);
			if (spec.active() && spec.contains(x, y, z)) {
				any = true;
				gx += spec.strength() * spec.down().getStepX();
				gy += spec.strength() * spec.down().getStepY();
				gz += spec.strength() * spec.down().getStepZ();
			}
		}
		if (!any) {
			return false;
		}
		double length = Math.sqrt(gx * gx + gy * gy + gz * gz);
		double scale = length > MAX_TOTAL ? MAX_TOTAL / length : 1.0;
		out.add(gx * scale, gy * scale, gz * scale);
		return true;
	}

	/**
	 * Gravité totale en un point (en g, vecteur dirigé vers le bas ressenti), écrite à la place de {@code fields} : champs des vaisseaux
	 * atténués plus part des stations, le tout borné à l'atténuation (1 g dans l'espace), plus gravité naturelle. Le plafond vaut pour
	 * l'ensemble des champs artificiels, pas pour chaque grille. Valable dans n'importe quel repère, celui de {@code fields} et de
	 * {@code up} : le même calcul sert à bord (repère du vaisseau) et au dehors (axes du monde), donc rien ne change à l'attache.
	 *
	 * @param fields  somme des champs des vaisseaux au point (en g), remplacée par le résultat
	 * @param up      haut du monde, unitaire
	 * @param natural facteur de gravité naturelle
	 * @param station part verticale des générateurs du monde, déjà atténuée (vers le bas : positive)
	 */
	public static Vector3d combine(Vector3d fields, Vector3dc up, double natural, double station) {
		limit(fields, up, natural, station);
		return fields.fma(-natural, up);
	}

	/**
	 * Part artificielle seule de {@link #combine}, mêmes paramètres. Renvoie le facteur appliqué au champ de chaque vaisseau : atténuation,
	 * puis plafond commun.
	 */
	public static double limit(Vector3d fields, Vector3dc up, double natural, double station) {
		double attenuation = attenuation(natural);
		double cap = attenuation * MAX_TOTAL;
		fields.mul(attenuation).fma(-station, up);
		double length = fields.length();
		if (length <= cap) {
			return attenuation;
		}
		fields.mul(cap / length);
		return attenuation * cap / length;
	}

	/**
	 * Puissance demandée (MW) par un générateur en marche : {@code repos + max × |s| × (V / 65³)^(2/3)} : un champ par
	 * défaut (21 × 11 × 21 à 1 g) demande 19 kW, le champ maximal 252 kW.
	 */
	public static double powerMW(int hx, int hy, int hz, double strength) {
		BlockDefinitions.GravityGeneratorDefinition definition = BlockDefinitions.GRAVITY_GENERATOR;
		double side = 2.0 * definition.maxHalfExtent() + 1.0;
		double volume = (2.0 * hx + 1.0) * (2.0 * hy + 1.0) * (2.0 * hz + 1.0);
		return definition.idleMW() + definition.maxMW() * Math.abs(strength) * Math.pow(volume / (side * side * side), 2.0 / 3.0);
	}
}
