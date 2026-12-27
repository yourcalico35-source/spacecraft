package com.spacecraft.test.client;

import java.util.Arrays;

/**
 * Filtre facultatif des tests client ({@code -PclientTests=ShipLife,ShipPilot} : débuts de noms de classe). Sans
 * filtre, tous les tests tournent.
 */
final class ClientTestFilter {
	private static final String[] PREFIXES = System.getProperty("spacecraft.clientTests", "").isBlank()
		? new String[0] : System.getProperty("spacecraft.clientTests").split(",");

	private ClientTestFilter() {
	}

	static boolean enabled(Object test) {
		return PREFIXES.length == 0 || named(test);
	}

	/** Le filtre le désigne : bancs de mesure, absents de la campagne complète. */
	static boolean named(Object test) {
		String name = test.getClass().getSimpleName();
		return Arrays.stream(PREFIXES).map(String::trim).anyMatch(name::startsWith);
	}
}
