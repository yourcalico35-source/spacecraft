package com.spacecraft.shield;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « bouclier » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}) : réserve d'un
 * générateur et énergie demandée, chacune faite d'une part fixe et d'une part par bloc du vaisseau (docs/SHIELD_FIELD_DESIGN.md).
 */
public final class ShieldSettings {
	/** Réserve pleine, en points d'arme. */
	public static final IntSetting POINTS = setting("points", 4_000, 1, 10_000_000);
	public static final IntSetting POINTS_PER_BLOCK = setting("points_per_block", 10, 0, 100_000);
	/** Puissance pour le garder levé. */
	public static final IntSetting IDLE_KW = setting("idle_kw", 20, 0, 1_000_000);
	public static final IntSetting IDLE_WATTS_PER_BLOCK = setting("idle_watts_per_block", 400, 0, 1_000_000);
	/** Puissance pendant la charge. */
	public static final IntSetting CHARGE_KW = setting("charge_kw", 300, 0, 1_000_000);
	public static final IntSetting CHARGE_WATTS_PER_BLOCK = setting("charge_watts_per_block", 1_000, 0, 1_000_000);
	/** Durée d'une charge complète, courant plein. */
	public static final IntSetting CHARGE_SECONDS = setting("charge_seconds", 60, 1, 3_600);

	public static final List<IntSetting> ALL = List.of(POINTS, POINTS_PER_BLOCK, IDLE_KW, IDLE_WATTS_PER_BLOCK, CHARGE_KW, CHARGE_WATTS_PER_BLOCK,
		CHARGE_SECONDS);

	/** Au-delà, la taille relue d'une sauvegarde n'est pas crédible. */
	static final int MAX_BLOCKS = 10_000_000;

	private ShieldSettings() {
	}

	private static IntSetting setting(String name, int defaultValue, int min, int max) {
		return new IntSetting("shield." + name, defaultValue, min, max, "config.spacecraft.shield." + name);
	}

	/** Réserve pleine d'un vaisseau de {@code blocks} blocs. */
	static double capacity(int blocks) {
		return POINTS.get() + (double) POINTS_PER_BLOCK.get() * blocks;
	}

	/** Puissance (MW) d'un bouclier plein sur un vaisseau de {@code blocks} blocs. */
	static double idleMw(int blocks) {
		return IDLE_KW.get() / 1_000.0 + IDLE_WATTS_PER_BLOCK.get() / 1_000_000.0 * blocks;
	}

	/** Puissance (MW) d'un bouclier qui se charge sur un vaisseau de {@code blocks} blocs. */
	static double chargeMw(int blocks) {
		return CHARGE_KW.get() / 1_000.0 + CHARGE_WATTS_PER_BLOCK.get() / 1_000_000.0 * blocks;
	}
}
