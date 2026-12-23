package com.spacecraft.access;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Crew;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import java.util.UUID;
import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import org.jspecify.annotations.Nullable;

/**
 * Casser ou fouiller (retour du joueur du 2026-10-21, docs/OWNERSHIP.md) : en multijoueur, tout joueur peut casser et abîmer
 * les blocs des autres (vaisseaux, stations, blocs vanilla), sous les seules protections du monde ; mais seuls le
 * propriétaire, son équipe vanilla (l'équipage d'un vaisseau) et les opérateurs peuvent <b>ouvrir ou lire</b> le contenu d'un
 * bien qui a un propriétaire : inventaires et écrans des blocs du mod, terminal de grille, conteneurs vanilla posés par un
 * joueur. Le seul moyen de connaître le contenu d'un coffre d'autrui est de le détruire : son contenu tombe au sol.
 *
 * <ul>
 *   <li><b>Propriétaire</b> d'un bloc : à bord, celui du vaisseau ({@code ShipEntity#owner}) ; dans le monde, le poseur d'un
 *       bloc du mod ({@link SEBlockEntity#placer}) ou d'un conteneur vanilla ({@link ContainerOwnership}). Sans propriétaire
 *       (conteneur généré, posé avant ce changement, vaisseau assemblé par commande) : <b>public</b>.</li>
 *   <li><b>Interrupteur</b> : la protection des vaisseaux ({@code ShipSettings#shipProtection}, {@link #active}) ; en mode
 *       automatique, active en multijoueur seulement. En solo, rien ne change.</li>
 *   <li><b>Automates</b> (convoyeurs, connecteurs, entonnoirs, meuleuse de vaisseau) : {@link #ownersAllied} entre le
 *       propriétaire de l'automate et celui du bien ; un automate sans propriétaire n'échange qu'avec les biens publics.</li>
 *   <li><b>Serveurs coopératifs</b> : règle de jeu {@link #BREAK_OTHERS_PROPERTY} ({@code spacecraft:break_others_property},
 *       vraie par défaut). Fausse, la casse redevient celle d'avant : un vaisseau qui a un propriétaire n'est cassé, meulé,
 *       abîmé aux armes, éperonné ou soufflé par une explosion que par son équipage ou un opérateur ({@link #mayBreakShip}).
 *       Une station se protège par un mod de protection (claims) : seuls ses blocs à block entity ont un poseur, une
 *       protection bloc par bloc laisserait armures, tubes et terrain à découvert (P9_DESIGN §8.10).</li>
 * </ul>
 * Thread du serveur.
 */
public final class AccessRules {
	/** Règle de jeu : un joueur peut casser les biens d'autrui (vrai par défaut). Identifiant {@code spacecraft:break_others_property}. */
	public static final GameRule<Boolean> BREAK_OTHERS_PROPERTY = GameRuleBuilder.forBoolean(true).category(GameRuleCategory.MISC)
		.buildAndRegister(SpaceCraft.id("break_others_property"));

	private AccessRules() {
	}

	/** Charge la classe à l'initialisation du mod (enregistrement de la règle de jeu). */
	public static void initialize() {
	}

	/** La règle de jeu permet-elle de casser les biens d'autrui dans ce niveau ? Toujours vrai côté client. */
	public static boolean breakingOthersAllowed(Level level) {
		return !(level instanceof ServerLevel serverLevel) || serverLevel.getGameRules().get(BREAK_OTHERS_PROPERTY);
	}

	/**
	 * Le joueur peut-il casser ou meuler les blocs de ce vaisseau ? Règle {@link #BREAK_OTHERS_PROPERTY} vraie : oui (seules les
	 * protections du monde, vérifiées à part, comptent) ; fausse : le droit de le modifier ({@code ShipOwnership#mayModify} :
	 * équipage ou opérateur quand la protection est active ; vaisseau sans propriétaire : tout le monde).
	 */
	public static boolean mayBreakShip(Player player, ShipEntity ship) {
		return breakingOthersAllowed(ship.level()) || ShipOwnership.mayModify(player, ship);
	}

	/** {@link #mayBreakShip}, avec le refus annoncé dans la barre d'action. */
	public static boolean checkBreakShip(Player player, ShipEntity ship) {
		if (mayBreakShip(player, ship)) {
			return true;
		}
		player.sendOverlayMessage(ShipOwnership.deniedMessage(ship));
		return false;
	}

	/** La protection d'accès est-elle active sur ce serveur (même interrupteur que la protection des vaisseaux) ? */
	public static boolean active(@Nullable MinecraftServer server) {
		return server != null && ShipOwnership.protectionActive(server);
	}

	/**
	 * Le joueur peut-il ouvrir, lire ou prendre le contenu d'un bien du propriétaire {@code owner} (null : public) ? Le
	 * propriétaire, son équipe vanilla et les opérateurs ; tout le monde si la protection est inactive.
	 */
	public static boolean mayAccess(Player player, @Nullable UUID owner, @Nullable String ownerName) {
		if (owner == null || owner.equals(player.getUUID())) {
			return true;
		}
		Level level = player.level();
		if (!active(level.getServer())) {
			return true;
		}
		return ShipOwnership.isOperator(player) || Crew.isCrew(player, owner, ownerName, level);
	}

