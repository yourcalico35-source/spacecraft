package com.spacecraft.tools;

import java.util.Locale;

/**
 * État d'un outil de vaisseau (écran de configuration, HUD du pilote, terminal du lot 2) ; transitoire, recalculé à chaque
 * tick. Clés de traduction {@code gui.spacecraft.ship_tool.status.<id>}. Le rang est la propriété {@code status} des outils
 * (logique, programmes : README) : ajouter les nouvelles valeurs en fin.
 */
public enum ShipToolStatus {
	/** Sous le seuil critique ou à l'arrêt. */
	OFF(false),
	/** En marche, pas utilisé (ni marche continue, ni gâchette tenue). */
	IDLE(false),
	/** Utilisé, sans énergie. */
	NO_POWER(true),
	/** Utilisé, rien à faire devant lui. */
	NO_TARGET(false),
	/** Travaille. */
	WORKING(false),
	/** Butin ou composants démontés sans place (cargos pleins, ou aucun convoyeur) : arrêté, rien n'est perdu. */
	CARGO_FULL(true),
	/** Soudeuse : composant manquant dans le réseau (voir {@code ShipToolBlockEntity#missing}). */
	MISSING(true),
	/**
	 * Revue finale (I4) : sans propriétaire sur un serveur multijoueur, l'outil ne touche ni le monde ni une autre grille
	 * (foreuse, meuleuse ; soudeuse hors de sa grille) — {@code GridAgent#mayWorkOutside}.
	 */
	NO_OWNER(true),
	/**
	 * Soudeuse : rien à souder que des cases projetées qui commenceraient une nouvelle base, refusées par la limite de vaisseaux et
	 * de bases du propriétaire ({@code ShipLimits#baseRefusal}).
	 */
	SHIP_LIMIT(true),
	/**
	 * Soudeuse : rien à souder que des cases projetées sur un vaisseau à sa taille maximale (réglage {@code ships.max_blocks},
	 * {@code ShipSettings#growthRefusal}).
	 */
	SHIP_SIZE(true),
	/**
	 * Soudeuse : rien à souder que des cases projetées sur un bras d'articulation, là où elles entreraient dans le terrain ou dans un autre
	 * vaisseau ({@code ProjectionService#obstruction}).
	 */
	OBSTRUCTED(true),
	/**
	 * Soudeuse : rien à faire que des têtes d'articulation que leur base refuse ({@code JointHeads#weldHead} : trop d'articulations, tête déjà
	 * reliée). L'écran de la base dit pourquoi.
	 */
	HEAD_REFUSED(true);

	private final boolean blocked;

	ShipToolStatus(boolean blocked) {
		this.blocked = blocked;
	}

	/** Utilisé mais empêché de travailler (affiché en rouge). */
	public boolean blocked() {
		return blocked;
	}

	public String translationKey() {
		return "gui.spacecraft.ship_tool.status." + name().toLowerCase(Locale.ROOT);
	}
}
