package com.spacecraft.ship;

import com.spacecraft.logic.Crew;
import com.spacecraft.ship.dock.ShipCluster;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.player.Player;

/**
 * Propriétaire d'un vaisseau et règle de protection serveur ({@link ShipSettings#shipProtection}). Le propriétaire est le
 * joueur qui a assemblé le vaisseau (UUID et nom sauvegardés avec l'entité, transmis par les transitions orbitales) ; un
 * vaisseau assemblé par commande ou avant cette règle n'en a pas et reste ouvert à tous.
 *
 * <p>Protection active : seuls l'équipage ({@link #isCrew} : le propriétaire et ses coéquipiers de l'équipe vanilla) et les
 * opérateurs peuvent poser des blocs à bord, configurer, amarrer ou désassembler ({@link #mayModify}), et ouvrir ou lire le
 * contenu du vaisseau (inventaires, écrans, terminal : {@code AccessRules}). Casser et meuler ne sont plus protégés (retour du
 * joueur du 2026-10-21, docs/OWNERSHIP.md : casser oui, fouiller non) : un non-allié abîme le vaisseau à la main, à la
 * meuleuse, aux armes ou par éperonnage, sous les seules protections du monde ; le contenu d'un conteneur détruit tombe au
 * sol. Prendre les commandes (s'asseoir à un poste, piloter, barre d'outils du poste : {@link #mayPilot}) est réservé à
 * l'équipage et aux opérateurs depuis le 2026-12-05, comme dans Space Engineers ; marcher à bord reste ouvert. Renommer
 * ({@link #mayRename}) est réservé à l'équipage et aux opérateurs, protection active ou non. Thread serveur.
 */
public final class ShipOwnership {
	private ShipOwnership() {
	}

	/**
	 * La protection est-elle active sur ce serveur ? En mode automatique : en multijoueur seulement (serveur dédié, ou
	 * partie solo ouverte au réseau local). Le serveur de GameTest de Fabric se déclare dédié : elle y est active.
	 */
	public static boolean protectionActive(MinecraftServer server) {
		return protectionActive(server.isDedicatedServer(), server.isPublished());
	}

	/** Règle pure de {@link #protectionActive(MinecraftServer)} selon le réglage courant. */
	public static boolean protectionActive(boolean dedicated, boolean published) {
		return switch (ShipSettings.shipProtection) {
			case ON -> true;
			case OFF -> false;
			case AUTO -> dedicated || published;
		};
	}

