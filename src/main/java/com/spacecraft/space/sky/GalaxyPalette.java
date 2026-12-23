package com.spacecraft.space.sky;

import java.util.Locale;

/**
 * Palettes de la Voie lactée (P6C_DESIGN, « Voie lactée ») : couleurs linéaires (avant la courbe de tons) des composantes du
 * fond nébuleux. Le relief (bande, cœur, poussière, nébuleuses) est le même pour toutes : seules les teintes et le poids des
 * nébuleuses changent.
 *
 * <ul>
 *   <li>{@link #CLASSIQUE} : cœur crème et orangé, disque blanc chaud qui bleuit vers l'anticentre, franges bleues, un peu de
 *       violet et de rouge Hα (le défaut) ;</li>
 *   <li>{@link #NEBULEUSE} : dominante violette et bleue, cœur rosé, nébuleuses plus présentes ;</li>
 *   <li>{@link #BRAISE} : rouges, magentas et orangés, cœur cuivré, peu de bleu.</li>
 * </ul>
 *
 * @param core        renflement du cœur
 * @param diskInner   lueur des étoiles du disque, côté centre
 * @param diskOuter   lueur des étoiles du disque, côté anticentre
 * @param dust        lueur diffusée par la poussière (bords des bandes sombres)
 * @param reddening   absorption relative par canal (rouge, vert, bleu) : plus forte en bleu, la poussière rougit
 * @param nebulaA     première couleur de nébuleuse (franges)
 * @param nebulaB     deuxième couleur
 * @param nebulaC     troisième couleur (régions Hα)
 * @param nebulaGain  poids global des nébuleuses
 * @param veil        voile du fond hors de la bande
 */
public enum GalaxyPalette {
	CLASSIQUE(rgb(1.00, 0.72, 0.42), rgb(1.00, 0.88, 0.74), rgb(0.80, 0.86, 1.00), rgb(0.55, 0.36, 0.22), rgb(0.78, 1.0, 1.32),
		rgb(0.30, 0.52, 1.00), rgb(0.62, 0.36, 1.00), rgb(1.00, 0.26, 0.34), 1.0, rgb(0.55, 0.60, 1.0)),
	NEBULEUSE(rgb(1.00, 0.76, 0.90), rgb(0.80, 0.76, 1.00), rgb(0.60, 0.70, 1.00), rgb(0.40, 0.28, 0.46), rgb(0.85, 1.0, 1.15),
		rgb(0.22, 0.46, 1.00), rgb(0.62, 0.28, 1.00), rgb(1.00, 0.26, 0.74), 2.0, rgb(0.60, 0.48, 1.0)),
	BRAISE(rgb(1.00, 0.60, 0.30), rgb(1.00, 0.74, 0.52), rgb(1.00, 0.80, 0.74), rgb(0.62, 0.26, 0.12), rgb(0.70, 1.0, 1.45),
		rgb(1.00, 0.14, 0.52), rgb(1.00, 0.40, 0.08), rgb(1.00, 0.10, 0.10), 1.6, rgb(0.90, 0.45, 0.50));

	final double[] core;
	final double[] diskInner;
	final double[] diskOuter;
	final double[] dust;
	final double[] reddening;
	final double[] nebulaA;
	final double[] nebulaB;
	final double[] nebulaC;
	final double nebulaGain;
	final double[] veil;

	GalaxyPalette(double[] core, double[] diskInner, double[] diskOuter, double[] dust, double[] reddening, double[] nebulaA, double[] nebulaB,
		double[] nebulaC, double nebulaGain, double[] veil) {
		this.core = core;
		this.diskInner = diskInner;
		this.diskOuter = diskOuter;
		this.dust = dust;
		this.reddening = reddening;
		this.nebulaA = nebulaA;
		this.nebulaB = nebulaB;
		this.nebulaC = nebulaC;
		this.nebulaGain = nebulaGain;
		this.veil = veil;
	}

	/** Nom en minuscules ({@code classique}, {@code nebuleuse}, {@code braise}) : propriété système, fichiers d'aperçu. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** Palette d'après son nom (casse indifférente), ou {@code fallback} si le nom est vide ou inconnu. */
	public static GalaxyPalette byId(String id, GalaxyPalette fallback) {
		if (id != null) {
			for (GalaxyPalette palette : values()) {
				if (palette.id().equalsIgnoreCase(id.trim())) {
					return palette;
				}
			}
		}
		return fallback;
	}

	private static double[] rgb(double r, double g, double b) {
		return new double[] {r, g, b};
	}
}
