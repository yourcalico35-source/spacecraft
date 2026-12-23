package com.spacecraft.group;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.WeaponSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.jspecify.annotations.Nullable;

/**
 * Reflet des groupes en équipes vanilla (docs/SOCIAL_DESIGN.md §2) : chaque groupe a une équipe ({@link Group#teamName()},
 * {@code spacecraft_<8 hex>} pour un groupe créé, celle d'origine pour une équipe d'opérateur convertie), au nom affiché du
 * groupe, aux membres par leur pseudo, au tir ami de la règle d'armes {@code friendly_fire} (une équipe convertie garde ses
 * options). L'alliance de tout le mod passe par elle ({@code Crew}) ; le tir ami vanilla (corps à corps, flèches) suit la
 * même option.
 *
 * <p><b>{@code /team} fait foi</b> : {@link #reconcile} (démarrage, connexion, toutes les 100 ticks) ramène le registre à
 * l'équipe — membre retiré de l'équipe : retiré du groupe ; pseudo ajouté : membre s'il se résout en UUID (joueur en ligne ou
 * déjà vu ; bannissement levé) ; équipe supprimée : groupe dissous ; chef retiré : le plus ancien lui succède. Les pseudos
 * sont corrigés à la connexion ({@link #correctName}) avant la réconciliation. Fil du serveur.
 */
public final class GroupTeams {
	/** Préfixe des équipes des groupes créés par le mod. */
	public static final String TEAM_PREFIX = "spacecraft_";

	private GroupTeams() {
	}

	/** Équipe du groupe, créée (nom affiché, tir ami) si elle manque. */
	static PlayerTeam ensure(Scoreboard scoreboard, Group group) {
		PlayerTeam team = scoreboard.getPlayerTeam(group.teamName());
		if (team == null) {
			team = scoreboard.addPlayerTeam(group.teamName());
			team.setDisplayName(Component.literal(group.name()));
			team.setAllowFriendlyFire(WeaponSettings.friendlyFire);
			team.setSeeFriendlyInvisibles(true);
		}
		return team;
	}

	/** Changements d'équipe d'un événement (création, arrivée, départ, dissolution). */
	static void apply(MinecraftServer server, GroupRules.Event event) {
		Scoreboard scoreboard = server.getScoreboard();
		switch (event) {
			case GroupRules.Event.Created created -> {
				PlayerTeam team = ensure(scoreboard, created.group());
				for (Group.Member member : created.group().members()) {
					join(scoreboard, team, member.name());
				}
			}
			case GroupRules.Event.Joined joined -> join(scoreboard, ensure(scoreboard, joined.group()), joined.name());
			case GroupRules.Event.Left left -> leave(scoreboard, left.group(), left.name());
			case GroupRules.Event.Kicked kicked -> leave(scoreboard, kicked.group(), kicked.name());
			case GroupRules.Event.Dissolved dissolved -> {
				// Groupe adopté : l'équipe était celle d'un opérateur ; elle reste (redevenue équipe d'opérateur), seul le
				// registre est vidé (revue de sécurité : on ne supprime pas une équipe qu'on n'a pas créée).
				PlayerTeam team = scoreboard.getPlayerTeam(dissolved.group().teamName());
				if (team != null && !dissolved.group().adopted()) {
					scoreboard.removePlayerTeam(team);
				}
			}
			default -> {
			}
		}
	}

	private static void join(Scoreboard scoreboard, PlayerTeam team, String name) {
		if (!name.isEmpty() && scoreboard.getPlayersTeam(name) != team) {
			scoreboard.addPlayerToTeam(name, team);
		}
	}

	private static void leave(Scoreboard scoreboard, Group group, String name) {
		PlayerTeam team = scoreboard.getPlayerTeam(group.teamName());
		if (team != null && !name.isEmpty() && scoreboard.getPlayersTeam(name) == team) {
			scoreboard.removePlayerFromTeam(name, team);
		}
	}

	/** Équipe d'opérateur du joueur de ce nom (équipe {@code /team} qui n'est pas celle d'un groupe), ou null. */
	public static @Nullable PlayerTeam operatorTeam(MinecraftServer server, GroupBook book, @Nullable String name) {
		if (name == null || name.isEmpty()) {
			return null;
		}
		PlayerTeam team = server.getScoreboard().getPlayersTeam(name);
		return team != null && book.byTeam(team.getName()) == null ? team : null;
	}

