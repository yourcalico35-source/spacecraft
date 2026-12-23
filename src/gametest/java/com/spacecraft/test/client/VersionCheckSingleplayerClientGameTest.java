package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

/**
 * Contrôle de version en partie solo (docs/ARCHITECTURE.md §5) : l'hôte, qui a le même jar que son serveur intégré, n'est pas
 * contrôlé. De la création du monde à l'entrée en jeu, aucune ligne « Contrôle de version » au journal du mod (ni le serveur
 * intégré ni le client ne s'en occupent), aucun message du contrôle dans le chat, et le joueur entre en jeu comme avant le
 * contrôle. Les invités d'un monde ouvert au réseau local, eux, sont contrôlés (non testé : un seul client par lancement).
 */
public class VersionCheckSingleplayerClientGameTest implements FabricClientGameTest {
	/** Début de toutes les lignes du contrôle au journal, côté serveur comme côté client. */
	private static final String VERSION_LOG = "Contrôle de version";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		// Appender posé sur la configuration qui sert déjà le journal du mod, filtré par nom (voir L2EquivalenceClientGameTest).
		List<String> lines = new CopyOnWriteArrayList<>();
		String name = SpaceCraft.LOGGER.getName();
		Logger logger = (Logger) LogManager.getLogger(name);
		LoggerConfig config = logger.getContext().getConfiguration().getLoggerConfig(name);
		AbstractAppender appender = new AbstractAppender("spacecraft-version-check-solo", null, null, true, Property.EMPTY_ARRAY) {
			@Override
			public void append(LogEvent event) {
				String message = event.getMessage().getFormattedMessage();
				if (name.equals(event.getLoggerName()) && message.contains(VERSION_LOG)) {
					lines.add(message);
				}
			}
		};
		appender.start();
		config.addAppender(appender, null, null);
		List<String> keys;
		int players;
		try {
			VersionCheckDedicatedClientGameTest.clearChat(context);
			try (TestSingleplayerContext world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				context.waitTicks(20);
				players = world.getServer().computeOnServer(server -> server.getPlayerList().getPlayers().size());
				keys = context.computeOnClient(VersionCheckDedicatedClientGameTest::chatKeys);
			}
		} finally {
			config.removeAppender(appender.getName());
			appender.stop();
		}
		if (players != 1) {
			throw new AssertionError("Hôte absent de sa partie solo : " + players + " joueurs");
		}
		if (keys.stream().anyMatch(VersionCheckDedicatedClientGameTest.VERSION_KEYS::contains)) {
			throw new AssertionError("Message du contrôle de version en partie solo : " + keys);
		}
		if (!lines.isEmpty()) {
			throw new AssertionError("Contrôle de version de l'hôte d'une partie solo : " + lines);
		}
		SpaceCraft.LOGGER.info("[VersionCheck] partie solo : hôte en jeu, aucun contrôle ni message");
	}
}
