package com.spacecraft.logic;

/**
 * Bloc qu'un poste de pilotage peut « équiper » depuis sa barre d'outils (P9_DESIGN §6.9, D9) : outils de vaisseau (lot 3)
 * et armes (lot 4). Équipé, il reçoit la gâchette du pilote : tenue tant que le clic gauche l'est
 * ({@code PilotInputPayload#FLAG_FIRE}), relâchée au relâchement, au changement d'équipement, quand le pilote quitte le
 * poste ou que le vaisseau perd ses commandes. Appelé sur le thread du serveur.
 *
 * <p>Tenue, la gâchette est réaffirmée à chaque tick du vaisseau ({@code setTriggerHeld(true)} répété : l'implémentation
 * doit être idempotente) ; le relâchement n'est signalé qu'une fois. Un bloc peut donc laisser retomber sa gâchette d'elle-même
 * faute de réaffirmation (outils de vaisseau : 2 ticks), sans dépendre du seul relâchement.
 */
public interface Equippable {
	void setTriggerHeld(boolean held);
}
