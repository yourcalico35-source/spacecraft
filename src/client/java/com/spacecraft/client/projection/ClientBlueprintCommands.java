package com.spacecraft.client.projection;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.spacecraft.blueprint.BlueprintFileNames;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintInfo;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.command.BlueprintCommands;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

/**
 * {@code /blueprint} côté client (bibliothèque côté client, 2026-12-05, D8) : sur un serveur distant, la commande porte sur le dossier
 * {@code blueprints/} du PC du joueur ({@link ClientBlueprintLibrary}). Sans argument, elle ouvre l'écran « Bibliothèque » ;
 * {@code list [page]}, {@code info <plan>}, {@code load <plan>} (envoie le plan vers le plan vierge tenu en main principale),
 * {@code delete <plan> [confirm]} et {@code folder}. Mêmes désignations que la commande du serveur ({@link BlueprintCommands#resolve},
 * {@link BlueprintCommands#commandToken}) ; tous les plans du dossier sont au joueur. Invisible en solo et chez l'hôte d'une partie en
 * réseau local, où {@code /blueprint} reste celle du serveur intégré, qui lit le même dossier ; le serveur, lui, cache sa racine
 * {@code /blueprint} aux joueurs distants (l'alias {@code /spacecraft blueprint} reste).
 */
public final class ClientBlueprintCommands {
	/** Heure du PC (celle des fichiers du dossier), et non UTC comme sur le serveur. */
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault());
	private static final int MAX_SUGGESTIONS = 100;
	private static final int AMBIGUOUS_SHOWN = 5;

	private ClientBlueprintCommands() {
	}

	public static void initialize() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> register(dispatcher));
	}

	static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(ClientCommands.literal("blueprint").requires(source -> ClientBlueprintLibrary.isRemote(source.getClient()))
			.executes(context -> openScreen(context.getSource()))
			.then(ClientCommands.literal("list")
				.executes(context -> list(context.getSource(), 1))
				.then(ClientCommands.argument("page", IntegerArgumentType.integer(1))
					.executes(context -> list(context.getSource(), IntegerArgumentType.getInteger(context, "page")))))
			.then(ClientCommands.literal("info").then(planArgument().executes(context -> withPlan(context, entry -> info(context.getSource(), entry)))))
			.then(ClientCommands.literal("load").then(planArgument().executes(context -> withPlan(context, entry -> load(context.getSource(), entry)))))
			.then(ClientCommands.literal("delete").then(planArgument()
				.executes(context -> withPlan(context, entry -> delete(context.getSource(), entry, false)))
				.then(ClientCommands.literal("confirm").executes(context -> withPlan(context, entry -> delete(context.getSource(), entry, true))))))
			.then(ClientCommands.literal("folder").executes(context -> folder(context.getSource()))));
	}

	private static RequiredArgumentBuilder<FabricClientCommandSource, String> planArgument() {
		return ClientCommands.argument("plan", StringArgumentType.string()).suggests(ClientBlueprintCommands::suggest);
	}

	private static BlueprintLibrary library(FabricClientCommandSource source) {
		return ClientBlueprintLibrary.library(source.getClient());
	}

	/** Suggestions : noms de fichiers (sans {@code .nbt}) des plans du dossier qui commencent comme la saisie. */
	private static CompletableFuture<Suggestions> suggest(CommandContext<FabricClientCommandSource> context, SuggestionsBuilder builder) {
		String typed = builder.getRemaining();
		String bare = !typed.isEmpty() && (typed.charAt(0) == '"' || typed.charAt(0) == '\'') ? typed.substring(1) : typed;
		String prefix = BlueprintFileNames.key(bare);
		int count = 0;
		for (BlueprintIndex.Entry entry : library(context.getSource()).entries()) {
			if (count >= MAX_SUGGESTIONS) {
				break;
			}
			BlueprintInfo info = entry.info();
			if (BlueprintFileNames.key(entry.stem()).startsWith(prefix) || BlueprintFileNames.key(info.name()).startsWith(prefix)
				|| entry.id().toString().startsWith(prefix)) {
				builder.suggest(BlueprintCommands.commandToken(entry), Component.translatable("command.spacecraft.blueprint.suggestion", info.name(),
					info.blocks()));
				count++;
			}
		}
		return builder.buildFuture();
	}

	/**
	 * Relit le dossier (hors du fil de rendu), puis désigne le plan saisi et le passe à {@code action} ; introuvable ou ambigu :
	 * erreur dans le chat. La réponse arrive quand la relecture est appliquée ; une exception de l'action est journalisée.
	 */
	private static int withPlan(CommandContext<FabricClientCommandSource> context, Consumer<BlueprintIndex.Entry> action) {
		FabricClientCommandSource source = context.getSource();
		String query = StringArgumentType.getString(context, "plan");
		BlueprintLibrary library = library(source);
		library.refreshAsync().handle((report, error) -> {
			try {
				switch (BlueprintCommands.resolve(library, query, entry -> true, entry -> true)) {
					case BlueprintCommands.Resolution.Found found -> action.accept(found.entry());
					case BlueprintCommands.Resolution.Ambiguous ambiguous -> {
						String names = ambiguous.matches().stream().limit(AMBIGUOUS_SHOWN).map(BlueprintCommands::commandToken)
							.collect(Collectors.joining(", "));
						source.sendError(Component.translatable("command.spacecraft.blueprint.ambiguous", query, ambiguous.matches().size(), names));
					}
					case BlueprintCommands.Resolution.NotFound notFound -> source.sendError(Component.translatable("command.spacecraft.blueprint.not_found", query));
					case BlueprintCommands.Resolution.Denied denied -> source.sendError(Component.translatable("command.spacecraft.blueprint.not_found", query));
				}
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Plans : /blueprint {} en échec", query, e);
			}
			return null;
		});
		return 1;
	}

	private static int openScreen(FabricClientCommandSource source) {
		Minecraft minecraft = source.getClient();
		// Après la fermeture de l'écran du chat, qui se ferme une fois la commande envoyée.
		minecraft.schedule(() -> ClientBlueprintLibrary.openScreen(minecraft, ClientBlueprintLibrary.mainHand()));
		return 1;
	}

	// --- list ------------------------------------------------------------------------------------------

	private static int list(FabricClientCommandSource source, int page) {
		BlueprintLibrary library = library(source);
		library.refreshAsync().handle((report, error) -> {
			try {
				if (error != null) {
					source.sendFeedback(Component.translatable("command.spacecraft.blueprint.list.stale").withStyle(ChatFormatting.YELLOW));
				}
				sendList(source, library, page);
			} catch (RuntimeException e) {
				SpaceCraft.LOGGER.error("Plans : /blueprint list en échec", e);
			}
			return null;
		});
		return 1;
	}

	private static void sendList(FabricClientCommandSource source, BlueprintLibrary library, int page) {
		List<BlueprintIndex.Entry> entries = library.entries();
		if (entries.isEmpty()) {
			source.sendFeedback(Component.translatable("command.spacecraft.blueprint.list.empty").withStyle(ChatFormatting.GRAY));
			return;
		}
		int total = entries.size();
		int pages = (total + BlueprintCommands.PAGE_SIZE - 1) / BlueprintCommands.PAGE_SIZE;
		if (page > pages) {
			source.sendError(Component.translatable("command.spacecraft.blueprint.list.no_page", page, pages));
			return;
		}
		source.sendFeedback(Component.translatable("command.spacecraft.blueprint.list.header", total, page, pages).withStyle(ChatFormatting.GOLD));
		for (int i = (page - 1) * BlueprintCommands.PAGE_SIZE; i < Math.min(total, page * BlueprintCommands.PAGE_SIZE); i++) {
			source.sendFeedback(line(entries.get(i)));
		}
		if (pages > 1) {
			MutableComponent navigation = Component.empty();
			if (page > 1) {
				navigation.append(button("command.spacecraft.blueprint.list.previous", "/blueprint list " + (page - 1)));
			}
			if (page < pages) {
				if (page > 1) {
					navigation.append("  ");
				}
				navigation.append(button("command.spacecraft.blueprint.list.next", "/blueprint list " + (page + 1)));
			}
			source.sendFeedback(navigation);
		}
		source.sendFeedback(Component.translatable("command.spacecraft.blueprint.list.hint", "/blueprint load").withStyle(ChatFormatting.DARK_GRAY));
		if (!library.ignored().isEmpty()) {
			source.sendFeedback(Component.translatable("command.spacecraft.blueprint.list.ignored", library.ignored().size())
				.withStyle(ChatFormatting.YELLOW));
		}
	}

	private static Component line(BlueprintIndex.Entry entry) {
		BlueprintInfo info = entry.info();
		String command = "/blueprint load " + BlueprintCommands.commandToken(entry);
		MutableComponent hover = details(entry).copy().append("\n")
			.append(Component.translatable("command.spacecraft.blueprint.details.click", "/blueprint load").withStyle(ChatFormatting.GRAY));
		return Component.translatable("command.spacecraft.blueprint.list.line", Component.literal(info.name()).withStyle(ChatFormatting.AQUA),
				info.blocks(), author(info), date(info), info.shortId())
			.withStyle(style -> style.withClickEvent(new ClickEvent.SuggestCommand(command)).withHoverEvent(new HoverEvent.ShowText(hover)));
	}

	/** Détail d'un plan : nom, fichier, blocs, auteur, date (heure du PC, sans « UTC »), identifiant. */
	static Component details(BlueprintIndex.Entry entry) {
		BlueprintInfo info = entry.info();
		return Component.translatable("command.spacecraft.blueprint.details_local", Component.literal(info.name()).withStyle(ChatFormatting.AQUA),
			entry.fileName(), info.blocks(), author(info), date(info), info.id().toString());
	}

	/** Auteur inscrit dans le fichier (celui qui a capturé le vaisseau), ou « auteur inconnu ». */
	static Component author(BlueprintInfo info) {
		return info.authorName().isBlank() ? Component.translatable("command.spacecraft.blueprint.author.unknown") : Component.literal(info.authorName());
	}

	static String date(BlueprintInfo info) {
		return DATE.format(Instant.ofEpochMilli(info.created()));
	}

	private static Component button(String key, String command) {
		return Component.translatable(key).withStyle(style -> style.withColor(ChatFormatting.GREEN).withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(command))));
	}

	// --- info, load, delete, folder ------------------------------------------------------------------------

	private static void info(FabricClientCommandSource source, BlueprintIndex.Entry entry) {
		source.sendFeedback(details(entry));
	}

	/** Envoie le plan au serveur, vers le plan vierge tenu en main principale (le serveur revérifie tout). */
	private static void load(FabricClientCommandSource source, BlueprintIndex.Entry entry) {
		if (!BlueprintItem.isBlank(source.getPlayer().getMainHandItem())) {
			source.sendError(Component.translatable("command.spacecraft.blueprint.load.no_blank"));
			return;
		}
		source.sendFeedback(Component.translatable("command.spacecraft.blueprint.load.sending", entry.info().name()).withStyle(ChatFormatting.GRAY));
		ClientBlueprintLibrary.upload(source.getClient(), ClientBlueprintLibrary.mainHand(), entry.id());
	}

	/** Supprime le fichier du plan (et ses copies) du dossier du PC, après confirmation (second appel ou clic). */
	private static void delete(FabricClientCommandSource source, BlueprintIndex.Entry entry, boolean confirmed) {
		BlueprintLibrary library = library(source);
		BlueprintInfo info = entry.info();
		String fileName = entry.fileName();
		if (!confirmed) {
			String command = "/blueprint delete " + info.id() + " confirm";
			Component confirm = Component.translatable("command.spacecraft.blueprint.delete.button").withStyle(style -> style.withColor(ChatFormatting.RED)
				.withBold(true).withClickEvent(new ClickEvent.RunCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.delete.button_hover"))));
			int copies = library.duplicatesOf(info.id()).size();
			source.sendFeedback((copies == 0 ? Component.translatable("command.spacecraft.blueprint.delete.confirm", info.name(), fileName, confirm)
				: Component.translatable("command.spacecraft.blueprint.delete.confirm_copies", info.name(), fileName, copies, confirm))
				.withStyle(ChatFormatting.YELLOW));
			return;
		}
		if (!library.delete(info.id())) {
			source.sendError(Component.translatable("command.spacecraft.blueprint.delete.failed", fileName));
			return;
		}
		source.sendFeedback(Component.translatable("command.spacecraft.blueprint.deleted", info.name(), fileName));
	}

	private static int folder(FabricClientCommandSource source) {
		String path = ClientBlueprintLibrary.root().toString();
		MutableComponent link = Component.literal(path).withStyle(style -> style.withUnderlined(true).withClickEvent(new ClickEvent.CopyToClipboard(path))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.folder.copy"))));
		source.sendFeedback(Component.translatable("command.spacecraft.blueprint.folder.path", link));
		ClientBlueprintLibrary.openFolder();
		return 1;
	}
}
