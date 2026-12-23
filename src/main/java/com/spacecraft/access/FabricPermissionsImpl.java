package com.spacecraft.access;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import me.lucko.fabric.api.permissions.v0.Options;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionLevel;

/**
 * Seule classe du mod qui importe fabric-permissions-api ({@code me.lucko}). Elle n'est chargée que si le mod
 * {@value FabricPermissions#MOD_ID} est présent ({@link FabricPermissions}, qui attrape aussi les erreurs de liaison). Le jar de
 * l'API sert à la compilation seulement : jamais embarqué, il est fourni par LuckPerms sur le serveur.
 */
final class FabricPermissionsImpl {
	private FabricPermissionsImpl() {
	}

	static Optional<String> option(ServerPlayer player, String key) {
		return Options.get(player, key);
	}

	static CompletableFuture<Optional<String>> option(UUID player, String key) {
		return Options.get(player, key);
	}

	static boolean checkOrGamemaster(ServerPlayer player, String node) {
		return Permissions.check(player, node, PermissionLevel.GAMEMASTERS);
	}

	/** Joueur en ligne ou non : valeur posée, ou vide (aucune). Rien d'autre n'est calculé dans le fil de la réponse. */
	static CompletableFuture<Optional<Boolean>> permission(UUID player, String node) {
		CompletableFuture<TriState> value = Permissions.getPermissionValue(player, node);
		return value == null ? null : value.thenApply(state -> state == null ? Optional.empty() : Optional.ofNullable(state.getBoxed()));
	}
}
