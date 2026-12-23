package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.spacecraft.network.payload.GhostRemovePayload;
import com.spacecraft.space.slice.ghost.GhostSettings;
import com.spacecraft.space.slice.ghost.SliceGhostService;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Fantômes de la tranche voisine (P6c, étape 12), opérateurs :
 * <ul>
 *   <li>{@code /spacecraft ghosts} : rayon, nombre d'observateurs, coût du service, puis pour chaque observateur ses fantômes et
 *       son débit (dernière seconde et maximum) ;</li>
 *   <li>{@code /spacecraft ghosts radius <n>} : rayon des fantômes, borné à [128 ; 512] (D6), sélection refaite tout de suite.</li>
 * </ul>
 */
public final class GhostCommands {
	private GhostCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("ghosts")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(c -> status(c.getSource()))
				.then(Commands.literal("radius")
					.then(Commands.argument("blocks", IntegerArgumentType.integer(GhostSettings.MIN_RADIUS, GhostSettings.MAX_RADIUS))
						.executes(c -> radius(c.getSource(), IntegerArgumentType.getInteger(c, "blocks")))))));
	}

	private static int status(CommandSourceStack source) {
		source.sendSuccess(() -> Component.translatable("message.spacecraft.ghosts.status", GhostSettings.radius(), SliceGhostService.observerCount(),
			millis(SliceGhostService.averageTickNanos()), millis(SliceGhostService.maxTickNanos())), false);
		List<ServerPlayer> players = source.getServer().getPlayerList().getPlayers();
		for (ServerPlayer player : players) {
			SliceGhostService.Stats stats = SliceGhostService.stats(player);
			if (stats == null) {
				continue;
			}
			List<SliceGhostService.Shown> shown = SliceGhostService.shown(player);
			long ships = shown.stream().filter(ghost -> ghost.kind() == GhostRemovePayload.SHIP).count();
			long others = shown.size() - ships;
			source.sendSuccess(() -> Component.translatable("message.spacecraft.ghosts.observer", player.getDisplayName(), ships, others,
				kib(stats.rateBytesPerSecond()), kib(stats.maxRateBytesPerSecond())), false);
		}
		return SliceGhostService.observerCount();
	}

	private static int radius(CommandSourceStack source, int blocks) {
		int applied = GhostSettings.setRadius(blocks);
		SliceGhostService.requestSelection();
		source.sendSuccess(() -> Component.translatable("message.spacecraft.ghosts.radius", applied, GhostSettings.MIN_RADIUS, GhostSettings.MAX_RADIUS),
			true);
		return applied;
	}

	private static String millis(double nanos) {
		return String.format(Locale.ROOT, "%.3f", nanos / 1.0e6);
	}

	private static String kib(int bytes) {
		return String.format(Locale.ROOT, "%.1f", bytes / 1024.0);
	}
}
