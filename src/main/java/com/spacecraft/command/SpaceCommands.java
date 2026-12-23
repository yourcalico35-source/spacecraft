package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.spacecraft.space.SpaceTravel;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.Collection;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /spacecraft space [joueurs]} : vers l'astéroïde de départ ; {@code /spacecraft space return [joueurs]} :
 * retour au point de réapparition dans l'overworld ; {@code /spacecraft space slice <n> [joueurs]} (P6c) : mêmes x, y, z
 * (repère local) dans la tranche n de l'espace, vitesse nulle, regard gardé. Accès réservé aux opérateurs ; la
 * restriction porte sur le nœud {@code space} (voir {@link ShipCommands}).
 */
public final class SpaceCommands {
	private SpaceCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("space")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(c -> toSpace(c.getSource(), List.of(c.getSource().getPlayerOrException())))
				.then(Commands.argument("targets", EntityArgument.players())
					.executes(c -> toSpace(c.getSource(), EntityArgument.getPlayers(c, "targets"))))
				.then(Commands.literal("return")
					.executes(c -> toOverworld(c.getSource(), List.of(c.getSource().getPlayerOrException())))
					.then(Commands.argument("targets", EntityArgument.players())
						.executes(c -> toOverworld(c.getSource(), EntityArgument.getPlayers(c, "targets")))))
				.then(Commands.literal("slice")
					.then(Commands.argument("slice", IntegerArgumentType.integer())
						.executes(c -> toSlice(c.getSource(), IntegerArgumentType.getInteger(c, "slice"), List.of(c.getSource().getPlayerOrException())))
						.then(Commands.argument("targets", EntityArgument.players())
							.executes(c -> toSlice(c.getSource(), IntegerArgumentType.getInteger(c, "slice"),
								EntityArgument.getPlayers(c, "targets"))))))));
	}

	/** Téléporte chaque joueur aux mêmes coordonnées locales dans la tranche {@code slice}, si elle est présente. */
	private static int toSlice(CommandSourceStack source, int slice, Collection<ServerPlayer> players) {
		ServerLevel level = SpaceSliceLevels.level(source.getServer(), slice);
		if (level == null) {
			SpaceSlices.Range range = SpaceSliceLevels.range();
			source.sendFailure(range == null
				? Component.translatable("command.spacecraft.space.unavailable")
				: Component.translatable("command.spacecraft.space.slice.missing", slice, range.lowest(), range.highest()));
			return 0;
		}
		for (ServerPlayer player : players) {
			SpaceTravel.toSlice(player, level);
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.space.slice.arrived", players.size(), slice,
			level.dimension().identifier().toString()), true);
		return players.size();
	}

	private static int toSpace(CommandSourceStack source, Collection<ServerPlayer> players) {
		int moved = 0;
		for (ServerPlayer player : players) {
			if (!SpaceTravel.toStartAsteroid(player)) {
				source.sendFailure(Component.translatable("command.spacecraft.space.unavailable"));
				return 0;
			}
			moved++;
		}
		int count = moved;
		source.sendSuccess(() -> Component.translatable("command.spacecraft.space.arrived", count,
			Component.translatable("dimension.spacecraft.space")), true);
		return moved;
	}

	private static int toOverworld(CommandSourceStack source, Collection<ServerPlayer> players) {
		for (ServerPlayer player : players) {
			SpaceTravel.toOverworldSpawn(player);
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.space.returned", players.size()), true);
		return players.size();
	}
}
