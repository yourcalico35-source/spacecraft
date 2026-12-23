package com.spacecraft.ship.limit;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « vaisseaux » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}).
 * {@link #DEFAULT_LIMIT} : vaisseaux et bases par joueur quand son grade n'en fixe pas (méta LuckPerms
 * {@value ShipLimits#META_KEY}, {@link ShipLimits}) ; 0 : pas de limite, le défaut, pour que rien ne change tant que
 * l'administrateur n'a rien réglé. Baisser la limite ne supprime ni ne gèle aucun vaisseau ni aucune base : seule une nouvelle
 * création est refusée.
 */
public final class ShipLimitSettings {
	/** Nom du réglage de la limite par défaut. */
	public static final String DEFAULT_LIMIT_NAME = "ships.default_limit";
	public static final IntSetting DEFAULT_LIMIT = new IntSetting(DEFAULT_LIMIT_NAME, 0, 0, 1000, "config.spacecraft.ships.default_limit");

	public static final List<IntSetting> ALL = List.of(DEFAULT_LIMIT);

	private ShipLimitSettings() {
	}
}
