package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListService;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.Equippable;
import com.spacecraft.logic.EventCondition;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.GridProperties;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.SensorBox;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalDiff;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.logic.terminal.TerminalSettings;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.ActionListEditPayload;
import com.spacecraft.network.payload.GridTerminalPayload;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Lot 2 de P9 (P9_DESIGN §6, §18 « Lot 2 ») : catalogue d'actions et de propriétés sur les blocs existants (portes, bouche,
 * connecteur, batterie, contenants), terminal de grille (liste exacte et coût, renommage et groupes qui survivent à
 * l'assemblage, au désassemblage et au rechargement, débit), éditeur de listes validé, minuterie (au tick près, boucle à
 * 1 Hz, rechargement), panneau de boutons (quadrants dans le monde et à bord, « utilisable par tous »), lampe, capteur
 * (joueur qui entre et sort et ouvre une porte, vaisseau tourné, filtres, coût), contrôleur d'événements (batterie faible
 * qui démarre un réacteur, contenants « au moins un » / « tous »), poste de pilotage avec barre d'outils (block entity
 * créée pour un vaisseau d'avant P9, déclenchement validé, actions en vol, équiper et tirer), droits entre grilles amarrées.
 */
public class LogicBlocksGameTests {
	private static final String NO_GRAVITY = TopologyTests.NO_GRAVITY;
	private static final String PROTECTION = TopologyTests.PROTECTION;

	/** « Mod de protection » de test : joueurs dont l'utilisation des blocs du monde est refusée. */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();
	/** Fausses cibles équipables (lampes de test), par block entity. */
	private static final Map<SEBlockEntity, Probe> PROBES = Collections.synchronizedMap(new WeakHashMap<>());

	/** Gâchette reçue par une lampe rendue équipable pour le test. */
	private static final class Probe implements Equippable {
		boolean held;
		/** Changements d'état (pressée, relâchée). */
		int changes;
		/** Appels « tenue » : pression puis réaffirmations, une par tick tant que la gâchette est tenue. */
		int presses;

