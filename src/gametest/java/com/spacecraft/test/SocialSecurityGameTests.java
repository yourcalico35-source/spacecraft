package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.gps.personal.GpsShares;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupRules;
import com.spacecraft.group.GroupService;
import com.spacecraft.group.GroupSettings;
import com.spacecraft.group.GroupTeams;
import com.spacecraft.logic.Crew;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.GpsShareSendPayload;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import com.spacecraft.network.payload.PersonalGpsStatePayload;
import com.spacecraft.network.payload.SocialNoticePayload;
import com.spacecraft.test.TestPlayers.Probe;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

/**
 * Revue de sécurité des onglets « GPS » et « Groupe » (2026-10-22, docs/SOCIAL_DESIGN.md §11) :
 * <ul>
 *   <li>les payloads serveur → client s'encodent toujours : 7 membres aux pseudos de 16 caractères, équipe d'opérateur au nom
 *       et aux entrées démesurés, 9e partage au groupe (refus « boîte pleine » pour tous : l'avis coupait la connexion), points
 *       et descriptions aux longueurs maximales ;</li>
 *   <li>ancien pseudo d'un membre repris par un autre joueur : celui-ci n'hérite de rien, le membre reste allié par son UUID et
 *       retrouve l'équipe sous son nouveau pseudo ;</li>
 *   <li>un refus n'envoie jamais d'instantané complet ; le débit du partage passe avant la validation ; les débits survivent à
 *       une reconnexion ;</li>
 *   <li>équipes {@code spacecraft_*} orphelines supprimées ; un groupe adopté dissous rend son équipe à l'opérateur ; un groupe
 *       plein refuse une arrivée par {@code /team} ; un banni jamais membre n'est pas prévenu.</li>
 * </ul>
 */
public class SocialSecurityGameTests {
	private static RegistryFriendlyByteBuf buffer(GameTestHelper helper) {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
	}

	private static GroupBook book(GameTestHelper helper) {
		return GroupRegistry.get(helper.getLevel().getServer()).book();
	}

