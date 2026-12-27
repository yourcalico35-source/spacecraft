package com.spacecraft.script;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Ce que l'interpréteur GS peut demander au monde (P9_DESIGN §10.2) : rien d'autre. Côté serveur,
 * {@code logic.program.BlockScriptHost} répond dans la construction du bloc programmable (lecture des propriétés sans
 * effet de bord, vérification des actions) ; les tests JUnit en fournissent un faux. Aucune méthode ne doit agir : les
 * actions sont seulement vérifiées ({@link #check}) puis exécutées après le lancement par l'appelant.
 *
 * <p>Un travail proportionnel à la taille de la construction (index des noms, parcours des types, membres d'un groupe) est
 * facturé au compteur d'instructions par {@link Meter#charge}.
 *
 * <p>Côté serveur, un bloc que le propriétaire du bloc programmable n'a pas le droit de commander est <b>invisible</b>
 * (revue finale de P9, B1) : ni trouvé par nom, type ou groupe, ni lu ({@link #exists} faux, nom et type vides, propriété
 * {@code nil}, inventaire vide, écran absent), et une action sur lui rend {@link Check#MISSING}.
 */
public interface ScriptHost {
	/** Compteur d'instructions du lancement en cours. */
	interface Meter {
		/** Ajoute {@code steps} instructions ; lève une {@link ScriptError} de quota au-delà de la limite. */
		void charge(int steps);
	}

	/** Résultat de la vérification d'une action. */
	enum Check {
		/** Valide : elle sera exécutée en fin de lancement. */
		OK,
		/** Cible absente de la construction (bloc retiré, groupe vide, ou hors des droits du propriétaire) : {@code act} renvoie faux. */
		MISSING,
		/** La cible ne déclare pas cette action : erreur d'exécution. */
		UNKNOWN_ACTION,
		/** Argument d'un autre type ou hors bornes : erreur d'exécution. */
		BAD_ARG,
		/**
		 * Déclarée et bien formée, mais refusée en ce moment par la cible (règle du serveur : armes désactivées) : {@code act}
		 * renvoie faux, sans erreur, et rien n'est exécuté.
		 */
		REFUSED,
		/** Déclarée mais réservée aux joueurs (terminal, barre d'outils, panneau de boutons) : erreur d'exécution. */
		PLAYER_ONLY
	}

	/** Le bloc programmable lui-même. */
	ScriptValue.Ref self();

	/** Bloc de ce nom (nom exact, sinon sans tenir compte de la casse ; le plus petit identifiant s'il y en a plusieurs), ou null. */
	ScriptValue.@Nullable Ref block(String name, Meter meter);

	/** Blocs du groupe, par identifiant croissant, au plus {@code limit}. */
	List<ScriptValue.Ref> group(String name, int limit, Meter meter);

	/** Blocs d'un type (identifiant de bloc ou de block entity, ex. {@code battery}, {@code thruster}), au plus {@code limit}. */
	List<ScriptValue.Ref> blocks(String type, int limit, Meter meter);

	/** Le bloc est-il encore dans la construction ? */
	boolean exists(ScriptValue.Ref ref);

	/** Nom donné au bloc (vide : aucun, ou bloc absent). */
	String name(ScriptValue.Ref ref);

	/** Type du bloc (identifiant sans espace de noms, ex. {@code ion_thruster}), vide s'il est absent. */
	String kind(ScriptValue.Ref ref);

	/**
	 * Propriété du bloc : nombre, booléen, ou {@code nil} (inconnue, bloc absent). Celle qui parcourt un grand inventaire facture le
	 * surplus avant de le lire ({@link Builtin#extraSlotCost}).
	 */
	ScriptValue property(ScriptValue.Ref ref, String property, Meter meter);

	/** Propriété de la grille du programme : nombre, booléen ou {@code nil}. */
	ScriptValue gridProperty(String property);

	/** Objets {@code item} dans l'inventaire du bloc (0 sans inventaire) ; un grand inventaire facture le surplus, comme {@link #property}. */
	double count(ScriptValue.Ref ref, String item, Meter meter);

	/** Exemplaires de {@code item} encore à fabriquer dans la file du bloc (0 sans file). */
	double queued(ScriptValue.Ref ref, String item);

	/** Le bloc est-il un trieur dont le filtre contient {@code item} ? */
	boolean filtered(ScriptValue.Ref ref, String item);

	/** Rangées de l'écran (lignes de taille 1) ; 0 si le bloc n'est pas un écran, négatif s'il est absent. */
	int screenRows(ScriptValue.Ref ref);

	/** Vérifie une action sans l'exécuter ; un groupe facture une instruction par membre visité ({@code meter}). */
	Check check(ScriptAction action, Meter meter);

	/** Temps de jeu (ticks). */
	long tick();
}
