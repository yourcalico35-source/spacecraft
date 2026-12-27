package com.spacecraft.content.block.ship;

/**
 * Points d'ancrage des effets de poussée, une constante par bloc (THRUSTER_EFFECTS_DESIGN §5.1, §5.2 et §5.5), comme
 * {@code MultiCellSpecs} : coordonnées de la maquette du bloc entier en pixels ({@code tools/maquettes/<bloc>.json}, avant au nord en
 * {@code z = 0}, {@code x} vers l'est, {@code y} vers le haut, {@code z} en profondeur). Chaque bloc passe la sienne au constructeur de
 * {@link FootprintThrusterBlock}, qui la valide contre son empreinte ({@link ThrusterVisual#validated}).
 *
 * <p>Valeurs relevées sur les maquettes validées par le joueur et sur leurs fiches (§3 de chaque fiche), le 2026-11-09 (atmosphériques
 * retournés : le 2026-11-11) :
 * <ul>
 *   <li>bouche : centre de l'ouverture, profondeur de la face avant du fond lumineux, rayon intérieur de la tuyère à cette
 *       profondeur (plats des segments) ;</li>
 *   <li>hélice : axe, face du stator tournée vers les pales (profondeur de la lueur facultative), rayon intérieur de la lèvre ;
 *       les éléments marqués {@code tintindex} 9 tiennent dans ce disque ({@code multicell_models.py check … --rotor x,y,r}).</li>
 * </ul>
 */
public final class ThrusterVisuals {
	/**
	 * Petit atmosphérique (fiche 07, modèle retourné), 1×1×2 : turbosoufflante de 8 pales autour de (8, 8), contre la coque.
	 * <ul>
	 *   <li>Bouche ronde de la flamme blanche (THRUSTER_DAMAGE_DESIGN §4.5) : le creux du dos rond, à l'avant ; alésage de
	 *       rayon inscrit 2,5, ouvert jusqu'en z 2,5 ;</li>
	 *   <li>hélice dans la case du fond (case principale) : face du stator tournée vers les pales en z 27 (pales en z 27,9 → 29,1), lèvre
	 *       de rayon intérieur 6, pointes des pales à 5,94 : disque de rayon 6. ωmax 5,5 rad/s, sous la borne de repliement de 8 pales
	 *       ({@code maxOmega(8)} = 11,8 rad/s à 30 images/s).</li>
	 * </ul>
	 */
	public static final ThrusterVisual SMALL_ATMOSPHERIC = ThrusterVisual.fan(new ThrusterVisual.Nozzle(8.0F, 8.0F, 0.2F, 2.5F,
		ThrusterVisual.Shape.ROUND), new ThrusterVisual.Rotor(8.0F, 8.0F, 27.0F, 6.0F, 5.5F, 8));
	/**
	 * Grand atmosphérique (fiche 07b, modèle retourné), 2×2×4, axe en (16, 16) : bouche de rayon 5 en z 0,4 (alésage ouvert jusqu'en z 5),
	 * stator en z 54, 12 pales en z 56 → 58,1, disque de l'hélice de rayon 12 (pointes des pales à 11,8). ωmax 3 rad/s : environ la
	 * vitesse en bout de pale du petit (rayon double), sous la borne de repliement de 12 pales ({@code maxOmega(12)} = 7,9 rad/s).
	 */
	public static final ThrusterVisual LARGE_ATMOSPHERIC = ThrusterVisual.fan(new ThrusterVisual.Nozzle(16.0F, 16.0F, 0.4F, 5.0F,
		ThrusterVisual.Shape.ROUND), new ThrusterVisual.Rotor(16.0F, 16.0F, 54.0F, 12.0F, 3.0F, 12));
	/**
	 * Petit ionique (fiche 08), 1×1×2 : bouche ronde en (8, 8), face avant de la grille d'émission en z 4,5, rayon 5 (gradin intérieur
	 * de la tuyère ; la lèvre s'ouvre à 6,95 devant).
	 */
	public static final ThrusterVisual SMALL_ION = ThrusterVisual.nozzle(8.0F, 8.0F, 4.5F, 5.0F, ThrusterVisual.Shape.ROUND);
	/**
	 * Gros ionique (fiche 08b), 3×2×4 : bouche ronde en (24, 16), face avant de la grille d'émission en z 9, rayon 10,25 (gradin
	 * intérieur ; la lèvre s'ouvre à 14,4 devant).
	 */
	public static final ThrusterVisual LARGE_ION = ThrusterVisual.nozzle(24.0F, 16.0F, 9.0F, 10.25F, ThrusterVisual.Shape.ROUND);
	/**
	 * Petit hydrogène (fiche 09), 1×1×2 : bouche ronde en (8, 8), fond de cloche en z 6,5, rayon 6,7 (paroi intérieure de la cloche) ;
	 * derrière, un fond conique mène à la gorge lumineuse, en z 9,6, de rayon visible 3,2.
	 */
	public static final ThrusterVisual SMALL_HYDROGEN = ThrusterVisual.nozzle(8.0F, 8.0F, 6.5F, 6.7F, ThrusterVisual.Shape.ROUND);
	/**
	 * Gros hydrogène (fiche 09b), 4×3×4 : bouche ronde en (32, 24), fond de cloche en z 13,5, rayon 21 (paroi intérieure de la cloche) ;
	 * derrière, un fond conique mène à la gorge lumineuse, en z 15,3, de rayon visible 14,25.
	 */
	public static final ThrusterVisual LARGE_HYDROGEN = ThrusterVisual.nozzle(32.0F, 24.0F, 13.5F, 21.0F, ThrusterVisual.Shape.ROUND);

	private ThrusterVisuals() {
	}
}