	private static void act(ServerPlayer player, GroupActionPayload payload) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, payload);
	}

	/** Pseudo valide de 16 caractères exactement. */
	private static String sixteen(String prefix) {
		String name = TestPlayers.validName(prefix);
		return name.length() >= 16 ? name.substring(0, 16) : name + "_".repeat(16 - name.length());
	}

	private static void dissolveAll(GameTestHelper helper, List<ServerPlayer> players) {
		MinecraftServer server = helper.getLevel().getServer();
		PersonalGpsData data = PersonalGpsData.get(server);
		for (ServerPlayer player : players) {
			Group group = book(helper).groupOf(player.getUUID());
			if (group != null) {
				GroupService.operator(server, GroupRules.dissolveGroup(book(helper), group));
			}
			data.remove(player.getUUID(), data.of(player.getUUID()).points().stream().map(PersonalGps::id).toList());
			for (var share : List.copyOf(data.of(player.getUUID()).inbox())) {
				data.take(player.getUUID(), share.id());
			}
			TestPlayers.disconnect(helper, player);
		}
	}

	// --- Encodage des payloads serveur → client ---------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void serverPayloadsAlwaysEncode(GameTestHelper helper) {
		List<ServerPlayer> players = new ArrayList<>();
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam longTeam = null;
		try {
			Probe leader = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), sixteen("chefgrpe"), false);
			players.add(leader);
			act(leader, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Encodage " + UUID.randomUUID().toString().substring(0, 4)));
			Group group = book(helper).groupOf(leader.getUUID());
			GroupSettings.MAX_MEMBERS.set(8);
			for (int i = 0; i < 6; i++) {
				Probe member = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2 + i % 4, 1, 2), sixteen("membre" + i), false);
				players.add(member);
				act(leader, GroupActionPayload.of(GroupActionPayload.Action.INVITE, member.getUUID()));
				act(member, GroupActionPayload.of(GroupActionPayload.Action.ACCEPT, group.id()));
			}
			helper.assertValueEqual(group.size(), 7, "7 membres");
			GroupStatePayload.CODEC.encode(buffer(helper), GroupService.stateFor(leader));

			// Équipe d'opérateur au nom et aux entrées démesurés (l'encodage échouait : expulsion à chaque connexion).
			Probe outsider = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), TestPlayers.uniqueName("dehors"), false);
			players.add(outsider);
			longTeam = scoreboard.addPlayerTeam(TestPlayers.uniqueName("equipe") + "_" + "x".repeat(200));
			longTeam.setDisplayName(Component.literal("Une équipe au nom démesuré ".repeat(20)));
			scoreboard.addPlayerToTeam(outsider.getScoreboardName(), longTeam);
			scoreboard.addPlayerToTeam("#entree_de_score_" + "y".repeat(300), longTeam);
			GroupStatePayload outsiderState = GroupService.stateFor(outsider);
			helper.assertTrue(outsiderState.operatorTeam().isPresent(), "équipe d'opérateur absente de l'état");
			RegistryFriendlyByteBuf teamBuf = buffer(helper);
			GroupStatePayload.CODEC.encode(teamBuf, outsiderState);
			GroupStatePayload.CODEC.decode(teamBuf);

			// Points et descriptions aux longueurs maximales (caractères hors du plan de base : 2 caractères UTF-16 chacun).
			PersonalGpsService.resetLimits(leader.getUUID());
			PersonalGpsService.create(leader, new GpsPointCreatePayload(List.of(new GpsPointCreatePayload.Draft("🚀".repeat(40),
				"🌌".repeat(200), 0xFFFFFF, true, GpsPointCreatePayload.Mode.HERE, 0.0, 0.0, 0.0))));
			PersonalGps point = PersonalGpsData.get(helper.getLevel().getServer()).of(leader.getUUID()).points().iterator().next();
			RegistryFriendlyByteBuf gpsBuf = buffer(helper);
			PersonalGpsStatePayload.CODEC.encode(gpsBuf, PersonalGpsService.stateFor(leader));
			helper.assertValueEqual(PersonalGpsStatePayload.CODEC.decode(gpsBuf).points().getFirst().name(), point.name(), "point relu");

			// 9e partage au groupe : refusé chez tous (8 en attente par expéditeur) ; l'avis « boîte pleine » coupait la connexion.
			for (int i = 0; i < GpsShares.MAX_FROM_ONE_SENDER + 1; i++) {
				GpsShares.resetLimits(leader.getUUID());
				PersonalGpsService.resetNotices(leader.getUUID());
				GpsShares.send(leader, new GpsShareSendPayload(point.id(), Optional.empty()));
			}
			SocialNoticePayload notice = PersonalGpsService.lastNotice;
			helper.assertTrue(notice != null && notice.key().equals("message.spacecraft.gps.refused.inbox_full"), "avis du 9e partage : " + notice);
			helper.assertTrue(notice.args().getFirst().contains("+4"), "refusés résumés (deux pseudos et « +4 ») : " + notice.args());
			RegistryFriendlyByteBuf noticeBuf = buffer(helper);
			SocialNoticePayload.CODEC.encode(noticeBuf, notice);
			SocialNoticePayload.CODEC.decode(noticeBuf);
		} finally {
			GroupSettings.MAX_MEMBERS.reset();
			if (longTeam != null) {
				scoreboard.removePlayerTeam(longTeam);
			}
			dissolveAll(helper, players);
		}
		helper.succeed();
	}

	// --- Ancien pseudo repris -------------------------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void takenNameInheritsNothing(GameTestHelper helper) {
		List<ServerPlayer> players = new ArrayList<>();
		MinecraftServer server = helper.getLevel().getServer();
		try {
			Probe a = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("lead"), false);
			Probe x = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), TestPlayers.validName("ancien"), false);
			players.add(a);
			act(a, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Pseudos " + UUID.randomUUID().toString().substring(0, 4)));
			Group group = book(helper).groupOf(a.getUUID());
			act(a, GroupActionPayload.of(GroupActionPayload.Action.INVITE, x.getUUID()));
			act(x, GroupActionPayload.of(GroupActionPayload.Action.ACCEPT, group.id()));
			String oldName = x.getScoreboardName();
			UUID xId = x.getUUID();
			TestPlayers.disconnect(helper, x);

			// Y prend l'ancien pseudo de X (X a changé de pseudo hors ligne).
			Probe y = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), new GameProfile(UUID.randomUUID(), oldName), false);
			players.add(y);
			helper.assertTrue(y.getTeam() == null, "le nouveau porteur du pseudo hérite de l'équipe du groupe");
			helper.assertTrue(!Crew.isCrew(y, a.getUUID(), a.getScoreboardName(), helper.getLevel()), "le nouveau porteur du pseudo est allié");
			helper.assertTrue(group.isMember(xId) && group.member(xId).stale(), "membre homonyme exclu ou non marqué");
			helper.assertTrue(Crew.sameCrew(helper.getLevel(), a.getUUID(), a.getScoreboardName(), xId, oldName),
				"le membre hors ligne n'est plus allié (lecture par UUID)");
			GroupService.reconcile(server);
			helper.assertTrue(group.isMember(xId), "réconciliation : membre au nom périmé exclu");

			// Y crée son propre groupe : X reste dans celui de A.
			act(y, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Usurpateurs " + UUID.randomUUID().toString().substring(0, 4)));
			Group other = book(helper).groupOf(y.getUUID());
			GroupService.reconcile(server);
			helper.assertTrue(other != null && other != group && group.isMember(xId), "le groupe de Y a fait sortir X du sien");

			// X revient sous son nouveau pseudo : nom corrigé, de nouveau dans l'équipe ; Y garde la sienne.
			String newName = TestPlayers.validName("nouveau");
			Probe back = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), new GameProfile(xId, newName), false);
			players.add(back);
			Group.Member member = group.member(xId);
			helper.assertTrue(member != null && member.name().equals(newName) && !member.stale(), "nom du membre non corrigé : " + member);
			helper.assertTrue(back.getTeam() != null && back.getTeam().getName().equals(group.teamName()), "membre revenu hors de l'équipe");
			helper.assertTrue(y.getTeam() != null && y.getTeam().getName().equals(other.teamName()), "Y a perdu l'équipe de son groupe");
		} finally {
			dissolveAll(helper, players);
		}
		helper.succeed();
	}

	// --- Refus, débits ---------------------------------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void refusalsSendNoSnapshotAndLimitsSurviveReconnection(GameTestHelper helper) {
		Probe a = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("refus"), false);
		Probe c = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), TestPlayers.uniqueName("jamais"), false);
		List<ServerPlayer> players = new ArrayList<>(List.of(a, c));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				// Instantanés de connexion partis (fin de tick) : plus rien en attente.
				helper.assertTrue(!PersonalGpsService.queued(a.getUUID()) && !GroupService.queued(a.getUUID()), "instantanés de connexion en attente");
				PersonalGpsService.resetLimits(a.getUUID());
				PersonalGpsService.update(a, new GpsPointUpdatePayload(UUID.randomUUID(), "x", "", 0, true, false, 0.0, 0.0, 0.0));
				helper.assertTrue(a.shown("message.spacecraft.gps.refused.unknown_point"), "refus non annoncé");
				helper.assertTrue(!PersonalGpsService.queued(a.getUUID()), "un refus GPS programme un instantané complet");
				GroupService.resetLimits(a.getUUID());
				GroupService.handle(a, GroupActionPayload.of(GroupActionPayload.Action.KICK, UUID.randomUUID()));
				helper.assertTrue(a.shown("message.spacecraft.group.refused.no_group"), "refus de groupe non annoncé");
				helper.assertTrue(!GroupService.queued(a.getUUID()), "un refus de groupe programme un instantané");
				// Débit du partage avant la validation : 11 partages d'un point inconnu, le 11e refusé pour le débit.
				GpsShares.resetLimits(a.getUUID());
				a.clearMessages();
				for (int i = 0; i < GpsShares.SENDS_PER_MINUTE; i++) {
					GpsShares.send(a, new GpsShareSendPayload(UUID.randomUUID(), Optional.empty()));
				}
				// (Le débit des avis, 8 par seconde, ne doit pas masquer le refus suivant.)
				PersonalGpsService.resetNotices(a.getUUID());
				GpsShares.send(a, new GpsShareSendPayload(UUID.randomUUID(), Optional.empty()));
				helper.assertTrue(a.shown("message.spacecraft.gps.refused.too_fast"), "débit du partage après la validation (" + a.overlays + ")");
				// Banni sans avoir été membre : rien ne lui parvient.
				act(a, GroupActionPayload.of(GroupActionPayload.Action.CREATE, "Bannisseurs " + UUID.randomUUID().toString().substring(0, 4)));
				act(a, GroupActionPayload.of(GroupActionPayload.Action.BAN, c.getUUID()));
				helper.assertTrue(book(helper).groupOf(a.getUUID()).isBanned(c.getUUID()), "C non banni");
				helper.assertTrue(!c.told("message.spacecraft.group.you_banned") && !GroupService.queued(c.getUUID()), "un non-membre banni est prévenu");
				// Débit épuisé : une reconnexion ne le remet pas à zéro.
				GroupService.resetLimits(c.getUUID());
				for (int i = 0; i < 20; i++) {
					GroupService.handle(c, GroupActionPayload.of(GroupActionPayload.Action.REFRESH));
				}
				Probe again = TestPlayers.reconnect(helper, c, new BlockPos(2, 1, 1));
				players.add(again);
				GroupService.resetNotices(again.getUUID());
				GroupService.handle(again, GroupActionPayload.of(GroupActionPayload.Action.REFRESH));
				helper.assertTrue(again.shown("message.spacecraft.group.refused.too_fast"), "débit remis à zéro par la reconnexion");
			})
			.thenExecute(() -> dissolveAll(helper, players))
			.thenSucceed();
	}

	// --- Équipes ---------------------------------------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void teamsStayConsistent(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		List<ServerPlayer> players = new ArrayList<>();
		String opTeamName = TestPlayers.uniqueName("adoptee");
		String fullTeamName = TestPlayers.uniqueName("pleine");
		try {
			// Équipe spacecraft_* orpheline : supprimée ; une nouvelle équipe de groupe ne reprend jamais un nom existant.
			PlayerTeam orphan = scoreboard.addPlayerTeam(GroupTeams.TEAM_PREFIX + "0rphan" + UUID.randomUUID().toString().substring(0, 4));
			helper.assertTrue(GroupTeams.removeOrphanTeams(server, book(helper)) >= 1 && scoreboard.getPlayerTeam(orphan.getName()) == null,
				"équipe orpheline gardée");
			UUID fresh = GroupService.freshGroupId(server, book(helper));
			helper.assertTrue(scoreboard.getPlayerTeam(Group.teamNameFor(fresh)) == null, "identifiant dont l'équipe existe");

			// Groupe adopté dissous : l'équipe de l'opérateur reste, avec ses membres.
			Probe c = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("adopc"), false);
			Probe d = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), TestPlayers.uniqueName("adopd"), false);
			players.add(c);
			players.add(d);
			PlayerTeam opTeam = scoreboard.addPlayerTeam(opTeamName);
			scoreboard.addPlayerToTeam(c.getScoreboardName(), opTeam);
			scoreboard.addPlayerToTeam(d.getScoreboardName(), opTeam);
			GroupRules.Result adopted = GroupService.operator(server, GroupRules.adopt(book(helper), opTeamName, opTeamName,
				GroupService.resolveTeam(server, opTeam, GroupService.now()), c.getUUID(), UUID.randomUUID(), GroupService.now()));
			helper.assertTrue(adopted.accepted(), "adoption refusée : " + adopted.refusal());
			act(c, GroupActionPayload.of(GroupActionPayload.Action.DISSOLVE));
			helper.assertTrue(book(helper).groupOf(c.getUUID()) == null, "groupe adopté non dissous");
			helper.assertTrue(scoreboard.getPlayerTeam(opTeamName) != null && opTeam.getPlayers().contains(d.getScoreboardName()),
				"dissoudre un groupe adopté a supprimé l'équipe de l'opérateur");

			// Groupe plein (limite réglée, ici le plafond de 32) : une arrivée par /team est refusée et le pseudo retiré de l'équipe.
			GroupSettings.MAX_MEMBERS.set(GroupRules.HARD_MAX_MEMBERS);
			PlayerTeam fullTeam = scoreboard.addPlayerTeam(fullTeamName);
			List<Group.Member> members = new ArrayList<>();
			for (int i = 0; i < GroupRules.maxMembers(); i++) {
				String name = "plein" + i + "_" + UUID.randomUUID().toString().substring(0, 4);
				members.add(new Group.Member(UUID.randomUUID(), name, i));
				scoreboard.addPlayerToTeam(name, fullTeam);
			}
			GroupRules.Result full = GroupService.operator(server, GroupRules.adopt(book(helper), fullTeamName, fullTeamName, members,
				members.getFirst().id(), UUID.randomUUID(), GroupService.now()));
			helper.assertTrue(full.accepted(), "groupe de 32 refusé : " + full.refusal());
			Group group = book(helper).byTeam(fullTeamName);
			Probe late = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), TestPlayers.uniqueName("tard"), false);
			players.add(late);
			scoreboard.addPlayerToTeam(late.getScoreboardName(), fullTeam);
			GroupService.reconcile(server);
			helper.assertTrue(!group.isMember(late.getUUID()) && group.size() == GroupRules.maxMembers(), "33e membre importé par /team");
			helper.assertTrue(!fullTeam.getPlayers().contains(late.getScoreboardName()), "33e pseudo laissé dans l'équipe (alliance cachée)");
			GroupService.operator(server, GroupRules.dissolveGroup(book(helper), group));
		} finally {
			GroupSettings.MAX_MEMBERS.reset();
			for (String name : List.of(opTeamName, fullTeamName)) {
				if (scoreboard.getPlayerTeam(name) != null) {
					scoreboard.removePlayerTeam(scoreboard.getPlayerTeam(name));
				}
			}
			dissolveAll(helper, players);
		}
		helper.succeed();
	}
}
