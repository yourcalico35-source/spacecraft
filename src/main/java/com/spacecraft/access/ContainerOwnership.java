package com.spacecraft.access;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.WorldlyContainerHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.Hopper;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import org.jspecify.annotations.Nullable;

/**
 * Conteneurs vanilla posés par un joueur (docs/OWNERSHIP.md) : coffre (piégé, de cuivre), tonneau, boîte de shulker, fours,
 * alambic, entonnoir, distributeur, dropper, fabricateur, bibliothèque sculptée, étagère, pot décoré, juke-box, pupitre, et les
 * conteneurs simples des autres mods ({@link #isProtectable} : block entity {@link Container} ou pupitre, hors blocs du mod et
 * hors coffre de l'Ender, personnel en vanilla).
 * <ul>
 *   <li><b>Poseur</b> mémorisé à la pose ({@link #onPlaced}, crochet {@code BlockItemMixin} après {@code setPlacedBy}) dans une
 *       donnée attachée persistante ({@link ModAttachments#CONTAINER_OWNER}) qui suit le NBT de la block entity (sauvegarde,
 *       assemblage en vaisseau, désassemblage). Généré (donjons, villages) ou posé avant ce changement : sans propriétaire,
 *       <b>public</b>. Les blocs du mod gardent leur propre poseur ({@link SEBlockEntity#placer}).</li>
 *   <li><b>Ouvrir</b> ({@link #onUseBlock}, {@code UseBlockCallback}) : refusé à qui n'a pas l'accès ({@link AccessRules#mayAccess}),
 *       avant que le bloc ne soit utilisé — ni menu, ni contenu envoyé, ni couvercle qui s'ouvre, ni son ; message dans la barre
 *       d'action. Un coffre posé contre celui d'un non-allié reste simple ({@link #joinable}, {@code ChestBlockMixin}) ; un double
 *       coffre mêlé d'avant cette règle suit la règle la plus stricte de ses deux moitiés. Les spectateurs ouvrent les menus par
 *       {@code getMenuProvider} sans passer par l'utilisation du bloc : la même règle s'applique à eux, blocs du mod compris.
 *       Un écran resté ouvert se ferme si l'accès est perdu ({@link #mayKeepOpen}, {@code BaseContainerBlockEntityMixin}).</li>
 *   <li><b>Paquets</b> : les block entities vanilla protégeables n'envoient pas leur contenu aux clients, sauf l'étagère
 *       (objets exposés, visibles par conception) ; le pot décoré possédé n'envoie plus son objet ({@link #hidesContents},
 *       {@code DecoratedPotBlockEntityMixin}).</li>
 *   <li><b>Entonnoirs</b> ({@code HopperBlockEntityMixin}) : un entonnoir ou un wagonnet-entonnoir n'aspire depuis un conteneur
 *       possédé que si son propre propriétaire est allié ({@link #mayHopperTake}) ; un entonnoir possédé ne verse pas dans le
 *       conteneur d'un non-allié, bloc ou wagonnet-entonnoir ({@link #mayHopperGive}). Le wagonnet-entonnoir garde le joueur qui l'a posé
 *       ({@link ModAttachments#ENTITY_OWNER}, {@code AbstractMinecartMixin}).</li>
 *   <li><b>Blocs de plusieurs cases</b> : le contenu d'une case est celui de la block entity qui le porte ({@link #content}) :
 *       celle que renvoie un {@link WorldlyContainerHolder} (toute case d'un réacteur donne l'inventaire de sa case principale),
 *       sinon celle de la case principale rattachée d'un bloc à empreinte ({@link MultiCellBlock#owner}). Entonnoirs, ouverture
 *       et copie contrôlent son propriétaire : une case secondaire n'est pas une porte dérobée.</li>
 *   <li><b>Golems de cuivre</b> : un conteneur possédé (ou dont l'autre moitié l'est) leur est fermé ({@link #lockedForMobs}),
 *       comme un conteneur verrouillé.</li>
 *   <li><b>Copie avec données</b> (créatif, Ctrl + clic molette) : pas le contenu d'un bien inaccessible ({@link #mayCopyData}).</li>
 * </ul>
 * Thread du serveur.
 */
