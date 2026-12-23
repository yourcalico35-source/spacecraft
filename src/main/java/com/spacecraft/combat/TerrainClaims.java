package com.spacecraft.combat;

import com.spacecraft.SpaceCraft;
import com.spacecraft.grid.construction.GridDamage;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;

/**
 * Terrain et zones protégées (décision D1 du joueur, audit de sécurité du 2026-12-05, constat 4.M6). Le <b>terrain</b>, ce sont les
 * blocs du monde qui ne sont pas des blocs du mod (blocs vanilla et blocs simples des autres mods), abîmé par trois sources :
 * <ul>
 *   <li>les flammes des propulseurs ({@link ThrusterRules#mayBurnTerrain}, règle {@code spacecraft:thruster_damage}) ;</li>
 *   <li>les explosions des réservoirs d'hydrogène et des réacteurs ({@link BlastJobs}, règle {@code spacecraft:volatile_terrain_damage}) ;</li>
 *   <li>les cratères des crashs ({@code CollisionCraters}, règle {@code spacecraft:collision_terrain_damage}).</li>
 * </ul>
 * Par défaut, ces trois sources <b>ne consultent plus les mods de protection</b> (claims, {@code PlayerBlockBreakEvents.BEFORE})
 * pour le terrain : comme une TNT vanilla qu'aucun mod n'arrête, elles creusent partout, zones revendiquées comprises. Restent les
 * protections vanilla de l'agent du responsable ({@link GridDamage#vanillaWorldDamageAllowed} : bordure du monde, zone protégée du
 * point d'apparition, mode aventure), ainsi que le responsable tenu de répondre de ses actes ({@link WeaponRules#accountable}),
 * vérifié par chaque source. <b>Conséquence acceptée par le joueur</b> : on peut abîmer le terrain d'une base protégée, par exemple
 * en y faisant exploser un réacteur, en y brûlant le sol aux propulseurs ou en y écrasant un vaisseau.
 *
 * <p>La règle de jeu {@link #RULE} ({@code spacecraft:claims_protect_terrain}, fausse par défaut) rétablit la consultation des
 * protections pour ces trois sources : le terrain n'est alors abîmé que là où l'agent du responsable pourrait casser
 * ({@link Shooter#mayBreakAt}). Elle se change par {@code /gamerule spacecraft:claims_protect_terrain true}, comme les trois règles
 * de ces sources, dont les valeurs par défaut ne changent pas.
 *
 * <p>D1 ne touche qu'au terrain : les blocs du mod posés dans le monde (stations), les blocs de vaisseau, les joueurs et les autres
 * entités gardent toutes leurs protections. Les armes (balles, missiles) ne sont pas concernées : leurs dégâts au terrain consultent
 * toujours les protections. Thread du serveur.
 */
public final class TerrainClaims {
	/**
	 * Règle de jeu : les protections du monde (mods de protection, mode aventure de l'agent) gardent le terrain des flammes, des
	 * explosions des volatils et des cratères (faux par défaut, D1). Identifiant {@code spacecraft:claims_protect_terrain}.
	 */
	public static final GameRule<Boolean> RULE = GameRuleBuilder.forBoolean(false).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("claims_protect_terrain"));

	private TerrainClaims() {
	}

	/** Charge la classe à l'initialisation du mod (enregistrement de la règle de jeu). */
	public static void initialize() {
	}

	/** La règle de jeu {@link #RULE} est-elle vraie dans ce niveau (à lire une fois par explosion, par cratère ou par coup) ? */
	public static boolean claimsProtect(ServerLevel level) {
		return level.getGameRules().get(RULE);
	}

	/**
	 * Le bloc de terrain {@code pos} peut-il être abîmé au nom de {@code shooter} par une flamme, une explosion de volatil ou un
	 * cratère ? {@code claims} : valeur de {@link #claimsProtect} lue par l'appelant. Vrai : protections du monde à la position avec
	 * l'agent du responsable ({@link Shooter#mayBreakAt}, mods de protection compris) ; faux (défaut) : protections vanilla seules
	 * de cet agent ({@link GridDamage#vanillaWorldDamageAllowed}). Le responsable tenu de répondre de ses actes est vérifié par
	 * l'appelant.
	 */
	public static boolean mayDamage(ServerLevel level, Shooter shooter, BlockPos pos, boolean claims) {
		return claims ? shooter.mayBreakAt(level, pos) : GridDamage.vanillaWorldDamageAllowed(level, shooter.agent(level), pos);
	}
}
