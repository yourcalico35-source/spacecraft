package com.spacecraft.remote.autopilot;

import com.mojang.serialization.Codec;
import java.util.Locale;
import net.minecraft.util.StringRepresentable;

/**
 * Raison de la dernière coupure du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5), montrée à l'écran de la commande et
 * annoncée à qui l'a engagé ; sauvegardée par son nom. Chaque raison a son message ({@link #messageKey}) et son état d'écran
 * ({@link #statusKey}).
 */
public enum AutopilotStop implements StringRepresentable {
	/** Dernier point atteint (aller simple, retour d'un aller-retour). */
	ARRIVED,
	/** Coupé à l'écran de la commande. */
	MANUAL,
	/** Le commandant a donné une entrée de mouvement. */
	PILOT_INPUT,
	/** Les amortisseurs ont été basculés. */
	DAMPENERS,
	/** La commande est éteinte. */
	CONTROL_OFF,
	/** La commande est endommagée sous son seuil critique. */
	CONTROL_BROKEN,
	/** La commande n'est plus alimentée. */
	UNPOWERED,
	/**
	 * Le vaisseau est figé (groupe statique, relié à une station) ou devenu un membre passif d'un groupe dynamique ; le membre de
	 * commande d'un groupe dynamique vole (revue du lot 6, M-8).
	 */
	DOCKED,
	/** Transit orbital. */
	TRANSIT,
	/** Le pilote automatique d'une autre commande du vaisseau a été engagé. */
	REPLACED,
	/** La poussée ne porte pas le vaisseau (vers le haut en gravité) ou ne peut pas le freiner vers le but. */
	INSUFFICIENT_THRUST,
	/** Aucun point au parcours. */
	NO_WAYPOINTS,
	/** Le point courant est dans une autre dimension que le vaisseau. */
	WRONG_DIMENSION,
	/** La commande n'est plus à bord d'un vaisseau (fusion dans une station). */
	NO_SHIP,
	/** Coupé par le serveur ou un mod ({@code AutopilotController#disengage} : vaisseau rangé). */
	EXTERNAL,
	/** À la reprise, le plafond par propriétaire est atteint (revue du lot 5, I-3). */
	CAP,
	/** Commande à distance désactivée sur le serveur ({@code remote.enabled = 0}, revue du lot 5, I-3). */
	DISABLED,
	/** La commande n'est plus à bord du vaisseau qui l'a engagée : copiée, partie avec un morceau, fusionnée (revue du lot 5, I-4). */
	OTHER_SHIP,
	/** Mode cible (lot 7) : la commande n'a plus de cible verrouillée. */
	NO_TARGET,
	/** Mode cible : le verrou a expiré (60 s sans balayage qui touche la cible). */
	TARGET_EXPIRED,
	/** Mode cible : le vaisseau visé a disparu (détruit, rangé, retiré). */
	TARGET_LOST,
	/** Mode cible : la cible est dans un autre niveau. */
	TARGET_OTHER_LEVEL,
	/** Mode cible : la cible est à plus de 2 km de la commande. */
	TARGET_TOO_FAR,
	/** Mode cible : la cible est une grille du même équipage et le tir ami est désactivé sur le serveur. */
	TARGET_FRIENDLY,
	/** Mode cible : la cible fait partie de la construction du drone (lui-même, ou un vaisseau amarré). */
	TARGET_SELF,
	/** Mode cible : les armes sont désactivées sur le serveur (multijoueur ; jamais en solo). */
	WEAPONS_OFF;

	public static final Codec<AutopilotStop> CODEC = StringRepresentable.fromEnum(AutopilotStop::values);

	@Override
	public String getSerializedName() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** Message de la coupure (argument : nom du drone). */
	public String messageKey() {
		return "message.spacecraft.autopilot.stop." + getSerializedName();
	}

	/** État court montré à l'écran de la commande. */
	public String statusKey() {
		return "gui.spacecraft.autopilot.stop." + getSerializedName();
	}
}
