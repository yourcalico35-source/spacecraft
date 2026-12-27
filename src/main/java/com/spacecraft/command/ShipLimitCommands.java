package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.limit.BaseRegistry;
import com.spacecraft.ship.limit.GridDeletion;
import com.spacecraft.ship.limit.RemoteLimits;
import com.spacecraft.ship.limit.ShipLimits;
import java.util.Collection;
import java.util.List;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;

/**
 * {@code /spacecraft ship limit [<joueur>]} : où en est un joueur de sa limite de vaisseaux et de bases ({@link ShipLimits}) :
 * vaisseaux et bases comptés (détail : vaisseaux et bases dans le monde, rangés par un autre mod), limite et son origine (grade
 * ou réglage du serveur), exemption, puis la liste des vaisseaux comptés (dimension, position, blocs ou « déchargé »), celle des
 * bases (dimension, position d'un bloc fonctionnel, blocs fonctionnels ; {@value ShipLimits#MAX_LISTED} au plus chacune) et une
 * ligne par fournisseur externe : de quoi retrouver un débris de scission qui compte. Sans argument : soi-même, ouvert à tous.
 * Chaque grille y a son identifiant ({@code GridIds}), cliquable dans sa propre liste.
 * Pour un autre joueur : opérateurs (niveau 2). Hors ligne, la méta et l'exemption sont demandées à LuckPerms sans bloquer le
 * serveur ({@value RemoteLimits#TIMEOUT_MILLIS} ms au plus chacune ; sans réponse : dernières valeurs connues, sinon réglage du
 * serveur et pas d'exemption, signalés) ; lues, elles deviennent ses dernières valeurs connues ({@code ShipLimitCache}).
 *
 * <p>{@code /spacecraft ship limit delete <id> [confirm]}, ouvert à tous : supprime pour toujours une grille de son propre compte,
 * après confirmation ({@link GridDeletion}).
 *
 * <p>{@code /spacecraft ship limit forget_base <id>} (administrateurs, niveau 3) : oublie une base fantôme du registre (bloc
 * disparu dans un chunk qui ne se charge plus, par exemple) ; une base encore réelle est retrouvée à la prochaine observation de
 * ses blocs ({@link ShipLimits#forgetBase}). Rien d'équivalent pour un vaisseau introuvable : la garde contre la duplication en
 * dépend.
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
					.then(Commands.literal("delete")
						.then(Commands.argument("id", StringArgumentType.word())
							.suggests((context, builder) -> SharedSuggestionProvider.suggest(ownIds(context.getSource()), builder))
							.executes(context -> delete(context.getSource(), StringArgumentType.getString(context, "id"), false))
							.then(Commands.literal("confirm")
								.executes(context -> delete(context.getSource(), StringArgumentType.getString(context, "id"), true)))))
					.then(Commands.argument("player", GameProfileArgument.gameProfile())
						.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
						.executes(context -> others(context.getSource(), GameProfileArgument.getGameProfiles(context, "player")))))));
	}

	private static int self(CommandSourceStack source) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		ShipLimits.Status status = ShipLimits.status(player);
		source.sendSuccess(() -> status.message(true), false);
		return 1;
	}

	/** Suppression d'une grille du joueur qui tape la commande : description, puis {@code confirm} ({@link GridDeletion}). */
	private static int delete(CommandSourceStack source, String id, boolean confirm) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		GridDeletion.Answer answer = confirm ? GridDeletion.confirm(player, id) : GridDeletion.describe(player, id);
		if (!answer.success()) {
			source.sendFailure(answer.message());
			return 0;
		}
		source.sendSuccess(answer::message, false);
		return 1;
	}

	/** Identifiants de toutes les grilles comptées du joueur qui tape la commande (aucun hors d'un joueur). */
	private static List<String> ownIds(CommandSourceStack source) {
		return source.getPlayer() == null ? List.of() : GridDeletion.ids(source.getPlayer());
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
				source.sendSuccess(status::message, false);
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
			source.sendSuccess(status::message, false);
		});
	}
}
