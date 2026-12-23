package com.spacecraft.client.network;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.network.payload.VersionCheckPayload;
import java.util.Objects;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;

/**
 * Contrôle de version côté client (docs/ARCHITECTURE.md §5) : à l'annonce du serveur, en phase de configuration, le client répond
 * avec son empreinte et son build ; le serveur décide. Le client ne bloque jamais de lui-même : un serveur sans le mod, ou sans
 * le contrôle, n'envoie rien et la connexion continue.
 */
public final class ClientVersionCheck {
	private ClientVersionCheck() {
	}

	public static void initialize() {
		register();
	}

	/** Annonce le canal du contrôle aux serveurs (récepteur global de configuration). */
	public static void register() {
		ClientConfigurationNetworking.registerGlobalReceiver(VersionCheckPayload.TYPE, ClientVersionCheck::onServerAnnouncement);
	}

	/** Retire le récepteur : le jeu se présente comme un client d'avant le contrôle (test client). */
	public static void unregister() {
		ClientConfigurationNetworking.unregisterGlobalReceiver(VersionCheckPayload.TYPE);
	}

	private static void onServerAnnouncement(VersionCheckPayload server, ClientConfigurationNetworking.Context context) {
		if (TestHooks.clientVersionSilent()) {
			return;
		}
		LocalVersion.Identity local = LocalVersion.get();
		String fingerprint = Objects.requireNonNullElse(TestHooks.clientVersionFingerprint(), local.fingerprint());
		String build = Objects.requireNonNullElse(TestHooks.clientVersionBuild(), local.build());
		// Texte du serveur rendu sûr avant d'être journalisé : il n'est jamais interprété.
		SpaceCraft.LOGGER.info("Contrôle de version : serveur SpaceCraft {} (empreinte {}), ce jeu {} (empreinte {})",
			VersionCheck.displayBuild(server.build()), VersionCheck.shortFingerprint(server.fingerprint()), VersionCheck.displayBuild(build),
			VersionCheck.shortFingerprint(fingerprint));
		context.responseSender().sendPacket(new VersionCheckPayload(fingerprint, build));
	}
}