		@Override
		public void setTriggerHeld(boolean held) {
			if (held != this.held) {
				changes++;
			}
			if (held) {
				presses++;
			}
			this.held = held;
		}
	}

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS);
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static ActionTarget ref(SEBlockEntity blockEntity) {
		return new ActionTarget.BlockRef(blockEntity.blockId());
	}

	private static ActionService.Result act(SEBlockEntity source, ActionTarget target, String action) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new AssertionError("source hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(target, action, ActionArg.NONE));
	}

	private static ActionList list(ActionSlot... slots) {
		ActionList list = ActionList.EMPTY;
		for (int i = 0; i < slots.length; i++) {
			list = list.with(i, Optional.ofNullable(slots[i]));
		}
		return list;
	}

	private static ActionSlot slot(SEBlockEntity target, String action) {
		return new ActionSlot(ref(target), action);
	}

	/** Batterie chargée (alimente les blocs logiques de sa grille). */
	private static BatteryBlockEntity battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		return battery;
	}

	private static <T extends BlockEntity> T place(GameTestHelper helper, BlockPos pos, BlockState state, Class<T> type) {
		helper.setBlock(pos, state);
		return helper.getBlockEntity(pos, type);
	}

	private static BlockState facing(net.minecraft.world.level.block.Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	private static long now(GameTestHelper helper) {
		return helper.getLevel().getServer().getTickCount();
	}

	// --- L2.1 : catalogue sur les blocs existants -----------------------------------------------------------

	/** Portes : « ouvrir » agit sur tout le groupe de portes (DoorGroups), une seconde fois sans effet ; « basculer » par groupe nommé. */
	@GameTest(maxTicks = 20)
	public void doorActionsOpenGroup(GameTestHelper helper) {
		BlockPos first = new BlockPos(2, 1, 2);
		SlidingDoorBlockEntity a = place(helper, first, facing(ModBlocks.SLIDING_DOOR, Direction.NORTH), SlidingDoorBlockEntity.class);
		SlidingDoorBlockEntity b = place(helper, first.east(), facing(ModBlocks.SLIDING_DOOR, Direction.NORTH), SlidingDoorBlockEntity.class);
		BatteryBlockEntity source = battery(helper, first.south());
		helper.assertValueEqual(act(source, ref(a), "open"), ActionService.Result.OK, "ouvrir");
		helper.assertTrue(helper.getBlockState(first).getValue(SlidingDoorBlock.OPEN) && helper.getBlockState(first.east()).getValue(SlidingDoorBlock.OPEN),
			"tout le groupe de portes ouvert");
		helper.assertValueEqual(act(source, ref(a), "open"), ActionService.Result.NO_EFFECT, "déjà ouverte");
		helper.assertValueEqual(PropertyRegistry.read(b, "open").orElse(-1), 1.0, "propriété open");
		b.addGroup("Portes");
		helper.assertValueEqual(act(source, new ActionTarget.GroupRef("Portes"), "toggle"), ActionService.Result.OK, "bascule par groupe");
		helper.assertTrue(!helper.getBlockState(first).getValue(SlidingDoorBlock.OPEN) && !helper.getBlockState(first.east()).getValue(SlidingDoorBlock.OPEN),
			"groupe refermé");
		helper.succeed();
	}

	/** Bouche d'aération : bascule pressuriser / dépressuriser, propriétés de mode et d'état. */
	@GameTest(maxTicks = 20)
	public void ventDepressurizeAction(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		AirVentBlockEntity vent = place(helper, pos, facing(ModBlocks.AIR_VENT, Direction.UP), AirVentBlockEntity.class);
		BatteryBlockEntity source = battery(helper, pos.east());
		helper.assertValueEqual(act(source, ref(vent), "depressurize_toggle"), ActionService.Result.OK, "bascule");
		helper.assertTrue(helper.getBlockState(pos).getValue(AirVentBlock.DEPRESSURIZE), "mode dépressuriser");
		helper.assertValueEqual(PropertyRegistry.read(vent, "depressurize").orElse(-1), 1.0, "propriété de mode");
		helper.assertTrue(PropertyRegistry.read(vent, "status").isPresent(), "propriété d'état");
		helper.assertValueEqual(act(source, ref(vent), "depressurize_toggle"), ActionService.Result.OK, "rebascule");
		helper.assertTrue(!helper.getBlockState(pos).getValue(AirVentBlock.DEPRESSURIZE), "mode pressuriser");
		helper.succeed();
	}

	/** Propriétés : charge et énergie de la batterie, remplissage d'un cargo, poussée d'un propulseur au repos, grille. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void batteryChargeProperty(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(pos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity() / 2.0);
		helper.assertTrue(Math.abs(PropertyRegistry.read(battery, "charge").orElse(-1) - 0.5) < 1.0e-9, "charge 50 %");
		helper.assertTrue(Math.abs(PropertyRegistry.read(battery, "stored_mwh").orElse(-1) - battery.capacity() / 2.0) < 1.0e-12, "énergie stockée");
		CargoContainerBlockEntity cargo = place(helper, pos.east(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.COBBLESTONE, 64));
		cargo.setItem(1, new ItemStack(Items.COBBLESTONE, 32));
		double expected = 1.5 / cargo.getContainerSize();
		helper.assertTrue(Math.abs(PropertyRegistry.read(cargo, "fill").orElse(-1) - expected) < 1.0e-9, "remplissage du cargo");
		ThrusterBlockEntity thruster = place(helper, pos.west(), AtmoThrusters.state(Direction.UP), ThrusterBlockEntity.class);
		helper.assertValueEqual(PropertyRegistry.read(thruster, "thrust").orElse(-1), 0.0, "propulseur au repos");
		GridContext context = battery.gridContext();
		helper.assertTrue(context != null && GridProperties.read(context, "speed").orElse(-1) == 0.0, "grille du monde : vitesse nulle");
		helper.assertTrue(GridProperties.read(context, "stored_mwh").isPresent() && GridProperties.read(context, "dampeners").orElse(-1) == 0.0,
			"propriétés de grille");
		helper.succeed();
	}

	/** Connecteur : « verrouiller » quand il est prêt (demande en phase d'amarrage), état 2, puis « déverrouiller », verrouillage auto. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void connectorLockAction(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		ConnectorBlockEntity connector = DockingTests.connectorEntity(a, DockingTests.CONNECTOR_A);
		helper.assertTrue(connector != null, "connecteur de A");
		helper.assertValueEqual(act(connector, ref(connector), "unlock"), ActionService.Result.NO_EFFECT, "libre : déverrouiller sans effet");
		helper.assertValueEqual(act(connector, ref(connector), "auto_lock_toggle"), ActionService.Result.OK, "verrouillage auto");
		helper.assertTrue(connector.autoLock() && PropertyRegistry.read(connector, "auto_lock").orElse(-1) == 1.0, "auto activé");
		helper.assertValueEqual(act(connector, ref(connector), "auto_lock_toggle"), ActionService.Result.OK, "rebascule");
		helper.assertTrue(!connector.autoLock(), "auto désactivé");
		boolean[] asked = new boolean[2];
		helper.onEachTick(() -> {
			if (!asked[0] && DockingTests.docking(helper).isReady(a, DockingTests.CONNECTOR_A)) {
				helper.assertValueEqual(PropertyRegistry.read(connector, "state").orElse(-1), 1.0, "état prêt");
				helper.assertValueEqual(act(connector, ref(connector), "lock"), ActionService.Result.OK, "verrouiller");
				asked[0] = true;
			} else if (asked[0] && !asked[1] && DockingTests.linked(a, DockingTests.CONNECTOR_A, com.spacecraft.ship.dock.DockLink.Kind.CONNECTOR)) {
				helper.assertValueEqual(a.getBlockState(DockingTests.CONNECTOR_A).getValue(ConnectorBlock.LINK), ConnectorBlock.LinkState.LOCKED, "verrouillé");
				helper.assertValueEqual(PropertyRegistry.read(connector, "state").orElse(-1), 2.0, "état verrouillé");
				helper.assertValueEqual(act(connector, ref(connector), "lock"), ActionService.Result.NO_EFFECT, "déjà verrouillé");
				helper.assertValueEqual(act(connector, ref(connector), "unlock"), ActionService.Result.OK, "déverrouiller");
				asked[1] = true;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(asked[1], "jamais verrouillé");
			helper.assertTrue(!DockingTests.linked(a, DockingTests.CONNECTOR_A, com.spacecraft.ship.dock.DockLink.Kind.CONNECTOR), "déverrouillé");
			a.discard();
			b.discard();
		});
	}

	// --- L2.2 : terminal de grille ----------------------------------------------------------------------

	/** Vaisseau de 300 lampes sur une dalle : terminal ouvert sur un bloc visé, entrées exactes, instantané en moins de 1 ms. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void terminalListsConstruct(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(19, 0, 14), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(19, 1, 14), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		// Bien au-dessus de la structure : le vaisseau (20 × 15) déborde de sa case et ne doit gêner aucun test voisin.
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 40, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 43, 1), uniqueName("term"));
		Vec3 anchor = ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 1, 0)));
		player.snapTo(anchor.x, anchor.y + 1.0, anchor.z, 0.0F, 90.0F);
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.Ship(ship.getId(), 0.0, new BlockPos(0, 1, 0), Direction.UP,
			new Vec3(0.5, 2.0, 0.5))), "terminal ouvert sur le bloc visé");
		helper.assertTrue(player.containerMenu instanceof GridTerminalMenu, "menu du terminal");
		GridTerminalMenu menu = (GridTerminalMenu) player.containerMenu;
		GridContext source = menu.source();
		helper.assertTrue(source != null && menu.stillValid(player), "ancre valide à portée");
		// Droits du joueur appliqués à chaque instantané, comme en jeu (revue finale, B1).
		ConstructView.Snapshot snapshot = ConstructView.snapshot(source, null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
		helper.assertValueEqual(snapshot.entries().size(), 300, "une entrée par lampe");
		LongOpenHashSet ids = new LongOpenHashSet();
		for (TerminalEntry entry : snapshot.entries()) {
			helper.assertTrue(entry.block() == ModBlocks.INTERIOR_LIGHT && entry.has(TerminalEntry.ON_OFF) && entry.has(TerminalEntry.FUNCTIONAL),
				"entrée " + entry);
			ids.add(entry.blockId());
		}
		helper.assertValueEqual(ids.size(), 300, "identifiants distincts");
		helper.assertTrue(!snapshot.header().truncated() && snapshot.header().members().size() == 1 && !snapshot.header().seated(), "en-tête");
		long[] times = new long[21];
		for (int i = 0; i < times.length; i++) {
			long start = System.nanoTime();
			ConstructView.snapshot(source, null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
			times[i] = System.nanoTime() - start;
		}
		Arrays.sort(times);
		double medianMs = times[times.length / 2] / 1.0e6;
		SpaceCraft.LOGGER.info("Terminal : instantané de 300 entrées en {} ms (médiane, cible 1 ms)", String.format("%.3f", medianMs));
		helper.assertTrue(medianMs <= 3.0, "instantané trop lent : " + medianMs + " ms (cible 1 ms, marge ×3)");
		Long2ObjectOpenHashMap<TerminalEntry> sent = new Long2ObjectOpenHashMap<>();
		snapshot.entries().forEach(entry -> sent.put(entry.blockId(), entry));
		InteriorLightBlockEntity renamed = TopologyTests.hosted(helper, ship, new BlockPos(3, 1, 3), InteriorLightBlockEntity.class);
		RateLimits.forget(player);
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(menu.containerId, renamed.blockId(), TerminalEditPayload.RENAME,
			"Plafonnier")), TerminalService.Outcome.CHANGED, "renommage par le terminal");
		TerminalDiff.Changes changes = TerminalDiff.compute(sent, ConstructView.snapshot(source, null, null).entries());
		helper.assertTrue(changes.upserts().size() == 1 && changes.upserts().getFirst().name().equals("Plafonnier") && changes.removed().isEmpty(),
			"différentiel : une seule entrée changée");
		player.closeContainer();
		ConstructionTests.remove(helper, player);
		ship.discard();
		helper.succeed();
	}

	/**
	 * Réglage {@code terminal.max_blocks} ({@link TerminalSettings#MAX_BLOCKS}) sur un cube de 4 096 lampes : 1 024 blocs listés par défaut,
	 * liste dite coupée ; au maximum, 4 000 blocs listés, rangés dans un groupe d'un seul lot, et l'envoi complet tient dans sa borne avec
	 * les noms les plus longs. Coût d'un passage journalisé ; il croît comme le nombre de blocs, d'où un défaut inchangé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void terminalListFollowsItsServerSetting(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(15, 15, 15), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		// Plus haut que le vaisseau de terminalListsConstruct ; construit et retiré dans le même tick.
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 80, 1));
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 97, 1), uniqueName("liste"));
		Vec3 anchor = ship.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 15, 0)));
		player.snapTo(anchor.x, anchor.y + 1.0, anchor.z, 0.0F, 90.0F);
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.Ship(ship.getId(), 0.0, new BlockPos(0, 15, 0), Direction.UP,
			new Vec3(0.5, 16.0, 0.5))), "terminal ouvert sur le bloc visé");
		GridTerminalMenu menu = (GridTerminalMenu) player.containerMenu;
		GridContext source = menu.source();
		helper.assertTrue(source != null, "ancre valide");
		source.grid().blockEntities().forEach(block -> block.setCustomName("€".repeat(CommonFields.NAME_MAX)));
		int saved = TerminalSettings.MAX_BLOCKS.get();
		try {
			ConstructView.Snapshot byDefault = ConstructView.snapshot(source, null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
			helper.assertValueEqual(byDefault.entries().size(), 1_024, "blocs listés par défaut");
			helper.assertTrue(byDefault.header().truncated(), "liste coupée annoncée");
			double defaultMs = medianSnapshotMs(helper, source, player);

			TerminalSettings.MAX_BLOCKS.set(TerminalSettings.MAX_BLOCKS.max());
			ConstructView.Snapshot raised = ConstructView.snapshot(source, null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
			helper.assertValueEqual(raised.entries().size(), 4_000, "blocs listés au maximum");
			helper.assertTrue(raised.header().truncated(), "quatre-vingt-seize blocs de trop : toujours annoncé");
			double raisedMs = medianSnapshotMs(helper, source, player);

			RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
			GridTerminalPayload.CODEC.encode(buf, new GridTerminalPayload(menu.containerId, true, Optional.of(raised.header()), raised.entries(), new long[0]));
			int bytes = buf.readableBytes();
			buf.release();
			SpaceCraft.LOGGER.info("Terminal : instantané de 1 024 entrées en {} ms, de 4 000 en {} ms (médianes) ; envoi complet de 4 000 : {} Kio",
				String.format("%.3f", defaultMs), String.format("%.3f", raisedMs), bytes / 1024);
			helper.assertTrue(bytes <= GridTerminalPayload.MAX_SIZE, "envoi complet trop gros : " + bytes + " octets");
			helper.assertTrue(raisedMs <= 12.0, "instantané trop lent : " + raisedMs + " ms (cible 4 ms, marge ×3)");

			List<Long> all = raised.entries().stream().map(TerminalEntry::blockId).toList();
			RateLimits.forget(player);
			TerminalService.BatchResult batch = TerminalService.onGroups(player, new TerminalGroupsPayload(menu.containerId, all, true, "Lampes"));
			helper.assertValueEqual(batch.changed(), 4_000, "blocs rangés dans un groupe d'un seul lot");
		} finally {
			TerminalSettings.MAX_BLOCKS.set(saved);
		}
		player.closeContainer();
		ConstructionTests.remove(helper, player);
		ship.discard();
		helper.succeed();
	}

	/** Durée médiane d'un instantané du terminal avec les droits du joueur, comme à chaque passage du menu. */
	private static double medianSnapshotMs(GameTestHelper helper, GridContext source, ServerPlayer player) {
		long[] times = new long[21];
		for (int i = 0; i < times.length; i++) {
			long start = System.nanoTime();
			ConstructView.snapshot(source, null, new TargetRights(new Agent.PlayerAgent(player), helper.getLevel()));
			times[i] = System.nanoTime() - start;
		}
		Arrays.sort(times);
		return times[times.length / 2] / 1.0e6;
	}

	/**
	 * Monde : renommer, grouper, arrêter, action sans argument par le terminal ; tout survit à l'assemblage, au désassemblage
	 * et au rechargement du NBT.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void renameAndGroups(GameTestHelper helper) {
		BlockPos lightPos = new BlockPos(2, 2, 2);
		InteriorLightBlockEntity light = place(helper, lightPos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		BatteryBlockEntity battery = battery(helper, lightPos.east());
		TimerBlockEntity timer = place(helper, lightPos.west(), facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), uniqueName("rename"));
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(helper.absolutePos(lightPos), Direction.UP,
			Vec3.atCenterOf(helper.absolutePos(lightPos)))), "terminal du monde");
		int id = player.containerMenu.containerId;
		long lightId = light.blockId();
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, lightId, TerminalEditPayload.RENAME, "Couloir")),
			TerminalService.Outcome.CHANGED, "renommer");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, lightId, TerminalEditPayload.GROUP_ADD, "Lampes")),
			TerminalService.Outcome.CHANGED, "groupe");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, lightId, TerminalEditPayload.GROUP_ADD, "Pont")),
			TerminalService.Outcome.CHANGED, "second groupe");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, lightId, TerminalEditPayload.GROUP_REMOVE, "Pont")),
			TerminalService.Outcome.CHANGED, "retrait");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, lightId, TerminalEditPayload.TOGGLE, "")),
			TerminalService.Outcome.CHANGED, "arrêt");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, timer.blockId(), TerminalEditPayload.ACTION, "start")),
			TerminalService.Outcome.CHANGED, "action sans argument (différée)");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, timer.blockId(), TerminalEditPayload.ACTION, "explode")),
			TerminalService.Outcome.REFUSED, "action inconnue");
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id, 0x5EEDL, TerminalEditPayload.RENAME, "x")),
			TerminalService.Outcome.MISSING, "bloc hors de la construction");
		helper.assertTrue(light.customName().equals("Couloir") && light.groups().equals(List.of("Lampes")) && !light.isEnabled(), "appliqué");
		player.closeContainer();
		helper.runAfterDelay(2, () -> {
			// Le joueur reste connecté jusqu'à l'exécution de son action différée (revue finale : un joueur déconnecté entre-temps
			// n'agit plus).
			ConstructionTests.remove(helper, player);
			helper.assertTrue(timer.running(), "minuterie démarrée par le terminal");
			ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(lightPos));
			helper.assertTrue(assembled.success(), "assemblage : " + assembled.message().getString());
			ShipEntity ship = assembled.ship();
			InteriorLightBlockEntity aboard = null;
			for (SEBlockEntity blockEntity : ship.blockEntityHost().blockEntities()) {
				if (blockEntity instanceof InteriorLightBlockEntity found) {
					aboard = found;
				}
			}
			helper.assertTrue(aboard != null && aboard.blockId() == lightId && aboard.customName().equals("Couloir")
				&& aboard.groups().equals(List.of("Lampes")) && !aboard.isEnabled(), "à bord : identifiant, nom, groupe, arrêt");
			CompoundTag saved = TopologyTests.save(helper, ship);
			ShipEntity reloaded = TopologyTests.read(helper, saved);
			InteriorLightBlockEntity reloadedLight = TopologyTests.hosted(helper, reloaded, aboard.gridPos(), InteriorLightBlockEntity.class);
			helper.assertTrue(reloadedLight.customName().equals("Couloir") && reloadedLight.groups().equals(List.of("Lampes")) && reloadedLight.blockId() == lightId,
				"vaisseau rechargé");
			reloaded.discard();
			ShipOperationResult disassembled = ShipDisassembler.disassemble(ship);
			helper.assertTrue(disassembled.success(), "désassemblage : " + disassembled.message().getString());
			InteriorLightBlockEntity back = helper.getBlockEntity(lightPos, InteriorLightBlockEntity.class);
			helper.assertTrue(back.customName().equals("Couloir") && back.groups().equals(List.of("Lampes")) && back.blockId() == lightId
				&& !back.isEnabled(), "désassemblé : tout est conservé");
			helper.succeed();
		});
	}

	/** Débit du terminal : 10 modifications par seconde au plus ; un autre numéro de menu est refusé. */
	@GameTest(maxTicks = 20)
	public void editRateLimited(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		InteriorLightBlockEntity light = place(helper, pos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		battery(helper, pos.east());
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), uniqueName("rate"));
		RateLimits.forget(player);
		helper.assertTrue(TerminalService.open(player, new ToolTarget.World(helper.absolutePos(pos), Direction.UP, Vec3.atCenterOf(helper.absolutePos(pos)))),
			"terminal");
		int id = player.containerMenu.containerId;
		helper.assertValueEqual(TerminalService.onEdit(player, new TerminalEditPayload(id + 1, light.blockId(), TerminalEditPayload.TOGGLE, "")),
			TerminalService.Outcome.NO_MENU, "autre menu");
		int accepted = 0;
		int limited = 0;
		for (int i = 0; i < 12; i++) {
			TerminalService.Outcome outcome = TerminalService.onEdit(player, new TerminalEditPayload(id, light.blockId(), TerminalEditPayload.TOGGLE, ""));
			if (outcome == TerminalService.Outcome.RATE_LIMITED) {
				limited++;
			} else {
				accepted++;
			}
		}
		helper.assertValueEqual(accepted, 10, "10 par seconde");
		helper.assertValueEqual(limited, 2, "au-delà : refusées");
		player.closeContainer();
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	// --- L2.3 : éditeur de listes ----------------------------------------------------------------------------

	/** Éditeur de listes : cible hors construction, action inconnue, argument refusé, equip hors barre ; emplacement valide appliqué. */
	@GameTest(maxTicks = 20)
	public void actionListEditValidated(GameTestHelper helper) {
		BlockPos timerPos = new BlockPos(2, 1, 2);
		TimerBlockEntity timer = place(helper, timerPos, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		InteriorLightBlockEntity light = place(helper, timerPos.east(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		InteriorLightBlockEntity far = place(helper, new BlockPos(6, 1, 6), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 4), uniqueName("edit"));
		RateLimits.forget(player);
		GridContext context = timer.gridContext();
		helper.assertTrue(context != null, "grille de la minuterie");
		helper.assertValueEqual(((TimerBlock) ModBlocks.TIMER_BLOCK).useInGrid(context, helper.getBlockState(timerPos), helper.absolutePos(timerPos),
			player, new BlockHitResult(Vec3.atCenterOf(helper.absolutePos(timerPos)), Direction.NORTH, helper.absolutePos(timerPos), false)),
			InteractionResult.SUCCESS, "clic sur la minuterie");
		helper.assertTrue(player.containerMenu instanceof com.spacecraft.content.menu.LogicBlockMenu, "écran propre de la minuterie");
		int id = player.containerMenu.containerId;
		helper.assertValueEqual(edit(player, id, 0, 0, slot(far, "on")), ActionListService.Outcome.MISSING_TARGET, "hors construction");
		helper.assertValueEqual(edit(player, id, 0, 0, slot(light, "explode")), ActionListService.Outcome.UNKNOWN_ACTION, "action inconnue");
		helper.assertValueEqual(edit(player, id, 0, 0, new ActionSlot(ref(light), "on", new ActionArg.Num(3.0))), ActionListService.Outcome.BAD_ARG,
			"argument refusé");
		helper.assertValueEqual(edit(player, id, 0, 0, slot(light, EquipService.EQUIP)), ActionListService.Outcome.UNKNOWN_ACTION, "equip hors barre");
		helper.assertValueEqual(edit(player, id, 1, 0, slot(light, "on")), ActionListService.Outcome.BAD_LIST, "liste inexistante");
		helper.assertValueEqual(edit(player, id, 0, 9, slot(light, "on")), ActionListService.Outcome.BAD_LIST, "emplacement inexistant");
		helper.assertValueEqual(edit(player, id, 0, 4, slot(light, "off")), ActionListService.Outcome.CHANGED, "emplacement valide");
		helper.assertValueEqual(edit(player, id, 0, 5, new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")),
			ActionListService.Outcome.CHANGED, "action de grille");
		helper.assertTrue(timer.actionList(0).get(4).orElseThrow().actionId().equals("off"), "liste appliquée");
		helper.assertValueEqual(ActionListService.onEdit(player, new ActionListEditPayload(id, 0, 4, Optional.empty())), ActionListService.Outcome.CHANGED,
			"effacé");
		helper.assertTrue(timer.actionList(0).get(4).isEmpty(), "emplacement vide");
		player.closeContainer();
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	private static ActionListService.Outcome edit(ServerPlayer player, int containerId, int list, int slot, ActionSlot value) {
		return ActionListService.onEdit(player, new ActionListEditPayload(containerId, list, slot, Optional.of(value)));
	}

	// --- L2.4 : minuterie --------------------------------------------------------------------------------

	/** Délai d'une seconde : « démarrer » demandé au tick T0, déclenchement exactement à T0 + 20, la lampe s'allume. */
	@GameTest(maxTicks = 80)
	public void timerFiresAfterDelay(GameTestHelper helper) {
		BlockPos timerPos = new BlockPos(2, 1, 2);
		TimerBlockEntity timer = place(helper, timerPos, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		BatteryBlockEntity battery = battery(helper, timerPos.east());
		InteriorLightBlockEntity light = place(helper, timerPos.west(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		light.setEnabled(false);
		helper.assertTrue(timer.setDelayTicks(20), "délai 1 s");
		timer.setActionList(0, list(slot(light, "on")));
		long[] marks = {-1, -1};
		helper.runAfterDelay(3, () -> {
			helper.assertTrue(timer.isPowered(), "minuterie alimentée");
			marks[0] = now(helper);
			helper.assertValueEqual(act(battery, ref(timer), "start"), ActionService.Result.DEFERRED, "démarrer (différée)");
		});
		helper.onEachTick(() -> {
			if (marks[0] >= 0 && marks[1] < 0 && timer.fired() > 0) {
				marks[1] = now(helper);
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(marks[1] >= 0, "pas encore déclenchée");
			helper.assertValueEqual(marks[1] - marks[0], 20L, "déclenchée au tick près");
			helper.assertTrue(light.isEnabled() && !timer.running(), "liste exécutée, minuterie arrêtée");
			helper.assertTrue(!helper.getBlockState(timerPos).getValue(TimerBlock.RUNNING), "état visuel arrêté");
		});
	}

	/** Boucle sur soi (« démarrer » dans sa propre liste) : exactement 10 déclenchements en 200 ticks, période de 20 ticks. */
	@GameTest(maxTicks = 300)
	public void timerLoopsAtOneHertz(GameTestHelper helper) {
		BlockPos timerPos = new BlockPos(2, 1, 2);
		TimerBlockEntity timer = place(helper, timerPos, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		BatteryBlockEntity battery = battery(helper, timerPos.east());
		InteriorLightBlockEntity light = place(helper, timerPos.west(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		timer.setDelayTicks(20);
		timer.setActionList(0, list(slot(timer, "start"), slot(light, "onoff")));
		List<Long> fires = new ArrayList<>();
		long[] start = {-1};
		int[] seen = {0};
		helper.runAfterDelay(3, () -> {
			start[0] = now(helper);
			act(battery, ref(timer), "start");
		});
		helper.onEachTick(() -> {
			if (start[0] >= 0 && timer.fired() > seen[0]) {
				seen[0] = timer.fired();
				fires.add(now(helper) - start[0]);
			}
		});
		helper.runAfterDelay(3 + 200 + 5, () -> {
			List<Long> within = fires.stream().filter(tick -> tick <= 200).toList();
			helper.assertValueEqual(within.size(), 10, "10 déclenchements en 200 ticks : " + fires);
			for (int i = 0; i < within.size(); i++) {
				helper.assertValueEqual(within.get(i), 20L * (i + 1), "période exacte : " + fires);
			}
			timer.stop();
			timer.setActionList(0, ActionList.EMPTY);
			helper.succeed();
		});
	}

	/** Décompte en cours, délai, liste : relus à l'identique d'un NBT sauvegardé. */
	@GameTest(maxTicks = 40)
	public void timerStateSurvivesReload(GameTestHelper helper) {
		BlockPos timerPos = new BlockPos(2, 1, 2);
		TimerBlockEntity timer = place(helper, timerPos, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH), TimerBlockEntity.class);
		battery(helper, timerPos.east());
		timer.setDelayTicks(400);
		ActionList actions = list(slot(timer, "start"), null, new ActionSlot(new ActionTarget.GroupRef("Portes"), "toggle"));
		timer.setActionList(0, actions);
		timer.start();
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(timer.running() && timer.remainingTicks() < 400, "décompte en cours : " + timer.remainingTicks());
			ServerLevel level = helper.getLevel();
			CompoundTag saved = timer.saveWithFullMetadata(level.registryAccess());
			BlockEntity loaded = BlockEntity.loadStatic(helper.absolutePos(timerPos), helper.getBlockState(timerPos), saved, level.registryAccess());
			helper.assertTrue(loaded instanceof TimerBlockEntity, "relue : " + loaded);
			TimerBlockEntity copy = (TimerBlockEntity) loaded;
			helper.assertTrue(copy.running() && copy.remainingTicks() == timer.remainingTicks() && copy.delayTicks() == 400, "décompte relu");
			helper.assertValueEqual(copy.actionList(0), actions, "liste relue");
			helper.assertValueEqual(copy.blockId(), timer.blockId(), "identifiant relu");
			timer.stop();
			helper.succeed();
		});
	}

	// --- L2.5 : panneau de boutons et lampe ----------------------------------------------------------------

	/** Monde puis vaisseau (point d'impact local) : chaque quadrant de la face avant déclenche la liste de son bouton. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void buttonQuadrantSelectsAction(GameTestHelper helper) {
		BlockPos panelPos = new BlockPos(2, 1, 2);
		ButtonPanelBlockEntity panel = place(helper, panelPos, facing(ModBlocks.BUTTON_PANEL, Direction.NORTH), ButtonPanelBlockEntity.class);
		battery(helper, panelPos.east());
		List<InteriorLightBlockEntity> lights = new ArrayList<>();
		for (BlockPos pos : List.of(panelPos.south(), panelPos.above(), panelPos.east().above(), panelPos.west())) {
			lights.add(place(helper, pos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class));
		}
		for (int i = 0; i < 4; i++) {
			panel.setActionList(i, list(slot(lights.get(i), "off")));
		}
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 0), uniqueName("button"));
		// Vu du nord : le haut à gauche est à l'est (x grand), le haut à droite à l'ouest.
		double[][] points = {{0.8, 0.8}, {0.2, 0.8}, {0.8, 0.2}, {0.2, 0.2}};
		helper.runAfterDelay(3, () -> {
			GridContext context = panel.gridContext();
			BlockPos world = helper.absolutePos(panelPos);
			for (int i = 0; i < 4; i++) {
				Vec3 hit = Vec3.atLowerCornerOf(world).add(points[i][0], points[i][1], 0.0);
				((ButtonPanelBlock) ModBlocks.BUTTON_PANEL).useInGrid(context, helper.getBlockState(panelPos), world, player,
					new BlockHitResult(hit, Direction.NORTH, world, false));
				helper.assertValueEqual(panel.lastButton(), i, "quadrant " + i + " (monde)");
				for (int j = 0; j < 4; j++) {
					helper.assertValueEqual(lights.get(j).isEnabled(), j > i, "lampe " + j + " après le bouton " + i);
				}
			}
			helper.assertTrue(helper.getBlockState(panelPos).getValue(ButtonPanelBlock.PRESSED), "face allumée");

			ShipBlockStorage storage = new ShipBlockStorage();
			TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
			storage.setBlockState(new BlockPos(1, 1, 1), facing(ModBlocks.BUTTON_PANEL, Direction.EAST));
			storage.setBlockState(new BlockPos(1, 1, 2), ModBlocks.BATTERY.defaultBlockState());
			storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
			ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 4, 4));
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotateY(Math.toRadians(30.0)));
			ButtonPanelBlockEntity shipPanel = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 1), ButtonPanelBlockEntity.class);
			BatteryBlockEntity shipBattery = TopologyTests.hosted(helper, ship, new BlockPos(1, 1, 2), BatteryBlockEntity.class);
			shipBattery.setStored(shipBattery.capacity());
			InteriorLightBlockEntity shipLight = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), InteriorLightBlockEntity.class);
			shipPanel.setActionList(3, list(slot(shipLight, "off")));
			helper.runAfterDelay(3, () -> {
				// Face est (x = 1) vue de l'est : la droite du joueur est au nord (z petit) ; en bas à droite = quadrant 3.
				BlockPos local = new BlockPos(1, 1, 1);
				Vec3 hit = Vec3.atLowerCornerOf(local).add(1.0, 0.2, 0.2);
				Vec3 eye = ship.getTransform().toWorld(Vec3.atCenterOf(local).add(1.5, 0.0, 0.0));
				player.snapTo(eye.x, eye.y - 1.0, eye.z, 0.0F, 0.0F);
				((ButtonPanelBlock) ModBlocks.BUTTON_PANEL).useInGrid(ship.gridContext(), ship.getBlockState(local), local, player,
					new BlockHitResult(hit, Direction.EAST, local, false));
				helper.assertValueEqual(shipPanel.lastButton(), 3, "quadrant 3 à bord (point local, vaisseau tourné)");
				helper.assertTrue(!shipLight.isEnabled(), "lampe de bord éteinte");
				ConstructionTests.remove(helper, player);
				ship.discard();
				helper.succeed();
			});
		});
	}

	/** « Utilisable par tous » : refusé à qui ne peut pas configurer le bloc (protection), accordé une fois le drapeau posé. */
	@GameTest(maxTicks = 20)
	public void anyoneCanUseFlag(GameTestHelper helper) {
		BlockPos panelPos = new BlockPos(2, 1, 2);
		ButtonPanelBlockEntity panel = place(helper, panelPos, facing(ModBlocks.BUTTON_PANEL, Direction.NORTH), ButtonPanelBlockEntity.class);
		battery(helper, panelPos.east());
		InteriorLightBlockEntity light = place(helper, panelPos.south(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		panel.setActionList(0, list(slot(light, "off")));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 1, 0), uniqueName("stranger"));
		DENY_USE.add(stranger.getUUID());
		helper.runAfterDelay(3, () -> {
			try {
				GridContext context = panel.gridContext();
				helper.assertValueEqual(panel.press(stranger, context, 0), ButtonPanelBlockEntity.Press.DENIED, "protégé : refusé");
				helper.assertTrue(light.isEnabled(), "rien exécuté");
				panel.setAnyone(true);
				helper.assertValueEqual(panel.press(stranger, context, 0), ButtonPanelBlockEntity.Press.DONE, "utilisable par tous");
				helper.assertTrue(!light.isEnabled(), "liste exécutée");
			} finally {
				DENY_USE.remove(stranger.getUUID());
				ConstructionTests.remove(helper, stranger);
			}
			helper.succeed();
		});
	}

	/** Lampe : allumée alimentée (lumière 15 vue du niveau), éteinte par une action, puis faute d'énergie. */
	@GameTest(maxTicks = 80)
	public void lightTogglesAndEmits(GameTestHelper helper) {
		BlockPos lightPos = new BlockPos(2, 2, 2);
		InteriorLightBlockEntity light = place(helper, lightPos, ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		BatteryBlockEntity battery = battery(helper, lightPos.east());
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(helper.getBlockState(lightPos).getValue(InteriorLightBlock.LIT), "lampe allumée");
				helper.assertValueEqual(helper.getBlockState(lightPos).getLightEmission(), 15, "émission 15");
				int light15 = helper.getLevel().getBrightness(LightLayer.BLOCK, helper.absolutePos(lightPos.above()));
				helper.assertTrue(light15 >= 14, "lumière autour de la lampe : " + light15);
				helper.assertValueEqual(PropertyRegistry.read(light, "lit").orElse(-1), 1.0, "propriété lit");
			})
			.thenExecute(() -> helper.assertValueEqual(act(battery, ref(light), "off"), ActionService.Result.OK, "arrêt"))
			.thenWaitUntil(() -> helper.assertTrue(!helper.getBlockState(lightPos).getValue(InteriorLightBlock.LIT), "éteinte à l'arrêt"))
			.thenExecute(() -> {
				light.setEnabled(true);
				battery.setStored(0.0);
			})
			.thenWaitUntil(() -> helper.assertTrue(!helper.getBlockState(lightPos).getValue(InteriorLightBlock.LIT), "éteinte sans énergie"))
			.thenSucceed();
	}

	// --- L2.6 : capteur ----------------------------------------------------------------------------------

	/** Un joueur entre dans la boîte du capteur : la porte s'ouvre (front montant) ; il en sort : elle se ferme (front descendant). */
	@GameTest(maxTicks = 120)
	public void sensorDetectsPlayerEnterLeave(GameTestHelper helper) {
		BlockPos sensorPos = new BlockPos(2, 1, 1);
		SensorBlockEntity sensor = place(helper, sensorPos, facing(ModBlocks.SENSOR, Direction.SOUTH), SensorBlockEntity.class);
		battery(helper, sensorPos.west());
		SlidingDoorBlockEntity door = place(helper, sensorPos.west().west(), facing(ModBlocks.SLIDING_DOOR, Direction.EAST), SlidingDoorBlockEntity.class);
		for (int i = 0; i < SensorBox.COUNT; i++) {
			sensor.setExtent(i, i == SensorBox.FRONT ? 3 : 1);
		}
		sensor.setActionList(SensorBlockEntity.LIST_DETECT, list(slot(door, "open")));
		sensor.setActionList(SensorBlockEntity.LIST_LOST, list(slot(door, "close")));
		BlockPos doorPos = sensorPos.west().west();
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 7), uniqueName("visitor"));
		helper.startSequence()
			.thenExecuteAfter(12, () -> helper.assertTrue(!sensor.active() && !helper.getBlockState(doorPos).getValue(SlidingDoorBlock.OPEN), "personne"))
			.thenExecute(() -> {
				Vec3 inside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 1, 4)));
				player.snapTo(inside.x, inside.y, inside.z, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(sensor.active() && helper.getBlockState(doorPos).getValue(SlidingDoorBlock.OPEN), "entré : porte ouverte"))
			.thenExecute(() -> helper.assertTrue(helper.getBlockState(sensorPos).getValue(SensorBlock.ACTIVE), "face allumée"))
			.thenExecute(() -> {
				Vec3 outside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(2, 1, 7)));
				player.snapTo(outside.x, outside.y, outside.z, 0.0F, 0.0F);
			})
			.thenWaitUntil(() -> helper.assertTrue(!sensor.active() && !helper.getBlockState(doorPos).getValue(SlidingDoorBlock.OPEN), "sorti : porte fermée"))
			.thenExecute(() -> ConstructionTests.remove(helper, player))
			.thenSucceed();
	}

	/** Vaisseau tourné de 30° : la boîte locale est exacte (un point dans la boîte monde conservatrice mais hors boîte locale ne compte pas). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void sensorOnRotatedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 3), TopologyTests.armor());
		storage.setBlockState(new BlockPos(2, 1, 2), facing(ModBlocks.SENSOR, Direction.EAST));
		storage.setBlockState(new BlockPos(1, 1, 2), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 3, 1));
		ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotateY(Math.toRadians(30.0)));
		SensorBlockEntity sensor = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 2), SensorBlockEntity.class);
		for (int i = 0; i < SensorBox.COUNT; i++) {
			sensor.setExtent(i, i == SensorBox.FRONT ? 4 : 1);
		}
		AABB local = sensor.localBox();
		AABB world = ship.getTransform().toWorldAabb(local);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 8, 1), uniqueName("probe"));
		Vec3 insideLocal = new Vec3(5.5, 1.5, 2.5);
		helper.assertTrue(SensorBox.contains(local, insideLocal.x, insideLocal.y, insideLocal.z), "point dans la boîte locale");
		placeCenter(player, ship.getTransform().toWorld(insideLocal));
		helper.assertTrue(sensor.scan(ship.gridContext()) == 1, "joueur détecté dans la boîte locale");
		Vec3 cornerLocal = null;
		for (double z = local.maxZ + 0.2; z < local.maxZ + 6 && cornerLocal == null; z += 0.25) {
			for (double x = local.minX; x <= local.maxX && cornerLocal == null; x += 0.25) {
				Vec3 candidate = new Vec3(x, 1.5, z);
				Vec3 at = ship.getTransform().toWorld(candidate);
				if (world.contains(at) && !SensorBox.contains(local, candidate.x, candidate.y, candidate.z)) {
					cornerLocal = candidate;
				}
			}
		}
		helper.assertTrue(cornerLocal != null, "point de la boîte monde hors de la boîte locale introuvable");
		placeCenter(player, ship.getTransform().toWorld(cornerLocal));
		helper.assertValueEqual(sensor.scan(ship.gridContext()), 0, "hors de la boîte locale : non détecté (" + cornerLocal + ")");
		ConstructionTests.remove(helper, player);
		ship.discard();
		helper.succeed();
	}

	/** Place le joueur pour que le centre de sa boîte soit en {@code center}. */
	private static void placeCenter(ServerPlayer player, Vec3 center) {
		double half = player.getBbHeight() / 2.0;
		player.snapTo(center.x, center.y - half, center.z, 0.0F, 0.0F);
	}

	/** Filtres : un zombie et un objet ignorés par défaut, détectés une fois leur catégorie cochée ; joueurs décochés. */
	@GameTest(maxTicks = 20)
	public void sensorFilters(GameTestHelper helper) {
		BlockPos sensorPos = new BlockPos(1, 1, 1);
		SensorBlockEntity sensor = place(helper, sensorPos, facing(ModBlocks.SENSOR, Direction.SOUTH), SensorBlockEntity.class);
		battery(helper, sensorPos.west());
		// Boîte gardée dans la structure du test (les joueurs des tests voisins n'y entrent pas).
		for (int i = 0; i < SensorBox.COUNT; i++) {
			sensor.setExtent(i, i == SensorBox.FRONT ? 4 : 2);
		}
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new BlockPos(1, 1, 3));
		zombie.setNoAi(true);
		GridContext context = sensor.gridContext();
		helper.assertValueEqual(sensor.scan(context), 0, "joueurs seulement par défaut");
		sensor.setFilters(SensorBlockEntity.MONSTERS);
		helper.assertValueEqual(sensor.scan(context), 1, "monstres cochés");
		ItemEntity item = helper.spawnItem(Items.STONE, new Vec3(1.5, 1.5, 4.5));
		helper.assertValueEqual(sensor.scan(context), 1, "objets non cochés");
		sensor.setFilters(SensorBlockEntity.MONSTERS | SensorBlockEntity.ITEMS);
		helper.assertValueEqual(sensor.scan(context), 2, "objets cochés");
		sensor.setFilters(SensorBlockEntity.ANIMALS);
		helper.assertValueEqual(sensor.scan(context), 0, "ni animal ni joueur");
		zombie.discard();
		item.discard();
		helper.succeed();
	}

	/** Coût : 100 capteurs à bord balayant tous les 10 ticks (10 balayages par tick), avec quelques entités : au plus 0,3 ms/tick. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void sensorScanCost(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(9, 0, 9), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(9, 1, 9), facing(ModBlocks.SENSOR, Direction.UP));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 30, 1));
		List<SensorBlockEntity> sensors = new ArrayList<>();
		for (SEBlockEntity blockEntity : ship.blockEntityHost().blockEntities()) {
			if (blockEntity instanceof SensorBlockEntity sensor) {
				sensor.setFilters(SensorBlockEntity.OWNER_CREW | SensorBlockEntity.OTHER_PLAYERS | SensorBlockEntity.MONSTERS | SensorBlockEntity.SHIPS);
				sensors.add(sensor);
			}
		}
		helper.assertValueEqual(sensors.size(), 100, "100 capteurs");
		List<ServerPlayer> players = new ArrayList<>();
		for (int i = 0; i < 3; i++) {
			players.add(ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2 + 2 * i, 33, 3), uniqueName("crowd")));
		}
		GridContext context = ship.gridContext();
		for (SensorBlockEntity sensor : sensors) {
			sensor.scan(context);
		}
		long best = Long.MAX_VALUE;
		for (int round = 0; round < 5; round++) {
			long start = System.nanoTime();
			for (SensorBlockEntity sensor : sensors) {
				sensor.scan(context);
			}
			best = Math.min(best, System.nanoTime() - start);
		}
		double perTickMs = best / 1.0e6 / 10.0;
		SpaceCraft.LOGGER.info("Capteurs : 100 balayages en {} ms, soit {} ms/tick (cible 0,3)", String.format("%.3f", best / 1.0e6),
			String.format("%.4f", perTickMs));
		helper.assertTrue(perTickMs <= 0.9, "capteurs trop coûteux : " + perTickMs + " ms/tick (cible 0,3, marge ×3)");
		players.forEach(player -> ConstructionTests.remove(helper, player));
		ship.discard();
		helper.succeed();
	}

	// --- L2.7 : contrôleur d'événements --------------------------------------------------------------------

	/** Batterie à 10 % : le contrôleur (charge ≤ 20 %) démarre le réacteur ; rechargée, la condition levée l'arrête. */
	@GameTest(maxTicks = 120)
	public void batteryLowStartsReactor(GameTestHelper helper) {
		BlockPos batteryPos = new BlockPos(2, 1, 2);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity() * 0.1);
		ReactorBlockEntity reactor = place(helper, batteryPos.east(), ModBlocks.SMALL_REACTOR.defaultBlockState(), ReactorBlockEntity.class);
		reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 4));
		reactor.setEnabled(false);
		EventControllerBlockEntity controller = place(helper, batteryPos.south(), facing(ModBlocks.EVENT_CONTROLLER, Direction.NORTH),
			EventControllerBlockEntity.class);
		controller.configureCondition("charge", EventCondition.Comparator.AT_MOST, 0.2, EventCondition.Combine.ANY);
		controller.addTarget(ref(battery));
		controller.setActionList(EventControllerBlockEntity.LIST_MET, list(slot(reactor, "on")));
		controller.setActionList(EventControllerBlockEntity.LIST_CLEARED, list(slot(reactor, "off")));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(controller.active() && reactor.isEnabled(), "batterie faible : réacteur démarré"))
			.thenExecute(() -> battery.setStored(battery.capacity()))
			.thenWaitUntil(() -> helper.assertTrue(!controller.active() && !reactor.isEnabled(), "rechargée : réacteur arrêté"))
			.thenSucceed();
	}

	/** Contenants d'un groupe (remplissage ≥ 50 %) : « au moins un » puis « tous », sur fronts (la lampe suit). */
	@GameTest(maxTicks = 200)
	public void cargoFillAnyAll(GameTestHelper helper) {
		BlockPos controllerPos = new BlockPos(2, 1, 2);
		EventControllerBlockEntity controller = place(helper, controllerPos, facing(ModBlocks.EVENT_CONTROLLER, Direction.NORTH),
			EventControllerBlockEntity.class);
		battery(helper, controllerPos.east());
		CargoContainerBlockEntity first = place(helper, controllerPos.west(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(),
			CargoContainerBlockEntity.class);
		CargoContainerBlockEntity second = place(helper, controllerPos.west().south(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(),
			CargoContainerBlockEntity.class);
		InteriorLightBlockEntity light = place(helper, controllerPos.south(), ModBlocks.INTERIOR_LIGHT.defaultBlockState(), InteriorLightBlockEntity.class);
		first.addGroup("Soutes");
		second.addGroup("Soutes");
		controller.configureCondition("fill", EventCondition.Comparator.AT_LEAST, 0.5, EventCondition.Combine.ANY);
		controller.addTarget(new ActionTarget.GroupRef("Soutes"));
		controller.setActionList(EventControllerBlockEntity.LIST_MET, list(slot(light, "off")));
		controller.setActionList(EventControllerBlockEntity.LIST_CLEARED, list(slot(light, "on")));
		helper.startSequence()
			.thenExecuteAfter(12, () -> helper.assertTrue(!controller.active() && light.isEnabled(), "soutes vides"))
			.thenExecute(() -> fillAll(first))
			.thenWaitUntil(() -> helper.assertTrue(controller.active() && !light.isEnabled(), "une soute pleine : condition remplie"))
			.thenExecute(() -> controller.configureCondition("fill", EventCondition.Comparator.AT_LEAST, 0.5, EventCondition.Combine.ALL))
			.thenWaitUntil(() -> helper.assertTrue(!controller.active() && light.isEnabled(), "toutes : condition levée"))
			.thenExecute(() -> fillAll(second))
			.thenWaitUntil(() -> helper.assertTrue(controller.active() && !light.isEnabled(), "toutes pleines : condition remplie"))
			.thenSucceed();
	}

	private static void fillAll(CargoContainerBlockEntity cargo) {
		for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
			cargo.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
	}

	// --- L2.8 : poste de pilotage, barre d'outils --------------------------------------------------------------

	/** Petit vaisseau : poste (1,1,1), batterie (2,1,1), lampe (0,1,1), connecteur avant (1,1,0), dalle d'armure. */
	private static ShipBlockStorage cockpitShip() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		Cockpits.put(storage, new BlockPos(1, 1, 1), Direction.NORTH);
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		return storage;
	}

	private static final BlockPos SEAT = new BlockPos(1, 1, 1);

	/** Vaisseau d'avant P9 (poste sans NBT de block entity) : la block entity est créée, garde sa barre au rechargement, le poste sert. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void cockpitGetsBlockEntity(GameTestHelper helper) {
		ShipBlockStorage storage = cockpitShip();
		helper.assertTrue(storage.getBlockEntityData(SEAT) == null, "aucun NBT de poste (vaisseau d'avant P9)");
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, SEAT, CockpitBlockEntity.class);
		helper.assertTrue(!cockpit.hasOnOff(), "poste sans marche/arrêt");
		InteriorLightBlockEntity light = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), InteriorLightBlockEntity.class);
		ActionList toolbar = list(slot(light, "onoff"), new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle"));
		cockpit.setToolbar(toolbar);
		ShipEntity reloaded = TopologyTests.read(helper, TopologyTests.save(helper, ship));
		helper.assertValueEqual(TopologyTests.hosted(helper, reloaded, SEAT, CockpitBlockEntity.class).toolbar(), toolbar, "barre relue");
		reloaded.discard();
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 2), uniqueName("pilot"));
		helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "le poste sert toujours");
		SeatToolbarPayload.Bar payload = ToolbarService.payload(ship, cockpit).bar(0);
		helper.assertTrue(payload.slot(0).labelKey().equals("action.spacecraft.onoff") && payload.slot(0).has(SeatToolbarPayload.ON)
			&& payload.slot(0).icon() == ModBlocks.INTERIOR_LIGHT.asItem(), "affichage de l'emplacement 1 : " + payload.slot(0));
		helper.assertTrue(payload.slot(1).action().isPresent() && payload.slot(2).action().isEmpty(), "emplacements 2 et 3");
		pilot.stopRiding();
		ConstructionTests.remove(helper, pilot);
		ship.discard();
		helper.succeed();
	}

	/** Déclenchement validé : non assis, emplacement hors bornes, vide ; 10 par seconde ; l'action part pour le joueur. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void toolbarTriggerValidated(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, SEAT, CockpitBlockEntity.class);
		InteriorLightBlockEntity light = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), InteriorLightBlockEntity.class);
		cockpit.setToolbar(list(slot(light, "onoff")));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 2), uniqueName("pilot"));
		RateLimits.forget(pilot);
		helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 0)).outcome(),
			ToolbarService.Outcome.NOT_SEATED, "non assis : refusé");
		helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "assis");
		helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT.east(), 0)).outcome(),
			ToolbarService.Outcome.NOT_SEATED, "pas à ce poste");
		helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 9)).outcome(),
			ToolbarService.Outcome.BAD_SLOT, "emplacement 10");
		helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 4)).outcome(),
			ToolbarService.Outcome.EMPTY, "emplacement vide");
		int performed = 0;
		int limited = 0;
		for (int i = 0; i < 12; i++) {
			ToolbarService.Trigger trigger = ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 0));
			if (trigger.outcome() == ToolbarService.Outcome.RATE_LIMITED) {
				limited++;
			} else if (trigger.accepted()) {
				performed++;
			}
		}
		// Une unité déjà prise par l'emplacement vide : 9 exécutées ici, puis 3 refusées.
		helper.assertValueEqual(performed, 9, "10 par seconde (dont l'emplacement vide)");
		helper.assertValueEqual(limited, 3, "au-delà : refusés");
		helper.assertTrue(!light.isEnabled(), "9 bascules : lampe éteinte");
		pilot.stopRiding();
		ConstructionTests.remove(helper, pilot);
		ship.discard();
		helper.succeed();
	}

	/**
	 * En vol : arrêt puis remise en marche d'un groupe de propulseurs, amortisseurs (action de grille), et verrouillage du
	 * connecteur avant contre un autre vaisseau, depuis la barre du pilote.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void toolbarActionsInFlight(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		Cockpits.put(storageA, new BlockPos(0, 1, 0), Direction.NORTH);
		AtmoThrusters.put(storageA, new BlockPos(1, 1, 0), Direction.UP);
		AtmoThrusters.put(storageA, new BlockPos(0, -1, 0), Direction.DOWN);
		storageA.setBlockState(new BlockPos(0, 0, 1), ModBlocks.BATTERY.defaultBlockState());
		// Vaisseau A plus haut que l'ancien (propulseurs atmosphériques à empreinte, fiche 07) : dans la zone (8 de haut, plafond de
		// barrières en y = 8), le ventilateur du bas reposait sur le sol de barrières. Paire posée au-dessus du plafond.
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 13, 3), storageA, DockingTests.simpleB(), new Vector3d(0.2, 0.0, 0.0),
			0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		BlockPos seat = new BlockPos(0, 1, 0);
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, a, seat, CockpitBlockEntity.class);
		ConnectorBlockEntity connector = DockingTests.connectorEntity(a, DockingTests.CONNECTOR_A);
		List<ThrusterBlockEntity> thrusters = List.of(TopologyTests.hosted(helper, a, new BlockPos(1, 1, 0), ThrusterBlockEntity.class),
			TopologyTests.hosted(helper, a, new BlockPos(0, -1, 0), ThrusterBlockEntity.class));
		thrusters.forEach(thruster -> thruster.addGroup("Propulseurs"));
		ActionTarget group = new ActionTarget.GroupRef("Propulseurs");
		cockpit.setToolbar(list(new ActionSlot(group, "off"), new ActionSlot(group, "on"), slot(connector, "lock"),
			new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(1, 6, 3), uniqueName("pilot"));
		RateLimits.forget(pilot);
		helper.assertValueEqual(a.trySeat(pilot, seat), InteractionResult.SUCCESS, "pilote assis");
		a.setVelocity(new Vector3d(0.0, 0.0, 0.0));
		helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(a.getId(), seat, 0)).accepted(), "propulseurs arrêtés");
		helper.assertTrue(thrusters.stream().noneMatch(SEBlockEntity::isEnabled), "groupe arrêté");
		helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(a.getId(), seat, 1)).accepted(), "propulseurs remis en marche");
		helper.assertTrue(thrusters.stream().allMatch(SEBlockEntity::isEnabled), "groupe en marche");
		boolean dampeners = a.control().dampeners();
		helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(a.getId(), seat, 3)).accepted(), "amortisseurs");
		helper.assertTrue(a.control().dampeners() != dampeners, "amortisseurs basculés");
		boolean[] locked = new boolean[1];
		helper.onEachTick(() -> {
			if (!locked[0] && DockingTests.docking(helper).isReady(a, DockingTests.CONNECTOR_A)) {
				helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(a.getId(), seat, 2)).accepted(), "verrouillage demandé");
				locked[0] = true;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(locked[0], "connecteur jamais prêt");
			helper.assertTrue(DockingTests.linked(a, DockingTests.CONNECTOR_A, com.spacecraft.ship.dock.DockLink.Kind.CONNECTOR), "verrouillé depuis la barre");
			pilot.stopRiding();
			ConstructionTests.remove(helper, pilot);
			a.discard();
			b.discard();
		});
	}

	/**
	 * Équiper et tirer : un emplacement {@code equip} (lampe rendue équipable pour le test) s'équipe ; l'entrée numérotée du
	 * pilote avec {@code FLAG_FIRE} tient la gâchette (réaffirmée à chaque tick), sans le drapeau la relâche (une fois) ;
	 * redéclenché, l'équipement est rangé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void equipSetsTriggerHeld(GameTestHelper helper) {
		EquipService.registerAdapter(ModBlockEntities.INTERIOR_LIGHT, blockEntity -> PROBES.computeIfAbsent(blockEntity, key -> new Probe()));
		ShipEntity ship = TopologyTests.spawn(helper, cockpitShip(), new BlockPos(1, 2, 1));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, SEAT, CockpitBlockEntity.class);
		InteriorLightBlockEntity light = TopologyTests.hosted(helper, ship, new BlockPos(0, 1, 1), InteriorLightBlockEntity.class);
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, new BlockPos(2, 1, 1), BatteryBlockEntity.class);
		cockpit.setToolbar(list(slot(light, EquipService.EQUIP), slot(battery, EquipService.EQUIP)));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 4, 2), uniqueName("gunner"));
		RateLimits.forget(pilot);
		helper.assertValueEqual(ship.trySeat(pilot, SEAT), InteractionResult.SUCCESS, "pilote assis");
		helper.assertValueEqual(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 1)).result(), ActionService.Result.MISSING,
			"batterie non équipable");
		helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 0)).accepted(), "équipé");
		helper.assertValueEqual(cockpit.seatControl().equipped(), 0, "emplacement 1 équipé");
		helper.assertValueEqual(ToolbarService.payload(ship, cockpit).equipped(), 0, "affiché équipé");
		int[] seq = {0};
		int[] phase = {0};
		helper.onEachTick(() -> {
			int flags = phase[0] == 0 ? PilotInputPayload.FLAG_FIRE : 0;
			ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, flags, ++seq[0]));
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(PROBES.containsKey(light) && PROBES.get(light).held, "gâchette tenue"))
			.thenWaitUntil(() -> helper.assertTrue(PROBES.get(light).presses >= 3, "gâchette réaffirmée à chaque tick"))
			.thenExecute(() -> phase[0] = 1)
			.thenWaitUntil(() -> helper.assertTrue(!PROBES.get(light).held, "gâchette relâchée"))
			.thenExecute(() -> {
				helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), SEAT, 0)).accepted(), "rangé");
				helper.assertValueEqual(cockpit.seatControl().equipped(), -1, "plus d'équipement");
				phase[0] = 0;
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(!PROBES.get(light).held, "non équipé : le tir ne tient rien");
				helper.assertValueEqual(PROBES.get(light).changes, 2, "deux changements seulement (pressée, relâchée)");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Droits -------------------------------------------------------------------------------------------

	/**
	 * Protection active : un bloc ne commande pas une grille amarrée d'un autre propriétaire (même construction, refus) ; même
	 * propriétaire, accordé. Un inconnu n'ouvre pas le terminal d'un vaisseau protégé.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 100)
	public void crossGridActionsNeedRights(GameTestHelper helper) {
		ShipBlockStorage storageA = DockingTests.simpleA();
		storageA.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		ShipBlockStorage storageB = DockingTests.simpleB();
		storageB.setBlockState(new BlockPos(1, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 2, 3), storageA, storageB, new Vector3d(0.1, 0.0, 0.0), 0.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 5, 3), uniqueName("owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 5, 3), uniqueName("stranger"));
		RateLimits.forget(stranger);
		a.setOwner(owner.getUUID(), owner.getScoreboardName());
		b.setOwner(stranger.getUUID(), stranger.getScoreboardName());
		BatteryBlockEntity source = TopologyTests.hosted(helper, a, new BlockPos(0, 1, 0), BatteryBlockEntity.class);
		BatteryBlockEntity target = TopologyTests.hosted(helper, b, new BlockPos(1, 1, 0), BatteryBlockEntity.class);
		boolean[] locked = new boolean[1];
		helper.onEachTick(() -> {
			if (!locked[0] && DockingTests.docking(helper).isReady(a, DockingTests.CONNECTOR_A)) {
				locked[0] = DockingTests.docking(helper).lockForTests(a, DockingTests.CONNECTOR_A, b, DockingTests.CONNECTOR_B)
					== com.spacecraft.ship.dock.DockingService.LockResult.LOCKED;
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(locked[0], "verrouillage");
			helper.assertValueEqual(act(source, ref(target), "off"), ActionService.Result.REFUSED, "autre propriétaire : refusé");
			helper.assertTrue(target.isEnabled(), "batterie de B intacte");
			b.setOwner(owner.getUUID(), owner.getScoreboardName());
			helper.assertValueEqual(act(source, ref(target), "off"), ActionService.Result.OK, "même propriétaire : accordé");
			b.setOwner(stranger.getUUID(), stranger.getScoreboardName());
			Vec3 near = a.getTransform().toWorld(Vec3.atCenterOf(new BlockPos(0, 1, 0)));
			stranger.snapTo(near.x, near.y + 1.0, near.z, 0.0F, 90.0F);
			helper.assertTrue(!TerminalService.open(stranger, new ToolTarget.Ship(a.getId(), 0.0, new BlockPos(0, 1, 0), Direction.UP,
				new Vec3(0.5, 2.0, 0.5))), "inconnu : terminal refusé");
			helper.assertTrue(!(stranger.containerMenu instanceof GridTerminalMenu), "aucun menu ouvert");
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, stranger);
			a.discard();
			b.discard();
		});
	}

	// --- Basculement des blocs logiques (bogue relevé au lot 5, corrigé à la fusion du lot 1) -------------------------

	/**
	 * Tout état de tout bloc du mod se tourne par chacune des 24 rotations axiales ({@code ShipDisassembler#rotate}, règle du
	 * désassemblage et de la fusion) : les états visibles (minuterie en cours, capteur et contrôleur actifs, panneau appuyé,
	 * lampe allumée, projecteur actif…) sont neutres, l'orientation {@code facing} est tournée. Seuls les blocs à forme
	 * d'escalier (pentes d'armure : orientation horizontale et moitié haute ou basse) ne se basculent pas, comme les escaliers
	 * vanilla (limite connue depuis P2) : ils sont écartés et comptés. Les suspensions à roue (WHEELS_DESIGN) sont écartées de même :
	 * leur face de montage est horizontale ({@code HORIZONTAL_FACING}), un basculement qui la rendrait verticale n'est pas
	 * représentable (désassemblage et fusion couchés refusés avec motif, limite assumée comme l'axe des charnières) ; leurs règles
	 * de rotation sont testées par {@code WheelContentGameTests#rotationRulesKeepTheMountHorizontal}. Les moitiés d'une porte
	 * coulissante de 2 blocs (P7_DESIGN §9.6 : {@code half=lower|upper}) ne se basculent pas non plus (la moitié haute doit rester
	 * au-dessus) : seules leurs rotations autour de la verticale sont vérifiées ici, leurs basculements doivent être refusés ;
	 * l'ancienne porte d'une case ({@code half=single}) se bascule comme avant. Blocs à face et roulis (FACING_ROLL_DESIGN) :
	 * orientation composée par la rotation (face et roulis), autres propriétés gardées (l'état tourné, orientation remise, est l'état
	 * de départ). Panneaux solaires (FACING_ROLL_DESIGN, annexe « Panneaux solaires ») : de même, orientation composée, palier gardé.
	 */
	@GameTest(maxTicks = 20)
	public void everyModBlockStateRotates(GameTestHelper helper) {
		List<String> failures = new ArrayList<>();
		Set<String> stairLike = new java.util.TreeSet<>();
		Set<String> horizontalOnly = new java.util.TreeSet<>();
		int checked = 0;
		int tallDoorTilts = 0;
		int shutterStates = 0;
		int footprintStates = 0;
		int facingRollStates = 0;
		int solarStates = 0;
		for (net.minecraft.world.level.block.Block block : net.minecraft.core.registries.BuiltInRegistries.BLOCK) {
			var id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
			if (!id.getNamespace().equals(SpaceCraft.MOD_ID)) {
				continue;
			}
			BlockState sample = block.defaultBlockState();
			if (sample.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)
				&& sample.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HALF)) {
				stairLike.add(id.getPath());
				continue;
			}
			if (ModBlocks.WHEELS.contains(block)) {
				horizontalOnly.add(id.getPath());
				continue;
			}
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				for (AxisRotation rotation : AxisRotation.ALL) {
					if (com.spacecraft.content.block.door.SlidingDoorBlock.isTall(state) && rotation.asYawRotation() == null) {
						tallDoorTilts++;
						if (ShipDisassembler.rotate(state, rotation) != null && failures.size() < 8) {
							failures.add("moitié de porte de 2 blocs basculée : " + state + " par " + rotation);
						}
						continue;
					}
					checked++;
					BlockState rotated = ShipDisassembler.rotate(state, rotation);
					if (rotated == null) {
						if (failures.size() < 8) {
							failures.add(state + " par " + rotation);
						}
						continue;
					}
					if (state.hasProperty(SEBlock.FACING) && rotated.getValue(SEBlock.FACING) != rotation.apply(state.getValue(SEBlock.FACING))) {
						failures.add("orientation de " + state + " par " + rotation + " : " + rotated);
					}
					// Blocs à empreinte (MULTICELL_DESIGN, décision 2) : jamais refusés ; orientation composée, indice de case gardé, et
					// invariant de décalage (la case garde sa place relative à la case principale, tournée par la rotation).
					if (state.getBlock() instanceof com.spacecraft.content.block.multicell.FootprintBlock footprint) {
						footprintStates++;
						var before = com.spacecraft.content.block.multicell.FootprintBlock.orientation(state);
						var after = com.spacecraft.content.block.multicell.FootprintBlock.orientation(rotated);
						var cells = footprint.spec().footprint();
						int part = footprint.part(state);
						net.minecraft.core.BlockPos offset = cells.offset(before, part);
						if ((after != before.then(rotation) || footprint.part(rotated) != part
							|| !cells.offset(after, part).equals(rotation.apply(offset.getX(), offset.getY(), offset.getZ()))) && failures.size() < 8) {
							failures.add("empreinte " + state + " par " + rotation + " : " + rotated);
						}
					}
					// Blocs à face et roulis : orientation composée, le reste gardé.
					if (state.getBlock() instanceof com.spacecraft.content.block.FacingRollBlock rolled) {
						facingRollStates++;
						var before = rolled.orientationOf(state);
						if ((rolled.orientationOf(rotated) != before.then(rotation) || rolled.oriented(rotated, before) != state) && failures.size() < 8) {
							failures.add("face et roulis " + state + " par " + rotation + " : " + rotated);
						}
					}
					// Panneaux solaires : orientation composée, le reste gardé.
					if (state.getBlock() instanceof com.spacecraft.content.block.power.SolarPanelBlock panel) {
						solarStates++;
						var before = panel.orientationOf(state);
						if ((panel.orientationOf(rotated) != before.then(rotation) || panel.oriented(rotated, before) != state) && failures.size() < 8) {
							failures.add("panneau solaire " + state + " par " + rotation + " : " + rotated);
						}
					}
					// Porte de hangar à caisson et rideau (HANGAR_SHUTTER_DESIGN, décision 4) : sortie et normale tournées, le reste gardé.
					if (state.hasProperty(com.spacecraft.content.block.door.HangarShutterBlock.ORIENTATION)) {
						shutterStates++;
						var before = state.getValue(com.spacecraft.content.block.door.HangarShutterBlock.ORIENTATION);
						var after = rotated.getValue(com.spacecraft.content.block.door.HangarShutterBlock.ORIENTATION);
						if ((after.exit() != rotation.apply(before.exit()) || after.normal() != rotation.apply(before.normal())
							|| rotated.setValue(com.spacecraft.content.block.door.HangarShutterBlock.ORIENTATION, before) != state) && failures.size() < 8) {
							failures.add("porte de hangar " + state + " par " + rotation + " : " + rotated);
						}
					}
				}
			}
		}
		helper.assertTrue(failures.isEmpty(), "états non tournables : " + failures);
		SpaceCraft.LOGGER.info("[Logic] {} couples (état, rotation) tournés ; blocs en escalier écartés : {} ; à face de montage horizontale : {} ;"
			+ " basculements refusés de moitiés de porte de 2 blocs : {}", checked, stairLike, horizontalOnly, tallDoorTilts);
		helper.assertTrue(tallDoorTilts > 0, "aucune moitié de porte de 2 blocs vérifiée");
		helper.assertTrue(shutterStates > 0, "aucun état de porte de hangar à caisson vérifié");
		helper.assertTrue(footprintStates > 0, "aucun état de bloc à empreinte vérifié");
		helper.assertTrue(facingRollStates > 0, "aucun état de bloc à face et roulis vérifié");
		helper.assertValueEqual(solarStates, 2 * 4 * 24 * AxisRotation.ALL.size(), "couples (état, rotation) des panneaux solaires");
		helper.succeed();
	}

	/**
	 * Vaisseau couché sur le flanc (90° autour de X) qui porte les blocs logiques allumés, un projecteur actif, une foreuse, un
	 * rotor, une commande à distance et une caméra (blocs à empreinte d'une case, sans témoin d'état, REMOTE_CONTROL_DESIGN) : il se désassemble ;
	 * chaque bloc est posé avec son orientation tournée (face et roulis : FACING_ROLL_DESIGN, le roulis suit le basculement au lieu de
	 * rester à 0 ; blocs à empreinte : orientation entière) et son état visible gardé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void tiltedShipWithLogicBlocksDisassembles(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(3, 0, 2), TopologyTests.armor());
		Map<net.minecraft.world.level.block.Block, BlockState> placed = new java.util.LinkedHashMap<>();
		placed.put(ModBlocks.TIMER_BLOCK, facing(ModBlocks.TIMER_BLOCK, Direction.NORTH).setValue(TimerBlock.RUNNING, true));
		placed.put(ModBlocks.SENSOR, facing(ModBlocks.SENSOR, Direction.EAST).setValue(SensorBlock.ACTIVE, true));
		placed.put(ModBlocks.EVENT_CONTROLLER, facing(ModBlocks.EVENT_CONTROLLER, Direction.SOUTH)
			.setValue(com.spacecraft.content.block.logic.EventControllerBlock.ACTIVE, true));
		placed.put(ModBlocks.BUTTON_PANEL, facing(ModBlocks.BUTTON_PANEL, Direction.WEST).setValue(ButtonPanelBlock.PRESSED, true));
		placed.put(ModBlocks.INTERIOR_LIGHT, ModBlocks.INTERIOR_LIGHT.defaultBlockState().setValue(InteriorLightBlock.LIT, true));
		placed.put(ModBlocks.PROJECTOR, facing(ModBlocks.PROJECTOR, Direction.UP).setValue(com.spacecraft.blueprint.ProjectorBlock.ACTIVE, true));
		placed.put(ModBlocks.SHIP_DRILL, facing(ModBlocks.SHIP_DRILL, Direction.EAST));
		placed.put(ModBlocks.ROTOR, facing(ModBlocks.ROTOR, Direction.NORTH));
		placed.put(ModBlocks.REMOTE_CONTROL, ModBlocks.REMOTE_CONTROL.defaultBlockState()
			.setValue(com.spacecraft.content.block.multicell.FootprintBlock.ORIENTATION, com.spacecraft.content.block.armor.shape.ShapeOrientation.EAST_UP));
		placed.put(ModBlocks.CAMERA, ModBlocks.CAMERA.defaultBlockState()
			.setValue(com.spacecraft.content.block.multicell.FootprintBlock.ORIENTATION, com.spacecraft.content.block.armor.shape.ShapeOrientation.UP_SOUTH));
		int index = 0;
		for (BlockState state : placed.values()) {
			storage.setBlockState(new BlockPos(index % 4, 1, index / 4), state);
			index++;
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 3, 2));
		Quaterniond tilt = new Quaterniond().rotationX(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), tilt);
		AxisRotation rotation = AxisRotation.nearest(tilt);
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage basculé refusé : " + result.message().getString());
		Map<net.minecraft.world.level.block.Block, BlockState> found = new java.util.HashMap<>();
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, -2, -2)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
			BlockState state = helper.getLevel().getBlockState(pos);
			if (placed.containsKey(state.getBlock())) {
				found.put(state.getBlock(), state);
			}
		}
		for (Map.Entry<net.minecraft.world.level.block.Block, BlockState> entry : placed.entrySet()) {
			BlockState before = entry.getValue();
			BlockState after = found.get(entry.getKey());
			helper.assertTrue(after != null, "bloc posé : " + entry.getKey());
			if (before.hasProperty(SEBlock.FACING)) {
				helper.assertValueEqual(after.getValue(SEBlock.FACING), rotation.apply(before.getValue(SEBlock.FACING)),
					"orientation tournée de " + entry.getKey());
			}
			// Roulis (FACING_ROLL_DESIGN) : il fait partie de l'orientation, tournée en entier avec le vaisseau (face et roulis).
			if (before.getBlock() instanceof com.spacecraft.content.block.FacingRollBlock) {
				helper.assertValueEqual(com.spacecraft.content.block.FacingRollBlock.orientation(after),
					com.spacecraft.content.block.FacingRollBlock.orientation(before).then(rotation), "orientation complète tournée de " + entry.getKey());
			}
			if (before.getBlock() instanceof com.spacecraft.content.block.multicell.FootprintBlock) {
				helper.assertValueEqual(com.spacecraft.content.block.multicell.FootprintBlock.orientation(after),
					com.spacecraft.content.block.multicell.FootprintBlock.orientation(before).then(rotation), "orientation tournée de " + entry.getKey());
			}
			for (var property : before.getProperties()) {
				if (property != SEBlock.FACING && property != SEBlock.ROLL && property != com.spacecraft.content.block.multicell.FootprintBlock.ORIENTATION) {
					helper.assertTrue(after.getValue(property).equals(before.getValue(property)), "état " + property.getName() + " gardé : " + after);
				}
			}
		}
		helper.succeed();
	}
}
