package com.spacecraft.group;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.JsonOps;
import com.spacecraft.config.ServerSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Règles des groupes (docs/SOCIAL_DESIGN.md §2), logique pure : tout le tableau des actions (qui, conditions), expirations
 * de 72 h, limites réglables (16 invitations par groupe, 8 reçues, 5 membres, 64 bannis), délai de 10 min après un refus, succession
 * du chef par le plus ancien, dissolution, réconciliation par l'équipe (arrivée, départ), et aller-retour du codec avec un
 * groupe illisible sauté.
 */
class GroupRulesTest {
	@AfterEach
	void resetSettings() {
		ServerSettings.resetAll();
	}

	private static final long T0 = 1_760_000_000_000L;
	private static final long MINUTE = 60_000L;
	private static final Predicate<UUID> NO_OPERATOR_TEAM = id -> false;

	private static UUID id(int n) {
		return new UUID(0x5EL, n);
	}

	private static String name(int n) {
		return "P" + n;
	}

	private static Group created(GroupBook book, int leader, String groupName) {
		GroupRules.Result result = GroupRules.create(book, id(leader), name(leader), groupName, UUID.randomUUID(), T0, NO_OPERATOR_TEAM);
		assertTrue(result.accepted(), "création : " + result.refusal());
		return book.groupOf(id(leader));
	}

	private static void join(GroupBook book, Group group, int player, long now) {
		assertTrue(GroupRules.invite(book, group.leader(), "chef", id(player), name(player), now).accepted(), "invitation de " + player);
		assertTrue(GroupRules.accept(book, id(player), name(player), group.id(), now, NO_OPERATOR_TEAM).accepted(), "acceptation de " + player);
	}

	@Test
	void createNeedsAValidUniqueNameAndNoGroup() {
		GroupBook book = new GroupBook();
		assertEquals("name_invalid", GroupRules.create(book, id(1), "P1", "ab", UUID.randomUUID(), T0, NO_OPERATOR_TEAM).refusal());
		assertEquals("name_invalid", GroupRules.create(book, id(1), "P1", " §a\u0000 ", UUID.randomUUID(), T0, NO_OPERATOR_TEAM).refusal());
		Group group = created(book, 1, "  Pionniers  ");
		assertEquals("Pionniers", group.name());
		assertEquals(Group.teamNameFor(group.id()), group.teamName());
		assertTrue(group.teamName().startsWith(GroupTeams.TEAM_PREFIX) && group.teamName().length() == GroupTeams.TEAM_PREFIX.length() + 8);
		assertTrue(group.isLeader(id(1)) && group.isMember(id(1)));
		assertEquals("already_in_group", GroupRules.create(book, id(1), "P1", "Autre", UUID.randomUUID(), T0, NO_OPERATOR_TEAM).refusal());
		assertEquals("name_taken", GroupRules.create(book, id(2), "P2", "PIONNIERS", UUID.randomUUID(), T0, NO_OPERATOR_TEAM).refusal());
		assertEquals("operator_team", GroupRules.create(book, id(3), "P3", "Troisième", UUID.randomUUID(), T0, id -> true).refusal());
		Group trimmed = created(book, 4, "Exploratrices-du-vide-profond-et-lointain");
		assertEquals("Exploratrices-du-vide-pr", trimmed.name(), "coupé à 24 points de code");
	}

