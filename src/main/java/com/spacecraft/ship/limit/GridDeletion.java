package com.spacecraft.ship.limit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Suppression définitive, par un joueur, d'une grille de son propre compte ({@code /spacecraft ship limit delete <id> [confirm]},
 * 2026-12-26) : ses débris ne le bloquent plus à sa limite ({@link ShipLimits}). La grille part du monde avec ses têtes
 * d'articulation et tout son contenu ({@link DeletionGroup}) : rien n'est rendu.
 *
 * <p>Deux temps : la première commande décrit la grille avec ses vrais chiffres et dit déjà si elle serait refusée
 * ({@link #describe}) ; {@code confirm} n'agit que sur la grille décrite en dernier au même joueur, dans les {@value #CONFIRM_TICKS}
 * ticks ({@link #confirm}). Tout est alors relu : la grille est dans son compte, personne n'est à bord, aucun bloc n'est à un autre
 * équipage, aucune protection ne s'y oppose. Refus : rien n'a changé. Le même identifiant peut désigner entre-temps plus que ce qui a
 * été décrit (débris relié à une base) : si un chiffre a augmenté ({@link Asked#outgrown}), rien n'est supprimé et la grille est décrite
 * de nouveau.
 *
 * <p><b>Grille déchargée</b>, vue en partie ou pas à jour : aux deux temps, elle est d'abord cherchée et ses chunks chargés
 * ({@link GridLoading}), une recherche à la fois par joueur, {@value #MAX_SEARCHES} pour tout le serveur, {@value #WAIT_TICKS} ticks au
 * plus. Introuvable, elle reste au registre : la garde contre la duplication en dépend ({@link ShipRegistry}). Le départ du joueur ou
 * l'arrêt du serveur abandonne la recherche.
 *
 * <p>Un vaisseau disparaît comme par {@code /spacecraft ship delete} ; une base est retirée du monde bloc par bloc, un nombre borné par
 * tick ({@link BaseRemoval}). Chaque suppression est écrite dans le journal du serveur. Fil du serveur.
 */
public final class GridDeletion {
	/** Durée d'une demande, entre sa description et sa confirmation (ticks) : 60 s. */
	public static final int CONFIRM_TICKS = 1200;
	/** Recherche d'une grille déchargée (ticks) : 10 s. */
	public static final int WAIT_TICKS = 200;
	/** Recherches à la fois pour tout le serveur : chacune peut tenir {@value GridLoading#MAX_CHUNKS} chunks chargés. */
	public static final int MAX_SEARCHES = 2;
	/** Attente après une recherche qui n'a rien supprimé (ticks) : 5 s. */
	public static final int COOLDOWN_TICKS = 100;
	/** Durée des identifiants proposés à la complétion (ticks) : un client la redemande à chaque touche. */
	public static final int IDS_TICKS = 20;
	/** Commandes de suppression par seconde et par joueur. */
	private static final int PER_SECOND = 2;

	public static final String COMMAND = "/spacecraft ship limit delete ";
	private static final String KEY = "message.spacecraft.ship.limit.delete.";

	/** Réponse à une commande. */
	public record Answer(boolean success, Component message) {
	}

	/** Dernière grille décrite à un joueur : le tick, et ce qui lui a été dit (blocs retirés, têtes d'articulation, objets perdus). */
	private record Asked(GridIds.Target target, long tick, int blocks, int heads, long items) {
		/** La grille a-t-elle plus à perdre que ce qui a été décrit ? */
		boolean outgrown(DeletionGroup group, DeletionGroup.Inspection inspection) {
			return inspection.blocks() > blocks || group.heads() > heads || inspection.items() > items;
		}
	}

	/** Identifiants proposés à un joueur au tick {@code tick}. */
	private record Proposed(List<String> ids, long tick) {
	}

	/** Recherche d'une grille déchargée ; {@code asked} : la demande à confirmer, ou null pour une description. */
	private static final class Search {
		final UUID player;
		final GridIds.Target target;
		final @Nullable Asked asked;
		final String id;
		final long started;
		final GridLoading chunks;

		Search(UUID player, GridIds.Target target, @Nullable Asked asked, String id, MinecraftServer server) {
			this.player = player;
			this.target = target;
			this.asked = asked;
			this.id = id;
			this.started = server.getTickCount();
			this.chunks = new GridLoading(server);
		}
	}

	private static final Map<UUID, Asked> ASKED = new HashMap<>();
	private static final Map<UUID, Search> SEARCHES = new HashMap<>();
	/** Tick à partir duquel un joueur peut chercher de nouveau une grille déchargée. */
	private static final Map<UUID, Long> COOLDOWN = new HashMap<>();
	/** Tick à partir duquel un joueur peut refaire examiner une grille : plus elle est grosse, plus il attend. */
	private static final Map<UUID, Long> EXAMINED = new HashMap<>();
	private static final Map<UUID, Proposed> PROPOSED = new HashMap<>();

	private GridDeletion() {
	}

	public static void initialize() {
		GridLoading.initialize();
		ServerTickEvents.END_SERVER_TICK.register(GridDeletion::tick);
		ServerPlayerEvents.LEAVE.register(GridDeletion::cancel);
		ServerLevelEvents.UNLOAD.register((server, level) -> BaseRemoval.forget(level));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			SEARCHES.values().forEach(search -> search.chunks.release());
			SEARCHES.clear();
			BaseRemoval.finishAll();
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			ASKED.clear();
			COOLDOWN.clear();
			EXAMINED.clear();
			PROPOSED.clear();
		});
	}

	/** Le joueur s'en va : sa demande et sa recherche sont abandonnées (un retrait déjà commencé va au bout). */
	public static void cancel(ServerPlayer player) {
		ASKED.remove(player.getUUID());
		COOLDOWN.remove(player.getUUID());
		EXAMINED.remove(player.getUUID());
		PROPOSED.remove(player.getUUID());
		Search search = SEARCHES.remove(player.getUUID());
		if (search != null) {
			search.chunks.release();
		}
	}

	/** Le joueur attend-il qu'une grille déchargée soit retrouvée ? */
	public static boolean isSearching(ServerPlayer player) {
		return SEARCHES.containsKey(player.getUUID());
	}

	/** Une base que ce joueur supprime est-elle encore en cours de retrait ? */
	public static boolean isRemoving(ServerPlayer player) {
		return BaseRemoval.isRunning(player.getUUID());
	}

	/** Couture de test : vieillit la demande du joueur de {@code ticks}, sans attendre. */
	public static void age(ServerPlayer player, int ticks) {
		if (!TestHooks.available()) {
			throw new IllegalStateException("Demande de suppression vieillie hors de l'environnement de test");
		}
		ASKED.computeIfPresent(player.getUUID(), (id, asked) -> new Asked(asked.target(), asked.tick() - ticks, asked.blocks(),
			asked.heads(), asked.items()));
	}

	// --- Commande ---------------------------------------------------------------------------------------------------

	/** Identifiant de la liste d'un joueur, cliquable : la commande de suppression est écrite dans son chat, pas envoyée. */
	static Component link(String id) {
		return Component.literal(id).withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
			.withClickEvent(new ClickEvent.SuggestCommand(COMMAND + id))
			.withHoverEvent(new HoverEvent.ShowText(text("hover", "Cliquer pour préparer sa suppression (rien n'est supprimé tout de suite)"))));
	}

	/** Identifiants des grilles comptées du joueur, pour la complétion ; relus au plus toutes les {@value #IDS_TICKS} ticks. */
	public static List<String> ids(ServerPlayer player) {
		if (player instanceof FakePlayer) {
			return List.of();
		}
		MinecraftServer server = player.level().getServer();
		long now = server.getTickCount();
		Proposed last = PROPOSED.get(player.getUUID());
		if (last == null || now - last.tick() >= IDS_TICKS) {
			last = new Proposed(ShipLimits.count(server, player.getUUID()).ids(), now);
			PROPOSED.put(player.getUUID(), last);
		}
		return last.ids();
	}

	/**
	 * Premier temps : décrit la grille {@code id} et ce qui serait perdu, avec le bouton qui confirme ; ou dit pourquoi c'est refusé.
	 * Pas chargée en entier, ou pas à jour : elle est cherchée, et la description suit dans le chat.
	 */
	public static Answer describe(ServerPlayer player, String id) {
		Answer early = early(player);
		if (early != null) {
			return early;
		}
		MinecraftServer server = player.level().getServer();
		ASKED.remove(player.getUUID());
		ShipLimits.Count count = ShipLimits.count(server, player.getUUID());
		GridIds.Match match = count.find(id);
		if (match.target() == null) {
			return unknown(id, match);
		}
		return examine(player, match.target(), null, shownId(count, match.target()));
	}

	/** Second temps : supprime la grille {@code id}, si c'est bien celle qui vient d'être décrite à ce joueur. */
	public static Answer confirm(ServerPlayer player, String id) {
		Answer early = early(player);
		if (early != null) {
			return early;
		}
		MinecraftServer server = player.level().getServer();
		ShipLimits.Count count = ShipLimits.count(server, player.getUUID());
		GridIds.Match match = count.find(id);
		if (match.target() == null) {
			return unknown(id, match);
		}
		Asked asked = ASKED.get(player.getUUID());
		if (asked == null || !asked.target().equals(match.target()) || expired(asked.tick(), server.getTickCount())) {
			return failure("confirm_first", "Demandez d'abord la suppression de cette grille : %s", COMMAND + shownId(count, match.target()));
		}
		return examine(player, match.target(), asked, shownId(count, match.target()));
	}

	/** Répond tout de suite si la grille est chargée et à jour ; sinon, commence à la chercher. */
	private static Answer examine(ServerPlayer player, GridIds.Target target, @Nullable Asked asked, String shown) {
		MinecraftServer server = player.level().getServer();
		DeletionGroup group = DeletionGroup.find(server, target, Set.of());
		if (group == null) {
			return unknown(shown, GridIds.Match.NONE);
		}
		if (group.complete()) {
			return answer(player, target, asked, group);
		}
		// La grille qui vient d'être décrite se confirme sans attendre : seule sa propre recherche a fait courir le délai.
		Long until = COOLDOWN.get(player.getUUID());
		if (until != null && server.getTickCount() < until && (asked == null || asked.tick() + COOLDOWN_TICKS < until)) {
			return failure("wait", "Attendez quelques secondes avant de chercher de nouveau une grille déchargée");
		}
		if (SEARCHES.size() >= MAX_SEARCHES) {
			return failure("crowded", "Le serveur cherche déjà d'autres grilles : réessayez dans quelques secondes");
		}
		SEARCHES.put(player.getUUID(), new Search(player.getUUID(), target, asked, shown, server));
		return new Answer(true, text("searching", "Recherche et vérification de la grille… (%s secondes au plus)", WAIT_TICKS / 20));
	}

	/** Demande de {@code asked} trop ancienne au tick {@code now} (ou horloge repartie de zéro). */
	static boolean expired(long asked, long now) {
		return now - asked >= CONFIRM_TICKS || now < asked;
	}

	/** Refus avant tout examen : faux joueur, suppression déjà en cours, commandes trop rapprochées. */
	private static @Nullable Answer early(ServerPlayer player) {
		if (player instanceof FakePlayer) {
			return failure("players_only", "Seul un joueur peut supprimer une de ses grilles");
		}
		if (isSearching(player) || isRemoving(player)) {
			return failure("busy", "Une de vos grilles est déjà en cours de recherche ou de suppression");
		}
		boolean tooFast = player.level().getServer().getTickCount() < EXAMINED.getOrDefault(player.getUUID(), 0L)
			|| !RateLimits.tryConsume(player, RateLimits.Channel.GRID_DELETION, PER_SECOND);
		return tooFast ? failure("too_fast", "Trop de demandes à la fois : réessayez dans quelques secondes") : null;
	}

	/** Examen complet du groupe, étalé par joueur au rythme d'un retrait (32 000 blocs : trois secondes avant le suivant). */
	private static DeletionGroup.Inspection inspect(ServerPlayer player, DeletionGroup group) {
		DeletionGroup.Inspection inspection = group.inspect(player);
		EXAMINED.put(player.getUUID(), (long) player.level().getServer().getTickCount() + inspection.blocks() / BaseRemoval.BLOCKS_PER_TICK);
		return inspection;
	}

	// --- Suppression ------------------------------------------------------------------------------------------------

	/**
	 * Réponse sur le groupe complet {@code group}, s'il est dans le compte du joueur à cet instant et que rien ne s'y oppose : supprimé si
	 * c'est bien ce que décrivait {@code asked} ; décrit, avec un nouveau bouton, s'il a grandi depuis ou si rien n'était à confirmer.
	 */
	private static Answer answer(ServerPlayer player, GridIds.Target target, @Nullable Asked asked, DeletionGroup group) {
		ShipLimits.Count count = ShipLimits.count(player.level().getServer(), player.getUUID());
		if (!counts(count, target)) {
			return failure("not_yours", "Cette grille n'est plus dans votre compte : rien n'est supprimé");
		}
		DeletionGroup.Inspection inspection = inspect(player, group);
		if (inspection.refusal() != null) {
			return new Answer(false, inspection.refusal());
		}
		boolean changed = asked != null && asked.outgrown(group, inspection);
		return asked == null || changed ? described(player, target, count, group, inspection, changed) : delete(player, target, count, group, inspection);
	}

	/** Description d'une grille permise, avec le bouton qui confirme ; c'est elle, et ces chiffres, que la confirmation visera. */
	private static Answer described(ServerPlayer player, GridIds.Target target, ShipLimits.Count count, DeletionGroup group,
		DeletionGroup.Inspection inspection, boolean changed) {
		String shown = shownId(count, target);
		MutableComponent message = Component.empty();
		if (changed) {
			message.append(text("changed", "Cette grille a changé depuis : rien n'est supprimé, relisez ce qui partirait.").withStyle(ChatFormatting.GOLD))
				.append("\n");
		}
		message.append(title(count, target, shown)).append("\n").append(text("blocks", "Blocs retirés : %s", inspection.blocks()));
		if (group.heads() > 0) {
			message.append(text("heads", " (avec %s tête(s) d'articulation)", group.heads()));
		}
		message.append("\n").append(text("items", "Contenu perdu : %s objets", inspection.items()));
		if (inspection.kept()) {
			message.append("\n").append(text("kept", "Les blocs de Minecraft qui la touchent restent en place"));
		}
		message.append("\n").append(text("warning", "Elle disparaît pour toujours, avec tout son contenu : rien n'est rendu.")
			.withStyle(ChatFormatting.RED));
		message.append("\n").append(text("button", "[Supprimer définitivement]").withStyle(style -> style.withColor(ChatFormatting.RED).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand(COMMAND + shown + " confirm"))
			.withHoverEvent(new HoverEvent.ShowText(Component.literal(COMMAND + shown + " confirm")))));
		message.append(" ").append(text("expires", "(dans les %s secondes)", CONFIRM_TICKS / 20));
		ASKED.put(player.getUUID(), new Asked(target, player.level().getServer().getTickCount(), inspection.blocks(), group.heads(),
			inspection.items()));
		return new Answer(true, message);
	}

	/** Supprime le groupe, tout étant vérifié. */
	private static Answer delete(ServerPlayer player, GridIds.Target target, ShipLimits.Count count, DeletionGroup group,
		DeletionGroup.Inspection inspection) {
		MinecraftServer server = player.level().getServer();
		String shown = shownId(count, target);
		Where where = where(count, target);
		ASKED.remove(player.getUUID());
		COOLDOWN.remove(player.getUUID());
		SpaceCraft.LOGGER.info("Limite de vaisseaux : {} ({}) supprime {} ({} {}) : {} blocs, {} objets, {} tête(s) d'articulation",
			player.getScoreboardName(), player.getUUID(), target instanceof GridIds.Target.Ship(UUID ship) ? "son vaisseau " + ship
				: "sa base n° " + shown, where.dimension().identifier(), where.pos().toShortString(), inspection.blocks(),
			inspection.items(), group.heads());
		// Les têtes d'abord, la plus éloignée en premier : jamais une tête sans ce qui la porte.
		for (ShipEntity ship : group.ships.reversed()) {
			ship.discard();
		}
		boolean finished = true;
		if (group.site != null) {
			int started = server.getTickCount();
			finished = BaseRemoval.start(player.getUUID(), group, ended -> {
				if (ended.removed() == 0) {
					SpaceCraft.LOGGER.warn("Limite de vaisseaux : aucun bloc de la base {} n'a pu être retiré", shown);
				}
				ServerPlayer online = server.getPlayerList().getPlayer(ended.player);
				if (online != null && server.getTickCount() != started) {
					online.sendSystemMessage(done(online, shown));
				}
			}).finished();
		}
		closeMenus(server);
		return new Answer(true, finished ? done(player, shown)
			: text("removing", "Suppression de la grille n° %1$s en cours (%2$s blocs)…", shown, inspection.blocks()));
	}

	private static Component done(ServerPlayer player, String shown) {
		return text("done", "Grille n° %1$s supprimée. Il vous reste %2$s vaisseaux et bases.", shown,
			ShipLimits.count(player.level().getServer(), player.getUUID()).total());
	}

	/** Écrans ouverts sur un bloc qui n'existe plus : fermés tout de suite. */
	private static void closeMenus(MinecraftServer server) {
		for (ServerPlayer player : List.copyOf(server.getPlayerList().getPlayers())) {
			if (player.containerMenu != player.inventoryMenu && !player.containerMenu.stillValid(player)) {
				player.closeContainer();
			}
		}
	}

	private static void tick(MinecraftServer server) {
		if (BaseRemoval.anyRunning()) {
			BaseRemoval.tick(server);
			closeMenus(server);
		}
		if (SEARCHES.isEmpty()) {
			return;
		}
		for (Search search : new ArrayList<>(SEARCHES.values())) {
			ServerPlayer player = server.getPlayerList().getPlayer(search.player);
			Answer answer = player == null ? null : step(server, player, search);
			if (player != null && answer == null) {
				continue;
			}
			SEARCHES.remove(search.player);
			if (answer != null) {
				// Supprimée : il n'y a plus de demande, la grille suivante se cherche aussitôt.
				if (!answer.success() || ASKED.containsKey(search.player)) {
					COOLDOWN.put(search.player, server.getTickCount() + (long) COOLDOWN_TICKS);
				}
				player.sendSystemMessage(answer.success() ? answer.message() : answer.message().copy().withStyle(ChatFormatting.RED));
			}
			search.chunks.release();
		}
	}

	/** Un tick de recherche : null tant qu'il faut attendre. */
	private static @Nullable Answer step(MinecraftServer server, ServerPlayer player, Search search) {
		DeletionGroup group = DeletionGroup.find(server, search.target, search.chunks.absent());
		if (group == null) {
			return unknown(search.id, GridIds.Match.NONE);
		}
		if (group.complete()) {
			return answer(player, search.target, search.asked, group);
		}
		search.chunks.want(group.missing);
		search.chunks.want(group.frontier);
		if (search.chunks.tooMany()) {
			return failure("too_spread", "Cette base s'étend trop loin pour être chargée d'un coup : approchez-vous, puis recommencez");
		}
		boolean nowhere = group.missing.stream().anyMatch(search.chunks.absent()::contains);
		if (nowhere || search.chunks.unreadable() || server.getTickCount() - search.started >= WAIT_TICKS) {
			SpaceCraft.LOGGER.warn("Limite de vaisseaux : grille {} de {} introuvable, recherche abandonnée (rien n'est oublié)", search.id,
				player.getScoreboardName());
			return failure("not_found", "La grille n° %s n'a pas été retrouvée dans le monde : rien n'est supprimé. Prévenez un administrateur si "
				+ "elle compte toujours", search.id);
		}
		return null;
	}

	// --- Textes -----------------------------------------------------------------------------------------------------

	private record Where(ResourceKey<Level> dimension, BlockPos pos) {
	}

	private static boolean counts(ShipLimits.Count count, GridIds.Target target) {
		return switch (target) {
			case GridIds.Target.Ship(UUID ship) -> count.ships().stream().anyMatch(located -> located.ship().equals(ship));
			case GridIds.Target.Base(long id) -> count.bases().stream().anyMatch(base -> base.id() == id);
		};
	}

	private static String shownId(ShipLimits.Count count, GridIds.Target target) {
		return switch (target) {
			case GridIds.Target.Ship(UUID ship) -> count.shipIds().get(ship);
			case GridIds.Target.Base(long id) -> Long.toString(id);
		};
	}

	private static Where where(ShipLimits.Count count, GridIds.Target target) {
		return switch (target) {
			case GridIds.Target.Ship(UUID ship) -> count.ships().stream().filter(located -> located.ship().equals(ship)).findFirst()
				.map(located -> new Where(located.dimension(), BlockPos.containing(located.position()))).orElseThrow();
			case GridIds.Target.Base(long id) -> count.bases().stream().filter(base -> base.id() == id).findFirst()
				.map(base -> new Where(base.dimension(), base.anchor())).orElseThrow();
		};
	}

	private static MutableComponent title(ShipLimits.Count count, GridIds.Target target, String shown) {
		Where where = where(count, target);
		boolean ship = target instanceof GridIds.Target.Ship;
		return text(ship ? "title_ship" : "title_base", ship ? "Supprimer le vaisseau n° %1$s, %2$s (%3$s %4$s %5$s) ?"
			: "Supprimer la base n° %1$s, %2$s (%3$s %4$s %5$s) ?", shown, where.dimension().identifier().toString(), where.pos().getX(),
			where.pos().getY(), where.pos().getZ());
	}

	private static Answer unknown(String id, GridIds.Match match) {
		return match.ambiguous()
			? failure("ambiguous", "Plusieurs de vos vaisseaux commencent par %s : reprenez l'identifiant de /spacecraft ship limit", id)
			: failure("unknown", "Aucune de vos grilles comptées ne porte le n° %s (liste : /spacecraft ship limit)", id);
	}

	private static Answer failure(String key, String fallback, Object... args) {
		return new Answer(false, text(key, fallback, args));
	}

	private static MutableComponent text(String key, String fallback, Object... args) {
		return Component.translatableWithFallback(KEY + key, fallback, args);
	}
}
