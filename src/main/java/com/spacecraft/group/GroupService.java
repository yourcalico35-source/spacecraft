package com.spacecraft.group;

import com.spacecraft.config.ServerConfigData;
import com.spacecraft.core.RateLimiter;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import com.spacecraft.network.payload.PayloadText;
import com.spacecraft.network.payload.SocialNoticePayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * Groupes de joueurs, côté serveur (docs/SOCIAL_DESIGN.md §2 et §4) : actions de l'écran « Groupe »
 * ({@link GroupActionPayload}, droits et débit revus ici), commandes {@code /spacecraft group accept|decline}, réconciliation
 * avec les équipes vanilla ({@link GroupTeams} : démarrage, connexion, toutes les {@value #RECONCILE_INTERVAL} ticks),
 * expiration des invitations, annonces et instantanés ({@link GroupStatePayload}, envoyés en fin de tick à chaque joueur
 * concerné). Aucune permission d'opérateur n'est demandée : les règles sont dans {@link GroupRules}.
 *
 * <p>Annonces : refus au seul acteur (barre d'action et avis de l'écran) ; invitation au destinataire en ligne, message
 * cliquable « [Accepter] [Refuser] » ({@code ClickEvent.RunCommand} d'une commande de niveau 0 sans argument signé : pas
 * d'écran de confirmation côté client) ; hors ligne, avis à la connexion ; arrivées, départs, exclusions et changements de
 * chef annoncés aux membres. Fil du serveur.
 */
public final class GroupService {
	public static final int RECONCILE_INTERVAL = 100;
	/** Pseudo saisi pour inviter ou bannir par son nom. */
	private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
	private static final RateLimiter ACTIONS = new RateLimiter(RateLimiter.Window.perSecond(8), RateLimiter.Window.perMinute(60));
	private static final RateLimiter CREATIONS = new RateLimiter(new RateLimiter.Window(600L, 1));
	/** Avis et refus envoyés à un joueur : au plus 8 par seconde (une rafale de demandes refusées ne rebondit pas). */
	private static final RateLimiter NOTICES = new RateLimiter(RateLimiter.Window.perSecond(8));
	/** Délai minimal entre deux instantanés complets envoyés à un même joueur (ticks). */
	public static final int STATE_INTERVAL = 5;
	/** Les fenêtres de débit échues sont oubliées à ce rythme (ticks) ; elles survivent donc à une reconnexion. */
	private static final int LIMIT_PURGE_INTERVAL = 1_200;
	/** Joueurs à qui renvoyer leur état en fin de tick. */
	private static final Set<UUID> PENDING_STATE = new LinkedHashSet<>();
	/** Tick du dernier instantané envoyé, par joueur. */
	private static final Map<UUID, Long> LAST_STATE = new HashMap<>();
	/** Décalage de l'horloge réelle (tests : expiration des invitations), en millisecondes. */
	public static long clockOffsetMs;
	/** États envoyés (tests). */
	public static int sent;

	private GroupService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(GroupActionPayload.TYPE, (payload, context) -> handle(context.player(), payload));
		ServerLifecycleEvents.SERVER_STARTED.register(server -> {
			GroupRegistry registry = GroupRegistry.get(server);
			GroupTeams.removeOrphanTeams(server, registry.book());
			reconcile(server);
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			GroupRegistry.forget();
			ACTIONS.clear();
			CREATIONS.clear();
			NOTICES.clear();
			PENDING_STATE.clear();
			LAST_STATE.clear();
		});
		// /spacecraft config : les écrans ouverts voient la nouvelle limite à la prochaine mise à jour de l'état.
		ServerConfigData.onChanged(server -> server.getPlayerList().getPlayers().forEach(player -> PENDING_STATE.add(player.getUUID())));
		ServerPlayerEvents.JOIN.register(GroupService::onJoin);
		ServerPlayerEvents.LEAVE.register(GroupService::onLeave);
		ServerTickEvents.END_SERVER_TICK.register(GroupService::tick);
	}

	/** Dernier avis construit (tests : encodé pour vérifier qu'il ne peut pas couper la connexion). */
	public static @Nullable SocialNoticePayload lastNotice;

	/** Remet à zéro le seul débit des avis d'un joueur (tests). */
	public static void resetNotices(UUID player) {
		NOTICES.forget(player::equals);
	}

	/** Un instantané est-il en attente pour ce joueur (tests : un refus n'en programme pas) ? */
	public static boolean queued(UUID player) {
		return PENDING_STATE.contains(player);
	}

	/** Remet à zéro les débits d'un joueur (GameTests : plusieurs actions dans le même tick). */
	public static void resetLimits(UUID player) {
		ACTIONS.forget(player::equals);
		CREATIONS.forget(player::equals);
		NOTICES.forget(player::equals);
	}

	/** Horloge réelle des invitations et refus (ms). */
	public static long now() {
		return System.currentTimeMillis() + clockOffsetMs;
	}

	private static GroupBook book(MinecraftServer server) {
		return GroupRegistry.get(server).book();
	}

	// --- Cycle de vie ------------------------------------------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (server.getTickCount() % LIMIT_PURGE_INTERVAL == 0) {
			ACTIONS.purgeExpired(server.getTickCount());
			CREATIONS.purgeExpired(server.getTickCount());
			NOTICES.purgeExpired(server.getTickCount());
		}
		if (server.getTickCount() % RECONCILE_INTERVAL == 0) {
			GroupRegistry registry = GroupRegistry.get(server);
			List<Group> expired = GroupRules.expire(registry.book(), now());
			if (!expired.isEmpty()) {
				registry.changed();
				for (Group group : expired) {
					queueGroup(group);
				}
			}
			reconcile(server);
		}
		flush(server);
	}

	private static void onJoin(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		GroupRegistry registry = GroupRegistry.get(server);
		GroupBook book = registry.book();
		boolean changed = book.remember(player.getUUID(), player.getScoreboardName(), now());
		// Ancien pseudo d'un membre repris par ce joueur : retiré de l'équipe avant tout (il n'en hérite pas l'alliance).
		changed |= GroupTeams.releaseTakenName(server, book, player);
		// Pseudo corrigé avant la réconciliation : sinon l'ancien nom, absent de l'équipe, ferait sortir le membre du groupe.
		changed |= GroupTeams.correctName(server, book, player);
		if (changed) {
			registry.changed();
		}
		reconcile(server);
		PENDING_STATE.add(player.getUUID());
		Group group = book.groupOf(player.getUUID());
		if (group != null) {
			queueGroup(group);
		}
		List<GroupBook.GroupInvitation> invitations = book.invitationsOf(player.getUUID());
		invitations.removeIf(invitation -> invitation.invite().expired(now()));
		if (!invitations.isEmpty()) {
			player.sendSystemMessage(Component.translatable("message.spacecraft.group.pending_header", invitations.size()).withStyle(ChatFormatting.GOLD));
			for (GroupBook.GroupInvitation invitation : invitations) {
				player.sendSystemMessage(invitationLine(invitation.group(), invitation.invite().inviterName()));
			}
		}
	}

	private static void onLeave(ServerPlayer player) {
		// Débits gardés (oubliés une fois échus) : se reconnecter ne les remet pas à zéro.
		UUID id = player.getUUID();
		PENDING_STATE.remove(id);
		LAST_STATE.remove(id);
		GroupRegistry registry = GroupRegistry.peek(player.level().getServer());
		Group group = registry == null ? null : registry.book().groupOf(id);
		if (group != null) {
			// Les autres membres voient le changement de connexion au prochain envoi (fin de tick, joueur parti).
			queueGroup(group);
		}
	}

	/** Réconciliation avec les équipes vanilla ; événements annoncés. */
	public static void reconcile(MinecraftServer server) {
		GroupRegistry registry = GroupRegistry.get(server);
		List<GroupRules.Result> results = GroupTeams.reconcile(server, registry.book(), now());
		for (GroupRules.Result result : results) {
			publish(server, result, null);
		}
	}

	/** Règle d'armes changée : tir ami des équipes des groupes. */
	public static void onWeaponRulesChanged(MinecraftServer server) {
		GroupTeams.onWeaponRulesChanged(server, book(server));
	}

	// --- Actions -------------------------------------------------------------------------------------------------------------

	/** Action reçue du client (public pour les GameTests : même chemin que le réseau). */
	public static void handle(ServerPlayer player, GroupActionPayload payload) {
		MinecraftServer server = player.level().getServer();
		long tick = server.getTickCount();
		if (!ACTIONS.tryAcquire(player.getUUID(), tick)) {
			refuse(player, GroupRules.Result.refused("too_fast"));
			return;
		}
		GroupRegistry registry = GroupRegistry.get(server);
		GroupBook book = registry.book();
		UUID actor = player.getUUID();
		String actorName = player.getScoreboardName();
		long now = now();
		Optional<UUID> target = payload.target();
		GroupRules.Result result = switch (payload.action()) {
			case CREATE -> {
				if (!CREATIONS.wouldAllow(actor, tick)) {
					yield GroupRules.Result.refused("too_fast");
				}
				GroupRules.Result created = GroupRules.create(book, actor, actorName, payload.text(), freshGroupId(server, book), now,
					id -> GroupTeams.inOperatorTeam(server, book, id));
				if (created.accepted()) {
					CREATIONS.tryAcquire(actor, tick);
				}
				yield created;
			}
			case INVITE -> {
				Target resolved = resolveTarget(server, book, target, payload.text());
				yield resolved == null ? unknownPlayer(target, payload.text())
					: GroupRules.invite(book, actor, actorName, resolved.id(), resolved.name(), now);
			}
			case CANCEL_INVITE -> target.isEmpty() ? GroupRules.Result.refused("no_invite") : GroupRules.cancelInvite(book, actor, target.get(), now);
			case ACCEPT -> target.isEmpty() ? GroupRules.Result.refused("no_invite") : accept(server, book, player, target.get());
			case DECLINE -> target.isEmpty() ? GroupRules.Result.refused("no_invite") : GroupRules.decline(book, actor, target.get(), now);
			case KICK -> target.isEmpty() ? GroupRules.Result.refused("not_member") : GroupRules.kick(book, actor, target.get());
			case BAN -> {
				Target resolved = resolveBanTarget(server, book, actor, target, payload.text());
				yield resolved == null ? unknownPlayer(target, payload.text()) : GroupRules.ban(book, actor, resolved.id(), resolved.name(), now);
			}
			case UNBAN -> target.isEmpty() ? GroupRules.Result.refused("not_banned") : GroupRules.unban(book, actor, target.get());
			case PROMOTE -> target.isEmpty() ? GroupRules.Result.refused("not_member") : GroupRules.promote(book, actor, target.get());
			case LEAVE -> GroupRules.leave(book, actor);
			case DISSOLVE -> GroupRules.dissolve(book, actor);
			case REFRESH -> null;
		};
		if (result == null) {
			PENDING_STATE.add(actor);
			return;
		}
		if (!result.accepted()) {
			refuse(player, result);
			return;
		}
		registry.changed();
		publish(server, result, player);
	}

	private static GroupRules.Result accept(MinecraftServer server, GroupBook book, ServerPlayer player, UUID groupId) {
		return GroupRules.accept(book, player.getUUID(), player.getScoreboardName(), groupId, now(),
			id -> GroupTeams.inOperatorTeam(server, book, id));
	}

	/** Commande {@code /spacecraft group accept <groupe>} (lien cliquable). */
	public static boolean acceptByCommand(ServerPlayer player, UUID groupId) {
		return act(player, GroupActionPayload.of(GroupActionPayload.Action.ACCEPT, groupId));
	}

	/** Commande {@code /spacecraft group decline <groupe>} (lien cliquable). */
	public static boolean declineByCommand(ServerPlayer player, UUID groupId) {
		return act(player, GroupActionPayload.of(GroupActionPayload.Action.DECLINE, groupId));
	}

	private static boolean act(ServerPlayer player, GroupActionPayload payload) {
		GroupBook book = book(player.level().getServer());
		Group before = book.groupOf(player.getUUID());
		int invitations = book.invitationsOf(player.getUUID()).size();
		handle(player, payload);
		return book.groupOf(player.getUUID()) != before || book.invitationsOf(player.getUUID()).size() != invitations;
	}

	/** Joueur visé et son nom. */
	private record Target(UUID id, String name) {
	}

	/** Cible par UUID (joueur en ligne ou déjà vu) ou par pseudo saisi ; null si inconnue. */
	private static @Nullable Target resolveTarget(MinecraftServer server, GroupBook book, Optional<UUID> target, String text) {
		if (target.isPresent()) {
			UUID id = target.get();
			ServerPlayer online = server.getPlayerList().getPlayer(id);
			String name = online != null ? online.getScoreboardName() : book.knownName(id);
			return name == null ? null : new Target(id, name);
		}
		if (!PLAYER_NAME.matcher(text).matches()) {
			return null;
		}
		UUID id = GroupTeams.resolve(server, book, text);
		if (id == null) {
			return null;
		}
		ServerPlayer online = server.getPlayerList().getPlayer(id);
		String name = online != null ? online.getScoreboardName() : book.knownName(id);
		return new Target(id, name != null ? name : text);
	}

	/** Cible d'un bannissement : aussi un membre, un invité ou un banni du groupe connu par son UUID. */
	private static @Nullable Target resolveBanTarget(MinecraftServer server, GroupBook book, UUID actor, Optional<UUID> target, String text) {
		Group group = book.groupOf(actor);
		if (target.isPresent() && group != null) {
			String name = group.nameOf(target.get());
			if (name != null) {
				return new Target(target.get(), name);
			}
		}
		return resolveTarget(server, book, target, text);
	}

	private static GroupRules.Result unknownPlayer(Optional<UUID> target, String text) {
		return GroupRules.Result.refused("unknown_player", target.isPresent() ? target.get().toString().substring(0, 8) : text);
	}

	/** Identifiant d'un nouveau groupe dont l'équipe {@code spacecraft_<8 hex>} n'existe pas déjà (ni au registre, ni au tableau). */
	public static UUID freshGroupId(MinecraftServer server, GroupBook book) {
		while (true) {
			UUID id = UUID.randomUUID();
			String team = Group.teamNameFor(id);
			if (book.get(id) == null && book.byTeam(team) == null && server.getScoreboard().getPlayerTeam(team) == null) {
				return id;
			}
		}
	}

	/**
	 * Refus annoncé au seul acteur : barre d'action et petit avis de l'écran ({@link SocialNoticePayload}), jamais un instantané
	 * complet (revue de sécurité : pas d'amplification) ; au plus 8 avis par seconde.
	 */
	private static void refuse(ServerPlayer player, GroupRules.Result result) {
		List<String> args = result.argument() != null ? List.of(result.argument()) : List.of();
		notice(player.level().getServer(), player.getUUID(), result.refusalKey(), args, true);
	}

	/** Avis à un joueur connecté (barre d'action pour un refus, et écran), borné à 8 par seconde. */
	static void notice(MinecraftServer server, UUID player, String key, List<String> args, boolean refusal) {
		ServerPlayer online = server.getPlayerList().getPlayer(player);
		if (online == null || !NOTICES.tryAcquire(player, server.getTickCount())) {
			return;
		}
		SocialNoticePayload payload = new SocialNoticePayload(SocialNoticePayload.Channel.GROUP, key, List.copyOf(args), refusal);
		lastNotice = payload;
		if (refusal) {
			online.sendOverlayMessage(Component.translatable(key, args.toArray()).withStyle(ChatFormatting.RED));
		}
		if (ServerPlayNetworking.canSend(online, SocialNoticePayload.TYPE)) {
			ServerPlayNetworking.send(online, payload);
		}
	}

	// --- Effets d'une action permise -----------------------------------------------------------------------------------------

	/**
	 * Applique les effets d'une action permise : équipes vanilla, annonces, états à renvoyer. {@code actor} : joueur à l'origine
	 * (null : opérateur, réconciliation).
	 */
	static void publish(MinecraftServer server, GroupRules.Result result, @Nullable ServerPlayer actor) {
		GroupRegistry.get(server).changed();
		for (GroupRules.Event event : result.events()) {
			GroupTeams.apply(server, event);
			announce(server, event, actor);
			queueGroup(event.group());
		}
		if (actor != null) {
			PENDING_STATE.add(actor.getUUID());
		}
	}

	private static void announce(MinecraftServer server, GroupRules.Event event, @Nullable ServerPlayer actor) {
		Group group = event.group();
		String groupName = group.name();
		switch (event) {
			case GroupRules.Event.Created created -> {
				tell(server, created.by(), Component.translatable("message.spacecraft.group.created", groupName));
				notice(server, created.by(), "message.spacecraft.group.created", List.of(groupName), false);
			}
			case GroupRules.Event.Invited invited -> {
				Group.Invite invite = invited.invite();
				ServerPlayer target = server.getPlayerList().getPlayer(invite.target());
				if (target != null) {
					target.sendSystemMessage(invitationLine(group, invite.inviterName()));
				}
				PENDING_STATE.add(invite.target());
				if (actor != null) {
					actor.sendSystemMessage(Component.translatable("message.spacecraft.group.invite_sent", invite.targetName()));
					notice(server, actor.getUUID(), "message.spacecraft.group.invite_sent", List.of(invite.targetName()), false);
				}
			}
			case GroupRules.Event.InviteCancelled cancelled -> {
				tell(server, cancelled.target(), Component.translatable("message.spacecraft.group.invite_cancelled_you", groupName));
				PENDING_STATE.add(cancelled.target());
				if (actor != null) {
					notice(server, actor.getUUID(), "message.spacecraft.group.invite_cancelled", List.of(cancelled.name()), false);
				}
			}
			case GroupRules.Event.Joined joined -> {
				tellMembers(server, group, Component.translatable("message.spacecraft.group.joined", joined.name(), groupName));
				notice(server, joined.member(), "message.spacecraft.group.joined", List.of(joined.name(), groupName), false);
				PENDING_STATE.add(joined.member());
			}
			case GroupRules.Event.Declined declined -> {
				tell(server, group.leader(), Component.translatable("message.spacecraft.group.declined", declined.name()));
				tell(server, declined.target(), Component.translatable("message.spacecraft.group.you_declined", groupName));
				notice(server, declined.target(), "message.spacecraft.group.you_declined", List.of(groupName), false);
				PENDING_STATE.add(declined.target());
			}
			case GroupRules.Event.Left left -> {
				tellMembers(server, group, Component.translatable("message.spacecraft.group.left", left.name()));
				tell(server, left.member(), Component.translatable("message.spacecraft.group.you_left", groupName));
				notice(server, left.member(), "message.spacecraft.group.you_left", List.of(groupName), false);
				PENDING_STATE.add(left.member());
			}
			case GroupRules.Event.Kicked kicked -> {
				tellMembers(server, group, Component.translatable("message.spacecraft.group.kicked", kicked.name()));
				tell(server, kicked.member(), Component.translatable("message.spacecraft.group.you_kicked", groupName));
				notice(server, kicked.member(), "message.spacecraft.group.you_kicked", List.of(groupName), true);
				PENDING_STATE.add(kicked.member());
			}
			case GroupRules.Event.Banned banned -> {
				// Seul un ancien membre est prévenu (un joueur jamais membre n'apprend rien : pas de harcèlement par bannissement).
				if (banned.wasMember()) {
					tell(server, banned.target(), Component.translatable("message.spacecraft.group.you_banned", groupName));
					PENDING_STATE.add(banned.target());
				}
				if (actor != null) {
					notice(server, actor.getUUID(), "message.spacecraft.group.banned", List.of(banned.name()), false);
				}
			}
			case GroupRules.Event.Unbanned unbanned -> {
				if (actor != null) {
					notice(server, actor.getUUID(), "message.spacecraft.group.unbanned", List.of(unbanned.name()), false);
				}
			}
			case GroupRules.Event.LeaderChanged leader -> {
				tellMembers(server, group, Component.translatable("message.spacecraft.group.leader", leader.name(), groupName));
				if (actor != null) {
					notice(server, actor.getUUID(), "message.spacecraft.group.leader", List.of(leader.name(), groupName), false);
				}
			}
			case GroupRules.Event.Dissolved dissolved -> {
				// Membres du groupe au moment de sa dissolution (le groupe retiré garde sa liste).
				tellMembers(server, group, Component.translatable("message.spacecraft.group.dissolved", groupName));
				for (Group.Member member : group.members()) {
					notice(server, member.id(), "message.spacecraft.group.dissolved", List.of(groupName), false);
					PENDING_STATE.add(member.id());
				}
			}
		}
	}

	/** Ligne d'invitation : texte et boutons cliquables « [Accepter] » « [Refuser] » (commandes de niveau 0). */
	static Component invitationLine(Group group, String inviterName) {
		MutableComponent accept = Component.translatable("message.spacecraft.group.accept_button").withStyle(style -> style
			.withColor(ChatFormatting.GREEN).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand("/spacecraft group accept " + group.id()))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("message.spacecraft.group.accept_hover", group.name()))));
		MutableComponent decline = Component.translatable("message.spacecraft.group.decline_button").withStyle(style -> style
			.withColor(ChatFormatting.RED).withBold(true)
			.withClickEvent(new ClickEvent.RunCommand("/spacecraft group decline " + group.id()))
			.withHoverEvent(new HoverEvent.ShowText(Component.translatable("message.spacecraft.group.decline_hover"))));
		return Component.translatable("message.spacecraft.group.invited_you", inviterName, group.name()).withStyle(ChatFormatting.YELLOW)
			.append(" ").append(accept).append(" ").append(decline);
	}

	private static void tell(MinecraftServer server, UUID player, Component message) {
		ServerPlayer online = server.getPlayerList().getPlayer(player);
		if (online != null) {
			online.sendSystemMessage(message);
		}
	}

	private static void tellMembers(MinecraftServer server, Group group, Component message) {
		for (Group.Member member : group.members()) {
			tell(server, member.id(), message);
		}
	}

	/** Membres et invités d'un groupe : leur état est à renvoyer. */
	private static void queueGroup(Group group) {
		for (Group.Member member : group.members()) {
			PENDING_STATE.add(member.id());
		}
		for (Group.Invite invite : group.invites()) {
			PENDING_STATE.add(invite.target());
		}
	}

	// --- Instantanés -----------------------------------------------------------------------------------------------------------

	/**
	 * Instantanés en attente envoyés, au plus un par joueur tous les {@value #STATE_INTERVAL} ticks : plusieurs changements
	 * rapprochés (ou une rafale de demandes) partent en un seul instantané.
	 */
	private static void flush(MinecraftServer server) {
		if (PENDING_STATE.isEmpty()) {
			return;
		}
		long tick = server.getTickCount();
		Iterator<UUID> pending = PENDING_STATE.iterator();
		while (pending.hasNext()) {
			UUID id = pending.next();
			ServerPlayer player = server.getPlayerList().getPlayer(id);
			if (player == null) {
				pending.remove();
				continue;
			}
			Long last = LAST_STATE.get(id);
			if (last != null && tick >= last && tick - last < STATE_INTERVAL) {
				continue;
			}
			pending.remove();
			LAST_STATE.put(id, tick);
			send(player);
		}
	}

	/** Envoie au joueur son état. */
	public static void send(ServerPlayer player) {
		GroupStatePayload state = stateFor(player);
		if (ServerPlayNetworking.canSend(player, GroupStatePayload.TYPE)) {
			ServerPlayNetworking.send(player, state);
			sent++;
		}
	}

	/** État de l'écran « Groupe » du joueur (public pour les GameTests). */
	public static GroupStatePayload stateFor(ServerPlayer player) {
		MinecraftServer server = player.level().getServer();
		GroupBook book = book(server);
		UUID id = player.getUUID();
		long now = now();
		Optional<GroupStatePayload.GroupView> view = Optional.empty();
		Group group = book.groupOf(id);
		if (group != null) {
			List<GroupStatePayload.Member> members = new ArrayList<>();
			for (Group.Member member : group.membersByArrival()) {
				members.add(new GroupStatePayload.Member(member.id(), member.name(), server.getPlayerList().getPlayer(member.id()) != null));
			}
			List<GroupStatePayload.Sent> sent = new ArrayList<>();
			List<GroupStatePayload.Banned> banned = new ArrayList<>();
			if (group.isLeader(id)) {
				for (Group.Invite invite : group.invites()) {
					if (!invite.expired(now) && sent.size() < GroupRules.HARD_MAX_PENDING) {
						sent.add(new GroupStatePayload.Sent(invite.target(), invite.targetName(), minutesLeft(invite, now)));
					}
				}
				for (Group.Banned ban : group.banned()) {
					if (banned.size() < GroupRules.HARD_MAX_BANNED) {
						banned.add(new GroupStatePayload.Banned(ban.id(), ban.name()));
					}
				}
			}
			view = Optional.of(new GroupStatePayload.GroupView(group.id(), group.name(), group.leader(), group.adopted(),
				List.copyOf(members.subList(0, Math.min(members.size(), GroupRules.HARD_MAX_MEMBERS))), List.copyOf(sent), List.copyOf(banned)));
		}
		List<GroupStatePayload.Received> received = new ArrayList<>();
		for (GroupBook.GroupInvitation invitation : book.invitationsOf(id)) {
			if (!invitation.invite().expired(now) && received.size() < GroupRules.HARD_MAX_RECEIVED) {
				received.add(new GroupStatePayload.Received(invitation.group().id(), invitation.group().name(), invitation.invite().inviterName(),
					minutesLeft(invitation.invite(), now)));
			}
		}
		Optional<GroupStatePayload.OperatorTeam> operatorTeam = Optional.empty();
		PlayerTeam team = group == null ? GroupTeams.operatorTeam(server, book, player.getScoreboardName()) : null;
		if (team != null) {
			// Textes d'une équipe d'opérateur bornés avant l'encodage (nom ou entrées de plus de 64 caractères : revue de sécurité).
			List<String> players = team.getPlayers().stream().sorted(String.CASE_INSENSITIVE_ORDER).limit(GroupStatePayload.MAX_TEAM_PLAYERS)
				.map(name -> PayloadText.clip(name, Group.PLAYER_NAME_MAX * 2)).toList();
			operatorTeam = Optional.of(new GroupStatePayload.OperatorTeam(PayloadText.clip(team.getDisplayName().getString(), Group.PLAYER_NAME_MAX * 2),
				players));
		}
		return new GroupStatePayload(view, List.copyOf(received), operatorTeam, GroupRules.maxMembers());
	}

	private static int minutesLeft(Group.Invite invite, long now) {
		return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, (invite.expires() - now + 59_999L) / 60_000L));
	}

	// --- Opérateurs ----------------------------------------------------------------------------------------------------------

	/** Résultat d'une commande d'opérateur : appliqué et annoncé s'il est permis. */
	public static GroupRules.Result operator(MinecraftServer server, GroupRules.Result result) {
		if (result.accepted()) {
			publish(server, result, null);
		}
		return result;
	}

	/** Membres résolus d'une équipe (pseudo → UUID : joueur en ligne ou déjà vu) ; les pseudos inconnus sont ignorés. */
	public static List<Group.Member> resolveTeam(MinecraftServer server, PlayerTeam team, long now) {
		GroupBook book = book(server);
		List<Group.Member> members = new ArrayList<>();
		for (String name : team.getPlayers()) {
			UUID id = GroupTeams.resolve(server, book, name);
			if (id != null) {
				members.add(new Group.Member(id, name, now));
			}
		}
		return members;
	}
}