public final class ContainerOwnership {
	private ContainerOwnership() {
	}

	/** Block entity dont le contenu est protégé par son poseur : conteneur ou pupitre vanilla (ou d'un autre mod), hors blocs du mod. */
	public static boolean isProtectable(BlockEntity blockEntity) {
		return !(blockEntity instanceof SEBlockEntity) && (blockEntity instanceof Container || blockEntity instanceof LecternBlockEntity);
	}

	/**
	 * Propriétaire d'une block entity du monde : poseur d'un bloc du mod (null s'il est hébergé par un vaisseau : voir
	 * {@link AccessRules#ownerOf(com.spacecraft.grid.GridContext, BlockEntity)}), poseur mémorisé d'un conteneur vanilla ; null :
	 * public.
	 */
	public static @Nullable BlockOwner owner(BlockEntity blockEntity) {
		if (blockEntity instanceof SEBlockEntity seBlockEntity) {
			UUID placer = seBlockEntity.isHosted() ? null : seBlockEntity.placer();
			String name = seBlockEntity.placerName();
			return placer == null ? null : new BlockOwner(placer, name == null ? "" : name);
		}
		return isProtectable(blockEntity) ? blockEntity.getAttached(ModAttachments.CONTAINER_OWNER) : null;
	}

	/** Pose le propriétaire d'un conteneur vanilla (null : le rend public). */
	public static void setOwner(BlockEntity blockEntity, @Nullable BlockOwner owner) {
		if (owner == null) {
			blockEntity.removeAttached(ModAttachments.CONTAINER_OWNER);
		} else {
			blockEntity.setAttached(ModAttachments.CONTAINER_OWNER, owner);
		}
	}

	/**
	 * Bloc posé par {@code by} (objet de bloc) : il devient le propriétaire d'un conteneur vanilla. Un faux joueur (automate d'un
	 * autre mod, UUID qui n'est pas celui d'un joueur) ne possède rien : le conteneur reste public.
	 */
	public static void onPlaced(Level level, BlockPos pos, @Nullable LivingEntity by) {
		if (level.isClientSide() || !(by instanceof Player player) || player instanceof FakePlayer) {
			return;
		}
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (blockEntity != null && isProtectable(blockEntity)) {
			setOwner(blockEntity, BlockOwner.of(player));
		}
	}

	/** Wagonnet posé par {@code player} : un wagonnet-entonnoir garde son poseur (aspiration depuis un conteneur possédé). */
	public static void onMinecartCreated(@Nullable AbstractMinecart minecart, @Nullable Player player) {
		if (minecart instanceof MinecartHopper && player != null && !player.level().isClientSide() && !(player instanceof FakePlayer)) {
			minecart.setAttached(ModAttachments.ENTITY_OWNER, BlockOwner.of(player));
		}
	}

	// --- Ouvrir --------------------------------------------------------------------------------------------------------------

	/**
	 * Premier propriétaire du conteneur {@code pos} qui refuse l'accès au joueur (les deux moitiés d'un double coffre), ou null
	 * si l'accès est permis (conteneur public, allié, opérateur, protection inactive, pas de conteneur).
	 */
	public static @Nullable BlockOwner deniedBy(Player player, Level level, BlockPos pos) {
		BlockEntity blockEntity = content(level, pos, level.getBlockState(pos)).entity();
		return blockEntity == null ? null : deniedBy(player, level, blockEntity);
	}

	/** Comme {@link #deniedBy(Player, Level, BlockPos)}, pour la block entity qui porte le contenu. */
	private static @Nullable BlockOwner deniedBy(Player player, Level level, BlockEntity blockEntity) {
		BlockOwner owner = owner(blockEntity);
		if (!AccessRules.mayAccess(player, owner)) {
			return owner;
		}
		BlockEntity other = otherHalf(level, blockEntity.getBlockPos(), blockEntity.getBlockState());
		BlockOwner otherOwner = other == null ? null : owner(other);
		return AccessRules.mayAccess(player, otherOwner) ? null : otherOwner;
	}

