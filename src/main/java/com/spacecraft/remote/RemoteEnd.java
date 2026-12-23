package com.spacecraft.remote;

import java.util.Locale;

/**
 * Raisons de fin d'une session distante (REMOTE_CONTROL_DESIGN, lot 2, étape 4). L'ordre des constantes est celui du réseau
 * ({@code RemoteViewPayload}) : ne pas le changer, seulement ajouter à la fin. Chaque raison a son message
 * ({@link #messageKey}).
 */
public enum RemoteEnd {
	/** Le joueur a rendu la main (touche, paquet {@code RELEASE}, commande). */
	RELEASED,
	/** Le corps a été blessé. */
	BODY_HURT,
	/** Le corps est mort. */
	DEATH,
	/** Le joueur s'est déconnecté. */
	DISCONNECTED,
	/** Le corps a changé de dimension. */
	DIMENSION_CHANGED,
	/** Aucune antenne active de la construction du drone ne couvre plus le corps (portée, antenne éteinte, détruite, sans énergie). */
	SIGNAL_LOST,
	/**
	 * La commande à distance est détruite, en chantier, éteinte, ou sans énergie à un bilan connu (drone simulé). Une énergie inconnue,
	 * drone que vanilla ne tique plus, n'en est pas une ({@link #OUT_OF_VIEW}).
	 */
	CONTROL_LOST,
	/** Le drone a quitté le niveau du corps, ou il est retiré, déchargé, rangé, scindé, fusionné ou en transit. */
	DRONE_LOST,
	/** Le joueur n'a plus le droit de piloter le drone (ou le drone n'a plus de propriétaire, protection active). */
	RIGHTS_LOST,
	/** Le joueur est passé en spectateur. */
	SPECTATOR,
	/** Un joueur s'est assis aux commandes du drone : le pilote assis l'emporte. */
	SEATED_PILOT,
	/** Arrêt du serveur. */
	SERVER_STOPPING,
	/** Commande à distance désactivée sur le serveur ({@code remote.enabled = 0}). */
	DISABLED,
	/** Le joueur prend la main d'un autre drone. */
	SWITCHED,
	/** Le corps s'est attaché à la coque d'un vaisseau (debout à bord, revue du lot 2, I-1). */
	ATTACHED,
	/** Le corps a quitté sa monture (poste, siège), ou en a pris une (revue du lot 2, I-1). */
	MOUNT_CHANGED,
	/**
	 * Vue déportée coupée ({@code remote.far_view = 0}) et drone sorti de la distance de vue du corps (lot 3), relevé à chaque tick ; ou
	 * drone que vanilla ne tique plus depuis {@value RemoteRules#UNSIMULATED_TICKS} ticks, son énergie inconnue (revue du build de la
	 * 0.3.0).
	 */
	OUT_OF_VIEW,
	/**
	 * Le corps à pied, ou la monture qui n'est pas un poste du mod (bateau, wagonnet, cheval), est resté plus de
	 * {@value RemoteRules#BODY_DRIFT_TICKS} ticks d'affilée à plus de {@value RemoteRules#BODY_DRIFT} bloc à l'horizontale de sa
	 * position de départ (piston, choc d'un vaisseau, téléportation, dérive ; revues du lot 3, M-f, et du lot 4, I-6). Une chute
	 * verticale ne compte pas ; le corps n'est poussé ni par les entités ni par les fluides pendant la session.
	 */
	BODY_MOVED;

	private static final RemoteEnd[] VALUES = values();

	public static RemoteEnd byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : RELEASED;
	}

	/** Clé du message de fin, envoyé au joueur. */
	public String messageKey() {
		return "message.spacecraft.remote.end." + name().toLowerCase(Locale.ROOT);
	}
}
