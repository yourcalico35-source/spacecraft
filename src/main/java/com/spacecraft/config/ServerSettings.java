package com.spacecraft.config;

import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.combat.VanillaBlockSettings;
import com.spacecraft.forcefield.ForceFieldSettings;
import com.spacecraft.group.GroupSettings;
import com.spacecraft.logic.terminal.TerminalSettings;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.camera.CameraSettings;
import com.spacecraft.shield.ShieldSettings;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockSettings;
import com.spacecraft.ship.limit.ShipLimitSettings;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Registre des réglages serveur de {@code /spacecraft config}, gardés avec le monde ({@link ServerConfigData}). Une famille de
 * réglages (comme {@link GroupSettings}, {@link ShipLimitSettings}, les tailles des vaisseaux {@link ShipSettings#SIZE_SETTINGS},
 * celles des plans {@link BlueprintSettings#SIZE_SETTINGS}, les blocs vanilla {@link VanillaBlockSettings}, l'amarrage
 * {@link DockSettings}, la commande à distance {@link RemoteSettings}, les caméras {@link CameraSettings} ou le terminal {@link TerminalSettings}) expose ses {@link IntSetting} et s'ajoute à {@link #ALL} :
 * la commande n'a pas à changer. Une famille ne lit jamais cette classe (elle est lue par elle : ordre d'initialisation). Valeurs
 * courantes statiques, lues sur le thread du serveur ; remises aux défauts à l'arrêt du serveur.
 */
public final class ServerSettings {
	/** Tous les réglages, dans l'ordre d'affichage. */
	public static final List<IntSetting> ALL = Stream.of(GroupSettings.ALL, ShipLimitSettings.ALL, ShipSettings.SIZE_SETTINGS,
		BlueprintSettings.SIZE_SETTINGS, VanillaBlockSettings.ALL, DockSettings.ALL, RemoteSettings.ALL,
		CameraSettings.ALL, ShieldSettings.ALL, ForceFieldSettings.ALL, TerminalSettings.ALL).flatMap(List::stream).toList();

	private ServerSettings() {
	}

	/** Réglage de ce nom (casse exacte), ou null. */
	public static @Nullable IntSetting find(String name) {
		for (IntSetting setting : ALL) {
			if (setting.name().equals(name)) {
				return setting;
			}
		}
		return null;
	}

	public static List<String> names() {
		return ALL.stream().map(IntSetting::name).toList();
	}

	/** Tous les réglages remis à leur défaut. */
	public static void resetAll() {
		for (IntSetting setting : ALL) {
			setting.reset();
		}
	}

	/** Valeurs courantes qui diffèrent du défaut (ce que garde le monde). */
	public static Map<String, Integer> overrides() {
		Map<String, Integer> overrides = new HashMap<>();
		for (IntSetting setting : ALL) {
			if (setting.get() != setting.defaultValue()) {
				overrides.put(setting.name(), setting.get());
			}
		}
		return overrides;
	}

	/** Applique des valeurs relues : tout le reste revient au défaut (un monde n'hérite pas du précédent). */
	public static void apply(Map<String, Integer> values) {
		resetAll();
		values.forEach((name, value) -> {
			IntSetting setting = find(name);
			if (setting != null && setting.inBounds(value)) {
				setting.set(value);
			}
		});
	}
}
