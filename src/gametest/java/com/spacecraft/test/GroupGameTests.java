package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.access.AccessRules;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponSettingsData;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.group.Group;
import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupRules;
import com.spacecraft.group.GroupService;
import com.spacecraft.logic.Crew;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

/**
 * Groupes de joueurs (docs/SOCIAL_DESIGN.md §2), protection active (lot {@code ship_protection}), sans aucun opérateur :
 * <ul>
 *   <li>cycle de vie : création, invitation reçue (message cliquable), acceptation, refus annoncés au seul fautif (non-chef,
 *       non-membre), exclusion, bannissement (banni non invitable), chef qui part (le plus ancien lui succède), dissolution
 *       (équipe vanilla supprimée) ;</li>
 *   <li>alliance effective : B ouvre le cargo de A, modifie son vaisseau, échange par les convoyeurs ; les armes et les coups
 *       vanilla de B épargnent A sans tir ami ; exclu, l'écran du cargo de B se ferme au tick suivant et tout redevient
 *       étranger ;</li>
 *   <li>équipes d'opérateur : alliances gardées, création et acceptation refusées, état en lecture seule ; {@code adopt} ;
 *       ajout et retrait par {@code /team} importés ; équipe supprimée : groupe dissous ;</li>
 *   <li>invitation hors ligne reçue à la reconnexion ; changement de pseudo sans perte de l'alliance ; expiration à 72 h ;
 *       débit des actions ; persistance (aller-retour du registre).</li>
 * </ul>
 */
