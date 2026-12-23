package com.spacecraft.ship.wheel;

import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;

/**
 * Disposition géométrique d'une roue par rapport à son bloc de suspension (WHEELS_DESIGN, tableau « Blocs »), source unique du
 * rendu (R1) et de la physique (R2). Repère du bloc : origine au centre du carter (cube plein de 1), axe {@code m} = face de montage
 * ({@code facing}, horizontale), axe {@code u} = vers le bas du vaisseau (−Y local).
 * <ul>
 *   <li>le centre de la roue est à {@link #axleOffset} du centre du carter le long de {@code m} : la bande de roulement ne touche pas
 *       le carter, la jambe de suspension occupe l'intervalle de {@link #STRUT_GAP} entre la face du carter et le flanc intérieur ;</li>
 *   <li>à pleine détente (compression nulle), le centre de la roue est à {@link WheelDefinition#axleDrop()} sous le centre du
 *       carter, plus la hauteur réglée de la roue ; une compression {@code x} (blocs, de 0 à la course) le remonte d'autant
 *       ({@link #axleDepth}).</li>
 * </ul>
 */
public final class WheelLayout {
	/** Épaisseur de la jambe, entre la face du carter et le flanc intérieur de la roue (blocs) : 6 pixels, celle du corps d'amortisseur. */
	public static final double STRUT_GAP = 0.375;

	private WheelLayout() {
	}

	/** Distance du centre du carter au centre de la roue le long de la face de montage : {@code ½ + jambe + ½ largeur}. */
	public static double axleOffset(WheelSize size) {
		return 0.5 + STRUT_GAP + size.definition().width() / 2.0;
	}

	/**
	 * Profondeur de l'axe sous le centre du carter (blocs) pour une hauteur réglée et une compression données : à pleine détente
	 * (compression nulle) l'axe est à {@code axleDrop + hauteur} (hauteur positive : roue plus basse, véhicule plus haut), la
	 * compression le remonte d'autant. La physique ({@link WheelGeometry#center}) et le rendu lisent cette seule valeur : une roue
	 * est dessinée là où elle porte.
	 */
	public static double axleDepth(WheelSize size, double height, double compression) {
		return size.definition().axleDrop() + height - compression;
	}
}
