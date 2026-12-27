package com.spacecraft.combat;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.fabricmc.fabric.api.entity.FakePlayer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Tireur d'un projectile (P9_DESIGN §8.1, §8.3) : instantané pris au tir et porté par chaque balle ou missile, pour décider des
 * dégâts à l'impact, plusieurs ticks plus tard.
 * <ul>
 *   <li><b>Sa construction</b> (grille de l'arme et grilles reliées : connecteurs, articulations) n'est jamais touchée : ses
 *       vaisseaux sont traversés, les blocs de sa grille statique arrêtent le projectile sans dommage.</li>
 *   <li><b>Propriétaire</b> : celui de la grille ({@link GridOwners} : propriétaire du vaisseau, poseur du bloc dans le monde) ;
 *       <b>tireur</b> : le joueur qui a pressé la gâchette (pilote), s'il y en a un. L'équipage (même joueur ou même équipe
 *       vanilla que le propriétaire, ou le tireur lui-même) est épargné sans tir ami.</li>
 *   <li><b>Agent</b> ({@link #agent}) : le tireur s'il est connecté dans ce niveau, sinon le faux joueur du propriétaire
 *       ({@link GridAgent}) ; c'est lui que voient les protections (zone du point d'apparition, mods de protection).
 *       <b>Attaquant</b> des dégâts aux entités ({@link #attacker}) : le tireur connecté seulement (revue finale : pas de
 *       butin ni d'expérience de joueur pour une tourelle).</li>
 *   <li><b>Protections du monde</b> ({@link #mayBreakAt}) : réponse mise en cache 20 ticks par position (exacte même pour une
 *       zone qui ne couvre qu'une partie d'un chunk).</li>
 *   <li><b>Responsable naturel</b> ({@link #natural}) : explosion sans auteur joueur qui fait sauter un réacteur, meulage sans
 *       responsable ; tenu de répondre de ses actes, sans propriétaire ; agent = faux joueur par défaut de Fabric, qui n'a que les
 *       droits que les mods de protection donnent à ce faux joueur.</li>
 *   <li><b>Gardes</b> ({@link #restrictedBy}, audit de sécurité du 2026-12-05, 4.H3) : éperonneurs dont un vaisseau subit les
 *       suites, liste plate (l'origine d'abord) d'identités légères ({@link Identity}) ; ils restreignent les protections du monde
 *       et l'équipage, et l'origine est l'attaquant.</li>
 * </ul>
 * Thread du serveur ; un instantané est partagé par les projectiles d'une même arme pendant quelques ticks.
 */
public final class Shooter {
	/** Durée de vie d'une réponse des protections (ticks). */
	public static final int CLAIM_CACHE_TICKS = 20;

	private final @Nullable UUID owner;
	private final @Nullable String ownerName;
	private final String gridName;
	private final @Nullable UUID player;
	private final Set<UUID> ships;
	private final Set<BlockGrid> grids;
	private final long created;
	/** Position monde → (tick << 1) | permis. */
	private final Long2LongOpenHashMap claims = new Long2LongOpenHashMap();
	/**
	 * Faux joueur du propriétaire ({@link GridAgent#fakePlayer}) et son niveau, retrouvé une fois par instantané : le nom de grille
	 * nettoyé, le profil et la recherche dans la table de Fabric coûtaient environ 5 µs à chaque réponse des protections à calculer.
	 */
	private @Nullable ServerPlayer fakeAgent;
	private @Nullable ServerLevel fakeAgentLevel;
	/** Responsable naturel ({@link #natural}). */
	private boolean natural;
	/**
	 * Gardes ({@link #restrictedBy}, audit 4.H3) : éperonneurs dont ce tireur subit les suites, l'origine d'abord ; tireurs simples
	 * (sans construction résolue ni garde), vide sans éperonnage.
	 */
	private List<Shooter> guards = List.of();

	/**
	 * Identité légère d'un tireur (audit 4.H3) : propriétaire, nom de grille, joueur et vaisseaux de sa construction, sans grille ni
	 * agent. Gardée par les suites d'un éperonnage ({@code GridDamage}) sans retenir d'entité ; {@link #of(Identity, long)} en refait
	 * un tireur à la demande.
	 */
	public record Identity(@Nullable UUID owner, @Nullable String ownerName, String gridName, @Nullable UUID player, Set<UUID> ships) {
		/** Même responsable : même propriétaire et même joueur (les vaisseaux et le nom de grille peuvent différer). */
		public boolean sameAs(Identity other) {
			return Objects.equals(owner, other.owner) && Objects.equals(player, other.player);
		}
	}

	private Shooter(@Nullable UUID owner, @Nullable String ownerName, String gridName, @Nullable UUID player, Set<UUID> ships, Set<BlockGrid> grids,
		long created) {
		this.owner = owner;
		this.ownerName = ownerName;
		this.gridName = gridName;
		this.player = player;
		this.ships = ships;
		this.grids = grids;
		this.created = created;
	}

	/** Tireur de l'arme {@code weapon} de la grille {@code context} ; {@code player} : celui qui a pressé la gâchette, ou null. */
	public static Shooter of(GridContext context, SEBlockEntity weapon, @Nullable ServerPlayer player) {
		Set<UUID> ships = new HashSet<>();
		Set<BlockGrid> grids = Collections.newSetFromMap(new IdentityHashMap<>());
		Construct construct = ConstructResolver.resolve(context);
		for (Construct.Member member : construct.members()) {
			grids.add(member.grid());
			if (member.context().ship().orElse(null) instanceof ShipEntity ship) {
				ships.add(ship.getUUID());
			}
		}
		return new Shooter(GridOwners.ownerOf(context, weapon), GridOwners.ownerNameOf(context, weapon), GridOwners.gridName(context),
			player == null ? null : player.getUUID(), Set.copyOf(ships), grids, context.level().getGameTime());
	}

	/**
	 * Responsable des dégâts d'un vaisseau qui s'écrase ou éperonne (COLLISION_DAMAGE.md §2.10) : son propriétaire, le joueur
	 * responsable {@code player} (pilote, sinon propriétaire connecté) et toute sa construction (vaisseaux et grilles amarrés),
	 * jamais touchée par ses propres règles.
	 */
	public static Shooter ofShip(ShipEntity ship, @Nullable ServerPlayer player) {
		return ofShipLedBy(ship, player == null ? null : player.getUUID());
	}

	/** Comme {@link #ofShip}, d'un joueur qui n'est peut-être plus connecté. */
	public static Shooter ofShipLedBy(ShipEntity ship, @Nullable UUID player) {
		Set<UUID> ships = new HashSet<>();
		Set<BlockGrid> grids = Collections.newSetFromMap(new IdentityHashMap<>());
		ships.add(ship.getUUID());
		GridContext context = ship.gridContext();
		String gridName = "";
		if (context != null) {
			for (Construct.Member member : ConstructResolver.resolve(context).members()) {
				grids.add(member.grid());
				if (member.context().ship().orElse(null) instanceof ShipEntity memberShip) {
					ships.add(memberShip.getUUID());
				}
			}
			gridName = GridOwners.gridName(context);
		}
		return new Shooter(ship.owner(), ship.ownerName(), gridName, player, Set.copyOf(ships), grids,
			ship.level().getGameTime());
	}

	/**
	 * Responsable d'un outil à main (meuleuse) : le joueur, propriétaire et tireur à la fois, sans construction (rien n'est épargné à
	 * ce titre). Agent des protections : le joueur lui-même tant qu'il est connecté.
	 */
	public static Shooter ofPlayer(ServerPlayer player) {
		return new Shooter(player.getUUID(), player.getName().getString(), "", player.getUUID(), Set.of(), Set.of(), player.level().getGameTime());
	}

	/**
	 * Responsable « naturel » d'un réacteur qui saute sans auteur joueur (docs/REACTOR_EXPLOSION_DESIGN.md §D) : explosion vanilla
	 * dont la source indirecte n'est pas un joueur (TNT de distributeur, creeper, cristal, lit, ancre…), meulage sans responsable.
	 * Tenu de répondre de ses actes ({@link WeaponRules#accountable} : l'explosion a lieu), sans propriétaire ni construction (rien
	 * n'est épargné à ce titre ; en coopératif, aucune exception « même propriétaire » : les vaisseaux protégés restent protégés),
	 * et son agent des protections est le faux joueur par défaut de Fabric ({@link FakePlayer#get(ServerLevel)}, UUID
	 * {@code FakePlayer.DEFAULT_UUID}, le même que l'agent d'une grille sans propriétaire). Il n'a que les droits que les mods de
	 * protection donnent à ce faux joueur, refusés par défaut dans les mods courants : une zone que {@code PlayerBlockBreakEvents.BEFORE}
	 * lui refuse garde son terrain et ses stations. Une configuration qui autorise tous les faux joueurs lui donne tous les droits.
	 * Son mode de jeu est celui du serveur par défaut : en Aventure, il ne casse rien, comme les agents de propriétaire.
	 */
	public static Shooter natural(ServerLevel level) {
		Shooter shooter = new Shooter(null, null, "", null, Set.of(), Set.of(), level.getGameTime());
		shooter.natural = true;
		return shooter;
	}

	/** Tireur sans construction ni propriétaire (tests, missile isolé). */
	public static Shooter anonymous() {
		return new Shooter(null, null, "", null, Set.of(), Set.of(), 0L);
	}

	/** Tireur simple refait d'une identité ({@link Identity}) : sans grille de construction ni garde. */
	public static Shooter of(Identity identity, long created) {
		return new Shooter(identity.owner(), identity.ownerName(), identity.gridName(), identity.player(), identity.ships(), Set.of(), created);
	}

	/**
	 * Filtre des entités d'une explosion de bloc volatil sans responsable qui en réponde (audit 4.C1 : déclencheur naturel, TNT de
	 * distributeur, creeper, épave sans propriétaire) : le propriétaire {@code owner} du bloc qui saute (propriétaire du vaisseau
	 * porteur, poseur du bloc de station). Il ne fait que restreindre : agent naturel (faux joueur par défaut de Fabric), aucun
	 * attaquant, aucun droit sur les blocs ; son équipage reste blessé par son propre réacteur. Ne sert qu'à
	 * {@link WeaponRules#mayHurtPhysically}.
	 */
	public static Shooter naturalOwnedBy(ServerLevel level, UUID owner, @Nullable String ownerName) {
		Shooter shooter = new Shooter(owner, ownerName, "", null, Set.of(), Set.of(), level.getGameTime());
		shooter.natural = true;
		return shooter;
	}

	/** Identité légère de ce tireur, sans ses gardes. */
	public Identity identity() {
		return new Identity(owner, ownerName, gridName, player, ships);
	}

	/**
	 * Identités dont ce tireur répond, l'origine d'abord : ses gardes, puis lui-même. Un éperonnage les transmet au vaisseau
	 * éperonné ({@code GridDamage}), à plat : une file de vaisseaux en chaîne ne s'empile pas.
	 */
	public List<Identity> chain() {
		List<Identity> chain = new ArrayList<>(guards.size() + 1);
		for (Shooter guard : guards) {
			chain.add(guard.identity());
		}
		chain.add(identity());
		return chain;
	}

	/**
	 * Ce tireur restreint par les éperonneurs {@code identities} (audit de sécurité du 2026-12-05, 4.H3 ; l'origine d'abord) :
	 * vaisseau éperonné qui répond des suites de l'éperonnage (chocs, souffles, cratères). Même identité (propriétaire, joueur,
	 * construction épargnée, alliances, agent, tenu de répondre), mais les protections du monde ({@link #mayBreakAt}) et l'équipage
	 * ({@link #isCrew}) exigent lui et chacun d'eux, et l'attaquant ({@link #attacker}) est le déclencheur de l'origine :
	 * l'éperonneur ne fait rien faire à sa victime que l'un d'eux n'aurait pas le droit de faire, et la victime ne gagne aucun droit
	 * de son éperonneur. Liste plate, sans doublon (même propriétaire et même joueur : vaisseaux réunis), ajoutée aux gardes déjà
	 * présentes.
	 */
	public Shooter restrictedBy(List<Identity> identities) {
		List<Identity> merged = new ArrayList<>();
		for (Shooter guard : guards) {
			merge(merged, guard.identity());
		}
		for (Identity identity : identities) {
			merge(merged, identity);
		}
		Shooter restricted = new Shooter(owner, ownerName, gridName, player, ships, grids, created);
		restricted.natural = natural;
		List<Shooter> rebuilt = new ArrayList<>(merged.size());
		for (Identity identity : merged) {
			rebuilt.add(of(identity, created));
		}
		restricted.guards = List.copyOf(rebuilt);
		return restricted;
	}

	private static void merge(List<Identity> into, Identity identity) {
		for (int i = 0; i < into.size(); i++) {
			Identity known = into.get(i);
			if (known.sameAs(identity)) {
				if (!known.ships().containsAll(identity.ships())) {
					Set<UUID> ships = new HashSet<>(known.ships());
					ships.addAll(identity.ships());
					into.set(i, new Identity(known.owner(), known.ownerName(), known.gridName(), known.player(), Set.copyOf(ships)));
				}
				return;
			}
		}
		into.add(identity);
	}

	/** Gardes ({@link #restrictedBy}), l'origine d'abord ; vide sans éperonnage. */
	public List<Shooter> guards() {
		return guards;
	}

	public @Nullable UUID owner() {
		return owner;
	}

	/** Responsable naturel ({@link #natural(ServerLevel)}) ? */
	public boolean natural() {
		return natural;
	}

	public @Nullable String ownerName() {
		return ownerName;
	}

	public @Nullable UUID player() {
		return player;
	}

	/** Tick de l'instantané. */
	public long created() {
		return created;
	}

	/** Vaisseau de la construction du tireur (jamais touché). */
	public boolean excludes(ShipEntity ship) {
		return ships.contains(ship.getUUID());
	}

	public boolean excludesShip(UUID ship) {
		return ships.contains(ship);
	}

	/** Grille (statique ou vaisseau) de la construction du tireur. */
	public boolean ownsGrid(@Nullable BlockGrid grid) {
		return grid != null && grids.contains(grid);
	}

	/**
	 * Entité de la construction du tireur : passager d'un de ses vaisseaux (pilote, passagers) ; jamais touchée.
	 */
	public boolean carries(Entity entity) {
		return entity.getVehicle() instanceof ShipEntity ship && excludes(ship);
	}

	/**
	 * Agent des protections : le tireur connecté dans ce niveau, sinon le faux joueur du propriétaire ; pour un responsable naturel,
	 * le faux joueur par défaut de Fabric.
	 */
	public ServerPlayer agent(ServerLevel level) {
		ServerPlayer online = trigger(level);
		if (online != null) {
			return online;
		}
		if (natural) {
			return FakePlayer.get(level);
		}
		if (fakeAgent == null || fakeAgentLevel != level) {
			fakeAgent = GridAgent.fakePlayer(level, owner, gridName);
			fakeAgentLevel = level;
		}
		return fakeAgent;
	}

	/**
	 * Attaquant des dégâts aux entités : le tireur connecté dans ce niveau, ou personne. Revue finale (I5) : jamais le faux
	 * joueur du propriétaire, pour qu'une mise à mort par une tourelle ou une arme sans pilote ne donne ni butin ni expérience
	 * « tué par un joueur » ; audit de sécurité du 2026-12-05 : jamais le propriétaire connecté non plus (avec la règle {@code pvp}
	 * fausse, vanilla refuse tout coup dont l'attaquant est un joueur, même contre lui-même : le propriétaire et son équipe
	 * deviendraient insensibles à leurs propres réservoirs). Tireur restreint ({@link #restrictedBy}) : le déclencheur de l'origine,
	 * l'éperonneur.
	 */
	public @Nullable ServerPlayer attacker(ServerLevel level) {
		return guards.isEmpty() ? trigger(level) : guards.get(0).trigger(level);
	}

	/** Le joueur de ce tireur ({@link #player}), connecté dans ce niveau et vivant, ou personne. */
	private @Nullable ServerPlayer trigger(ServerLevel level) {
		if (player != null && level.getServer().getPlayerList().getPlayer(player) instanceof ServerPlayer online && online.level() == level
			&& online.isAlive()) {
			return online;
		}
		return null;
	}

	/**
	 * Le joueur {@code target} est-il de l'équipage du tireur : le tireur lui-même, le propriétaire, ou un coéquipier (équipe
	 * vanilla) du propriétaire ? Tireur restreint ({@link #restrictedBy}) : de l'équipage de chacune de ses gardes aussi.
	 */
	public boolean isCrew(Player target) {
		if (!ownCrew(target)) {
			return false;
		}
		for (Shooter guard : guards) {
			if (!guard.ownCrew(target)) {
				return false;
			}
		}
		return true;
	}

	private boolean ownCrew(Player target) {
		return player != null && player.equals(target.getUUID()) || Crew.isCrew(target, owner, ownerName, target.level());
	}

	/** Le propriétaire {@code other} (grille visée) est-il allié du propriétaire du tireur : même joueur ou même équipe ? */
	public boolean alliedWith(Level level, @Nullable UUID other, @Nullable String otherName) {
		return Crew.sameCrew(level, owner, ownerName, other, otherName);
	}

	/**
	 * Protections du monde à la position monde {@code worldPos} (bloc du monde, ou position monde d'un bloc de vaisseau) :
	 * l'agent pourrait-il y casser un bloc (zone du point d'apparition, bordure, mode aventure, mods de protection par
	 * {@code PlayerBlockBreakEvents.BEFORE}) ? Réponse gardée {@value #CLAIM_CACHE_TICKS} ticks par position, dans la hauteur de
	 * construction seulement : au-delà ({@code BlockPos#asLong} code y sur 12 bits, une position d'entité ou de vaisseau dans le
	 * vide d'une tranche de l'espace, hors de sa hauteur de construction, replierait sur une autre, P6c §D.3), la réponse est
	 * calculée sans cache. Tireur restreint ({@link #restrictedBy}) : chacune de ses gardes doit le pouvoir aussi.
	 */
	public boolean mayBreakAt(ServerLevel level, BlockPos worldPos) {
		if (!ownMayBreakAt(level, worldPos)) {
			return false;
		}
		for (Shooter guard : guards) {
			if (!guard.ownMayBreakAt(level, worldPos)) {
				return false;
			}
		}
		return true;
	}

	private boolean ownMayBreakAt(ServerLevel level, BlockPos worldPos) {
		if (level.isOutsideBuildHeight(worldPos)) {
			return GridDamage.worldDamageAllowed(level, agent(level), worldPos);
		}
		long now = level.getGameTime();
		long key = worldPos.asLong();
		long cached = claims.getOrDefault(key, Long.MIN_VALUE);
		if (cached != Long.MIN_VALUE && now - (cached >> 1) < CLAIM_CACHE_TICKS && now >= (cached >> 1)) {
			return (cached & 1L) != 0;
		}
		if (claims.size() > 4096) {
			claims.clear();
		}
		boolean allowed = GridDamage.worldDamageAllowed(level, agent(level), worldPos);
		claims.put(key, (now << 1) | (allowed ? 1L : 0L));
		return allowed;
	}
}
