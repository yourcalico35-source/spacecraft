package com.spacecraft.content.block.life;

import java.util.Locale;

/** État d'une bouche d'aération (P7_DESIGN §8.3), affiché au clic ; clé de langue {@code message.spacecraft.vent.status.*}. */
public enum VentStatus {
	PRESSURIZING,
	FULL,
	DEPRESSURIZING,
	EMPTY,
	/** Dépressurisation à l'air libre respirable : l'O2 de l'atmosphère remplit les réservoirs. */
	INTAKE,
	NOT_AIRTIGHT,
	TOO_LARGE,
	/** La sortie d'air est contre une paroi. */
	BLOCKED,
	PENDING,
	NO_NETWORK,
	NO_OXYGEN,
	TANKS_FULL,
	UNPOWERED,
	NOT_FUNCTIONAL,
	/** À l'arrêt (marche/arrêt commun, P9 lot S). */
	OFF;

	public String translationKey() {
		return "message.spacecraft.vent.status." + name().toLowerCase(Locale.ROOT);
	}
}
