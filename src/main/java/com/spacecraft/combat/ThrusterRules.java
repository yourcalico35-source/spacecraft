package com.spacecraft.combat;

import com.spacecraft.logic.Crew;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * Qui une flamme de propulseur peut abîmer (THRUSTER_DAMAGE_DESIGN §3.7, D11), le vaisseau porteur étant le tireur
 * ({@link Shooter#ofShip}, son pilote actuel). La règle de jeu {@link ThrusterFlames#RULE} est vérifiée en amont, une fois par niveau
 * et par tick ; ici, les règles propres à chaque cible.
 * <ul>
 *   <li><b>Soi</b> : le vaisseau porteur, lui seul, sans pilote ou piloté par son équipage ({@link #self} : le propriétaire ou un
 *       coéquipier) : la règle de jeu seule. La flamme d'un vaisseau sans propriétaire ni pilote brûle donc toujours le vaisseau
 *       lui-même ; jamais déduit de la propriété (un autre vaisseau du même joueur est un tiers). Un pilote hors de l'équipage
 *       (opérateur, ou protection inactive : depuis le 2026-12-05, les postes sont réservés à l'équipage, docs/OWNERSHIP.md §2.6 ;
 *       ou occupant sans droit gardé assis faute de place à bord, sans commandes, dont les amortisseurs peuvent encore allumer les
 *       propulseurs) : piloté par lui, le porteur est un tiers pour ses propres flammes (relecture finale), sans
 *       quoi il brûlerait par les flammes ce que ses armes ne peuvent pas abîmer (propriété des autres, zones protégées). Comme le
 *       pilote agit au nom du propriétaire ({@link Shooter#ofShip}), le porteur est alors un allié : épargné sauf tir ami.</li>
 *   <li><b>Tiers</b> : tout le reste, y compris la construction du porteur (relecture des lots B, bloquant 1) : vaisseaux amarrés au
 *       porteur, station où il est amarré (grille statique d'un connecteur du monde) et, par elle, les autres vaisseaux amarrés à la même
 *       station. Ils passent par les règles des armes sans l'exclusion de la construction
 *       ({@link WeaponRules#mayDamageShipOfAnyConstruct}, {@link WeaponRules#mayDamageWorldBlockOfAnyConstruct}) : tireur responsable,
 *       alliance et tir ami, {@code spacecraft:break_others_property}, biens d'autrui épargnés quand les armes sont coupées
 *       ({@link WeaponRules#sparesOthers}), protections du monde ({@link Shooter#mayBreakAt}) ; s'amarrer
 *       à une station publique ou revendiquée n'ouvre aucun droit. La règle {@code spacecraft:weapon_block_damage} ne compte pas pour les
 *       flammes.</li>
 *   <li><b>Terrain</b> (blocs vanilla du monde) : tireur tenu de répondre de ses actes ({@link WeaponRules#accountable}) ; D1
 *       ({@link TerrainClaims}, 2026-12-05) : zones revendiquées comprises, sauf règle {@code spacecraft:claims_protect_terrain}
 *       (alors protections du monde à la position, {@link Shooter#mayBreakAt}) ; {@code spacecraft:thruster_damage} remplace
 *       {@code spacecraft:weapon_block_damage}.</li>
 *   <li><b>Entités</b> ({@link #mayHurt}) : les vivantes par les règles des armes ; jamais les objets au sol (D2).</li>
 * </ul>
 * Les protections du monde ne sont demandées que pour une position dont le chunk est déjà chargé : leurs écouteurs
 * ({@code PlayerBlockBreakEvents.BEFORE}) lisent le bloc visé, ce qui chargerait le chunk sur le thread du serveur ; chunk absent : refus.
 */
public final class ThrusterRules {
	private ThrusterRules() {
	}

	/**
	 * Bloc local {@code local} du vaisseau {@code target}, touché par la flamme d'un propulseur de {@code carrier} : soi (le porteur
	 * lui-même, sans pilote ou piloté par son équipage : règle de jeu seule) ou tiers (règles des armes, construction comprise).
	 */
	public static boolean mayBurnShipBlock(ServerLevel level, Shooter shooter, ShipEntity carrier, ShipEntity target, BlockPos local) {
		if (target.isRemoved() || target.isUnreadable()) {
			return false;
		}
		if (target == carrier && self(level, shooter, carrier)) {
			return true;
		}
		BlockPos world = ShipProtection.worldPos(target, local);
		return loaded(level, world) && WeaponRules.mayDamageShipOfAnyConstruct(level, shooter, target) && shooter.mayBreakAt(level, world);
	}

	/**
	 * Bloc constructible du monde {@code pos} (station, grille statique ou aucune), chunk chargé par l'appelant : règles des armes, même
	 * si la station est celle où le porteur est amarré.
	 */
	public static boolean mayBurnStationBlock(ServerLevel level, Shooter shooter, BlockPos pos) {
		return WeaponRules.mayDamageWorldBlockOfAnyConstruct(level, shooter, pos);
	}

	/**
	 * Bloc vanilla du monde {@code pos} (terrain, constructions vanilla) : tireur responsable, puis D1 ({@link TerrainClaims}) : par
	 * défaut, protections vanilla de l'agent seules (bordure, point d'apparition, mode aventure), zones revendiquées comprises ;
	 * protections du monde à cette position, mods de protection compris, avec la règle {@code spacecraft:claims_protect_terrain}.
	 */
	public static boolean mayBurnTerrain(ServerLevel level, Shooter shooter, BlockPos pos) {
		return WeaponRules.accountable(level, shooter) && TerrainClaims.mayDamage(level, shooter, pos, TerrainClaims.claimsProtect(level));
	}

	/**
	 * Entité {@code entity} dans la flamme : vivante, par les règles des armes telles quelles ({@link WeaponRules#mayHurt} : vivante, non
	 * spectatrice, non transportée par la construction du tireur, tireur responsable, PvP, équipage épargné sauf tir ami, entités
	 * passives selon la règle du serveur et les protections du monde) ; rien d'autre : ni objets au sol (D2 : le contenu des
	 * conteneurs brûlés et la récupération des blocs du mod tombent dans la flamme, on ne les détruit pas), ni vaisseaux, véhicules,
	 * cadres ou orbes d'expérience.
	 */
	public static boolean mayHurt(ServerLevel level, Shooter shooter, Entity entity) {
		return entity instanceof LivingEntity && WeaponRules.mayHurt(level, shooter, entity);
	}

	/**
	 * Le porteur est-il « soi » pour le tireur de ses flammes : sans pilote, ou piloté par son équipage (le propriétaire lui-même, ou
	 * un coéquipier, {@link Crew#isCrew}) ? Un pilote hors ligne qui n'est pas le propriétaire ne compte pas pour l'équipage (son
	 * équipe ne se lit que connecté). Sans propriétaire, aucun pilote n'est de l'équipage.
	 */
	static boolean self(ServerLevel level, Shooter shooter, ShipEntity carrier) {
		UUID pilot = shooter.player();
		if (pilot == null) {
			return true;
		}
		UUID owner = carrier.owner();
		if (pilot.equals(owner)) {
			return true;
		}
		ServerPlayer online = level.getServer().getPlayerList().getPlayer(pilot);
		return online != null && Crew.isCrew(online, owner, carrier.ownerName(), level);
	}

	/** Le chunk de la position monde {@code pos} est-il déjà chargé ({@code getChunkNow}, jamais de chargement) ? */
	private static boolean loaded(ServerLevel level, BlockPos pos) {
		return level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ())) != null;
	}
}
