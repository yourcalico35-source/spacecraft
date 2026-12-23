package com.spacecraft.gps;

import com.spacecraft.core.definition.BlockDefinitions;
import java.util.Locale;

/**
 * Type d'émetteur GPS (P6B_DESIGN §7.2). En v1, balise et antenne ne diffèrent que par la portée, le coût, les composants
 * et l'icône ; l'antenne relais (réception étendue, terminal à distance) viendra en P9. L'ordre est celui du réseau.
 */
public enum TransmitterKind {
	BEACON(BlockDefinitions.BEACON),
	ANTENNA(BlockDefinitions.ANTENNA);

	private static final TransmitterKind[] VALUES = values();
	private final BlockDefinitions.TransmitterDefinition definition;

	TransmitterKind(BlockDefinitions.TransmitterDefinition definition) {
		this.definition = definition;
	}

	public BlockDefinitions.TransmitterDefinition definition() {
		return definition;
	}

	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public static TransmitterKind byOrdinal(int ordinal) {
		return ordinal >= 0 && ordinal < VALUES.length ? VALUES[ordinal] : BEACON;
	}

	/** Portée bornée au type et arrondie au pas de réglage (m). */
	public int clampRange(int range) {
		int step = BlockDefinitions.TRANSMITTER_RANGE_STEP;
		int rounded = Math.round(range / (float) step) * step;
		return Math.clamp(rounded, step, definition.maxRange());
	}
}
