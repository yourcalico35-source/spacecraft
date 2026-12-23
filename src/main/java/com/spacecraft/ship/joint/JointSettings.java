package com.spacecraft.ship.joint;

/**
 * Réglages serveur des articulations (P9_DESIGN §15, lot 1), posés au lot S. Statiques comme {@code ShipSettings}.
 */
public final class JointSettings {
	/** Un mouvement d'articulation fait contre-tourner le reste du groupe (moment cinétique conservé, D2). */
	public static boolean reactionTorque = true;
	/**
	 * Les convoyeurs (objets et gaz) passent à travers une articulation opérationnelle (base fonctionnelle, tête soudée) : rotor,
	 * charnière et piston relient le réseau de la base à celui de la tête (une foreuse sur un piston remplit les cargos de la
	 * base). L'énergie passe toujours.
	 */
	public static boolean shareConveyors = true;
	/** Échantillons de coque balayés au plus par pas d'articulation, au-delà test grossier par boîtes de section. */
	public static int sweepMaxSamples = 16_384;
	/** Écart maximal (blocs) et angle maximal (degrés) pour attacher une tête libre. */
	public static double attachDistance = 0.35;
	public static double attachAngleDeg = 5.0;
	/** Une base sans tête en fait apparaître une (payée) automatiquement. */
	public static boolean autoHead = true;
	public static int maxJointsPerCluster = 32;

	private JointSettings() {
	}
}
