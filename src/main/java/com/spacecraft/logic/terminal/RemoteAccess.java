package com.spacecraft.logic.terminal;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.LogicPermissions;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * Accès à distance par le terminal (P9_DESIGN §6.8, « le terminal fait foi, comme dans SE ») : l'écran d'un bloc ouvert
 * depuis le terminal reste valide hors de portée du bloc tant que l'accès du terminal l'est ({@link TerminalAnchor} : assis
 * au poste, ou point d'accès à portée). Un seul accès par joueur, pour le dernier bloc ouvert ainsi. Lu par
 * {@code SEBlockEntity#stillValid} ({@link #allowsOwnMenu} : jamais depuis une session distante) et {@code BlockConfigMenu#stillValid}.
 *
 * <p>Revue finale (I7) : toutes les {@value #RECHECK_TICKS} ticks au plus, l'accès est revérifié en entier — le bloc est
 * toujours dans la construction de l'ancre, et le joueur a toujours le droit de le commander
 * ({@code LogicPermissions#mayCommand}) ; sinon il est retiré (l'écran se ferme). Thread du serveur.
 */
public final class RemoteAccess {
	/** Intervalle de revérification complète d'un accès (ticks). */
	public static final int RECHECK_TICKS = 10;

	private static final class Grant {
		final WeakReference<SEBlockEntity> target;
		final TerminalAnchor anchor;
		long checked = Long.MIN_VALUE;

		Grant(SEBlockEntity target, TerminalAnchor anchor) {
			this.target = new WeakReference<>(target);
			this.anchor = anchor;
		}
	}

	private static final Map<UUID, Grant> GRANTS = new HashMap<>();

	private RemoteAccess() {
	}

	public static void initialize() {
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> GRANTS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> GRANTS.clear());
	}

	/** Donne au joueur l'accès à l'écran de {@code target} par le terminal ancré en {@code anchor}. */
	public static void grant(ServerPlayer player, SEBlockEntity target, TerminalAnchor anchor) {
		GRANTS.put(player.getUUID(), new Grant(target, anchor));
	}

	/**
	 * Le joueur accède-t-il à ce bloc par le terminal (accès encore valide) ? Vaut pour l'écran de configuration générique
	 * ({@code BlockConfigMenu}, sans emplacement), depuis toute ancre.
	 */
	public static boolean allows(Player player, SEBlockEntity target) {
		return allows(player, target, false);
	}

	/**
	 * Le joueur accède-t-il au menu propre de ce bloc par le terminal (conteneur, machine : menus qui portent un inventaire,
	 * {@code SEBlockEntity#stillValid}) ? Jamais depuis une ancre distante, une session de commande à distance : pas d'inventaire à
	 * distance (D13, comme Space Engineers ; revue du lot 2, B-1).
	 */
	public static boolean allowsOwnMenu(Player player, SEBlockEntity target) {
		return allows(player, target, true);
	}

	private static boolean allows(Player player, SEBlockEntity target, boolean ownMenu) {
		if (!(player instanceof ServerPlayer serverPlayer) || GRANTS.isEmpty() || !(serverPlayer.level() instanceof ServerLevel level)) {
			return false;
		}
		Grant grant = GRANTS.get(player.getUUID());
		if (grant == null || grant.target.get() != target || ownMenu && grant.anchor.remote()) {
			return false;
		}
		if (!grant.anchor.isValid(serverPlayer)) {
			GRANTS.remove(player.getUUID());
			return false;
		}
		long now = level.getServer().getTickCount();
		if (grant.checked == Long.MIN_VALUE || now - grant.checked >= RECHECK_TICKS || now < grant.checked) {
			if (!stillReachable(serverPlayer, level, grant.anchor, target)) {
				GRANTS.remove(player.getUUID());
				return false;
			}
			grant.checked = now;
		}
		return true;
	}

	/** Le bloc est-il encore dans la construction de l'ancre, et le joueur peut-il toujours le commander ? */
	private static boolean stillReachable(ServerPlayer player, ServerLevel level, TerminalAnchor anchor, SEBlockEntity target) {
		GridContext source = anchor.resolve(level);
		GridContext context = target.gridContext();
		if (source == null || context == null || target.isRemoved() || !ConstructResolver.resolve(source).contains(target)) {
			return false;
		}
		return LogicPermissions.mayCommand(new Agent.PlayerAgent(player), level, context, target);
	}
}
