package com.spacecraft.client.ship;

import com.spacecraft.network.payload.PilotStatusPayload;
import org.jspecify.annotations.Nullable;

/** Dernier état de vaisseau reçu pour le HUD du pilote (thread client). */
public final class ClientPilotStatus {
	private static @Nullable PilotStatusPayload last;

	private ClientPilotStatus() {
	}

	public static void accept(PilotStatusPayload payload) {
		last = payload;
	}

	/** État reçu pour ce vaisseau, ou null (pas encore reçu, ou autre vaisseau). */
	public static @Nullable PilotStatusPayload forShip(int shipId) {
		PilotStatusPayload status = last;
		return status != null && status.shipId() == shipId ? status : null;
	}

	public static void clear() {
		last = null;
	}
}