	/**
	 * État d'un coffre posé ({@code ChestBlock#getStateForPlacement}) : un coffre double proposé contre la moitié d'un non-allié
	 * reste simple (les deux moitiés possédées par des propriétaires non alliés). Une moitié publique peut se joindre (le
	 * propriétaire de l'autre garde l'accès). Côté client, la prédiction est corrigée par le serveur.
	 */
	public static BlockState joinable(BlockState state, BlockPlaceContext context) {
		Level level = context.getLevel();
		if (!state.hasProperty(ChestBlock.TYPE) || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE || level.isClientSide()
			|| !AccessRules.active(level.getServer())) {
			return state;
		}
		Player player = context.getPlayer();
		BlockOwner placer = player == null || player instanceof FakePlayer ? null : BlockOwner.of(player);
		BlockEntity partner = level.getBlockEntity(context.getClickedPos().relative(ChestBlock.getConnectedDirection(state)));
		BlockOwner other = partner == null ? null : owner(partner);
		if (placer == null || other == null || AccessRules.ownersAllied(level, placer, other)) {
			return state;
		}
		return state.setValue(ChestBlock.TYPE, ChestType.SINGLE);
	}

	/** Un menu vanilla ouvert sur ce conteneur reste-t-il permis à ce joueur (accès revu à chaque tick) ? */
	public static boolean mayKeepOpen(BlockEntity blockEntity, Player player) {
		Level level = blockEntity.getLevel();
		if (level == null || level.isClientSide() || !AccessRules.active(level.getServer())) {
			return true;
		}
		return deniedBy(player, level, blockEntity.getBlockPos()) == null;
	}

	/** Contenu à ne pas envoyer aux clients (pot décoré possédé, protection active) ? */
	public static boolean hidesContents(BlockEntity blockEntity) {
		Level level = blockEntity.getLevel();
		return level != null && !level.isClientSide() && AccessRules.active(level.getServer()) && owner(blockEntity) != null;
	}

	/** Autre moitié d'un double coffre (même bloc, block entity chargée), ou null. */
	public static @Nullable BlockEntity otherHalf(Level level, BlockPos pos, BlockState state) {
		if (!(state.getBlock() instanceof ChestBlock) || !state.hasProperty(ChestBlock.TYPE) || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) {
			return null;
		}
		BlockPos neighbour = pos.relative(ChestBlock.getConnectedDirection(state));
		BlockState neighbourState = level.getBlockState(neighbour);
		return neighbourState.is(state.getBlock()) ? level.getBlockEntity(neighbour) : null;
	}

	/**
	 * Contenu d'une case : block entity qui le porte ({@code null} : aucune), ou {@code unloaded} si la case principale d'un bloc
	 * de plusieurs cases est hors des tronçons chargés (rien n'est alors lu ni chargé ; l'appelant refuse).
	 */
	record Content(@Nullable BlockEntity entity, boolean unloaded) {
		static final Content NONE = new Content(null, false);
		static final Content UNLOADED = new Content(null, true);
	}

	/**
	 * Block entity qui porte le contenu de la case {@code pos} (état {@code state}), pour tout bloc de plusieurs cases présent ou à
	 * venir : celle que renvoie un {@link WorldlyContainerHolder} (vanilla y verse avant toute block entity :
	 * {@code HopperBlockEntity#getBlockContainer}) ; sinon celle de la case principale rattachée ({@link MultiCellBlock#owner}),
	 * qui ouvre aussi le menu des cases secondaires ; sinon celle de la case elle-même. Une case secondaire n'a pas de block entity
	 * à elle : sans cette résolution, son propriétaire ne serait jamais contrôlé.
	 */
	static Content content(Level level, BlockPos pos, BlockState state) {
		BlockPos main = MultiCellBlock.mainOf(state, pos);
		if (!main.equals(pos) && !level.isLoaded(main)) {
			return Content.UNLOADED;
		}
		if (state.getBlock() instanceof WorldlyContainerHolder holder
			&& holder.getContainer(state, level, pos) instanceof BlockEntity container) {
			return new Content(container, false);
		}
		BlockPos holderPos = MultiCellBlock.owner(pos, state, level::getBlockState);
		BlockState holderState = holderPos.equals(pos) ? state : level.getBlockState(holderPos);
		return holderState.hasBlockEntity() ? new Content(level.getBlockEntity(holderPos), false) : Content.NONE;
	}

