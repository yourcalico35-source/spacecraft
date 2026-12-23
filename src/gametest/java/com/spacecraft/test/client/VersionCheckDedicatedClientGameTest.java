package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.network.ClientVersionCheck;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.test.VersionCheckGameTests;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;

/**
 * Contrôle de version à la connexion sur un vrai serveur dédié (docs/ARCHITECTURE.md §5 ; captures dans
 * build/run/clientGameTest/screenshots, jeu en français). Le serveur du harnais partage le jar du client : un client d'une autre
 * version est joué par les crochets de {@link TestHooks} (annonce falsifiée, client muet), un client d'avant le contrôle en
 * retirant son récepteur de configuration.
 * <ol>
 *   <li>Annonces identiques : connexion, aucun message du contrôle dans le chat.</li>
 *   <li>Build différent, même empreinte : connexion et avertissement dans le chat, avec les deux builds
 *       ({@code version_01_avertissement_chat}).</li>
 *   <li>Empreinte différente : refus, message « Version de SpaceCraft incompatible » sur l'écran de déconnexion
 *       ({@code version_02_deconnexion_incompatible}).</li>
 *   <li>Client sans le canal du contrôle : refus « Ce serveur demande SpaceCraft » ({@code version_03_deconnexion_sans_controle}).</li>
 *   <li>Client muet : refus au bout du délai, raccourci à 2 s pour le test ({@code version_04_deconnexion_delai}).</li>
 *   <li>Même empreinte que le serveur dédié des GameTests serveur (voir la limite ci-dessous).</li>
 * </ol>
 * Chaque message porte le texte anglais complet de repli, lisible par un client sans les clés du mod.
 *
 * <p><b>Limite.</b> Le serveur « dédié » du harnais tourne dans la JVM du client : il partage ses registres et son empreinte
 * déjà calculée, donc l'étape 1 ne prouve pas qu'un vrai serveur dédié calcule la même empreinte que le client. L'étape 6 le
 * vérifie contre l'empreinte écrite par {@code VersionCheckGameTests} (GameTests serveur : serveur dédié seul dans sa JVM, sans
 * le code client) dans {@code build/} ; elle échoue si ce fichier manque, avec la commande à lancer. Le fichier vient du dernier
 * lancement des GameTests serveur : l'égalité porte sur le build qui l'a écrit (indiqué dans le journal s'il diffère).
 */
