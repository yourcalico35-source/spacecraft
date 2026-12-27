package com.spacecraft.combat;

import com.spacecraft.access.AccessRules;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Règles des dégâts des armes (P9_DESIGN §8.1), appliquées à chaque impact :
 * <ul>
 *   <li><b>Blocs de vaisseau</b> : réglage {@link WeaponSettings#damageShips} ; jamais la construction du tireur ; pas un
 *       vaisseau d'un propriétaire allié (même joueur, même équipe) sans {@link WeaponSettings#friendlyFire} (on n'abîme pas un
 *       allié par erreur) ; enfin les protections du monde à la position monde du bloc (zone du point d'apparition, mods de
 *       protection) avec l'agent du tireur. La protection par propriétaire ({@code ShipOwnership}) ne protège plus contre la
 *       destruction (retour du joueur du 2026-10-21, docs/OWNERSHIP.md : casser oui, fouiller non) : le vaisseau d'un
 *       non-allié est abîmé comme une station (sauf règle de jeu {@code spacecraft:break_others_property} fausse : alors, comme
 *       avant, seulement par un opérateur ; {@code AccessRules#BREAK_OTHERS_PROPERTY}). Blocs vanilla à bord : mêmes règles, plus la règle de jeu
 *       {@code spacecraft:weapon_block_damage} ({@link #mayDamageVanillaShipBlock}).</li>
 *   <li><b>Blocs du monde</b> (stations et terrain) : {@link WeaponSettings#damageShips} pour les blocs du mod ; jamais la
 *       grille statique du tireur ; ensuite seulement les protections
 *       du monde à leur position, avec l'agent du tireur (zones protégées, mods de protection par
 *       {@code PlayerBlockBreakEvents.BEFORE}, mode aventure, point d'apparition, bordure) ; bloc vanilla : règle de jeu
 *       {@code spacecraft:weapon_block_damage} en plus ({@link #mayDamageVanillaWorldBlock}). Pas de règle d'alliance pour un bloc
 *       du monde (retour du joueur du 2026-10-21) : seuls les blocs à block entity gardent leur poseur, si bien qu'appliquée bloc
 *       par bloc elle épargnait le réacteur ou la batterie d'un joueur et pas l'armure, la fenêtre ou le convoyeur voisins.</li>
 *   <li><b>Joueurs</b> : {@link WeaponSettings#damagePlayers} et la règle de jeu {@code pvp} ({@code ServerLevel#isPvpAllowed}) ;
 *       l'équipage du tireur est épargné sans tir ami. <b>Monstres</b> ({@link Enemy}) : toujours. <b>Autres entités
 *       vivantes</b> (animaux, villageois, présentoirs) : sur un serveur multijoueur seulement avec
 *       {@link WeaponSettings#damagePassiveEntities}, et partout si les protections du monde à leur position le permettent
 *       (revue finale, I5). Jamais les passagers des vaisseaux du tireur.</li>
 *   <li><b>Tireur sans propriétaire</b> ni joueur à la gâchette, sur un serveur multijoueur : rien ({@link #accountable}).</li>
 *   <li><b>Armes coupées sur un serveur multijoueur</b> ({@link #sparesOthers}, audit de la 0.3.0, fiche 53) : ce qui n'est pas une arme
 *       mais passe par ces règles (chocs, éperonnages, flammes, blocs volatils) n'abîme plus le vaisseau ni la base d'un joueur qui
 *       n'est pas un allié du responsable ({@link #sparesProperty}, {@link #mayDamageStation}), sauf si c'est un opérateur, et ne blesse
 *       ni ne repousse plus un joueur hors de son équipage ({@link #sparesPlayer}), même PvP permis.</li>
 * </ul>
 * Les blocs vanilla (monde et vaisseaux) encaissent les balles et les missiles selon leur dureté ({@link VanillaBlockDamage}) ;
 * {@link WeaponSettings#damageTerrain} ajoute l'explosion vanilla d'un missile (interaction {@code TNT}) à ces dégâts.
 */
public final class WeaponRules {
	private WeaponRules() {
	}

	/**
	 * Le tireur peut-il abîmer quoi que ce soit ? Revue finale (I4) : sur un serveur multijoueur, un tireur sans propriétaire
	 * ni joueur à la gâchette n'endommage rien (son agent serait le faux joueur par défaut de Fabric). Exception : le responsable
	 * naturel d'un réacteur qui saute ({@link Shooter#natural(ServerLevel)}), tenu de répondre. Son agent est ce même faux joueur par
	 * défaut : il n'a que les droits que les mods de protection donnent à ce faux joueur, refusés par défaut dans les mods courants ;
	 * une configuration qui autorise tous les faux joueurs lui donne tous les droits.
	 */
	public static boolean accountable(ServerLevel level, Shooter shooter) {
		return shooter.natural() || shooter.owner() != null || shooter.player() != null || !GridAgent.ownerRequired(level.getServer());
	}

	/**
	 * Les autres joueurs et leurs biens sont-ils épargnés parce que les armes sont coupées ({@link WeaponSettings#active}) ? Multijoueur
	 * seulement ({@link GridAgent#ownerRequired}) : en solo, rien ne change.
	 */
	public static boolean sparesOthers(ServerLevel level) {
		return GridAgent.ownerRequired(level.getServer()) && !WeaponSettings.active(level.getServer());
	}

	/**
	 * Armes coupées ({@link #sparesOthers}) : le joueur {@code player} est-il épargné, dégâts et recul, par ce dont {@code shooter} répond ?
	 * Oui s'il n'est pas de l'équipage du responsable et de chacun de ses éperonneurs ({@link Shooter#isCrew}, {@link Shooter#guards} : un
	 * ricochet ou un remorquage ne contourne pas la règle), même PvP permis, même face à un opérateur. Un responsable sans propriétaire ni
	 * joueur ({@link #answersForEntities}) garde la règle vanilla. Ne dit rien de ce que le joueur se fait lui-même : sa vitesse propre
	 * reste jugée par l'appelant ({@code PlayerImpacts}, {@code CrashInjuries}).
	 */
	public static boolean sparesPlayer(ServerLevel level, Shooter shooter, Player player) {
		return sparesOthers(level) && answersForEntities(shooter) && !shooter.isCrew(player);
	}

	/**
	 * Armes coupées ({@link #sparesOthers}) : le bien de {@code owner} (vaisseau, base) est-il épargné par les dégâts dont
	 * {@code shooter} répond ? Oui s'il a un propriétaire dont le responsable, ou l'un de ses éperonneurs ({@link Shooter#guards}),
	 * n'est ni un allié ni un opérateur. Le responsable est le joueur aux commandes, sinon le propriétaire du vaisseau ; un
	 * responsable naturel sans propriétaire n'est l'allié de personne.
	 */
	public static boolean sparesProperty(ServerLevel level, Shooter shooter, @Nullable UUID owner, @Nullable String ownerName) {
		if (owner == null || !sparesOthers(level)) {
			return false;
		}
		if (!answersTo(level, shooter, owner, ownerName)) {
			return true;
		}
		for (Shooter guard : shooter.guards()) {
			if (!answersTo(level, guard, owner, ownerName)) {
				return true;
			}
		}
		return false;
	}

	private static boolean answersTo(ServerLevel level, Shooter shooter, UUID owner, @Nullable String ownerName) {
		boolean allied = shooter.player() == null ? shooter.alliedWith(level, owner, ownerName)
			: Crew.sameCrew(level, shooter.player(), shooter.player().equals(shooter.owner()) ? shooter.ownerName() : null, owner, ownerName);
		return allied || ShipOwnership.isOperator(shooter.agent(level));
	}

	/**
	 * Bloc constructible du monde {@code pos} : armes coupées, la base d'un autre joueur est épargnée ({@link #sparesProperty}). À qui
	 * est le bloc : à son poseur s'il en garde un (bloc fonctionnel), sinon (armure, fenêtre, convoyeur) à chacun de ceux qui ont posé un
	 * bloc fonctionnel de sa grille ({@link StaticGridBases#buildersOf}) : un seul à protéger suffit. Une construction sans aucun bloc
	 * fonctionnel n'est à personne : elle garde les dégâts habituels, comme le terrain. Ne dit rien des autres règles (responsable,
	 * protections du monde).
	 */
	public static boolean mayDamageStation(ServerLevel level, Shooter shooter, BlockPos pos) {
		if (!sparesOthers(level)) {
			return true;
		}
		for (StaticGridBases.Builder builder : StaticGridBases.buildersOf(level, pos)) {
			if (sparesProperty(level, shooter, builder.id(), builder.name())) {
				return false;
			}
		}
		return true;
	}

	/** Règles propres au vaisseau visé (sans les protections du monde, propres à chaque bloc). */
	public static boolean mayDamageShip(ServerLevel level, Shooter shooter, ShipEntity ship) {
		return mayDamageShip(level, shooter, shooter, ship);
	}

	/**
	 * Comme {@link #mayDamageShip(ServerLevel, Shooter, ShipEntity)} ; {@code liable} : responsable au sens de {@link #sparesProperty},
	 * quand ce n'est pas le tireur (explosion sans auteur d'un bloc volatil : le propriétaire de ce bloc ; suites lointaines d'un
	 * éperonnage : celui qui conduit le vaisseau éperonné, {@code GridDamage}).
	 */
	public static boolean mayDamageShip(ServerLevel level, Shooter shooter, Shooter liable, ShipEntity ship) {
		return !shooter.excludes(ship) && mayDamageShipOfAnyConstruct(level, shooter, liable, ship);
	}

	/**
	 * {@link #mayDamageShip} sans épargner la construction du tireur ({@link Shooter#excludes}) : flammes de propulseur
	 * ({@link ThrusterRules}), dont seul le vaisseau porteur est « soi » ; membres d'un groupe amarré qui s'écrase, conduit par un
	 * non-allié ({@code GridDamage}, audit 4.H3). Un vaisseau amarré au porteur, ou à la même station, reste soumis à toutes les
	 * autres règles (responsabilité, alliance et tir ami, propriété des autres) : l'amarrage n'ouvre aucun droit.
	 */
	public static boolean mayDamageShipOfAnyConstruct(ServerLevel level, Shooter shooter, ShipEntity ship) {
		return mayDamageShipOfAnyConstruct(level, shooter, shooter, ship);
	}

	private static boolean mayDamageShipOfAnyConstruct(ServerLevel level, Shooter shooter, Shooter liable, ShipEntity ship) {
		if (!WeaponSettings.damageShips || ship.isRemoved() || !accountable(level, shooter)) {
			return false;
		}
		UUID owner = ship.owner();
		if (owner == null) {
			return true;
		}
		if (sparesProperty(level, liable, owner, ship.ownerName())) {
			return false;
		}
		// Un allié (même joueur, même équipe) n'est abîmé qu'avec le tir ami ; tout autre vaisseau l'est, protégé ou non
		// (docs/OWNERSHIP.md : la propriété garde l'accès au contenu, pas la coque).
		if (shooter.alliedWith(level, owner, ship.ownerName())) {
			return WeaponSettings.friendlyFire;
		}
		// Serveur coopératif (règle spacecraft:break_others_property fausse) : comme avant, seul un opérateur abîme le vaisseau
		// protégé d'un autre.
		if (!AccessRules.breakingOthersAllowed(level) && ShipOwnership.protectionActive(level.getServer())) {
			return ShipOwnership.isOperator(shooter.agent(level));
		}
		return true;
	}

	/** Bloc {@code local} du vaisseau {@code ship} : règles du vaisseau et protections du monde à sa position monde. */
	public static boolean mayDamageShipBlock(ServerLevel level, Shooter shooter, ShipEntity ship, BlockPos local) {
		return mayDamageShip(level, shooter, ship) && shooter.mayBreakAt(level, ShipProtection.worldPos(ship, local));
	}

	/**
	 * Bloc constructible du monde {@code pos} (grille statique {@code grid}, ou aucune) : jamais la grille du tireur ; protections
	 * du monde. Le poseur du bloc n'est pas consulté (voir l'en-tête : la règle d'alliance, bloc par bloc, épargnait les blocs
	 * fonctionnels et pas les armures).
	 */
	public static boolean mayDamageWorldBlock(ServerLevel level, Shooter shooter, BlockPos pos, @Nullable BlockGrid grid) {
		return !shooter.ownsGrid(grid) && mayDamageWorldBlockOfAnyConstruct(level, shooter, pos);
	}

	/**
	 * {@link #mayDamageWorldBlock} sans épargner la grille statique de la construction du tireur ({@link Shooter#ownsGrid}) : flammes
	 * de propulseur ({@link ThrusterRules}) ; la station où le porteur est amarré est un tiers comme une autre.
	 */
	static boolean mayDamageWorldBlockOfAnyConstruct(ServerLevel level, Shooter shooter, BlockPos pos) {
		if (!WeaponSettings.damageShips || !accountable(level, shooter)) {
			return false;
		}
		return mayDamageStation(level, shooter, pos) && shooter.mayBreakAt(level, pos);
	}

	/**
	 * Bloc vanilla du monde {@code pos} (terrain, constructions vanilla) : règle de jeu {@code spacecraft:weapon_block_damage},
	 * tireur tenu de répondre de ses actes, protections du monde à cette position.
	 */
	public static boolean mayDamageVanillaWorldBlock(ServerLevel level, Shooter shooter, BlockPos pos) {
		return VanillaBlockDamage.enabled(level) && accountable(level, shooter) && shooter.mayBreakAt(level, pos);
	}

	/** Bloc vanilla {@code local} du vaisseau {@code ship} : règle de jeu, puis les règles d'un bloc de vaisseau. */
	public static boolean mayDamageVanillaShipBlock(ServerLevel level, Shooter shooter, ShipEntity ship, BlockPos local) {
		return VanillaBlockDamage.enabled(level) && mayDamageShipBlock(level, shooter, ship, local);
	}

	/**
	 * Le tireur répond-il des entités que touchent ses dégâts physiques ({@link #mayHurtPhysically}) : a-t-il un propriétaire ou un
	 * joueur, ou des gardes ({@link Shooter#restrictedBy} : vaisseau sans propriétaire éperonné par un joueur ; une garde répond
	 * toujours, {@code GridDamage} ne transmet que celles-là) ? Sinon (responsable naturel, construction sans propriétaire ni pilote),
	 * la règle vanilla : tout ce qui est touché est blessé.
	 */
	public static boolean answersForEntities(Shooter shooter) {
		return shooter.owner() != null || shooter.player() != null || !shooter.guards().isEmpty();
	}

	/**
	 * Dégâts physiques, qui ne sont pas une arme (audit de sécurité du 2026-12-05, 4.C1, 4.H3, 4.H4) : explosion d'un réservoir ou
	 * d'un réacteur, coque en mouvement, choc d'un vaisseau. Tireur qui ne répond pas des entités ({@link #answersForEntities}) :
	 * tout est blessé, comme une explosion vanilla. Sinon, les règles des armes ({@link #mayHurt}), sauf pour soi :
	 * <ul>
	 *   <li><b>Joueurs</b> : l'équipage du responsable (lui-même, le propriétaire, ses coéquipiers) l'est toujours, sans tir ami ni
	 *       règle {@code pvp} : c'est un accident (le solo ne change pas) ; un autre joueur seulement avec
	 *       {@link WeaponSettings#damagePlayers} et la règle {@code pvp}, et jamais quand les armes sont coupées ({@link #sparesPlayer}).
	 *       Les passagers de sa construction ne sont pas épargnés.</li>
	 *   <li><b>Monstres</b> : toujours.</li>
	 *   <li><b>Autres entités vivantes</b> : règle {@link WeaponSettings#damagePassiveEntities} sur un serveur multijoueur, puis
	 *       protections du monde à leur position ; <b>entités non vivantes</b> (cadres, wagonnets, bateaux…) : protections du monde
	 *       seules.</li>
	 * </ul>
	 * Les dégâts aux blocs ne passent pas par ici ; l'attaquant ({@link Shooter#attacker} : le déclencheur connecté seulement) est
	 * passé à vanilla quand il y en a un, qui ajoute ses propres règles.
	 */
	public static boolean mayHurtPhysically(ServerLevel level, Shooter shooter, Entity entity) {
		if (!answersForEntities(shooter)) {
			return true;
		}
		if (entity instanceof Player player) {
			return shooter.isCrew(player) || !sparesOthers(level) && WeaponSettings.damagePlayers && level.isPvpAllowed();
		}
		if (entity instanceof Enemy) {
			return true;
		}
		if (entity instanceof LivingEntity && !WeaponSettings.damagePassiveEntities && GridAgent.ownerRequired(level.getServer())) {
			return false;
		}
		return shooter.mayBreakAt(level, entity.blockPosition());
	}

	/** L'entité {@code entity} peut-elle être blessée par ce tireur (arme, flamme, éperonnage) ? */
	public static boolean mayHurt(ServerLevel level, Shooter shooter, Entity entity) {
		if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isSpectator() || shooter.carries(entity)
			|| !accountable(level, shooter)) {
			return false;
		}
		if (entity instanceof Player player) {
			if (!WeaponSettings.damagePlayers || !level.isPvpAllowed() || sparesPlayer(level, shooter, player)) {
				return false;
			}
			return WeaponSettings.friendlyFire || !shooter.isCrew(player);
		}
		if (entity instanceof Enemy) {
			return true;
		}
		// Revue finale (I5) : animaux, villageois, présentoirs… — règle du serveur (multijoueur), puis protections du monde à la
		// position de l'entité (une ferme ou un village protégé le reste face aux armes).
		if (!WeaponSettings.damagePassiveEntities && GridAgent.ownerRequired(level.getServer())) {
			return false;
		}
		return shooter.mayBreakAt(level, entity.blockPosition());
	}
}
