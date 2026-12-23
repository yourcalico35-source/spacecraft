package com.spacecraft.group;

import com.spacecraft.gps.GpsNames;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Règles des groupes (docs/SOCIAL_DESIGN.md §2), logique pure (JUnit) : chaque action vérifie ses conditions, modifie le
 * {@link GroupBook} si elle est permise et renvoie un {@link Result} (refus traduisible, ou événements à annoncer et à
 * refléter dans l'équipe vanilla). Le chef seul invite, exclut, bannit et nomme un autre chef (décision du joueur) ; aucune
 * permission d'opérateur n'est demandée. Heures en millisecondes (horloge réelle) passées par l'appelant ; l'appartenance à
 * une équipe d'opérateur (équipe {@code /team} non convertie) aussi ({@code operatorTeam}).
 *
 * <table>
 *   <caption>Actions</caption>
 *   <tr><th>Action</th><th>Qui</th><th>Conditions</th></tr>
 *   <tr><td>Créer</td><td>sans groupe ni équipe d'opérateur</td><td>nom de {@value #NAME_MIN} à {@value #NAME_MAX} points de
 *       code, unique sans casse</td></tr>
 *   <tr><td>Inviter</td><td>chef</td><td>non membre, non banni, pas déjà invité ; moins de {@link #maxPending()} invitations
 *       du groupe, moins de {@link #maxReceived()} reçues par la cible ; pas de refus de ce groupe avant le délai réglé (10 min)</td></tr>
 *   <tr><td>Annuler</td><td>chef</td><td>invitation en attente ; pas de nouvelle invitation de cette cible avant le délai réglé</td></tr>
 *   <tr><td>Accepter</td><td>invité</td><td>non expirée (72 h réglables) ; ni groupe ni équipe d'opérateur ; groupe de moins de
 *       {@link #maxMembers()} ; ses autres invitations retirées</td></tr>
 *   <tr><td>Refuser</td><td>invité</td><td>délai réglé (10 min) avant une nouvelle invitation de ce groupe</td></tr>
 *   <tr><td>Exclure</td><td>chef</td><td>membre autre que lui</td></tr>
 *   <tr><td>Bannir</td><td>chef</td><td>membre (exclu), invité (invitation annulée) ou nom connu ; moins de {@link #maxBanned()} ; seul un
 *       ancien membre est prévenu</td></tr>
 *   <tr><td>Débannir, nommer chef</td><td>chef</td><td>banni ; membre</td></tr>
 *   <tr><td>Quitter</td><td>membre</td><td>chef qui part : le plus ancien lui succède ; seul : groupe dissous</td></tr>
 *   <tr><td>Dissoudre</td><td>chef</td><td>—</td></tr>
 * </table>
 */
public final class GroupRules {
	public static final int NAME_MIN = 3;
	public static final int NAME_MAX = 24;
	/**
	 * Plafonds absolus : bornes hautes des réglages ({@link GroupSettings}), bornes de lecture de l'état envoyé au client et
	 * troncature de cet état. Les règles ci-dessous utilisent les valeurs réglées ({@link #maxMembers()}, etc.).
	 */
	public static final int HARD_MAX_MEMBERS = 32;
	public static final int HARD_MAX_PENDING = 16;
	public static final int HARD_MAX_RECEIVED = 8;
	public static final int HARD_MAX_BANNED = 64;
	/** Préfixe des clés de refus ({@code message.spacecraft.group.refused.<raison>}). */
	public static final String REFUSED = "message.spacecraft.group.refused.";

	private GroupRules() {
	}

	/** Membres au plus d'un groupe (réglé ; défaut 5). Un groupe déjà plus grand garde tous ses membres, sans recruter. */
	public static int maxMembers() {
		return GroupSettings.MAX_MEMBERS.get();
	}

	/** Invitations en attente au plus par groupe (réglé). */
	public static int maxPending() {
		return GroupSettings.MAX_PENDING_INVITES.get();
	}

	/** Invitations reçues au plus par joueur (réglé). */
	public static int maxReceived() {
		return GroupSettings.MAX_RECEIVED_INVITES.get();
	}

	/** Bannis au plus par groupe (réglé). */
	public static int maxBanned() {
		return GroupSettings.MAX_BANNED.get();
	}

	/** Durée de vie d'une invitation (réglé), en millisecondes. */
	public static long inviteTtlMs() {
		return GroupSettings.INVITE_HOURS.get() * 3_600_000L;
	}

	/** Délai avant une nouvelle invitation après un refus ou une annulation (réglé), en millisecondes. */
	public static long declineCooldownMs() {
		return GroupSettings.DECLINE_COOLDOWN_MINUTES.get() * 60_000L;
	}

	/** Événement d'une action permise : annoncé aux joueurs concernés et reflété dans l'équipe vanilla. */
	public sealed interface Event {
		Group group();

		record Created(Group group, UUID by) implements Event {
		}

		record Invited(Group group, Group.Invite invite) implements Event {
		}

		record InviteCancelled(Group group, UUID target, String name) implements Event {
		}

		record Joined(Group group, UUID member, String name) implements Event {
		}

		record Declined(Group group, UUID target, String name) implements Event {
		}

		record Left(Group group, UUID member, String name) implements Event {
		}

		record Kicked(Group group, UUID member, String name) implements Event {
		}

		/** {@code wasMember} : le banni était membre (seul un ancien membre est prévenu de son bannissement). */
		record Banned(Group group, UUID target, String name, boolean wasMember) implements Event {
		}

		record Unbanned(Group group, UUID target, String name) implements Event {
		}

		record LeaderChanged(Group group, UUID leader, String name) implements Event {
		}

		record Dissolved(Group group) implements Event {
		}
	}

	/**
	 * Réponse d'une action : {@code refusal} (suffixe de clé après {@link #REFUSED}, argument facultatif) si elle est refusée,
	 * sinon les événements, dans l'ordre.
	 */
	public record Result(@Nullable String refusal, @Nullable String argument, List<Event> events) {
		static Result refused(String reason) {
			return new Result(reason, null, List.of());
		}

		static Result refused(String reason, String argument) {
			return new Result(reason, argument, List.of());
		}

		static Result ok(List<Event> events) {
			return new Result(null, null, List.copyOf(events));
		}

		static Result ok(Event... events) {
			return new Result(null, null, List.of(events));
		}

		public boolean accepted() {
			return refusal == null;
		}

		/** Clé de traduction du refus. */
		public String refusalKey() {
			return REFUSED + refusal;
		}
	}

	/** Nom de groupe filtré ({@link GpsNames#sanitize}, au plus {@value #NAME_MAX} points de code), ou null s'il est trop court. */
	public static @Nullable String cleanName(String raw) {
		String name = GpsNames.sanitize(raw, NAME_MAX);
		return name.codePointCount(0, name.length()) < NAME_MIN ? null : name;
	}

	// --- Actions ---------------------------------------------------------------------------------------------------------

	/** Crée un groupe dont l'acteur est le chef et le seul membre. */
	public static Result create(GroupBook book, UUID actor, String actorName, String rawName, UUID newId, long now, Predicate<UUID> operatorTeam) {
		if (book.groupOf(actor) != null) {
			return Result.refused("already_in_group");
		}
		if (operatorTeam.test(actor)) {
			return Result.refused("operator_team");
		}
		String name = cleanName(rawName);
		if (name == null) {
			return Result.refused("name_invalid");
		}
		if (book.byName(name) != null) {
			return Result.refused("name_taken", name);
		}
		Group group = new Group(newId, name, actor, Group.teamNameFor(newId), false, now);
		book.add(group);
		book.addMember(group, new Group.Member(actor, actorName, now));
		// Une création efface les invitations reçues : on ne peut plus les accepter.
		book.clearInvitations(actor);
		return Result.ok(new Event.Created(group, actor));
	}

	/** Groupe dont l'acteur est le chef, ou null. */
	private static @Nullable Group led(GroupBook book, UUID actor) {
		Group group = book.groupOf(actor);
		return group != null && group.isLeader(actor) ? group : null;
	}

	private static Result notLeader(GroupBook book, UUID actor) {
		return Result.refused(book.groupOf(actor) == null ? "no_group" : "not_leader");
	}

	/** Le chef invite {@code target} (nom {@code targetName}). */
	public static Result invite(GroupBook book, UUID actor, String actorName, UUID target, String targetName, long now) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		if (target.equals(actor) || group.isMember(target)) {
			return Result.refused("already_member", targetName);
		}
		if (group.isBanned(target)) {
			return Result.refused("target_banned", targetName);
		}
		Group.Invite existing = group.invites.get(target);
		if (existing != null && !existing.expired(now)) {
			return Result.refused("already_invited", targetName);
		}
		if (pending(group, now) >= maxPending()) {
			return Result.refused("too_many_invites");
		}
		if (received(book, target, now) >= maxReceived()) {
			return Result.refused("target_inbox_full", targetName);
		}
		// Refus ou annulation récents : pas de nouvelle invitation de ce groupe avant le délai réglé, 10 min par défaut (harcèlement par invitations répétées).
		Long declinedAt = group.declined.get(target);
		if (declinedAt != null && now - declinedAt < declineCooldownMs() && now >= declinedAt) {
			return Result.refused("invite_cooldown", targetName);
		}
		Group.Invite invite = new Group.Invite(target, targetName, actor, actorName, now, now + inviteTtlMs());
		group.invites.put(target, invite);
		group.declined.remove(target);
		return Result.ok(new Event.Invited(group, invite));
	}

	private static int pending(Group group, long now) {
		int count = 0;
		for (Group.Invite invite : group.invites.values()) {
			if (!invite.expired(now)) {
				count++;
			}
		}
		return count;
	}

	private static int received(GroupBook book, UUID target, long now) {
		int count = 0;
		for (GroupBook.GroupInvitation invitation : book.invitationsOf(target)) {
			if (!invitation.invite().expired(now)) {
				count++;
			}
		}
		return count;
	}

	/** Le chef annule l'invitation de {@code target} : pas de nouvelle invitation de cette cible avant le délai réglé ({@link #declineCooldownMs()}). */
	public static Result cancelInvite(GroupBook book, UUID actor, UUID target, long now) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		Group.Invite invite = group.invites.remove(target);
		if (invite == null) {
			return Result.refused("no_invite");
		}
		group.declined.put(target, now);
		return Result.ok(new Event.InviteCancelled(group, target, invite.targetName()));
	}

	/** L'invité accepte l'invitation du groupe {@code groupId}. */
	public static Result accept(GroupBook book, UUID actor, String actorName, UUID groupId, long now, Predicate<UUID> operatorTeam) {
		Group group = book.get(groupId);
		Group.Invite invite = group == null ? null : group.invites.get(actor);
		if (group == null || invite == null) {
			return Result.refused("no_invite");
		}
		if (invite.expired(now)) {
			group.invites.remove(actor);
			return Result.refused("invite_expired", group.name());
		}
		if (book.groupOf(actor) != null) {
			return Result.refused("already_in_group");
		}
		if (operatorTeam.test(actor)) {
			return Result.refused("operator_team");
		}
		if (group.isBanned(actor)) {
			group.invites.remove(actor);
			return Result.refused("no_invite");
		}
		if (group.size() >= maxMembers()) {
			return Result.refused("group_full", group.name());
		}
		book.clearInvitations(actor);
		book.addMember(group, new Group.Member(actor, actorName, Math.max(now, latestArrival(group) + 1)));
		return Result.ok(new Event.Joined(group, actor, actorName));
	}

	/** Arrivée la plus récente (ordre strict des arrivées, même pour deux acceptations dans la même milliseconde). */
	private static long latestArrival(Group group) {
		long latest = Long.MIN_VALUE + 1;
		for (Group.Member member : group.members.values()) {
			latest = Math.max(latest, member.joined());
		}
		return latest;
	}

	/** L'invité refuse : invitation retirée, pas de nouvelle invitation de ce groupe avant le délai réglé ({@link #declineCooldownMs()}). */
	public static Result decline(GroupBook book, UUID actor, UUID groupId, long now) {
		Group group = book.get(groupId);
		Group.Invite invite = group == null ? null : group.invites.remove(actor);
		if (group == null || invite == null) {
			return Result.refused("no_invite");
		}
		group.declined.put(actor, now);
		return Result.ok(new Event.Declined(group, actor, invite.targetName()));
	}

	/** Le chef exclut un membre (autre que lui). */
	public static Result kick(GroupBook book, UUID actor, UUID target) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		Group.Member member = group.member(target);
		if (member == null) {
			return Result.refused("not_member");
		}
		if (target.equals(actor)) {
			return Result.refused("cannot_target_self");
		}
		book.removeMember(group, target);
		return Result.ok(new Event.Kicked(group, target, member.name()));
	}

	/** Le chef bannit un membre (exclu du même coup), un invité (invitation annulée) ou un joueur connu par son nom. */
	public static Result ban(GroupBook book, UUID actor, UUID target, String targetName, long now) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		if (target.equals(actor)) {
			return Result.refused("cannot_target_self");
		}
		if (group.isBanned(target)) {
			return Result.refused("already_banned", targetName);
		}
		if (group.banned.size() >= maxBanned()) {
			return Result.refused("ban_list_full");
		}
		List<Event> events = new ArrayList<>();
		Group.Member member = group.member(target);
		String name = member != null ? member.name() : targetName;
		if (member != null) {
			book.removeMember(group, target);
			events.add(new Event.Kicked(group, target, name));
		}
		Group.Invite invite = group.invites.remove(target);
		if (invite != null) {
			events.add(new Event.InviteCancelled(group, target, invite.targetName()));
		}
		group.banned.put(target, new Group.Banned(target, name, now));
		group.declined.remove(target);
		events.add(new Event.Banned(group, target, name, member != null));
		return Result.ok(events);
	}

	/** Le chef lève un bannissement. */
	public static Result unban(GroupBook book, UUID actor, UUID target) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		Group.Banned ban = group.banned.remove(target);
		if (ban == null) {
			return Result.refused("not_banned");
		}
		return Result.ok(new Event.Unbanned(group, target, ban.name()));
	}

	/** Le chef nomme un autre membre chef. */
	public static Result promote(GroupBook book, UUID actor, UUID target) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		Group.Member member = group.member(target);
		if (member == null) {
			return Result.refused("not_member");
		}
		if (target.equals(actor)) {
			return Result.refused("cannot_target_self");
		}
		group.setLeader(target);
		return Result.ok(new Event.LeaderChanged(group, target, member.name()));
	}

	/** Un membre quitte : le chef qui part laisse la place au plus ancien ; seul, le groupe est dissous. */
	public static Result leave(GroupBook book, UUID actor) {
		Group group = book.groupOf(actor);
		Group.Member member = group == null ? null : group.member(actor);
		if (group == null || member == null) {
			return Result.refused("no_group");
		}
		return remove(book, group, member, false);
	}

	/**
	 * Retire un membre (départ, ou retrait de l'équipe vanilla par un opérateur {@code byTeam}) : succession du chef par le plus
	 * ancien, dissolution du groupe vidé.
	 */
	static Result remove(GroupBook book, Group group, Group.Member member, boolean byTeam) {
		Group.Member successor = group.isLeader(member.id()) ? group.oldestExcept(member.id()) : null;
		if (group.size() <= 1) {
			book.remove(group);
			return Result.ok(new Event.Left(group, member.id(), member.name()), new Event.Dissolved(group));
		}
		book.removeMember(group, member.id());
		List<Event> events = new ArrayList<>();
		events.add(byTeam ? new Event.Kicked(group, member.id(), member.name()) : new Event.Left(group, member.id(), member.name()));
		if (successor != null) {
			group.setLeader(successor.id());
			events.add(new Event.LeaderChanged(group, successor.id(), successor.name()));
		}
		return Result.ok(events);
	}

	/** Le chef dissout le groupe (confirmé côté client). */
	public static Result dissolve(GroupBook book, UUID actor) {
		Group group = led(book, actor);
		if (group == null) {
			return notLeader(book, actor);
		}
		book.remove(group);
		return Result.ok(new Event.Dissolved(group));
	}

	/** Dissolution par un opérateur ou par la disparition de l'équipe vanilla. */
	public static Result dissolveGroup(GroupBook book, Group group) {
		book.remove(group);
		return Result.ok(new Event.Dissolved(group));
	}

	/** Un opérateur nomme le chef (membre du groupe). */
	public static Result setLeader(Group group, UUID target) {
		Group.Member member = group.member(target);
		if (member == null) {
			return Result.refused("not_member");
		}
		if (group.isLeader(target)) {
			return Result.ok();
		}
		group.setLeader(target);
		return Result.ok(new Event.LeaderChanged(group, target, member.name()));
	}

	/**
	 * Purge : invitations expirées retirées, refus plus anciens que le délai réglé oubliés ; renvoie les groupes dont les invitations ont
	 * changé (état à renvoyer).
	 */
	public static List<Group> expire(GroupBook book, long now) {
		List<Group> touched = new ArrayList<>();
		for (Group group : book.groups()) {
			boolean changed = group.invites.values().removeIf(invite -> invite.expired(now));
			group.declined.values().removeIf(at -> now - at >= declineCooldownMs() || now < at);
			if (changed) {
				touched.add(group);
			}
		}
		return touched;
	}

	/**
	 * Groupe tiré d'une équipe d'opérateur existante ({@code /spacecraft group adopt}) : même nom d'équipe (elle garde ses
	 * options), nom affiché tiré de l'équipe, membres résolus (UUID, nom), chef parmi eux. Refus si l'équipe est déjà un groupe,
	 * si le chef n'en est pas membre, si un membre est déjà dans un autre groupe, ou si le nom est pris.
	 */
	public static Result adopt(GroupBook book, String teamName, String displayName, List<Group.Member> members, UUID leader, UUID newId, long now) {
		if (book.byTeam(teamName) != null) {
			return Result.refused("already_group", teamName);
		}
		if (members.stream().noneMatch(member -> member.id().equals(leader))) {
			return Result.refused("not_member");
		}
		if (members.size() > HARD_MAX_MEMBERS) {
			return Result.refused("team_too_large", String.valueOf(members.size()));
		}
		for (Group.Member member : members) {
			if (book.groupOf(member.id()) != null) {
				return Result.refused("member_in_other_group", member.name());
			}
		}
		String name = cleanName(displayName);
		if (name == null) {
			name = cleanName(teamName);
		}
		if (name == null) {
			return Result.refused("name_invalid");
		}
		if (book.byName(name) != null) {
			return Result.refused("name_taken", name);
		}
		Group group = new Group(newId, name, leader, teamName, true, now);
		book.add(group);
		long joined = now;
		for (Group.Member member : members) {
			book.addMember(group, new Group.Member(member.id(), member.name(), member.id().equals(leader) ? now - 1 : joined++));
			book.clearInvitations(member.id());
		}
		return Result.ok(new Event.Created(group, leader));
	}

	/**
	 * Un joueur ajouté à l'équipe vanilla du groupe par un opérateur ({@code /team join}) devient membre : retiré de son ancien
	 * groupe s'il en avait un, bannissement levé, invitations retirées.
	 */
	static Result joinByTeam(GroupBook book, Group group, UUID player, String name, long now) {
		List<Event> events = new ArrayList<>();
		Group previous = book.groupOf(player);
		if (previous == group) {
			return Result.ok();
		}
		if (group.size() >= HARD_MAX_MEMBERS) {
			// Voie d'opérateur : seul le plafond absolu borne (la limite réglée vise le recrutement par les joueurs, et la baisser
			// ne retire jamais personne d'une équipe).
			return Result.refused("group_full", group.name());
		}
		if (previous != null) {
			Group.Member member = previous.member(player);
			if (member != null) {
				events.addAll(remove(book, previous, member, true).events());
			}
		}
		group.banned.remove(player);
		book.clearInvitations(player);
		book.addMember(group, new Group.Member(player, name, Math.max(now, latestArrival(group) + 1)));
		events.add(new Event.Joined(group, player, name));
		return Result.ok(events);
	}

	/** Retrait par l'équipe vanilla (opérateur : {@code /team leave}). */
	static Result leaveByTeam(GroupBook book, Group group, UUID player) {
		Group.Member member = group.member(player);
		if (member == null) {
			return Result.ok();
		}
		return remove(book, group, member, true);
	}

	/** Nom d'un membre corrigé (changement de pseudo, vu à la connexion ; marque « périmé » levée) ; vrai s'il a changé. */
	static boolean rename(Group group, UUID player, String name) {
		Group.Member member = group.member(player);
		if (member == null || member.name().equals(name) && !member.stale()) {
			return false;
		}
		group.members.put(player, new Group.Member(player, name, member.joined()));
		return true;
	}

	/**
	 * Nom d'un membre marqué périmé : un autre joueur porte désormais ce pseudo (revue de sécurité). Le membre reste dans le
	 * groupe ; son nom ne fait plus foi dans l'équipe vanilla jusqu'à sa prochaine connexion. Vrai si la marque a été posée.
	 */
	static boolean markStale(Group group, UUID player) {
		Group.Member member = group.member(player);
		if (member == null || member.stale()) {
			return false;
		}
		group.members.put(player, new Group.Member(player, member.name(), member.joined(), true));
		return true;
	}
}
