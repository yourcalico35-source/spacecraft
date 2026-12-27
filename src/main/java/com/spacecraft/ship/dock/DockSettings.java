package com.spacecraft.ship.dock;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « amarrage » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}).
 * {@link #GRAB_BREAK_FORCE_KN} : force, en kN, que chaque patin d'une saisie (remorquage, P8_DESIGN §5.6) oppose à la poussée
 * du vaisseau saisi ({@link GrabStrain}, {@link GearBreakaway}) ; 3 000 kN par défaut (quatre propulseurs atmosphériques au sol
 * ou six ioniques dans l'espace pour arracher une plaque), 0 : incassable. {@link #EJECT_ITEMS_PER_SECOND} : débit d'un connecteur
 * en mode Éjecter ({@link ConnectorEject}, P8_DESIGN §5.7 bis), 1 280 objets par seconde par défaut (une pile par tick), 0 : mode
 * Éjecter désactivé.
 */
public final class DockSettings {
	/** Nom du réglage de la force de rupture d'une saisie. */
	public static final String GRAB_BREAK_FORCE_NAME = "docking.grab_break_force_kn";
	public static final IntSetting GRAB_BREAK_FORCE_KN = new IntSetting(GRAB_BREAK_FORCE_NAME, 3000, 0, 1_000_000,
		"config.spacecraft.docking.grab_break_force_kn");
	/** Nom du réglage du débit d'éjection d'un connecteur. */
	public static final String EJECT_ITEMS_PER_SECOND_NAME = "connectors.eject_items_per_second";
	public static final IntSetting EJECT_ITEMS_PER_SECOND = new IntSetting(EJECT_ITEMS_PER_SECOND_NAME, (int) ConnectorEject.ITEMS_PER_SECOND, 0,
		12_800, "config.spacecraft.connectors.eject_items_per_second");

	public static final List<IntSetting> ALL = List.of(GRAB_BREAK_FORCE_KN, EJECT_ITEMS_PER_SECOND);

	private DockSettings() {
	}
}
