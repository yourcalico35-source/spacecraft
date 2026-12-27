package com.spacecraft.logic;

import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterGroups;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.SEContainerBlockEntity;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.dock.DockingService;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Catalogue d'actions et de propriétés v1 (P9_DESIGN §6.1, étape L2.1) sur les blocs existants et ceux du lot 2. Les
 * actions communes ({@code onoff}, {@code on}, {@code off}) et les actions de grille viennent du lot S
 * ({@link LogicBootstrap}). Appelé une fois par {@link LogicBootstrap#initialize}.
 *
 * <p>Ailleurs, comme les articulations ({@code JointActions}) et les roues ({@code WheelActions}) : commande à distance
 * ({@code AutopilotActions}) et caméra ({@code CameraActions}), propriétés et actions du GS (REMOTE_CONTROL_DESIGN, lot 8),
 * enregistrées par {@code SpaceCraft#onInitialize} après ce catalogue.
 */
public final class LogicCatalog {
	private LogicCatalog() {
	}

	static void register() {
		GridProperties.registerDefaults();

		// Contenants (cargos, machines, réacteur) : remplissage des emplacements (0 à 1).
		PropertyDef fill = PropertyDef.number("fill", LogicCatalog::containerFill);
		for (var type : List.of(ModBlockEntities.CARGO_CONTAINER, ModBlockEntities.SURVIVAL_KIT, ModBlockEntities.REFINERY,
			ModBlockEntities.ASSEMBLER, ModBlockEntities.REACTOR)) {
			PropertyRegistry.register(type, List.of(fill));
		}

		PropertyRegistry.register(ModBlockEntities.BATTERY, List.of(
			PropertyDef.number("charge", be -> be instanceof BatteryBlockEntity battery && battery.capacity() > 0.0
				? battery.stored() / battery.capacity() : 0.0),
			PropertyDef.number("stored_mwh", be -> be instanceof BatteryBlockEntity battery ? battery.stored() : 0.0),
			PropertyDef.number("input_mw", be -> be instanceof BatteryBlockEntity battery ? Math.max(0.0, battery.lastFlow()) : 0.0),
			PropertyDef.number("output_mw", be -> be instanceof BatteryBlockEntity battery ? Math.max(0.0, -battery.lastFlow()) : 0.0)));

		PropertyRegistry.register(ModBlockEntities.GAS_TANK, List.of(
			PropertyDef.number("fill", be -> be instanceof GasTankBlockEntity tank && tank.capacity() > 0.0 ? tank.litres() / tank.capacity() : 0.0),
			PropertyDef.number("litres", be -> be instanceof GasTankBlockEntity tank ? tank.litres() : 0.0)));

		// Propulseur : limite de puissance (0 à 1 en lecture comme thrust, 0 à 100 % en réglage). Identifiants distincts de ceux des
		// roues (power_inc, power_dec) : dans un groupe mixte, une touche faite pour les roues ne bride pas les propulseurs.
		BlockActions.register(ModBlockEntities.THRUSTER, List.of(
			ActionDef.of("thrust_limit_inc", ArgType.NONE, call -> nudgePower(call, ThrusterBlockEntity.POWER_LIMIT_NUDGE)),
			ActionDef.of("thrust_limit_dec", ArgType.NONE, call -> nudgePower(call, -ThrusterBlockEntity.POWER_LIMIT_NUDGE)),
			ActionDef.of("set_thrust_limit", ArgType.number(0, ThrusterBlockEntity.FULL_POWER_PCT), call -> call.block() instanceof ThrusterBlockEntity thruster
				&& thruster.setPowerLimitPct((int) Math.round(((ActionArg.Num) call.arg()).value())))));
		PropertyRegistry.register(ModBlockEntities.THRUSTER, List.of(
			PropertyDef.number("thrust", be -> be instanceof ThrusterBlockEntity thruster && thruster.isWorking() ? thruster.command() : 0.0),
			PropertyDef.number("thrust_limit", be -> be instanceof ThrusterBlockEntity thruster ? thruster.powerLimit() : 0.0)));

		PropertyRegistry.register(ModBlockEntities.REACTOR, List.of(
			PropertyDef.number("output_mw", be -> be instanceof ReactorBlockEntity reactor ? reactor.output() : 0.0)));

		// Porte coulissante : tout le groupe de portes (DoorGroups), comme un clic.
		BlockActions.register(ModBlockEntities.SLIDING_DOOR, List.of(
			ActionDef.of("open", ArgType.NONE, call -> setDoor(call, true)),
			ActionDef.of("close", ArgType.NONE, call -> setDoor(call, false)),
			ActionDef.of("toggle", ArgType.NONE, call -> setDoor(call, !isOpen(call.block().getBlockState()))),
			// Réglage « Réagit à la redstone » (P7_DESIGN §9.6), désactivé par défaut.
			ActionDef.of("redstone_toggle", ArgType.NONE, call -> call.block() instanceof SlidingDoorBlockEntity door
				&& door.setReactsToRedstone(!door.reactsToRedstone()))));
		PropertyRegistry.register(ModBlockEntities.SLIDING_DOOR, List.of(PropertyDef.bool("open", be -> isOpen(be.getBlockState())),
			PropertyDef.bool("redstone", be -> be instanceof SlidingDoorBlockEntity door && door.reactsToRedstone())));

		// Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : tout le groupe, comme un clic (une fermeture dont la course est occupée
		// est refusée) ; la longueur se règle pour tout le groupe.
		BlockActions.register(ModBlockEntities.HANGAR_SHUTTER, List.of(
			ActionDef.of("open", ArgType.NONE, call -> setShutter(call, true)),
			ActionDef.of("close", ArgType.NONE, call -> setShutter(call, false)),
			ActionDef.of("toggle", ArgType.NONE, call -> setShutter(call, !isShutterOpen(call.block().getBlockState()))),
			ActionDef.of("redstone_toggle", ArgType.NONE, call -> call.block() instanceof HangarShutterBlockEntity shutter
				&& shutter.setReactsToRedstone(!shutter.reactsToRedstone())),
			ActionDef.of("set_length", ArgType.number(1, HangarShutterBlock.MAX_LENGTH), call -> {
				double value = ((ActionArg.Num) call.arg()).value();
				return HangarShutterGroups.setLength(call.context(), HangarShutterGroups.collect(call.context(), call.block().gridPos()),
					(int) Math.round(value), call.agent() instanceof Agent.PlayerAgent player ? player.player() : null);
			})));
		PropertyRegistry.register(ModBlockEntities.HANGAR_SHUTTER, List.of(
			PropertyDef.bool("open", be -> isShutterOpen(be.getBlockState())),
			PropertyDef.bool("closed", be -> {
				GridContext context = be.gridContext();
				return context != null && HangarShutterGroups.allClosed(context, HangarShutterGroups.collect(context, be.gridPos()));
			}),
			PropertyDef.number("length", be -> be instanceof HangarShutterBlockEntity shutter ? shutter.length() : 0.0),
			PropertyDef.bool("redstone", be -> be instanceof HangarShutterBlockEntity shutter && shutter.reactsToRedstone())));

		// Bouche d'aération : bascule pressuriser / dépressuriser (même effet que le clic accroupi), état (ordinal de VentStatus).
		BlockActions.register(ModBlockEntities.AIR_VENT, List.of(ActionDef.of("depressurize_toggle", ArgType.NONE, call -> {
			BlockState state = call.block().getBlockState();
			if (!state.hasProperty(AirVentBlock.DEPRESSURIZE)) {
				return false;
			}
			BlockState toggled = state.cycle(AirVentBlock.DEPRESSURIZE);
			call.context().setBlockState(call.block().gridPos(), toggled, Block.UPDATE_ALL);
			AirVentBlock.playToggle(call.context(), call.block().gridPos(), toggled);
			return true;
		})));
		PropertyRegistry.register(ModBlockEntities.AIR_VENT, List.of(
			PropertyDef.number("status", be -> be instanceof AirVentBlockEntity vent ? vent.status().ordinal() : 0.0),
			PropertyDef.bool("depressurize", be -> be.getBlockState().hasProperty(AirVentBlock.DEPRESSURIZE)
				&& be.getBlockState().getValue(AirVentBlock.DEPRESSURIZE))));

		// Connecteur (P8) : demandes traitées en phase d'amarrage, droits de l'auteur (faux joueur du propriétaire pour un bloc) ;
		// mode de transfert Vider/Recevoir (2026-10-14), Éjecter (2026-12-16), propriété transfer_mode = 0 normal, 1 vider,
		// 2 recevoir, 3 éjecter.
		BlockActions.register(ModBlockEntities.CONNECTOR, List.of(
			ActionDef.of("lock", ArgType.NONE, call -> connectorRequest(call, ConnectorRequest.LOCK)),
			ActionDef.of("unlock", ArgType.NONE, call -> connectorRequest(call, ConnectorRequest.UNLOCK)),
			ActionDef.of("lock_toggle", ArgType.NONE, call -> connectorRequest(call, ConnectorRequest.TOGGLE)),
			ActionDef.of("auto_lock_toggle", ArgType.NONE, call -> {
				if (!(call.block() instanceof ConnectorBlockEntity connector)) {
					return false;
				}
				connector.setAutoLock(!connector.autoLock());
				return true;
			}),
			ActionDef.of("transfer_normal", ArgType.NONE, call -> call.block() instanceof ConnectorBlockEntity connector
				&& connector.setTransferMode(ConnectorBlockEntity.TransferMode.NORMAL)),
			ActionDef.of("transfer_drain", ArgType.NONE, call -> call.block() instanceof ConnectorBlockEntity connector
				&& connector.setTransferMode(ConnectorBlockEntity.TransferMode.DRAIN)),
			ActionDef.of("transfer_receive", ArgType.NONE, call -> call.block() instanceof ConnectorBlockEntity connector
				&& connector.setTransferMode(ConnectorBlockEntity.TransferMode.RECEIVE)),
			ActionDef.of("transfer_eject", ArgType.NONE, call -> call.block() instanceof ConnectorBlockEntity connector
				&& connector.setTransferMode(ConnectorBlockEntity.TransferMode.EJECT))));
		PropertyRegistry.register(ModBlockEntities.CONNECTOR, List.of(
			PropertyDef.number("state", be -> connectorState(be.getBlockState())),
			PropertyDef.bool("auto_lock", be -> be instanceof ConnectorBlockEntity connector && connector.autoLock()),
			PropertyDef.number("transfer_mode", be -> be instanceof ConnectorBlockEntity connector ? connector.transferMode().ordinal() : 0.0)));

		// Blocs du lot 2.
		BlockActions.register(ModBlockEntities.TIMER, List.of(
			ActionDef.deferred("start", ArgType.NONE, call -> call.block() instanceof TimerBlockEntity timer && timer.start(call.agent())),
			ActionDef.of("stop", ArgType.NONE, call -> call.block() instanceof TimerBlockEntity timer && timer.stop()),
			ActionDef.deferred("trigger_now", ArgType.NONE, call -> call.block() instanceof TimerBlockEntity timer && timer.triggerNow(call.agent()))));
		PropertyRegistry.register(ModBlockEntities.TIMER, List.of(
			PropertyDef.bool("running", be -> be instanceof TimerBlockEntity timer && timer.running()),
			PropertyDef.bool("error", be -> be instanceof TimerBlockEntity timer && timer.failed()),
			PropertyDef.number("remaining_s", be -> be instanceof TimerBlockEntity timer ? timer.remainingTicks() / 20.0 : 0.0)));
		PropertyRegistry.register(ModBlockEntities.SENSOR, List.of(
			PropertyDef.bool("active", be -> be instanceof SensorBlockEntity sensor && sensor.active())));
		PropertyRegistry.register(ModBlockEntities.EVENT_CONTROLLER, List.of(
			PropertyDef.bool("active", be -> be instanceof EventControllerBlockEntity controller && controller.active())));
		PropertyRegistry.register(ModBlockEntities.INTERIOR_LIGHT, List.of(
			PropertyDef.bool("lit", be -> be instanceof InteriorLightBlockEntity light && light.lit())));
		PropertyRegistry.register(ModBlockEntities.SCREEN, List.of(
			PropertyDef.bool("lit", be -> be instanceof TextScreenBlockEntity screen && screen.lit())));

		// Machines qui assemblent (2026-12-23) : commander un objet (« steel_plate 50 »), vider la file ; reste à fabriquer, avancement, état.
		for (var type : List.of(ModBlockEntities.SURVIVAL_KIT, ModBlockEntities.ASSEMBLER)) {
			BlockActions.register(type, List.of(
				ActionDef.of("craft", ArgType.TEXT, call -> {
					ItemOrder order = ItemOrder.parse(((ActionArg.Text) call.arg()).value());
					return order != null && call.block() instanceof MachineBlockEntity machine && machine.craft(order.item(), order.count());
				}),
				ActionDef.of("queue_clear", ArgType.NONE, call -> call.block() instanceof MachineBlockEntity machine && machine.clearQueue())));
			PropertyRegistry.register(type, List.of(
				PropertyDef.number("queue", be -> be instanceof MachineBlockEntity machine ? machine.queued(null) : 0.0),
				PropertyDef.number("progress", be -> be instanceof MachineBlockEntity machine ? machine.assemblyProgress() : 0.0)));
		}
		PropertyRegistry.register(ModBlockEntities.REFINERY, List.of(
			PropertyDef.number("progress", be -> be instanceof MachineBlockEntity machine ? machine.refiningProgress() : 0.0)));
		for (var type : List.of(ModBlockEntities.SURVIVAL_KIT, ModBlockEntities.REFINERY, ModBlockEntities.ASSEMBLER)) {
			PropertyRegistry.register(type, List.of(
				PropertyDef.number("status", be -> be instanceof MachineBlockEntity machine ? machine.status().ordinal() : 0.0)));
		}

		// Trieur de convoyeurs (2026-12-16) : marche/arrêt communs ; filtre rempli objet par objet ou vidé, demandes des assembleurs
		// (2026-12-23 ; droits de l'auteur vérifiés par ActionService), liste noire ou blanche (2026-12-26) ; objets passés récemment,
		// emplacements remplis du filtre, état.
		BlockActions.register(ModBlockEntities.CONVEYOR_SORTER, List.of(
			ActionDef.of("filter_add", ArgType.TEXT, call -> {
				Item item = ItemOrder.item(((ActionArg.Text) call.arg()).value());
				return item != null && call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.addToFilter(item);
			}),
			ActionDef.of("filter_remove", ArgType.TEXT, call -> {
				Item item = ItemOrder.item(((ActionArg.Text) call.arg()).value());
				return item != null && call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.removeFromFilter(item);
			}),
			ActionDef.of("requests_on", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.setRequests(true)),
			ActionDef.of("requests_off", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.setRequests(false)),
			ActionDef.of("requests_toggle", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter
				&& sorter.setRequests(!sorter.requests())),
			ActionDef.of("blacklist_on", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.setBlacklist(true)),
			ActionDef.of("blacklist_off", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.setBlacklist(false)),
			ActionDef.of("blacklist_toggle", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter
				&& sorter.setBlacklist(!sorter.filter().blacklist())),
			ActionDef.of("filter_clear", ArgType.NONE, call -> call.block() instanceof ConveyorSorterBlockEntity sorter && sorter.clearFilter())));
		PropertyRegistry.register(ModBlockEntities.CONVEYOR_SORTER, List.of(
			PropertyDef.bool("active", be -> be instanceof ConveyorSorterBlockEntity sorter && sorter.active()),
			PropertyDef.number("filter_count", be -> be instanceof ConveyorSorterBlockEntity sorter ? sorter.filter().count() : 0.0),
			PropertyDef.bool("requests", be -> be instanceof ConveyorSorterBlockEntity sorter && sorter.requests()),
			PropertyDef.bool("blacklist", be -> be instanceof ConveyorSorterBlockEntity sorter && sorter.filter().blacklist()),
			PropertyDef.number("status", be -> be instanceof ConveyorSorterBlockEntity sorter ? sorter.status().ordinal() : 0.0)));

		// Le poste de pilotage n'a pas de marche/arrêt (comme dans SE) ; sa barre a ses propres emplacements. Le siège passager non plus.
		BlockActions.excludeOnOff(ModBlockEntities.COCKPIT);
		BlockActions.excludeOnOff(ModBlockEntities.PASSENGER_SEAT);
	}

	/** Emplacements d'inventaire que parcourt la lecture de la propriété {@code property} de ce bloc : ceux du contenant pour {@code fill}. */
	public static int slotsRead(SEBlockEntity blockEntity, String property) {
		return property.equals("fill") && blockEntity instanceof SEContainerBlockEntity container ? container.getContainerSize() : 0;
	}

	/** Remplissage d'un contenant : somme des piles rapportées à leur taille maximale, divisée par le nombre d'emplacements. */
	static double containerFill(SEBlockEntity blockEntity) {
		if (!(blockEntity instanceof SEContainerBlockEntity container)) {
			return 0.0;
		}
		return fill(container);
	}

	static double fill(Container container) {
		int size = container.getContainerSize();
		if (size <= 0) {
			return 0.0;
		}
		double sum = 0.0;
		for (int slot = 0; slot < size; slot++) {
			ItemStack stack = container.getItem(slot);
			if (!stack.isEmpty()) {
				sum += (double) stack.getCount() / Math.max(1, container.getMaxStackSize(stack));
			}
		}
		return Math.min(1.0, sum / size);
	}

	private static boolean nudgePower(ActionCall call, int delta) {
		return call.block() instanceof ThrusterBlockEntity thruster && thruster.setPowerLimitPct(thruster.powerLimitPct() + delta);
	}

	private static boolean isOpen(BlockState state) {
		return state.hasProperty(SlidingDoorBlock.OPEN) && state.getValue(SlidingDoorBlock.OPEN);
	}

	private static boolean isShutterOpen(BlockState state) {
		return state.hasProperty(HangarShutterBlock.OPEN) && state.getValue(HangarShutterBlock.OPEN);
	}

	private static boolean setShutter(ActionCall call, boolean open) {
		if (isShutterOpen(call.block().getBlockState()) == open) {
			return false;
		}
		return HangarShutterBlock.command(call.context(), call.block().gridPos(), open,
			call.agent() instanceof Agent.PlayerAgent player ? player.player() : null);
	}

	private static boolean setDoor(ActionCall call, boolean open) {
		GridContext context = call.context();
		if (isOpen(call.block().getBlockState()) == open) {
			return false;
		}
		DoorGroups.setTarget(context, DoorGroups.collect(context, call.block().gridPos()), open,
			call.agent() instanceof Agent.PlayerAgent player ? player.player() : null);
		return true;
	}

	private enum ConnectorRequest {
		LOCK, UNLOCK, TOGGLE
	}

	/** 0 libre, 1 prêt, 2 verrouillé. */
	private static double connectorState(BlockState state) {
		if (!state.hasProperty(ConnectorBlock.LINK)) {
			return 0.0;
		}
		return switch (state.getValue(ConnectorBlock.LINK)) {
			case UNLINKED -> 0.0;
			case READY -> 1.0;
			case LOCKED -> 2.0;
		};
	}

	private static boolean connectorRequest(ActionCall call, ConnectorRequest request) {
		if (!(call.context().level() instanceof ServerLevel level) || !(call.block() instanceof ConnectorBlockEntity)) {
			return false;
		}
		boolean locked = connectorState(call.block().getBlockState()) == 2.0;
		if (request == ConnectorRequest.LOCK && locked) {
			return false;
		}
		DockingService docking = DockingService.get(level);
		BlockPos pos = call.block().gridPos();
		ServerPlayer author = call.agent().actingPlayer(level);
		switch (request) {
			case LOCK -> docking.requestLock(call.context(), pos, author);
			case TOGGLE -> docking.requestToggle(call.context(), pos, author);
			case UNLOCK -> {
				return docking.requestUnlock(call.context(), pos, author, locked);
			}
		}
		return true;
	}
}
