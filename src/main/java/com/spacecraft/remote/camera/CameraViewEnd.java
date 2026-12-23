package com.spacecraft.remote.camera;

/**
 * Raisons de la fin d'une vue de caméra (REMOTE_CONTROL_DESIGN, lot 6 ; complément D13 §3), dans l'ordre du réseau (octet) : ne pas
 * changer l'ordre, seulement ajouter à la fin. Chacune a son message ({@code message.spacecraft.camera.end.*}) ; la sortie demandée et
 * le retour à la vue normale après la dernière caméra n'en affichent pas.
 */
public enum CameraViewEnd {
	/** Le joueur sort de la vue (Maj, {@code EXIT}). */
	EXITED("exited", false),
	/** Après la dernière caméra (ou avant la première), retour à la vue normale. */
	CYCLED("cycled", false),
	/** Caméra cassée, retirée ou sortie de la construction (scission). */
	CAMERA_LOST("camera_lost", true),
	/** Caméra éteinte, non alimentée ou endommagée sous son seuil. */
	CAMERA_OFF("camera_off", true),
	/** Le poste ou la session d'origine n'est plus là (levé, autre poste, session finie). */
	ORIGIN_LOST("origin_lost", true),
	/** Droits sur la caméra perdus. */
	RIGHTS_LOST("rights_lost", true),
	DISCONNECTED("disconnected", false),
	DIMENSION_CHANGED("dimension_changed", true),
	DEATH("death", true),
	SERVER_STOPPING("server_stopping", false),
	/** Lot 6B : plus aucune antenne active de la construction de la caméra ne couvre le corps. */
	LINK_LOST("link_lost", true),
	/** Lot 6B : corps blessé pendant une vue liée. */
	BODY_HURT("body_hurt", true),
	/** Lot 6B : vues liées coupées par le serveur ({@code cameras.linked_view_radius = 0}). */
	LINKED_DISABLED("linked_disabled", true),
	/** Lot 6B : vue lointaine coupée ({@code remote.far_view = 0}) et caméra liée sortie de la vue du corps. */
	OUT_OF_VIEW("out_of_view", true);

	private static final CameraViewEnd[] VALUES = values();
	private final String key;
	private final boolean announced;

	CameraViewEnd(String key, boolean announced) {
		this.key = key;
		this.announced = announced;
	}

	/** Clé du message de fin. */
	public String messageKey() {
		return "message.spacecraft.camera.end." + key;
	}

	/** La fin est-elle annoncée au joueur (dans le chat) ? */
	public boolean announced() {
		return announced;
	}

	/** Raison d'un octet du réseau ; inconnue : sortie demandée. */
	public static CameraViewEnd byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : EXITED;
	}
}
