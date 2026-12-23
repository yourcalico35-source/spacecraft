package com.spacecraft.access;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.ship.ShipOwnership;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.server.players.NameAndId;
import org.jspecify.annotations.Nullable;

/**
 * Façade de fabric-permissions-api (fourni par LuckPerms sur le serveur) : métas (options) et permissions d'un joueur, avec un
 * repli quand l'API est absente (solo, serveur sans LuckPerms) ou cassée. L'API n'est jamais embarquée dans le jar : seule
 * {@link FabricPermissionsImpl} l'importe, et elle n'est appelée que si le mod {@value #MOD_ID} est chargé ; chaque appel attrape
 * {@link RuntimeException} et {@link LinkageError} (API changée), avertit dans le journal (une ligne par minute au plus, avec le
 * nombre d'erreurs tues), puis passe au repli.
 */
public final class FabricPermissions {
	/** Identifiant du mod fabric-permissions-api (embarqué par LuckPerms-Fabric). */
	public static final String MOD_ID = "fabric-permissions-api-v0";
	private static final boolean PRESENT = detect();
	/** Erreurs de l'API : une ligne par minute au plus (gardé par lui-même : les réponses asynchrones viennent d'autres fils). */
	private static final LogThrottle ERROR_LOG = new LogThrottle(LogThrottle.MINUTE);

	private FabricPermissions() {
	}

	private static boolean detect() {
		try {
			return FabricLoader.getInstance().isModLoaded(MOD_ID);
		} catch (RuntimeException | LinkageError e) {
			// Hors du lanceur Fabric (tests unitaires) : pas d'API.
			return false;
		}
	}

	/** L'API est-elle chargée ? */
	public static boolean present() {
		return PRESENT;
	}

	/** Méta (option) {@code key} du joueur connecté, ou vide (absente, API absente ou en erreur). Fil du serveur. */
	public static Optional<String> option(ServerPlayer player, String key) {
		if (!PRESENT) {
			return Optional.empty();
		}
		try {
			Optional<String> value = FabricPermissionsImpl.option(player, key);
			return value == null ? Optional.empty() : value;
		} catch (RuntimeException | LinkageError e) {
			warn(player.level().getServer(), e);
			return Optional.empty();
		}
	}

	/**
	 * Méta {@code key} d'un joueur, en ligne ou non (requête asynchrone de LuckPerms) : vide tout de suite sans l'API ; future en
	 * échec si l'appel lève. Ne jamais attendre le résultat sur le fil du serveur.
	 */
	public static CompletableFuture<Optional<String>> option(MinecraftServer server, UUID player, String key) {
		if (!PRESENT) {
			return CompletableFuture.completedFuture(Optional.empty());
		}
		try {
			CompletableFuture<Optional<String>> future = FabricPermissionsImpl.option(player, key);
			return future == null ? CompletableFuture.completedFuture(Optional.empty()) : future;
		} catch (RuntimeException | LinkageError e) {
			warn(server, e);
			return CompletableFuture.failedFuture(e);
		}
	}

	/**
	 * Le joueur a-t-il la permission {@code node} ? Avec l'API : la réponse de LuckPerms, et à défaut de valeur le niveau
	 * vanilla « maître du jeu » (2). Sans l'API, ou si elle est en erreur : opérateur ({@link ShipOwnership#isOperator}, jamais
	 * un faux joueur). Fil du serveur.
	 */
	public static boolean checkOrGamemaster(ServerPlayer player, String node) {
		if (PRESENT) {
			try {
				return FabricPermissionsImpl.checkOrGamemaster(player, node);
			} catch (RuntimeException | LinkageError e) {
				warn(player.level().getServer(), e);
			}
		}
		return ShipOwnership.isOperator(player);
	}

	/**
	 * Valeur de la permission {@code node} d'un joueur, en ligne ou non (requête asynchrone de LuckPerms) : vrai ou faux si elle est
	 * posée, vide sinon ; sans l'API, vide tout de suite ; future en échec si l'appel lève. Pas de repli ici : celui de
	 * {@link #checkOrGamemaster(ServerPlayer, String)} ({@link #gamemaster}) lit la liste des opérateurs, ce qui se fait sur le fil du
	 * serveur, une fois la réponse revenue (l'API, elle, le calculerait dans un fil de fond). Ne jamais attendre le résultat sur le
	 * fil du serveur.
	 */
	public static CompletableFuture<Optional<Boolean>> permission(MinecraftServer server, UUID player, String node) {
		if (!PRESENT) {
			return CompletableFuture.completedFuture(Optional.empty());
		}
		try {
			CompletableFuture<Optional<Boolean>> future = FabricPermissionsImpl.permission(player, node);
			return future == null ? CompletableFuture.completedFuture(Optional.empty()) : future;
		} catch (RuntimeException | LinkageError e) {
			warn(server, e);
			return CompletableFuture.failedFuture(e);
		}
	}

	/** Niveau vanilla « maître du jeu » (2) du profil, d'après la liste des opérateurs : repli de {@link #permission}. Fil du serveur. */
	public static boolean gamemaster(MinecraftServer server, NameAndId profile) {
		return server.getProfilePermissions(profile).level().isEqualOrHigherThan(PermissionLevel.GAMEMASTERS);
	}

	private static void warn(@Nullable MinecraftServer server, Throwable error) {
		long now = server == null ? 0L : server.getTickCount();
		int suppressed;
		synchronized (ERROR_LOG) {
			if (!ERROR_LOG.shouldLog(now)) {
				return;
			}
			suppressed = ERROR_LOG.takeSuppressed();
		}
		SpaceCraft.LOGGER.warn("fabric-permissions-api présent mais inutilisable ({}) : métas ignorées, permissions des opérateurs à la place "
			+ "(+{} erreur(s) tue(s) depuis la ligne précédente)", error.toString(), suppressed, error);
	}
}
