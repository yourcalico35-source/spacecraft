package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.mixin.ServerLevelEntitiesAccessor;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.space.orbit.ShipTransfer;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Conteneurs ouverts pendant qu'ils changent de niveau, se déchargent ou perdent leur joueur : aucun objet doublé ni perdu
 * (recherche du 2026-12-22, demande du joueur).
 */
public class DuplicationGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String MISC = "spacecraft-test:save_hold_misc";
	/** Lot à part : ce test sauvegarde tout l'End, donc écrit les vaisseaux que ceux de {@link #MISC} attendent hors du disque. */
	private static final String REMOTE = "spacecraft-test:save_hold_remote";
	/** Loin des autres tests de l'End ({@code PersistenceGameTests} va jusqu'à z = 13 008). */
	private static final Vec3 BASE_AT = new Vec3(-5992.5, 200.5, 15008.5);
	private static final Vec3 ARRIVAL_AT = new Vec3(-5992.5, 200.5, 16008.5);
	/** Deux blocs avant une limite de chunk : A d'un côté, B de l'autre. */
	private static final BlockPos DOCKED_AT = new BlockPos(-5986, 200, 17008);
	private static final BlockPos UNDOCKED_AT = new BlockPos(-5986, 200, 18008);
	private static final Vec3 UNLOADED_AT = new Vec3(-5992.5, 200.5, 19008.5);
	private static final Vec3 BLOCKED_AT = new Vec3(-5992.5, 200.5, 20008.5);

	// --- Aides --------------------------------------------------------------------------------------------------------

	private static void click(ServerPlayer player, int containerId, int stateId, int slot, ContainerInput input) {
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(containerId, stateId, (short) slot, (byte) 0, input,
			new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	private static void click(ServerPlayer player, int slot, ContainerInput input) {
		click(player, player.containerMenu.containerId, player.containerMenu.getStateId(), slot, input);
	}

	private static int iron(ItemStack stack) {
		return stack.is(Items.IRON_INGOT) ? stack.getCount() : 0;
	}

	/** Fer d'un joueur : inventaire et curseur. */
	private static int iron(Player player) {
		int count = iron(player.containerMenu.getCarried());
		for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
			count += iron(player.getInventory().getItem(slot));
		}
		return count;
	}

	private static int iron(CargoContainerBlockEntity cargo) {
		int count = 0;
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			count += iron(cargo.getItem(slot));
		}
		return count;
	}

	/** Lingots au sol autour du point, sans déborder sur les tests voisins (15 blocs plus loin). */
	private static int dropped(ServerLevel level, Vec3 around) {
		int count = 0;
		for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, new AABB(around, around).inflate(7.0, 24.0, 7.0))) {
			count += iron(item.getItem());
		}
		return count;
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		if (ship.blockEntityHost() != null && ship.blockEntityHost().get(local) instanceof CargoContainerBlockEntity cargo) {
			return cargo;
		}
		throw helper.assertionException("pas de conteneur à bord en " + local.toShortString());
	}

	private static Vec3 deck(ShipEntity ship) {
		var bounds = ship.getStorage().bounds();
		return new Vec3(bounds.minX() + 1.5, bounds.minY() + 1.0, bounds.minZ() + 2.5);
	}

	private static int ships(MinecraftServer server, UUID uuid) {
		int count = 0;
		for (ServerLevel level : server.getAllLevels()) {
			Entity entity = level.getEntity(uuid);
			if (entity instanceof ShipEntity ship && !ship.isRemoved() && !ship.isStaleCopy()) {
				count++;
			}
		}
		return count;
	}

	// --- Changement de niveau ------------------------------------------------------------------------------------------

	/**
	 * Conteneur d'un vaisseau ouvert par deux joueurs, l'un à bord (pile au curseur), l'autre resté au sol, pendant le passage d'un
	 * niveau à l'autre. Leurs clics suivants, sur l'ancien menu, ne sortent plus rien : 640 lingots en tout, avant comme après.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void openCargoDuringATransferNeverDuplicates(GameTestHelper helper) {
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		transferWithOpenCargo(helper, ship, deck(ship), new BlockPos(1, 2, 1), 0, false);
	}

	/** Le même passage avec le grand conteneur de 729 emplacements, lingots dans les dix derniers. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void openLargeCargoDuringATransferNeverDuplicates(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos main = Footprints.mainAt(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, new BlockPos(1, 2, 1), ShapeOrientation.SOUTH_UP);
		Footprints.place(helper, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, main, ShapeOrientation.SOUTH_UP);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(main, CargoContainerBlockEntity.class);
		for (int slot = 719; slot < 729; slot++) {
			cargo.setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(5, 1, 5)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		// Passager dans le coin du pont que le conteneur laisse libre.
		transferWithOpenCargo(helper, result.ship(), deck(result.ship()).add(3.0, 0.0, 2.0), main, 719, false);
	}

	/** Le même passage, inventaire du passager plein : la pile du curseur reste avec le vaisseau, pas dans l'ancien niveau. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void carriedStackFollowsTheShip(GameTestHelper helper) {
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		transferWithOpenCargo(helper, ship, deck(ship), new BlockPos(1, 2, 1), 0, true);
	}

	/** {@code feet} : passager (local). {@code cargoAt} : conteneur (relatif) de dix piles de fer à partir de l'emplacement {@code first}. */
	private static void transferWithOpenCargo(GameTestHelper helper, ShipEntity ship, Vec3 feet, BlockPos cargoAt, int first,
		boolean fullInventory) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = OrbitGameTests.nether(helper);
		BlockPos at = OrbitGameTests.local(helper, ship, cargoAt);
		ServerPlayer aboard = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer outside = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "dupe-" + UUID.randomUUID().toString()
			.substring(0, 6));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		Vec3 departure = ship.position();
		OrbitGameTests.forceNether(dest, destination, true);
		ShipEntity[] moved = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(dest, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				helper.assertTrue(ServerShipAttachments.serverAttach(aboard, ship, feet, 0.0F, 0.0F), "joueur attaché");
				CargoContainerBlockEntity cargo = cargo(helper, ship, at);
				if (fullInventory) {
					for (int slot = 0; slot < 36; slot++) {
						aboard.getInventory().setItem(slot, new ItemStack(Items.DIRT, 64));
					}
				}
				helper.assertTrue(aboard.openMenu(cargo).isPresent() && aboard.containerMenu.stillValid(aboard), "conteneur ouvert à bord");
				helper.assertTrue(outside.openMenu(cargo).isPresent() && outside.containerMenu.stillValid(outside), "conteneur ouvert du sol");
				click(aboard, first, ContainerInput.PICKUP);
				click(outside, first + 1, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(iron(aboard.containerMenu.getCarried()), 64, "pile au curseur");
				helper.assertValueEqual(iron(outside), 64, "pile prise du sol");
				helper.assertValueEqual(iron(cargo), 512, "reste à bord");
				int aboardMenu = aboard.containerMenu.containerId;
				int outsideMenu = outside.containerMenu.containerId;

				moved[0] = ShipTransfer.transfer(ship, dest, destination, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				// Clics partis avant que les clients ne sachent : même tick, ancien menu.
				for (int slot = 2; slot < 6; slot++) {
					click(aboard, aboardMenu, 0, first + slot, ContainerInput.QUICK_MOVE);
					click(outside, outsideMenu, 0, first + slot, ContainerInput.QUICK_MOVE);
				}
			})
			.thenExecuteAfter(3, () -> {
				click(outside, outside.containerMenu.slots.size() > first + 6 ? first + 6 : 6, ContainerInput.QUICK_MOVE);
				int board = iron(cargo(helper, moved[0], at));
				int left = dropped(level, departure);
				int there = dropped(dest, moved[0].position());
				String where = "vaisseau " + board + ", passager " + iron(aboard) + ", joueur au sol " + iron(outside) + ", tombés au départ " + left
					+ ", tombés à l'arrivée " + there;
				helper.assertValueEqual(board + iron(aboard) + iron(outside) + left + there, 640, "total (" + where + ")");
				helper.assertValueEqual(board, 512, "contenu du vaisseau (" + where + ")");
				helper.assertValueEqual(left, 0, "lingots laissés dans l'ancien niveau (" + where + ")");
			})
			.thenExecute(() -> {
				level.getServer().getPlayerList().remove(aboard);
				level.getServer().getPlayerList().remove(outside);
				moved[0].discard();
				OrbitGameTests.forceNether(dest, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Copie d'arrivée ajoutée dans un chunk dont les entités ne sont pas encore visibles : le passage réussit ou est annulé, mais il
	 * reste un seul vaisseau, avec son pilote.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void arrivalInAHiddenChunkKeepsOneShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel dest = OrbitGameTests.nether(helper);
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		BlockPos cockpit = OrbitGameTests.local(helper, ship, new BlockPos(3, 2, 1));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		UUID uuid = ship.getUUID();
		OrbitGameTests.forceNether(dest, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(dest, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				helper.assertTrue(ship.trySeat(pilot, cockpit).consumesAction(), "pilote assis");
				ChunkPos chunk = ChunkPos.containing(BlockPos.containing(destination));
				var entities = ((ServerLevelEntitiesAccessor) dest).spacecraft$entityManager();
				entities.updateChunkStatus(chunk, Visibility.HIDDEN);
				try {
					ShipTransfer.transfer(ship, dest, destination, null);
				} finally {
					entities.updateChunkStatus(chunk, Visibility.TICKING);
				}
			})
			.thenExecuteAfter(5, () -> {
				String where = "départ " + level.getEntity(uuid) + ", arrivée " + dest.getEntity(uuid) + ", pilote en "
					+ pilot.level().dimension().identifier() + " sur " + pilot.getVehicle();
				helper.assertValueEqual(ships(level.getServer(), uuid), 1, "vaisseaux de cet identifiant (" + where + ")");
				helper.assertTrue(pilot.getVehicle() instanceof ShipEntity vehicle && !vehicle.isRemoved() && vehicle.getUUID().equals(uuid),
					"pilote séparé de son vaisseau : " + where);
			})
			.thenExecute(() -> {
				level.getServer().getPlayerList().remove(pilot);
				for (ServerLevel each : List.of(level, dest)) {
					if (each.getEntity(uuid) instanceof ShipEntity left) {
						left.discard();
					}
				}
				OrbitGameTests.forceNether(dest, destination, false);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau écrit au départ, passé dans l'End, puis déchargé là-bas alors que le chunk de départ reste chargé : sur disque, il n'est
	 * plus qu'à un endroit, ou le registre sait lequel est le bon. Un arrêt brutal ne doit pas en rendre deux.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void unloadedArrivalLeavesNoCopyAtTheDeparture(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel end = OrbitGameTests.end(helper);
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		UUID uuid = ship.getUUID();
		ChunkPos departure = ship.chunkPosition();
		ChunkPos arrival = ChunkPos.containing(BlockPos.containing(ARRIVAL_AT));
		OrbitGameTests.forceNether(end, ARRIVAL_AT, true);
		ShipEntity[] moved = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, ARRIVAL_AT), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				helper.assertTrue(PersistenceGameTests.onDisk(level, departure).contains(uuid), "vaisseau absent du disque au départ");
				moved[0] = ShipTransfer.transfer(ship, end, ARRIVAL_AT, null);
				helper.assertTrue(moved[0] != null, "transfert refusé");
				OrbitGameTests.forceNether(end, ARRIVAL_AT, false);
			})
			.thenWaitUntil(() -> {
				if (!moved[0].isRemoved()) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(moved[0].isRemoved(), "copie d'arrivée pas encore déchargée");
			})
			.thenExecuteAfter(3, () -> {
				boolean atDeparture = PersistenceGameTests.onDisk(level, departure).contains(uuid);
				boolean atArrival = PersistenceGameTests.onDisk(end, arrival).contains(uuid);
				boolean pending = ShipRegistry.get(level.getServer()).isTransitPending(uuid);
				helper.assertTrue(atArrival || atDeparture, "vaisseau nulle part sur disque");
				helper.assertFalse(atDeparture && atArrival && pending,
					"arrêt brutal ici : vaisseau sur disque au départ ET à l'arrivée, registre encore en attente");
			})
			.thenSucceed();
	}

	/**
	 * Objets pris à bord, puis déconnexion : le vaisseau sur disque ne les a plus (l'inventaire du joueur, lui, vient d'être écrit).
	 * Écran ouvert avant une sauvegarde, pile prise après : elle compte aussi.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void itemsTakenAboardAreWrittenWithTheLeavingPlayer(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		BlockPos at = OrbitGameTests.local(helper, ship, new BlockPos(1, 2, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "quit-" + UUID.randomUUID().toString()
			.substring(0, 6));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(player.openMenu(cargo(helper, ship, at)).isPresent(), "conteneur ouvert");
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				click(player, 0, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(iron(player), 64, "pile prise");
				level.getServer().getPlayerList().remove(player);
			})
			.thenExecuteAfter(2, () -> {
				int onDisk = ironOnDisk(helper, level, ship.chunkPosition(), ship.getUUID(), at);
				ship.discard();
				helper.assertValueEqual(onDisk, 576, "lingots du vaisseau sur disque (le joueur est parti avec 64)");
			})
			.thenSucceed();
	}

	/**
	 * Deux joueurs se servent dans le même conteneur ; l'un part, sa pile encore au curseur. Sur disque, le vaisseau, celui qui reste et
	 * celui qui part comptent ensemble 640 lingots : le vaisseau n'est pas écrit sans l'inventaire de celui qui reste.
	 */
	@GameTest(environment = MISC, maxTicks = 200)
	public void leavingPlayerIsWrittenWithTheOthersTrades(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		BlockPos at = OrbitGameTests.local(helper, ship, new BlockPos(1, 2, 1));
		String suffix = UUID.randomUUID().toString().substring(0, 6);
		ServerPlayer staying = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "stay-" + suffix);
		ServerPlayer leaving = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "gone-" + suffix);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				CargoContainerBlockEntity cargo = cargo(helper, ship, at);
				helper.assertTrue(staying.openMenu(cargo).isPresent() && leaving.openMenu(cargo).isPresent(), "conteneur ouvert deux fois");
				click(staying, 0, ContainerInput.QUICK_MOVE);
				click(leaving, 1, ContainerInput.PICKUP);
				helper.assertValueEqual(iron(staying), 64, "pile prise par celui qui reste");
				helper.assertValueEqual(iron(leaving.containerMenu.getCarried()), 64, "pile au curseur de celui qui part");
				level.getServer().getPlayerList().remove(leaving);
			})
			.thenExecuteAfter(2, () -> {
				int aboard = ironOnDisk(helper, level, ship.chunkPosition(), ship.getUUID(), at);
				int stays = ironOnDisk(level, staying);
				int leaves = ironOnDisk(level, leaving);
				int ground = dropped(level, leaving.position());
				level.getServer().getPlayerList().remove(staying);
				ship.discard();
				String where = "vaisseau " + aboard + ", resté " + stays + ", parti " + leaves + ", au sol " + ground;
				helper.assertValueEqual(aboard + stays + leaves, 640, "lingots sur disque (" + where + ")");
				helper.assertValueEqual(ground, 0, "pile du curseur tombée au départ (" + where + ")");
			})
			.thenSucceed();
	}

	/** Vaisseaux amarrés, chacun dans son chunk : l'un n'est pas écrit sans l'autre, qui échange avec lui par les connecteurs. */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void dockedShipsAreWrittenTogether(GameTestHelper helper) {
		writeOneOfTwoDockedShips(helper, DOCKED_AT, false);
	}

	/** Les mêmes, désamarrés avant l'écriture : ce qu'ils ont échangé n'est pas encore sur disque, ils restent liés. */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void undockedShipsAreStillWrittenTogether(GameTestHelper helper) {
		writeOneOfTwoDockedShips(helper, UNDOCKED_AT, true);
	}

	private static void writeOneOfTwoDockedShips(GameTestHelper helper, BlockPos at, boolean undock) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerPlayer player = undock ? ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "dock-" + UUID.randomUUID().toString()
			.substring(0, 6)) : null;
		OrbitGameTests.forceNether(end, Vec3.atCenterOf(at), true);
		ShipEntity[] ships = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, Vec3.atCenterOf(at)), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ships[0] = ShipEntity.create(end, DockingTests.simpleA(), at);
				ships[1] = ShipEntity.create(end, DockingTests.simpleB(), at.east(2));
				helper.assertTrue(end.addFreshEntity(ships[0]) && end.addFreshEntity(ships[1]), "ajout des vaisseaux");
				helper.assertTrue(!ships[0].chunkPosition().equals(ships[1].chunkPosition()), "précondition : deux chunks");
			})
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingService.get(end).lockForTests(ships[0], DockingTests.CONNECTOR_A, ships[1],
				DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.cluster(ships[0]) != null && DockingTests.cluster(ships[0]).size() == 2, "groupe pas encore formé"))
			.thenExecute(() -> {
				if (undock) {
					// Présent dans la dimension des vaisseaux : la demande d'un auteur parti ailleurs est abandonnée.
					player.teleport(new TeleportTransition(end, Vec3.atCenterOf(at.above(3)), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
					DockingService.get(end).requestToggle(ships[0].gridContext(), DockingTests.CONNECTOR_A, player);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(undock == (DockingTests.cluster(ships[0]) == null), "groupe pas encore défait"))
			.thenExecute(() -> {
				ChunkPos chunk = ships[1].chunkPosition();
				helper.assertTrue(!PersistenceGameTests.onDisk(end, chunk).contains(ships[1].getUUID()), "précondition : B pas encore sur disque");
				helper.assertTrue(ShipSaves.writeNow(ships[0]), "écriture immédiate refusée");
				boolean written = PersistenceGameTests.onDisk(end, chunk).contains(ships[1].getUUID());
				ships[0].discard();
				ships[1].discard();
				OrbitGameTests.forceNether(end, Vec3.atCenterOf(at), false);
				if (player != null) {
					end.getServer().getPlayerList().remove(player);
				}
				helper.assertTrue(written, "l'autre vaisseau est absent du disque");
			})
			.thenSucceed();
	}

	/**
	 * Deux vaisseaux touchés par le même joueur, l'un dans un niveau qui ne sauvegarde pas : l'autre est écrit quand même, tout de
	 * suite. Son échange n'est pas oublié : dès que c'est possible, ils sont écrits ensemble.
	 */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void unwritableExchangeNeverBlocksTheShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel end = OrbitGameTests.end(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "both-" + UUID.randomUUID().toString()
			.substring(0, 6));
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		OrbitGameTests.forceNether(end, BLOCKED_AT, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, BLOCKED_AT), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipEntity other = ShipEntity.create(end, DockingTests.simpleA(), BlockPos.containing(BLOCKED_AT));
				helper.assertTrue(end.addFreshEntity(other), "ajout du vaisseau");
				ShipSaves.touchedBy(player, ship);
				ShipSaves.touchedBy(player, other);
				boolean alone;
				// Même tick : aucun autre test ne voit ce réglage.
				end.noSave = true;
				try {
					alone = ShipSaves.writeNow(ship);
				} finally {
					end.noSave = false;
				}
				boolean onDisk = PersistenceGameTests.onDisk(level, ship.chunkPosition()).contains(ship.getUUID());
				boolean otherEarly = PersistenceGameTests.onDisk(end, other.chunkPosition()).contains(other.getUUID());
				boolean together = ShipSaves.writeNow(ship) && PersistenceGameTests.onDisk(end, other.chunkPosition()).contains(other.getUUID());
				ship.discard();
				other.discard();
				level.getServer().getPlayerList().remove(player);
				OrbitGameTests.forceNether(end, BLOCKED_AT, false);
				helper.assertTrue(alone && onDisk, "vaisseau bloqué par un échange lointain");
				helper.assertTrue(!otherEarly, "précondition : l'autre vaisseau n'est pas encore écrit");
				helper.assertTrue(together, "échange oublié après l'écriture stricte");
			})
			.thenSucceed();
	}

	/** Pile prise à bord, puis vaisseau détruit (effacé du disque aussitôt) : le joueur, resté, est écrit avec sa pile. */
	@GameTest(environment = MISC, maxTicks = 200)
	public void destroyedShipIsWrittenWithItsPlayers(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = OrbitGameTests.buildShip(helper);
		BlockPos at = OrbitGameTests.local(helper, ship, new BlockPos(1, 2, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "boom-" + UUID.randomUUID().toString()
			.substring(0, 6));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				helper.assertTrue(player.openMenu(cargo(helper, ship, at)).isPresent(), "conteneur ouvert");
				click(player, 0, ContainerInput.QUICK_MOVE);
				helper.assertValueEqual(iron(player), 64, "pile prise");
				helper.assertValueEqual(ironOnDisk(level, player), 0, "précondition : joueur pas encore écrit");
				ship.discard();
			})
			.thenExecuteAfter(2, () -> {
				int written = ironOnDisk(level, player);
				level.getServer().getPlayerList().remove(player);
				helper.assertValueEqual(written, 64, "lingots du joueur sur disque");
			})
			.thenSucceed();
	}

	/** Vaisseau touché par un joueur, puis déchargé, donc écrit par vanilla : le joueur, resté ailleurs, est écrit aussi. */
	@GameTest(environment = MISC, maxTicks = 2400)
	public void unloadedShipIsWrittenWithItsPlayers(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ServerLevel end = OrbitGameTests.end(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(0, 2, 1), "away-" + UUID.randomUUID().toString()
			.substring(0, 6));
		OrbitGameTests.forceNether(end, UNLOADED_AT, true);
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(end, UNLOADED_AT), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = ShipEntity.create(end, DockingTests.simpleA(), BlockPos.containing(UNLOADED_AT));
				helper.assertTrue(end.addFreshEntity(ship[0]) && ShipSaves.writeNow(ship[0]), "vaisseau ajouté et écrit");
				ShipSaves.touchedBy(player, ship[0]);
				player.getInventory().add(new ItemStack(Items.IRON_INGOT, 64));
				helper.assertValueEqual(ironOnDisk(level, player), 0, "précondition : joueur pas encore écrit");
				OrbitGameTests.forceNether(end, UNLOADED_AT, false);
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertTrue(ship[0].isRemoved(), "vaisseau pas encore déchargé");
			})
			.thenExecuteAfter(2, () -> {
				int written = ironOnDisk(level, player);
				level.getServer().getPlayerList().remove(player);
				helper.assertValueEqual(written, 64, "lingots du joueur sur disque");
			})
			.thenSucceed();
	}

	/** Bloc du vaisseau meulé, puis déconnexion : le joueur part avec les composants, le vaisseau sur disque ne les a plus. */
	@GameTest(environment = MISC, maxTicks = 200)
	public void workAboardIsWrittenWithTheLeavingPlayer(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		BlockPos local = ShipInteractGameTests.local(helper, ship, new BlockPos(4, 1, 3));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ShipSaves.writeNow(ship), "écriture immédiate refusée");
				ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(local.above().west(2)), -90.0F, 40.0F);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
				ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), level.getGameTime(), local, Direction.UP, Vec3.atCenterOf(local).add(0.0, 0.5, 0.0)));
				HandToolGameTests.useTick(player, 0);
				helper.assertTrue(ship.getConstructionState(local) != null, "précondition : bloc meulé");
				CompoundTag before = PersistenceGameTests.entityOnDisk(level, ship.chunkPosition(), ship.getUUID());
				helper.assertTrue(before != null && OrbitGameTests.load(helper, level, before).getConstructionState(local) == null,
					"précondition : bloc encore intact sur disque");
				level.getServer().getPlayerList().remove(player);
			})
			.thenExecuteAfter(2, () -> {
				CompoundTag after = PersistenceGameTests.entityOnDisk(level, ship.chunkPosition(), ship.getUUID());
				ConstructionState memory = ship.getConstructionState(local);
				ship.discard();
				helper.assertTrue(after != null, "vaisseau absent du disque");
				helper.assertValueEqual(OrbitGameTests.load(helper, level, after).getConstructionState(local), memory, "bloc sur disque");
			})
			.thenSucceed();
	}

	private static int ironOnDisk(GameTestHelper helper, ServerLevel level, ChunkPos chunk, UUID uuid, BlockPos at) {
		var found = PersistenceGameTests.entityOnDisk(level, chunk, uuid);
		helper.assertTrue(found != null, "vaisseau absent du disque");
		return OrbitGameTests.cargoCount(OrbitGameTests.load(helper, level, found), at);
	}

	/** Lingots de l'inventaire de ce joueur dans son fichier. */
	static int ironOnDisk(ServerLevel level, ServerPlayer player) {
		return level.getServer().getPlayerList().loadPlayerData(new NameAndId(player.getGameProfile())).stream()
			.flatMap(root -> root.getListOrEmpty("Inventory").compoundStream())
			.filter(item -> item.getStringOr("id", "").equals("minecraft:iron_ingot")).mapToInt(item -> item.getIntOr("count", 0)).sum();
	}

	// --- Menu K ----------------------------------------------------------------------------------------------------------

	/** Ouvre par le terminal (K) ancré en {@code anchor} le conteneur {@code cargo}, hors de portée de main. */
	private static void openFromTerminal(GameTestHelper helper, ServerPlayer player, BlockPos anchor, CargoContainerBlockEntity cargo) {
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(anchor, Direction.UP, Vec3.atCenterOf(anchor))), "terminal ouvert");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(player.containerMenu.containerId, cargo.blockId(),
			TerminalEditPayload.OPEN_SCREEN, "")), TerminalService.Outcome.CHANGED, "conteneur ouvert par le terminal");
		helper.assertTrue(!player.containerMenu.slots.isEmpty() && player.containerMenu.stillValid(player), "menu du conteneur");
		helper.assertTrue(player.distanceToSqr(Vec3.atCenterOf(cargo.getBlockPos())) > 100.0, "conteneur hors de portée de main");
	}

	/**
	 * Base plus longue que la zone chargée du joueur : le chunk du conteneur ouvert par K devient inaccessible. Un clic qui arrive
	 * juste après ne sort plus rien. Sinon le retrait n'est jamais écrit, et le conteneur revient plein au rechargement.
	 */
	@GameTest(environment = REMOTE, maxTicks = 4000)
	public void remoteCargoInAnUnloadingChunkNeverDuplicates(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), "far-" + UUID.randomUUID().toString()
			.substring(0, 6));
		BlockPos anchor = BlockPos.containing(BASE_AT);
		int first = anchor.getX() >> 4;
		int z = anchor.getZ() >> 4;
		int last = first + end.getServer().getPlayerList().getViewDistance() + 6;
		BlockPos cargoAt = new BlockPos((last << 4) + 8, anchor.getY(), anchor.getZ());
		for (int x = first; x <= last; x++) {
			end.setChunkForced(x, z, true);
			end.getChunk(x, z);
		}
		CargoContainerBlockEntity[] cargo = new CargoContainerBlockEntity[1];
		int[] taken = new int[1];
		boolean[] clicked = new boolean[1];
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				for (int x = anchor.getX(); x < cargoAt.getX(); x++) {
					end.setBlock(new BlockPos(x, anchor.getY(), anchor.getZ()), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				end.setBlock(anchor.above(), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
				end.setBlock(anchor.above().east(), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), Block.UPDATE_ALL);
				end.setBlock(cargoAt, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
				cargo[0] = (CargoContainerBlockEntity) end.getBlockEntity(cargoAt);
				for (int slot = 0; slot < 10; slot++) {
					cargo[0].setItem(slot, new ItemStack(Items.IRON_INGOT, 64));
				}
				player.teleportTo(end, anchor.getX() + 0.5, anchor.getY() + 2.0, anchor.getZ() + 1.5, java.util.Set.of(), 0.0F, 0.0F, true);
				ShipAttachGameTests.acceptTeleport(player);
				player.setNoGravity(true);
			})
			.thenExecuteAfter(30, () -> {
				openFromTerminal(helper, player, anchor.above(), cargo[0]);
				// Seul le conteneur garde son bout de base chargé ; le chunk vient d'être sauvegardé (toutes les 10 s au plus en jeu).
				end.setChunkForced(last - 1, z, false);
				end.setChunkForced(last - 2, z, false);
				end.save(null, true, false);
			})
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(end.isLoaded(cargoAt), "précondition : conteneur chargé");
				helper.assertTrue(player.containerMenu.stillValid(player), "précondition : menu encore ouvert");
				// Un tube cassé ailleurs dans la base : sa grille est refaite, et ne le sera plus avant 10 ticks.
				end.setBlock(anchor.above().east(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			})
			.thenExecuteAfter(2, () -> end.setChunkForced(last, z, false))
			.thenWaitUntil(() -> helper.assertTrue(!end.isLoaded(cargoAt), "chunk du conteneur encore accessible"))
			.thenExecute(() -> {
				helper.assertTrue(!cargo[0].isRemoved(), "précondition : conteneur encore en mémoire");
				click(player, 0, ContainerInput.QUICK_MOVE);
				taken[0] = iron(player);
				// Les convoyeurs non plus : la grille référence encore ce conteneur quelques ticks.
				StaticGrid grid = StaticGridManager.get(end).gridAt(cargoAt);
				helper.assertTrue(grid != null && grid.conveyorNetwork(cargoAt) != null, "précondition : conteneur encore dans son réseau");
				SimpleContainer sink = new SimpleContainer(1);
				helper.assertValueEqual(grid.conveyorNetwork(cargoAt).pull(stack -> true, 10, null, sink, 0, 1), 0, "tiré par les convoyeurs");
				helper.assertValueEqual(grid.conveyorNetwork(cargoAt).push(new ItemStack(Items.DIRT, 10), null).getCount(), 10, "poussé par les convoyeurs");
				clicked[0] = true;
				end.getServer().getPlayerList().remove(player);
				for (int x = first; x <= last; x++) {
					end.setChunkForced(x, z, false);
				}
			})
			.thenWaitUntil(() -> {
				if (!cargo[0].isRemoved()) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(cargo[0].isRemoved(), "conteneur pas encore déchargé");
			})
			.thenWaitUntil(() -> {
				end.setChunkForced(last, z, true);
				end.getChunk(last, z);
				helper.assertTrue(end.getBlockEntity(cargoAt) instanceof CargoContainerBlockEntity, "conteneur pas encore relu");
			})
			.thenExecute(() -> {
				int back = iron((CargoContainerBlockEntity) end.getBlockEntity(cargoAt));
				end.setBlock(cargoAt, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				end.setChunkForced(last, z, false);
				helper.assertTrue(clicked[0], "clic joué");
				helper.assertValueEqual(back + taken[0], 640, "total après rechargement (conteneur " + back + ", joueur " + taken[0] + ")");
			})
			.thenSucceed();
	}

	/** Mort avec une pile au curseur, prise dans un conteneur ouvert par K hors de portée : la pile n'est pas perdue. */
	@GameTest(maxTicks = 200)
	public void carriedStackFromARemoteCargoSurvivesDeath(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos anchor = new BlockPos(0, 1, 0);
		BlockPos far = new BlockPos(0, 14, 0);
		for (int y = 1; y < 14; y++) {
			helper.setBlock(new BlockPos(0, y, 0), y == 1 ? ModBlocks.BATTERY : ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(far, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(far, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.IRON_INGOT, 64));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), "dead-" + UUID.randomUUID().toString()
			.substring(0, 6));
		ServerPlayer[] back = new ServerPlayer[1];
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				openFromTerminal(helper, player, helper.absolutePos(anchor), cargo);
				click(player, 0, ContainerInput.PICKUP);
				helper.assertValueEqual(iron(player.containerMenu.getCarried()), 64, "pile au curseur");
				player.kill(level);
				helper.assertTrue(player.isDeadOrDying(), "joueur mort");
			})
			.thenExecuteAfter(5, () -> back[0] = level.getServer().getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED))
			.thenExecuteAfter(2, () -> {
				int ground = dropped(level, Vec3.atCenterOf(helper.absolutePos(anchor)));
				int total = iron(cargo) + iron(back[0]) + ground;
				String where = "conteneur " + iron(cargo) + ", joueur " + iron(back[0]) + ", au sol " + ground;
				level.getServer().getPlayerList().remove(back[0]);
				helper.assertValueEqual(total, 64, "total (" + where + ")");
			})
			.thenSucceed();
	}
}
