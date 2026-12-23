package com.spacecraft.tools;

import com.spacecraft.core.definition.BlockDefinitions;
import java.util.Locale;

/** Les trois outils de vaisseau (P9_DESIGN §7) : un bloc chacun, une seule block entity ({@code spacecraft:ship_tool}). */
public enum ShipToolKind {
	/** Foreuse : mine le terrain devant elle, butin dans les cargos par les convoyeurs. */
	DRILL(BlockDefinitions.SHIP_DRILL),
	/** Soudeuse : construit et répare les blocs devant elle avec les composants des cargos. */
	WELDER(BlockDefinitions.SHIP_WELDER),
	/** Meuleuse : démonte les blocs d'autres grilles devant elle, composants dans les cargos. */
	GRINDER(BlockDefinitions.SHIP_GRINDER);

	private static final ShipToolKind[] VALUES = values();

	private final BlockDefinitions.ShipToolDefinition definition;

	ShipToolKind(BlockDefinitions.ShipToolDefinition definition) {
		this.definition = definition;
	}

	public BlockDefinitions.ShipToolDefinition definition() {
		return definition;
	}

	/** Suffixe des clés de traduction ({@code hud.spacecraft.ship.tools.<id>}). */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public static ShipToolKind byOrdinal(int ordinal) {
		return VALUES[Math.floorMod(ordinal, VALUES.length)];
	}
}