	/** Le joueur est-il dans une équipe d'opérateur non convertie ? Nom : joueur connecté, sinon dernier nom vu. */
	public static boolean inOperatorTeam(MinecraftServer server, GroupBook book, UUID player) {
		ServerPlayer online = server.getPlayerList().getPlayer(player);
		String name = online != null ? online.getScoreboardName() : book.knownName(player);
		return operatorTeam(server, book, name) != null;
	}

	/** Règle d'armes changée : tir ami des équipes des groupes créés (les équipes converties gardent leurs options). */
	public static void onWeaponRulesChanged(MinecraftServer server, GroupBook book) {
		for (Group group : book.groups()) {
			PlayerTeam team = server.getScoreboard().getPlayerTeam(group.teamName());
			if (team != null && !group.adopted() && team.isAllowFriendlyFire() != WeaponSettings.friendlyFire) {
				team.setAllowFriendlyFire(WeaponSettings.friendlyFire);
			}
		}
	}

	/**
	 * Pseudo d'un membre qui se connecte corrigé (changement de pseudo depuis sa dernière venue) : ancien pseudo retiré de
	 * l'équipe (sauf s'il était marqué périmé : il appartient alors à un autre joueur), nouveau ajouté. Vrai si le registre a
	 * changé.
	 */
	static boolean correctName(MinecraftServer server, GroupBook book, ServerPlayer player) {
		Group group = book.groupOf(player.getUUID());
		Group.Member member = group == null ? null : group.member(player.getUUID());
		String name = player.getScoreboardName();
		if (group == null || member == null || member.name().equals(name) && !member.stale()) {
			return false;
		}
		Scoreboard scoreboard = server.getScoreboard();
		PlayerTeam team = scoreboard.getPlayerTeam(group.teamName());
		if (team != null) {
			if (!member.stale() && !member.name().equals(name) && scoreboard.getPlayersTeam(member.name()) == team) {
				scoreboard.removePlayerFromTeam(member.name(), team);
			}
			// Le nouveau pseudo rejoint l'équipe du groupe s'il n'était dans aucune, ou dans celle-ci sous l'ancien nom.
			if (scoreboard.getPlayersTeam(name) == null) {
				scoreboard.addPlayerToTeam(name, team);
			}
		}
		return GroupRules.rename(group, player.getUUID(), name);
	}

	/**
	 * Ancien pseudo repris (revue de sécurité) : à la connexion d'un joueur dont le pseudo figure dans l'équipe d'un groupe dont il
	 * n'est pas membre, alors qu'un membre de ce groupe porte ce nom (pseudo quitté hors ligne puis pris par ce joueur), l'entrée
	 * est retirée de l'équipe — sinon le nouveau venu hériterait de l'alliance (son {@code getTeam()} serait celle du groupe) — et
	 * le nom du membre est marqué périmé : la réconciliation ne l'exclut pas, son alliance tient par son UUID
	 * ({@code Crew#teamOf}), et son nouveau pseudo est rétabli à sa connexion ({@link #correctName}). Un nom qu'aucun membre ne
	 * porte (ajouté par un opérateur) est laissé à la réconciliation, qui l'importe. Vrai si le registre a changé.
	 */
	static boolean releaseTakenName(MinecraftServer server, GroupBook book, ServerPlayer player) {
		String name = player.getScoreboardName();
		Scoreboard scoreboard = server.getScoreboard();
		PlayerTeam team = scoreboard.getPlayersTeam(name);
		Group group = team == null ? null : book.byTeam(team.getName());
		if (group == null || group.isMember(player.getUUID())) {
			return false;
		}
		boolean changed = false;
		for (Group.Member member : List.copyOf(group.members())) {
			if (!member.id().equals(player.getUUID()) && member.name().equals(name)) {
				changed |= GroupRules.markStale(group, member.id());
			}
		}
		if (changed || group.members().stream().anyMatch(member -> member.stale() && member.name().equals(name))) {
			scoreboard.removePlayerFromTeam(name, team);
			SpaceCraft.LOGGER.info("Groupe « {} » : le pseudo {} est repris par un autre joueur ({}) ; retiré de l'équipe {}", group.name(), name,
				player.getUUID(), team.getName());
		}
		return changed;
	}