	@Test
	void onlyTheLeaderManagesTheGroup() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0);
		assertEquals("not_leader", GroupRules.invite(book, id(2), "P2", id(3), "P3", T0).refusal());
		assertEquals("not_leader", GroupRules.kick(book, id(2), id(1)).refusal());
		assertEquals("not_leader", GroupRules.ban(book, id(2), id(1), "P1", T0).refusal());
		assertEquals("not_leader", GroupRules.promote(book, id(2), id(2)).refusal());
		assertEquals("not_leader", GroupRules.dissolve(book, id(2)).refusal());
		assertEquals("no_group", GroupRules.invite(book, id(9), "P9", id(3), "P3", T0).refusal());
		assertEquals(2, group.size(), "état inchangé");
		assertTrue(group.isLeader(id(1)));
	}

	@Test
	void invitationsAreBoundedAndExpire() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		assertEquals("already_member", GroupRules.invite(book, id(1), "P1", id(1), "P1", T0).refusal());
		for (int i = 0; i < GroupRules.maxPending(); i++) {
			assertTrue(GroupRules.invite(book, id(1), "P1", id(100 + i), name(100 + i), T0).accepted());
		}
		assertEquals("already_invited", GroupRules.invite(book, id(1), "P1", id(100), "P100", T0).refusal());
		assertEquals("too_many_invites", GroupRules.invite(book, id(1), "P1", id(200), "P200", T0).refusal());
		assertTrue(GroupRules.cancelInvite(book, id(1), id(100), T0).accepted());
		assertEquals("no_invite", GroupRules.cancelInvite(book, id(1), id(100), T0).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(200), "P200", T0).accepted(), "place rendue par l'annulation");

		// 72 h plus tard, l'invitation a expiré : refusée à l'acceptation, purgée.
		long later = T0 + GroupRules.inviteTtlMs();
		assertEquals("invite_expired", GroupRules.accept(book, id(101), "P101", group.id(), later, NO_OPERATOR_TEAM).refusal());
		assertTrue(GroupRules.expire(book, later).contains(group));
		assertTrue(group.invites().isEmpty());
		assertTrue(GroupRules.accept(book, id(102), "P102", group.id(), T0 + GroupRules.inviteTtlMs() - 1, NO_OPERATOR_TEAM).refusal() != null,
			"purgée : plus d'invitation");
	}

	@Test
	void aTargetReceivesAtMostEightInvitations() {
		GroupBook book = new GroupBook();
		List<Group> groups = new ArrayList<>();
		for (int i = 0; i < GroupRules.maxReceived() + 1; i++) {
			groups.add(created(book, 10 + i, "Groupe " + i));
		}
		for (int i = 0; i < GroupRules.maxReceived(); i++) {
			assertTrue(GroupRules.invite(book, id(10 + i), name(10 + i), id(1), "P1", T0).accepted());
		}
		assertEquals("target_inbox_full", GroupRules.invite(book, id(10 + GroupRules.maxReceived()), "x", id(1), "P1", T0).refusal());
		// Accepter une invitation retire toutes les autres.
		assertTrue(GroupRules.accept(book, id(1), "P1", groups.get(3).id(), T0, NO_OPERATOR_TEAM).accepted());
		assertTrue(book.invitationsOf(id(1)).isEmpty());
		assertSame(groups.get(3), book.groupOf(id(1)));
	}

	@Test
	void declineBlocksReinvitationForTenMinutes() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		assertTrue(GroupRules.invite(book, id(1), "P1", id(2), "P2", T0).accepted());
		assertTrue(GroupRules.decline(book, id(2), group.id(), T0).accepted());
		assertEquals("no_invite", GroupRules.decline(book, id(2), group.id(), T0).refusal());
		assertEquals("invite_cooldown", GroupRules.invite(book, id(1), "P1", id(2), "P2", T0 + 9 * MINUTE).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(2), "P2", T0 + 10 * MINUTE).accepted());
		// Annulation : même délai avant une nouvelle invitation de la même cible (harcèlement).
		assertTrue(GroupRules.invite(book, id(1), "P1", id(3), "P3", T0).accepted());
		assertTrue(GroupRules.cancelInvite(book, id(1), id(3), T0).accepted());
		assertEquals("invite_cooldown", GroupRules.invite(book, id(1), "P1", id(3), "P3", T0 + 9 * MINUTE).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(3), "P3", T0 + 10 * MINUTE).accepted());
	}

	@Test
	void acceptChecksGroupOperatorTeamAndSize() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		Group other = created(book, 50, "Autres");
		assertTrue(GroupRules.invite(book, id(1), "P1", id(50), "P50", T0).accepted());
		assertEquals("already_in_group", GroupRules.accept(book, id(50), "P50", group.id(), T0, NO_OPERATOR_TEAM).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(60), "P60", T0).accepted());
		assertEquals("operator_team", GroupRules.accept(book, id(60), "P60", group.id(), T0, id -> id.equals(id(60))).refusal());
		for (int i = 2; i <= GroupRules.maxMembers(); i++) {
			join(book, group, 200 + i, T0 + i);
		}
		assertEquals(GroupRules.maxMembers(), group.size());
		assertEquals("group_full", GroupRules.accept(book, id(60), "P60", group.id(), T0, NO_OPERATOR_TEAM).refusal());
		assertNotNull(other);
	}

	@Test
	void kickBanUnbanAndPromote() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0 + 1);
		join(book, group, 3, T0 + 2);
		assertEquals("cannot_target_self", GroupRules.kick(book, id(1), id(1)).refusal());
		assertEquals("not_member", GroupRules.kick(book, id(1), id(9)).refusal());
		assertTrue(GroupRules.kick(book, id(1), id(2)).accepted());
		assertNull(book.groupOf(id(2)));

		// Bannir un membre l'exclut ; un invité perd son invitation ; un nom connu peut l'être aussi.
		GroupRules.Result ban = GroupRules.ban(book, id(1), id(3), "P3", T0);
		assertTrue(ban.accepted());
		assertTrue(ban.events().stream().anyMatch(event -> event instanceof GroupRules.Event.Kicked));
		assertFalse(group.isMember(id(3)));
		assertEquals("target_banned", GroupRules.invite(book, id(1), "P1", id(3), "P3", T0).refusal());
		assertEquals("already_banned", GroupRules.ban(book, id(1), id(3), "P3", T0).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(4), "P4", T0).accepted());
		assertTrue(GroupRules.ban(book, id(1), id(4), "P4", T0).accepted());
		assertTrue(group.invite(id(4)).isEmpty());
		assertTrue(GroupRules.ban(book, id(1), id(5), "P5", T0).accepted(), "nom connu, ni membre ni invité");
		for (int i = 0; i < GroupRules.maxBanned() - 3; i++) {
			assertTrue(GroupRules.ban(book, id(1), id(300 + i), "B" + i, T0).accepted());
		}
		assertEquals("ban_list_full", GroupRules.ban(book, id(1), id(999), "B999", T0).refusal());
		assertTrue(GroupRules.unban(book, id(1), id(3)).accepted());
		assertEquals("not_banned", GroupRules.unban(book, id(1), id(3)).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(3), "P3", T0).accepted(), "débanni : invitable");

		join(book, group, 6, T0 + 5);
		assertTrue(GroupRules.promote(book, id(1), id(6)).accepted());
		assertTrue(group.isLeader(id(6)));
		assertEquals("not_leader", GroupRules.kick(book, id(1), id(6)).refusal(), "l'ancien chef n'a plus la main");
	}

	@Test
	void leaderLeavingHandsOverToTheOldestThenDissolves() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0 + MINUTE);
		// Même horloge pour P3 : l'ordre d'arrivée reste celui des acceptations.
		join(book, group, 3, T0 + MINUTE);
		assertTrue(group.member(id(2)).joined() < group.member(id(3)).joined());
		GroupRules.Result left = GroupRules.leave(book, id(1));
		assertTrue(left.accepted());
		assertTrue(group.isLeader(id(2)), "le plus ancien des restants (arrivé avant P3) devient chef");
		assertTrue(left.events().stream().anyMatch(event -> event instanceof GroupRules.Event.LeaderChanged changed && changed.leader().equals(id(2))));
		assertTrue(GroupRules.leave(book, id(3)).accepted());
		assertTrue(group.isLeader(id(2)));
		GroupRules.Result last = GroupRules.leave(book, id(2));
		assertTrue(last.events().stream().anyMatch(event -> event instanceof GroupRules.Event.Dissolved));
		assertNull(book.get(group.id()));
		assertNull(book.groupOf(id(2)));
		assertEquals("no_group", GroupRules.leave(book, id(2)).refusal());
	}

	@Test
	void dissolveRemovesEverything() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0);
		assertTrue(GroupRules.invite(book, id(1), "P1", id(3), "P3", T0).accepted());
		GroupRules.Result result = GroupRules.dissolve(book, id(1));
		assertTrue(result.accepted());
		assertNull(book.groupOf(id(1)));
		assertNull(book.groupOf(id(2)));
		assertTrue(book.invitationsOf(id(3)).isEmpty());
		assertTrue(book.groups().isEmpty());
	}

	@Test
	void teamChangesAreImported() {
		GroupBook book = new GroupBook();
		Group first = created(book, 1, "Pionniers");
		Group second = created(book, 2, "Nomades");
		join(book, first, 3, T0 + 1);
		assertTrue(GroupRules.ban(book, id(2), id(3), "P3", T0).accepted(), "banni de « Nomades »");
		// Un opérateur fait passer P3 dans l'équipe de « Nomades » : il quitte « Pionniers », son bannissement est levé.
		GroupRules.Result moved = GroupRules.joinByTeam(book, second, id(3), "P3", T0 + 2);
		assertTrue(moved.events().stream().anyMatch(event -> event instanceof GroupRules.Event.Kicked kicked && kicked.group() == first));
		assertSame(second, book.groupOf(id(3)));
		assertFalse(second.isBanned(id(3)));
		// Chef retiré de son équipe : le plus ancien lui succède.
		GroupRules.Result removed = GroupRules.leaveByTeam(book, second, id(2));
		assertTrue(removed.accepted());
		assertTrue(second.isLeader(id(3)));
		assertTrue(GroupRules.rename(second, id(3), "P3bis"));
		assertEquals("P3bis", second.member(id(3)).name());
		assertFalse(GroupRules.rename(second, id(3), "P3bis"));
	}

	@Test
	void adoptConvertsAnOperatorTeam() {
		GroupBook book = new GroupBook();
		List<Group.Member> members = List.of(new Group.Member(id(1), "P1", 0L), new Group.Member(id(2), "P2", 0L));
		assertEquals("not_member", GroupRules.adopt(book, "equipage", "Équipage", members, id(9), UUID.randomUUID(), T0).refusal());
		GroupRules.Result result = GroupRules.adopt(book, "equipage", "Équipage", members, id(2), UUID.randomUUID(), T0);
		assertTrue(result.accepted());
		Group group = book.groupOf(id(1));
		assertNotNull(group);
		assertTrue(group.adopted());
		assertEquals("equipage", group.teamName());
		assertTrue(group.isLeader(id(2)));
		assertEquals("already_group", GroupRules.adopt(book, "equipage", "Autre", members, id(2), UUID.randomUUID(), T0).refusal());
		// Le chef nommé part : le plus ancien des autres lui succède.
		assertTrue(GroupRules.leave(book, id(2)).accepted());
		assertTrue(group.isLeader(id(1)));
	}

	@Test
	void groupsNeverExceedTheMemberLimit() {
		GroupSettings.MAX_MEMBERS.set(GroupRules.HARD_MAX_MEMBERS);
		GroupBook book = new GroupBook();
		List<Group.Member> tooMany = new ArrayList<>();
		for (int i = 0; i <= GroupRules.HARD_MAX_MEMBERS; i++) {
			tooMany.add(new Group.Member(id(400 + i), "T" + i, 0L));
		}
		assertEquals("team_too_large", GroupRules.adopt(book, "grande", "Grande", tooMany, id(400), UUID.randomUUID(), T0).refusal());
		assertTrue(GroupRules.adopt(book, "grande", "Grande", tooMany.subList(0, GroupRules.HARD_MAX_MEMBERS), id(400), UUID.randomUUID(), T0)
			.accepted());
		Group group = book.groupOf(id(400));
		assertEquals("group_full", GroupRules.joinByTeam(book, group, id(999), "Tard", T0).refusal(), "33e membre par /team");
		assertEquals(GroupRules.HARD_MAX_MEMBERS, group.size());
	}

	@Test
	void takenNamesAreMarkedStaleUntilTheMemberReturns() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0);
		assertTrue(GroupRules.markStale(group, id(2)));
		assertFalse(GroupRules.markStale(group, id(2)), "déjà marqué");
		assertTrue(group.member(id(2)).stale() && group.isMember(id(2)), "membre gardé, nom périmé");
		assertTrue(GroupRules.rename(group, id(2), "P2"), "même nom revu à la connexion : marque levée");
		assertFalse(group.member(id(2)).stale());
		assertTrue(GroupRules.markStale(group, id(2)));
		assertTrue(GroupRules.rename(group, id(2), "P2-neuf"));
		assertEquals("P2-neuf", group.member(id(2)).name());
		assertFalse(group.member(id(2)).stale());
	}

	@Test
	void decodedTextsAreBounded() {
		Group.Member member = new Group.Member(id(1), "x".repeat(500), 0L);
		assertEquals(Group.PLAYER_NAME_MAX, member.name().length(), "nom relu du disque borné");
		GroupBook book = new GroupBook();
		book.remember(id(1), "y".repeat(500), T0);
		assertEquals(Group.PLAYER_NAME_MAX, book.knownName(id(1)).length(), "joueur vu : nom borné");
	}

	@Test
	void codecRoundTripKeepsEverythingAndSkipsBrokenGroups() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		join(book, group, 2, T0 + 5);
		assertTrue(GroupRules.invite(book, id(1), "P1", id(3), "P3", T0).accepted());
		assertTrue(GroupRules.ban(book, id(1), id(4), "P4", T0).accepted());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(5), "P5", T0).accepted());
		assertTrue(GroupRules.decline(book, id(5), group.id(), T0 + 1).accepted());
		created(book, 7, "Nomades");
		book.remember(id(3), "P3", T0);
		var json = GroupBook.CODEC.encodeStart(JsonOps.INSTANCE, book).getOrThrow().getAsJsonObject();
		assertEquals(1, json.get("version").getAsInt());
		GroupBook read = GroupBook.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		Group copy = read.get(group.id());
		assertNotNull(copy);
		assertEquals("Pionniers", copy.name());
		assertEquals(Set.of(id(1), id(2)), Set.copyOf(copy.members().stream().map(Group.Member::id).toList()));
		assertTrue(copy.isLeader(id(1)));
		assertTrue(copy.invite(id(3)).isPresent());
		assertEquals(T0 + GroupRules.inviteTtlMs(), copy.invite(id(3)).get().expires());
		assertTrue(copy.isBanned(id(4)));
		assertEquals(T0 + 1, copy.declinedAt(id(5)).orElseThrow());
		assertSame(copy, read.groupOf(id(2)));
		assertEquals(id(3), read.known("p3").orElseThrow().id());

		// Un groupe illisible (sans chef) est sauté, les autres restent.
		json.getAsJsonArray("groups").get(0).getAsJsonObject().remove("leader");
		GroupBook partial = GroupBook.CODEC.parse(JsonOps.INSTANCE, json).resultOrPartial(error -> { }).orElseThrow();
		assertNull(partial.get(group.id()));
		assertEquals(1, partial.groups().size());
		assertNotNull(partial.byName("Nomades"));
	}

	@Test
	void defaultLimitIsFiveMembers() {
		assertEquals(5, GroupRules.maxMembers());
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		for (int i = 2; i <= 5; i++) {
			join(book, group, i, T0 + i);
		}
		assertEquals(5, group.size());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(6), "P6", T0).accepted(), "l'invitation reste possible");
		assertEquals("group_full", GroupRules.accept(book, id(6), "P6", group.id(), T0, NO_OPERATOR_TEAM).refusal());
		// Voies d'opérateur (/team) : bornées par le plafond absolu seulement, jamais par la limite réglée.
		assertTrue(GroupRules.joinByTeam(book, group, id(7), "P7", T0).accepted(), "arrivée par /team au-dessus de la limite réglée");
		assertEquals(6, group.size());
	}

	@Test
	void operatorRoutesAreOnlyBoundedByTheAbsoluteCap() {
		GroupBook book = new GroupBook();
		List<Group.Member> seven = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			seven.add(new Group.Member(id(500 + i), "O" + i, 0L));
		}
		assertTrue(GroupRules.adopt(book, "equipe", "Equipe", seven, id(500), UUID.randomUUID(), T0).accepted(), "adoption de 7 avec la limite à 5");
		Group group = book.groupOf(id(500));
		GroupSettings.MAX_MEMBERS.set(1);
		assertTrue(GroupRules.joinByTeam(book, group, id(600), "O7", T0).accepted(), "limite baissée : personne n'est refusé par /team");
		assertEquals(8, group.size());
		assertTrue(GroupRules.invite(book, id(500), "O0", id(700), "Z", T0).accepted());
		assertEquals("group_full", GroupRules.accept(book, id(700), "Z", group.id(), T0, NO_OPERATOR_TEAM).refusal(), "les joueurs restent soumis à la limite réglée");
	}

	@Test
	void raisedLimitLetsTheGroupGrow() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		GroupSettings.MAX_MEMBERS.set(8);
		for (int i = 2; i <= 8; i++) {
			join(book, group, i, T0 + i);
		}
		assertEquals(8, group.size());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(9), "P9", T0).accepted());
		assertEquals("group_full", GroupRules.accept(book, id(9), "P9", group.id(), T0, NO_OPERATOR_TEAM).refusal());
	}

	@Test
	void loweringALimitExcludesNobodyAndDeletesNothing() {
		GroupSettings.MAX_MEMBERS.set(10);
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		for (int i = 2; i <= 8; i++) {
			join(book, group, i, T0 + i);
		}
		assertTrue(GroupRules.invite(book, id(1), "P1", id(50), "P50", T0).accepted());
		assertTrue(GroupRules.ban(book, id(1), id(60), "B60", T0).accepted());
		assertTrue(GroupRules.ban(book, id(1), id(61), "B61", T0).accepted());
		GroupSettings.MAX_MEMBERS.set(3);
		GroupSettings.MAX_PENDING_INVITES.set(1);
		GroupSettings.MAX_BANNED.set(1);
		assertEquals(8, group.size(), "personne n'est exclu");
		assertEquals(1, group.invites().size());
		assertEquals(2, group.banned().size(), "bannis gardés");
		assertEquals("group_full", GroupRules.accept(book, id(50), "P50", group.id(), T0, NO_OPERATOR_TEAM).refusal(), "plus de recrutement");
		assertEquals("too_many_invites", GroupRules.invite(book, id(1), "P1", id(51), "P51", T0).refusal());
		assertEquals("ban_list_full", GroupRules.ban(book, id(1), id(62), "B62", T0).refusal());
		// Les départs ramènent le groupe sous la limite : le recrutement reprend à 2 membres, pas avant.
		for (int i = 8; i >= 4; i--) {
			assertTrue(GroupRules.leave(book, id(i)).accepted());
		}
		assertEquals(3, group.size());
		assertEquals("group_full", GroupRules.accept(book, id(50), "P50", group.id(), T0, NO_OPERATOR_TEAM).refusal());
		assertTrue(GroupRules.leave(book, id(3)).accepted());
		assertTrue(GroupRules.accept(book, id(50), "P50", group.id(), T0, NO_OPERATOR_TEAM).accepted());
		// Le codec relit la faction trop grande sans la tronquer.
		GroupSettings.MAX_MEMBERS.set(10);
		for (int i = 3; i <= 8; i++) {
			join(book, group, i, T0 + 100 + i);
		}
		GroupSettings.MAX_MEMBERS.set(1);
		var json = GroupBook.CODEC.encodeStart(JsonOps.INSTANCE, book).getOrThrow();
		GroupBook read = GroupBook.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
		assertEquals(group.size(), read.get(group.id()).size());
		assertEquals(2, read.get(group.id()).banned().size());
	}

	@Test
	void settingsChangeInvitationLifetimeAndDeclineCooldown() {
		GroupBook book = new GroupBook();
		Group group = created(book, 1, "Pionniers");
		GroupSettings.INVITE_HOURS.set(1);
		assertTrue(GroupRules.invite(book, id(1), "P1", id(2), "P2", T0).accepted());
		assertEquals(T0 + 3_600_000L, group.invite(id(2)).orElseThrow().expires());
		GroupSettings.DECLINE_COOLDOWN_MINUTES.set(0);
		assertTrue(GroupRules.decline(book, id(2), group.id(), T0).accepted());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(2), "P2", T0).accepted(), "sans délai après un refus");
		GroupSettings.DECLINE_COOLDOWN_MINUTES.set(30);
		assertTrue(GroupRules.decline(book, id(2), group.id(), T0).accepted());
		assertEquals("invite_cooldown", GroupRules.invite(book, id(1), "P1", id(2), "P2", T0 + 29 * MINUTE).refusal());
		assertTrue(GroupRules.invite(book, id(1), "P1", id(2), "P2", T0 + 30 * MINUTE).accepted());
	}
}
