package com.spacecraft.forcefield;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « champ de force » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings},
 * docs/SHIELD_FIELD_DESIGN.md).
 */
public final class ForceFieldSettings {
	/** Plus grand côté jamais permis : borne de {@link #MAX_SIDE}, et celle du client, qui ne connaît pas le réglage du serveur. */
	public static final int SIDE_LIMIT = 64;
	/** Puissance d'une case de voile. */
	public static final IntSetting WATTS_PER_BLOCK = setting("watts_per_block", 1_000, 0, 1_000_000);
	/** Plus grand côté d'un passage (blocs). */
	public static final IntSetting MAX_SIDE = setting("max_side", 48, 1, SIDE_LIMIT);
	/** Temps pendant lequel un champ tient encore sans électricité. */
	public static final IntSetting RESERVE_SECONDS = setting("reserve_seconds", 3, 0, 60);

	public static final List<IntSetting> ALL = List.of(WATTS_PER_BLOCK, MAX_SIDE, RESERVE_SECONDS);

	private ForceFieldSettings() {
	}

	private static IntSetting setting(String name, int defaultValue, int min, int max) {
		return new IntSetting("force_field." + name, defaultValue, min, max, "config.spacecraft.force_field." + name);
	}

	/** Puissance (MW) d'un voile de {@code cells} cases. */
	static double demandMw(int cells) {
		return cells * (double) WATTS_PER_BLOCK.get() / 1_000_000.0;
	}
}
