package com.spacecraft.logic;

import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.scores.PlayerTeam;
import org.jspecify.annotations.Nullable;

/**
 * Équipage d'une grille (P9_DESIGN §4.1), extrait de {@code ShipOwnership#isCrew} pour servir aussi aux grilles du monde
 * (propriétaire = joueur qui a posé le bloc) : le propriétaire, ou un membre de la même équipe vanilla que lui. L'équipe d'un
 * propriétaire est lue sur le joueur connecté, sinon sur son nom (enregistré avec le vaisseau, ou retrouvé dans le cache des
 * profils du serveur pour un poseur hors ligne : revue finale de P9). Jamais pour une grille sans propriétaire. Thread du
 * serveur.
 */
public final class Crew {
	private Crew() {
	}

	public static boolean isCrew(Player player, @Nullable UUID owner, @Nullable String ownerName, Level level) {
		if (owner == null) {
			return false;
		}
		if (owner.equals(player.getUUID())) {
			return true;
		}
		PlayerTeam team = player.getTeam();
		return team != null && team == teamOf(level, owner, ownerName);
	}

	/**
	 * Deux propriétaires du même équipage : même joueur, ou même équipe vanilla (équipes lues comme {@link #teamOf}). Faux si
	 * l'un des deux est inconnu (null).
	 */
	public static boolean sameCrew(Level level, @Nullable UUID a, @Nullable String aName, @Nullable UUID b, @Nullable String bName) {
		if (a == null || b == null) {
			return false;
		}
		if (a.equals(b)) {
			return true;
		}
		PlayerTeam team = teamOf(level, a, aName);
		return team != null && team == teamOf(level, b, bName);
	}

	/**
	 * Équipe vanilla du joueur {@code id} : celle du joueur connecté ; hors ligne, celle de son groupe du mod, lue par son UUID
	 * dans le registre des groupes (résiste aux changements de pseudo : docs/SOCIAL_DESIGN.md §2) ; sinon celle de son nom
	 * (les équipes vanilla sont indexées par nom) ; null si aucune. Le registre est lu sans passer par le stockage
	 * ({@link GroupRegistry#peek}) : une lecture de champ et de table.
	 *
	 * <p>Repli sur le nom (audit du 2026-12-05, 2.B5) : le nom courant de {@code id} dans le cache des profils du serveur
	 * (lu par UUID) l'emporte sur le nom {@code name} enregistré à la pose ou à l'assemblage, devenu périmé si le joueur a changé
	 * de pseudo ; et le repli est abandonné ({@link #nameTakenByOther}) si ce nom désigne aujourd'hui un autre compte (reprise de
	 * pseudo) : sans quoi le groupe de celui qui a repris le nom deviendrait l'équipage des biens du propriétaire hors ligne.
	 */
	public static @Nullable PlayerTeam teamOf(Level level, UUID id, @Nullable String name) {
		MinecraftServer server = level.getServer();
		ServerPlayer online = server == null ? null : server.getPlayerList().getPlayer(id);
		if (online != null) {
			return online.getTeam();
		}
		GroupRegistry groups = GroupRegistry.peek(server);
		String groupTeam = groups == null ? null : groups.teamOf(id);
		if (groupTeam != null) {
			PlayerTeam team = level.getScoreboard().getPlayerTeam(groupTeam);
			if (team != null) {
				return team;
			}
		}
		String known = name;
		if (server != null) {
			String cached = server.services().nameToIdCache().get(id).map(NameAndId::name).orElse(null);
			if (cached != null) {
				known = cached;
			}
		}
		if (known == null || server != null && nameTakenByOther(server, groups, id, known)) {
			return null;
		}
		return level.getScoreboard().getPlayersTeam(known);
	}

	/**
	 * Le pseudo {@code name} désigne-t-il aujourd'hui un autre compte que {@code id} (reprise de pseudo, audit du 2026-12-05,
	 * 2.B5) ? Joueur connecté sous ce nom, sinon dernier joueur vu sous ce nom par la table des joueurs vus des groupes
	 * ({@code GroupBook#known}, remplie à chaque connexion), sans interroger le réseau : la recherche par nom du cache des
	 * profils vanilla irait le demander à Mojang pour un nom absent (docs/api-26.1.md), sur le fil du serveur. Inconnu : non.
	 */
	static boolean nameTakenByOther(MinecraftServer server, @Nullable GroupRegistry groups, UUID id, String name) {
		ServerPlayer holder = server.getPlayerList().getPlayerByName(name);
		if (holder != null) {
			return !holder.getUUID().equals(id);
		}
		UUID seen = groups == null ? null : groups.book().known(name).map(GroupBook.Known::id).orElse(null);
		return seen != null && !seen.equals(id);
	}
}
