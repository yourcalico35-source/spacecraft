package com.spacecraft.logic;

import net.minecraft.server.level.ServerPlayer;

/**
 * Block entity qui refuse en ce moment certaines des actions qu'elle déclare, selon une règle du serveur ou son état (fusion
 * des lots 4 et 6 de P9 : une arme refuse de tirer quand les armes sont désactivées sur le serveur). Consulté sans effet de
 * bord, sur le fil du serveur, après la vérification de l'action et de son argument :
 * <ul>
 *   <li>par {@link ActionService} avant l'exécution : résultat {@link ActionService.Result#REFUSED}, rien ne se passe
 *       (minuterie, bouton, capteur, barre d'outils, terminal, programme) ;</li>
 *   <li>par la vérification d'un programme (bloc programmable) : {@code act} rend faux, sans erreur, et l'action n'est pas
 *       mise de côté.</li>
 * </ul>
 * Une action qui n'est pas refusée suit les règles ordinaires (droits, plafond par construction, file différée).
 */
public interface ActionGate {
	/** Vrai si l'action {@code actionId}, déclarée par ce bloc, serait refusée maintenant. */
	boolean refuses(String actionId);

	/**
	 * Comme {@link #refuses(String)} pour l'auteur {@code agent} (commande à distance, lot 8 : le commandant du drone peut engager,
	 * un programme ne le peut pas pendant qu'un joueur commande). Par défaut, l'auteur ne compte pas.
	 */
	default boolean refuses(String actionId, Agent agent) {
		return refuses(actionId);
	}

	/**
	 * Comme {@link #refuses(String, Agent)} avec l'argument {@code arg} de l'action, déjà vérifié pour son type (revue du lot 8, I-4 :
	 * un point tapé illisible rend {@code act} faux tout de suite). Seule forme appelée par {@link ActionService} et par la
	 * vérification d'un programme ; par défaut, l'argument ne compte pas.
	 */
	default boolean refuses(String actionId, Agent agent, ActionArg arg) {
		return refuses(actionId, agent);
	}

	/**
	 * Refus de {@link #refuses(String, Agent, ActionArg)} dont l'auteur est le joueur {@code player} (barre d'outils, terminal) : le
	 * bloc lui dit pourquoi, précisément, et rend vrai ; l'appelant ne montre alors pas l'avertissement générique (revue finale, M-4 :
	 * point tapé illisible ou hors du niveau). Par défaut, rien n'est dit.
	 */
	default boolean tellRefusal(String actionId, ServerPlayer player, ActionArg arg) {
		return false;
	}
}