	public static boolean mayAccess(Player player, @Nullable BlockOwner owner) {
		return owner == null || mayAccess(player, owner.id(), owner.knownName());
	}

	/**
	 * Un automate du propriétaire {@code actor} peut-il échanger des objets avec un bien de {@code owner} ? Bien public, même
	 * propriétaire ou même équipe vanilla : oui ; automate sans propriétaire et bien possédé : non. Tout est permis si la
	 * protection est inactive.
	 */
	public static boolean ownersAllied(Level level, @Nullable UUID actor, @Nullable String actorName, @Nullable UUID owner,
		@Nullable String ownerName) {
		if (owner == null || owner.equals(actor)) {
			return true;
		}
		if (!active(level.getServer())) {
			return true;
		}
		return Crew.sameCrew(level, actor, actorName, owner, ownerName);
	}

	public static boolean ownersAllied(Level level, @Nullable BlockOwner actor, @Nullable BlockOwner owner) {
		return owner == null || ownersAllied(level, actor == null ? null : actor.id(), actor == null ? null : actor.knownName(), owner.id(),
			owner.knownName());
	}

	// --- Propriétaire d'un bloc -----------------------------------------------------------------------------------------------

	/** Propriétaire d'une block entity du mod : celui du vaisseau qui l'héberge, sinon son poseur ; null : public. */
	public static @Nullable UUID ownerOf(SEBlockEntity blockEntity) {
		if (blockEntity.isHosted()) {
			GridContext context = blockEntity.gridContext();
			return context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship.owner() : null;
		}
		return blockEntity.placer();
	}

	/**
	 * Nom du propriétaire d'une block entity du mod s'il est enregistré (vaisseau, ou poseur nommé à la pose), sinon null
	 * (retrouvé par {@code Crew} : joueur connecté, cache des profils).
	 */
	public static @Nullable String ownerNameOf(SEBlockEntity blockEntity) {
		if (blockEntity.isHosted()) {
			GridContext context = blockEntity.gridContext();
			return context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship.ownerName() : null;
		}
		return blockEntity.placerName();
	}

	/**
	 * Propriétaire du bloc de la grille {@code context} dont la block entity est {@code blockEntity} : à bord, celui du vaisseau
	 * (tout bloc, vanilla compris) ; dans le monde, le poseur du bloc du mod ou du conteneur vanilla. Null : public.
	 */
	public static @Nullable BlockOwner ownerOf(GridContext context, @Nullable BlockEntity blockEntity) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			UUID owner = ship.owner();
			return owner == null ? null : new BlockOwner(owner, ship.ownerName() == null ? "" : ship.ownerName());
		}
		return blockEntity == null ? null : ContainerOwnership.owner(blockEntity);
	}

	/** {@link #mayAccess(Player, BlockOwner)} pour le bloc de la grille {@code context}. */
	public static boolean mayAccess(Player player, GridContext context, @Nullable BlockEntity blockEntity) {
		return mayAccess(player, ownerOf(context, blockEntity));
	}

	/**
	 * Accès au contenu du bloc {@code gridPos} de la grille {@code context} (ouvrir son menu, son écran, lire ou prendre son
	 * contenu) ; un refus est annoncé dans la barre d'action, sans rien révéler du contenu.
	 */
	public static boolean checkAccess(Player player, GridContext context, BlockPos gridPos) {
		BlockEntity blockEntity = context.getBlockEntity(gridPos);
		BlockOwner owner = ownerOf(context, blockEntity);
		if (mayAccess(player, owner)) {
			return true;
		}
		player.sendOverlayMessage(deniedMessage(context.level().getServer(), owner, blockEntity instanceof Container));
		return false;
	}

	// --- Messages -------------------------------------------------------------------------------------------------------------

	/** « Ce conteneur (ce bloc) appartient à X et à son équipe. » */
	public static Component deniedMessage(@Nullable MinecraftServer server, @Nullable BlockOwner owner, boolean container) {
		return Component.translatable(container ? "message.spacecraft.access.container_owned_by" : "message.spacecraft.access.owned_by",
			ownerLabel(server, owner));
	}

	/** Nom affiché d'un propriétaire : enregistré, sinon celui du joueur connecté, sinon celui du cache des profils, sinon l'UUID. */
	public static Component ownerLabel(@Nullable MinecraftServer server, @Nullable BlockOwner owner) {
		if (owner == null) {
			return Component.translatable("message.spacecraft.ship.owner.none");
		}
		String name = owner.knownName();
		if (name == null && server != null) {
			ServerPlayer online = server.getPlayerList().getPlayer(owner.id());
			name = online != null ? online.getScoreboardName()
				: server.services().nameToIdCache().get(owner.id()).map(NameAndId::name).orElse(null);
		}
		return Component.literal(name != null ? name : owner.id().toString());
	}
}
