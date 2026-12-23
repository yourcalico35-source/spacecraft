package com.spacecraft.combat;

import java.util.Locale;

/**
 * État d'une arme (écran générique, terminal de grille, HUD du pilote) ; transitoire, recalculé à chaque tick. Clés de
 * traduction {@code gui.spacecraft.weapon.status.<id>} ; {@link #READY} et {@link #FIRING} prennent le nombre de coups en
 * argument.
 */
public enum WeaponStatus {
	/** Sous le seuil critique ou à l'arrêt. */
	OFF(false),
	/** En marche, chargée : « Prête : %s coups ». */
	READY(false),
	/** Tire. */
	FIRING(false),
	/** Ni charge entamée ni munition dans son emplacement ni dans les cargos reliés. */
	NO_AMMO(true),
	/** Armes désactivées sur ce serveur ({@code WeaponSettings#mode}). */
	DISABLED(true),
	/** Tourelle sans énergie. */
	NO_POWER(true),
	/** Tourelle en veille : aucune cible à portée. */
	SEARCHING(false),
	/** Tourelle sur une cible. */
	TRACKING(false),
	/** Tourelle : cible masquée (monde, autre vaisseau, ou sa propre construction devant la bouche). */
	BLOCKED(false);

	private final boolean bad;

	WeaponStatus(boolean bad) {
		this.bad = bad;
	}

	/** Empêchée de tirer (affiché en rouge). */
	public boolean bad() {
		return bad;
	}

	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public String translationKey() {
		return "gui.spacecraft.weapon.status." + id();
	}

	public static WeaponStatus byOrdinal(int ordinal) {
		WeaponStatus[] values = values();
		return values[Math.floorMod(ordinal, values.length)];
	}
}
