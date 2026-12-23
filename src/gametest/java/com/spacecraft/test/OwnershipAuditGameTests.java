package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.HangarShutterGroups;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupService;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.GridRights;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridSlots;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.ScriptError;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAnchor;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.respawn.RespawnService;
import com.spacecraft.test.OwnershipGameTests.Cast;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Audit de sécurité du 2026-12-05, lot B (propriété et droits ; docs/OWNERSHIP.md) : A propriétaire, B non allié, C allié de A,
 * O opérateur ({@link OwnershipGameTests#cast}). Protection active sauf mention ({@code ship_protection_off} : comme en solo).
 * <ul>
 *   <li>2.C1 : un vaisseau public ne s'accroche à un vaisseau possédé que sous un pilote allié du propriétaire, et l'étranger
 *       qui le pilote ensuite ne commande pas le groupe (fusion forcée : {@code ShipMergeGameTests}) ;</li>
 *   <li>2.M1, 4.M5 : un connecteur du monde ne se verrouille que pour les alliés de son poseur (automates compris), qui le
 *       libère ; un connecteur public suit les mods de protection ;</li>
 *   <li>2.H1, 4.B11 : les groupes de portes et de caissons ne prennent pas la porte d'un non-allié ; le rideau ne remplit pas une
 *       case protégée contre le poseur du caisson ;</li>
 *   <li>2.H2 : le lien de réapparition se rompt quand le joueur n'a plus accès à la station (vaisseau déchargé et reconnexion
 *       compris) ;</li>
 *   <li>2.B1, 2.B2 : l'agent d'une grille n'est jamais opérateur ; le faux joueur d'un autre mod ne pose que des blocs publics ;</li>
 *   <li>2.B5 : un pseudo repris par un autre compte n'hérite pas de l'équipe d'un propriétaire hors ligne ;</li>
 *   <li>2.B6 : le terminal signale les blocs d'autrui, un opérateur en reprend la propriété ;</li>
 *   <li>6.B3 : bilan d'une grille ({@code /spacecraft grid info}) réservé à qui a un droit sur elle (règle monotone) ; un
 *       programme lit toujours celui de sa grille ;</li>
 *   <li>solo inchangé (protection coupée).</li>
 * </ul>
 */
public class OwnershipAuditGameTests {
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final String PROTECTION_OFF = TopologyTests.PROTECTION_OFF;
	/** Gravité active, protection par défaut (active sur le serveur de test, comme sur un serveur dédié). */
	private static final String GRAVITY = "spacecraft-test:ship_gravity";
	private static final String DOCK_DENIED = "message.spacecraft.dock.denied";
	private static final String GRID_NONE = "command.spacecraft.grid.none";
	private static final String GRID_HEADER = "command.spacecraft.grid.header";
	/** Siège de pilotage du vaisseau public des tests d'amarrage (sur l'armure, derrière le connecteur). */
	private static final BlockPos SEAT = new BlockPos(1, 1, 0);

	/** « Mod de protection » de test : position monde → seul joueur qui peut y agir (claim). */
	private static final Map<BlockPos, UUID> CLAIMS = new ConcurrentHashMap<>();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			UUID claim = CLAIMS.get(hit.getBlockPos());
			return claim != null && !claim.equals(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS;
		});
	}

	// --- Aides -----------------------------------------------------------------------------------------------

	private static Cast cast(GameTestHelper helper) {
		return OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7));
	}

	/** Mise en place d'un test : le scénario se referme si elle échoue. */
	private static <T> T setup(GameTestHelper helper, Cast cast, Supplier<T> body) {
		try {
			return body.get();
		} catch (RuntimeException | Error failure) {
			cast.close(helper);
			throw failure;
		}
	}

	private static void own(SEBlockEntity block, ServerPlayer player) {
		block.setPlacer(player.getUUID(), player.getScoreboardName());
	}

	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos, ServerPlayer placer) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		if (placer != null) {
			own(battery, placer);
		}
		return battery;
	}

	private static BlockState facing(net.minecraft.world.level.block.Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	/** Vaisseau public des tests d'amarrage : connecteur vers l'ouest, armure, siège de pilotage. */
	private static ShipBlockStorage pilotedShip() {
		return DockingTests.blocks(DockingTests.CONNECTOR_B, DockingTests.connector(Direction.WEST), new BlockPos(1, 0, 0), TopologyTests.armor(),
			SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
	}

	private static int execute(GameTestHelper helper, CommandSourceStack source, String command) {
		try {
			return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
		} catch (CommandSyntaxException refused) {
			return -1;
		}
	}

	/** Vaisseau de A : plancher 3 × 3, salle médicale (vers le nord) en {@code room}, batterie chargée à côté. */
	private static ShipEntity roomShip(GameTestHelper helper, Cast cast, BlockPos room) {
		for (int x = 1; x <= 3; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(room, facing(ModBlocks.MEDICAL_ROOM, Direction.NORTH));
		battery(helper, new BlockPos(3, 2, 3), null);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity assembled = result.ship();
		cast.later(assembled, assembled::discard);
		assembled.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		return assembled;
	}

	/** Vaisseau déchargé avec son chunk (entrée du registre à jour) ; renvoie sa sauvegarde. */
	private static CompoundTag unload(GameTestHelper helper, ShipEntity ship) {
		ShipRegistry.get(helper.getLevel().getServer()).update(ship);
		CompoundTag saved = TopologyTests.save(helper, ship);
		ship.remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
		return saved;
	}

	/** Vaisseau rechargé depuis sa sauvegarde, retiré à la fermeture du scénario. */
	private static ShipEntity reload(GameTestHelper helper, Cast cast, CompoundTag saved) {
		ShipEntity ship = TopologyTests.read(helper, saved);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "vaisseau rechargé");
		return cast.later(ship, ship::discard);
	}

	/** Le joueur est-il attaché au vaisseau {@code ship} ? */
	private static boolean aboard(ServerPlayer player, ShipEntity ship) {
		ShipAttachment attachment = ShipAttachable.of(player);
		return attachment != null && attachment.shipId == ship.getId();
	}

	/**
	 * Entrée de pilotage non numérotée (appliquée tout de suite), comme dans {@code CrewSeatGameTests} : vers le haut et vers
	 * l'avant (un propulseur tourné vers le bas suffit à faire monter le vaisseau).
	 */
	private static void pilot(ServerPlayer player, ShipEntity ship) {
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), new PilotInput(0.0F, 1.0F, 1.0F, 0.0F, 0.0F, 0.0F), 0));
	}

	private static CommandSourceStack operatorSource(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		return level.getServer().createCommandSourceStack().withLevel(level).withSuppressedOutput();
	}

	private static String coords(GameTestHelper helper, BlockPos relative) {
		BlockPos pos = helper.absolutePos(relative);
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	// --- 2.C1 : amarrage d'un vaisseau public ------------------------------------------------------------------

	/**
	 * Vaisseau de A (sans verrouillage automatique) et vaisseau public dont le connecteur se verrouille tout seul : piloté par B,
	 * il ne s'accroche pas (avant l'audit : « sans propriétaire = allié ») ; piloté par C, allié de A, il s'accroche.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void publicShipDocksOnlyUnderAnAlliedPilot(GameTestHelper helper) {
		Cast cast = cast(helper);
		DockingTests.Pair pair = setup(helper, cast, () -> {
			DockingTests.Pair spawned = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), pilotedShip(),
				new Vector3d(0.2, 0.0, 0.0), 0.0);
			cast.later(spawned, () -> {
				spawned.a().discard();
				spawned.b().discard();
			});
			spawned.a().setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			DockingTests.connectorEntity(spawned.b(), DockingTests.CONNECTOR_B).setAutoLock(true);
			return spawned;
		});
		helper.startSequence()
			.thenExecuteAfter(3, cast.guard(helper, () ->
				helper.assertValueEqual(pair.b().trySeat(cast.b, SEAT), InteractionResult.SUCCESS, "B aux commandes du vaisseau public")))
			.thenExecuteAfter(12, cast.guard(helper, () -> {
				helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(),
					"un vaisseau public piloté par un étranger s'est accroché au vaisseau de A");
				helper.assertTrue(DockingTests.docking(helper).isReady(pair.b(), DockingTests.CONNECTOR_B), "connecteurs prêts");
				cast.b.stopRiding();
			}))
			.thenExecuteAfter(2, cast.guard(helper, () ->
				helper.assertValueEqual(pair.b().trySeat(cast.c, SEAT), InteractionResult.SUCCESS, "C aux commandes")))
			.thenExecuteAfter(20, cast.last(helper, () -> {
				helper.assertTrue(DockingTests.linked(pair.a(), DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR),
					"allié de A aux commandes : verrouillage automatique");
				cast.c.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Le consentement ne vaut qu'au verrouillage, avec gravité (lot {@code ship_gravity}, protection active comme sur un serveur) :
	 * le remorqueur public P (siège de pilotage, propulseur atmosphérique vers le bas, batterie) porte le cargo de A, sans poste,
	 * accroché par C. C se lève, B (étranger) s'assoit dans P et pousse pendant 30 ticks : P reste membre de commande (sans lui, le
	 * groupe tomberait : plus d'amortisseurs), mais l'entrée de B est remise à zéro à chaque tick ; le groupe ne descend pas et
	 * ne bouge pas sous ses commandes, et B est prévenu.
	 */
	@GameTest(environment = GRAVITY, maxTicks = 120)
	public void strangerInADockedPublicShipDoesNotTowTheOwnedOne(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos seat = new BlockPos(3, 6, 3);
		BlockPos tugConnector = seat.west();
		BlockPos cargoConnector = seat.west(2);
		BlockPos[] seatLocal = new BlockPos[1];
		DockingTests.Pair pair = setup(helper, cast, () -> {
			helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "protection active sur le serveur de test");
			helper.setBlock(seat, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
			helper.setBlock(seat.below(), AtmoThrusters.state(Direction.DOWN));
			helper.setBlock(seat.east(), ModBlocks.BATTERY);
			helper.getBlockEntity(seat.east(), BatteryBlockEntity.class).setStored(1.0);
			helper.setBlock(tugConnector, DockingTests.connector(Direction.WEST));
			ShipOperationResult tugResult = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(seat));
			helper.assertTrue(tugResult.success(), "assemblage du remorqueur refusé : " + tugResult.message().getString());
			ShipEntity tug = cast.later(tugResult.ship(), tugResult.ship()::discard);
			helper.assertTrue(tug.owner() == null, "remorqueur public");
			seatLocal[0] = GasGameTests.local(helper, tug, seat);
			BlockPos tugConnectorLocal = GasGameTests.local(helper, tug, tugConnector);
			helper.setBlock(cargoConnector, DockingTests.connector(Direction.EAST));
			helper.setBlock(cargoConnector.west(), ModBlocks.LIGHT_ARMOR_BLOCK);
			ShipOperationResult cargoResult = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cargoConnector));
			helper.assertTrue(cargoResult.success(), "assemblage du cargo refusé : " + cargoResult.message().getString());
			ShipEntity cargo = cast.later(cargoResult.ship(), cargoResult.ship()::discard);
			cargo.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			helper.assertValueEqual(DockingTests.docking(helper).lockForTests(cargo, GasGameTests.local(helper, cargo, cargoConnector), tug,
				tugConnectorLocal), DockingService.LockResult.LOCKED, "C accroche le remorqueur public au cargo de A");
			return new DockingTests.Pair(cargo, tug);
		});
		ShipEntity cargo = pair.a();
		ShipEntity tug = pair.b();
		Vector3d before = new Vector3d();
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () ->
				helper.assertValueEqual(tug.trySeat(cast.c, seatLocal[0]), InteractionResult.SUCCESS, "C aux commandes du remorqueur")))
			.thenExecuteAfter(15, cast.guard(helper, () -> {
				ShipCluster cluster = DockingTests.cluster(tug);
				helper.assertTrue(cluster != null && cluster.controlMember() == tug, "C, allié de A, commande le groupe : " + cluster);
				cast.c.stopRiding();
				helper.assertValueEqual(tug.trySeat(cast.b, seatLocal[0]), InteractionResult.SUCCESS, "B s'assoit dans le remorqueur public");
				before.set(cargo.getTransform().position());
			}))
			.thenExecuteFor(30, () -> pilot(cast.b, tug))
			.thenExecute(cast.last(helper, () -> {
				Vector3d moved = new Vector3d(cargo.getTransform().position()).sub(before);
				helper.assertTrue(moved.y > -0.1, String.format(Locale.ROOT, "le groupe descend : %.3f", moved.y));
				helper.assertTrue(moved.length() < 0.1, String.format(Locale.ROOT, "B remorque le cargo de A : %.3f", moved.length()));
				ShipCluster cluster = DockingTests.cluster(tug);
				helper.assertTrue(cluster != null && cluster.controlMember() == tug && tug.isFlightControlActive(),
					"le groupe a perdu son membre de commande (amortisseurs) : " + cluster);
				helper.assertTrue(tug.control().inputAt(helper.getLevel().getGameTime()).isZero(), "entrée de B gardée");
				helper.assertTrue(cast.b.heard(DockingService.BARRED_MESSAGE), "B n'est pas prévenu : " + cast.b.messages);
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Piloter son vaisseau ne vaut pas accord pour tout vaisseau public qui le touche : A aux commandes du sien (connecteur sans
	 * verrouillage automatique), un vaisseau public sans pilote en verrouillage automatique ne s'y accroche pas.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void ownersPilotDoesNotConsentToAnyPublicShip(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos ownSeat = new BlockPos(0, 1, 0);
		DockingTests.Pair pair = setup(helper, cast, () -> {
			ShipBlockStorage owned = DockingTests.simpleA();
			owned.setBlockState(ownSeat, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
			DockingTests.Pair spawned = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), owned, DockingTests.simpleB(),
				new Vector3d(0.2, 0.0, 0.0), 0.0);
			cast.later(spawned, () -> {
				spawned.a().discard();
				spawned.b().discard();
			});
			spawned.a().setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			DockingTests.connectorEntity(spawned.b(), DockingTests.CONNECTOR_B).setAutoLock(true);
			return spawned;
		});
		helper.startSequence()
			.thenExecuteAfter(3, cast.guard(helper, () ->
				helper.assertValueEqual(pair.a().trySeat(cast.a, ownSeat), InteractionResult.SUCCESS, "A aux commandes de son vaisseau")))
			.thenExecuteAfter(15, cast.last(helper, () -> {
				helper.assertTrue(!pair.a().dock().hasLinks() && !pair.b().dock().hasLinks(),
					"un vaisseau public sans pilote s'est accroché au vaisseau piloté par A");
				helper.assertTrue(DockingTests.docking(helper).isReady(pair.b(), DockingTests.CONNECTOR_B), "connecteurs prêts");
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- 2.M1, 4.M5 : connecteur du monde --------------------------------------------------------------------------

	/**
	 * Connecteur du monde posé par A, vaisseau public en verrouillage automatique : B aux commandes ne le verrouille ni à la main
	 * (refus au nom de A) ni automatiquement ; C, allié de A, aux commandes : verrouillage automatique.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void worldConnectorLocksOnlyForPlacerAllies(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos station = new BlockPos(2, 2, 3);
		ShipEntity ship = setup(helper, cast, () -> {
			helper.setBlock(station, DockingTests.connector(Direction.EAST));
			own(helper.getBlockEntity(station, ConnectorBlockEntity.class), cast.a);
			ShipEntity spawned = DockingTests.spawn(helper, pilotedShip(), new BlockPos(3, 2, 3));
			cast.later(spawned, spawned::discard);
			spawned.setPose(new Vector3d(spawned.getTransform().position()).add(0.25, 0.0, -0.1), spawned.getTransform().rotation());
			DockingTests.connectorEntity(spawned, DockingTests.CONNECTOR_B).setAutoLock(true);
			return spawned;
		});
		helper.startSequence()
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertValueEqual(ship.trySeat(cast.b, SEAT), InteractionResult.SUCCESS, "B aux commandes");
				helper.assertTrue(!ship.dock().hasLinks(), "vaisseau public verrouillé au connecteur de A avant tout pilote");
				helper.assertTrue(DockingTests.docking(helper).isReady(ship, DockingTests.CONNECTOR_B), "connecteurs prêts");
				DockingTests.docking(helper).requestToggle(ship.gridContext(), DockingTests.CONNECTOR_B, cast.b);
			}))
			.thenExecuteAfter(10, cast.guard(helper, () -> {
				helper.assertTrue(!ship.dock().hasLinks(), "vaisseau d'un étranger verrouillé au connecteur de A");
				helper.assertTrue(helper.getBlockState(station).getValue(ConnectorBlock.LINK) != ConnectorBlock.LinkState.LOCKED,
					"connecteur du monde verrouillé");
				helper.assertTrue(cast.b.denied(DOCK_DENIED, cast.a.getScoreboardName()), "refus au nom de A : " + cast.b.overlays);
				cast.b.stopRiding();
			}))
			.thenExecuteAfter(2, cast.guard(helper, () ->
				helper.assertValueEqual(ship.trySeat(cast.c, SEAT), InteractionResult.SUCCESS, "C aux commandes")))
			.thenExecuteAfter(20, cast.last(helper, () -> {
				helper.assertValueEqual(helper.getBlockState(station).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
					"allié de A aux commandes : verrouillage automatique");
				cast.c.stopRiding();
			}))
			.thenSucceed();
	}

	/** Vaisseau de B verrouillé au connecteur du monde de A (avant l'audit, ou par un opérateur) : A libère son connecteur. */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void worldConnectorPlacerUnlocksAForeignShip(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos station = new BlockPos(2, 2, 3);
		ShipEntity ship = setup(helper, cast, () -> {
			helper.setBlock(station, DockingTests.connector(Direction.EAST));
			own(helper.getBlockEntity(station, ConnectorBlockEntity.class), cast.a);
			ShipEntity spawned = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)),
				new BlockPos(3, 2, 3));
			cast.later(spawned, spawned::discard);
			spawned.setPose(new Vector3d(spawned.getTransform().position()).add(0.25, 0.0, -0.1), spawned.getTransform().rotation());
			spawned.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
			return spawned;
		});
		BlockPos absolute = helper.absolutePos(station);
		helper.startSequence()
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				DockingService docking = DockingTests.docking(helper);
				helper.assertValueEqual(docking.lockForTests(null, absolute, ship, DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED,
					"verrouillage de départ");
				docking.requestToggle(ConstructionTests.context(helper, station), absolute, cast.a);
			}))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!ship.dock().hasLinks(), "le poseur du connecteur n'a pas pu le libérer : " + cast.a.overlays);
				helper.assertTrue(helper.getBlockState(station).getValue(ConnectorBlock.LINK) != ConnectorBlock.LinkState.LOCKED,
					"connecteur du monde encore verrouillé");
			}))
			.thenSucceed();
	}

	/**
	 * 2.M1 : l'automate (agent de grille) de C, allié de A, verrouille un vaisseau public au connecteur du monde de A — un faux
	 * joueur n'a pas d'équipe vanilla, les UUID sont comparés ; l'automate de B, non.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void alliedAutomatonLocksTheWorldConnector(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos station = new BlockPos(2, 2, 3);
		ShipEntity ship = setup(helper, cast, () -> {
			helper.setBlock(station, DockingTests.connector(Direction.EAST));
			own(helper.getBlockEntity(station, ConnectorBlockEntity.class), cast.a);
			ShipEntity spawned = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)),
				new BlockPos(3, 2, 3));
			cast.later(spawned, spawned::discard);
			spawned.setPose(new Vector3d(spawned.getTransform().position()).add(0.25, 0.0, -0.1), spawned.getTransform().rotation());
			return spawned;
		});
		BlockPos absolute = helper.absolutePos(station);
		helper.startSequence()
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertTrue(DockingTests.docking(helper).isReady(ship, DockingTests.CONNECTOR_B), "connecteurs prêts");
				FakePlayer stranger = GridAgent.fakePlayer(helper.getLevel(), cast.b.getUUID(), "");
				DockingTests.docking(helper).requestToggle(ConstructionTests.context(helper, station), absolute, stranger);
			}))
			.thenExecuteAfter(5, cast.guard(helper, () -> {
				helper.assertTrue(!ship.dock().hasLinks(), "l'automate de B a verrouillé le connecteur de A");
				FakePlayer ally = GridAgent.fakePlayer(helper.getLevel(), cast.c.getUUID(), "");
				DockingTests.docking(helper).requestToggle(ConstructionTests.context(helper, station), absolute, ally);
			}))
			.thenExecuteAfter(5, cast.last(helper, () ->
				helper.assertValueEqual(helper.getBlockState(station).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
					"automate de C, allié de A : connecteur verrouillé")))
			.thenSucceed();
	}

	/**
	 * 4.M5 : connecteur du monde public, vaisseau de A en verrouillage automatique : la case du connecteur protégée contre A
	 * (claim de B) refuse le verrouillage ; protégée pour A, il se fait (mods de protection consultés au nom de l'agent du
	 * propriétaire du vaisseau).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void publicWorldConnectorAsksTheClaims(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos station = new BlockPos(2, 2, 3);
		BlockPos absolute = helper.absolutePos(station);
		ShipEntity ship = setup(helper, cast, () -> {
			helper.setBlock(station, DockingTests.connector(Direction.EAST));
			cast.later(absolute, () -> CLAIMS.remove(absolute));
			CLAIMS.put(absolute, cast.b.getUUID());
			ShipEntity spawned = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)),
				new BlockPos(3, 2, 3));
			cast.later(spawned, spawned::discard);
			spawned.setPose(new Vector3d(spawned.getTransform().position()).add(0.25, 0.0, -0.1), spawned.getTransform().rotation());
			spawned.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			DockingTests.connectorEntity(spawned, DockingTests.CONNECTOR_B).setAutoLock(true);
			return spawned;
		});
		helper.startSequence()
			.thenExecuteAfter(15, cast.guard(helper, () -> {
				helper.assertTrue(!ship.dock().hasLinks(), "connecteur public verrouillé malgré le claim de B");
				helper.assertTrue(DockingTests.docking(helper).isReady(ship, DockingTests.CONNECTOR_B), "connecteurs prêts");
				CLAIMS.put(absolute, cast.a.getUUID());
			}))
			.thenExecuteAfter(15, cast.last(helper, () ->
				helper.assertValueEqual(helper.getBlockState(station).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
					"claim de A : connecteur public verrouillé")))
			.thenSucceed();
	}

	// --- 2.H1, 4.B11 : portes et caissons ------------------------------------------------------------------------

	/**
	 * Trois portes coulissantes côte à côte : celle de A au milieu, celle de B à gauche, une publique à droite. Le groupe de A
	 * prend la publique, pas celle de B ; celui de B reste seul ; la publique ne prend pas la porte de A ; le clic de A n'ouvre
	 * pas la porte de B. Porte de B passée à C (allié) : le groupe de A la prend.
	 */
	@GameTest(maxTicks = 40)
	public void doorGroupsSkipForeignDoors(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos left = new BlockPos(2, 2, 3);
		BlockPos middle = new BlockPos(3, 2, 3);
		BlockPos right = new BlockPos(4, 2, 3);
		setup(helper, cast, () -> {
			for (BlockPos pos : List.of(left, middle, right)) {
				helper.setBlock(pos, facing(ModBlocks.SLIDING_DOOR, Direction.SOUTH));
			}
			own(helper.getBlockEntity(middle, SEBlockEntity.class), cast.a);
			own(helper.getBlockEntity(left, SEBlockEntity.class), cast.b);
			return null;
		});
		helper.runAfterDelay(1, cast.last(helper, () -> {
			GridContext context = ConstructionTests.context(helper, middle);
			BlockPos absLeft = helper.absolutePos(left);
			BlockPos absMiddle = helper.absolutePos(middle);
			BlockPos absRight = helper.absolutePos(right);
			List<BlockPos> group = DoorGroups.collect(context, absMiddle);
			helper.assertTrue(group.size() == 2 && group.contains(absRight) && !group.contains(absLeft), "groupe de A : " + group);
			helper.assertValueEqual(DoorGroups.collect(context, absLeft), List.of(absLeft), "groupe de B");
			helper.assertValueEqual(DoorGroups.collect(context, absRight), List.of(absRight), "groupe de la porte publique");
			BlockState state = context.getBlockState(absMiddle);
			((SlidingDoorBlock) state.getBlock()).useInGrid(context, state, absMiddle, cast.a,
				new BlockHitResult(Vec3.atCenterOf(absMiddle), Direction.SOUTH, absMiddle, false));
			helper.assertTrue(helper.getBlockState(middle).getValue(SlidingDoorBlock.OPEN) && helper.getBlockState(right).getValue(SlidingDoorBlock.OPEN),
				"porte de A et porte publique ouvertes");
			helper.assertFalse(helper.getBlockState(left).getValue(SlidingDoorBlock.OPEN), "le clic de A a ouvert la porte de B");
			own(helper.getBlockEntity(left, SEBlockEntity.class), cast.c);
			helper.assertValueEqual(DoorGroups.collect(context, absMiddle).size(), 3, "porte d'un allié dans le groupe de A");
			helper.succeed();
		}));
	}

	/**
	 * Trois caissons côte à côte (porte large) : celui de A au milieu, celui de B à gauche, un public à droite. Le clic de A ferme
	 * le sien et le public, pas celui de B ; caisson de B passé à C (allié) : les trois se ferment ensemble.
	 */
	@GameTest(maxTicks = 300)
	public void shutterGroupsSkipForeignCaissons(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos left = new BlockPos(2, 6, 3);
		BlockPos caisson = HangarShutterGameTests.CAISSON;
		BlockPos right = new BlockPos(4, 6, 3);
		setup(helper, cast, () -> {
			for (BlockPos member : List.of(left, caisson, right)) {
				HangarShutterGameTests.setShutter(helper, member, ShutterOrientation.DOWN_Z);
			}
			own(HangarShutterGameTests.entity(helper, caisson), cast.a);
			own(HangarShutterGameTests.entity(helper, left), cast.b);
			return null;
		});
		int move = 16 * HangarShutterGameTests.STEP + 10;
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> HangarShutterGameTests.click(helper, caisson, cast.a)))
			.thenExecuteAfter(move, cast.guard(helper, () -> {
				helper.assertValueEqual(HangarShutterGameTests.progress(helper, caisson), 16, "caisson de A fermé");
				helper.assertValueEqual(HangarShutterGameTests.progress(helper, right), 16, "caisson public fermé");
				helper.assertValueEqual(HangarShutterGameTests.progress(helper, left), 0, "caisson de B commandé par A");
				helper.assertTrue(HangarShutterGameTests.isOpen(helper, left), "caisson de B fermé");
				own(HangarShutterGameTests.entity(helper, left), cast.c);
				HangarShutterGameTests.click(helper, caisson, cast.a);
			}))
			.thenExecuteAfter(move, cast.guard(helper, () -> {
				for (BlockPos member : List.of(left, caisson, right)) {
					helper.assertValueEqual(HangarShutterGameTests.progress(helper, member), 0, "ouvert : " + member.toShortString());
				}
				HangarShutterGameTests.click(helper, caisson, cast.a);
			}))
			.thenExecuteAfter(move, cast.last(helper, () -> {
				for (BlockPos member : List.of(left, caisson, right)) {
					helper.assertValueEqual(HangarShutterGameTests.progress(helper, member), 16, "caisson d'un allié fermé avec A : " + member.toShortString());
				}
			}))
			.thenSucceed();
	}

	/**
	 * 4.B11 : une case de la course protégée contre A (claim de B) arrête le caisson de A avant tout remplissage ; la même case
	 * protégée pour A (son propre claim) ne gêne pas : le rideau descend de 4 cases. Caisson rendu public : la case de A lui est
	 * refusée (agent par défaut, sans droits propres).
	 */
	@GameTest(maxTicks = 200)
	public void shutterCurtainStopsAtAForeignClaim(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos caisson = HangarShutterGameTests.CAISSON;
		BlockPos claimed = helper.absolutePos(caisson.below(2));
		setup(helper, cast, () -> {
			HangarShutterGameTests.setShutter(helper, caisson, ShutterOrientation.DOWN_Z);
			own(HangarShutterGameTests.entity(helper, caisson), cast.a);
			cast.later(claimed, () -> CLAIMS.remove(claimed));
			CLAIMS.put(claimed, cast.b.getUUID());
			return null;
		});
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> HangarShutterGameTests.click(helper, caisson, cast.a)))
			.thenExecuteAfter(12, cast.guard(helper, () -> {
				helper.assertTrue(HangarShutterGameTests.isOpen(helper, caisson), "fermeture acceptée sur une case protégée");
				helper.assertValueEqual(HangarShutterGameTests.curtainCells(helper, caisson.below(6), caisson), 0, "rideau posé");
				CLAIMS.put(claimed, cast.a.getUUID());
				HangarShutterGameTests.click(helper, caisson, cast.a);
			}))
			.thenExecuteAfter(16 * HangarShutterGameTests.STEP + 10, cast.last(helper, () -> {
				HangarShutterGameTests.assertCurtain(helper, caisson, 4, 6, "claim de A");
				GridContext context = ConstructionTests.context(helper, caisson);
				helper.assertTrue(HangarShutterGroups.mayFill(context, helper.absolutePos(caisson), claimed), "case de A permise au caisson de A");
				HangarShutterGameTests.entity(helper, caisson).setPlacer(null);
				helper.assertFalse(HangarShutterGroups.mayFill(context, helper.absolutePos(caisson), claimed), "caisson public : case de A permise");
			}))
			.thenSucceed();
	}

	// --- 2.H2 : lien de réapparition ----------------------------------------------------------------------------

	/**
	 * Station du monde de A : C (allié) y garde son lien ; exclu de l'équipe, son lien est rompu à la mort (message) et à la
	 * réapparition. A garde le sien. Même règle pour une salle médicale à bord du vaisseau de A (chargé).
	 */
	@GameTest(environment = PROTECTION, maxTicks = 60)
	public void respawnLinkNeedsAccessToTheStation(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos worldRoom = new BlockPos(6, 1, 6);
		BlockPos shipRoom = new BlockPos(2, 2, 3);
		MedicalRoomBlockEntity room = setup(helper, cast, () -> {
			helper.setBlock(worldRoom, facing(ModBlocks.MEDICAL_ROOM, Direction.NORTH));
			battery(helper, worldRoom.east(), cast.a);
			MedicalRoomBlockEntity placed = helper.getBlockEntity(worldRoom, MedicalRoomBlockEntity.class);
			own(placed, cast.a);
			return placed;
		});
		ShipEntity ship = setup(helper, cast, () -> roomShip(helper, cast, shipRoom));
		BlockPos roomLocal = GasGameTests.local(helper, ship, shipRoom);
		helper.runAfterDelay(3, cast.last(helper, () -> {
			var scoreboard = helper.getLevel().getScoreboard();
			RespawnService.link(cast.c, room);
			RespawnService.prepareRespawn(cast.c);
			helper.assertTrue(cast.c.hasAttached(ModAttachments.RESPAWN_LINK), "allié : le lien reste");
			scoreboard.removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
			RespawnService.prepareRespawn(cast.c);
			helper.assertTrue(!cast.c.hasAttached(ModAttachments.RESPAWN_LINK), "exclu de l'équipe : lien rompu à la mort");
			helper.assertTrue(cast.c.getRespawnConfig() == null, "configuration forcée retirée");
			helper.assertTrue(cast.c.told(RespawnService.REVOKED_MESSAGE), "message de lien rompu");

			RespawnService.link(cast.a, room);
			RespawnService.prepareRespawn(cast.a);
			helper.assertTrue(cast.a.hasAttached(ModAttachments.RESPAWN_LINK) && cast.a.getRespawnConfig() != null, "propriétaire : lien inchangé");

			cast.c.messages.clear();
			RespawnService.link(cast.c, room);
			RespawnService.afterRespawn(cast.c);
			helper.assertTrue(!cast.c.hasAttached(ModAttachments.RESPAWN_LINK), "exclu de l'équipe : lien rompu à la réapparition");
			helper.assertTrue(cast.c.told(RespawnService.REVOKED_MESSAGE), "message à la réapparition");

			ShipBlockEntityHost host = ship.blockEntityHost();
			helper.assertTrue(host != null, "vaisseau chargé");
			MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) host.get(roomLocal);
			scoreboard.addPlayerToTeam(cast.c.getScoreboardName(), cast.team);
			cast.c.messages.clear();
			RespawnService.link(cast.c, station);
			RespawnService.prepareRespawn(cast.c);
			helper.assertTrue(cast.c.hasAttached(ModAttachments.RESPAWN_LINK), "allié : le lien à bord reste");
			scoreboard.removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
			RespawnService.prepareRespawn(cast.c);
			helper.assertTrue(!cast.c.hasAttached(ModAttachments.RESPAWN_LINK), "exclu de l'équipe : lien à bord rompu");
			helper.assertTrue(cast.c.told(RespawnService.REVOKED_MESSAGE), "message à bord");
			helper.succeed();
		}));
	}

	/**
	 * 2.H2, vaisseau déchargé : A et C (allié) ont leur lien à la salle médicale du vaisseau de A, puis C quitte l'équipe. Le
	 * vaisseau déchargé, ils réapparaissent (restauration en attente) ; rechargé, A est attaché à bord, C non (lien rompu,
	 * message). Reconnexion : A et C, ancrés au vaisseau de leur station, se reconnectent pendant qu'il est déchargé ; rechargé,
	 * A y est rattaché, C non.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 80)
	public void unloadedShipRespawnNeedsAccess(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos shipRoom = new BlockPos(2, 2, 3);
		ShipEntity first = setup(helper, cast, () -> roomShip(helper, cast, shipRoom));
		BlockPos roomLocal = GasGameTests.local(helper, first, shipRoom);
		UUID shipId = first.getUUID();
		Vec3 feet = new Vec3(roomLocal.getX() + 0.5, roomLocal.getY(), roomLocal.getZ() - 0.5);
		ShipEntity[] ship = {first};
		var scoreboard = helper.getLevel().getScoreboard();
		helper.startSequence()
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) ship[0].blockEntityHost().get(roomLocal);
				RespawnService.link(cast.a, station);
				RespawnService.link(cast.c, station);
				scoreboard.removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				CompoundTag saved = unload(helper, ship[0]);
				RespawnService.afterRespawn(cast.a);
				RespawnService.afterRespawn(cast.c);
				helper.assertTrue(shipId.equals(ServerShipAttachments.restoringShip(cast.a)) && shipId.equals(ServerShipAttachments.restoringShip(cast.c)),
					"réapparitions en attente du vaisseau déchargé");
				ship[0] = reload(helper, cast, saved);
			}))
			.thenExecuteAfter(3, cast.guard(helper, () -> {
				helper.assertTrue(aboard(cast.a, ship[0]), "propriétaire : réapparu à bord");
				helper.assertTrue(!aboard(cast.c, ship[0]), "exclu de l'équipe : réapparu à bord du vaisseau déchargé");
				helper.assertTrue(!cast.c.hasAttached(ModAttachments.RESPAWN_LINK) && cast.c.told(RespawnService.REVOKED_MESSAGE),
					"exclu de l'équipe : lien rompu avec message");

				// Reconnexion pendant que le vaisseau est déchargé.
				scoreboard.addPlayerToTeam(cast.c.getScoreboardName(), cast.team);
				MedicalRoomBlockEntity station = (MedicalRoomBlockEntity) ship[0].blockEntityHost().get(roomLocal);
				RespawnService.link(cast.c, station);
				scoreboard.removePlayerFromTeam(cast.c.getScoreboardName(), cast.team);
				ServerShipAttachments.forceDetach(cast.a, ServerShipAttachments.Reason.TELEPORT, false);
				for (ServerPlayer player : List.of(cast.a, cast.c)) {
					player.setAttached(ModAttachments.SHIP_ANCHOR, new ShipAnchor(shipId, feet, 0.0F, 0.0F));
				}
				cast.c.messages.clear();
				CompoundTag saved = unload(helper, ship[0]);
				ServerPlayerEvents.JOIN.invoker().onJoin(cast.a);
				ServerPlayerEvents.JOIN.invoker().onJoin(cast.c);
				helper.assertTrue(shipId.equals(ServerShipAttachments.restoringShip(cast.a)) && shipId.equals(ServerShipAttachments.restoringShip(cast.c)),
					"restaurations en attente à la reconnexion");
				ship[0] = reload(helper, cast, saved);
			}))
			.thenExecuteAfter(3, cast.last(helper, () -> {
				helper.assertTrue(aboard(cast.a, ship[0]), "propriétaire : rattaché à bord à la reconnexion");
				helper.assertTrue(!aboard(cast.c, ship[0]), "exclu de l'équipe : rattaché à bord à la reconnexion");
				helper.assertTrue(!cast.c.hasAttached(ModAttachments.RESPAWN_LINK) && cast.c.told(RespawnService.REVOKED_MESSAGE),
					"reconnexion : lien rompu avec message");
				ServerShipAttachments.forceDetach(cast.a, ServerShipAttachments.Reason.TELEPORT, false);
			}))
			.thenSucceed();
	}

	// --- 2.B1, 2.B2 : faux joueurs ------------------------------------------------------------------------------

	/**
	 * L'agent de la grille d'un opérateur (UUID dans la liste des opérateurs : le serveur lui en prête les droits) n'est pas
	 * opérateur pour le mod : il n'ouvre pas le bien de A. L'opérateur lui-même l'est toujours.
	 */
	@GameTest(maxTicks = 20)
	public void gridAgentIsNeverAnOperator(GameTestHelper helper) {
		Cast cast = cast(helper);
		MinecraftServer server = helper.getLevel().getServer();
		NameAndId operator = new NameAndId(UUID.randomUUID(), TestPlayers.validName("oper"));
		BatteryBlockEntity battery = setup(helper, cast, () -> {
			BatteryBlockEntity placed = battery(helper, new BlockPos(3, 1, 3), null);
			placed.setPlacer(operator.id(), operator.name());
			server.getPlayerList().op(operator, Optional.of(LevelBasedPermissionSet.GAMEMASTER), Optional.empty());
			cast.later(operator, () -> server.getPlayerList().deop(operator));
			return placed;
		});
		helper.runAfterDelay(1, cast.last(helper, () -> {
			FakePlayer agent = GridAgent.of(battery.gridContext(), battery);
			helper.assertTrue(agent.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER), "le serveur prête les droits à l'UUID de l'opérateur");
			helper.assertFalse(ShipOwnership.isOperator(agent), "agent de grille opérateur");
			helper.assertFalse(AccessRules.mayAccess(agent, cast.a.getUUID(), cast.a.getScoreboardName()), "l'agent ouvre le bien de A");
			helper.assertTrue(ShipOwnership.isOperator(cast.op), "l'opérateur reste opérateur");
			helper.succeed();
		}));
	}

	/**
	 * Pose par le faux joueur d'un autre mod (déployeur…) : bloc public ; par l'agent d'une grille possédée : le propriétaire de
	 * la grille ; par un joueur : lui.
	 */
	@GameTest(maxTicks = 20)
	public void otherModFakePlayersPlacePublicBlocks(GameTestHelper helper) {
		Cast cast = cast(helper);
		helper.runAfterDelay(1, cast.last(helper, () -> {
			ServerLevel level = helper.getLevel();
			BlockPos byOtherMod = new BlockPos(1, 1, 2);
			BlockPos byAgent = new BlockPos(4, 1, 2);
			BlockPos byPlayer = new BlockPos(6, 1, 2);
			BatteryBlockEntity tool = battery(helper, new BlockPos(4, 1, 4), cast.a);
			FakePlayer deployer = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "[Deployer]"));
			FakePlayer agent = GridAgent.of(tool.gridContext(), tool);
			for (var placement : List.of(Map.entry(byOtherMod, (ServerPlayer) deployer), Map.entry(byAgent, (ServerPlayer) agent),
				Map.entry(byPlayer, (ServerPlayer) cast.b))) {
				helper.setBlock(placement.getKey(), ModBlocks.BATTERY);
				BlockPos absolute = helper.absolutePos(placement.getKey());
				BlockState state = level.getBlockState(absolute);
				state.getBlock().setPlacedBy(level, absolute, state, placement.getValue(), ItemStack.EMPTY);
			}
			helper.assertTrue(helper.getBlockEntity(byOtherMod, SEBlockEntity.class).placer() == null, "faux joueur d'un autre mod devenu poseur");
			helper.assertValueEqual(helper.getBlockEntity(byAgent, SEBlockEntity.class).placer(), cast.a.getUUID(), "agent de grille : propriétaire de la grille");
			helper.assertValueEqual(helper.getBlockEntity(byPlayer, SEBlockEntity.class).placer(), cast.b.getUUID(), "joueur : poseur");
			helper.succeed();
		}));
	}

	// --- 2.B5 : équipe d'un propriétaire hors ligne -------------------------------------------------------------

	/**
	 * Propriétaire hors ligne X, nom enregistré dans l'équipe de A et C : A est de son équipage (repli sur le nom). Le nom repris
	 * par un autre compte (vu par le serveur, ou connecté : il hérite de l'équipe vanilla indexée par nom) : plus personne.
	 */
	@GameTest(maxTicks = 20)
	public void takenNameDoesNotInheritAnOfflineOwnersTeam(GameTestHelper helper) {
		Cast cast = cast(helper);
		helper.runAfterDelay(1, cast.last(helper, () -> {
			ServerLevel level = helper.getLevel();
			var scoreboard = level.getScoreboard();
			UUID seenOwner = UUID.randomUUID();
			String seenName = TestPlayers.validName("old");
			scoreboard.addPlayerToTeam(seenName, cast.team);
			helper.assertTrue(Crew.isCrew(cast.a, seenOwner, seenName, level), "nom libre : équipe du propriétaire hors ligne lue par son nom");
			GroupRegistry.get(level.getServer()).book().remember(UUID.randomUUID(), seenName, GroupService.now());
			helper.assertFalse(Crew.isCrew(cast.a, seenOwner, seenName, level), "nom repris (vu par le serveur) : équipe encore héritée");

			UUID onlineOwner = UUID.randomUUID();
			String onlineName = TestPlayers.validName("prev");
			scoreboard.addPlayerToTeam(onlineName, cast.team);
			helper.assertTrue(Crew.isCrew(cast.c, onlineOwner, onlineName, level), "nom libre : équipage");
			Probe taker = OwnershipGameTests.probe(helper, GameType.SURVIVAL, new BlockPos(5, 1, 7), onlineName, false);
			cast.later(taker, () -> TestPlayers.disconnect(helper, taker));
			helper.assertTrue(taker.getTeam() == cast.team, "l'équipe vanilla suit le nom");
			helper.assertFalse(Crew.isCrew(taker, onlineOwner, onlineName, level), "le repreneur du nom est de l'équipage du propriétaire hors ligne");
			helper.assertFalse(Crew.isCrew(cast.c, onlineOwner, onlineName, level), "nom repris (connecté) : équipe encore héritée");
			helper.succeed();
		}));
	}

	// --- 2.B6 : blocs d'autrui ----------------------------------------------------------------------------------

	/**
	 * Grille du monde de A où B a laissé une batterie (et C, allié, une autre ; une publique) : le terminal de A en compte une,
	 * avec type, position et poseur ; il ne la liste pas. Sans propriétaire de référence (ancien appel) : rien. Référence : le
	 * poseur du bloc d'ancre ; ancre publique : aucune (pas de signalement, sans quoi le spectateur verrait les blocs du vrai
	 * propriétaire signalés comme d'autrui).
	 */
	@GameTest(maxTicks = 20)
	public void terminalSignalsForeignBlocks(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos foreign = new BlockPos(4, 1, 2);
		setup(helper, cast, () -> {
			battery(helper, new BlockPos(2, 1, 2), cast.a);
			battery(helper, new BlockPos(3, 1, 2), cast.a);
			battery(helper, foreign, cast.b);
			battery(helper, new BlockPos(2, 1, 3), cast.c);
			battery(helper, new BlockPos(3, 1, 3), null);
			return null;
		});
		helper.runAfterDelay(2, cast.last(helper, () -> {
			GridContext context = ConstructionTests.context(helper, new BlockPos(2, 1, 2));
			ConstructView.Snapshot snapshot = ConstructView.snapshot(context, null, new TargetRights(new Agent.PlayerAgent(cast.a), helper.getLevel()),
				new GridSlots(), BlockOwner.of(cast.a));
			TerminalHeader header = snapshot.header();
			helper.assertValueEqual(header.foreign(), 1, "blocs d'autrui");
			helper.assertValueEqual(header.foreignBlocks(), List.of(new TerminalHeader.Foreign(ModBlocks.BATTERY, helper.absolutePos(foreign),
				cast.b.getScoreboardName())), "détail");
			helper.assertValueEqual(snapshot.entries().size(), 4, "blocs listés pour A (pas celui de B)");
			helper.assertValueEqual(ConstructView.snapshot(context, null, null, new GridSlots(), BlockOwner.of(cast.c)).header().foreign(), 1,
				"vu par C, allié de A");
			helper.assertValueEqual(ConstructView.snapshot(context, null, null).header().foreign(), 0, "sans référence");
			helper.assertValueEqual(ConstructView.referenceOwner(helper.getBlockEntity(new BlockPos(2, 1, 2), SEBlockEntity.class)),
				BlockOwner.of(cast.a), "référence : poseur de l'ancre");
			helper.assertTrue(ConstructView.referenceOwner(helper.getBlockEntity(new BlockPos(3, 1, 3), SEBlockEntity.class)) == null,
				"ancre publique : une référence (le spectateur)");
			helper.succeed();
		}));
	}

	/**
	 * Commande d'opérateur : {@code owner set} passe la batterie de B et un coffre de B à A ; {@code owner transfer} passe les
	 * blocs de B de la construction à C, mais pas celui qu'un autre compte a posé sous le nom de B ; un joueur sans droits n'a
	 * pas la commande ; un joueur inconnu est refusé. Poseurs que le serveur n'a jamais vus : {@code transfer} par le nom
	 * enregistré avec le bloc (celui de l'info-bulle du terminal), ou par l'UUID.
	 */
	@GameTest(maxTicks = 20)
	public void operatorTakesOverForeignBlocks(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos foreign = new BlockPos(4, 1, 2);
		BlockPos second = new BlockPos(4, 1, 3);
		BlockPos chest = new BlockPos(6, 1, 2);
		BlockPos ghostByName = new BlockPos(2, 1, 3);
		BlockPos ghostById = new BlockPos(3, 1, 3);
		BlockPos impostor = new BlockPos(5, 1, 2);
		UUID ghostId = UUID.randomUUID();
		String ghostName = TestPlayers.validName("ghost");
		setup(helper, cast, () -> {
			battery(helper, new BlockPos(2, 1, 2), cast.a);
			battery(helper, new BlockPos(3, 1, 2), cast.a);
			battery(helper, foreign, cast.b);
			battery(helper, second, cast.b);
			battery(helper, ghostByName, null).setPlacer(UUID.randomUUID(), ghostName);
			battery(helper, ghostById, null).setPlacer(ghostId, TestPlayers.validName("other"));
			// Un autre compte a posé ce bloc sous le nom de B (pseudo repris) : le nom ne compte pas quand l'ancien est un joueur connu.
			battery(helper, impostor, null).setPlacer(UUID.randomUUID(), cast.b.getScoreboardName());
			helper.setBlock(chest, Blocks.CHEST);
			ContainerOwnership.setOwner(helper.getBlockEntity(chest, BlockEntity.class), BlockOwner.of(cast.b));
			return null;
		});
		helper.runAfterDelay(2, cast.last(helper, () -> {
			String aName = cast.a.getScoreboardName();
			helper.assertValueEqual(execute(helper, cast.b.createCommandSourceStack(), "spacecraft owner set " + coords(helper, foreign) + " "
				+ cast.b.getScoreboardName()), -1, "commande ouverte à un joueur sans droits");
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner set " + coords(helper, foreign) + " " + aName), 1, "set");
			SEBlockEntity taken = helper.getBlockEntity(foreign, SEBlockEntity.class);
			helper.assertTrue(cast.a.getUUID().equals(taken.placer()) && aName.equals(taken.placerName()), "batterie passée à A");
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner set " + coords(helper, chest) + " " + cast.a.getUUID()), 1,
				"set par UUID sur un coffre");
			BlockOwner chestOwner = ContainerOwnership.owner(helper.getBlockEntity(chest, BlockEntity.class));
			helper.assertTrue(chestOwner != null && chestOwner.id().equals(cast.a.getUUID()), "coffre passé à A : " + chestOwner);
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner set " + coords(helper, foreign) + " "
				+ TestPlayers.validName("nobody")), 0, "joueur inconnu");

			own(taken, cast.b);
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner transfer " + coords(helper, new BlockPos(2, 1, 2)) + " "
				+ cast.b.getScoreboardName() + " " + cast.c.getScoreboardName()), 2, "transfer : deux blocs de B");
			for (BlockPos pos : List.of(foreign, second)) {
				helper.assertValueEqual(helper.getBlockEntity(pos, SEBlockEntity.class).placer(), cast.c.getUUID(), "bloc de B passé à C");
			}
			helper.assertValueEqual(helper.getBlockEntity(new BlockPos(2, 1, 2), SEBlockEntity.class).placer(), cast.a.getUUID(), "blocs de A intacts");
			helper.assertTrue(!cast.c.getUUID().equals(helper.getBlockEntity(impostor, SEBlockEntity.class).placer()),
				"bloc d'un autre compte au nom de B transféré");
			String origin = coords(helper, new BlockPos(2, 1, 2));
			String cName = cast.c.getScoreboardName();
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner transfer " + origin + " " + ghostName + " " + cName), 1,
				"transfer par le nom enregistré d'un poseur jamais vu");
			helper.assertValueEqual(helper.getBlockEntity(ghostByName, SEBlockEntity.class).placer(), cast.c.getUUID(), "bloc du nom enregistré passé à C");
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner transfer " + origin + " " + ghostId + " " + cName), 1,
				"transfer par l'UUID d'un poseur jamais vu");
			helper.assertValueEqual(helper.getBlockEntity(ghostById, SEBlockEntity.class).placer(), cast.c.getUUID(), "bloc de l'UUID passé à C");
			helper.assertValueEqual(execute(helper, operatorSource(helper), "spacecraft owner transfer " + origin + " " + TestPlayers.validName("nobody")
				+ " " + cName), 0, "ancien poseur inconnu, aucun bloc");
			helper.succeed();
		}));
	}

	// --- 6.B3 : bilan d'une grille ------------------------------------------------------------------------------

	/**
	 * {@code /spacecraft grid info} debout sur une grille de A (une batterie) : B, qui n'y a aucun bloc, obtient « aucune
	 * grille », comme s'il n'y en avait pas ; A et C (allié) ont le bilan. B y colle trois batteries (majorité) : A et C gardent
	 * le bilan (règle monotone : ajouter des blocs ne retire aucun droit) ; B l'obtient aussi, comme dans le menu de ses blocs
	 * (fuite documentée, ses blocs signalés au terminal).
	 */
	@GameTest(maxTicks = 40)
	public void gridInfoNeedsRightsOnTheGrid(GameTestHelper helper) {
		Cast cast = cast(helper);
		setup(helper, cast, () -> battery(helper, new BlockPos(2, 1, 2), cast.a));
		// Tous debout sur la batterie de A.
		List<Map.Entry<Probe, BlockPos>> standing = List.of(Map.entry(cast.b, new BlockPos(2, 2, 2)), Map.entry(cast.a, new BlockPos(2, 2, 2)),
			Map.entry(cast.c, new BlockPos(2, 2, 2)));
		helper.startSequence()
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				int[] results = gridInfo(helper, standing);
				helper.assertTrue(results[0] == 0 && cast.b.told(GRID_NONE) && !cast.b.told(GRID_HEADER), "B, sans bloc, lit le bilan : " + cast.b.messages);
				helper.assertTrue(results[1] > 0 && cast.a.told(GRID_HEADER), "A : bilan " + cast.a.messages);
				helper.assertTrue(results[2] > 0 && cast.c.told(GRID_HEADER), "C (allié) : bilan " + cast.c.messages);
				for (BlockPos pos : List.of(new BlockPos(3, 1, 2), new BlockPos(4, 1, 2), new BlockPos(3, 1, 3))) {
					battery(helper, pos, cast.b);
				}
			}))
			// Grille refaite au plus tôt StaticGridManager.REBUILD_COOLDOWN ticks après sa construction.
			.thenExecuteAfter(StaticGridManager.REBUILD_COOLDOWN + 2, cast.last(helper, () -> {
				int[] results = gridInfo(helper, standing);
				helper.assertTrue(results[1] > 0 && cast.a.told(GRID_HEADER), "A, minoritaire, a perdu le bilan de sa grille : " + cast.a.messages);
				helper.assertTrue(results[2] > 0 && cast.c.told(GRID_HEADER), "C, allié minoritaire, a perdu le bilan : " + cast.c.messages);
				helper.assertTrue(results[0] > 0 && cast.b.told(GRID_HEADER), "B, poseur de blocs de la grille : bilan " + cast.b.messages);
			}))
			.thenSucceed();
	}

	/** {@code grid info} de chaque joueur, debout à sa position (relative) ; messages remis à zéro avant. */
	private static int[] gridInfo(GameTestHelper helper, List<Map.Entry<Probe, BlockPos>> standing) {
		int[] results = new int[standing.size()];
		for (int i = 0; i < standing.size(); i++) {
			Probe player = standing.get(i).getKey();
			Vec3 feet = Vec3.atBottomCenterOf(helper.absolutePos(standing.get(i).getValue()));
			player.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
			player.messages.clear();
			results[i] = execute(helper, player.createCommandSourceStack(), "spacecraft grid info");
		}
		return results;
	}

	/**
	 * Un programme lit toujours le bilan de la grille de son bloc : celui de A, minoritaire après que B a collé trois batteries
	 * à sa grille, lit encore la charge (avant le correctif de la revue, la règle de majorité lui rendait {@code nil}).
	 */
	@GameTest(maxTicks = 80)
	public void programReadsItsOwnGrid(GameTestHelper helper) {
		Cast cast = cast(helper);
		BlockPos base = new BlockPos(3, 1, 2);
		ProgrammableBlockEntity program = setup(helper, cast, () -> {
			battery(helper, base, cast.a);
			helper.setBlock(base.west(), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
			ProgrammableBlockEntity placed = helper.getBlockEntity(base.west(), ProgrammableBlockEntity.class);
			ScriptError error = placed.setSource("echo(grid(\"stored_mwh\"))");
			helper.assertTrue(error == null, "programme refusé : " + (error == null ? "" : error.getMessage()));
			own(placed, cast.a);
			for (BlockPos pos : List.of(base.east(), base.east(2), base.east().south())) {
				battery(helper, pos, cast.b);
			}
			return placed;
		});
		helper.startSequence()
			.thenExecuteAfter(5, cast.guard(helper, () -> helper.assertTrue(program.canRun() && program.requestRun(""), "lancement de A")))
			.thenExecuteAfter(10, cast.last(helper, () -> {
				helper.assertValueEqual(program.runs(), 1, "programme de A lancé");
				helper.assertTrue(program.output().size() == 1 && !program.output().getFirst().equals("nil"), "bilan pour A, minoritaire : " + program.output());
			}))
			.thenSucceed();
	}

	// --- Solo inchangé --------------------------------------------------------------------------------------------

	/**
	 * Protection coupée (solo) : la porte de B reste dans le groupe de A, le terminal ne signale rien, B lit le bilan de la grille
	 * de A et garde un lien de réapparition à la station de A — comme avant l'audit.
	 */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 20)
	public void soloRulesUnchanged(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7), false);
		BlockPos room = new BlockPos(6, 1, 6);
		setup(helper, cast, () -> {
			for (BlockPos pos : List.of(new BlockPos(2, 2, 5), new BlockPos(3, 2, 5))) {
				helper.setBlock(pos, facing(ModBlocks.SLIDING_DOOR, Direction.SOUTH));
			}
			own(helper.getBlockEntity(new BlockPos(2, 2, 5), SEBlockEntity.class), cast.a);
			own(helper.getBlockEntity(new BlockPos(3, 2, 5), SEBlockEntity.class), cast.b);
			battery(helper, new BlockPos(2, 1, 2), cast.a);
			battery(helper, new BlockPos(3, 1, 2), cast.b);
			helper.setBlock(room, facing(ModBlocks.MEDICAL_ROOM, Direction.NORTH));
			own(helper.getBlockEntity(room, SEBlockEntity.class), cast.a);
			battery(helper, room.east(), cast.a);
			return null;
		});
		helper.runAfterDelay(3, cast.last(helper, () -> {
			GridContext doors = ConstructionTests.context(helper, new BlockPos(2, 2, 5));
			helper.assertValueEqual(DoorGroups.collect(doors, helper.absolutePos(new BlockPos(2, 2, 5))).size(), 2, "porte de B dans le groupe de A");
			GridContext grid = ConstructionTests.context(helper, new BlockPos(2, 1, 2));
			helper.assertValueEqual(ConstructView.snapshot(grid, null, null, new GridSlots(), BlockOwner.of(cast.a)).header().foreign(), 0,
				"blocs d'autrui signalés en solo");
			helper.assertTrue(GridRights.mayRead(cast.b, null, grid.grid()), "bilan refusé en solo");
			RespawnService.link(cast.b, helper.getBlockEntity(room, MedicalRoomBlockEntity.class));
			RespawnService.prepareRespawn(cast.b);
			helper.assertTrue(cast.b.hasAttached(ModAttachments.RESPAWN_LINK), "lien de réapparition rompu en solo");
			helper.succeed();
		}));
	}

	/** Protection coupée (solo) : le rideau d'un caisson n'interroge pas les mods de protection, comme avant l'audit. */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 20)
	public void soloCurtainIgnoresClaims(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7), false);
		BlockPos caisson = HangarShutterGameTests.CAISSON;
		BlockPos claimed = helper.absolutePos(caisson.below(2));
		setup(helper, cast, () -> {
			HangarShutterGameTests.setShutter(helper, caisson, ShutterOrientation.DOWN_Z);
			own(HangarShutterGameTests.entity(helper, caisson), cast.a);
			cast.later(claimed, () -> CLAIMS.remove(claimed));
			CLAIMS.put(claimed, cast.b.getUUID());
			return null;
		});
		helper.runAfterDelay(1, cast.last(helper, () -> {
			GridContext context = ConstructionTests.context(helper, caisson);
			helper.assertTrue(HangarShutterGroups.mayFill(context, helper.absolutePos(caisson), claimed), "claim consulté en solo (caisson de A)");
			HangarShutterGameTests.entity(helper, caisson).setPlacer(null);
			helper.assertTrue(HangarShutterGroups.mayFill(context, helper.absolutePos(caisson), claimed), "claim consulté en solo (caisson public)");
			helper.succeed();
		}));
	}

	/**
	 * Protection coupée (solo) : un ancien vaisseau sans propriétaire, sans pilote, s'accroche au vaisseau du joueur par son
	 * verrouillage automatique, comme avant l'audit ; de même un vaisseau public au connecteur du monde du joueur.
	 */
	@GameTest(environment = PROTECTION_OFF, maxTicks = 80)
	public void soloOwnerlessDockingUnchanged(GameTestHelper helper) {
		Cast cast = OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7), false);
		BlockPos station = new BlockPos(2, 2, 5);
		DockingTests.Pair pair = setup(helper, cast, () -> {
			DockingTests.Pair spawned = DockingTests.facingPair(helper, new BlockPos(1, 2, 1), DockingTests.simpleA(), DockingTests.simpleB(),
				new Vector3d(0.2, 0.0, 0.0), 0.0);
			cast.later(spawned, () -> {
				spawned.a().discard();
				spawned.b().discard();
			});
			spawned.a().setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
			DockingTests.connectorEntity(spawned.b(), DockingTests.CONNECTOR_B).setAutoLock(true);
			helper.setBlock(station, DockingTests.connector(Direction.EAST));
			own(helper.getBlockEntity(station, ConnectorBlockEntity.class), cast.a);
			ShipEntity ship = DockingTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.connector(Direction.WEST)), new BlockPos(3, 2, 5));
			cast.later(ship, ship::discard);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, -0.1), ship.getTransform().rotation());
			DockingTests.connectorEntity(ship, DockingTests.CONNECTOR_B).setAutoLock(true);
			return spawned;
		});
		helper.runAfterDelay(30, cast.last(helper, () -> {
			helper.assertTrue(DockingTests.linked(pair.a(), DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR), "vaisseau public non accroché en solo");
			helper.assertValueEqual(helper.getBlockState(station).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED,
				"connecteur du monde non verrouillé en solo");
			helper.succeed();
		}));
	}
}
