package com.spacecraft.client.network;

import java.util.ArrayDeque;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Simulateur de latence pour les tests client (P8_DESIGN §15, E4) : retient pendant N ticks client, dans chaque sens, les
 * paquets de la prédiction du pilote : poses et modèles de vol entrants, entrées du pilote sortantes. Inactif par défaut
 * (N = 0 : tout passe tout de suite). Activé par la propriété système {@value #PROPERTY} (nombre de ticks) ou par
 * {@link #setDelayTicks} (tests). Thread du client.
 *
 * <p>L'horloge avance au début de chaque tick du niveau client, avant la collecte de l'entrée du pilote et l'avance des
 * poses : ce qui est dû est livré à ce moment, comme un paquet arrivé entre deux ticks.
 */
public final class ClientLatencySimulator {
	public static final String PROPERTY = "spacecraft.testLatencyTicks";

	private record Held(long release, Runnable action) {
	}

	private static int delayTicks = Math.max(0, Integer.getInteger(PROPERTY, 0));
	private static long clock;
	private static final ArrayDeque<Held> INCOMING = new ArrayDeque<>();
	private static final ArrayDeque<Held> OUTGOING = new ArrayDeque<>();

	private ClientLatencySimulator() {
	}

	/** Latence simulée dans chaque sens (ticks client). */
	public static int delayTicks() {
		return delayTicks;
	}

	/** Change la latence simulée (tests) ; 0 la coupe (ce qui était retenu part au tick suivant). */
	public static void setDelayTicks(int ticks) {
		delayTicks = Math.max(0, ticks);
	}

	/** Paquet entrant (pose, modèle de vol) : traité tout de suite, ou dans N ticks si la latence est simulée. */
	public static void incoming(Runnable delivery) {
		if (delayTicks == 0 && INCOMING.isEmpty()) {
			delivery.run();
		} else {
			INCOMING.addLast(new Held(clock + delayTicks, delivery));
		}
	}

	/** Paquet sortant (entrée du pilote) : envoyé tout de suite, ou dans N ticks si la latence est simulée. */
	public static void outgoing(CustomPacketPayload payload) {
		if (delayTicks == 0 && OUTGOING.isEmpty()) {
			send(payload);
		} else {
			OUTGOING.addLast(new Held(clock + delayTicks, () -> send(payload)));
		}
	}

	/** Début de tick du niveau client : l'horloge avance, ce qui est dû part (sortant) ou est livré (entrant), dans l'ordre. */
	public static void tick() {
		clock++;
		release(OUTGOING);
		release(INCOMING);
	}

	/** Connexion, déconnexion, changement de niveau : rien de retenu ne survit. */
	public static void clear() {
		INCOMING.clear();
		OUTGOING.clear();
	}

	private static void release(ArrayDeque<Held> queue) {
		while (!queue.isEmpty() && (queue.peekFirst().release() <= clock || delayTicks == 0)) {
			queue.removeFirst().action().run();
		}
	}

	private static void send(CustomPacketPayload payload) {
		if (ClientPlayNetworking.canSend(payload.type())) {
			ClientPlayNetworking.send(payload);
		}
	}
}
