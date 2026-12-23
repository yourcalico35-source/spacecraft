package com.spacecraft.combat;

import com.spacecraft.config.IntSetting;
import java.util.List;

/**
 * Réglages serveur de la famille « blocs vanilla » ({@code /spacecraft config}, {@link com.spacecraft.config.ServerSettings}) : dégâts
 * des armes et des chocs aux blocs qui ne sont pas des blocs constructibles du mod ({@link VanillaBlockDamage}). Valent aussi en solo.
 * <ul>
 *   <li>{@link #SHIP_MAX_POINTS} : plafond de résistance d'un bloc vanilla <b>à bord d'un vaisseau</b> (points d'arme), sous l'armure
 *       légère (200) : à 180, une planche, de la pierre ou un bloc de fer embarqués cèdent à la 6e balle de gatling, l'armure légère à
 *       la 7e. Le plafond est de plus réduit par la masse du bloc ({@link VanillaResistance#shipPoints}). Les blocs du monde gardent
 *       leur résistance ({@link VanillaResistance#points}). Un changement vaut tout de suite, usure déjà présente comprise (elle est
 *       gardée en fraction de la résistance : les fissures ne reculent pas).</li>
 *   <li>{@link #WORLD_RECOVERY_SECONDS} : durée de la réparation d'un bloc vanilla <b>du monde</b>, de l'usure complète à zéro, après
 *       {@link WeaponSettings#blockRecoveryDelayTicks} ticks sans coup ; 0 : jamais. Les blocs embarqués ne se réparent jamais. Le
 *       temps compté est celui du jeu : il avance chunk déchargé, pas serveur éteint. Un changement vaut aussi pour l'usure déjà
 *       présente.</li>
 * </ul>
 */
public final class VanillaBlockSettings {
	public static final IntSetting SHIP_MAX_POINTS = new IntSetting("vanilla_blocks.ship_max_points", 180, 1, 10_000,
		"config.spacecraft.vanilla_blocks.ship_max_points");
	public static final IntSetting WORLD_RECOVERY_SECONDS = new IntSetting("vanilla_blocks.world_recovery_seconds", 3_600, 0, 604_800,
		"config.spacecraft.vanilla_blocks.world_recovery_seconds");

	public static final List<IntSetting> ALL = List.of(SHIP_MAX_POINTS, WORLD_RECOVERY_SECONDS);

	private VanillaBlockSettings() {
	}

	/** Durée de la réparation d'un bloc du monde (ticks), 0 : jamais. */
	public static long worldRecoveryTicks() {
		return WORLD_RECOVERY_SECONDS.get() * 20L;
	}
}
