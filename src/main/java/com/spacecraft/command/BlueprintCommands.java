package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.spacecraft.api.BlueprintMarketApi;
import com.spacecraft.blueprint.BlueprintCapture;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFileNames;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintInfo;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.blueprint.BlueprintTransfer;
import com.spacecraft.blueprint.ProtectedBlueprints;
import com.spacecraft.blueprint.UploadedBlueprints;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.payload.BlueprintFolderPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.util.StringUtil;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * {@code /blueprint …} (bibliothèque globale, 2026-10-29) et son alias historique {@code /spacecraft blueprint …} (même code). Depuis la
 * bibliothèque côté client (2026-12-05, D8), la racine {@code /blueprint} du serveur n'est montrée qu'à qui partage son dossier
 * (console, hôte d'une partie solo, {@link #sharesFolder}) : chez un joueur distant, {@code /blueprint} est la commande de son
 * client, et l'alias, ouvert à tous, donne la bibliothèque du serveur (en lecture : ses captures vont sur son PC) :
 * <ul>
 *   <li>{@code list [page]} : plans visibles (nom, blocs, auteur, date, identifiant court), après relecture du dossier ;
 *       chaque ligne propose {@code /blueprint load <nom>} au clic, son survol donne le détail ; pages de {@value #PAGE_SIZE} ;</li>
 *   <li>{@code load <plan>} : écrit un plan vierge tenu en main principale (un seul de la pile) avec ce plan ;</li>
 *   <li>{@code info <plan>}, {@code delete <plan> [confirm]} (suppression du fichier, confirmée par un second appel ou un
 *       clic), {@code folder} (chemin du dossier ; {@code folder open} l'ouvre chez l'hôte d'une partie solo), {@code give <plan>}
 *       (opérateurs, sans plan vierge) ;</li>
 *   <li>{@code download <plan>} : joueur distant, envoie le plan sur son PC (D6) ;</li>
 *   <li>{@code uploads list [joueur]}, {@code uploads purge <joueur> [confirm]}, {@code uploads rescan} (opérateurs) : dépôt des
 *       plans reçus des joueurs distants ({@link UploadedBlueprints}) ; aucun retrait automatique (D4) ;</li>
 *   <li>{@code protected list [joueur]}, {@code protected prune <jours> [confirm]}, {@code protected rescan} (opérateurs) : copies
 *       protégées des plans mis en vente à l'hôtel des ventes ({@link ProtectedBlueprints}, P9_DESIGN §9.9) ; {@code prune} ne
 *       supprime que les copies inutilisées depuis au moins {@value ProtectedBlueprints#MIN_PRUNE_DAYS} jours et citées par aucune
 *       liste d'épinglage, et seulement avec {@code confirm} ;</li>
 *   <li>{@code preview} (opérateurs) : aperçu 3D du plan écrit tenu en main, dans un menu d'essai (comme à l'hôtel des ventes) ;</li>
 *   <li>{@code print [hand | <plan>] [<pos>] [<rotation>]} (joueur en créatif) : fait apparaître d'un coup le vaisseau du plan
 *       ({@link BlueprintPrintCommand}, P9_DESIGN §9.10).</li>
 * </ul>
 * Un plan se désigne par son nom de fichier (sans {@code .nbt}, unique : c'est ce que propose l'autocomplétion), son nom ou
 * son identifiant (préfixe de l'UUID). Droits ({@link BlueprintLibrary#relation}) : un joueur voit et charge ses plans et les
 * plans partagés, supprime les siens s'il partage le dossier du serveur (un joueur distant n'y supprime rien : ses plans sont sur
 * son PC) ; un gestionnaire ({@link #isManager} : opérateur, console, hôte d'une partie solo) voit et gère tout. Un plan qu'on ne voit pas n'existe pas pour soi (même réponse qu'un plan inexistant). Aucune saisie n'est utilisée
 * comme chemin : elle est seulement comparée aux entrées de l'index.
 */
public final class BlueprintCommands {
	private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneOffset.UTC);
	/** Plans par page de {@code /blueprint list}. */
	public static final int PAGE_SIZE = 8;
	private static final int IGNORED_SHOWN = 10;
	private static final int AMBIGUOUS_SHOWN = 5;
	private static final int MAX_SUGGESTIONS = 100;
	/** Longueur maximale d'un nom de fichier repris tel quel dans une commande cliquable (sinon : identifiant complet). */
	private static final int MAX_TOKEN = 100;
	/** Lignes au plus de {@code uploads list}, {@code protected list} et {@code protected prune}. */
	private static final int UPLOAD_LINES = 50;

	/** Droit demandé sur un plan désigné. */
	public enum Access {
		/** Voir, consulter, charger. */
		LOAD,
		/** Supprimer. */
		DELETE,
		/** Tous les plans (commande d'opérateur). */
		ALL
	}

	/** Plan désigné par une saisie. */
	public sealed interface Resolution {
		record Found(BlueprintIndex.Entry entry) implements Resolution {
		}

		record NotFound() implements Resolution {
		}

		record Ambiguous(List<BlueprintIndex.Entry> matches) implements Resolution {
		}

		/** La source voit le plan (désigné par son nom), mais n'a pas le droit demandé (suppression d'un plan partagé). */
		record Denied(BlueprintIndex.Entry entry) implements Resolution {
		}
	}

	private BlueprintCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		// Bibliothèque côté client (2026-12-05, D8) : chez un joueur distant, /blueprint est la commande de son client (dossier de son
		// PC) ; le serveur ne la lui montre pas. L'alias /spacecraft blueprint reste ouvert à tous.
		dispatcher.register(tree(Commands.literal("blueprint").requires(BlueprintCommands::sharesFolder)));
		dispatcher.register(Commands.literal("spacecraft").then(tree(Commands.literal("blueprint"))));
	}

	private static LiteralArgumentBuilder<CommandSourceStack> tree(LiteralArgumentBuilder<CommandSourceStack> root) {
		return root
			.then(Commands.literal("list")
				.executes(context -> list(context.getSource(), library(context.getSource()), 1))
				.then(Commands.argument("page", IntegerArgumentType.integer(1))
					.executes(context -> list(context.getSource(), library(context.getSource()), IntegerArgumentType.getInteger(context, "page")))))
			.then(Commands.literal("load").then(planArgument(Access.LOAD)
				.executes(context -> load(context.getSource(), library(context.getSource()), plan(context)))))
			.then(Commands.literal("info").then(planArgument(Access.LOAD)
				.executes(context -> info(context.getSource(), library(context.getSource()), plan(context)))))
			.then(Commands.literal("delete").then(planArgument(Access.DELETE)
				.executes(context -> delete(context.getSource(), library(context.getSource()), plan(context), false))
				.then(Commands.literal("confirm")
					.executes(context -> delete(context.getSource(), library(context.getSource()), plan(context), true)))))
			.then(Commands.literal("folder")
				.executes(context -> folder(context.getSource(), library(context.getSource())))
				.then(Commands.literal("open").requires(BlueprintCommands::isSingleplayerOwner)
					.executes(context -> openFolder(context.getSource()))))
			.then(Commands.literal("give").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(planArgument(Access.ALL).executes(context -> give(context.getSource(), library(context.getSource()), plan(context)))))
			.then(Commands.literal("download").then(planArgument(Access.LOAD)
				.executes(context -> download(context.getSource(), library(context.getSource()), plan(context)))))
			.then(Commands.literal("uploads").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("list")
					.executes(context -> uploadsList(context.getSource(), null))
					.then(ownerArgument().executes(context -> uploadsList(context.getSource(), owner(context)))))
				.then(Commands.literal("purge").then(ownerArgument()
					.executes(context -> uploadsPurge(context.getSource(), owner(context), false))
					.then(Commands.literal("confirm").executes(context -> uploadsPurge(context.getSource(), owner(context), true)))))
				.then(Commands.literal("rescan").executes(context -> uploadsRescan(context.getSource()))))
			.then(Commands.literal("protected").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("list")
					.executes(context -> protectedList(context.getSource(), null))
					.then(ownerArgument(BlueprintCommands::protectedOwners).executes(context -> protectedList(context.getSource(), owner(context)))))
				.then(Commands.literal("prune").then(Commands.argument("days", IntegerArgumentType.integer(ProtectedBlueprints.MIN_PRUNE_DAYS))
					.executes(context -> protectedPrune(context.getSource(), IntegerArgumentType.getInteger(context, "days"), false))
					.then(Commands.literal("confirm")
						.executes(context -> protectedPrune(context.getSource(), IntegerArgumentType.getInteger(context, "days"), true)))))
				.then(Commands.literal("rescan").executes(context -> protectedRescan(context.getSource()))))
			.then(Commands.literal("preview").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.executes(context -> preview(context.getSource())))
			.then(BlueprintPrintCommand.node());
	}

	/** Joueur du dépôt : son nom (joueur connecté, ou propriétaire de plans connu du serveur) ou son UUID ; suggestions : les propriétaires. */
	private static RequiredArgumentBuilder<CommandSourceStack, String> ownerArgument() {
		return ownerArgument(BlueprintCommands::uploadOwners);
	}

	/** Comme {@link #ownerArgument()}, suggestions tirées de {@code owners} (propriétaires d'un dépôt). */
	private static RequiredArgumentBuilder<CommandSourceStack, String> ownerArgument(Function<MinecraftServer, Collection<UUID>> owners) {
		return Commands.argument("player", StringArgumentType.word()).suggests((context, builder) -> {
			MinecraftServer server = context.getSource().getServer();
			String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
			for (UUID owner : owners.apply(server)) {
				String name = playerName(server, owner);
				String token = name != null ? name : owner.toString();
				if (token.toLowerCase(Locale.ROOT).startsWith(typed)) {
					builder.suggest(token);
				}
			}
			return builder.buildFuture();
		});
	}

	private static String owner(CommandContext<CommandSourceStack> context) {
		return StringArgumentType.getString(context, "player");
	}

	static RequiredArgumentBuilder<CommandSourceStack, String> planArgument(Access access) {
		return Commands.argument("plan", StringArgumentType.string())
			.suggests((context, builder) -> suggest(context.getSource(), library(context.getSource()), builder, access));
	}

	private static String plan(CommandContext<CommandSourceStack> context) {
		return StringArgumentType.getString(context, "plan");
	}

	private static BlueprintLibrary library(CommandSourceStack source) {
		return BlueprintLibrary.get(source.getServer());
	}

	// --- Droits ----------------------------------------------------------------------------------------

	/** Gestionnaire de la bibliothèque : opérateur (niveau 2, console comprise) ou hôte d'une partie solo (c'est son dossier). */
	public static boolean isManager(CommandSourceStack source) {
		return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER) || isSingleplayerOwner(source);
	}

	public static boolean isSingleplayerOwner(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player != null && source.getServer().isSingleplayerOwner(player.nameAndId());
	}

	/**
	 * La source partage le dossier {@code blueprints/} du serveur : console, bloc de commande, ou hôte d'une partie solo
	 * ({@link BlueprintCapture#sharesFolder}). Seules ces sources voient la racine {@code /blueprint} du serveur.
	 */
	public static boolean sharesFolder(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null || BlueprintCapture.sharesFolder(player);
	}

	/**
	 * Début des commandes cliquables : {@code /blueprint} pour qui partage le dossier du serveur, {@code /spacecraft blueprint} pour
	 * un joueur distant, chez qui {@code /blueprint} est la commande de son client.
	 */
	public static String root(CommandSourceStack source) {
		return sharesFolder(source) ? "/blueprint" : "/spacecraft blueprint";
	}

	private static @Nullable UUID viewer(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null ? null : player.getUUID();
	}

	/** La source peut-elle voir et charger ce plan ? Le sien, un plan partagé, ou tout pour un gestionnaire. */
	public static boolean canLoad(CommandSourceStack source, BlueprintLibrary library, BlueprintInfo info) {
		return isManager(source) || library.relation(viewer(source), info) != BlueprintLibrary.Relation.OTHER;
	}

	/**
	 * La source peut-elle supprimer ce plan ? Le sien, ou tout pour un gestionnaire (un plan partagé : gestionnaire seulement). La
	 * bibliothèque du serveur est en lecture seule pour un joueur distant qui n'est pas opérateur (revue S7) : ses plans sont sur
	 * son PC ; l'hôte d'une partie solo et la console gardent les règles d'avant.
	 */
	public static boolean canDelete(CommandSourceStack source, BlueprintLibrary library, BlueprintInfo info) {
		return isManager(source) || sharesFolder(source) && library.relation(viewer(source), info) == BlueprintLibrary.Relation.OWN;
	}

	/** Plans que la source voit : ceux qu'elle peut charger (tous pour une commande d'opérateur). */
	private static boolean visible(CommandSourceStack source, BlueprintLibrary library, BlueprintIndex.Entry entry, Access access) {
		return access == Access.ALL || canLoad(source, library, entry.info());
	}

	private static boolean allowed(CommandSourceStack source, BlueprintLibrary library, BlueprintIndex.Entry entry, Access access) {
		return switch (access) {
			case LOAD -> canLoad(source, library, entry.info());
			case DELETE -> canDelete(source, library, entry.info());
			case ALL -> true;
		};
	}

	// --- Désignation d'un plan ---------------------------------------------------------------------------

	/**
	 * Plan désigné par {@code query} parmi les entrées de l'index que la source voit ({@code visible}), par ordre de priorité :
	 * nom de fichier exact (sans casse : le texte brut, puis sans {@code .nbt}), nom du plan exact (sans casse), préfixe de
	 * l'identifiant. La première règle qui trouve un plan permis par {@code allowed} décide (plusieurs : ambigu). Un plan invisible
	 * n'existe pas pour la source : ni nom, ni indice (sinon des préfixes d'identifiant successifs reconstitueraient l'UUID d'un
	 * plan caché). Refus ({@link Resolution.Denied}) seulement pour un plan visible désigné par son nom mais non permis.
	 */
	public static Resolution resolve(BlueprintLibrary library, String query, Predicate<BlueprintIndex.Entry> visible,
		Predicate<BlueprintIndex.Entry> allowed) {
		String text = query.strip();
		if (text.isEmpty()) {
			return new Resolution.NotFound();
		}
		String rawKey = BlueprintFileNames.key(text);
		String stemKey = BlueprintFileNames.key(BlueprintFileNames.stemOf(text));
		String idPrefix = text.toLowerCase(Locale.ROOT);
		boolean hex = idPrefix.matches("[0-9a-f-]{1,36}");
		List<BlueprintIndex.Entry> entries = library.entries().stream().filter(visible).toList();
		List<Predicate<BlueprintIndex.Entry>> rules = List.of(
			entry -> BlueprintFileNames.key(entry.stem()).equals(rawKey),
			entry -> BlueprintFileNames.key(entry.stem()).equals(stemKey),
			entry -> BlueprintFileNames.key(entry.info().name()).equals(rawKey),
			entry -> hex && entry.id().toString().startsWith(idPrefix));
		BlueprintIndex.Entry denied = null;
		for (int rule = 0; rule < rules.size(); rule++) {
			List<BlueprintIndex.Entry> matches = entries.stream().filter(rules.get(rule)).toList();
			List<BlueprintIndex.Entry> permitted = matches.stream().filter(allowed).toList();
			if (permitted.size() == 1) {
				return new Resolution.Found(permitted.getFirst());
			}
			if (permitted.size() > 1) {
				return new Resolution.Ambiguous(permitted);
			}
			boolean byId = rule == rules.size() - 1;
			if (denied == null && !byId && !matches.isEmpty()) {
				denied = matches.getFirst();
			}
		}
		return denied != null ? new Resolution.Denied(denied) : new Resolution.NotFound();
	}

	/** Plan désigné et permis, sinon null (refus envoyé à la source). */
	static BlueprintIndex.@Nullable Entry find(CommandSourceStack source, BlueprintLibrary library, String query, Access access) {
		Resolution resolution = resolve(library, query, entry -> visible(source, library, entry, access), entry -> allowed(source, library, entry,
			access));
		switch (resolution) {
			case Resolution.Found found -> {
				return found.entry();
			}
			case Resolution.NotFound notFound -> source.sendFailure(Component.translatable("command.spacecraft.blueprint.not_found", query));
			case Resolution.Ambiguous ambiguous -> {
				String names = ambiguous.matches().stream().limit(AMBIGUOUS_SHOWN).map(BlueprintCommands::commandToken)
					.collect(Collectors.joining(", "));
				source.sendFailure(Component.translatable("command.spacecraft.blueprint.ambiguous", query, ambiguous.matches().size(), names));
			}
			case Resolution.Denied denied -> source.sendFailure(Component.translatable("command.spacecraft.blueprint.delete.shared_denied"));
		}
		return null;
	}

	/**
	 * Désignation d'un plan reprise dans une commande (clic, autocomplétion) : le nom de fichier, entre guillemets s'il le faut ;
	 * l'identifiant complet si ce nom est trop long ou contient un caractère interdit dans le chat (le serveur déconnecterait le
	 * joueur qui l'enverrait).
	 */
	public static String commandToken(BlueprintIndex.Entry entry) {
		String token = StringArgumentType.escapeIfRequired(entry.stem());
		if (token.length() > MAX_TOKEN) {
			return entry.id().toString();
		}
		for (int i = 0; i < token.length(); i++) {
			if (!StringUtil.isAllowedChatCharacter(token.charAt(i))) {
				return entry.id().toString();
			}
		}
		return token;
	}

	private static CompletableFuture<Suggestions> suggest(CommandSourceStack source, BlueprintLibrary library, SuggestionsBuilder builder,
		Access access) {
		String typed = builder.getRemaining();
		String bare = !typed.isEmpty() && (typed.charAt(0) == '"' || typed.charAt(0) == '\'') ? typed.substring(1) : typed;
		String prefix = BlueprintFileNames.key(bare);
		int count = 0;
		for (BlueprintIndex.Entry entry : library.entries()) {
			if (count >= MAX_SUGGESTIONS) {
				break;
			}
			BlueprintInfo info = entry.info();
			if (!allowed(source, library, entry, access)) {
				continue;
			}
			if (BlueprintFileNames.key(entry.stem()).startsWith(prefix) || BlueprintFileNames.key(info.name()).startsWith(prefix)
				|| entry.id().toString().startsWith(prefix)) {
				builder.suggest(commandToken(entry), Component.translatable("command.spacecraft.blueprint.suggestion", info.name(), info.blocks()));
				count++;
			}
		}
		return builder.buildFuture();
	}

	// --- list ------------------------------------------------------------------------------------------

	/**
	 * Relit le dossier (fichiers ajoutés, renommés ou supprimés à la main ; hors du fil du serveur), puis envoie la page
	 * {@code page} des plans visibles par la source. La réponse arrive quand la relecture est appliquée (un tick ou deux).
	 */
	public static int list(CommandSourceStack source, BlueprintLibrary library, int page) {
		library.refreshAsync().handleAsync((report, error) -> {
			if (!source.getServer().isSameThread()) {
				// Serveur arrêté : plus rien à envoyer.
				return null;
			}
			if (error != null) {
				// Dossier non relu (illisible, bibliothèque fermée) : l'index tel qu'il est, avec un avertissement.
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.list.stale").withStyle(ChatFormatting.YELLOW), false);
			}
			sendList(source, library, page);
			return null;
		}, source.getServer());
		return 1;
	}

	/** Page {@code page} des plans visibles par la source, d'après l'index tel qu'il est. */
	public static void sendList(CommandSourceStack source, BlueprintLibrary library, int page) {
		List<BlueprintIndex.Entry> visible = library.entries().stream().filter(entry -> canLoad(source, library, entry.info())).toList();
		if (visible.isEmpty()) {
			// Joueur distant : ses captures vont sur son PC, la bibliothèque du serveur ne se remplit pas pour lui.
			String empty = sharesFolder(source) ? "command.spacecraft.blueprint.list.empty" : "command.spacecraft.blueprint.list.empty_remote";
			source.sendSuccess(() -> Component.translatable(empty).withStyle(ChatFormatting.GRAY), false);
		} else {
			int total = visible.size();
			int pages = (total + PAGE_SIZE - 1) / PAGE_SIZE;
			if (page > pages) {
				source.sendFailure(Component.translatable("command.spacecraft.blueprint.list.no_page", page, pages));
				return;
			}
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.list.header", total, page, pages).withStyle(ChatFormatting.GOLD),
				false);
			for (int i = (page - 1) * PAGE_SIZE; i < Math.min(total, page * PAGE_SIZE); i++) {
				Component line = line(source, library, visible.get(i));
				source.sendSuccess(() -> line, false);
			}
			if (pages > 1) {
				MutableComponent navigation = Component.empty();
				if (page > 1) {
					navigation.append(button("command.spacecraft.blueprint.list.previous", root(source) + " list " + (page - 1), ChatFormatting.GREEN));
				}
				if (page < pages) {
					if (page > 1) {
						navigation.append("  ");
					}
					navigation.append(button("command.spacecraft.blueprint.list.next", root(source) + " list " + (page + 1), ChatFormatting.GREEN));
				}
				source.sendSuccess(() -> navigation, false);
			}
			String load = root(source) + " load";
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.list.hint", load).withStyle(ChatFormatting.DARK_GRAY), false);
		}
		List<BlueprintLibrary.Ignored> ignored = library.ignored();
		if (isManager(source) && !ignored.isEmpty()) {
			MutableComponent details = Component.empty();
			for (int i = 0; i < Math.min(ignored.size(), IGNORED_SHOWN); i++) {
				BlueprintLibrary.Ignored file = ignored.get(i);
				if (i > 0) {
					details.append("\n");
				}
				details.append(Component.translatable("command.spacecraft.blueprint.list.ignored_line", file.fileName(),
					Component.translatable(file.problem().translationKey())));
			}
			if (ignored.size() > IGNORED_SHOWN) {
				details.append("\n…");
			}
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.list.ignored", ignored.size())
				.withStyle(style -> style.withColor(ChatFormatting.YELLOW).withHoverEvent(new HoverEvent.ShowText(details))), false);
		}
	}

	private static Component line(CommandSourceStack source, BlueprintLibrary library, BlueprintIndex.Entry entry) {
		BlueprintInfo info = entry.info();
		String command = root(source) + " load " + commandToken(entry);
		MutableComponent hover = details(source, library, entry).copy().append("\n")
			.append(Component.translatable("command.spacecraft.blueprint.details.click", root(source) + " load").withStyle(ChatFormatting.GRAY));
		return Component.translatable("command.spacecraft.blueprint.list.line", Component.literal(info.name()).withStyle(ChatFormatting.AQUA),
				info.blocks(), author(source, library, info), date(info), info.shortId())
			.withStyle(style -> style.withClickEvent(new ClickEvent.SuggestCommand(command)).withHoverEvent(new HoverEvent.ShowText(hover)));
	}

	private static Component details(CommandSourceStack source, BlueprintLibrary library, BlueprintIndex.Entry entry) {
		BlueprintInfo info = entry.info();
		return Component.translatable("command.spacecraft.blueprint.details", Component.literal(info.name()).withStyle(ChatFormatting.AQUA),
			entry.fileName(), info.blocks(), author(source, library, info), date(info), info.id().toString());
	}

	private static Component author(CommandSourceStack source, BlueprintLibrary library, BlueprintInfo info) {
		boolean anonymous = info.authorName().isBlank();
		return switch (library.relation(viewer(source), info)) {
			case OWN -> Component.translatable("command.spacecraft.blueprint.author.you");
			case SHARED -> anonymous ? Component.translatable("command.spacecraft.blueprint.author.shared_anonymous")
				: Component.translatable("command.spacecraft.blueprint.author.shared", info.authorName());
			case OTHER -> anonymous ? Component.translatable("command.spacecraft.blueprint.author.unknown") : Component.literal(info.authorName());
		};
	}

	private static String date(BlueprintInfo info) {
		return DATE.format(Instant.ofEpochMilli(info.created()));
	}

	private static Component button(String key, String command, ChatFormatting color) {
		return Component.translatable(key).withStyle(style -> style.withColor(color).withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(command))));
	}

	// --- load, info, give --------------------------------------------------------------------------------

	/**
	 * Écrit le plan désigné sur un plan vierge tenu en main principale : un seul de la pile est consommé ; le plan écrit reste en
	 * main si la pile n'en comptait qu'un, sinon il va dans l'inventaire (ou au sol). Refus : pas de joueur, pas de plan vierge en
	 * main, plan introuvable, ambigu, d'un autre joueur, fichier disparu ou illisible.
	 */
	public static int load(CommandSourceStack source, BlueprintLibrary library, String query) {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.player_only"));
			return 0;
		}
		if (!BlueprintItem.isBlank(player.getMainHandItem())) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.load.no_blank"));
			return 0;
		}
		BlueprintIndex.Entry entry = find(source, library, query, Access.LOAD);
		if (entry == null) {
			return 0;
		}
		BlueprintData data = readOrReport(source, library, entry);
		if (data == null) {
			return 0;
		}
		ItemStack held = player.getMainHandItem();
		if (!BlueprintItem.isBlank(held)) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.load.no_blank"));
			return 0;
		}
		BlueprintItem.write(player, InteractionHand.MAIN_HAND, held, BlueprintRef.of(data.info()));
		String fileName = entry.fileName();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.load.done", data.name(), data.totalBlockCount(), fileName), false);
		return 1;
	}

	/** Plan relu (fichier vérifié), sinon null (refus envoyé). */
	static @Nullable BlueprintData readOrReport(CommandSourceStack source, BlueprintLibrary library, BlueprintIndex.Entry entry) {
		return switch (library.read(entry.id())) {
			case BlueprintLibrary.ReadResult.Loaded loaded -> loaded.data();
			case BlueprintLibrary.ReadResult.Missing missing -> {
				source.sendFailure(Component.translatable("command.spacecraft.blueprint.load.missing", entry.info().name()));
				yield null;
			}
			case BlueprintLibrary.ReadResult.Unreadable unreadable -> {
				source.sendFailure(Component.translatable("command.spacecraft.blueprint.load.unreadable", unreadable.fileName(),
					Component.translatable(unreadable.problem().translationKey())));
				yield null;
			}
		};
	}

	public static int info(CommandSourceStack source, BlueprintLibrary library, String query) {
		BlueprintIndex.Entry entry = find(source, library, query, Access.LOAD);
		if (entry == null) {
			return 0;
		}
		Component details = details(source, library, entry);
		source.sendSuccess(() -> details, false);
		return 1;
	}

	/** Opérateurs : donne un plan écrit, sans plan vierge (rangé dans l'inventaire, ou lâché). */
	public static int give(CommandSourceStack source, BlueprintLibrary library, String query) {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.player_only"));
			return 0;
		}
		BlueprintIndex.Entry entry = find(source, library, query, Access.ALL);
		if (entry == null) {
			return 0;
		}
		BlueprintData data = readOrReport(source, library, entry);
		if (data == null) {
			return 0;
		}
		ItemStack stack = new ItemStack(ModItems.BLUEPRINT);
		stack.set(ModDataComponents.BLUEPRINT, BlueprintRef.of(data.info()));
		BlueprintItem.giveOrDrop(player, stack);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.given", data.name()), false);
		return 1;
	}

	/**
	 * Joueur distant (bibliothèque côté client, 2026-12-05, D6) : envoie un plan de la bibliothèque du serveur sur son PC, qui
	 * l'enregistre dans son dossier {@code blueprints/} ; mêmes droits que {@code load}. Refusé à l'hôte d'une partie solo, dont le
	 * dossier est déjà celui du serveur. Une fois par seconde au plus.
	 */
	public static int download(CommandSourceStack source, BlueprintLibrary library, String query) {
		ServerPlayer player = source.getPlayer();
		if (player == null) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.player_only"));
			return 0;
		}
		if (BlueprintCapture.sharesFolder(player)) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.download.host"));
			return 0;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.BLUEPRINT_DOWNLOAD, 1)) {
			source.sendFailure(Component.translatable("message.spacecraft.blueprint.upload.rate_limited"));
			return 0;
		}
		BlueprintIndex.Entry entry = find(source, library, query, Access.LOAD);
		if (entry == null) {
			return 0;
		}
		BlueprintData data = readOrReport(source, library, entry);
		if (data == null) {
			return 0;
		}
		return switch (BlueprintTransfer.sendToClient(player, BlueprintSavePayload.Reason.DOWNLOAD, data)) {
			case SENT -> {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.download.sent", data.name()), false);
				yield 1;
			}
			case NO_CHANNEL -> {
				source.sendFailure(Component.translatable("message.spacecraft.blueprint.no_client_mod"));
				yield 0;
			}
			case TOO_BIG -> {
				source.sendFailure(Component.translatable("message.spacecraft.blueprint.upload.too_big", BlueprintFiles.TRANSFER_MAX_BYTES >> 10));
				yield 0;
			}
			case ERROR -> {
				source.sendFailure(Component.translatable("message.spacecraft.blueprint.io_error"));
				yield 0;
			}
		};
	}

	// --- delete ------------------------------------------------------------------------------------------

	/**
	 * Supprime le fichier du plan désigné et ses copies écartées (même identifiant) : le sien ; tout pour un gestionnaire ; rien
	 * pour un joueur distant qui n'est pas opérateur (refus clair). Sans
	 * {@code confirmed}, rien n'est supprimé : la source reçoit une demande de confirmation, avec un bouton qui relance la commande
	 * sur l'identifiant complet suivi de {@code confirm}. Renvoie 1 si le fichier a été supprimé.
	 */
	public static int delete(CommandSourceStack source, BlueprintLibrary library, String query, boolean confirmed) {
		if (!sharesFolder(source) && !isManager(source)) {
			// Joueur distant (revue S7) : la bibliothèque du serveur est en lecture seule pour lui.
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.delete.remote_denied"));
			return 0;
		}
		BlueprintIndex.Entry entry = find(source, library, query, Access.DELETE);
		if (entry == null) {
			return 0;
		}
		BlueprintInfo info = entry.info();
		String fileName = entry.fileName();
		if (!confirmed) {
			String command = root(source) + " delete " + info.id() + " confirm";
			Component confirm = Component.translatable("command.spacecraft.blueprint.delete.button").withStyle(style -> style.withColor(ChatFormatting.RED)
				.withBold(true).withClickEvent(new ClickEvent.RunCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.delete.button_hover"))));
			int copies = library.duplicatesOf(info.id()).size();
			source.sendSuccess(() -> (copies == 0 ? Component.translatable("command.spacecraft.blueprint.delete.confirm", info.name(), fileName, confirm)
				: Component.translatable("command.spacecraft.blueprint.delete.confirm_copies", info.name(), fileName, copies, confirm))
				.withStyle(ChatFormatting.YELLOW), false);
			return 0;
		}
		if (!library.delete(info.id())) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.delete.failed", fileName));
			return 0;
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.deleted", info.name(), fileName), true);
		return 1;
	}

	// --- uploads (dépôt des plans reçus) -----------------------------------------------------------------------

	/** Nom d'un joueur : connecté, sinon dans le cache des noms du serveur (sans requête réseau) ; null s'il est inconnu. */
	private static @Nullable String playerName(MinecraftServer server, UUID id) {
		ServerPlayer online = server.getPlayerList().getPlayer(id);
		if (online != null) {
			return online.getScoreboardName();
		}
		return server.services().nameToIdCache().get(id).map(NameAndId::name).orElse(null);
	}

	/**
	 * Joueur désigné pour le dépôt : UUID, nom d'un joueur connecté, ou nom (sans casse) d'un propriétaire de plans du dépôt connu du
	 * serveur. Jamais de requête réseau ; null (refus envoyé) sinon.
	 */
	private static @Nullable UUID resolveOwner(CommandSourceStack source, String query) {
		return resolveOwner(source, query, uploadOwners(source.getServer()), "command.spacecraft.blueprint.uploads.unknown_player");
	}

	/** Comme {@link #resolveOwner(CommandSourceStack, String)}, parmi les propriétaires {@code known} ; refus : {@code unknownKey}. */
	private static @Nullable UUID resolveOwner(CommandSourceStack source, String query, Collection<UUID> known, String unknownKey) {
		MinecraftServer server = source.getServer();
		try {
			return UUID.fromString(query);
		} catch (IllegalArgumentException e) {
			// Un nom.
		}
		ServerPlayer online = server.getPlayerList().getPlayerByName(query);
		if (online != null) {
			return online.getUUID();
		}
		for (UUID owner : known) {
			String name = playerName(server, owner);
			if (name != null && name.equalsIgnoreCase(query)) {
				return owner;
			}
		}
		source.sendFailure(Component.translatable(unknownKey, query));
		return null;
	}

	private static Collection<UUID> uploadOwners(MinecraftServer server) {
		return UploadedBlueprints.get(server).owners().keySet();
	}

	private static Collection<UUID> protectedOwners(MinecraftServer server) {
		return ProtectedBlueprints.store(server).owners().keySet();
	}

	private static Component ownerLabel(MinecraftServer server, UUID owner) {
		String name = playerName(server, owner);
		return Component.literal(name != null ? name : owner.toString()).withStyle(ChatFormatting.AQUA);
	}

	private static long kibibytes(long bytes) {
		return (bytes + 1023) >> 10;
	}

	/**
	 * Opérateurs : {@code uploads list} donne les joueurs du dépôt (plans, octets ; clic : leur liste) ; {@code uploads list <joueur>}
	 * ses plans, du plus au moins récemment utilisé (nom, taille, dernier usage, identifiant court ; nom inconnu tant que
	 * l'ouverture ne l'a pas lu : « ? »). Au plus {@value #UPLOAD_LINES} lignes.
	 */
	public static int uploadsList(CommandSourceStack source, @Nullable String query) {
		MinecraftServer server = source.getServer();
		UploadedBlueprints repository = UploadedBlueprints.get(server);
		if (query == null) {
			Map<UUID, long[]> owners = repository.owners();
			if (owners.isEmpty()) {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.empty").withStyle(ChatFormatting.GRAY), false);
				return 0;
			}
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.header", repository.size(),
				kibibytes(repository.totalBytes()), owners.size()).withStyle(ChatFormatting.GOLD), false);
			int shown = 0;
			for (Map.Entry<UUID, long[]> owner : owners.entrySet()) {
				if (shown++ >= UPLOAD_LINES) {
					break;
				}
				String command = root(source) + " uploads list " + owner.getKey();
				Component line = Component.translatable("command.spacecraft.blueprint.uploads.owner_line", ownerLabel(server, owner.getKey()),
						owner.getValue()[0], kibibytes(owner.getValue()[1]))
					.withStyle(style -> style.withClickEvent(new ClickEvent.RunCommand(command))
						.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.uploads.owner_hover"))));
				source.sendSuccess(() -> line, false);
			}
			if (owners.size() > UPLOAD_LINES) {
				source.sendSuccess(() -> Component.literal("… +" + (owners.size() - UPLOAD_LINES)).withStyle(ChatFormatting.GRAY), false);
			}
			return owners.size();
		}
		UUID owner = resolveOwner(source, query);
		if (owner == null) {
			return 0;
		}
		List<UploadedBlueprints.Entry> entries = repository.entriesOf(owner).stream()
			.sorted(Comparator.comparingLong(UploadedBlueprints.Entry::lastUsed).reversed()).toList();
		Component who = ownerLabel(server, owner);
		if (entries.isEmpty()) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.player_empty", who).withStyle(ChatFormatting.GRAY),
				false);
			return 0;
		}
		long total = entries.stream().mapToLong(UploadedBlueprints.Entry::size).sum();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.player_header", who, entries.size(), kibibytes(total))
			.withStyle(ChatFormatting.GOLD), false);
		for (int i = 0; i < Math.min(entries.size(), UPLOAD_LINES); i++) {
			UploadedBlueprints.Entry entry = entries.get(i);
			String name = entry.name() != null ? entry.name() : "?";
			Component line = Component.translatable("command.spacecraft.blueprint.uploads.line", Component.literal(name).withStyle(ChatFormatting.AQUA),
				kibibytes(entry.size()), DATE.format(Instant.ofEpochMilli(entry.lastUsed())), entry.id().toString().substring(0, 8))
				.withStyle(style -> style.withHoverEvent(new HoverEvent.ShowText(Component.literal(entry.id().toString()))));
			source.sendSuccess(() -> line, false);
		}
		if (entries.size() > UPLOAD_LINES) {
			source.sendSuccess(() -> Component.literal("… +" + (entries.size() - UPLOAD_LINES)).withStyle(ChatFormatting.GRAY), false);
		}
		return entries.size();
	}

	/**
	 * Opérateurs : retire du dépôt tous les plans d'un joueur. Sans {@code confirmed}, rien n'est retiré : demande de confirmation
	 * avec un bouton qui relance la commande sur l'UUID du joueur suivi de {@code confirm}. Les copies déjà chargées dans des
	 * projecteurs restent ; les objets qui portent ces plans ne les chargent plus. Renvoie le nombre de plans retirés.
	 */
	public static int uploadsPurge(CommandSourceStack source, String query, boolean confirmed) {
		MinecraftServer server = source.getServer();
		UUID owner = resolveOwner(source, query);
		if (owner == null) {
			return 0;
		}
		UploadedBlueprints repository = UploadedBlueprints.get(server);
		List<UploadedBlueprints.Entry> entries = repository.entriesOf(owner);
		Component who = ownerLabel(server, owner);
		if (entries.isEmpty()) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.uploads.player_empty", who));
			return 0;
		}
		if (!confirmed) {
			String command = root(source) + " uploads purge " + owner + " confirm";
			long total = entries.stream().mapToLong(UploadedBlueprints.Entry::size).sum();
			Component confirm = Component.translatable("command.spacecraft.blueprint.uploads.purge.button").withStyle(style -> style
				.withColor(ChatFormatting.RED).withBold(true).withClickEvent(new ClickEvent.RunCommand(command))
				.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.uploads.purge.button_hover"))));
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.purge.confirm", entries.size(), who, kibibytes(total),
				confirm).withStyle(ChatFormatting.YELLOW), false);
			return 0;
		}
		int purged = repository.purge(owner);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.purged", purged, who), true);
		return purged;
	}

	/** Opérateurs : relit l'index du dépôt depuis le disque (fichiers supprimés ou posés à la main). Renvoie le nombre de plans. */
	public static int uploadsRescan(CommandSourceStack source) {
		UploadedBlueprints repository = UploadedBlueprints.get(source.getServer());
		int count = repository.rescan();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.uploads.rescanned", count, kibibytes(repository.totalBytes())),
			true);
		return count;
	}

	// --- protected (copies protégées de l'hôtel des ventes, P9_DESIGN §9.9) -----------------------------------------

	/**
	 * Opérateurs : {@code protected list} donne le dépôt des copies protégées (copies, octets, plafonds ; créateurs, clic : leur
	 * liste) ; {@code protected list <joueur>} les copies dont il est le créateur, de la plus à la moins récemment utilisée. Au
	 * plus {@value #UPLOAD_LINES} lignes.
	 */
	public static int protectedList(CommandSourceStack source, @Nullable String query) {
		MinecraftServer server = source.getServer();
		UploadedBlueprints store = ProtectedBlueprints.store(server);
		if (query == null) {
			Map<UUID, long[]> owners = store.owners();
			if (owners.isEmpty()) {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.empty").withStyle(ChatFormatting.GRAY), false);
			} else {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.header", store.size(),
					kibibytes(store.totalBytes()), owners.size()).withStyle(ChatFormatting.GOLD), false);
			}
			UploadedBlueprints.Quota limits = ProtectedBlueprints.limits();
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.limits", limits.plansPerPlayer(),
				kibibytes(limits.bytesPerPlayer()), limits.plansPerWorld(), kibibytes(limits.bytesPerWorld())).withStyle(ChatFormatting.GRAY), false);
			if (store.size() >= limits.plansPerWorld() || store.totalBytes() >= limits.bytesPerWorld()) {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.full").withStyle(ChatFormatting.RED), false);
			}
			int shown = 0;
			for (Map.Entry<UUID, long[]> owner : owners.entrySet()) {
				if (shown++ >= UPLOAD_LINES) {
					break;
				}
				String command = root(source) + " protected list " + owner.getKey();
				Component line = Component.translatable("command.spacecraft.blueprint.protected.owner_line", ownerLabel(server, owner.getKey()),
						owner.getValue()[0], kibibytes(owner.getValue()[1]))
					.withStyle(style -> style.withClickEvent(new ClickEvent.RunCommand(command))
						.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.protected.owner_hover"))));
				source.sendSuccess(() -> line, false);
			}
			if (owners.size() > UPLOAD_LINES) {
				source.sendSuccess(() -> Component.literal("… +" + (owners.size() - UPLOAD_LINES)).withStyle(ChatFormatting.GRAY), false);
			}
			return store.size();
		}
		UUID owner = resolveOwner(source, query, protectedOwners(server), "command.spacecraft.blueprint.protected.unknown_player");
		if (owner == null) {
			return 0;
		}
		List<UploadedBlueprints.Entry> entries = store.entriesOf(owner).stream()
			.sorted(Comparator.comparingLong(UploadedBlueprints.Entry::lastUsed).reversed()).toList();
		Component who = ownerLabel(server, owner);
		if (entries.isEmpty()) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.player_empty", who).withStyle(ChatFormatting.GRAY),
				false);
			return 0;
		}
		long total = entries.stream().mapToLong(UploadedBlueprints.Entry::size).sum();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.player_header", who, entries.size(), kibibytes(total))
			.withStyle(ChatFormatting.GOLD), false);
		for (int i = 0; i < Math.min(entries.size(), UPLOAD_LINES); i++) {
			source.sendSuccess(entryLine(entries.get(i), null), false);
		}
		if (entries.size() > UPLOAD_LINES) {
			source.sendSuccess(() -> Component.literal("… +" + (entries.size() - UPLOAD_LINES)).withStyle(ChatFormatting.GRAY), false);
		}
		return entries.size();
	}

	/** Ligne d'une copie : nom, taille, dernier usage, identifiant court (survol : complet) ; {@code creator} : ajouté s'il est donné. */
	private static Supplier<Component> entryLine(UploadedBlueprints.Entry entry, @Nullable Component creator) {
		Component name = Component.literal(entry.name() != null ? entry.name() : "?").withStyle(ChatFormatting.AQUA);
		String date = DATE.format(Instant.ofEpochMilli(entry.lastUsed()));
		String id = entry.id().toString().substring(0, 8);
		MutableComponent line = creator == null
			? Component.translatable("command.spacecraft.blueprint.protected.line", name, kibibytes(entry.size()), date, id)
			: Component.translatable("command.spacecraft.blueprint.protected.prune.line", name, kibibytes(entry.size()), date, creator, id);
		Component styled = line.withStyle(style -> style.withHoverEvent(new HoverEvent.ShowText(Component.literal(entry.id().toString()))));
		return () -> styled;
	}

	/**
	 * Opérateurs : supprime les copies protégées inutilisées depuis {@code days} jours (au moins
	 * {@value ProtectedBlueprints#MIN_PRUNE_DAYS}) et citées par aucune liste d'épinglage. Sans {@code confirmed}, rien n'est
	 * supprimé : liste des copies visées et bouton qui relance la commande suivie de {@code confirm}. Une liste d'épinglage
	 * illisible arrête tout. Renvoie le nombre de copies supprimées.
	 */
	public static int protectedPrune(CommandSourceStack source, int days, boolean confirmed) {
		MinecraftServer server = source.getServer();
		ProtectedBlueprints.PruneResult result = ProtectedBlueprints.prune(server, days, confirmed);
		if (result.failedSource() != null) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.protected.prune.pinned_error", result.failedSource()));
			return 0;
		}
		List<UploadedBlueprints.Entry> candidates = result.candidates();
		if (candidates.isEmpty()) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.prune.none", days).withStyle(ChatFormatting.GRAY),
				false);
			return 0;
		}
		long total = candidates.stream().mapToLong(UploadedBlueprints.Entry::size).sum();
		if (result.deleted()) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.pruned", candidates.size(), days, kibibytes(total)),
				true);
			return candidates.size();
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.prune.preview", candidates.size(), days,
			kibibytes(total)).withStyle(ChatFormatting.YELLOW), false);
		for (int i = 0; i < Math.min(candidates.size(), UPLOAD_LINES); i++) {
			UploadedBlueprints.Entry entry = candidates.get(i);
			source.sendSuccess(entryLine(entry, ownerLabel(server, entry.owner())), false);
		}
		if (candidates.size() > UPLOAD_LINES) {
			source.sendSuccess(() -> Component.literal("… +" + (candidates.size() - UPLOAD_LINES)).withStyle(ChatFormatting.GRAY), false);
		}
		String command = root(source) + " protected prune " + days + " confirm";
		Component confirm = Component.translatable("command.spacecraft.blueprint.protected.prune.button").withStyle(style -> style
			.withColor(ChatFormatting.RED).withBold(true).withClickEvent(new ClickEvent.RunCommand(command))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.protected.prune.button_hover"))));
		source.sendSuccess(() -> confirm, false);
		return 0;
	}

	/** Opérateurs : relit l'index des copies protégées depuis le disque. Renvoie le nombre de copies. */
	public static int protectedRescan(CommandSourceStack source) {
		UploadedBlueprints store = ProtectedBlueprints.store(source.getServer());
		int count = store.rescan();
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.protected.rescanned", count, kibibytes(store.totalBytes())),
			true);
		return count;
	}

	// --- preview (essai de l'aperçu 3D sans l'hôtel des ventes) ----------------------------------------------------

	/** Case de l'aperçu dans le menu d'essai : celle de l'hôtel des ventes (index 13 d'un menu 9 × 6). */
	public static final int PREVIEW_SLOT = 13;

	/**
	 * Opérateurs : ouvre un menu 9 × 6 générique, y pose une copie du plan écrit tenu en main principale (case
	 * {@value #PREVIEW_SLOT}), puis, juste après l'ouverture, en demande l'aperçu 3D ({@code BlueprintMarketApi#showPreview}) comme
	 * le fera l'hôtel des ventes. Essais en solo et test client. La copie peut être prise dans le menu : réservé aux opérateurs, qui
	 * peuvent de toute façon dupliquer des objets. À la fermeture, la copie de la case {@value #PREVIEW_SLOT} disparaît et tout
	 * objet déposé dans le menu revient au joueur.
	 */
	public static int preview(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		ItemStack held = player == null ? ItemStack.EMPTY : player.getMainHandItem();
		if (player == null || BlueprintMarketApi.plan(held).isEmpty()) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.preview.no_plan"));
			return 0;
		}
		SimpleContainer container = new SimpleContainer(54);
		container.setItem(PREVIEW_SLOT, held.copyWithCount(1));
		player.openMenu(new SimpleMenuProvider((id, inventory, opener) -> new ChestMenu(MenuType.GENERIC_9x6, id, inventory, container, 6) {
			@Override
			public void removed(Player closer) {
				super.removed(closer);
				container.removeItemNoUpdate(PREVIEW_SLOT);
				clearContainer(closer, container);
			}
		}, Component.translatable("command.spacecraft.blueprint.preview.title")));
		int containerId = player.containerMenu.containerId;
		MinecraftServer server = source.getServer();
		server.execute(() -> {
			if (player.isRemoved() || player.containerMenu.containerId != containerId) {
				return;
			}
			BlueprintMarketApi.Preview result = BlueprintMarketApi.showPreview(player, PREVIEW_SLOT);
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.preview.result", result.name()), false);
		});
		return 1;
	}

	// --- folder ------------------------------------------------------------------------------------------

	/**
	 * Dossier de la bibliothèque : chemin complet pour un gestionnaire (clic : copier ; hôte d'une partie solo : bouton
	 * « Ouvrir »), simple mention pour un joueur (le chemin du serveur ne le regarde pas).
	 */
	public static int folder(CommandSourceStack source, BlueprintLibrary library) {
		if (!isManager(source)) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.folder.server"), false);
			return 1;
		}
		String path = library.directory().toString();
		MutableComponent link = Component.literal(path).withStyle(style -> style.withUnderlined(true).withClickEvent(new ClickEvent.CopyToClipboard(path))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.folder.copy"))));
		MutableComponent message = Component.translatable("command.spacecraft.blueprint.folder.path", link);
		if (isSingleplayerOwner(source)) {
			message.append(" ").append(Component.translatable("command.spacecraft.blueprint.folder.open").withStyle(style -> style
				.withColor(ChatFormatting.GREEN).withClickEvent(new ClickEvent.RunCommand("/blueprint folder open"))
				.withHoverEvent(new HoverEvent.ShowText(Component.translatable("command.spacecraft.blueprint.folder.open_hover")))));
		}
		source.sendSuccess(() -> message, false);
		return 1;
	}

	/** Hôte d'une partie solo : demande à son client d'ouvrir le dossier des plans dans l'explorateur de fichiers. */
	public static int openFolder(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		if (player == null || !isSingleplayerOwner(source) || !ServerPlayNetworking.canSend(player, BlueprintFolderPayload.TYPE)) {
			source.sendFailure(Component.translatable("command.spacecraft.blueprint.folder.open_denied"));
			return 0;
		}
		ServerPlayNetworking.send(player, BlueprintFolderPayload.INSTANCE);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.blueprint.folder.opening"), false);
		return 1;
	}
}