	/**
	 * Opérateur : permission des commandes de maître du jeu. Jamais un faux joueur (audit du 2026-12-05, 2.B1) : l'agent d'une
	 * grille ({@code GridAgent}) porte l'UUID de son propriétaire, et le serveur lui prêterait les droits d'opérateur de ce
	 * propriétaire (liste des opérateurs, hôte d'une partie solo) ; un outil, une arme ou un automate n'a que les droits de
	 * l'équipage, comme dans {@code TargetRights}.
	 */
	public static boolean isOperator(Player player) {
		return !(player instanceof FakePlayer) && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	/**
	 * Le joueur fait-il partie de l'équipage : propriétaire, ou membre de la même équipe vanilla que lui (équipe du
	 * propriétaire lue sur le joueur connecté, sinon sur son nom enregistré) ? Faux pour un vaisseau sans propriétaire.
	 */
	public static boolean isCrew(Player player, ShipEntity ship) {
		return Crew.isCrew(player, ship.owner(), ship.ownerName(), ship.level());
	}

	/** Peut-il poser des blocs à bord de ce vaisseau, le configurer ou le désassembler (pas : le casser, toujours permis) ? */
	public static boolean mayModify(Player player, ShipEntity ship) {
		MinecraftServer server = ship.level().getServer();
		if (ship.owner() == null || server == null || !protectionActive(server)) {
			return true;
		}
		return isOperator(player) || isCrew(player, ship);
	}

	/**
	 * Peut-il prendre les commandes de ce vaisseau : s'asseoir à l'un de ses postes, y rester, piloter, se servir de la barre
	 * d'outils et de la gâchette du poste (décision du joueur du 2026-12-05, comme dans Space Engineers) ? Même règle que
	 * {@link #mayModify} : l'équipage ({@link #isCrew}, groupe du mod compris) et les opérateurs quand la protection est active ;
	 * tout le monde pour un vaisseau sans propriétaire, ou protection inactive (solo par défaut). Vérifié par le serveur seul.
	 */
	public static boolean mayPilot(Player player, ShipEntity ship) {
		return mayModify(player, ship);
	}

	/** {@link #mayPilot}, avec le refus annoncé dans la barre d'action ({@link #deniedMessage}). */
	public static boolean checkPilot(Player player, ShipEntity ship) {
		if (mayPilot(player, ship)) {
			return true;
		}
		player.sendOverlayMessage(deniedMessage(ship));
		return false;
	}

	/**
	 * Deux vaisseaux du même équipage (P8, lot C : fusion automatique) : même propriétaire, l'un sans propriétaire, ou
	 * propriétaires alliés selon {@link Crew#sameCrew} (même équipe vanilla, groupe du mod compris : équipe du joueur connecté ;
	 * hors ligne, celle de son groupe lue par son UUID dans le registre des groupes, sinon celle de son nom enregistré, sinon du
	 * cache des profils). Fusion : un vaisseau possédé qui fusionne avec un public garde son propriétaire ({@code MergeService},
	 * audit du 2026-12-05, 2.C1). Le consentement au verrouillage automatique ne s'en contente plus quand un seul côté a un
	 * propriétaire ({@code DockPermissions#crewConsents}) ; les capteurs gardent cette règle.
	 */
	public static boolean sameCrew(ShipEntity a, ShipEntity b) {
		UUID ownerA = a.owner();
		UUID ownerB = b.owner();
		if (ownerA == null || ownerB == null) {
			return true;
		}
		return Crew.sameCrew(a.level(), ownerA, a.ownerName(), ownerB, b.ownerName());
	}

	/**
	 * Un pilote aux commandes d'un vaisseau du groupe amarré de {@code piloted} (le vaisseau seul s'il n'est pas amarré)
	 * pourrait-il modifier {@code target} ({@link #mayModify}) ? Consentement d'un vaisseau possédé à se lier à un vaisseau public
	 * (amarrage, fusion : audit du 2026-12-05, 2.C1) : un vaisseau public se pilote par tout le monde, son pilote ne compte que
	 * s'il a des droits sur le vaisseau possédé.
	 */
	public static boolean pilotMayModify(ShipEntity piloted, ShipEntity target) {
		ShipCluster cluster = piloted.dock().cluster();
		for (ShipEntity member : cluster != null ? cluster.members() : List.of(piloted)) {
			if (member.commander() instanceof ServerPlayer pilot && pilot.isAlive() && mayModify(pilot, target)) {
				return true;
			}
		}
		return false;
	}

	/** Peut-il renommer ce vaisseau ? Équipage ou opérateur. */
	public static boolean mayRename(Player player, ShipEntity ship) {
		return isOperator(player) || isCrew(player, ship);
	}

	/** Nom du propriétaire pour l'affichage (commande {@code ship info}, refus), ou « aucun ». */
	public static Component ownerLabel(ShipEntity ship) {
		UUID owner = ship.owner();
		if (owner == null) {
			return Component.translatable("message.spacecraft.ship.owner.none");
		}
		String name = ship.ownerName();
		return Component.literal(name != null ? name : owner.toString());
	}

	/** Message de refus à un joueur hors de l'équipage. */
	public static Component deniedMessage(ShipEntity ship) {
		return Component.translatable("message.spacecraft.ship.owned_by", ownerLabel(ship));
	}

	/** Refus annoncé dans la barre d'action si le joueur ne peut pas modifier le vaisseau ; vrai si l'action est permise. */
	public static boolean checkModify(Player player, ShipEntity ship) {
		if (mayModify(player, ship)) {
			return true;
		}
		player.sendOverlayMessage(deniedMessage(ship));
		return false;
	}
}