	/**
	 * Équipes {@code spacecraft_*} sans groupe (registre perdu ou effacé à la main) : journalisées et supprimées au démarrage
	 * (préfixe réservé au mod). Renvoie leur nombre.
	 */
	public static int removeOrphanTeams(MinecraftServer server, GroupBook book) {
		Scoreboard scoreboard = server.getScoreboard();
		int removed = 0;
		for (PlayerTeam team : List.copyOf(scoreboard.getPlayerTeams())) {
			if (team.getName().startsWith(TEAM_PREFIX) && book.byTeam(team.getName()) == null) {
				SpaceCraft.LOGGER.warn("Équipe {} ({} joueurs) sans groupe au registre : supprimée", team.getName(), team.getPlayers().size());
				scoreboard.removePlayerTeam(team);
				removed++;
			}
		}
		return removed;
	}

	/**
	 * Ramène le registre aux équipes vanilla ({@code /team} fait foi) ; renvoie les résultats (événements à annoncer). Retraits
	 * d'abord pour tous les groupes, puis arrivées : un joueur passé d'une équipe de groupe à une autre quitte l'ancien avant de
	 * rejoindre le nouveau. Pseudos comparés comme le tableau des scores (sensibles à la casse) ; un membre au nom périmé n'est
	 * pas jugé sur ce nom ; un groupe au plafond absolu ({@link GroupRules#HARD_MAX_MEMBERS}) refuse une arrivée par {@code /team} (la limite réglée ne s'applique pas à cette voie d'opérateur) : le pseudo est retiré de l'équipe.
	 */
	static List<GroupRules.Result> reconcile(MinecraftServer server, GroupBook book, long now) {
		Scoreboard scoreboard = server.getScoreboard();
		List<GroupRules.Result> results = new ArrayList<>();
		for (Group group : List.copyOf(book.groups())) {
			PlayerTeam team = scoreboard.getPlayerTeam(group.teamName());
			if (team == null) {
				results.add(GroupRules.dissolveGroup(book, group));
				continue;
			}
			if (!group.adopted() && !team.getDisplayName().getString().equals(group.name())) {
				team.setDisplayName(Component.literal(group.name()));
			}
			for (Group.Member member : List.copyOf(group.members())) {
				if (!member.stale() && !team.getPlayers().contains(member.name())) {
					results.add(GroupRules.leaveByTeam(book, group, member.id()));
					if (book.get(group.id()) == null) {
						break;
					}
				}
			}
		}
		for (Group group : List.copyOf(book.groups())) {
			PlayerTeam team = scoreboard.getPlayerTeam(group.teamName());
			if (team == null) {
				continue;
			}
			for (String name : List.copyOf(team.getPlayers())) {
				if (memberNamed(group, name) != null) {
					continue;
				}
				UUID id = resolve(server, book, name);
				// Seul le pseudo exact du joueur compte (le tableau des scores est sensible à la casse).
				if (id == null || group.isMember(id) || !name.equals(canonicalName(server, book, id))) {
					continue;
				}
				GroupRules.Result joined = GroupRules.joinByTeam(book, group, id, name, now);
				if (!joined.accepted()) {
					SpaceCraft.LOGGER.warn("Groupe « {} » au plafond absolu ({} membres) : {} ajouté par /team en est retiré", group.name(), group.size(), name);
					scoreboard.removePlayerFromTeam(name, team);
				}
				results.add(joined);
			}
		}
		results.removeIf(result -> result.events().isEmpty());
		return results;
	}

	/** Membre qui porte exactement ce pseudo (nom périmé exclu), ou null. */
	private static Group.@Nullable Member memberNamed(Group group, String name) {
		for (Group.Member member : group.members()) {
			if (!member.stale() && member.name().equals(name)) {
				return member;
			}
		}
		return null;
	}

	/** Pseudo exact d'un joueur : connecté, sinon dernier vu ; null si inconnu. */
	private static @Nullable String canonicalName(MinecraftServer server, GroupBook book, UUID id) {
		ServerPlayer online = server.getPlayerList().getPlayer(id);
		return online != null ? online.getScoreboardName() : book.knownName(id);
	}

	/** UUID d'un pseudo : joueur connecté, sinon joueur déjà vu (sans interroger le réseau) ; null sinon. */
	public static @Nullable UUID resolve(MinecraftServer server, GroupBook book, String name) {
		ServerPlayer online = server.getPlayerList().getPlayerByName(name);
		if (online != null) {
			return online.getUUID();
		}
		return book.known(name.toLowerCase(Locale.ROOT)).map(GroupBook.Known::id).orElse(null);
	}
}
