package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.ship.ThrusterType;

/**
 * Palettes et réglages des panaches (THRUSTER_EFFECTS_DESIGN §4.1), par famille. Couleurs RGB (l'alpha, qui porte l'intensité, est
 * calculé par {@link PlumeGeometry}). Le rendu est additif : la luminosité ajoutée vaut {@code rgb × alpha}.
 *
 * <ul>
 *   <li><b>Ionique</b> : jet bleu lumineux, cœur blanc, étincelles bleues ;</li>
 *   <li><b>Hydrogène</b> : flamme très rougeoyante, rouge-orangé incandescent, cœur blanc-jaune, braises orangées (consigne du joueur :
 *       surtout pas bleue) ; deux nœuds de « diamants de choc ». Gaine plus large et plus dense, cœur moins appuyé que l'ionique :
 *       en additif, un cœur clair qui recouvre la gaine tire la flamme vers le jaune ; ici le rouge-orangé domine.</li>
 *   <li><b>Atmosphérique</b> (retourné, THRUSTER_DAMAGE_DESIGN §4.5, D17) : flamme blanche d'air chaud par le creux du dos rond,
 *       cœur blanc pur, gaine blanc bleuté qui s'éteint en gris-bleu ; scintillement faible ; aucune particule (D18 : pas de
 *       combustion, {@code sparkA}/{@code sparkB} inutilisés). Voile gris-bleu : un blanc additif disparaît sur un ciel clair, le voile
 *       fonce le fond derrière la flamme et la rend lisible de jour. Elle n'existe qu'en atmosphère, par le facteur de famille
 *       (efficacité = densité de l'air).</li>
 * </ul>
 * Réglages : facteur de longueur et largeur de la gaine (en rayons de bouche), pris dans {@link ThrusterFlame#of} (géométrie commune
 * au rendu et aux dégâts), alpha maximal de la gaine et du cœur ; voile ({@code tint}, RGB, et son alpha maximal) : sous-couche en
 * mélange alpha ordinaire (pas additif), de la forme de la gaine, qui fonce le fond derrière la flamme. Sans lui, en plein jour,
 * l'additif rouge-orangé posé sur l'herbe ou le ciel clair vire au jaune ou au rose (il ne peut qu'éclaircir le fond) ; avec lui,
 * l'hydrogène reste rouge-orangé de jour. L'ionique n'en a pas ({@code tintAlpha = 0}) : son bleu additif se lit ; l'atmosphérique en a
 * un, gris-bleu.
 */
public record PlumeStyle(int core, int middle, int sheath, int tail, int halo, int sparkA, int sparkB, double lengthFactor, double flicker,
		boolean shockDiamonds, double sheathWidth, double sheathAlpha, double coreAlpha, int tint, double tintAlpha) {
	public static final PlumeStyle ION = new PlumeStyle(0xF2F8FF, 0x7FB8FF, 0x2F6BFF, 0x1A2CFF, 0x3A7BFF, 0x6FB2FF, 0xB8DCFF,
		ThrusterFlame.of(ThrusterType.ION).lengthFactor(), 0.06, false, ThrusterFlame.of(ThrusterType.ION).sheathWidth(), 0.6, 0.95,
		0x000000, 0.0);
	public static final PlumeStyle HYDROGEN = new PlumeStyle(0xFFF0C8, 0xFF9A2E, 0xFF4B14, 0xA01200, 0xFF5A1E, 0xFF7A1E, 0xFFB347,
		ThrusterFlame.of(ThrusterType.HYDROGEN).lengthFactor(), 0.12, true, ThrusterFlame.of(ThrusterType.HYDROGEN).sheathWidth(), 0.85,
		0.6, 0xB82408, 0.45);
	public static final PlumeStyle ATMOSPHERIC = new PlumeStyle(0xFFFFFF, 0xEEF4FF, 0xC9D6E6, 0x9AA8BA, 0xDDE8FF, 0x000000, 0x000000,
		ThrusterFlame.of(ThrusterType.ATMOSPHERIC).lengthFactor(), 0.04, false, ThrusterFlame.of(ThrusterType.ATMOSPHERIC).sheathWidth(), 0.5,
		0.85, 0x55606E, 0.30);

	/** Style de la famille (les trois ont une flamme ; l'atmosphérique, seulement en atmosphère, par son facteur de famille). */
	public static PlumeStyle of(ThrusterType type) {
		return switch (type) {
			case ION -> ION;
			case HYDROGEN -> HYDROGEN;
			case ATMOSPHERIC -> ATMOSPHERIC;
		};
	}

	/** Couleurs du style, du cœur aux étincelles (et le voile s'il y en a un). */
	public int[] colors() {
		return tinted() ? new int[] {core, middle, sheath, tail, halo, sparkA, sparkB, tint} : new int[] {core, middle, sheath, tail, halo, sparkA, sparkB};
	}

	/** Le style a un voile (sous-couche en mélange alpha). */
	public boolean tinted() {
		return tintAlpha > 0.0;
	}
}
