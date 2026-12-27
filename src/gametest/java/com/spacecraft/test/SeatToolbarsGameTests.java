package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.TestHooks;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.SeatControl;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.ActionListEditPayload;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Les six barres d'outils d'un poste (P9_DESIGN §6.9, 0.4.0) : la barre d'avant relue en barre 1, sauvegarde, scission, déclenchement et
 * bornes, réglage au terminal, équipement gardé d'une barre à l'autre, message réduit aux barres qui changent, commande à distance ; barre
 * affichée gardée par un pilote rassis d'office (scission, fusion, changement de dimension), jamais par qui prend un poste.
 */
public class SeatToolbarsGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final BlockPos SEAT = new BlockPos(1, 1, 1);
	private static final BlockPos LIGHT = new BlockPos(0, 1, 1);
	private static final BlockPos GUN = new BlockPos(3, 1, 0);
	/** Case qui relie {@link #cockpitShip} à un bloc plus gros ({@link #splittable}). */
	private static final BlockPos BRIDGE = new BlockPos(4, 0, 1);

	/** Petit vaisseau : dalle d'armure, poste, lampe, gatling sans munitions. */
	private static ShipBlockStorage cockpitShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(3, 0, 2), TopologyTests.armor());
		Cockpits.put(storage, SEAT, Direction.NORTH);
		storage.setBlockState(GUN, ModBlocks.GATLING_GUN.defaultBlockState());
		storage.setBlockState(LIGHT, ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		return storage;
	}

	/** {@link #cockpitShip} au bout d'un bloc plus gros : le pont {@link #BRIDGE} retiré, le poste part avec le morceau. */
	private static ShipBlockStorage splittable() {
		ShipBlockStorage storage = cockpitShip();
		storage.setBlockState(BRIDGE, TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(5, 0, 0), new BlockPos(6, 3, 4), TopologyTests.armor());
		return storage;
	}

	private static ActionSlot slot(SEBlockEntity target, String action) {
		return new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action);
	}

	/** Barre dont le seul emplacement {@code index} est réglé. */
	private static ActionList only(int index, ActionSlot slot) {
		return ActionList.EMPTY.with(index, Optional.of(slot));
	}

	/** Six barres différentes : la barre n a son emplacement n réglé. */
	private static List<ActionList> fill(CockpitBlockEntity cockpit, SEBlockEntity target) {
		List<ActionList> bars = new ArrayList<>();
		for (int bar = 0; bar < CockpitBlockEntity.BARS; bar++) {
			ActionList list = only(bar, slot(target, bar % 2 == 0 ? "off" : "on"));
			cockpit.setActionList(bar, list);
			bars.add(list);
		}
		return bars;
	}

	private static CockpitBlockEntity cockpit(GameTestHelper helper, ShipEntity ship) {
		return TopologyTests.hosted(helper, ship, SEAT, CockpitBlockEntity.class);
	}

	private static InteriorLightBlockEntity light(GameTestHelper helper, ShipEntity ship) {
		return TopologyTests.hosted(helper, ship, LIGHT, InteriorLightBlockEntity.class);
	}

	private static ServerPlayer seated(GameTestHelper helper, ShipEntity ship, String name) {
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 2), TestPlayers.uniqueName(name));
		RateLimits.forget(pilot);
		helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "assis");
		return pilot;
	}

	private static ToolbarService.Trigger press(ServerPlayer player, ShipEntity ship, int bar, int slot) {
		return ToolbarService.onTrigger(player, new ToolbarTriggerPayload(ship.getId(), SEAT, bar, slot));
	}

	private static void finish(GameTestHelper helper, ShipEntity ship, ServerPlayer... players) {
		for (ServerPlayer player : players) {
			player.stopRiding();
			ConstructionTests.remove(helper, player);
		}
		ship.discard();
	}

	/** NBT d'avant la 0.4.0 (clé {@code toolbar} seule) : barre 1, les cinq autres vides ; réécrit à l'identique, sans clé nouvelle. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void oldToolbarIsBarOne(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = cockpit(helper, ship);
		ActionList old = only(3, slot(light(helper, ship), "onoff")).with(8, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")));
		CompoundTag before = new CompoundTag();
		before.store("toolbar", ActionList.CODEC, old);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			cockpit.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), before));
		}
		helper.assertValueEqual(cockpit.toolbar(), old, "barre d'avant en barre 1");
		for (int bar = 1; bar < CockpitBlockEntity.BARS; bar++) {
			helper.assertTrue(cockpit.actionList(bar).isEmpty(), "barre " + (bar + 1) + " vide");
		}
		CompoundTag after = cockpit.saveCustomOnly(helper.getLevel().registryAccess());
		helper.assertValueEqual(after.get("toolbar"), before.get("toolbar"), "barre 1 réécrite comme avant");
		helper.assertTrue(after.keySet().stream().noneMatch(key -> key.startsWith("toolbar") && !key.equals("toolbar")),
			"aucune clé nouvelle pour des barres vides : " + after.keySet());
		ship.discard();
		helper.succeed();
	}

	/** Six barres sauvegardées avec le vaisseau et relues ; une scission les emporte avec le poste. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void sixBarsAreSavedAndFollowASplit(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, splittable(), new BlockPos(0, 2, 1));
		List<ActionList> bars = fill(cockpit(helper, ship), light(helper, ship));
		ShipEntity reloaded = TopologyTests.read(helper, TopologyTests.save(helper, ship));
		helper.assertValueEqual(cockpit(helper, reloaded).toolbars(), bars, "six barres relues");
		reloaded.discard();
		TopologyTests.removeAndSplit(ship, BRIDGE);
		ShipEntity child = TopologyTests.onlyChild(helper, ship);
		CockpitBlockEntity moved = child.blockEntityHost().blockEntities().stream().filter(CockpitBlockEntity.class::isInstance)
			.map(CockpitBlockEntity.class::cast).findFirst().orElse(null);
		helper.assertTrue(moved != null, "poste parti avec le morceau");
		helper.assertValueEqual(moved.toolbars(), bars, "six barres après la scission");
		child.discard();
		ship.discard();
		helper.succeed();
	}

	/** Barres 2 à 6 déclenchées chacune ; barre ou emplacement hors bornes refusés ; un emplacement vide d'une autre barre reste vide. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void everyBarTriggersWithinBounds(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		InteriorLightBlockEntity light = light(helper, ship);
		fill(cockpit(helper, ship), light);
		ServerPlayer pilot = seated(helper, ship, "bars");
		for (int bar = 1; bar < CockpitBlockEntity.BARS; bar++) {
			helper.assertTrue(press(pilot, ship, bar, bar).accepted(), "barre " + (bar + 1));
			helper.assertValueEqual(light.isEnabled(), bar % 2 == 1, "lampe après la barre " + (bar + 1));
		}
		helper.assertValueEqual(press(pilot, ship, 3, 0).outcome(), ToolbarService.Outcome.EMPTY, "emplacement 1 : réglé en barre 1 seulement");
		RateLimits.forget(pilot);
		int[][] refused = {{-1, 0}, {CockpitBlockEntity.BARS, 0}, {Byte.MAX_VALUE, 0}, {1, -1}, {1, ActionList.SIZE}};
		for (int[] each : refused) {
			helper.assertValueEqual(press(pilot, ship, each[0], each[1]).outcome(), ToolbarService.Outcome.BAD_SLOT,
				"barre " + each[0] + ", emplacement " + each[1]);
		}
		// Un seul débit pour les six barres.
		int performed = 0;
		for (int i = 0; i < 12; i++) {
			performed += press(pilot, ship, 1 + i % 5, 1 + i % 5).outcome() == ToolbarService.Outcome.PERFORMED ? 1 : 0;
		}
		helper.assertValueEqual(performed, 10, "10 par seconde, toutes barres confondues");
		finish(helper, ship, pilot);
		helper.succeed();
	}

	/** Réglage au terminal ouvert assis : barre 6 acceptée, barre 7 refusée ; l'en-tête du terminal porte les six barres. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void terminalEditsEveryBar(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = cockpit(helper, ship);
		ActionSlot lamp = slot(light(helper, ship), "onoff");
		ServerPlayer pilot = seated(helper, ship, "editor");
		ship.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		helper.assertTrue(TerminalService.open(pilot, ToolTarget.NONE), "terminal ouvert assis");
		int menu = pilot.containerMenu.containerId;
		helper.assertValueEqual(ActionListService.onEdit(pilot, new ActionListEditPayload(menu, 5, 8, Optional.of(lamp))),
			ActionListService.Outcome.CHANGED, "barre 6");
		helper.assertValueEqual(ActionListService.onEdit(pilot, new ActionListEditPayload(menu, 6, 0, Optional.of(lamp))),
			ActionListService.Outcome.BAD_LIST, "barre 7");
		helper.assertValueEqual(ActionListService.onEdit(pilot, new ActionListEditPayload(menu, -1, 0, Optional.of(lamp))),
			ActionListService.Outcome.BAD_LIST, "barre 0");
		helper.assertValueEqual(cockpit.actionList(5), only(8, lamp), "barre 6 réglée");
		helper.assertTrue(cockpit.toolbar().isEmpty(), "barre 1 intacte");
		pilot.closeContainer();
		finish(helper, ship, pilot);
		helper.succeed();
	}

	/**
	 * Équipement de la barre 3 : il reste équipé et tire quand on règle ou déclenche une autre barre (même numéro d'emplacement
	 * compris) ; il est rangé quand son propre emplacement n'est plus « Équiper ».
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void equipmentStaysAcrossBars(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = cockpit(helper, ship);
		WeaponBlockEntity gun = TopologyTests.hosted(helper, ship, GUN, WeaponBlockEntity.class);
		cockpit.setActionList(2, only(4, slot(gun, EquipService.EQUIP)));
		cockpit.setActionList(1, only(4, slot(light(helper, ship), "onoff")));
		ServerPlayer pilot = seated(helper, ship, "gunner");
		int equipped = CockpitBlockEntity.slotId(2, 4);
		helper.assertTrue(press(pilot, ship, 2, 4).accepted(), "équipé");
		helper.assertValueEqual(cockpit.seatControl().equipped(), equipped, "barre 3, emplacement 5");
		int[] seq = {0};
		helper.onEachTick(() -> {
			if (pilot.getVehicle() == ship) {
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_FIRE, ++seq[0]));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gun.triggerHeld(), "gâchette tenue"))
			.thenExecute(() -> {
				helper.assertTrue(press(pilot, ship, 1, 4).accepted(), "même numéro, barre 2");
				cockpit.setToolbar(only(4, slot(light(helper, ship), "off")));
				cockpit.setActionList(1, ActionList.EMPTY);
			})
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(cockpit.seatControl().equipped(), equipped, "toujours équipé");
				helper.assertValueEqual(ToolbarService.payload(ship, cockpit).equipped(), equipped, "affiché équipé");
				helper.assertTrue(gun.triggerHeld(), "gâchette toujours tenue");
				cockpit.setActionList(2, ActionList.EMPTY);
				helper.assertValueEqual(cockpit.seatControl().equipped(), SeatControl.NONE, "emplacement effacé : rangé");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!gun.triggerHeld(), "gâchette relâchée");
				finish(helper, ship, pilot);
			})
			.thenSucceed();
	}

	/** Le message au joueur assis ne porte que les barres qui ont changé : tout à l'assise, une barre au réglage, aucune à l'équipement. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void onlyChangedBarsAreSent(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = cockpit(helper, ship);
		InteriorLightBlockEntity light = light(helper, ship);
		fill(cockpit, light);
		SeatToolbarPayload first = ToolbarService.payload(ship, cockpit);
		helper.assertValueEqual(first.changesSince(null).bars().size(), CockpitBlockEntity.BARS, "à l'assise : six barres");
		cockpit.setActionList(4, ActionList.EMPTY);
		SeatToolbarPayload second = ToolbarService.payload(ship, cockpit);
		SeatToolbarPayload change = second.changesSince(first);
		helper.assertTrue(change.bars().size() == 1 && change.bars().getFirst().index() == 4 && change.bars().getFirst().isEmpty(),
			"barre 5 effacée, seule envoyée : " + change);
		helper.assertValueEqual(change.appliedTo(first), second, "le client retrouve les six barres");
		cockpit.seatControl().toggle(0);
		helper.assertTrue(ToolbarService.payload(ship, cockpit).changesSince(second).bars().isEmpty(), "équipement seul : aucune barre");
		ship.discard();
		helper.succeed();
	}

	/** Commande à distance : six barres, déclenchées par le pilote distant ; hors bornes refusé. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void remoteControlHasSixBars(GameTestHelper helper) {
		Probe pilot = RemoteControlGameTests.pilot(helper, GameType.CREATIVE, "sixbars", false);
		Drone drone = RemoteControlGameTests.slab(helper, pilot);
		RemoteControlBlockEntity remote = drone.remote(helper);
		remote.setActionList(5, only(2, new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(RemoteControlGameTests.take(pilot, drone), "prise en main");
					boolean dampeners = drone.ship().control().dampeners();
					helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(drone.ship().getId(), drone.control(), 5, 2)).accepted(),
						"barre 6 de la commande");
					helper.assertTrue(drone.ship().control().dampeners() != dampeners, "amortisseurs du drone basculés");
					helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(drone.ship().getId(), drone.control(), 6, 2)).outcome(),
						ToolbarService.Outcome.BAD_SLOT, "barre 7");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Barre affichée d'un pilote rassis d'office ---------------------------------------------------------------------

	/** Joueur de test dont le jeu, comme un vrai, déclare le canal des barres d'outils. */
	private static Probe listener(GameTestHelper helper, String name) {
		Probe player = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, name, true);
		ServerNetworkingImpl.getAddon(player.connection).handle(
			new RegistrationPayload(RegistrationPayload.REGISTER, List.of(SeatToolbarPayload.TYPE.id())));
		return player;
	}

	/** Messages de barre d'outils envoyés au joueur depuis la lecture précédente. */
	private static List<SeatToolbarPayload> sent(Probe player) {
		return player.sentPackets().stream()
			.map(packet -> packet instanceof ClientboundCustomPayloadPacket custom && custom.payload() instanceof SeatToolbarPayload payload ? payload : null)
			.filter(Objects::nonNull).toList();
	}

	/**
	 * Depuis la lecture précédente, le client a reçu les six barres du siège {@code seat} de {@code ship}, sans effacement ni autre siège
	 * avant elles ; {@code kept} : avec l'indice qui lui fait garder sa barre affichée.
	 */
	private static void assertShown(GameTestHelper helper, Probe player, ShipEntity ship, BlockPos seat, boolean kept, String when) {
		List<SeatToolbarPayload> sent = sent(player);
		helper.assertTrue(!sent.isEmpty(), when + " : aucune barre envoyée");
		SeatToolbarPayload first = sent.getFirst();
		helper.assertTrue(first.vehicleId() == ship.getId() && first.seat().equals(seat) && first.bars().size() == CockpitBlockEntity.BARS,
			when + " : six barres du siège " + seat.toShortString() + " du vaisseau " + ship.getId() + " attendues, reçu " + first);
		helper.assertValueEqual(first.reseated(), kept, when + " : barre affichée gardée");
		helper.assertTrue(sent.stream().skip(1).allMatch(payload -> payload.sameSeat(first) && !payload.reseated()),
			when + " : un seul message porte l'indice : " + sent);
	}

	/**
	 * Le poste part avec un morceau détaché : le pilote garde sa barre affichée. L'indice ne sert qu'une fois : le message suivant ne le porte
	 * plus, et il ne survit pas à un pilote levé avant la diffusion, qui reprend ensuite son poste sur la barre 1.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void splitKeepsTheShownBar(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, splittable(), new BlockPos(0, 2, 1));
		fill(cockpit(helper, ship), light(helper, ship));
		Probe pilot = listener(helper, "split");
		ShipEntity[] child = new ShipEntity[1];
		TestCleanups.always(helper, () -> RemoteControlGameTests.cleanup(helper, List.of(pilot), ship, child[0] == null ? ship : child[0]));
		helper.startSequence()
			.thenExecute(() -> helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "assis"))
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, ship, SEAT, false, "assis");
				TopologyTests.removeAndSplit(ship, BRIDGE);
				child[0] = TopologyTests.onlyChild(helper, ship);
				helper.assertTrue(pilot.getVehicle() == child[0], "pilote rassis dans le morceau");
			})
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, child[0], SEAT, true, "scission");
				cockpit(helper, child[0]).setActionList(2, ActionList.EMPTY);
			})
			.thenExecuteAfter(2, () -> {
				List<SeatToolbarPayload> next = sent(pilot);
				helper.assertTrue(next.size() == 1 && !next.getFirst().reseated(), "réglage suivant, sans l'indice : " + next);
				pilot.stopRiding();
				helper.assertTrue(child[0].reseatAfterTransit(pilot, SEAT), "rassis d'office");
				pilot.stopRiding();
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(sent(pilot), List.of(SeatToolbarPayload.CLEAR), "levé avant la diffusion : barres retirées");
				helper.assertValueEqual(child[0].trySeat(pilot, SEAT), InteractionResult.SUCCESS, "rassis de lui-même");
			})
			.thenExecuteAfter(2, () -> assertShown(helper, pilot, child[0], SEAT, false, "vraie prise de poste"))
			.thenSucceed();
	}

	/** Le vaisseau du pilote est absorbé par un autre : son poste change de monture et de place, sa barre affichée reste. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void mergeKeepsTheShownBar(GameTestHelper helper) {
		BlockPos survivorBlock = new BlockPos(4, 0, 1);
		BlockPos absorbedBlock = new BlockPos(-1, 0, 1);
		ShipBlockStorage plate = new ShipBlockStorage();
		TopologyTests.box(plate, BlockPos.ZERO, new BlockPos(3, 0, 2), TopologyTests.armor());
		plate.setBlockState(survivorBlock, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		ShipEntity survivor = TopologyTests.spawn(helper, plate, RemoteControlGameTests.ABOVE_CEILING);
		ShipBlockStorage storage = cockpitShip();
		storage.setBlockState(absorbedBlock, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		ShipEntity absorbed = TopologyTests.spawn(helper, storage, RemoteControlGameTests.ABOVE_CEILING.above(10));
		fill(cockpit(helper, absorbed), light(helper, absorbed));
		Probe pilot = listener(helper, "merge");
		TestCleanups.always(helper, () -> RemoteControlGameTests.cleanup(helper, List.of(pilot), survivor, absorbed));
		BlockPos moved = LocalMapping.merge(AxisRotation.IDENTITY, absorbedBlock, survivorBlock, Direction.EAST).apply(SEAT);
		helper.startSequence()
			.thenExecute(() -> helper.assertValueEqual(absorbed.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "assis"))
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, absorbed, SEAT, false, "assis");
				ShipMergeGameTests.align(survivor, survivorBlock, Direction.EAST, absorbed, absorbedBlock, AxisRotation.IDENTITY, new Vector3d(), 0.0);
				helper.assertValueEqual(MergeService.merge(survivor, survivorBlock, absorbed, absorbedBlock), MergeService.Result.MERGED, "fusion");
				helper.assertTrue(pilot.getVehicle() == survivor, "pilote rassis dans le survivant");
			})
			.thenExecuteAfter(2, () -> assertShown(helper, pilot, survivor, moved, true, "fusion"))
			.thenSucceed();
	}

	/** Changement de dimension : le vaisseau est recréé, le pilote garde sa barre affichée. Un passage annulé ne lui envoie rien. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void dimensionChangeKeepsTheShownBar(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		fill(cockpit(helper, ship), light(helper, ship));
		Probe pilot = listener(helper, "transit");
		Vec3 destination = new Vec3(ship.getX(), 170.0, ship.getZ());
		ShipEntity[] arrived = {ship};
		TestCleanups.always(helper, () -> {
			RemoteControlGameTests.cleanup(helper, List.of(pilot), ship, arrived[0]);
			OrbitGameTests.forceNether(nether, destination, false);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore prêts"))
			.thenExecute(() -> helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "assis"))
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, ship, SEAT, false, "assis");
				TestHooks.failNextTransfer();
				helper.assertTrue(ShipTransfer.transfer(ship, nether, destination, null) == null && pilot.getVehicle() == ship,
					"passage annulé, pilote rassis dans le même vaisseau");
			})
			.thenExecuteAfter(2, () -> {
				helper.assertValueEqual(sent(pilot), List.of(), "passage annulé : même siège, rien à envoyer");
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved != null && moved != ship && pilot.getVehicle() == moved, "transfert refusé");
				arrived[0] = moved;
			})
			.thenExecuteAfter(2, () -> assertShown(helper, pilot, arrived[0], SEAT, true, "changement de dimension"))
			.thenSucceed();
	}

	/**
	 * Pilote d'un drone, son corps assis à un poste. Le drone change de dimension : la session finit, il retrouve les barres de son poste sur
	 * la première, comme en rendant la main. Il commande un autre drone et le morceau qui porte son corps se détache : de même, l'indice
	 * vaudrait pour la barre du drone.
	 */
	@GameTest(environment = RemoteControlGameTests.REMOTE, maxTicks = 3000)
	public void backFromADroneStartsOnBarOne(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		Probe pilot = listener(helper, "drone");
		BlockPos bridge = new BlockPos(5, 0, 2);
		Drone first = RemoteControlGameTests.slab(helper, pilot);
		Drone second = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING.above(10), pilot, storage -> { });
		ShipEntity carrier = RemoteControlGameTests.slab(helper, RemoteControlGameTests.ABOVE_CEILING, pilot, storage -> {
			storage.setBlockState(bridge, TopologyTests.armor());
			TopologyTests.box(storage, new BlockPos(6, 0, 0), new BlockPos(7, 4, 4), TopologyTests.armor());
		}).ship();
		BlockPos seat = RemoteControlGameTests.SEAT;
		Vec3 destination = new Vec3(first.ship().getX(), 170.0, first.ship().getZ());
		List<ShipEntity> ships = new ArrayList<>(List.of(first.ship(), second.ship(), carrier));
		TestCleanups.always(helper, () -> {
			RemoteControlGameTests.cleanup(helper, List.of(pilot), ships.toArray(ShipEntity[]::new));
			OrbitGameTests.forceNether(nether, destination, false);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.ready(helper) && second.ready(helper) && OrbitGameTests.netherReady(nether, destination),
				"drones et chunks du Nether prêts"))
			.thenExecute(() -> {
				helper.assertValueEqual(carrier.trySeat(pilot, seat), InteractionResult.SUCCESS, "corps assis");
				helper.assertTrue(RemoteControlGameTests.take(pilot, first), "premier drone pris en main");
			})
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, first.ship(), first.control(), false, "premier drone");
				ShipEntity moved = ShipTransfer.transfer(first.ship(), nether, destination, null);
				helper.assertTrue(moved != null, "drone parti");
				ships.add(moved);
				helper.assertTrue(!RemoteSessions.hasSession(pilot), "session finie avec le départ du drone");
			})
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, carrier, seat, false, "drone parti");
				helper.assertTrue(RemoteControlGameTests.take(pilot, second), "second drone pris en main");
			})
			.thenExecuteAfter(2, () -> {
				assertShown(helper, pilot, second.ship(), second.control(), false, "second drone");
				TopologyTests.removeAndSplit(carrier, bridge);
				ships.add(TopologyTests.onlyChild(helper, carrier));
				helper.assertTrue(!RemoteSessions.hasSession(pilot) && pilot.getVehicle() == ships.getLast(), "corps rassis dans le morceau");
			})
			.thenExecuteAfter(2, () -> assertShown(helper, pilot, ships.getLast(), seat, false, "corps rassis d'office"))
			.thenSucceed();
	}
}
