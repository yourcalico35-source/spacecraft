package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.spacecraft.gps.personal.GpsShares;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupRules;
import com.spacecraft.group.GroupService;
import com.spacecraft.group.GroupTeams;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.TeamArgument;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft group} (docs/SOCIAL_DESIGN.md §2) : {@code accept <groupe>} et {@code decline <groupe>} (niveau 0, cibles
 * des liens cliquables des invitations : aucun argument signé, donc pas d'écran de confirmation) ; de même
 * {@code /spacecraft gps accept|decline <partage>} pour les points GPS reçus (§3) ; pour les opérateurs
 * (niveau 2) : {@code list}, {@code info <groupe>}, {@code dissolve <groupe>}, {@code leader <groupe> <joueur>} et
 * {@code adopt <équipe> <chef>} (convertit une équipe {@code /team} en groupe : elle garde ses options). Un groupe se désigne
 * par son nom (entre guillemets s'il a des espaces) ou son UUID. Aucune commande ne liste les points GPS personnels.
 */
public final class GroupCommands {
	private GroupCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("group")
				.then(Commands.literal("accept")
					.then(Commands.argument("group", UuidArgument.uuid()).executes(context -> answer(context, true))))
				.then(Commands.literal("decline")
					.then(Commands.argument("group", UuidArgument.uuid()).executes(context -> answer(context, false))))
				.then(Commands.literal("list").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.executes(context -> list(context.getSource())))
				.then(Commands.literal("info").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.then(Commands.argument("group", StringArgumentType.string()).suggests(GroupCommands::suggestGroups)
						.executes(context -> info(context.getSource(), StringArgumentType.getString(context, "group")))))
				.then(Commands.literal("dissolve").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.then(Commands.argument("group", StringArgumentType.string()).suggests(GroupCommands::suggestGroups)
						.executes(context -> dissolve(context.getSource(), StringArgumentType.getString(context, "group")))))
				.then(Commands.literal("leader").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.then(Commands.argument("group", StringArgumentType.string()).suggests(GroupCommands::suggestGroups)
						.then(Commands.argument("player", StringArgumentType.word())
							.executes(context -> leader(context.getSource(), StringArgumentType.getString(context, "group"),
								StringArgumentType.getString(context, "player"))))))
				.then(Commands.literal("adopt").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
					.then(Commands.argument("team", TeamArgument.team())
						.then(Commands.argument("leader", StringArgumentType.word())
							.executes(context -> adopt(context, StringArgumentType.getString(context, "leader"))))))));
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("gps")
				.then(Commands.literal("accept")
					.then(Commands.argument("share", UuidArgument.uuid()).executes(context -> answerShare(context, true))))
				.then(Commands.literal("decline")
					.then(Commands.argument("share", UuidArgument.uuid()).executes(context -> answerShare(context, false))))));
	}

	private static int answerShare(CommandContext<CommandSourceStack> context, boolean keep) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		return GpsShares.answerByCommand(player, UuidArgument.getUuid(context, "share"), keep) ? 1 : 0;
	}

	private static CompletableFuture<Suggestions> suggestGroups(
		CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
		GroupBook book = GroupRegistry.get(context.getSource().getServer()).book();
		return SharedSuggestionProvider.suggest(book.groups().stream().map(group -> StringArgumentType.escapeIfRequired(group.name())), builder);
	}

	private static int answer(CommandContext<CommandSourceStack> context, boolean accept) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		UUID group = UuidArgument.getUuid(context, "group");
		boolean done = accept ? GroupService.acceptByCommand(player, group) : GroupService.declineByCommand(player, group);
		return done ? 1 : 0;
	}

	private static @Nullable Group find(MinecraftServer server, String name) {
		GroupBook book = GroupRegistry.get(server).book();
		try {
			Group byId = book.get(UUID.fromString(name));
			if (byId != null) {
				return byId;
			}
		} catch (IllegalArgumentException notAnId) {
			// Un nom, pas un UUID.
		}
		return book.byName(name);
	}

	private static int list(CommandSourceStack source) {
		GroupBook book = GroupRegistry.get(source.getServer()).book();
		if (book.groups().isEmpty()) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.group.none"), false);
			return 0;
		}
		for (Group group : book.groups()) {
			String leader = group.member(group.leader()) != null ? group.member(group.leader()).name() : group.leader().toString();
			source.sendSuccess(() -> Component.translatable("command.spacecraft.group.line", group.name(), group.size(), leader, group.teamName()), false);
		}
		return book.groups().size();
	}

	private static int info(CommandSourceStack source, String name) {
		Group group = find(source.getServer(), name);
		if (group == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_group", name));
			return 0;
		}
		String leader = group.member(group.leader()) != null ? group.member(group.leader()).name() : group.leader().toString();
		String members = group.membersByArrival().stream().map(Group.Member::name).collect(Collectors.joining(", "));
		String invites = group.invites().stream().map(Group.Invite::targetName).collect(Collectors.joining(", "));
		String banned = group.banned().stream().map(Group.Banned::name).collect(Collectors.joining(", "));
		source.sendSuccess(() -> Component.translatable("command.spacecraft.group.info", group.name(), group.id().toString(), group.teamName(), leader,
			members, invites.isEmpty() ? "-" : invites, banned.isEmpty() ? "-" : banned), false);
		return group.size();
	}

	private static int dissolve(CommandSourceStack source, String name) {
		Group group = find(source.getServer(), name);
		if (group == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_group", name));
			return 0;
		}
		GroupService.operator(source.getServer(), GroupRules.dissolveGroup(GroupRegistry.get(source.getServer()).book(), group));
		source.sendSuccess(() -> Component.translatable("message.spacecraft.group.dissolved", group.name()), true);
		return 1;
	}

	private static int leader(CommandSourceStack source, String name, String playerName) {
		MinecraftServer server = source.getServer();
		Group group = find(server, name);
		if (group == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_group", name));
			return 0;
		}
		UUID player = GroupTeams.resolve(server, GroupRegistry.get(server).book(), playerName);
		GroupRules.Result result = player == null ? null : GroupService.operator(server, GroupRules.setLeader(group, player));
		if (result == null || !result.accepted()) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.not_member"));
			return 0;
		}
		source.sendSuccess(() -> Component.translatable("message.spacecraft.group.leader", playerName, group.name()), true);
		return 1;
	}

	private static int adopt(CommandContext<CommandSourceStack> context, String leaderName) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		MinecraftServer server = source.getServer();
		PlayerTeam team = TeamArgument.getTeam(context, "team");
		long now = GroupService.now();
		List<Group.Member> members = GroupService.resolveTeam(server, team, now);
		UUID leader = GroupTeams.resolve(server, GroupRegistry.get(server).book(), leaderName);
		if (leader == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_player", leaderName));
			return 0;
		}
		GroupRules.Result result = GroupService.operator(server, GroupRules.adopt(GroupRegistry.get(server).book(), team.getName(),
			team.getDisplayName().getString(), members, leader, UUID.randomUUID(), now));
		if (!result.accepted()) {
			source.sendFailure(result.argument() != null ? Component.translatable(result.refusalKey(), result.argument())
				: Component.translatable(result.refusalKey()));
			return 0;
		}
		Group group = result.events().getFirst().group();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.group.adopted", team.getName(), group.name(), group.size()), true);
		return group.size();
	}
}
