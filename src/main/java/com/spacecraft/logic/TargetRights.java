package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Droits d'un auteur sur les blocs d'une construction (revue finale de P9, B1). Une construction (grille statique du monde,
 * grilles reliées par connecteur ou articulation) peut mêler les blocs de plusieurs joueurs : coller une armure contre la base
 * d'un autre ne donne aucun pouvoir sur ses blocs. Une action, une lecture de programme, une ligne du terminal ou une cible
 * de contrôleur d'événements ne vise donc qu'un bloc que l'auteur ({@link Agent} : joueur, ou propriétaire du bloc
 * automatique) a le droit de commander :
 * <ul>
 *   <li><b>à bord</b> : vaisseau sans propriétaire ou protection inactive ({@code ShipOwnership#protectionActive}) : permis ;
 *       sinon l'auteur doit être de l'équipage du propriétaire du vaisseau ({@link Crew}), ou un opérateur (joueur
 *       seulement : le faux joueur d'un bloc automatique n'hérite jamais des droits d'opérateur) ;</li>
 *   <li><b>dans le monde</b> : protections à la position du bloc ({@code level.mayInteract} et {@code UseBlockCallback} des
 *       mods de protection, avec le joueur ou le faux joueur du propriétaire de la source), puis la même règle de propriété
 *       avec le poseur du bloc comme propriétaire (bloc sans poseur : ouvert).</li>
 * </ul>
 * Un auteur automatique sans propriétaire ne commande, sur un serveur multijoueur ({@link GridAgent#ownerRequired}), aucun
 * bloc qui a un propriétaire. À bord d'un vaisseau à propriétaire unique, rien ne change pour l'équipage.
 *
 * <p>Instantané à usage court (une exécution d'action, un lancement de programme, un instantané du terminal) : les réponses
 * sont gardées pour sa durée (par vaisseau, par propriétaire, par position). Pour un bloc automatique, en multijoueur, les
 * réponses des protections du monde, les plus chères (rappels des mods de protection), sont en plus gardées d'un instantané
 * à l'autre dans la mémoire partagée de son propriétaire ({@link ClaimsMemo}, audit 6.B1, 2026-12-05). Thread du serveur.
 */
public final class TargetRights {
	private final Agent agent;
	private final ServerLevel level;
	private @Nullable ServerPlayer acting;
	private boolean authorResolved;
	private @Nullable UUID author;
	private @Nullable String authorName;
	private final Map<ShipEntity, Boolean> ships = new IdentityHashMap<>();
	private final Map<UUID, Boolean> owners = new HashMap<>();
	private final Long2BooleanOpenHashMap claims = new Long2BooleanOpenHashMap();
	private @Nullable ClaimsMemo memo;
	private boolean memoChecked;
	/** Questions posées aux protections du monde par cet instantané (hors réponses gardées ; tests, mesures). */
	private int claimChecks;

	public TargetRights(Agent agent, ServerLevel level) {
		this.agent = agent;
		this.level = level;
	}

	public Agent agent() {
		return agent;
	}

	/**
	 * Propriétaire au nom duquel l'auteur agit : le joueur, ou le propriétaire effectif du bloc automatique ({@code GridOwners}) ;
	 * null sans propriétaire. Clé des budgets d'actions (audit 2.B4) et des quotas de la file différée (audit 6.M1).
	 */
	public @Nullable UUID author() {
		resolveAuthor();
		return author;
	}

	/** Questions posées aux protections du monde par cet instantané, réponses gardées exclues (tests, mesures). */
	public int claimChecks() {
		return claimChecks;
	}

	public ServerLevel level() {
		return level;
	}

	/** L'auteur peut-il commander (et lire) le bloc {@code target} de la grille {@code context} ? */
	public boolean allows(GridContext context, SEBlockEntity target) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return allowsShip(ship);
		}
		UUID owner = target.placer();
		if (owner != null) {
			Boolean known = owners.get(owner);
			if (known == null) {
				known = allowsOwner(owner, GridOwners.ownerNameOf(context, target));
			}
			if (!known) {
				return false;
			}
		}
		return claims(target.gridPos());
	}

	/**
	 * Règle de propriété seule pour les blocs du poseur {@code placer} de la grille {@code context} (relecture de l'audit 6.C1) :
	 * faux si l'auteur ne peut commander aucun d'eux (vaisseau d'autrui, ou bien d'un autre joueur dans le monde), quelles que
	 * soient les protections à leur position. Vrai ne suffit pas : chaque bloc passe encore par {@link #allows}.
	 * {@code sample} : un de ces blocs (nom de son poseur).
	 */
	public boolean mayOwn(GridContext context, @Nullable UUID placer, SEBlockEntity sample) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return allowsShip(ship);
		}
		return placer == null || allowsOwner(placer, GridOwners.ownerNameOf(context, sample));
	}

	/**
	 * {@link #allows} répond-il pour {@code target} sans question aux protections du monde : à bord, ou position déjà demandée par cet
	 * instantané ? Sert à qui borne ses questions ({@link #claimChecks}, énergie du terminal).
	 */
	public boolean answered(GridContext context, SEBlockEntity target) {
		return context.isShip() || claims.containsKey(target.gridPos().asLong());
	}

	/** Actions de grille (amortisseurs, verrouillage) sur la grille {@code context} : le vaisseau ; une grille du monde est libre. */
	public boolean allowsGrid(GridContext context) {
		return !(context.ship().orElse(null) instanceof ShipEntity ship) || allowsShip(ship);
	}

	private boolean allowsShip(ShipEntity ship) {
		Boolean known = ships.get(ship);
		if (known != null) {
			return known;
		}
		UUID owner = ship.owner();
		boolean allowed = owner == null || allowsOwner(owner, ship.ownerName());
		ships.put(ship, allowed);
		return allowed;
	}

	/** Règle de propriété pour un bloc dont le propriétaire est {@code owner} (non nul). */
	private boolean allowsOwner(UUID owner, @Nullable String ownerName) {
		Boolean known = owners.get(owner);
		if (known != null) {
			return known;
		}
		boolean allowed = decideOwner(owner, ownerName);
		owners.put(owner, allowed);
		return allowed;
	}

	private boolean decideOwner(UUID owner, @Nullable String ownerName) {
		MinecraftServer server = level.getServer();
		resolveAuthor();
		if (agent instanceof Agent.BlockAgent && author == null && GridAgent.ownerRequired(server)) {
			// Bloc automatique sans propriétaire : jamais sur le bien d'autrui (faux joueur par défaut de Fabric).
			return false;
		}
		if (!ShipOwnership.protectionActive(server)) {
			return true;
		}
		return switch (agent) {
			case Agent.PlayerAgent player -> ShipOwnership.isOperator(player.player())
				|| Crew.isCrew(player.player(), owner, ownerName, level);
			case Agent.BlockAgent block -> Crew.sameCrew(level, author, authorName, owner, ownerName);
		};
	}

	/**
	 * Protections du monde à la position {@code pos} (zone du point d'apparition, mods de protection), gardées par position ;
	 * pour un bloc automatique en multijoueur, aussi dans la mémoire partagée de son propriétaire ({@link ClaimsMemo}).
	 */
	private boolean claims(BlockPos pos) {
		long key = pos.asLong();
		if (claims.containsKey(key)) {
			return claims.get(key);
		}
		if (!memoChecked) {
			memoChecked = true;
			if (agent instanceof Agent.BlockAgent && GridAgent.ownerRequired(level.getServer())) {
				resolveAuthor();
				memo = ClaimsMemo.of(level, author, level.getGameTime());
			}
		}
		if (memo != null && memo.knows(key)) {
			boolean known = memo.get(key);
			claims.put(key, known);
			return known;
		}
		ServerPlayer player = acting();
		claimChecks++;
		boolean allowed = level.mayInteract(player, pos)
			&& ShipProtection.allowUseAt(player, level, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false));
		claims.put(key, allowed);
		if (memo != null) {
			memo.put(key, allowed, level.getGameTime());
		}
		return allowed;
	}

	private ServerPlayer acting() {
		ServerPlayer player = acting;
		if (player == null) {
			player = agent.actingPlayer(level);
			acting = player;
		}
		return player;
	}

	private void resolveAuthor() {
		if (authorResolved) {
			return;
		}
		authorResolved = true;
		switch (agent) {
			case Agent.PlayerAgent player -> {
				author = player.player().getUUID();
				authorName = player.player().getScoreboardName();
			}
			case Agent.BlockAgent block -> {
				GridContext source = block.source().gridContext();
				author = source == null ? block.source().placer() : GridOwners.ownerOf(source, block.source());
				authorName = source == null ? null : GridOwners.ownerNameOf(source, block.source());
			}
		}
	}
}
