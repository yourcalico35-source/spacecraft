package com.spacecraft.blueprint.composition;

import java.util.Locale;

/**
 * Rôle d'un bloc dans un vaisseau, pour résumer la composition d'un plan (P9_DESIGN §9.9, composition) : on voit d'un coup d'œil
 * si un vaisseau est armé, minier, de transport… L'ordre des constantes est l'ordre d'affichage (bande du panneau d'aperçu,
 * grille de la composition). Classement : {@link BlockRoles}.
 */
public enum BlockRole {
	/** Armes fixes et tourelles. */
	WEAPONS,
	/** Propulseurs (atmosphériques, à hydrogène, ioniques ; petits et grands) et réservoir d'hydrogène (leur carburant). */
	PROPULSION,
	/** Batteries, réacteurs, moteur à hydrogène, panneaux solaires. */
	POWER,
	/** Cockpit, siège de pilote, gyroscope. */
	CONTROL,
	/** Outils de vaisseau (foreuse, soudeuse, meuleuse) et projecteur : vaisseau minier ou de construction. */
	TOOLS,
	/** Conteneurs et convoyeurs. */
	CARGO,
	/** Connecteur, bloc de fusion, plaque magnétique, train d'atterrissage. */
	DOCKING,
	/** Blocs et formes d'armure, fenêtres. */
	ARMOR,
	/** Infirmerie, générateur O2/H2, réservoir d'oxygène, évent, générateur de gravité. */
	LIFE_SUPPORT,
	/** Rotors, charnières, pistons, suspensions de roue. */
	MECHANICAL,
	/** Minuterie, capteur, contrôleur d'événements, panneau de boutons, lumière, bloc programmable. */
	LOGIC,
	/** Raffinerie, assembleur, kit de survie. */
	INDUSTRY,
	/** Porte coulissante, portes de hangar. */
	DOORS,
	/** Balise, antenne. */
	COMMUNICATION,
	/** Tout le reste, blocs Minecraft compris. */
	OTHER;

	/** Clé de traduction du nom du rôle : {@code gui.spacecraft.blueprint_preview.role.<rôle>}. */
	public String translationKey() {
		return "gui.spacecraft.blueprint_preview.role." + name().toLowerCase(Locale.ROOT);
	}
}