public class VersionCheckDedicatedClientGameTest implements FabricClientGameTest {
	/** Empreinte d'une autre version : bien formée, différente de toute vraie empreinte. */
	private static final String OTHER_FINGERPRINT = "0".repeat(VersionCheck.FINGERPRINT_LENGTH);
	private static final String OTHER_BUILD = "0.0.9 (deadbeef)";
	private static final long TEST_TIMEOUT_MILLIS = 2_000L;
	static final List<String> VERSION_KEYS = List.of(VersionCheck.KEY_INCOMPATIBLE, VersionCheck.KEY_REQUIRED,
		VersionCheck.KEY_TIMEOUT, VersionCheck.KEY_BUILD_DIFFERS);
	/** Commande qui écrit l'empreinte du serveur dédié (aussi lancée par le build complet). */
	private static final String SERVER_GAME_TESTS_COMMAND =
		"./gradlew.bat runGameTest \"-PgameTests=spacecraft-test:version_check_game_tests_*\"";
	/** Attente maximale d'un refus, en ticks (le délai du test compris). */
	private static final int REFUSAL_TICKS = 20 * 30;
	/** Essais d'une connexion refusée dont la raison a été perdue par le client vanilla (voir {@link #refusedConnection}). */
	private static final int REFUSAL_ATTEMPTS = 3;
	private static final String GENERIC_DISCONNECT_KEY = "multiplayer.disconnect.generic";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.runOnClient(minecraft -> setLanguage(minecraft, "fr_fr"));
		try (TestDedicatedServerContext server = context.worldBuilder().createServer()) {
			String serverBuild = server.computeOnServer(s -> LocalVersion.get().build());
			identical(context, server);
			buildDiffers(context, server, serverBuild);
			incompatible(context, server, serverBuild);
			withoutCheck(context, server, serverBuild);
			silent(context, server, serverBuild);
			sameFingerprintAsDedicatedServer();
		} finally {
			TestHooks.setClientVersionAnnouncement(null, null);
			TestHooks.setClientVersionSilent(false);
			TestHooks.setVersionCheckTimeoutMillis(0);
			context.runOnClient(minecraft -> setLanguage(minecraft, language));
		}
	}

	// --- Étapes ------------------------------------------------------------------------------------------------

	/** Étape 1 : même jar des deux côtés, connexion sans aucun message du contrôle. */
	private static void identical(ClientGameTestContext context, TestDedicatedServerContext server) {
		clearChat(context);
		try (TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			context.waitTicks(20);
			List<String> keys = context.computeOnClient(VersionCheckDedicatedClientGameTest::chatKeys);
			if (keys.stream().anyMatch(VERSION_KEYS::contains)) {
				throw new AssertionError("Message du contrôle de version alors que les jars sont identiques : " + keys);
			}
			if (server.computeOnServer(s -> s.getPlayerList().getPlayers().size()) != 1) {
				throw new AssertionError("Joueur absent du serveur après une connexion compatible");
			}
		}
	}

	/** Étape 2 : build annoncé différent, même empreinte : connexion, avertissement dans le chat. */
	private static void buildDiffers(ClientGameTestContext context, TestDedicatedServerContext server, String serverBuild) {
		clearChat(context);
		TestHooks.setClientVersionAnnouncement(null, OTHER_BUILD);
		try (TestDedicatedServerConnection connection = server.connect()) {
			connection.waitForChunksRender();
			context.waitFor(minecraft -> chatMessage(minecraft, VersionCheck.KEY_BUILD_DIFFERS) != null, 100);
			Component warning = context.computeOnClient(minecraft -> chatMessage(minecraft, VersionCheck.KEY_BUILD_DIFFERS));
			checkMessage(warning, VersionCheck.KEY_BUILD_DIFFERS, VersionCheck.EN_BUILD_DIFFERS,
				"Versions de SpaceCraft différentes mais compatibles", serverBuild, OTHER_BUILD);
			if (server.computeOnServer(s -> s.getPlayerList().getPlayers().size()) != 1) {
				throw new AssertionError("Joueur refusé alors que les versions sont compatibles");
			}
			context.waitTicks(2);
			shot(context, "version_01_avertissement_chat");
		} finally {
			TestHooks.setClientVersionAnnouncement(null, null);
		}
	}

	/** Étape 3 : empreinte annoncée différente : refus, message clair sur l'écran de déconnexion. */
	private static void incompatible(ClientGameTestContext context, TestDedicatedServerContext server, String serverBuild) {
		TestHooks.setClientVersionAnnouncement(OTHER_FINGERPRINT, OTHER_BUILD);
		try {
			Component reason = refusedConnection(context, server);
			checkMessage(reason, VersionCheck.KEY_INCOMPATIBLE, VersionCheck.EN_INCOMPATIBLE, "Version de SpaceCraft incompatible", serverBuild,
				OTHER_BUILD);
			shot(context, "version_02_deconnexion_incompatible");
		} finally {
			TestHooks.setClientVersionAnnouncement(null, null);
			context.setScreen(TitleScreen::new);
		}
	}

	/** Étape 4 : client sans le canal du contrôle (ancien SpaceCraft) : refus « Ce serveur demande SpaceCraft ». */
	private static void withoutCheck(ClientGameTestContext context, TestDedicatedServerContext server, String serverBuild) {
		context.runOnClient(minecraft -> ClientVersionCheck.unregister());
		try {
			Component reason = refusedConnection(context, server);
			checkMessage(reason, VersionCheck.KEY_REQUIRED, VersionCheck.EN_REQUIRED, "Ce serveur demande SpaceCraft", serverBuild);
			shot(context, "version_03_deconnexion_sans_controle");
		} finally {
			context.runOnClient(minecraft -> ClientVersionCheck.register());
			context.setScreen(TitleScreen::new);
		}
	}

	/** Étape 5 : client muet : refus au bout du délai (raccourci pour le test). */
	private static void silent(ClientGameTestContext context, TestDedicatedServerContext server, String serverBuild) {
		TestHooks.setClientVersionSilent(true);
		TestHooks.setVersionCheckTimeoutMillis(TEST_TIMEOUT_MILLIS);
		try {
			long start = System.nanoTime();
			Component reason = refusedConnection(context, server);
			long waitedMillis = (System.nanoTime() - start) / 1_000_000L;
			checkMessage(reason, VersionCheck.KEY_TIMEOUT, VersionCheck.EN_TIMEOUT, "Pas de réponse au contrôle de version", serverBuild);
			if (waitedMillis < TEST_TIMEOUT_MILLIS) {
				throw new AssertionError("Refus avant la fin du délai : " + waitedMillis + " ms");
			}
			shot(context, "version_04_deconnexion_delai");
		} finally {
			TestHooks.setClientVersionSilent(false);
			TestHooks.setVersionCheckTimeoutMillis(0);
			context.setScreen(TitleScreen::new);
		}
	}

	/** Étape 6 : l'empreinte du client est celle d'un vrai serveur dédié du même build (fichier des GameTests serveur). */
	private static void sameFingerprintAsDedicatedServer() {
		LocalVersion.Identity client = LocalVersion.get();
		String buildDir = System.getProperty("spacecraft.buildDir");
		if (buildDir == null) {
			throw new AssertionError("spacecraft.buildDir absent : lancer ce test par Gradle (runClientGameTest)");
		}
		Path file = Path.of(buildDir).resolve(VersionCheckGameTests.DEDICATED_SERVER_FILE);
		if (!Files.isRegularFile(file)) {
			throw new AssertionError("Empreinte du serveur dédié absente (" + file + ") : lancer d'abord les GameTests serveur, "
				+ SERVER_GAME_TESTS_COMMAND + " (ou le build complet)");
		}
		Properties server = new Properties();
		try (InputStream in = Files.newInputStream(file)) {
			server.load(in);
		} catch (IOException e) {
			throw new AssertionError("Empreinte du serveur dédié illisible : " + file, e);
		}
		String serverFingerprint = server.getProperty("fingerprint");
		String serverBuild = server.getProperty("build");
		if (!client.fingerprint().equals(serverFingerprint)) {
			if (!client.build().equals(serverBuild)) {
				throw new AssertionError("Empreinte du serveur dédié d'un autre build (" + serverBuild + ", ce client " + client.build()
					+ ") et différente : relancer " + SERVER_GAME_TESTS_COMMAND);
			}
			throw new AssertionError("Le client et le serveur dédié du même build " + client.build() + " ne calculent pas la même "
				+ "empreinte : client " + client.fingerprint() + ", serveur " + serverFingerprint);
		}
		if (!client.build().equals(serverBuild)) {
			SpaceCraft.LOGGER.warn("[VersionCheck] empreinte du serveur dédié écrite par le build {} (ce client : {}) : égales",
				serverBuild, client.build());
		}
		SpaceCraft.LOGGER.info("[VersionCheck] client et serveur dédié (JVM séparée) : même empreinte {}", client.fingerprint());
	}

	// --- Aides -------------------------------------------------------------------------------------------------

	/**
	 * Connexion refusée par le serveur ; renvoie la raison affichée par l'écran de déconnexion. Une course du client vanilla peut
	 * remplacer cette raison par « Déconnecté(e) » ({@code multiplayer.disconnect.generic}) :
	 * {@code ClientCommonPacketListenerImpl#handleDisconnect} tourne sur le fil réseau et appelle {@code Connection#disconnect}, qui
	 * ferme le canal et attend sa fermeture avant d'écrire {@code disconnectionDetails} ; le fil de rendu qui voit le canal fermé
	 * entre-temps affiche l'écran sans raison. Cette course ne tient pas au transport (ce test passe déjà par TCP), elle touche tous
	 * les refus de vanilla (liste blanche, bannissement), et reste rare en jeu ; le journal du serveur garde toujours la raison.
	 * Seul ce cas est retenté, au plus {@link #REFUSAL_ATTEMPTS} fois ; toute autre raison est renvoyée telle quelle.
	 */
	private static Component refusedConnection(ClientGameTestContext context, TestDedicatedServerContext server) {
		for (int attempt = 1; ; attempt++) {
			Component reason = refusedConnectionOnce(context, server);
			boolean lost = reason.getContents() instanceof TranslatableContents translatable && translatable.getKey().equals(GENERIC_DISCONNECT_KEY);
			if (!lost || attempt == REFUSAL_ATTEMPTS) {
				return reason;
			}
			SpaceCraft.LOGGER.info("[VersionCheck] raison du refus perdue par le client vanilla (essai {}), nouvelle connexion", attempt);
			context.setScreen(TitleScreen::new);
		}
	}

	/**
	 * Connexion au serveur du harnais comme {@code TestDedicatedServerContext#connect}, sans attendre le monde : le serveur doit la
	 * refuser. Renvoie la raison affichée par l'écran de déconnexion.
	 */
	private static Component refusedConnectionOnce(ClientGameTestContext context, TestDedicatedServerContext server) {
		// Joueur de la connexion précédente retiré : le compte de joueurs vérifié après le refus ne porte que sur celle-ci.
		server.waitFor(s -> s.getPlayerList().getPlayers().isEmpty(), 100);
		String address = "localhost:" + server.computeOnServer(MinecraftServer::getPort);
		context.runOnClient(minecraft -> ConnectScreen.startConnecting(minecraft.gui.screen(), minecraft, ServerAddress.parseString(address),
			new ServerData("localhost", address, ServerData.Type.OTHER), false, null));
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof DisconnectedScreen, REFUSAL_TICKS);
		if (server.computeOnServer(s -> s.getPlayerList().getPlayers().size()) != 0) {
			throw new AssertionError("Joueur entré en jeu malgré le refus");
		}
		context.waitTicks(2);
		return context.computeOnClient(minecraft -> {
			try {
				Field field = DisconnectedScreen.class.getDeclaredField("details");
				field.setAccessible(true);
				return ((DisconnectionDetails) field.get(minecraft.gui.screen())).reason();
			} catch (ReflectiveOperationException e) {
				throw new AssertionError("Raison de la déconnexion illisible", e);
			}
		});
	}

	/**
	 * Message traduisible attendu : clé, texte anglais de repli complet (client sans les clés), texte français affiché, arguments
	 * (builds) dans l'ordre.
	 */
	private static void checkMessage(@Nullable Component message, String key, String fallback, String frenchStart, String... args) {
		if (message == null || !(message.getContents() instanceof TranslatableContents translatable) || !translatable.getKey().equals(key)) {
			throw new AssertionError("Message " + key + " attendu, reçu : " + message);
		}
		if (!fallback.equals(translatable.getFallback())) {
			throw new AssertionError("Texte de repli de " + key + " : " + translatable.getFallback());
		}
		List<String> actual = Arrays.stream(translatable.getArgs()).map(arg -> arg instanceof Component component ? component.getString()
			: String.valueOf(arg)).toList();
		if (!actual.equals(List.of(args))) {
			throw new AssertionError("Arguments de " + key + " : " + actual + " au lieu de " + List.of(args));
		}
		String shown = message.getString();
		if (!shown.startsWith(frenchStart)) {
			throw new AssertionError("Texte affiché de " + key + " (français attendu) : " + shown);
		}
	}

	/** Langue du jeu changée sans recharger les ressources (seulement les traductions) ; les options ne sont pas touchées. */
	private static void setLanguage(Minecraft minecraft, String code) {
		minecraft.getLanguageManager().setSelected(code);
		minecraft.getLanguageManager().onResourceManagerReload(minecraft.getResourceManager());
	}

	static void clearChat(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
	}

	/** Capture d'écran sans les notifications de connexion de vanilla. */
	private static void shot(ClientGameTestContext context, String name) {
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, name);
	}

	/** Messages du chat ({@code allMessages}, champ privé de {@link ChatComponent} lu par réflexion), du plus récent au plus ancien. */
	private static List<Component> chat(Minecraft minecraft) {
		try {
			Field field = ChatComponent.class.getDeclaredField("allMessages");
			field.setAccessible(true);
			List<Component> messages = new ArrayList<>();
			for (Object message : (List<?>) field.get(minecraft.gui.hud.getChat())) {
				messages.add(((GuiMessage) message).content());
			}
			return messages;
		} catch (ReflectiveOperationException e) {
			throw new AssertionError("Chat illisible", e);
		}
	}

	private static @Nullable Component chatMessage(Minecraft minecraft, String key) {
		for (Component message : chat(minecraft)) {
			if (message.getContents() instanceof TranslatableContents translatable && translatable.getKey().equals(key)) {
				return message;
			}
		}
		return null;
	}

	static List<String> chatKeys(Minecraft minecraft) {
		List<String> keys = new ArrayList<>();
		for (Component message : chat(minecraft)) {
			collectKeys(message, keys);
		}
		return keys;
	}

	private static void collectKeys(Component component, List<String> into) {
		if (component.getContents() instanceof TranslatableContents translatable) {
			into.add(translatable.getKey());
		}
		component.getSiblings().forEach(sibling -> collectKeys(sibling, into));
	}
}
