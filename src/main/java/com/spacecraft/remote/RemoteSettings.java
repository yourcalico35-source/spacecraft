package com.spacecraft.remote;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « commande à distance » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}).
 * <ul>
 *   <li>{@link #ENABLED} : 1 (défaut) permet de prendre la main d'un drone à distance ; 0 refuse toute prise en main et met fin aux
 *       sessions en cours au tick suivant ;</li>
 *   <li>{@link #FAR_VIEW} (lot 3) : 1 (défaut), vue déportée jusqu'à la portée de l'antenne ({@link RemoteView}) ; 0, repli sans
 *       aucun mixin de vue actif : la prise en main est refusée au-delà de la distance de vue du corps, et une session finit quand le
 *       drone en sort. Passer à 0 ferme les vues ouvertes au tick suivant (le suivi revient au corps) ; repasser à 1 les rouvre.</li>
 *   <li>{@link #MAX_AUTOPILOTS_PER_OWNER} (lot 5) : pilotes automatiques engagés en même temps au plus par propriétaire (vaisseaux
 *       chargés ; drone sans propriétaire : par joueur qui l'engage), 8 par défaut ; au-delà, l'engagement est refusé ;</li>
 *   <li>{@link #AUTOPILOT_KEEP_RANGE} (lot 5, Q1) : un drone sous pilote automatique garde ses chunks tant qu'un joueur de son
 *       équipage connecté est dans son niveau à cette distance au plus (m), 2 000 par défaut ; en multijoueur, un drone sans
 *       propriétaire ne les garde jamais.</li>
 * </ul>
 */
public final class RemoteSettings {
	/** Nom du réglage qui permet la commande à distance. */
	public static final String ENABLED_NAME = "remote.enabled";
	public static final IntSetting ENABLED = new IntSetting(ENABLED_NAME, 1, 0, 1, "config.spacecraft.remote.enabled");
	/** Nom du réglage de la vue déportée. */
	public static final String FAR_VIEW_NAME = "remote.far_view";
	public static final IntSetting FAR_VIEW = new IntSetting(FAR_VIEW_NAME, 1, 0, 1, "config.spacecraft.remote.far_view");

	/** Nom du plafond des pilotes automatiques par propriétaire. */
	public static final String MAX_AUTOPILOTS_PER_OWNER_NAME = "remote.max_autopilots_per_owner";
	public static final IntSetting MAX_AUTOPILOTS_PER_OWNER = new IntSetting(MAX_AUTOPILOTS_PER_OWNER_NAME, 8, 0, 256,
		"config.spacecraft.remote.max_autopilots_per_owner");
	/** Nom de la distance de l'équipage qui garde les chunks d'un drone sous pilote automatique. */
	public static final String AUTOPILOT_KEEP_RANGE_NAME = "remote.autopilot_keep_range";
	public static final IntSetting AUTOPILOT_KEEP_RANGE = new IntSetting(AUTOPILOT_KEEP_RANGE_NAME, 2000, 0, 30_000_000,
		"config.spacecraft.remote.autopilot_keep_range");

	public static final List<IntSetting> ALL = List.of(ENABLED, FAR_VIEW, MAX_AUTOPILOTS_PER_OWNER, AUTOPILOT_KEEP_RANGE);

	private RemoteSettings() {
	}

	/** La commande à distance est-elle permise sur ce serveur ? */
	public static boolean enabled() {
		return ENABLED.get() != 0;
	}

	/** La vue déportée est-elle permise (sinon, repli : la session vaut dans la distance de vue du corps) ? */
	public static boolean farView() {
		return FAR_VIEW.get() != 0;
	}
}
