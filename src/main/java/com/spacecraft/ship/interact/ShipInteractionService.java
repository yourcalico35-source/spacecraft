package com.spacecraft.ship.interact;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BulkDrops;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.SuccessorBlockItem;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.mixin.FenceGateBlockAccessor;
import com.spacecraft.mixin.TrapDoorBlockAccessor;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.remote.RemoteBodyGuard;
import com.spacecraft.seat.SeatSight;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Serveur : actions d'un joueur sur un bloc de vaisseau ({@link ShipInteractPayload}). Rien n'est cru sur parole :
 * vaisseau dans le niveau du joueur, joueur vivant et ni spectateur ni endormi, portée mesurée en local (calque de
 * {@code Player#isWithinBlockInteractionRange}, œil local de l'attache, sinon œil serveur ramené par la pose que voyait
 * le client), point d'impact dans le bloc, droits de construction et zone protégée, état du bloc, durée de casse.
 *
 * <p>Protections : poser exige de pouvoir modifier le vaisseau ({@link ShipOwnership}) ; casser est permis à tous
 * (docs/OWNERSHIP.md : casser oui, fouiller non), sous les protections du monde (zone du point d'apparition, bordure, mode
 * aventure) ; le contenu d'un conteneur cassé par qui n'a pas le droit de l'ouvrir tombe au sol au lieu d'aller dans son
 * inventaire. S'asseoir de l'extérieur demande en plus de voir le siège ({@link #seatWithinSight}). Les mods de protection voient
 * les mêmes événements que pour un bloc du monde, à la position monde du bloc ({@link ShipProtection} : {@code UseBlockCallback}
 * avant d'utiliser un bloc ou de poser, {@code PlayerBlockBreakEvents} autour de la casse).
 */
public final class ShipInteractionService {
	/** Marge de portée, comme {@code handleUseItemOn} (1 bloc). */
	private static final double RANGE_BUFFER = 1.0;
	/** Écart maximal du point d'impact au centre du bloc, comme vanilla. */
	private static final double MAX_HIT_OFFSET = 1.0000001;
	private static final double MAX_LOCAL_COORDINATE = 30_000.0;

	private ShipInteractionService() {
	}

	/** Point d'entrée du payload (thread serveur). */
	public static void handle(ServerPlayer player, ShipInteractPayload payload) {
		ShipEntity ship = ShipManager.get(player.level()).byId(payload.shipId());
		if (ship == null || ship.isRemoved() || ship.isUnreadable() || !player.isAlive() || player.isSpectator() || player.isSleeping()) {
			return;
		}
		BlockPos local = payload.localPos();
		if (!payload.localHit().isFinite() || !Double.isFinite(payload.poseTick()) || Math.abs(local.getX()) > MAX_LOCAL_COORDINATE
			|| Math.abs(local.getY()) > MAX_LOCAL_COORDINATE || Math.abs(local.getZ()) > MAX_LOCAL_COORDINATE) {
			return;
		}
		if (payload.action() == ShipInteractPayload.Action.ABORT_BREAK) {
			ShipBreakTracker.abort(player);
			return;
		}
		// Corps d'un pilote distant : ni utiliser, ni poser, ni casser (revue du lot 2, I-1).
		if (RemoteBodyGuard.frozen(player)) {
			return;
		}
		if (!isWithinReach(player, ship, local, payload.poseTick()) || !hitInsideBlock(payload.localHit(), local)) {
			SpaceCraft.LOGGER.debug("{} : action {} hors de portée sur le vaisseau {} en {}", player.getScoreboardName(), payload.action(), ship.getId(), local);
			if (payload.action() == ShipInteractPayload.Action.STOP_BREAK) {
				ShipBreakTracker.abort(player);
			}
			return;
		}
		BlockPos worldPos = worldBlock(ship, local);
		if (!player.level().mayInteract(player, worldPos)) {
			return;
		}
		player.resetLastActionTime();
		ShipSaves.touchedBy(player, ship);
		switch (payload.action()) {
			case USE -> {
				if (ShipProtection.allowUse(player, ship, local, payload.face(), payload.localHit(), payload.hand())) {
					use(player, ship, local, payload);
				}
			}
			case PLACE -> {
				if (ShipOwnership.checkModify(player, ship)
					&& ShipProtection.allowUse(player, ship, local, payload.face(), payload.localHit(), payload.hand())) {
					place(player, ship, local, payload);
				}
			}
			case START_BREAK -> {
				BlockState state = ship.getBlockState(local);
				if (canBreak(player, ship, local, state) && ShipBreakTracker.start(player, ship, local, state)) {
					tryBreak(player, ship, local, state);
				}
			}
			case STOP_BREAK -> {
				BlockState state = ship.getBlockState(local);
				if (canBreak(player, ship, local, state) && ShipBreakTracker.stop(player, ship, local, state)) {
					tryBreak(player, ship, local, state);
				}
			}
			case ABORT_BREAK -> ShipBreakTracker.abort(player);
		}
	}

	/** Casse validée (durée) : mods de protection consultés à la position monde, puis casse et {@code AFTER}. */
	private static void tryBreak(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		BlockEntity blockEntity = ship.blockEntityAt(MultiCellBlock.owner(local, state, ship::getBlockState));
		if (ShipProtection.allowBreak(player, ship, local, state, blockEntity)) {
			breakBlock(player, ship, local, state);
			ShipProtection.afterBreak(player, ship, local, state, blockEntity);
		}
	}

	// --- Portée --------------------------------------------------------------------------------

	/**
	 * Le joueur atteint-il le bloc local ({@code portée + 1}, mesurée jusqu'à la boîte du bloc) ? Attaché à ce vaisseau,
	 * son œil local fait foi ; sinon son œil serveur est ramené en local par la pose que voyait le client.
	 */
	public static boolean isWithinReach(ServerPlayer player, ShipEntity ship, BlockPos local, double poseTick) {
		Vec3 eye = localEye(player, ship, poseTick);
		double range = player.blockInteractionRange() + RANGE_BUFFER;
		return new AABB(local).distanceToSqr(eye) < range * range;
	}

	/** Œil du joueur dans le repère local du vaisseau. */
	public static Vec3 localEye(ServerPlayer player, ShipEntity ship, double poseTick) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && attachment.shipId == ship.getId()) {
			return attachment.reachFeet().add(0.0, player.getEyeHeight(), 0.0);
		}
		return ServerShipAttachments.seenPose(player, ship, poseTick).toLocal(player.getEyePosition());
	}

	/** Regard du joueur dans le repère local du vaisseau. */
	private static Vec3 localLook(ServerPlayer player, ShipEntity ship, double poseTick) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && attachment.shipId == ship.getId()) {
			return AttachFrames.viewVector(attachment.yaw, attachment.pitch);
		}
		return ServerShipAttachments.seenPose(player, ship, poseTick).toLocalDir(player.getViewVector(1.0F));
	}

	/**
	 * Un joueur qui n'est ni à bord ni déjà assis sur ce vaisseau peut-il s'asseoir au siège, au poste ou à la cabine dont il a cliqué la
	 * case {@code local} ? S'asseoir le place à l'intérieur (audit de la 0.3.0, fiche 11) : il faut
	 * <ul>
	 *   <li>que le siège soit encore à portée à la pose <b>courante</b> ({@link ShipEntity#isWithinInteractionRange}), à moins que le
	 *       joueur n'accompagne le vaisseau (jetpack à sa vitesse : son propre mouvement couvre le retard de ce qu'il voyait, sans
	 *       compter pour plus que la vitesse du vaisseau) ;</li>
	 *   <li>que la ligne de son œil au point cliqué ne rencontre rien d'autre que le siège visé (cabine, poste) : ni bloc de ce vaisseau,
	 *       ni mur du monde, ni autre vaisseau ({@link SeatSight}).</li>
	 * </ul>
	 * L'œil du serveur est celui du dernier paquet, la visée du client date d'une image entre les deux derniers ticks : l'une des lignes
	 * tirées de l'œil actuel, de celui du tick précédent, à la pose vue ou à la pose courante, suffit.
	 */
	private static boolean seatWithinSight(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state, ShipInteractPayload payload) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && attachment.shipId == ship.getId() || player.getVehicle() == ship) {
			return true;
		}
		Vec3 eye = player.getEyePosition();
		Vec3 movement = player.getKnownMovement();
		if (!ship.isWithinInteractionRange(player, local, RANGE_BUFFER)) {
			double seenTick = ServerShipAttachments.laggedPoseTick(player, ship, payload.poseTick());
			double speed = Math.max(ship.poseHistory().pointVelocityPerTick(ship.level().getGameTime(), eye).length(),
				ship.poseHistory().pointVelocityPerTick(seenTick, eye).length());
			Vec3 along = movement.length() > speed ? movement.scale(speed / movement.length()) : movement;
			Vec3 alongside = ship.getTransform().toLocal(eye.add(along.scale(ship.level().getGameTime() - seenTick)));
			double range = player.blockInteractionRange() + RANGE_BUFFER;
			if (!(new AABB(local).distanceToSqr(alongside) < range * range)) {
				return false;
			}
		}
		BlockPos seat = MultiCellBlock.owner(local, state, ship::getBlockState);
		Vec3 before = eye.subtract(movement);
		Vec3 hit = SeatSight.inside(payload.localHit(), local);
		double tick = ServerShipAttachments.laggedPoseTick(player, ship, payload.poseTick());
		ShipTransform seen = ServerShipAttachments.seenPose(player, ship, payload.poseTick());
		ShipTransform now = ship.getTransform();
		long current = ship.level().getGameTime();
		return seesSeat(player, ship, seat, seen, tick, eye, hit) || seesSeat(player, ship, seat, seen, tick, before, hit)
			|| seesSeat(player, ship, seat, now, current, eye, hit) || seesSeat(player, ship, seat, now, current, before, hit);
	}

	/**
	 * Rien entre l'œil {@code eye} (monde) et le point local {@code hit} du vaisseau posé en {@code pose} au tick {@code tick}, que le bloc de
	 * case principale {@code seat} ? Un bloc du siège touché en premier compte pour le point cliqué.
	 */
	private static boolean seesSeat(ServerPlayer player, ShipEntity ship, BlockPos seat, ShipTransform pose, double tick, Vec3 eye, Vec3 hit) {
		ShipBlockStorage storage = ship.getStorage();
		ShipRaycast.LocalHit first = ShipRaycast.clipLocal(storage, pose.toLocal(eye), hit, SeatSight.HIDES);
		return (first == null || SeatSight.reached(first.location(), hit)
			|| MultiCellBlock.owner(first.pos(), storage.getBlockState(first.pos()), storage::getBlockState).equals(seat))
			&& SeatSight.clear(player, eye, pose.toWorld(first == null ? hit : first.location()), tick, ship, null);
	}

	private static boolean hitInsideBlock(Vec3 hit, BlockPos local) {
		Vec3 offset = hit.subtract(Vec3.atCenterOf(local));
		return Math.abs(offset.x) < MAX_HIT_OFFSET && Math.abs(offset.y) < MAX_HIT_OFFSET && Math.abs(offset.z) < MAX_HIT_OFFSET;
	}

	private static BlockPos worldBlock(ShipEntity ship, BlockPos local) {
		return BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(local)));
	}

	// --- Utiliser ------------------------------------------------------------------------------

	private static void use(ServerPlayer player, ShipEntity ship, BlockPos local, ShipInteractPayload payload) {
		BlockState state = ship.getBlockState(local);
		if (state.isAir() || ShipInteractionRules.suppressesBlockUse(player)) {
			return;
		}
		GridContext context = ship.gridContext();
		BlockHitResult hit = new BlockHitResult(payload.localHit(), payload.face(), local, false);
		if (state.getBlock() instanceof SEBlock block) {
			// Toutes les cases d'une cabine assoient à son siège (CockpitBlock#useMain) : contrôle sur la case cliquée, quelle qu'elle soit.
			if (state.getBlock() instanceof ControlSeat && !seatWithinSight(player, ship, local, state, payload)) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.seat.cannot_sit"));
				return;
			}
			if (context != null) {
				block.useInGrid(context, state, local, player, hit);
			}
		} else if (state.getBlock() instanceof DoorBlock door && door.type().canOpenByHand()) {
			toggleDoor(ship, local, state, door);
		} else if (state.getBlock() instanceof TrapDoorBlock trapdoor) {
			var type = ((TrapDoorBlockAccessor) trapdoor).spacecraft$type();
			if (type.canOpenByHand()) {
				BlockState toggled = state.cycle(TrapDoorBlock.OPEN);
				ship.setBlockState(local, toggled);
				playSound(ship, local, toggled.getValue(TrapDoorBlock.OPEN) ? type.trapdoorOpen() : type.trapdoorClose());
			}
		} else if (state.getBlock() instanceof FenceGateBlock gate) {
			toggleGate(player, ship, local, state, gate, payload.poseTick());
		} else if (ShipFurnace.supports(state)) {
			openFurnace(player, ship, local);
		} else if (state.is(Blocks.CRAFTING_TABLE)) {
			ShipCraftingMenu.open(player, ship, local);
		}
	}

	/** Four : son menu ; un four au NBT illisible, laissé inerte ({@link ShipFurnace}), le dit au joueur. */
	private static void openFurnace(ServerPlayer player, ShipEntity ship, BlockPos local) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		ShipFurnace furnace = host == null ? null : host.furnace(local);
		if (furnace != null) {
			furnace.open(player);
		} else {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.furnace.unreadable"));
		}
	}

	/** Porte : bascule des deux moitiés (vanilla : {@code DoorBlock#useWithoutItem}). */
	private static void toggleDoor(ShipEntity ship, BlockPos local, BlockState state, DoorBlock door) {
		BlockState toggled = state.cycle(DoorBlock.OPEN);
		boolean open = toggled.getValue(DoorBlock.OPEN);
		ship.setBlockState(local, toggled);
		BlockPos other = state.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER ? local.above() : local.below();
		BlockState otherState = ship.getBlockState(other);
		if (otherState.is(state.getBlock()) && otherState.getValue(DoorBlock.HALF) != state.getValue(DoorBlock.HALF)) {
			ship.setBlockState(other, otherState.setValue(DoorBlock.OPEN, open));
		}
		playSound(ship, local, open ? door.type().doorOpen() : door.type().doorClose());
	}

	/** Portillon : bascule ; à l'ouverture, il s'ouvre du côté opposé au joueur (vanilla : {@code FenceGateBlock#useWithoutItem}). */
	private static void toggleGate(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state, FenceGateBlock gate, double poseTick) {
		BlockState toggled;
		if (state.getValue(FenceGateBlock.OPEN)) {
			toggled = state.setValue(FenceGateBlock.OPEN, false);
		} else {
			Direction facing = Direction.fromYRot(AttachFrames.yawOf(localLook(player, ship, poseTick)));
			toggled = state.setValue(FenceGateBlock.OPEN, true);
			if (state.getValue(FenceGateBlock.FACING) == facing.getOpposite()) {
				toggled = toggled.setValue(FenceGateBlock.FACING, facing);
			}
		}
		ship.setBlockState(local, toggled);
		var type = ((FenceGateBlockAccessor) gate).spacecraft$type();
		playSound(ship, local, toggled.getValue(FenceGateBlock.OPEN) ? type.fenceGateOpen() : type.fenceGateClose());
	}

	// --- Poser ---------------------------------------------------------------------------------

	private static void place(ServerPlayer player, ShipEntity ship, BlockPos clicked, ShipInteractPayload payload) {
		InteractionHand hand = payload.hand();
		ItemStack stack = player.getItemInHand(hand);
		if (stack.getItem() instanceof ConstructionToolItem) {
			placeFrame(player, ship, clicked, payload, hand, stack);
			return;
		}
		if (!player.mayBuild() || !ShipInteractionRules.isPlaceable(stack) || !(stack.getItem() instanceof BlockItem blockItem)
			|| player.getCooldowns().isOnCooldown(stack)) {
			return;
		}
		ShipPlaceContext context = new ShipPlaceContext(ship, player, hand, stack, clicked, payload.face(), payload.localHit(),
			localLook(player, ship, payload.poseTick()));
		BlockPos target = context.getClickedPos();
		if (!context.canPlace() || !isWithinReach(player, ship, target, payload.poseTick())) {
			return;
		}
		BlockState state = blockItem.getBlock().getStateForPlacement(context);
		if (state == null || state.isAir() || !(state.getBlock() instanceof Constructible || stack.is(ShipInteractionRules.SHIP_PLACEABLE))) {
			return;
		}
		// Propriétés d'état portées par l'objet, comme BlockItem#updateBlockStateFromTag.
		state = SuccessorBlockItem.stateProperties(stack).apply(state);
		// Bloc à empreinte (MULTICELL_DESIGN, décision 3) : l'état rendu est celui de la case posée sur la case visée ; la pose part
		// de la case principale, qui doit être libre elle aussi si elle n'est pas la case visée.
		MultiCellBlock.Cell main = MultiCellBlock.main(target, state);
		if (main == null) {
			return;
		}
		BlockPos mainPos = main.pos();
		state = main.state();
		if (!mainPos.equals(target) && !ship.getBlockState(mainPos).canBeReplaced()
			|| ShipOccupancy.blocksPlayer(ship, mainPos, state) || !secondariesFree(ship, mainPos, state)
			|| ship.gridContext() != null && !ShipProtection.allowUseOnCells(player, ship.gridContext(), mainPos, state, target, hand)) {
			return;
		}
		// Taille maximale d'un vaisseau (ships.max_blocks) : refus annoncé, rien n'est posé ni consommé.
		// De même pour le deuxième bloc d'un vaisseau qui, alors, compterait dans la limite de son propriétaire.
		Component refusal = ConstructionService.growthRefusal(ship, mainPos, state);
		if (refusal == null) {
			refusal = ShipLimits.growthRefusal(ship);
		}
		if (refusal != null) {
			player.sendOverlayMessage(refusal);
			return;
		}
		ship.setBlockState(mainPos, state);
		// Bloc de plusieurs cases (porte de 2 blocs, bloc à empreinte) : ses autres cases, comme la moitié haute d'une porte vanilla.
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, mainPos)) {
			ship.setBlockState(cell.pos(), cell.state().setValue(BuildStage.PROPERTY, BuildStage.of(state)));
		}
		applyItemToBlockEntity(player, ship, mainPos, stack);
		SoundType sound = state.getSoundType();
		playSound(ship, target, sound.getPlaceSound(), (sound.getVolume() + 1.0F) / 2.0F, sound.getPitch() * 0.8F);
		player.awardStat(Stats.ITEM_USED.get(blockItem));
		stack.consume(1, player);
	}

	/**
	 * Outil de construction (P4) : même suite de contrôles qu'un objet de bloc (contexte de pose local, portée, joueur
	 * chevauché, attaché ou proche), puis pose du squelette du bloc sélectionné par le contexte de grille du vaisseau (la première
	 * unité est prélevée dans l'inventaire ; refus s'il n'y en a pas).
	 */
	private static void placeFrame(ServerPlayer player, ShipEntity ship, BlockPos clicked, ShipInteractPayload payload, InteractionHand hand,
		ItemStack stack) {
		Block block = ConstructionToolItem.selectedBlock(stack);
		GridContext grid = ship.gridContext();
		if (block == null || grid == null || !player.mayBuild() || player.getCooldowns().isOnCooldown(stack)) {
			return;
		}
		ShipPlaceContext context = new ShipPlaceContext(ship, player, hand, stack, clicked, payload.face(), payload.localHit(),
			localLook(player, ship, payload.poseTick()));
		BlockPos target = context.getClickedPos();
		if (!context.canPlace() || !isWithinReach(player, ship, target, payload.poseTick())) {
			return;
		}
		ConstructionSelection selection = ConstructionToolItem.selection(stack);
		MultiCellBlock.Cell cell = ConstructionToolItem.placement(block, context, selection);
		// Bloc à empreinte : la case principale n'est pas forcément la case visée ; elle doit être libre elle aussi.
		if (cell == null || !cell.pos().equals(target) && !ship.getBlockState(cell.pos()).canBeReplaced()
			|| ShipOccupancy.blocksPlayer(ship, cell.pos(), cell.state()) || !ConstructionService.secondariesFree(grid, cell.pos(), cell.state())
			|| !ShipProtection.allowUseOnCells(player, grid, cell.pos(), cell.state(), target, hand)) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.cannot_place"));
			return;
		}
		ConstructionService.PlaceResult result = ConstructionService.placeFrame(grid, cell.pos(), cell.state(), new PlayerComponentSource(player), player,
			stack);
		if (result.refused() != null) {
			// Taille maximale du vaisseau, ou limite de son propriétaire : rien n'a été prélevé ni posé.
			player.sendOverlayMessage(result.refused());
		} else if (result.missing() != null) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.no_component",
				Component.translatable(result.missing().getDescriptionId())));
		}
	}

	/**
	 * Cases secondaires d'un bloc de plusieurs cases ({@code MultiCellBlock} : moitié haute d'une porte de 2 blocs) posé en
	 * {@code target} : remplaçables (air) et sans joueur qui gêne (attaché ou proche). Vrai pour un bloc d'une case.
	 */
	public static boolean secondariesFree(ShipEntity ship, BlockPos target, BlockState state) {
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, target)) {
			if (!ship.getBlockState(cell.pos()).canBeReplaced() || ShipOccupancy.blocksPlayer(ship, cell.pos(), cell.state())) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Comme {@code BlockItem#place} : données de block entity de l'objet ({@code block_entity_data}, réservées aux
	 * opérateurs pour les types sensibles, comme {@code BlockItem#updateCustomBlockEntityTag}) puis ses composants (nom,
	 * contenu, charge… : {@code BlockEntity#applyComponentsFromItemStack}) appliqués à la block entity posée à bord :
	 * hébergée pour nos blocs, NBT réécrit dans le stockage pour un bloc vanilla inerte.
	 */
	private static void applyItemToBlockEntity(ServerPlayer player, ShipEntity ship, BlockPos local, ItemStack stack) {
		BlockEntity blockEntity = ship.blockEntityAt(local);
		if (blockEntity == null) {
			return;
		}
		TypedEntityData<BlockEntityType<?>> customData = stack.get(DataComponents.BLOCK_ENTITY_DATA);
		if (customData != null && customData.type() == blockEntity.getType()
			&& (!blockEntity.getType().onlyOpCanSetNbt() || player.canUseGameMasterBlocks())) {
			customData.loadInto(blockEntity, ship.level().registryAccess());
		}
		blockEntity.applyComponentsFromItemStack(stack);
		blockEntity.setChanged();
		ship.storeInertBlockEntity(blockEntity);
	}

	// --- Casser --------------------------------------------------------------------------------

	private static boolean canBreak(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		if (state.isAir() || state.getDestroySpeed(new ShipBlockGetter(ship.getStorage()), local) < 0.0F) {
			return false;
		}
		// Casser le bloc d'un autre est permis (docs/OWNERSHIP.md) : seules les protections du monde comptent, sauf règle de jeu
		// spacecraft:break_others_property fausse (serveur coopératif : équipage seulement).
		if (!AccessRules.checkBreakShip(player, ship)) {
			return false;
		}
		BlockPos worldPos = worldBlock(ship, local);
		ServerLevel level = (ServerLevel) ship.level();
		if (state.getBlock() instanceof GameMasterBlock && !player.canUseGameMasterBlocks()) {
			return false;
		}
		return player.getMainHandItem().canDestroyBlock(state, level, worldPos, player) && !player.blockActionRestricted(level, worldPos, player.gameMode());
	}

	/**
	 * Casse validée : contenu des conteneurs et butin versés dans l'inventaire (ou au sol au bloc s'il est plein, pour
	 * ne pas les perdre derrière un vaisseau qui file), usure de l'outil, statistique et faim, puis retrait du bloc. Le contenu
	 * d'un conteneur que le joueur n'a pas le droit d'ouvrir (vaisseau d'un non-allié, docs/OWNERSHIP.md), ou cassé en créatif,
	 * tombe au sol au bloc (avant : perdu en créatif) ; une boîte de shulker lâche donc son contenu à part et la boîte vide. Le
	 * butin est calculé avec la block entity du bloc, comme vanilla ({@code level.getBlockEntity(pos)}) : les tables qui
	 * recopient ses composants ({@code copy_components} : nom, charge…) les retrouvent. Pour un bloc vanilla inerte
	 * (tonneau), c'est une instance relue de son NBT, dont le contenu est versé lui aussi. Un bloc de plusieurs cases
	 * ({@code MultiCellBlock} : porte de 2 blocs) disparaît en entier (pas de mises à jour de voisinage à bord), sans rien rendre
	 * de plus : ses cases secondaires n'ont ni butin (blocs constructibles) ni contenu.
	 */
	static void breakBlock(ServerPlayer player, ShipEntity ship, BlockPos local, BlockState state) {
		ServerLevel level = (ServerLevel) ship.level();
		BlockPos worldPos = worldBlock(ship, local);
		GridContext context = ship.gridContext();
		// Bloc de plusieurs cases : block entity, contenu et butin sont ceux de la case qui porte l'entrée (case principale), quelle
		// que soit la case cassée (MULTICELL_DESIGN, constat 2 : le contenu d'un conteneur cassé par une case secondaire n'est plus
		// perdu) ; les particules restent à la case cassée.
		BlockPos owner = MultiCellBlock.owner(local, state, ship::getBlockState);
		BlockState ownerState = owner.equals(local) ? state : ship.getBlockState(owner);
		BlockPos ownerWorld = owner.equals(local) ? worldPos : worldBlock(ship, owner);
		BlockEntity blockEntity = context == null ? null : ship.blockEntityAt(owner);
		if (context != null && blockEntity != null) {
			// Détruire révèle le contenu (docs/OWNERSHIP.md) : jamais perdu, même en créatif (au sol, comme vanilla) ; à
			// l'inventaire seulement de qui pourrait l'ouvrir.
			Player receiver = !player.preventsBlockDrops() && AccessRules.mayAccess(player, context, blockEntity) ? player : null;
			if (blockEntity instanceof Container container) {
				// Jamais removeItem sur une block entity sans niveau (tourne-disque qui joue : plantage du tick ; HeldContents).
				boolean whole = BulkDrops.applies(container);
				for (ItemStack stack : HeldContents.takeContainer(container)) {
					if (whole) {
						context.dropWholeOrGive(owner, stack, receiver);
					} else {
						context.dropOrGive(owner, stack, receiver);
					}
				}
			}
			// Livre d'un pupitre, aliments d'un feu de camp (audit du 2026-12-05, 3.B1) : rendus de même, et non plus perdus.
			for (ItemStack stack : HeldContents.take(blockEntity)) {
				context.dropOrGive(owner, stack, receiver);
			}
			if (blockEntity instanceof ShipFurnace furnace) {
				furnace.releaseExperience(level, receiver == null ? null : player);
			}
		}
		if (!player.preventsBlockDrops() && context != null) {
			ItemStack tool = player.getMainHandItem();
			ItemStack destroyedWith = tool.copy();
			boolean harvest = player.hasCorrectToolForDrops(ownerState);
			tool.mineBlock(level, ownerState, ownerWorld, player);
			if (harvest) {
				for (ItemStack drop : Block.getDrops(ownerState, level, ownerWorld, blockEntity, player, destroyedWith)) {
					context.dropOrGive(owner, drop, player);
				}
			}
			player.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
			player.causeFoodExhaustion(0.005F);
		}
		List<BlockPos> others = MultiCellBlock.otherCells(local, state, ship::getBlockState);
		ship.setBlockState(local, Blocks.AIR.defaultBlockState());
		for (BlockPos other : others) {
			ship.setBlockState(other, Blocks.AIR.defaultBlockState());
		}
		level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, worldPos, Block.getId(state));
	}

	private static void playSound(ShipEntity ship, BlockPos local, SoundEvent sound) {
		playSound(ship, local, sound, 1.0F, ship.level().getRandom().nextFloat() * 0.1F + 0.9F);
	}

	private static void playSound(ShipEntity ship, BlockPos local, SoundEvent sound, float volume, float pitch) {
		@Nullable GridContext context = ship.gridContext();
		if (context != null) {
			context.playSound(local, sound, volume, pitch);
		}
	}
}
