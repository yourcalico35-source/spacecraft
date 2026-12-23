package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.limit.RemoteLimits;
import com.spacecraft.ship.limit.ShipLimits;
import java.util.Collection;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;

/**
 * {@code /spacecraft ship limit [<joueur>]} : où en est un joueur de sa limite de vaisseaux et de bases ({@link ShipLimits}) :
 * vaisseaux et bases comptés (détail : vaisseaux et bases dans le monde, rangés par un autre mod), limite et son origine (grade
 * ou réglage du serveur), exemption, puis la liste des vaisseaux comptés (dimension, position, blocs ou « déchargé »), celle des
 * bases (dimension, position d'un bloc fonctionnel, blocs fonctionnels ; {@value ShipLimits#MAX_LISTED} au plus chacune) et une
 * ligne par fournisseur externe : de quoi retrouver un débris de scission qui compte. Sans argument : soi-même, ouvert à tous.
 * Pour un autre joueur : opérateurs (niveau 2), qui voient aussi l'identifiant de chaque base. Hors ligne, la méta et l'exemption sont demandées à LuckPerms sans bloquer le
 * serveur ({@value RemoteLimits#TIMEOUT_MILLIS} ms au plus chacune ; sans réponse : dernières valeurs connues, sinon réglage du
 * serveur et pas d'exemption, signalés) ; lues, elles deviennent ses dernières valeurs connues ({@code ShipLimitCache}).
 *
 * <p>{@code /spacecraft ship limit forget_base <id>} (administrateurs, niveau 3) : oublie une base fantôme du registre (bloc
 * disparu dans un chunk qui ne se charge plus, par exemple) ; une base encore réelle est retrouvée à la prochaine observation de
 * ses blocs ({@link ShipLimits#forgetBase}). Rien d'équivalent pour les vaisseaux : la garde contre la duplication en dépend.
 *
 * <p>Les nœuds {@code spacecraft} et {@code ship} sont partagés avec {@link ShipCommands} et n'ont pas de {@code requires} (voir
 * sa documentation) : la restriction porte sur l'argument du joueur et sur {@code forget_base}.
 */
public final class ShipLimitCommands {
	private ShipLimitCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("ship")
				.then(Commands.literal("limit")
					.executes(context -> self(context.getSource()))
					.then(Commands.literal("forget_base")
						.requires(Commands.hasPermission(Commands.LEVEL_ADMINS))
						.then(Commands.argument("id", LongArgumentType.longArg(1L))
							.executes(context -> forgetBase(context.getSource(), LongArgumentType.getLong(context, "id")))))
					.then(Commands.argument("player", GameProfileArgument.gameProfile())
						.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
						.executes(context -> others(context.getSource(), GameProfileArgument.getGameProfiles(context, "player")))))));
	}

	private static int self(CommandSourceStack source) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		ShipLimits.Status status = ShipLimits.status(player);
		boolean ids = showsIds(source);
		source.sendSuccess(() -> status.message(ids), false);
		return 1;
	}

	/** Identifiants des bases montrés aux opérateurs (niveau 2 ; jamais un faux joueur) : de quoi en oublier une. */
	private static boolean showsIds(CommandSourceStack source) {
		return !(source.getEntity() instanceof FakePlayer) && source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	private static int forgetBase(CommandSourceStack source, long id) {
		BaseRegistry.Base base = ShipLimits.forgetBase(source.getServer(), id);
		if (base == null) {
			source.sendFailure(Component.translatableWithFallback("message.spacecraft.ship.limit.forget_base.unknown", "Aucune base n° %s",
				id));
			return 0;
		}
		SpaceCraft.LOGGER.info("Limite de vaisseaux : base {} ({} {}) oubliée par {}", id, base.dimension().identifier(),
			base.anchor().toShortString(), source.getTextName());
		source.sendSuccess(() -> Component.translatableWithFallback("message.spacecraft.ship.limit.forget_base.done",
			"Base n° %1$s oubliée (%2$s, %3$s %4$s %5$s). Encore chargée, elle revient aussitôt sous un nouveau numéro et le compte "
				+ "ne change pas ; déchargée mais encore là, elle revient au prochain chargement de ses chunks", id, base.dimension().identifier().toString(), base.anchor().getX(), base.anchor().getY(),
			base.anchor().getZ()), true);
		return 1;
	}

	private static int others(CommandSourceStack source, Collection<NameAndId> profiles) {
		MinecraftServer server = source.getServer();
		int shown = 0;
		for (NameAndId profile : profiles) {
			ServerPlayer online = server.getPlayerList().getPlayer(profile.id());
			if (online != null) {
				ShipLimits.Status status = ShipLimits.status(online);
				boolean ids = showsIds(source);
				source.sendSuccess(() -> status.message(ids), false);
			} else {
				offline(source, server, profile);
			}
			shown++;
		}
		return shown;
	}

	/**
	 * Joueur hors ligne : méta et exemption demandées à LuckPerms ({@link RemoteLimits#lookup} : asynchrone, délai borné, notées
	 * comme dernières valeurs connues si les deux sont lues), puis compte et réponse sur le fil du serveur. Jamais d'attente
	 * bloquante.
	 */
	private static void offline(CommandSourceStack source, MinecraftServer server, NameAndId profile) {
		RemoteLimits.lookup(server, profile, answer -> {
			if (!answer.complete()) {
				SpaceCraft.LOGGER.warn("Limite de vaisseaux : grade de {} illisible à distance ({}) : dernières valeurs connues, sinon réglage "
					+ "du serveur et pas d'exemption", profile.name(), answer.describe());
			}
			ShipLimits.Status status = ShipLimits.offlineStatus(server, profile.id(), profile.name(), answer);
			boolean ids = showsIds(source);
			source.sendSuccess(() -> status.message(ids), false);
		});
	}
}
