package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.CampfireBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Interaction à bord (P3, étape 9), côté serveur, payloads injectés : casse refusée avant 70 % de la durée et acceptée
 * après, butin versé dans l'inventaire ; bloc posé orienté selon le regard <em>local</em> sur un vaisseau tourné ; porte
 * en bois basculée sur ses deux moitiés, porte en fer refusée ; portée mesurée en local sur un vaisseau à 50 m/s ; menu de
 * cargo qui reste ouvert en vol et se ferme quand on s'éloigne.
 */
public class ShipInteractGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	/** Pont de {@code length} × 3 blocs d'armure légère en y = 1 (relatif), x de 1 à length, z de 2 à 4 ; assemblé. */
	static ShipEntity deck(GameTestHelper helper, int length, BlockPos extra, BlockState extraState) {
		for (int x = 1; x <= length; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		if (extra != null) {
			helper.setBlock(extra, extraState);
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Position locale du bloc dont la position relative de test est {@code relative} (vaisseau non tourné). */
	static BlockPos local(GameTestHelper helper, ShipEntity ship, BlockPos relative) {
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(relative))));
	}

	/** Attache le joueur au point local {@code feet}, regard local donné (revendication comme le client). */
	static void attach(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 feet, float yaw, float pitch) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship.getId(),
			ship.level().getGameTime(), feet, Vec3.ZERO, yaw, pitch, ShipLocalMovePayload.ON_GROUND));
		helper.assertTrue(ShipAttachable.isAttached(player), "attache refusée");
	}

	static ShipInteractPayload action(ShipEntity ship, BlockPos local, Direction face, ShipInteractPayload.Action action) {
		Vec3 hit = Vec3.atCenterOf(local).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		return new ShipInteractPayload(ship.getId(), ship.level().getGameTime(), local, face, hit, InteractionHand.MAIN_HAND, action);
	}

	private static void cleanUp(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		helper.getLevel().getServer().getPlayerList().remove(player);
		ship.discard();
	}

	/**
	 * Laine (0,8 de dureté, à la main : 24 ticks) : une fin annoncée 5 ticks après le début est refusée ; 20 ticks après,
	 * acceptée (≥ 70 %) ; la laine est dans l'inventaire, aucun objet au sol.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void breakTimingIsValidatedAndDropsGoToInventory(GameTestHelper helper) {
		BlockPos woolPos = new BlockPos(4, 2, 3);
		ShipEntity ship = deck(helper, 6, woolPos, Blocks.WOOL.pick(DyeColor.WHITE).defaultBlockState());
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos wool = local(helper, ship, woolPos);
		attach(helper, ship, player, Vec3.atBottomCenterOf(wool.west(2)), -90.0F, 20.0F);
		ShipInteractionService.handle(player, action(ship, wool, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.runAfterDelay(5, () -> {
			ShipInteractionService.handle(player, action(ship, wool, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
			helper.assertTrue(ship.getBlockState(wool).is(Blocks.WOOL.pick(DyeColor.WHITE)), "casse acceptée trop tôt");
			ShipInteractionService.handle(player, action(ship, wool, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		});
		helper.runAfterDelay(25, () -> {
			try {
				ShipInteractionService.handle(player, action(ship, wool, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(wool).isAir(), "casse refusée après 20 ticks : " + ship.getBlockState(wool));
				helper.assertValueEqual(player.getInventory().countItem(Items.WOOL.pick(DyeColor.WHITE)), 1, "laine dans l'inventaire");
				// Autour du vaisseau seulement : les tests d'un lot tournent côte à côte.
				List<ItemEntity> dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, ship.getWorldBounds().inflate(3.0));
				helper.assertTrue(dropped.isEmpty(), "objets au sol : " + dropped);
			} finally {
				cleanUp(helper, player, ship);
			}
			helper.succeed();
		});
	}

	/**
	 * Un tonneau nommé et garni, embarqué, cassé à bord : il revient dans l'inventaire avec son nom (butin calculé avec sa
	 * block entity, {@code copy_components}) et son contenu ; reposé à bord, il garde son nom (composants de l'objet
	 * appliqués à la block entity posée), puis le retrouve à la casse suivante. Le tonneau n'est posable à bord que dans
	 * les tests (tag {@code spacecraft:ship_placeable} complété par le mod de test) : le chemin est le même que pour nos
	 * blocs à block entity (charge d'une batterie).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void namedBarrelKeepsItsNameWhenBrokenAndPlacedOnBoard(GameTestHelper helper) {
		BlockPos barrelPos = new BlockPos(4, 2, 3);
		helper.setBlock(barrelPos, Blocks.BARREL);
		ItemStack named = new ItemStack(Items.BARREL);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("Soute"));
		BarrelBlockEntity barrel = helper.getBlockEntity(barrelPos, BarrelBlockEntity.class);
		barrel.applyComponentsFromItemStack(named);
		barrel.setItem(0, new ItemStack(Items.DIAMOND, 3));
		ShipEntity ship = deck(helper, 6, null, null);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos local = local(helper, ship, barrelPos);
		helper.assertTrue(ship.getBlockState(local).is(Blocks.BARREL), "tonneau embarqué");
		attach(helper, ship, player, Vec3.atBottomCenterOf(local.west(2)), -90.0F, 20.0F);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
		ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(local).isAir(), "casse refusée : " + ship.getBlockState(local));
				ItemStack dropped = findBarrel(player);
				helper.assertTrue(dropped != null, "tonneau absent de l'inventaire");
				helper.assertValueEqual(dropped.getHoverName().getString(), "Soute", "nom du tonneau cassé à bord");
				helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND), 3, "contenu du tonneau versé dans l'inventaire");
				// Reposé à bord, sur le pont, à la place qu'il occupait.
				player.setItemInHand(InteractionHand.MAIN_HAND, dropped.copyWithCount(1));
				dropped.shrink(1);
				ShipInteractionService.handle(player, action(ship, local.below(), Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertTrue(ship.getBlockState(local).is(Blocks.BARREL), "tonneau non reposé : " + ship.getBlockState(local));
				CompoundTag data = ship.getBlockEntityData(local);
				helper.assertTrue(data != null && data.toString().contains("Soute"), "nom du tonneau reposé à bord : " + data);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			})
			.thenExecuteAfter(15, () -> {
				try {
					ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
					helper.assertTrue(ship.getBlockState(local).isAir(), "seconde casse refusée : " + ship.getBlockState(local));
					ItemStack again = findBarrel(player);
					helper.assertTrue(again != null && again.getHoverName().getString().equals("Soute"),
						"le tonneau recassé doit garder son nom : " + again);
				} finally {
					cleanUp(helper, player, ship);
				}
			})
			.thenSucceed();
	}

	/**
	 * Feu de camp de bord garni de deux aliments, cassé à la hache (audit de sécurité du 2026-12-05, 3.B1) : les aliments reviennent
	 * dans l'inventaire avec le butin du feu de camp (charbon de bois), une seule fois, rien au sol. Avant, ils étaient perdus avec le
	 * bloc : vanilla les lâche par {@code preRemoveSideEffects}, rappel qui n'existe pas à bord, et le feu de camp n'est pas un
	 * conteneur. (Un feu de camp ne s'embarque pas à l'assemblage, rendu de block entity ; il est posé ici directement à bord, comme
	 * le permettrait un tag de pose élargi par un pack de données.)
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void campfireFoodIsGivenBackWhenBrokenOnBoard(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 6, null, null);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos local = local(helper, ship, new BlockPos(4, 2, 3));
		ship.setBlockState(local, Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, false));
		CampfireBlockEntity campfire = (CampfireBlockEntity) ship.blockEntityAt(local);
		campfire.getItems().set(0, new ItemStack(Items.BEEF));
		campfire.getItems().set(2, new ItemStack(Items.SALMON));
		ship.storeInertBlockEntity(campfire);
		attach(helper, ship, player, Vec3.atBottomCenterOf(local.west(2)), -90.0F, 20.0F);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
		ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				try {
					ShipInteractionService.handle(player, action(ship, local, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
					helper.assertTrue(ship.getBlockState(local).isAir(), "casse refusée : " + ship.getBlockState(local));
					helper.assertValueEqual(player.getInventory().countItem(Items.BEEF), 1, "bœuf du feu de camp dans l'inventaire");
					helper.assertValueEqual(player.getInventory().countItem(Items.SALMON), 1, "saumon du feu de camp dans l'inventaire");
					helper.assertTrue(player.getInventory().countItem(Items.CHARCOAL) > 0, "butin du feu de camp");
					List<ItemEntity> dropped = helper.getLevel().getEntitiesOfClass(ItemEntity.class, ship.getWorldBounds().inflate(3.0));
					helper.assertTrue(dropped.isEmpty(), "objets au sol : " + dropped);
				} finally {
					cleanUp(helper, player, ship);
				}
			})
			.thenSucceed();
	}

	private static ItemStack findBarrel(ServerPlayer player) {
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			ItemStack stack = player.getInventory().getItem(slot);
			if (stack.is(Items.BARREL)) {
				return stack;
			}
		}
		return null;
	}

	/** Une batterie posée avec un regard local vers +X, sur un vaisseau tourné de 90°, a sa face avant vers −X local. */
	@GameTest(environment = NO_GRAVITY)
	public void placedBlockFacesTheLocalLook(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 6, null, null);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos clicked = new BlockPos(bounds.minX() + 3, bounds.minY(), bounds.minZ() + 1);
			// Lacet local −90° : regard vers +X local.
			attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west(2)), -90.0F, 30.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.BATTERY, 2));
			ShipInteractionService.handle(player, action(ship, clicked, Direction.UP, ShipInteractPayload.Action.PLACE));
			BlockState placed = ship.getBlockState(clicked.above());
			helper.assertTrue(placed.is(ModBlocks.BATTERY), "batterie non posée : " + placed);
			helper.assertValueEqual(SEBlock.facing(placed), Direction.WEST, "face avant (locale)");
			helper.assertValueEqual(player.getMainHandItem().getCount(), 1, "objet consommé");
		} finally {
			cleanUp(helper, player, ship);
		}
		helper.succeed();
	}

	/** Une porte en bois bascule ses deux moitiés ; une porte en fer ne s'ouvre pas à la main. */
	@GameTest(environment = NO_GRAVITY)
	public void woodenDoorTogglesBothHalvesIronDoorRefuses(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 6, null, null);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			var bounds = ship.getStorage().bounds();
			BlockPos oak = new BlockPos(bounds.minX() + 3, bounds.minY() + 1, bounds.minZ() + 1);
			BlockPos iron = oak.east();
			ship.setBlockState(oak, Blocks.OAK_DOOR.defaultBlockState());
			ship.setBlockState(oak.above(), Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
			ship.setBlockState(iron, Blocks.IRON_DOOR.defaultBlockState());
			ship.setBlockState(iron.above(), Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER));
			attach(helper, ship, player, Vec3.atBottomCenterOf(oak.west(2)), -90.0F, 0.0F);
			ShipInteractionService.handle(player, action(ship, oak, Direction.WEST, ShipInteractPayload.Action.USE));
			helper.assertTrue(ship.getBlockState(oak).getValue(DoorBlock.OPEN), "moitié basse non ouverte");
			helper.assertTrue(ship.getBlockState(oak.above()).getValue(DoorBlock.OPEN), "moitié haute non ouverte");
			ShipInteractionService.handle(player, action(ship, iron, Direction.WEST, ShipInteractPayload.Action.USE));
			helper.assertTrue(!ship.getBlockState(iron).getValue(DoorBlock.OPEN), "porte en fer ouverte à la main");
		} finally {
			cleanUp(helper, player, ship);
		}
		helper.succeed();
	}

	/**
	 * Vaisseau à 50 m/s : la portée est mesurée dans le repère local, donc indépendante de la vitesse. Trappe à 4 blocs :
	 * basculée ; à 7 blocs : refusée.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void reachIsLocalOnAFastShip(GameTestHelper helper) {
		// Pont de 8 × 3 blocs créé au-dessus des parois de barrières (y = 12) : assemblé dans la structure (x = 0 à 7), il les
		// affleurait aux deux bouts ; lancé vers le haut, son bout accrochait l'arête d'une paroi à 50 m/s. Le choc tombait sur
		// la trappe du bout (bloc vanilla, immunisé) ; depuis les dégâts de collision v2, un bloc vanilla transmet l'énergie à
		// l'armure qui le porte, détruite, et la trappe tombe (COLLISION_DAMAGE.md §5.4).
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 2)) {
			storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(0, 12, 2)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		var bounds = ship.getStorage().bounds();
		BlockPos near = new BlockPos(bounds.minX() + 4, bounds.minY() + 1, bounds.minZ() + 1);
		BlockPos far = new BlockPos(bounds.minX() + 7, bounds.minY() + 1, bounds.minZ() + 1);
		ship.setBlockState(near, Blocks.OAK_TRAPDOOR.defaultBlockState());
		ship.setBlockState(far, Blocks.OAK_TRAPDOOR.defaultBlockState());
		Vec3 feet = new Vec3(bounds.minX() + 0.5, bounds.minY() + 1.0, bounds.minZ() + 1.5);
		attach(helper, ship, player, feet, -90.0F, 20.0F);
		ship.setVelocity(new Vector3d(0, 50, 0));
		helper.runAfterDelay(10, () -> {
			try {
				ShipInteractionService.handle(player, action(ship, near, Direction.WEST, ShipInteractPayload.Action.USE));
				ShipInteractionService.handle(player, action(ship, far, Direction.WEST, ShipInteractPayload.Action.USE));
				helper.assertTrue(ship.getBlockState(near).getValue(TrapDoorBlock.OPEN), "trappe à 4 blocs non basculée en vol");
				helper.assertTrue(!ship.getBlockState(far).getValue(TrapDoorBlock.OPEN), "trappe à 7 blocs basculée (hors de portée)");
			} finally {
				cleanUp(helper, player, ship);
			}
			helper.succeed();
		});
	}

	/** Le menu d'un cargo à bord reste ouvert en vol rapide ; vaisseau arrêté, joueur détaché et emmené à 10 blocs : fermé. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void cargoMenuStaysOpenInFlightAndClosesFarAway(GameTestHelper helper) {
		BlockPos cargoPos = new BlockPos(4, 2, 3);
		ShipEntity ship = deck(helper, 6, cargoPos, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos cargo = local(helper, ship, cargoPos);
		attach(helper, ship, player, Vec3.atBottomCenterOf(cargo.west(2)), -90.0F, 20.0F);
		ShipInteractionService.handle(player, action(ship, cargo, Direction.WEST, ShipInteractPayload.Action.USE));
		helper.assertTrue(!(player.containerMenu instanceof InventoryMenu), "menu du cargo non ouvert");
		ship.setVelocity(new Vector3d(0, 50, 0));
		ship.setAngularVelocity(new Vector3d(0, 0.5, 0));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(!(player.containerMenu instanceof InventoryMenu), "menu fermé en vol");
			// Vaisseau arrêté (pas de tolérance de vitesse), joueur détaché puis éloigné de 10 blocs.
			ship.stopMotion();
			ServerShipAttachments.forceDetach(player, ServerShipAttachments.Reason.INVALID, true);
			Vec3 cargoCenter = ship.getTransform().toWorld(Vec3.atCenterOf(cargo));
			player.snapTo(cargoCenter.x + 10.0, cargoCenter.y - player.getEyeHeight(), cargoCenter.z);
		});
		helper.runAfterDelay(23, () -> {
			try {
				helper.assertTrue(player.containerMenu instanceof InventoryMenu, "menu encore ouvert à 10 blocs (œil local "
					+ ship.getTransform().toLocal(player.getEyePosition()) + ", cargo " + cargo + ")");
			} finally {
				cleanUp(helper, player, ship);
			}
			helper.succeed();
		});
	}
}
