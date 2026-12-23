package com.spacecraft.space.slice.ghost;

/**
 * Réglages des fantômes de la tranche voisine (P6C_DESIGN §J, décision D6). Valeurs par défaut en attendant le fichier de
 * configuration ; le rayon se change aussi par {@code /spacecraft ghosts radius <n>} (opérateurs) ou par la propriété système
 * {@code -Dspacecraft.ghostRadius=<n>}, toujours bornée à [{@value #MIN_RADIUS} ; {@value #MAX_RADIUS}].
 *
 * <p>Débit : seau à jetons par observateur, rempli à {@value #BYTES_PER_SECOND} octets par seconde jusqu'à
 * {@value #BURST_BYTES} octets. Les poses et les joueurs passent toujours (quelques dizaines d'octets) et sont décomptés ; un
 * contenu de vaisseau ou un lot de blocs modifiés attend d'avoir ses jetons. Sur toute fenêtre d'une seconde, un observateur
 * reçoit donc au plus la réserve plus une seconde de remplissage, soit 256 Kio (le plafond du plan), et 128 Kio/s en régime
 * établi. Un contenu de plus de {@value #MAX_CONTENTS_BYTES} octets n'est jamais montré (vaisseau trop grand pour un fantôme :
 * de l'ordre de 5 000 à 10 000 blocs selon la variété des blocs).
 */
public final class GhostSettings {
	/** Rayon des fantômes (blocs) : bornes et valeur par défaut (D6). */
	public static final int MIN_RADIUS = 128;
	public static final int MAX_RADIUS = 512;
	public static final int DEFAULT_RADIUS = 256;
	/** Au plus ce nombre de vaisseaux et de joueurs fantômes par observateur, les plus proches d'abord (D6). */
	public static final int MAX_SHIPS = 16;
	public static final int MAX_PLAYERS = 16;
	/** Sélection refaite tous les {@value} ticks (et tout de suite après un changement de niveau dans la pile). */
	public static final int SELECTION_INTERVAL_TICKS = 10;
	/** Pose (vaisseau) ou état (joueur) renvoyé au moins tous les {@value} ticks même s'il n'a pas changé. */
	public static final int HEARTBEAT_TICKS = 20;
	/** Débit établi par observateur (octets par seconde) et réserve du seau à jetons : 256 Kio au plus sur une seconde. */
	public static final int BYTES_PER_SECOND = 128 * 1024;
	public static final int BURST_BYTES = 128 * 1024;
	/** Plafond du plan : octets au plus sur toute fenêtre d'une seconde (réserve plus une seconde de remplissage). */
	public static final int MAX_BYTES_PER_WINDOW = BURST_BYTES + BYTES_PER_SECOND;
	/** Taille maximale du contenu d'un vaisseau fantôme (blocs encodés, octets). */
	public static final int MAX_CONTENTS_BYTES = 128 * 1024;
	/**
	 * Vaisseau refusé comme trop grand : s'il est modifié (de quelque façon que ce soit), il est réencodé au plus une fois tous
	 * les {@value} ticks.
	 */
	public static final int OVERSIZED_RECHECK_TICKS = 200;
	/** Client : un fantôme sans nouvelle depuis ce nombre de ticks disparaît (le battement est de 20 ticks). */
	public static final int CLIENT_TIMEOUT_TICKS = 60;
	/** Client : un fantôme dont l'entité réelle est attendue (passage) reste dessiné au plus ce nombre de ticks. */
	public static final int CLIENT_AWAIT_REAL_TICKS = 40;

	private static int radius = clampRadius(Integer.getInteger("spacecraft.ghostRadius", DEFAULT_RADIUS));

	private GhostSettings() {
	}

	/** Rayon courant des fantômes (blocs, de part et d'autre d'une frontière). */
	public static int radius() {
		return radius;
	}

	/** Change le rayon (borné) et renvoie la valeur retenue. */
	public static int setRadius(int blocks) {
		radius = clampRadius(blocks);
		return radius;
	}

	public static int clampRadius(int blocks) {
		return Math.clamp(blocks, MIN_RADIUS, MAX_RADIUS);
	}
}
