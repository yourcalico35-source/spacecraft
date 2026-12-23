package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.remote.RemoteSessions;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Commandes de test de la commande à distance (REMOTE_CONTROL_DESIGN, lot 2), réservées aux opérateurs :
 * <ul>
 *   <li>{@code /spacecraft remote take <x y z>} : le joueur qui lance la commande prend la main du vaisseau dont la commande à distance
 *       occupe cette case du monde, par {@link RemoteSessions#take} (mêmes conditions qu'au paquet de la liste des drones : antenne,
 *       droits, énergie…) ; un refus est dit dans le chat ({@code sendFailure}) ;</li>
 *   <li>{@code /spacecraft remote release} : il rend la main ; sans session, refus dans le chat.</li>
 * </ul>
 * Le joueur pilote ensuite avec ses touches de vol habituelles ; la vue déportée s'ouvre sur le drone comme à une prise en main par la
 * liste des drones (vue lointaine permise, {@code remote.far_view}).
 */
public final class RemoteCommands {
	private RemoteCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("remote").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("take")
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(c -> take(c.getSource(), BlockPosArgument.getLoadedBlockPos(c, "pos")))))
				.then(Commands.literal("release")
					.executes(c -> release(c.getSource())))));
	}

	private static int take(CommandSourceStack source, BlockPos pos) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		RemoteServerHandlers.Target target = RemoteServerHandlers.targetAt(source.getLevel(), pos);
		if (target == null || source.getLevel() != player.level()) {
			source.sendFailure(Component.translatable("message.spacecraft.remote.command.no_control", pos.toShortString()));
			return 0;
		}
		RemoteSessions.Outcome outcome = RemoteSessions.take(player, target.ship(), target.local());
		if (!outcome.accepted()) {
			source.sendFailure(outcome.refusal().message(target.ship().getName()));
			return 0;
		}
		return 1;
	}

	private static int release(CommandSourceStack source) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		if (!RemoteSessions.release(player)) {
			source.sendFailure(Component.translatable("message.spacecraft.remote.command.no_session"));
			return 0;
		}
		return 1;
	}
}
