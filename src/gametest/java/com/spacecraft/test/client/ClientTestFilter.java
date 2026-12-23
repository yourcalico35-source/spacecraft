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
		String name = test.getClass().getSimpleName();
		return PREFIXES.length == 0 || Arrays.stream(PREFIXES).map(String::trim).anyMatch(name::startsWith);
	}
}