public class GroupGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String REFUSED = GroupRules.REFUSED;

	/** Joueurs d'un scénario et leurs groupes, retirés à la fin quoi qu'il arrive. */
	private static final class Scene {
		final GameTestHelper helper;
		final List<ServerPlayer> players = new ArrayList<>();
		final List<Runnable> cleanups = new ArrayList<>();
		private boolean closed;

		Scene(GameTestHelper helper) {
			this.helper = helper;
		}

		Probe player(String prefix, BlockPos feet) {
			String name = prefix.contains("_") ? prefix : TestPlayers.uniqueName(prefix);
			Probe probe = TestPlayers.probe(helper, GameType.SURVIVAL, feet, name, false);
			players.add(probe);
			return probe;
		}

		Probe reconnect(Probe player, BlockPos feet) {
			players.remove(player);
			Probe again = TestPlayers.reconnect(helper, player, feet);
			players.add(again);
			return again;
		}

		<T> T later(T value, Runnable cleanup) {
			cleanups.add(cleanup);
			return value;
		}

		void close() {
			if (closed) {
				return;
			}
			closed = true;
			cleanups.forEach(Runnable::run);
			GroupBook book = GroupRegistry.get(helper.getLevel().getServer()).book();
			for (ServerPlayer player : players) {
				Group group = book.groupOf(player.getUUID());
				if (group != null) {
					GroupService.operator(helper.getLevel().getServer(), GroupRules.dissolveGroup(book, group));
				}
				TestPlayers.disconnect(helper, player);
			}
		}

		Runnable guard(Runnable body) {
			return () -> {
				try {
					body.run();
				} catch (RuntimeException | Error failure) {
					close();
					throw failure;
				}
			};
		}

		Runnable last(Runnable body) {
			return () -> {
				try {
					body.run();
				} finally {
					close();
				}
			};
		}
	}

	private static GroupBook book(GameTestHelper helper) {
		return GroupRegistry.get(helper.getLevel().getServer()).book();
	}

	/** Action par le vrai chemin du réseau, débit remis à zéro (plusieurs actions dans le même tick de test). */
	private static void act(ServerPlayer player, GroupActionPayload.Action action) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, GroupActionPayload.of(action));
	}

	private static void act(ServerPlayer player, GroupActionPayload.Action action, UUID target) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, GroupActionPayload.of(action, target));
	}

	private static void act(ServerPlayer player, GroupActionPayload.Action action, String text) {
		GroupService.resetLimits(player.getUUID());
		GroupService.handle(player, GroupActionPayload.of(action, text));
	}

	private static String groupName(String base) {
		return base + " " + UUID.randomUUID().toString().substring(0, 4);
	}

	/**
	 * A crée un groupe et y fait entrer les joueurs {@code members} (invitation puis acceptation par le vrai chemin). Aussi pour
	 * {@code CrewSeatGameTests}.
	 */
	static Group group(GameTestHelper helper, Probe leader, String name, Probe... members) {
		act(leader, GroupActionPayload.Action.CREATE, name);
		Group group = book(helper).groupOf(leader.getUUID());
		helper.assertTrue(group != null, "groupe non créé : " + leader.overlays);
		for (Probe member : members) {
			act(leader, GroupActionPayload.Action.INVITE, member.getUUID());
			act(member, GroupActionPayload.Action.ACCEPT, group.id());
			helper.assertTrue(group.isMember(member.getUUID()), member.getScoreboardName() + " n'est pas entré : " + member.overlays + " / " + leader.overlays);
		}
		return group;
	}

	private static PlayerTeam team(GameTestHelper helper, Group group) {
		return helper.getLevel().getScoreboard().getPlayerTeam(group.teamName());
	}

	private static boolean inTeam(GameTestHelper helper, Group group, ServerPlayer player) {
		PlayerTeam team = team(helper, group);
		return team != null && team.getPlayers().contains(player.getScoreboardName());
	}

	/** Refus de clé {@code reason} annoncé à {@code player} (barre d'action), et à lui seul parmi {@code others}. */
	private static void assertRefused(GameTestHelper helper, Probe player, String reason, String what, Probe... others) {
		helper.assertTrue(player.shown(REFUSED + reason), what + " : refus « " + reason + " » non annoncé (" + player.overlays + ")");
		for (Probe other : others) {
			helper.assertTrue(!other.shown(REFUSED + reason), what + " : refus annoncé à " + other.getScoreboardName());
		}
		player.clearMessages();
	}

	// --- Cycle de vie ------------------------------------------------------------------------------------------------------

	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void groupLifecycleWithoutOperator(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		Probe b = scene.player("mate", new BlockPos(2, 1, 1));
		Probe c = scene.player("other", new BlockPos(3, 1, 1));
		helper.startSequence().thenExecute(scene.last(() -> {
			GroupBook book = book(helper);
			String name = groupName("Pionniers");
			act(a, GroupActionPayload.Action.CREATE, "x");
			assertRefused(helper, a, "name_invalid", "nom trop court");
			act(a, GroupActionPayload.Action.CREATE, name);
			Group group = book.groupOf(a.getUUID());
			helper.assertTrue(group != null && group.isLeader(a.getUUID()), "groupe non créé");
			helper.assertTrue(team(helper, group) != null && inTeam(helper, group, a), "équipe vanilla absente ou sans le chef");
			helper.assertValueEqual(team(helper, group).getDisplayName().getString(), name, "nom affiché de l'équipe");
			helper.assertTrue(!team(helper, group).isAllowFriendlyFire(), "tir ami de l'équipe sans la règle friendly_fire");
			helper.assertTrue(a.told("message.spacecraft.group.created"), "création non annoncée");

			// Invitation de B : message cliquable, état de B.
			act(a, GroupActionPayload.Action.INVITE, b.getUUID());
			helper.assertTrue(group.invite(b.getUUID()).isPresent(), "invitation absente");
			helper.assertTrue(b.told("message.spacecraft.group.invited_you"), "invitation non reçue par B (" + b.messages + ")");
			GroupStatePayload state = GroupService.stateFor(b);
			helper.assertTrue(state.received().size() == 1 && state.received().getFirst().groupId().equals(group.id()), "état de B : " + state);
			act(a, GroupActionPayload.Action.INVITE, b.getUUID());
			assertRefused(helper, a, "already_invited", "double invitation");

			// Non-membre et non-chef : refus à eux seuls, rien ne change.
			act(c, GroupActionPayload.Action.KICK, a.getUUID());
			assertRefused(helper, c, "no_group", "exclusion par un non-membre", a, b);
			act(b, GroupActionPayload.Action.ACCEPT, group.id());
			helper.assertTrue(group.isMember(b.getUUID()) && inTeam(helper, group, b), "B n'est pas entré dans le groupe et l'équipe");
			helper.assertTrue(a.told("message.spacecraft.group.joined"), "arrivée de B non annoncée au chef");
			act(b, GroupActionPayload.Action.INVITE, c.getUUID());
			assertRefused(helper, b, "not_leader", "invitation par un non-chef", a, c);
			act(b, GroupActionPayload.Action.KICK, a.getUUID());
			assertRefused(helper, b, "not_leader", "exclusion par un non-chef", a, c);
			act(b, GroupActionPayload.Action.DISSOLVE);
			assertRefused(helper, b, "not_leader", "dissolution par un non-chef", a, c);
			helper.assertTrue(group.size() == 2 && group.isLeader(a.getUUID()) && group.invite(c.getUUID()).isEmpty(), "état changé par un refus");

			// Exclusion puis bannissement : banni non invitable.
			act(a, GroupActionPayload.Action.KICK, b.getUUID());
			helper.assertTrue(!group.isMember(b.getUUID()) && !inTeam(helper, group, b), "B toujours membre après l'exclusion");
			helper.assertTrue(b.told("message.spacecraft.group.you_kicked"), "exclusion non annoncée à B");
			act(a, GroupActionPayload.Action.BAN, b.getUUID());
			helper.assertTrue(group.isBanned(b.getUUID()), "B non banni");
			act(a, GroupActionPayload.Action.INVITE, b.getUUID());
			assertRefused(helper, a, "target_banned", "invitation d'un banni");
			act(a, GroupActionPayload.Action.UNBAN, b.getUUID());
			helper.assertTrue(!group.isBanned(b.getUUID()), "B toujours banni");

			// Le chef part : le plus ancien des restants (B, arrivé avant C) lui succède ; puis dissolution.
			act(a, GroupActionPayload.Action.INVITE, b.getUUID());
			act(b, GroupActionPayload.Action.ACCEPT, group.id());
			act(a, GroupActionPayload.Action.INVITE, c.getUUID());
			act(c, GroupActionPayload.Action.ACCEPT, group.id());
			act(a, GroupActionPayload.Action.LEAVE);
			helper.assertTrue(!group.isMember(a.getUUID()) && group.isLeader(b.getUUID()), "succession : chef " + group.leader());
			helper.assertTrue(!inTeam(helper, group, a), "A encore dans l'équipe après son départ");
			act(b, GroupActionPayload.Action.PROMOTE, c.getUUID());
			helper.assertTrue(group.isLeader(c.getUUID()), "C non nommé chef");
			String teamName = group.teamName();
			act(c, GroupActionPayload.Action.DISSOLVE);
			helper.assertTrue(book.get(group.id()) == null && book.groupOf(b.getUUID()) == null, "groupe non dissous");
			helper.assertTrue(helper.getLevel().getScoreboard().getPlayerTeam(teamName) == null, "équipe vanilla non supprimée");
			helper.assertTrue(b.told("message.spacecraft.group.dissolved"), "dissolution non annoncée");
		})).thenSucceed();
	}

	// --- Alliance effective ------------------------------------------------------------------------------------------------

	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void membersAreAlliesEverywhere(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Scene scene = new Scene(helper);
		Probe a = scene.player("owner", new BlockPos(3, 1, 3));
		Probe b = scene.player("friend", new BlockPos(3, 1, 4));
		BlockPos cargoA = new BlockPos(1, 1, 1);
		BlockPos cargoB = new BlockPos(2, 1, 1);
		CargoContainerBlockEntity ownedByA = cargo(helper, cargoA, a);
		CargoContainerBlockEntity ownedByB = cargo(helper, cargoB, b);
		ownedByA.setItem(0, new ItemStack(Items.QUARTZ, 10));
		WeaponBlockEntity gunB = gun(helper, new BlockPos(6, 1, 1), b);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity ship = scene.later(TopologyTests.spawn(helper, storage, new BlockPos(5, 4, 5)), () -> { });
		scene.cleanups.add(ship::discard);
		ship.setOwner(a.getUUID(), a.getScoreboardName());
		helper.startSequence()
			.thenExecuteAfter(2, scene.guard(() -> {
				// Étrangers d'abord : refus partout.
				use(helper, b, cargoA);
				helper.assertTrue(!menuOpen(b), "cargo de A ouvert par un étranger");
				helper.assertTrue(!ShipOwnership.mayModify(b, ship), "vaisseau de A modifiable par un étranger");
				Shooter shooter = Shooter.of(gunB.gridContext(), gunB, null);
				helper.assertTrue(WeaponRules.mayDamageShip(level, shooter, ship), "arme d'un étranger sans effet sur le vaisseau de A");
				helper.assertTrue(b.canHarmPlayer(a), "coups vanilla impossibles entre étrangers");

				group(helper, a, groupName("Pionniers"), b);
				use(helper, b, cargoA);
				helper.assertTrue(menuOpen(b), "cargo de A fermé à un membre du groupe");
				helper.assertTrue(ShipOwnership.mayModify(b, ship), "vaisseau de A non modifiable par un membre");
				helper.assertTrue(ShipOwnership.sameCrew(ship, ship), "même équipage");
				helper.assertTrue(AccessRules.ownersAllied(level, a.getUUID(), a.getScoreboardName(), b.getUUID(), b.getScoreboardName()),
					"connecteurs et automates : A et B non alliés");
				ConveyorNetwork network = StaticGridManager.get(level).contextAt(helper.absolutePos(cargoA)).grid()
					.conveyorNetwork(helper.absolutePos(cargoA));
				helper.assertTrue(network != null, "cargos non reliés");
				helper.assertValueEqual(network.pull(stack -> true, 4, ownedByB, ownedByB, 0, ownedByB.getContainerSize()), 4,
					"B n'a rien tiré du cargo de A par les convoyeurs");
				helper.assertTrue(!WeaponRules.mayDamageShip(level, shooter, ship), "arme de B : vaisseau de A abîmé sans tir ami");
				helper.assertTrue(!WeaponRules.mayHurt(level, shooter, a), "arme de B : A blessé sans tir ami");
				helper.assertTrue(!b.canHarmPlayer(a), "coups vanilla entre membres sans tir ami");

				// Exclusion : l'écran du cargo n'est plus valide, il se ferme au tick suivant.
				act(a, GroupActionPayload.Action.KICK, b.getUUID());
				helper.assertTrue(!b.containerMenu.stillValid(b), "écran du cargo de A encore valide après l'exclusion");
			}))
			.thenExecuteAfter(2, scene.last(() -> {
				helper.assertTrue(!menuOpen(b), "écran du cargo de A resté ouvert après l'exclusion");
				use(helper, b, cargoA);
				helper.assertTrue(!menuOpen(b), "cargo de A rouvert par un exclu");
				helper.assertTrue(!ShipOwnership.mayModify(b, ship), "vaisseau de A modifiable par un exclu");
				Shooter shooter = Shooter.of(gunB.gridContext(), gunB, null);
				helper.assertTrue(WeaponRules.mayDamageShip(level, shooter, ship), "arme d'un exclu sans effet sur le vaisseau de A");
				helper.assertTrue(b.canHarmPlayer(a), "coups vanilla impossibles avec un exclu");
			}))
			.thenSucceed();
	}

	// --- Équipes d'opérateur ------------------------------------------------------------------------------------------------

	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void operatorTeamsStayAlliancesAndCanBeAdopted(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		Probe c = scene.player("crewc", new BlockPos(2, 1, 1));
		Probe d = scene.player("crewd", new BlockPos(3, 1, 1));
		Probe e = scene.player("late", new BlockPos(4, 1, 1));
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		String teamName = TestPlayers.uniqueName("equipage");
		PlayerTeam operatorTeam = scoreboard.addPlayerTeam(teamName);
		scene.cleanups.add(() -> {
			if (scoreboard.getPlayerTeam(teamName) != null) {
				scoreboard.removePlayerTeam(scoreboard.getPlayerTeam(teamName));
			}
		});
		scoreboard.addPlayerToTeam(c.getScoreboardName(), operatorTeam);
		scoreboard.addPlayerToTeam(d.getScoreboardName(), operatorTeam);
		helper.startSequence().thenExecute(scene.last(() -> {
			MinecraftServer server = helper.getLevel().getServer();
			GroupBook book = book(helper);
			helper.assertTrue(Crew.sameCrew(helper.getLevel(), c.getUUID(), c.getScoreboardName(), d.getUUID(), d.getScoreboardName()),
				"alliance de l'équipe d'opérateur perdue");
			act(c, GroupActionPayload.Action.CREATE, groupName("Dissidents"));
			assertRefused(helper, c, "operator_team", "création dans une équipe d'opérateur");
			Group group = group(helper, a, groupName("Pionniers"));
			act(a, GroupActionPayload.Action.INVITE, c.getUUID());
			act(c, GroupActionPayload.Action.ACCEPT, group.id());
			assertRefused(helper, c, "operator_team", "acceptation dans une équipe d'opérateur");
			GroupStatePayload state = GroupService.stateFor(c);
			helper.assertTrue(state.group().isEmpty() && state.operatorTeam().isPresent()
				&& state.operatorTeam().get().players().contains(d.getScoreboardName()), "état en lecture seule de l'équipe : " + state);

			// Conversion par la commande d'opérateur : même équipe vanilla (options gardées), C chef ; list et info répondent.
			operatorTeam.setAllowFriendlyFire(true);
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "spacecraft group adopt " + teamName + " "
				+ c.getScoreboardName());
			Group converted = book.groupOf(c.getUUID());
			helper.assertTrue(converted != null && converted.adopted() && converted.teamName().equals(teamName) && converted.isLeader(c.getUUID())
				&& converted.isMember(d.getUUID()), "équipe mal convertie");
			helper.assertTrue(operatorTeam.isAllowFriendlyFire(), "options de l'équipe convertie changées");
			GroupService.onWeaponRulesChanged(server);
			helper.assertTrue(operatorTeam.isAllowFriendlyFire(), "tir ami de l'équipe convertie écrasé par la règle d'armes");
			helper.assertTrue(command(server, "spacecraft group list") >= 1,
				"/spacecraft group list sans groupe");
			helper.assertValueEqual(command(server, "spacecraft group info " + converted.id()), 2, "/spacecraft group info : membres");
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "spacecraft group leader " + converted.id() + " "
				+ d.getScoreboardName());
			helper.assertTrue(converted.isLeader(d.getUUID()), "/spacecraft group leader sans effet");
			server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "spacecraft group leader " + converted.id() + " "
				+ c.getScoreboardName());

			// /team fait foi : ajout importé, retrait importé.
			scoreboard.addPlayerToTeam(e.getScoreboardName(), operatorTeam);
			scoreboard.removePlayerFromTeam(d.getScoreboardName(), operatorTeam);
			GroupService.reconcile(server);
			helper.assertTrue(converted.isMember(e.getUUID()), "joueur ajouté par /team non importé");
			helper.assertTrue(!converted.isMember(d.getUUID()), "joueur retiré par /team encore membre");
			// Le chef retiré de l'équipe : le plus ancien lui succède.
			scoreboard.removePlayerFromTeam(c.getScoreboardName(), operatorTeam);
			GroupService.reconcile(server);
			helper.assertTrue(converted.isLeader(e.getUUID()), "succession du chef retiré par /team : " + converted.leader());
			// Équipe supprimée : groupe dissous.
			scoreboard.removePlayerTeam(operatorTeam);
			GroupService.reconcile(server);
			helper.assertTrue(book.get(converted.id()) == null, "groupe gardé sans son équipe");
		})).thenSucceed();
	}

	// --- Hors ligne, pseudo, expiration ------------------------------------------------------------------------------------

	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void offlineInvitationArrivesAtReconnection(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		// Pseudo valide (lettres, chiffres, soulignés) : il est saisi dans l'écran.
		Probe b = scene.player(TestPlayers.validName("away"), new BlockPos(2, 1, 1));
		helper.startSequence().thenExecute(scene.last(() -> {
			Group group = group(helper, a, groupName("Pionniers"));
			String bName = b.getScoreboardName();
			UUID bId = b.getUUID();
			TestPlayers.disconnect(helper, b);
			// Invitation par le pseudo d'un joueur hors ligne déjà venu.
			act(a, GroupActionPayload.Action.INVITE, bName);
			helper.assertTrue(group.invite(bId).isPresent(), "invitation hors ligne refusée : " + a.overlays);
			Probe back = scene.reconnect(b, new BlockPos(2, 1, 1));
			helper.assertTrue(back.told("message.spacecraft.group.pending_header") && back.told("message.spacecraft.group.invited_you"),
				"invitation non annoncée à la connexion (" + back.messages + ")");
			act(back, GroupActionPayload.Action.ACCEPT, group.id());
			helper.assertTrue(group.isMember(bId), "invitation reçue hors ligne non acceptée");

			// Changement de pseudo : même UUID, nouveau nom ; l'alliance tient, l'équipe suit.
			TestPlayers.disconnect(helper, back);
			helper.assertTrue(Crew.sameCrew(helper.getLevel(), a.getUUID(), a.getScoreboardName(), bId, "ancien-nom"),
				"hors ligne, l'alliance dépend du nom enregistré");
			String renamed = TestPlayers.uniqueName("renamed");
			Probe newName = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 1), new GameProfile(bId, renamed), false);
			scene.players.remove(back);
			scene.players.add(newName);
			helper.assertValueEqual(group.member(bId).name(), renamed, "pseudo non corrigé");
			helper.assertTrue(inTeam(helper, group, newName) && !team(helper, group).getPlayers().contains(bName), "équipe non corrigée");
			helper.assertTrue(group.isMember(bId), "membre perdu au changement de pseudo");
			helper.assertTrue(Crew.isCrew(newName, a.getUUID(), a.getScoreboardName(), helper.getLevel()), "alliance perdue au changement de pseudo");
		})).thenSucceed();
	}

	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void invitationsExpireRequestsAreThrottledAndStatePersists(GameTestHelper helper) {
		Scene scene = new Scene(helper);
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		Probe b = scene.player("late", new BlockPos(2, 1, 1));
		Probe c = scene.player("spam", new BlockPos(3, 1, 1));
		helper.startSequence().thenExecute(scene.last(() -> {
			GroupBook book = book(helper);
			Group group = group(helper, a, groupName("Pionniers"));
			act(a, GroupActionPayload.Action.INVITE, b.getUUID());
			act(a, GroupActionPayload.Action.BAN, c.getUUID());
			// Persistance : aller-retour du registre (NBT, comme la sauvegarde du monde).
			GroupRegistry registry = GroupRegistry.get(helper.getLevel().getServer());
			Tag saved = GroupRegistry.TYPE.codec().encodeStart(NbtOps.INSTANCE, registry).getOrThrow();
			GroupBook reread = GroupRegistry.TYPE.codec().parse(NbtOps.INSTANCE, saved).getOrThrow().book();
			Group copy = reread.get(group.id());
			helper.assertTrue(copy != null && copy.isLeader(a.getUUID()) && copy.invite(b.getUUID()).isPresent() && copy.isBanned(c.getUUID())
				&& copy.name().equals(group.name()) && copy.teamName().equals(group.teamName()), "registre relu incomplet");

			// 72 h plus tard : invitation expirée.
			try {
				GroupService.clockOffsetMs = GroupRules.inviteTtlMs() + 1_000L;
				act(b, GroupActionPayload.Action.ACCEPT, group.id());
				assertRefused(helper, b, "invite_expired", "invitation de plus de 72 h");
				helper.assertTrue(!group.isMember(b.getUUID()), "invitation expirée acceptée");
			} finally {
				GroupService.clockOffsetMs = 0L;
			}

			// Débit : 8 actions par seconde, les suivantes refusées.
			GroupService.resetLimits(c.getUUID());
			for (int i = 0; i < 20; i++) {
				GroupService.handle(c, GroupActionPayload.of(GroupActionPayload.Action.REFRESH));
			}
			assertRefused(helper, c, "too_fast", "rafale de demandes");
			// Cibles absurdes : refus propres.
			GroupService.handle(b, new GroupActionPayload(GroupActionPayload.Action.INVITE, Optional.of(UUID.randomUUID()), ""));
			act(a, GroupActionPayload.Action.INVITE, "nom invalide !");
			assertRefused(helper, a, "unknown_player", "pseudo invalide");
			act(a, GroupActionPayload.Action.KICK, UUID.randomUUID());
			assertRefused(helper, a, "not_member", "exclusion d'un inconnu");
			helper.assertTrue(group.size() == 1 && group.isLeader(a.getUUID()), "état changé par des demandes absurdes");
		})).thenSucceed();
	}

	/**
	 * Règles d'armes par défaut (tir ami vrai) : l'équipe d'un nouveau groupe a le tir ami actif et deux membres peuvent se blesser ;
	 * une équipe désynchronisée est resynchronisée au chargement des règles du monde (démarrage du serveur). Lot sans coupure du
	 * tir ami.
	 */
	@GameTest(environment = "spacecraft-test:ship_gravity_off", maxTicks = 40)
	public void friendlyFireIsOnByDefaultAndResyncedAtStartup(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		Scene scene = new Scene(helper);
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		Probe b = scene.player("mate", new BlockPos(2, 1, 1));
		helper.startSequence().thenExecute(scene.last(() -> {
			helper.assertTrue(WeaponSettings.friendlyFire, "tir ami coupé par défaut");
			Group group = group(helper, a, groupName("Amis"), b);
			PlayerTeam team = team(helper, group);
			helper.assertTrue(team.isAllowFriendlyFire(), "équipe du nouveau groupe sans tir ami");
			helper.assertTrue(a.canHarmPlayer(b) && b.canHarmPlayer(a), "deux membres ne peuvent pas se blesser");
			team.setAllowFriendlyFire(false);
			WeaponSettingsData.load(server);
			helper.assertTrue(team.isAllowFriendlyFire(), "équipe désynchronisée non resynchronisée au chargement des règles");
		})).thenSucceed();
	}

	// --- Réglages du serveur ------------------------------------------------------------------------------------------------

	@GameTest(environment = PROTECTION, maxTicks = 40)
	public void memberLimitIsSetByTheConfigCommand(GameTestHelper helper) {
		MinecraftServer server = helper.getLevel().getServer();
		Scene scene = new Scene(helper);
		scene.cleanups.add(() -> command(server, "spacecraft config reset"));
		Probe a = scene.player("lead", new BlockPos(1, 1, 1));
		Probe b = scene.player("mate", new BlockPos(2, 1, 1));
		Probe c = scene.player("third", new BlockPos(3, 1, 1));
		Probe d = scene.player("fourth", new BlockPos(4, 1, 1));
		helper.startSequence().thenExecute(scene.last(() -> {
			helper.assertValueEqual(GroupRules.maxMembers(), 5, "limite de membres par défaut");
			helper.assertValueEqual(GroupService.stateFor(a).maxMembers(), 5, "limite envoyée au client par défaut");
			// Valeur hors bornes ou réglage inconnu : refus, rien ne change.
			helper.assertValueEqual(command(server, "spacecraft config factions.max_members 33"), 0, "valeur trop haute acceptée");
			helper.assertValueEqual(command(server, "spacecraft config factions.max_members 0"), 0, "valeur trop basse acceptée");
			helper.assertValueEqual(command(server, "spacecraft config factions.nope 3"), 0, "réglage inconnu accepté");
			helper.assertValueEqual(GroupRules.maxMembers(), 5, "limite changée par un refus");

			// Limite de 2 : B entre, C est refusé.
			helper.assertValueEqual(command(server, "spacecraft config factions.max_members 2"), 1, "changement refusé");
			helper.assertValueEqual(GroupRules.maxMembers(), 2, "limite non appliquée tout de suite");
			helper.assertValueEqual(server.getDataStorage().computeIfAbsent(ServerConfigData.TYPE).values().get("factions.max_members"), 2,
				"limite non gardée avec le monde");
			Group group = group(helper, a, groupName("Petits"), b);
			act(a, GroupActionPayload.Action.INVITE, c.getUUID());
			act(c, GroupActionPayload.Action.ACCEPT, group.id());
			assertRefused(helper, c, "group_full", "groupe au plafond réglé");
			helper.assertTrue(!group.isMember(c.getUUID()), "membre au-dessus de la limite réglée");
			helper.assertValueEqual(GroupService.stateFor(a).maxMembers(), 2, "limite réglée absente de l'état");

			// Limite relevée : C peut entrer ; puis baissée sous la taille du groupe : personne n'est exclu, mais plus de recrue.
			command(server, "spacecraft config factions.max_members 3");
			act(c, GroupActionPayload.Action.ACCEPT, group.id());
			helper.assertTrue(group.isMember(c.getUUID()), "limite relevée sans effet");
			command(server, "spacecraft config factions.max_members 1");
			helper.assertValueEqual(group.size(), 3, "un membre exclu par la baisse de la limite");
			act(a, GroupActionPayload.Action.INVITE, d.getUUID());
			act(d, GroupActionPayload.Action.ACCEPT, group.id());
			assertRefused(helper, d, "group_full", "recrue au-dessus de la limite abaissée");
			helper.assertValueEqual(GroupService.stateFor(a).group().orElseThrow().members().size(), 3, "état tronqué par la baisse");

			// Remise aux défauts.
			command(server, "spacecraft config reset factions.max_members");
			helper.assertValueEqual(GroupRules.maxMembers(), 5, "reset sans effet");
			helper.assertTrue(server.getDataStorage().computeIfAbsent(ServerConfigData.TYPE).values().isEmpty(), "défaut gardé dans le fichier");
		})).thenSucceed();
	}

	// --- Outils ------------------------------------------------------------------------------------------------------------

	/** Commande exécutée par la console (opérateur) ; renvoie son résultat. */
	private static int command(MinecraftServer server, String command) {
		try {
			return server.getCommands().getDispatcher().execute(command, server.createCommandSourceStack());
		} catch (CommandSyntaxException failure) {
			throw new AssertionError("/" + command + " : " + failure.getMessage(), failure);
		}
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, BlockPos pos, ServerPlayer placer) {
		helper.setBlock(pos, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(pos, CargoContainerBlockEntity.class);
		cargo.setPlacer(placer.getUUID(), placer.getScoreboardName());
		return cargo;
	}

	private static WeaponBlockEntity gun(GameTestHelper helper, BlockPos pos, ServerPlayer placer) {
		helper.setBlock(pos, ModBlocks.GATLING_GUN);
		WeaponBlockEntity gun = helper.getBlockEntity(pos, WeaponBlockEntity.class);
		gun.setPlacer(placer.getUUID(), placer.getScoreboardName());
		return gun;
	}

	/** Clic droit à main vide sur un bloc du monde, par le vrai chemin du serveur. */
	private static InteractionResult use(GameTestHelper helper, ServerPlayer player, BlockPos relative) {
		if (player.containerMenu != player.inventoryMenu) {
			player.closeContainer();
		}
		BlockPos pos = helper.absolutePos(relative);
		return player.gameMode.useItemOn(player, helper.getLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), Direction.UP, pos, false));
	}

	private static boolean menuOpen(ServerPlayer player) {
		return player.containerMenu != player.inventoryMenu;
	}
}