	/**
	 * {@code UseBlockCallback} : un joueur qui n'a pas l'accès n'utilise pas un conteneur vanilla possédé (ni menu, ni prise,
	 * ni dépôt), et un spectateur n'ouvre pas le menu d'un bloc du mod possédé. Même règle que
	 * {@code ServerPlayerGameMode#useItemOn} : accroupi avec un objet en main, le bloc n'est pas utilisé (on peut poser un bloc
	 * contre le coffre d'un autre). Les appels simulés du mod ({@link ShipProtection#allowUseAt}) ne sont pas concernés.
	 */
	public static InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
		if (level.isClientSide() || !(player instanceof ServerPlayer serverPlayer) || ShipProtection.simulating()
			|| !AccessRules.active(level.getServer())) {
			return InteractionResult.PASS;
		}
		boolean spectator = serverPlayer.isSpectator();
		if (!spectator && serverPlayer.isSecondaryUseActive()
			&& (!serverPlayer.getMainHandItem().isEmpty() || !serverPlayer.getOffhandItem().isEmpty())) {
			return InteractionResult.PASS;
		}
		BlockPos pos = hit.getBlockPos();
		if (!level.isLoaded(pos)) {
			return InteractionResult.PASS;
		}
		Content content = content(level, pos, level.getBlockState(pos));
		if (content.unloaded()) {
			// Case secondaire dont la case principale n'est pas chargée : le menu du spectateur ne la chargera pas.
			return spectator ? InteractionResult.FAIL : InteractionResult.PASS;
		}
		BlockEntity blockEntity = content.entity();
		if (blockEntity == null || blockEntity instanceof SEBlockEntity && !spectator) {
			// Blocs du mod : leurs propres contrôles d'accès (useInGrid) ; seul le spectateur ouvre leur menu sans eux (menu de la
			// case principale, même par une case secondaire : getMenuProvider des blocs à empreinte).
			return InteractionResult.PASS;
		}
		BlockOwner denied = deniedBy(serverPlayer, level, blockEntity);
		if (denied == null) {
			return InteractionResult.PASS;
		}
		serverPlayer.sendOverlayMessage(AccessRules.deniedMessage(level.getServer(), denied,
			blockEntity instanceof Container || !(blockEntity instanceof SEBlockEntity)));
		return InteractionResult.FAIL;
	}

	/** Copie d'un bloc avec ses données (créatif) : pas celles d'un bien que le joueur ne peut pas ouvrir. */
	public static boolean mayCopyData(ServerPlayer player, BlockPos pos) {
		return deniedBy(player, player.level(), pos) == null;
	}

	// --- Automates vanilla ----------------------------------------------------------------------------------------------------

	/** Propriétaire d'un entonnoir (block entity) ou d'un wagonnet-entonnoir (entité), null : public. */
	static @Nullable BlockOwner ownerOfHopper(Hopper hopper) {
		if (hopper instanceof BlockEntity blockEntity) {
			return owner(blockEntity);
		}
		if (hopper instanceof Entity entity) {
			return entity.getAttached(ModAttachments.ENTITY_OWNER);
		}
		return null;
	}

	/**
	 * L'entonnoir (ou wagonnet-entonnoir) peut-il aspirer depuis le conteneur au-dessus de lui ({@code HopperBlockEntity#suckInItems}) ?
	 * Conteneur public ou sans block entity : oui ; possédé (une des moitiés d'un double coffre) : seulement par un entonnoir de
	 * propriétaire allié ({@link AccessRules#ownersAllied}) — un entonnoir public (posé avant ce changement) n'y prend rien. Case
	 * d'un bloc de plusieurs cases : propriétaire de la block entity qui porte le contenu ({@link #content}) ; case principale non
	 * chargée : non.
	 */
	public static boolean mayHopperTake(Level level, Hopper hopper) {
		if (level.isClientSide() || !AccessRules.active(level.getServer())) {
			return true;
		}
		BlockPos source = BlockPos.containing(hopper.getLevelX(), hopper.getLevelY() + 1.0, hopper.getLevelZ());
		Content content = content(level, source, level.getBlockState(source));
		if (content.unloaded()) {
			return false;
		}
		BlockEntity blockEntity = content.entity();
		if (blockEntity == null) {
			return true;
		}
		BlockOwner actor = ownerOfHopper(hopper);
		if (!AccessRules.ownersAllied(level, actor, owner(blockEntity))) {
			return false;
		}
		BlockEntity other = otherHalf(level, blockEntity.getBlockPos(), blockEntity.getBlockState());
		return other == null || AccessRules.ownersAllied(level, actor, owner(other));
	}

	/**
	 * L'entonnoir possédé peut-il verser dans le conteneur devant lui ({@code HopperBlockEntity#ejectItems}) ? Entonnoir public
	 * ou conteneur public : oui ; sinon propriétaires alliés (le conteneur d'un tiers glissé sous la sortie d'un entonnoir ne
	 * reçoit rien). Case d'un bloc de plusieurs cases : propriétaire de la block entity qui porte le contenu ({@link #content} :
	 * l'entonnoir d'un non-allié contre une case secondaire d'un réacteur ne le remplit pas) ; case principale non chargée : non.
	 */
	public static boolean mayHopperGive(Level level, HopperBlockEntity hopper) {
		if (level.isClientSide() || !AccessRules.active(level.getServer())) {
			return true;
		}
		BlockOwner source = owner(hopper);
		if (source == null) {
			return true;
		}
		BlockState hopperState = hopper.getBlockState();
		if (!hopperState.hasProperty(HopperBlock.FACING)) {
			return true;
		}
		BlockPos target = hopper.getBlockPos().relative(hopperState.getValue(HopperBlock.FACING));
		Content content = content(level, target, level.getBlockState(target));
		if (content.unloaded()) {
			return false;
		}
		BlockEntity blockEntity = content.entity();
		if (blockEntity != null) {
			if (!AccessRules.ownersAllied(level, source, owner(blockEntity))) {
				return false;
			}
			BlockEntity other = otherHalf(level, blockEntity.getBlockPos(), blockEntity.getBlockState());
			if (other != null && !AccessRules.ownersAllied(level, source, owner(other))) {
				return false;
			}
			if (blockEntity instanceof Container) {
				return true;
			}
		}
		// Sans conteneur bloc, vanilla verse dans un conteneur entité à cet endroit : un wagonnet-entonnoir d'un non-allié refuse.
		for (MinecartHopper cart : level.getEntitiesOfClass(MinecartHopper.class, new AABB(target), Entity::isAlive)) {
			if (!AccessRules.ownersAllied(level, source, cart.getAttached(ModAttachments.ENTITY_OWNER))) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Conteneur fermé aux créatures qui trient (golem de cuivre, {@code TransportItemsBetweenContainers}) : possédé, protection
	 * active. Une créature n'a pas de propriétaire : elle ne prend ni ne dépose rien dans le bien d'un joueur.
	 */
	public static boolean lockedForMobs(BlockEntity blockEntity) {
		Level level = blockEntity.getLevel();
		if (level == null || level.isClientSide() || !AccessRules.active(level.getServer())) {
			return false;
		}
		if (owner(blockEntity) != null) {
			return true;
		}
		// Double coffre : le golem passe par le conteneur réuni, l'autre moitié compte aussi.
		BlockEntity other = otherHalf(level, blockEntity.getBlockPos(), blockEntity.getBlockState());
		return other != null && owner(other) != null;
	}
}
