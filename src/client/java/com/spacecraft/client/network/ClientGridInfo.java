package com.spacecraft.client.network;

import com.spacecraft.network.payload.GridInfoPayload;
import org.jspecify.annotations.Nullable;

/**
 * Dernier bilan de grille reçu du serveur, pour le menu actuellement ouvert (thread de rendu).
 * Vidé à la fermeture du menu et à la déconnexion : un bilan ne survit pas à son menu.
 */
public final class ClientGridInfo {
	private static @Nullable GridInfoPayload latest;

	private ClientGridInfo() {
	}

	public static void accept(GridInfoPayload payload) {
		latest = payload;
	}

	/** Bilan destiné au menu {@code containerId}, ou null s'il n'est pas encore arrivé. */
	public static @Nullable GridInfoPayload forMenu(int containerId) {
		GridInfoPayload current = latest;
		return current != null && current.containerId() == containerId ? current : null;
	}

	/** Oublie le bilan du menu {@code containerId} (sans toucher à celui d'un menu ouvert entre-temps). */
	public static void clear(int containerId) {
		GridInfoPayload current = latest;
		if (current != null && current.containerId() == containerId) {
			latest = null;
		}
	}

	public static void clear() {
		latest = null;
	}
}
