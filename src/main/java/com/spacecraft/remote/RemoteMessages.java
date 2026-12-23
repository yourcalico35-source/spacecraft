package com.spacecraft.remote;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Messages au joueur de la commande à distance, du pilote automatique et de la caméra (revue du lot 6, B-1) : refus, liaisons, fins,
 * verrous. Règle du joueur : aucun message ne recouvre un panneau ; la barre d'action passe sous le panneau SHIP, ces messages vont donc
 * tous dans le chat. Seule voie d'envoi du chantier. Thread du serveur.
 */
public final class RemoteMessages {
	private RemoteMessages() {
	}

	/** Dit {@code message} au joueur, dans le chat. */
	public static void tell(ServerPlayer player, Component message) {
		player.sendSystemMessage(message);
	}
}
