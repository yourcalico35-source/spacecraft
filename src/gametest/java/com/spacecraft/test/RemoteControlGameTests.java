package com.spacecraft.test;

import com.spacecraft.combat.AbstractWeaponBlockEntity;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.remote.RemoteEnd;
import com.spacecraft.remote.RemoteRules;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.ship.SharedTickets;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.HashedStack;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Commande à distance et caméra (REMOTE_CONTROL_DESIGN), lot 1 : les deux blocs sans comportement distant.
 * <ul>
 *   <li>Construction : palette (Vaisseau, Logique), listes, soudure depuis le squelette qui consomme exactement la liste,
 *       fonctionnel au seuil critique seulement (la dernière unité : palier et fonction disent la même chose), meulage qui rend la
 *       liste ; masse.</li>
 *   <li>Énergie et terminal : alimentés par une batterie de la grille (demande d'utilité de leur définition), listés dans le
 *       terminal avec écran et marche/arrêt, nom donné repris ; éteints, ils ne demandent plus rien. La commande est un poste
 *       (barre d'outils) sans siège.</li>
 *   <li>Pose : commande debout, avant selon le regard ; caméra avant hors de la face cliquée ; collision de la caméra réduite ;
 *       aucun témoin dans l'état de bloc.</li>
 *   <li>À bord : la commande d'un vaisseau assemblé est alimentée par la batterie du bord ; barre d'outils, nom et marche/arrêt
 *       gardés à l'assemblage puis au désassemblage.</li>
 * </ul>
 * Lot 2 (session distante côté serveur, sans vue déportée) : amortisseurs d'un drone sans poste, prise en main (antenne, portée,
 * équipage, drone sans propriétaire, corps, pilote assis, réglage), entrée de vol, barre et gâchette, touche de verrouillage et frein à
 * main du pilote distant, responsable des chocs, chunks gardés, et chaque fin de session (main rendue, corps blessé ou mort,
 * déconnexion, dimension, antenne, commande cassée ou éteinte, pilote assis, scission, droits, réglage coupé).
 */
public class RemoteControlGameTests {
	/** Un des deux blocs et ce qu'on attend de lui. */
	private record Expected(Block block, ConstructionDefinitions.Category category, Map<Item, Integer> list, Class<? extends SEBlockEntity> type,
		BlockEntityType<?> entityType, double powerMW, double massKg) {
	}

	private static List<Expected> expected() {
		Map<Item, Integer> remote = new HashMap<>();
		remote.put(ModItems.INTERIOR_PLATE, 4);
		remote.put(ModItems.CONSTRUCTION_COMPONENT, 3);
		remote.put(ModItems.MOTOR, 1);
		remote.put(ModItems.COMPUTER, 5);
		Map<Item, Integer> camera = new HashMap<>();
		camera.put(ModItems.STEEL_PLATE, 2);
		camera.put(ModItems.BULLETPROOF_GLASS, 1);
		camera.put(ModItems.COMPUTER, 2);
		return List.of(
			new Expected(ModBlocks.REMOTE_CONTROL, ConstructionDefinitions.Category.SHIP, remote, RemoteControlBlockEntity.class,
				ModBlockEntities.REMOTE_CONTROL, 0.002, 140.0),
			new Expected(ModBlocks.CAMERA, ConstructionDefinitions.Category.LOGIC, camera, CameraBlockEntity.class, ModBlockEntities.CAMERA,
				0.0005, 70.0));
	}

	/**
	 * Palette, liste, soudure, seuil critique à la dernière unité (195 et 262 : fonctionnelles exactement complètes ou endommagées,
	 * comme les sièges ; le palier opérationnel et la fonction concordent à chaque étape), meulage, masse.
	 */
	@GameTest(maxTicks = 80)
	public void constructionCostAndThreshold(GameTestHelper helper) {
		int index = 0;
		for (Expected expected : expected()) {
			String name = expected.block().getName().getString();
			ConstructionDefinitions.Entry entry = ConstructionDefinitions.declared().stream().filter(e -> e.block() == expected.block()).findFirst()
				.orElse(null);
			helper.assertTrue(entry != null && entry.category() == expected.category(), "palette de " + name + " : " + entry);
			helper.assertValueEqual(ConstructionTests.listOf(expected.block()), expected.list(), "liste de " + name);
			helper.assertValueEqual(BlockMass.of(expected.block().defaultBlockState()), expected.massKg(), "masse de " + name);
			ConstructionDefinition def = ConstructionDefinitions.get(expected.block());
			BlockPos target = new BlockPos(2 + 3 * index, 1, 3);
			index++;
			ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 1));
			try {
				ConstructionTests.giveList(player, expected.block());
				GridContext context = ConstructionTests.context(helper, target);
				BlockPos pos = helper.absolutePos(target);
				PlayerComponentSource source = new PlayerComponentSource(player);
				ConstructionService.PlaceResult placed = ConstructionService.placeFrame(context, pos, expected.block().defaultBlockState(), source,
					player, ItemStack.EMPTY);
				helper.assertTrue(placed.placed(), "squelette refusé : " + name);
				ConstructionRules.WeldResult result = ConstructionTests.weld(context, pos, source, 5_000);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.COMPLETE, "soudé : " + name + " " + result);
				for (Item item : expected.list().keySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, item), 0, name + " : consommé exactement : " + item);
				}
				SEBlockEntity blockEntity = helper.getBlockEntity(target, expected.type());
				helper.assertTrue(blockEntity.isFunctional(), name + " complet : fonctionnel");
				helper.assertValueEqual(def.criticalUnit(), def.unitCount() - 1, name + " : unité critique en dernier (D6)");
				float critical = def.criticalIntegrity();
				int mounted = def.criticalUnit() + 1;
				ConstructionService.set(context, pos, new ConstructionState(mounted, critical - 1.0F));
				helper.assertTrue(!blockEntity.isFunctional(), name + " sous le seuil critique : hors service");
				helper.assertTrue(!BuildStage.isOperational(helper.getBlockState(target)), name + " sous le seuil : palier non opérationnel");
				ConstructionService.set(context, pos, new ConstructionState(mounted, critical));
				helper.assertTrue(blockEntity.isFunctional(), name + " au seuil critique : fonctionnel");
				helper.assertTrue(BuildStage.isOperational(helper.getBlockState(target)), name + " au seuil : palier opérationnel");
				ConstructionService.set(context, pos, new ConstructionState(def.unitCount(), def.maxIntegrity()));
				ConstructionTests.grind(context, pos, source, player, 20_000);
				helper.assertTrue(helper.getBlockState(target).isAir(), name + " meulé");
				for (Map.Entry<Item, Integer> unit : expected.list().entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, unit.getKey())
						+ TopologyTests.droppedItems(helper, helper.getBounds().inflate(2.0), unit.getKey()), unit.getValue(),
						name + " : rendu au meulage : " + unit.getKey());
				}
			} finally {
				ConstructionTests.remove(helper, player);
				for (net.minecraft.world.entity.item.ItemEntity dropped : helper.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
					helper.getBounds().inflate(2.0))) {
					dropped.discard();
				}
			}
		}
		helper.assertValueEqual(ConstructionDefinitions.get(ModBlocks.REMOTE_CONTROL).maxIntegrity(), 195.0F, "intégrité de la commande");
		helper.assertValueEqual(ConstructionDefinitions.get(ModBlocks.REMOTE_CONTROL).criticalIntegrity(), 195.0F, "seuil de la commande");
		helper.assertValueEqual(ConstructionDefinitions.get(ModBlocks.CAMERA).maxIntegrity(), 262.0F, "intégrité de la caméra");
		helper.assertValueEqual(ConstructionDefinitions.get(ModBlocks.CAMERA).criticalIntegrity(), 262.0F, "seuil de la caméra");
		helper.succeed();
	}

	/**
	 * Batterie, commande à distance et caméra en ligne sur une grille du monde : demande d'utilité de la définition, alimentées ;
	 * terminal : les deux blocs, avec écran et marche/arrêt, nom donné repris ; éteintes, elles ne demandent plus rien. La commande
	 * est un poste (barre d'outils, équipement permis) sans siège.
	 */
	@GameTest(maxTicks = 100)
	public void poweredAndListedInTheTerminal(GameTestHelper helper) {
		BlockPos batteryPos = new BlockPos(2, 1, 2);
		Footprints.place(helper, ModBlocks.BATTERY, batteryPos, ShapeOrientation.NORTH_UP);
		helper.getBlockEntity(batteryPos, com.spacecraft.content.blockentity.BatteryBlockEntity.class).setStored(
			helper.getBlockEntity(batteryPos, com.spacecraft.content.blockentity.BatteryBlockEntity.class).capacity());
		BlockPos remotePos = batteryPos.east();
		BlockPos cameraPos = batteryPos.west();
		Footprints.place(helper, ModBlocks.REMOTE_CONTROL, remotePos, ShapeOrientation.NORTH_UP);
		Footprints.place(helper, ModBlocks.CAMERA, cameraPos, ShapeOrientation.WEST_UP);
		RemoteControlBlockEntity remote = helper.getBlockEntity(remotePos, RemoteControlBlockEntity.class);
		CameraBlockEntity camera = helper.getBlockEntity(cameraPos, CameraBlockEntity.class);
		helper.assertTrue(remote instanceof CockpitBlockEntity && remote.allowsEquip() && remote.actionListCount() == CockpitBlockEntity.BARS, "commande : barres d'un poste");
		helper.assertTrue(!(ModBlocks.REMOTE_CONTROL instanceof ControlSeat), "commande : pas un siège");
		helper.assertTrue(remote.hasOnOff() && camera.hasOnOff(), "marche/arrêt communs gardés");
		helper.assertValueEqual(remote.priority(), PowerPriority.UTILITY, "priorité de la commande");
		helper.assertValueEqual(camera.priority(), PowerPriority.UTILITY, "priorité de la caméra");
		remote.setCustomName("Drone 1");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(remote.isPowered() && camera.isPowered(), "alimentées"))
			.thenExecute(() -> {
				helper.assertValueEqual(remote.demand(), BlockDefinitions.REMOTE_CONTROL.powerMW(), "demande de la commande");
				helper.assertValueEqual(camera.demand(), BlockDefinitions.CAMERA.powerMW(), "demande de la caméra");
				GridContext context = ConstructionTests.context(helper, remotePos);
				List<TerminalEntry> entries = ConstructView.snapshot(context, null, null).entries();
				TerminalEntry remoteEntry = entries.stream().filter(e -> e.block() == ModBlocks.REMOTE_CONTROL).findFirst().orElse(null);
				TerminalEntry cameraEntry = entries.stream().filter(e -> e.block() == ModBlocks.CAMERA).findFirst().orElse(null);
				helper.assertTrue(remoteEntry != null && cameraEntry != null, "listées au terminal : " + entries);
				int flags = TerminalEntry.HAS_SCREEN | TerminalEntry.ON_OFF | TerminalEntry.WORKING;
				helper.assertValueEqual(remoteEntry.flags() & flags, flags, "commande : écran, marche/arrêt, en service");
				helper.assertValueEqual(cameraEntry.flags() & flags, flags, "caméra : écran, marche/arrêt, en service");
				helper.assertValueEqual(remoteEntry.type(), ModBlockEntities.REMOTE_CONTROL, "type de la commande");
				helper.assertValueEqual(remoteEntry.name(), "Drone 1", "nom donné de la commande");
				helper.assertValueEqual(camera.terminalName().getString(), ModBlocks.CAMERA.getName().getString(), "nom par défaut de la caméra");
				remote.setEnabled(false);
				camera.setEnabled(false);
				helper.assertValueEqual(remote.demand(), 0.0, "commande éteinte : aucune demande");
				helper.assertValueEqual(camera.demand(), 0.0, "caméra éteinte : aucune demande");
			})
			.thenWaitUntil(() -> helper.assertTrue(!remote.isPowered() && !camera.isPowered(), "éteintes : plus alimentées"))
			.thenSucceed();
	}

	/**
	 * Pose (fiches 11 et 12) : commande debout, avant dans le sens du regard ; caméra avant hors de la face cliquée, casquette en haut
	 * sur un mur ; collision de la caméra réduite à l'enveloppe du modèle, celle de la commande pleine ; aucun témoin dans l'état de bloc
	 * (« commandée » et « vue ouverte » se lisent dans les sessions du serveur) : orientation et palier seulement.
	 */
	@GameTest
	public void placementAndShapes(GameTestHelper helper) {
		FootprintEntityBlock remote = Footprints.block(ModBlocks.REMOTE_CONTROL);
		FootprintEntityBlock camera = Footprints.block(ModBlocks.CAMERA);
		helper.assertValueEqual(remote.spec().autoOrientation(), AutoOrientation.UPRIGHT_FORWARD, "pose de la commande");
		helper.assertValueEqual(camera.spec().autoOrientation(), AutoOrientation.FACE_OUT, "pose de la caméra");
		helper.assertValueEqual(AutoOrientation.UPRIGHT_FORWARD.orientation(net.minecraft.core.Direction.EAST, net.minecraft.core.Direction.EAST),
			ShapeOrientation.EAST_UP, "commande : avant selon le regard, haut en haut");
		helper.assertValueEqual(AutoOrientation.FACE_OUT.orientation(net.minecraft.core.Direction.SOUTH, net.minecraft.core.Direction.SOUTH,
			net.minecraft.core.Direction.WEST), ShapeOrientation.WEST_UP, "caméra sur un mur : lentille hors de la face cliquée");
		helper.assertTrue(!remote.spec().reducedCollision(0), "commande : collision pleine");
		helper.assertTrue(camera.spec().reducedCollision(0), "caméra : collision réduite");
		net.minecraft.world.phys.AABB box = camera.spec().shape(ShapeOrientation.NORTH_UP, 0).bounds();
		net.minecraft.world.phys.AABB model = new net.minecraft.world.phys.AABB(2.0 / 16.0, 2.0 / 16.0, 0.5 / 16.0, 14.0 / 16.0, 14.0 / 16.0, 1.0);
		helper.assertTrue(box.getMinPosition().distanceTo(model.getMinPosition()) < 1.0e-6
			&& box.getMaxPosition().distanceTo(model.getMaxPosition()) < 1.0e-6, "enveloppe de la caméra (nord) : " + box + ", modèle " + model);
		BlockState remoteState = ModBlocks.REMOTE_CONTROL.defaultBlockState();
		BlockState cameraState = ModBlocks.CAMERA.defaultBlockState();
		for (BlockState state : List.of(remoteState, cameraState)) {
			helper.assertValueEqual(state.getProperties().stream().map(net.minecraft.world.level.block.state.properties.Property::getName).sorted().toList(),
				List.of("build_stage", "orientation"), "propriétés de " + state.getBlock().getName().getString());
		}
		helper.assertTrue(RemoteControlBlock.isOperational(remoteState) && !RemoteControlBlock.isOperational(
			remoteState.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL)) && !RemoteControlBlock.isOperational(cameraState),
			"commande opérationnelle : complète, pas en chantier, pas un autre bloc");
		helper.assertValueEqual(FootprintBlock.orientation(remoteState), ShapeOrientation.NORTH_UP, "orientation par défaut");
		helper.succeed();
	}

	/**
	 * Commande à distance d'un vaisseau (revue des lots 0 et 1, M-8) : grille du monde (dalle d'armure, batterie chargée, commande
	 * nommée, éteinte, barre d'outils sur une lampe) assemblée : à bord, la barre, le nom et l'arrêt sont gardés, et rallumée, la
	 * commande est alimentée par la batterie du bord ; éteinte de nouveau puis désassemblée : barre, nom et arrêt revenus dans le monde.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 100)
	public void onShipPoweredAndKeepsItsSettings(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			for (int z = 1; z <= 3; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos batteryPos = new BlockPos(2, 2, 2);
		BlockPos remotePos = new BlockPos(3, 2, 2);
		BlockPos lightPos = new BlockPos(1, 2, 2);
		Footprints.place(helper, ModBlocks.BATTERY, batteryPos, ShapeOrientation.NORTH_UP);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		Footprints.place(helper, ModBlocks.REMOTE_CONTROL, remotePos, ShapeOrientation.NORTH_UP);
		helper.setBlock(lightPos, ModBlocks.INTERIOR_LIGHT);
		InteriorLightBlockEntity light = helper.getBlockEntity(lightPos, InteriorLightBlockEntity.class);
		RemoteControlBlockEntity remote = helper.getBlockEntity(remotePos, RemoteControlBlockEntity.class);
		ActionList toolbar = ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff")));
		remote.setToolbar(toolbar);
		remote.setCustomName("Drone 1");
		remote.setEnabled(false);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 2)));
		helper.assertTrue(result.success(), "assemblage : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = helper.absolutePos(remotePos).subtract(helper.absolutePos(new BlockPos(1, 1, 1)));
		RemoteControlBlockEntity hosted = TopologyTests.hosted(helper, ship, local, RemoteControlBlockEntity.class);
		helper.assertValueEqual(hosted.toolbar(), toolbar, "barre à bord");
		helper.assertValueEqual(hosted.terminalName().getString(), "Drone 1", "nom à bord");
		helper.assertTrue(!hosted.isEnabled() && hosted.demand() == 0.0, "éteinte à bord : aucune demande");
		hosted.setEnabled(true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(hosted.isPowered(), "rallumée à bord : alimentée par la batterie du bord"))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(hosted.demand(), BlockDefinitions.REMOTE_CONTROL.powerMW(), "demande à bord");
					hosted.setEnabled(false);
					ShipOperationResult back = ShipDisassembler.disassemble(ship);
					helper.assertTrue(back.success(), "désassemblage : " + back.message().getString());
					RemoteControlBlockEntity returned = helper.getBlockEntity(remotePos, RemoteControlBlockEntity.class);
					helper.assertValueEqual(returned.toolbar(), toolbar, "barre revenue dans le monde");
					helper.assertValueEqual(returned.terminalName().getString(), "Drone 1", "nom revenu dans le monde");
					helper.assertTrue(!returned.isEnabled(), "éteinte revenue dans le monde");
				} finally {
					if (!ship.isRemoved()) {
						ship.discard();
					}
				}
			})
			.thenSucceed();
	}

	// --- Lot 2 : session distante côté serveur ------------------------------------------------------------------------------

	/** Lot des sessions distantes : gravité des vaisseaux coupée, protection automatique (active : serveur dédié). */
	static final String REMOTE = "spacecraft-test:remote";
	/** Commande à distance désactivée sur le serveur ({@code remote.enabled = 0}) ; lot seul, réglage rendu au démontage. */
	static final String REMOTE_OFF = "spacecraft-test:remote_off";
	static final String WEAPONS = "spacecraft-test:weapons";
	static final String WEAPONS_OFF = "spacecraft-test:weapons_off";

	/** Dalle de drone (5 × 5 d'armure) : commande à distance au centre, avant à l'est. */
	static final BlockPos CONTROL = new BlockPos(2, 1, 2);
	static final BlockPos BATTERY = new BlockPos(1, 1, 2);
	static final BlockPos ANTENNA = new BlockPos(3, 1, 2);
	/** Siège de pilotage du drone, regard au nord. */
	static final BlockPos SEAT = new BlockPos(2, 1, 0);
	/** Origine de la dalle (relative au test) et pieds du pilote, à quelques blocs. */
	static final BlockPos DRONE_ORIGIN = new BlockPos(1, 3, 1);
	static final BlockPos FEET = new BlockPos(1, 1, 7);
	/** Origine d'un second vaisseau, au-dessus du plafond de barrières de la zone (y = 8). */
	static final BlockPos ABOVE_CEILING = new BlockPos(1, 10, 1);

	/** Drone de test : vaisseau, sa commande à distance et son antenne (positions locales). */
	record Drone(ShipEntity ship, BlockPos control, BlockPos antenna) {
		RemoteControlBlockEntity remote(GameTestHelper helper) {
			return TopologyTests.hosted(helper, ship, control, RemoteControlBlockEntity.class);
		}

		TransmitterBlockEntity transmitter(GameTestHelper helper) {
			return TopologyTests.hosted(helper, ship, antenna, TransmitterBlockEntity.class);
		}

		/** Commande alimentée et antenne active (premier bilan électrique passé). */
		boolean ready(GameTestHelper helper) {
			return remote(helper).isPowered() && transmitter(helper).isActive();
		}
	}

	/** Dalle d'armure, commande à distance (avant à l'est), batterie chargée, antenne, siège de pilotage ; {@code extra} en plus. */
	static Drone slab(GameTestHelper helper, BlockPos origin, @Nullable ServerPlayer owner, Consumer<ShipBlockStorage> extra) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, CONTROL, ShapeOrientation.EAST_UP);
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(ANTENNA, ModBlocks.ANTENNA.defaultBlockState());
		storage.setBlockState(SEAT, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		extra.accept(storage);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		charge(helper, ship, BATTERY);
		return new Drone(ship, CONTROL, ANTENNA);
	}

	/** Batterie du vaisseau pleine. */
	static void charge(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, local, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
	}

	static Drone slab(GameTestHelper helper, @Nullable ServerPlayer owner) {
		return slab(helper, DRONE_ORIGIN, owner, storage -> { });
	}

	static Probe pilot(GameTestHelper helper, GameType mode, String prefix, boolean operator) {
		Probe player = TestPlayers.probe(helper, mode, FEET, TestPlayers.uniqueName(prefix), operator);
		RateLimits.forget(player);
		return player;
	}

	/** Prise en main par le paquet du client, depuis la commande {@code control} du drone. */
	static boolean take(ServerPlayer player, ShipEntity ship, BlockPos control) {
		RateLimits.forget(player);
		return RemoteServerHandlers.onRequest(player, RemoteRequestPayload.take(ship.getId(), control));
	}

	static boolean take(ServerPlayer player, Drone drone) {
		return take(player, drone.ship(), drone.control());
	}

	static boolean release(ServerPlayer player) {
		return RemoteServerHandlers.onRequest(player, RemoteRequestPayload.release());
	}

	/**
	 * Le message de clé {@code key} (refus, liaison, début, fin, verrou) a été dit dans le chat, et jamais dans la barre d'action (revue
	 * du lot 4 ; revue du lot 6, B-1 : aucun message du chantier ne recouvre un panneau) ; messages oubliés ensuite.
	 */
	static void assertTold(GameTestHelper helper, Probe player, String key, String what) {
		helper.assertTrue(player.told(key), what + " : message « " + key + " » absent du chat (" + player.messages + ", barre d'action "
			+ player.overlays + ")");
		helper.assertTrue(!player.shown(key), what + " : message « " + key + " » dans la barre d'action (" + player.overlays + ")");
		player.clearMessages();
	}

	static String refused(RemoteRules.Refusal refusal) {
		return refusal.messageKey();
	}

	static String ended(RemoteEnd end) {
		return end.messageKey();
	}

	/** Le joueur commande ce drone : session, pilote distant noté au drone, commandant, poste distant de la barre et du terminal. */
	static void assertControls(GameTestHelper helper, ServerPlayer player, Drone drone) {
		ShipEntity ship = drone.ship();
		helper.assertTrue(RemoteSessions.isControlled(ship) && RemoteSessions.isPilotOf(player, ship), "session sur le drone");
		helper.assertValueEqual(ship.seats().remoteId(), player.getId(), "pilote distant du drone");
		helper.assertValueEqual(ship.seats().remotePos(), drone.control(), "commande de la session");
		helper.assertTrue(ship.commander() == player, "commandant : le pilote distant");
		helper.assertTrue(ship.controllingPilot() == null, "personne d'assis aux commandes");
		SeatSession session = SeatSession.of(player);
		helper.assertTrue(session != null && session.vehicle() == ship && session.seat().equals(drone.control())
			&& session.cockpit() == drone.remote(helper), "poste de la barre et du terminal : la commande à distance");
	}

	/** Plus aucune session pour ce joueur ni sur ce drone. */
	static void assertReleased(GameTestHelper helper, ServerPlayer player, ShipEntity ship) {
		helper.assertTrue(!RemoteSessions.hasSession(player), "session du joueur terminée");
		helper.assertTrue(!RemoteSessions.isControlled(ship) && ship.seats().remoteId() == -1 && ship.seats().remotePos() == null,
			"drone libéré");
		helper.assertTrue(ship.commander() != player, "le joueur ne commande plus le drone");
	}

	/** Retire joueurs et vaisseaux du test. */
	static void cleanup(GameTestHelper helper, List<? extends ServerPlayer> players, ShipEntity... ships) {
		for (ServerPlayer player : players) {
			RemoteSessions.release(player);
			if (player.getVehicle() != null) {
				player.stopRiding();
			}
			ConstructionTests.remove(helper, player);
		}
		for (ShipEntity ship : ships) {
			if (!ship.isRemoved()) {
				ship.discard();
			}
		}
	}

	/** Croix de vol : commande à distance au centre (avant à l'est), un propulseur atmosphérique par face, gyroscope, batterie, antenne. */
	static ShipBlockStorage cross(boolean withControl) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos center = new BlockPos(1, 1, 1);
		if (withControl) {
			Footprints.put(storage, ModBlocks.REMOTE_CONTROL, center, ShapeOrientation.EAST_UP);
		} else {
			storage.setBlockState(center, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		for (Direction direction : Direction.values()) {
			AtmoThrusters.put(storage, center.relative(direction), direction);
		}
		storage.setBlockState(center.above().north(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(center.above().south(), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(center.below().south(), ModBlocks.ANTENNA.defaultBlockState());
		return storage;
	}

	/** Origine d'une croix, au-dessus des murs et du plafond de la zone (ses bras font plus que la zone). */
	static final BlockPos CROSS = new BlockPos(2, 13, 2);

	/** Croix posée en {@code origin} (au-dessus des murs et du plafond de la zone), batterie chargée. */
	static Drone spawnCross(GameTestHelper helper, BlockPos origin, boolean withControl, @Nullable ServerPlayer owner) {
		BlockPos center = new BlockPos(1, 1, 1);
		ShipEntity ship = TopologyTests.spawn(helper, cross(withControl), origin);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		charge(helper, ship, center.above().south());
		return new Drone(ship, center, center.below().south());
	}

	/**
	 * D3 : une commande à distance seule (sans poste) suffit aux amortisseurs. Deux croix lancées vers le haut à 1 m/s, sans personne
	 * aux commandes : sans commande, pas de commandes de vol, elle garde sa vitesse ; avec, les amortisseurs l'arrêtent.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void remoteControlAloneGivesDampeners(GameTestHelper helper) {
		Drone bare = spawnCross(helper, CROSS.offset(0, 0, 6), false, null);
		Drone drone = spawnCross(helper, CROSS, true, null);
		ShipEntity ship = drone.ship();
		helper.assertTrue(bare.ship().seats().remoteControlCount() == 0 && !bare.ship().seats().hasControls(), "croix sans commande");
		helper.assertTrue(!bare.ship().isFlightControlActive(), "sans poste ni commande à distance : pas de commandes de vol");
		helper.assertTrue(ship.seats().cockpitCount() == 0 && ship.seats().remoteControlCount() == 1 && ship.seats().isRemoteControl(drone.control()),
			"commande à distance suivie, aucun poste");
		helper.assertTrue(ship.isFlightControlActive(), "commande à distance seule : commandes de vol actives");
		helper.assertValueEqual(ShipController.controlOrientation(ship), ShapeOrientation.EAST_UP, "repère : celui de la commande");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).isPowered(), "commande alimentée"))
			.thenExecute(() -> {
				bare.ship().setVelocity(new Vector3d(0.0, 1.0, 0.0));
				ship.setVelocity(new Vector3d(0.0, 1.0, 0.0));
			})
			.thenExecuteAfter(40, () -> {
				try {
					helper.assertTrue(ship.control().dampeners(), "amortisseurs en marche");
					helper.assertTrue(ship.getVelocity().length() < 0.3, "arrêtée par les amortisseurs : " + ship.getVelocity());
					helper.assertTrue(bare.ship().getVelocity().y() > 0.9, "sans commande, elle garde sa vitesse : " + bare.ship().getVelocity());
				} finally {
					cleanup(helper, List.of(), ship, bare.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * D4 : sans antenne active de la construction du drone qui couvre le corps, refus (portée) ; l'antenne allumée, prise en main par
	 * le paquet : session, commandant, poste de la barre ; rendue par le paquet {@code RELEASE}.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void takeControlNeedsActiveAntennaInRange(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		drone.transmitter(helper).setEnabled(false);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).isPowered() && !drone.transmitter(helper).isActive(), "antenne éteinte"))
			.thenExecute(() -> {
				helper.assertTrue(!take(pilot, drone), "antenne éteinte : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.OUT_OF_RANGE), "antenne éteinte");
				helper.assertTrue(!RemoteSessions.isControlled(drone.ship()), "aucune session");
				drone.transmitter(helper).setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "antenne active"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				assertTold(helper, pilot, "message.spacecraft.remote.started", "début");
				assertControls(helper, pilot, drone);
				helper.assertTrue(take(pilot, drone), "même commande : rien ne change");
				helper.assertTrue(!pilot.told(ended(RemoteEnd.SWITCHED)), "pas de fin pour la même commande");
				// Revue du lot 4 : la liste, qui attend une réponse, l'a (« déjà aux commandes »), pas un nouveau début.
				helper.assertTrue(!pilot.told("message.spacecraft.remote.started"), "même commande : pas de nouveau début");
				assertTold(helper, pilot, "message.spacecraft.remote.already_controlling", "même commande : réponse");
				helper.assertTrue(release(pilot), "main rendue");
				assertTold(helper, pilot, ended(RemoteEnd.RELEASED), "fin demandée");
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(!release(pilot), "rien à rendre");
			})
			.thenExecuteAfter(1, () -> cleanup(helper, List.of(pilot), drone.ship()))
			.thenSucceed();
	}

	/** Antenne éteinte pendant la session : fin au contrôle suivant (au plus 10 ticks), « plus de signal ». */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void antennaOffEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		long[] off = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				drone.transmitter(helper).setEnabled(false);
				off[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session encore ouverte"))
			.thenExecute(() -> {
				helper.assertTrue(helper.getLevel().getGameTime() - off[0] <= RemoteRules.CHECK_INTERVAL_TICKS + 2,
					"fin au contrôle suivant : " + (helper.getLevel().getGameTime() - off[0]) + " ticks");
				assertTold(helper, pilot, ended(RemoteEnd.SIGNAL_LOST), "antenne éteinte");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Antenne réglée à 50 m : prise en main à quelques blocs ; le corps emmené 80 m plus haut, fin « plus de signal ». À la verticale :
	 * un corps déplacé à l'horizontale finit la session pour lui-même ({@link RemoteEnd#BODY_MOVED}, revue du lot 3, M-f).
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void outOfRangeEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "remote", false);
		Drone drone = slab(helper, pilot);
		drone.transmitter(helper).configure(null, "", 50, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper) && drone.transmitter(helper).range() == 50, "antenne active à 50 m"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main à portée");
				pilot.clearMessages();
				pilot.snapTo(pilot.getX(), pilot.getY() + 80.0, pilot.getZ(), 0.0F, 0.0F);
				Vec3 antenna = drone.ship().getTransform().toWorld(Vec3.atCenterOf(drone.antenna()));
				helper.assertTrue(antenna.distanceTo(pilot.position()) > 50.0, "corps hors de portée : " + antenna.distanceTo(pilot.position()));
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session encore ouverte"))
			.thenExecute(() -> {
				assertTold(helper, pilot, ended(RemoteEnd.SIGNAL_LOST), "hors de portée");
				helper.assertTrue(!take(pilot, drone), "hors de portée : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.OUT_OF_RANGE), "hors de portée");
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/** Hors de l'équipage (protection active) : refus ; un opérateur prend la main. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void nonCrewRefused(GameTestHelper helper) {
		Probe owner = pilot(helper, GameType.SURVIVAL, "owner", false);
		Probe stranger = pilot(helper, GameType.SURVIVAL, "stranger", false);
		Probe op = pilot(helper, GameType.SURVIVAL, "op", true);
		Drone drone = slab(helper, owner);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "précondition : protection active");
				helper.assertTrue(!take(stranger, drone), "étranger : refus");
				assertTold(helper, stranger, refused(RemoteRules.Refusal.NO_RIGHTS), "étranger");
				helper.assertTrue(!RemoteSessions.isControlled(drone.ship()), "aucune session");
				helper.assertTrue(take(op, drone), "opérateur : prise en main");
				assertControls(helper, op, drone);
				helper.assertTrue(!take(owner, drone), "déjà commandé : refus");
				assertTold(helper, owner, refused(RemoteRules.Refusal.ALREADY_CONTROLLED), "deuxième pilote distant");
				cleanup(helper, List.of(owner, stranger, op), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Q3 : protection active, un drone sans propriétaire ne se commande pas à distance ; avec un propriétaire, oui ; redevenu sans
	 * propriétaire pendant la session, elle finit (droits) avant toute commande du tick suivant.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void ownerlessShipRefusedWhenProtectionActive(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, null);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "précondition : protection active");
				helper.assertTrue(ShipOwnership.mayPilot(pilot, drone.ship()), "sans propriétaire : tout le monde s'y assiérait");
				helper.assertTrue(!take(pilot, drone), "sans propriétaire : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.OWNERLESS), "sans propriétaire");
				drone.ship().setOwner(pilot.getUUID(), pilot.getScoreboardName());
				helper.assertTrue(take(pilot, drone), "propriétaire : prise en main");
				pilot.clearMessages();
				drone.ship().setOwner(null, null);
			})
			.thenExecuteAfter(2, () -> {
				assertTold(helper, pilot, ended(RemoteEnd.RIGHTS_LOST), "redevenu sans propriétaire");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * L'entrée du pilote distant pilote le drone dans le repère de la commande (avant à l'est), sans dérive ; un autre joueur, ni
	 * assis ni en session, n'a aucun effet.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void remoteInputDrivesShip(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Probe other = pilot(helper, GameType.SURVIVAL, "other", true);
		Drone drone = spawnCross(helper, CROSS, true, pilot);
		ShipEntity ship = drone.ship();
		PilotInput forward = new PilotInput(0, 0, 0.3F, 0, 0, 0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				ShipServerHandlers.onPilotInput(other, new PilotInputPayload(ship.getId(), forward, 0));
				helper.assertTrue(ship.control().inputAt(helper.getLevel().getGameTime()).isZero(), "ni assis ni en session : sans effet");
				helper.assertTrue(take(pilot, drone), "prise en main");
				helper.assertValueEqual(ShipController.controlOrientation(ship), ShapeOrientation.EAST_UP, "repère de la commande");
			})
			.thenExecute(() -> ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), forward, 0)))
			.thenExecuteAfter(1, () -> ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), forward, 0)))
			.thenExecuteAfter(1, () -> ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), forward, 0)))
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(ship.control().inputAt(helper.getLevel().getGameTime()).forward(), 0.3F, "entrée du pilote distant");
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, 0));
			})
			.thenExecuteAfter(3, () -> {
				try {
					helper.assertTrue(ship.getVelocity().x() > 0.05, "le drone avance vers l'avant de la commande (est) : " + ship.getVelocity());
					helper.assertTrue(Math.abs(ship.getVelocity().z()) < 0.2 * ship.getVelocity().x(), "sans dérive : " + ship.getVelocity());
				} finally {
					cleanup(helper, List.of(pilot, other), ship);
				}
			})
			.thenSucceed();
	}

	/** Mur de bedrock en x = {@code x} (relatif), y de 0 à 6, z de 0 à 7 : fin des lignes de tir. */
	static void backstop(GameTestHelper helper, int x) {
		for (int y = 0; y <= 6; y++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, y, z), Blocks.BEDROCK);
			}
		}
	}

	/** Drone armé : cargo de munitions, deux gatlings vers l'est (groupe « Gatlings »), commande à distance, batterie, antenne. */
	record Gunship(Drone drone, List<WeaponBlockEntity> guns, CargoContainerBlockEntity cargo) {
	}

	static Gunship gunship(GameTestHelper helper, ServerPlayer owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(1, 0, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		List<BlockPos> guns = List.of(new BlockPos(1, 0, 0), new BlockPos(1, 0, 2));
		guns.forEach(local -> storage.setBlockState(local, ModBlocks.GATLING_GUN.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST)));
		BlockPos control = new BlockPos(1, 1, 1);
		BlockPos antenna = new BlockPos(0, 1, 1);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(antenna, ModBlocks.ANTENNA.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 2));
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		charge(helper, ship, new BlockPos(0, 0, 1));
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 1), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 3));
		List<WeaponBlockEntity> weapons = guns.stream().map(local -> TopologyTests.hosted(helper, ship, local, WeaponBlockEntity.class)).toList();
		weapons.forEach(gun -> gun.addGroup("Gatlings"));
		Drone drone = new Drone(ship, control, antenna);
		drone.remote(helper).setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Gatlings"), EquipService.EQUIP))));
		return new Gunship(drone, weapons, cargo);
	}

	/**
	 * Barre de la commande à distance et gâchette du pilote distant (comme {@code WeaponGameTests#gatlingFiresFromToolbarInFlight}) :
	 * gâchette tenue sans équipement, rien ; « Équiper [Gatlings] » par la barre (paquet du client), 20 ticks : 8 à 11 coups par
	 * gatling ; relâchée, plus rien. Le responsable est le pilote distant.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 200)
	public void remoteToolbarFiresWeapons(GameTestHelper helper) {
		backstop(helper, 7);
		Probe pilot = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(0, 1, 7), TestPlayers.uniqueName("gunner"), false);
		Gunship gunship = gunship(helper, pilot);
		ShipEntity ship = gunship.drone().ship();
		int[] seq = {0};
		boolean[] fire = {false};
		boolean[] session = {false};
		// Une entrée numérotée par tick pendant la session, comme un client : la gâchette suit la plus récente.
		helper.onEachTick(() -> {
			if (session[0]) {
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, fire[0] ? PilotInputPayload.FLAG_FIRE : 0,
					++seq[0]));
			}
		});
		long[] shots = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gunship.drone().ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, gunship.drone()), "prise en main");
				helper.assertTrue(GridDamage.responsiblePlayer(helper.getLevel(), ship) == pilot, "responsable : le pilote distant");
				fire[0] = true;
				session[0] = true;
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(gunship.guns().stream().allMatch(gun -> gun.shotsFired() == 0), "tir sans équipement : rien");
				ToolbarService.Trigger trigger = ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), gunship.drone().control(), 0));
				helper.assertTrue(trigger.accepted(), "barre de la commande : équipées (" + trigger + ")");
			})
			.thenExecuteAfter(20, () -> {
				for (WeaponBlockEntity gun : gunship.guns()) {
					helper.assertTrue(gun.shotsFired() >= 8 && gun.shotsFired() <= 11, "coups d'une gatling en 20 ticks : " + gun.shotsFired());
				}
				fire[0] = false;
			})
			.thenExecuteAfter(4, () -> shots[0] = gunship.guns().stream().mapToLong(AbstractWeaponBlockEntity::shotsFired).sum())
			.thenExecuteAfter(10, () -> {
				try {
					helper.assertValueEqual(gunship.guns().stream().mapToLong(AbstractWeaponBlockEntity::shotsFired).sum(), shots[0], "relâchée : plus de tir");
				} finally {
					cleanup(helper, List.of(pilot), ship);
				}
			})
			.thenSucceed();
	}

	/** Armes coupées sur le serveur : à distance comme assis, la gâchette ne tire rien (armes « désactivées »). */
	@GameTest(environment = WEAPONS_OFF, maxTicks = 200)
	public void weaponsOffRefusedRemotely(GameTestHelper helper) {
		backstop(helper, 7);
		Probe pilot = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(0, 1, 7), TestPlayers.uniqueName("gunner"), false);
		Gunship gunship = gunship(helper, pilot);
		ShipEntity ship = gunship.drone().ship();
		int[] seq = {0};
		boolean[] fire = {false};
		boolean[] session = {false};
		// Une entrée numérotée par tick pendant la session, comme un client : la gâchette suit la plus récente.
		helper.onEachTick(() -> {
			if (session[0]) {
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(ship.getId(), PilotInput.ZERO, fire[0] ? PilotInputPayload.FLAG_FIRE : 0,
					++seq[0]));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(gunship.drone().ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, gunship.drone()), "prise en main");
				session[0] = true;
				ToolbarService.Trigger trigger = ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), gunship.drone().control(), 0));
				helper.assertTrue(trigger.accepted(), "barre de la commande : équipées (" + trigger + ")");
				fire[0] = true;
			})
			.thenExecuteAfter(20, () -> {
				try {
					fire[0] = false;
					for (WeaponBlockEntity gun : gunship.guns()) {
						helper.assertValueEqual(gun.shotsFired(), 0L, "armes coupées : aucun coup");
						helper.assertValueEqual(gun.status(), WeaponStatus.DISABLED, "arme « désactivée »");
					}
				} finally {
					cleanup(helper, List.of(pilot), ship);
				}
			})
			.thenSucceed();
	}

	/** Corps blessé (1 point) : fin « blessé », le joueur vivant. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void bodyHurtEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				pilot.hurtServer(helper.getLevel(), pilot.damageSources().genericKill(), 1.0F);
				helper.assertTrue(pilot.isAlive() && pilot.getHealth() < pilot.getMaxHealth(), "blessé, vivant");
				assertTold(helper, pilot, ended(RemoteEnd.BODY_HURT), "corps blessé");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/** Mort du corps : fin « mort ». */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void deathEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				pilot.kill(helper.getLevel());
				helper.assertTrue(!pilot.isAlive(), "mort");
				assertTold(helper, pilot, ended(RemoteEnd.DEATH), "mort");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/** Déconnexion : la session finit, le drone redevient inoccupé. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void disconnectEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				TestPlayers.disconnect(helper, pilot);
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(RemoteSessions.sessionOf(pilot) == null, "session oubliée");
				cleanup(helper, List.of(), drone.ship());
			})
			.thenSucceed();
	}

	/** Changement de dimension du corps : fin « dimension », au tick même de l'événement (revue du lot 2, M-8). */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void dimensionChangeEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "remote", false);
		Drone drone = slab(helper, pilot);
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				long tick = helper.getLevel().getGameTime();
				pilot.teleport(new TeleportTransition(nether, new Vec3(pilot.getX(), 200.0, pilot.getZ()), Vec3.ZERO, 0.0F, 0.0F,
					TeleportTransition.DO_NOTHING));
				helper.assertTrue(pilot.level() == nether && helper.getLevel().getGameTime() == tick, "corps dans le Nether, même tick");
				assertTold(helper, pilot, ended(RemoteEnd.DIMENSION_CHANGED), "changement de dimension, au tick même de l'événement");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-f, et des lots 4 et 5 : le corps à pied ne lâche rien en session. Paquets {@code DROP_ITEM} et
	 * {@code DROP_ALL_ITEMS} refusés ; dans l'inventaire, aucun clic n'est appliqué (revue du lot 5 : jet d'une case {@code THROW},
	 * objet pris, objet lâché hors de la fenêtre) ; en créatif, l'objet lâché hors de l'inventaire n'est pas créé. Objets gardés, rien
	 * au sol. La main rendue, chacun de ces chemins lâche de nouveau.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void frozenBodyDropsNothing(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "nodrop", false);
		Drone drone = slab(helper, pilot);
		pilot.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND, 5));
		AABB around = pilot.getBoundingBox().inflate(4.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					pilot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
					helper.assertTrue(take(pilot, drone), "prise en main");
					pilot.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ITEM, BlockPos.ZERO,
						Direction.DOWN));
					pilot.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ALL_ITEMS,
						BlockPos.ZERO, Direction.DOWN));
					helper.assertValueEqual(pilot.getMainHandItem().getCount(), 5, "objets gardés en main");
					// Inventaire : la touche « lâcher » sur la case de la main (case 36 du menu de l'inventaire), puis tout jeter.
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.THROW);
					inventoryClick(pilot, HOTBAR_SLOT, 1, ContainerInput.THROW);
					helper.assertValueEqual(pilot.getMainHandItem().getCount(), 5, "jet depuis l'inventaire refusé");
					// Objet pris (refusé, revue du lot 5), lâché hors de la fenêtre (refusé, clic simple et clic droit).
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.PICKUP);
					helper.assertTrue(pilot.containerMenu.getCarried().isEmpty(), "rien n'est pris dans l'inventaire en session");
					inventoryClick(pilot, AbstractContainerMenu.SLOT_CLICKED_OUTSIDE, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, AbstractContainerMenu.SLOT_CLICKED_OUTSIDE, 1, ContainerInput.PICKUP);
					helper.assertValueEqual(pilot.getMainHandItem().getCount(), 5, "objets toujours en main");
					// Inventaire créatif : un objet lâché hors de la fenêtre (case négative) n'est pas créé.
					pilot.switchMode(GameType.CREATIVE);
					pilot.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(-1, new ItemStack(Items.EMERALD, 3)));
					helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).isEmpty(), "rien au sol");
					helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "toujours en session");
					helper.assertTrue(release(pilot), "main rendue");
					pilot.connection.handleSetCreativeModeSlot(new ServerboundSetCreativeModeSlotPacket(-1, new ItemStack(Items.EMERALD, 3)));
					helper.assertValueEqual(dropped(helper, around, Items.EMERALD), 3, "hors session : l'objet créatif est lâché");
					pilot.switchMode(GameType.SURVIVAL);
					pilot.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.DROP_ITEM, BlockPos.ZERO,
						Direction.DOWN));
					helper.assertValueEqual(pilot.getMainHandItem().getCount(), 4, "hors session : un objet lâché");
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.THROW);
					helper.assertValueEqual(pilot.getMainHandItem().getCount(), 3, "hors session : un objet jeté depuis l'inventaire");
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, AbstractContainerMenu.SLOT_CLICKED_OUTSIDE, 0, ContainerInput.PICKUP);
					helper.assertTrue(pilot.containerMenu.getCarried().isEmpty() && pilot.getMainHandItem().isEmpty(),
						"hors session : l'objet porté est lâché hors de la fenêtre");
					helper.assertValueEqual(dropped(helper, around, Items.DIAMOND), 5, "hors session : les diamants sont au sol");
				} finally {
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).forEach(Entity::discard);
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 5 (reste du lot 4) : inventaire plein (36 cases de pierre, de la terre à la main gauche). En session, les clics
	 * qui videraient une case dans la grille d'artisanat puis la rempliraient depuis la main gauche ne sont pas appliqués ; la main
	 * rendue et l'inventaire fermé, rien n'est rendu faute de place : aucun objet au sol, inventaire inchangé.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void fullInventoryDropsNothingAfterSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "full", false);
		Drone drone = slab(helper, pilot);
		for (int slot = 0; slot < 36; slot++) {
			pilot.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		pilot.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.DIRT, 1));
		AABB around = pilot.getBoundingBox().inflate(4.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					pilot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
					helper.assertTrue(take(pilot, drone), "prise en main");
					// Pierre de la main vers la grille d'artisanat (case 1), puis terre de la main gauche (case 45) vers la case vidée.
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, CRAFTING_SLOT, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, OFFHAND_SLOT, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, HOTBAR_SLOT, 0, ContainerInput.PICKUP);
					inventoryClick(pilot, 9, 0, ContainerInput.QUICK_MOVE);
					helper.assertTrue(pilot.containerMenu.getCarried().isEmpty(), "rien de porté");
					helper.assertTrue(pilot.inventoryMenu.getSlot(CRAFTING_SLOT).getItem().isEmpty(), "grille d'artisanat vide");
					helper.assertTrue(release(pilot), "main rendue");
					pilot.connection.handleContainerClose(new ServerboundContainerClosePacket(pilot.inventoryMenu.containerId));
					helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).isEmpty(), "rien au sol");
					int cobblestone = 0;
					for (int slot = 0; slot < 36; slot++) {
						cobblestone += pilot.getInventory().getItem(slot).is(Items.COBBLESTONE) ? pilot.getInventory().getItem(slot).getCount() : 0;
					}
					helper.assertValueEqual(cobblestone, 36 * 64, "pierre gardée");
					helper.assertTrue(pilot.getOffhandItem().is(Items.DIRT), "terre toujours à la main gauche");
				} finally {
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).forEach(Entity::discard);
					pilot.getInventory().clearContent();
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 6, M-16 : inventaire plein (36 cases de pierre, terre à la main gauche) et 5 diamants portés au curseur à la prise en
	 * main : faute de place, ils restent portés, rien au sol. La main rendue, une case libérée, la prise en main suivante les range.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void fullInventoryKeepsTheCarriedItemAtStart(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "cursor", false);
		Drone drone = slab(helper, pilot);
		for (int slot = 0; slot < 36; slot++) {
			pilot.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
		}
		pilot.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(Items.DIRT, 1));
		AABB around = pilot.getBoundingBox().inflate(4.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					pilot.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
					pilot.inventoryMenu.setCarried(new ItemStack(Items.DIAMOND, 5));
					helper.assertTrue(take(pilot, drone), "prise en main");
					helper.assertTrue(pilot.inventoryMenu.getCarried().is(Items.DIAMOND) && pilot.inventoryMenu.getCarried().getCount() == 5,
						"inventaire plein : diamants toujours portés (" + pilot.inventoryMenu.getCarried() + ")");
					helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).isEmpty(), "rien au sol");
					helper.assertTrue(release(pilot), "main rendue");
					pilot.getInventory().setItem(0, ItemStack.EMPTY);
					helper.assertTrue(take(pilot, drone), "nouvelle prise en main");
					helper.assertTrue(pilot.inventoryMenu.getCarried().isEmpty(), "place libre : plus rien de porté");
					helper.assertTrue(pilot.getInventory().getItem(0).is(Items.DIAMOND) && pilot.getInventory().getItem(0).getCount() == 5,
						"diamants rangés dans la case libérée : " + pilot.getInventory().getItem(0));
					helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).isEmpty(), "toujours rien au sol");
				} finally {
					helper.getLevel().getEntitiesOfClass(ItemEntity.class, around).forEach(Entity::discard);
					pilot.inventoryMenu.setCarried(ItemStack.EMPTY);
					pilot.getInventory().clearContent();
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Case de la main principale (première case de la barre) dans le menu de l'inventaire du joueur. */
	private static final int HOTBAR_SLOT = 36;
	/** Première case de la grille d'artisanat 2×2 du menu de l'inventaire. */
	private static final int CRAFTING_SLOT = 1;
	/** Case de la main gauche dans le menu de l'inventaire. */
	private static final int OFFHAND_SLOT = 45;

	/** Clic du client dans l'inventaire du joueur (menu 0), à l'état du menu, sans case changée annoncée. */
	private static void inventoryClick(ServerPlayer player, int slot, int button, ContainerInput input) {
		player.connection.handleContainerClick(new ServerboundContainerClickPacket(player.containerMenu.containerId,
			player.containerMenu.getStateId(), (short) slot, (byte) button, input, new Int2ObjectOpenHashMap<>(), HashedStack.EMPTY));
	}

	/** Objets {@code item} au sol dans la zone (somme des tas). */
	private static int dropped(GameTestHelper helper, AABB area, Item item) {
		int count = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			if (entity.getItem().is(item)) {
				count += entity.getItem().getCount();
			}
		}
		return count;
	}

	/**
	 * Revues du lot 3, M-f, et du lot 4, I-6 : corps à pied déplacé à l'horizontale. Seul un déplacement net soutenu met fin à la
	 * session : à 1,2 bloc pendant {@value RemoteRules#BODY_DRIFT_TICKS} − 1 ticks puis revenu, elle reste (compte remis à zéro) ; à
	 * 0,95 bloc et 2 blocs de haut (chute), elle reste ; téléporté à 6 blocs et laissé là, elle finit au bout de
	 * {@value RemoteRules#BODY_DRIFT_TICKS} ticks ({@link RemoteEnd#BODY_MOVED}) et le corps reste où il est (ni ramené ni bloqué).
	 */
	@GameTest(environment = REMOTE, maxTicks = 140)
	public void bodyPushedAwayEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "pushed", false);
		Drone drone = slab(helper, pilot);
		Vec3[] start = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				start[0] = pilot.position();
				pilot.setPos(start[0].x + 1.2, start[0].y, start[0].z);
			})
			.thenExecuteAfter(RemoteRules.BODY_DRIFT_TICKS - 1, () -> {
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "écart passager de 1,2 bloc : session gardée");
				pilot.setPos(start[0].x + 0.9, start[0].y + 2.0, start[0].z + 0.3);
			})
			.thenExecuteAfter(RemoteRules.BODY_DRIFT_TICKS + 2, () -> {
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "0,95 bloc et 2 blocs de haut : session gardée");
				pilot.clearMessages();
				pilot.setPos(start[0].x + 6.0, start[0].y, start[0].z);
			})
			.thenExecuteAfter(RemoteRules.BODY_DRIFT_TICKS - 2, () -> {
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "téléporté depuis moins de 10 ticks : pas encore");
			})
			.thenExecuteAfter(3, () -> {
				assertTold(helper, pilot, ended(RemoteEnd.BODY_MOVED), "corps téléporté à 6 blocs et laissé là");
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(Math.abs(pilot.getX() - (start[0].x + 6.0)) < 1.0e-6, "corps laissé où il est : " + pilot.position());
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 4, I-6 : le corps n'est pas emporté. Lancé sur la glace avant la prise en main, sa vitesse horizontale est annulée
	 * (et renvoyée au client) ; en session, ni un ami ni un mob ne le poussent ({@code isPushable} faux, vitesse inchangée), l'eau
	 * courante ne l'emporte pas ({@code isPushedByFluid} faux, aucune vitesse gagnée en 20 ticks dans le courant) ; la session reste. La
	 * main rendue, tout redevient comme avant.
	 */
	@GameTest(environment = REMOTE, maxTicks = 140)
	public void frozenBodyIsNotCarriedAway(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "unpushed", false);
		Probe friend = pilot(helper, GameType.SURVIVAL, "friend", false);
		Drone drone = slab(helper, pilot);
		helper.setBlock(FEET.below(), Blocks.ICE);
		Pig pig = helper.spawn(EntityTypes.PIG, FEET.east());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				pilot.setDeltaMovement(0.6, -0.08, 0.4);
				pilot.sentPackets();
				helper.assertTrue(take(pilot, drone), "prise en main");
				Vec3 motion = pilot.getDeltaMovement();
				helper.assertTrue(motion.x == 0.0 && motion.z == 0.0 && motion.y == -0.08, "élan horizontal annulé, chute gardée : " + motion);
				helper.assertTrue(pilot.sentPackets().stream().anyMatch(packet -> packet instanceof ClientboundSetEntityMotionPacket motionPacket
					&& motionPacket.id() == pilot.getId()), "vitesse annulée renvoyée au client");
				helper.assertTrue(!pilot.isPushable() && !pilot.isPushedByFluid(), "corps en session : ni poussé ni emporté");
				helper.assertTrue(friend.isPushable() && friend.isPushedByFluid() && pig.isPushable(), "les autres restent poussés");
				friend.setPos(pilot.position().add(0.2, 0.0, 0.0));
				friend.push(pilot);
				pig.push(pilot);
				pilot.push(friend);
				helper.assertValueEqual(pilot.getDeltaMovement().horizontalDistance(), 0.0, "ni l'ami ni le cochon ne le poussent");
				// Source au nord, eau courante sur les pieds du corps (niveau 1, comme l'écoulement l'y mettrait) : elle coule vers le sud.
				helper.setBlock(FEET.below(), Blocks.STONE);
				helper.setBlock(FEET.north().below(), Blocks.STONE);
				helper.setBlock(FEET.north(), Blocks.WATER);
				helper.setBlock(FEET, Blocks.WATER.defaultBlockState().setValue(LiquidBlock.LEVEL, 1));
			})
			.thenIdle(20)
			.thenExecute(() -> {
				FluidState water = helper.getLevel().getFluidState(helper.absolutePos(FEET));
				helper.assertTrue(water.is(FluidTags.WATER) && !water.isSource(), "corps dans le courant : " + water + ", corps en "
					+ pilot.blockPosition() + " (pieds attendus en " + helper.absolutePos(FEET) + ")");
				helper.assertTrue(pilot.getDeltaMovement().horizontalDistance() < 1.0e-9, "le courant ne lui donne aucune vitesse : "
					+ pilot.getDeltaMovement());
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "session gardée");
				helper.assertTrue(release(pilot), "main rendue");
				helper.assertTrue(pilot.isPushable() && pilot.isPushedByFluid(), "hors session : poussé et emporté comme avant");
			})
			.thenExecute(() -> {
				helper.setBlock(FEET.north(), Blocks.AIR);
				helper.setBlock(FEET, Blocks.AIR);
				pig.discard();
				cleanup(helper, List.of(pilot, friend), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 4, I-6 : la règle du déplacement mesure une monture qui n'est pas un poste du mod. Corps dans un bateau : le bateau
	 * qui dérive de 3 blocs, laissé là, met fin à la session ({@link RemoteEnd#BODY_MOVED}) ; le corps y reste assis.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void driftingBoatEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "boat", false);
		Drone drone = slab(helper, pilot);
		Boat boat = helper.spawn(EntityTypes.OAK_BOAT, FEET);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(pilot.startRiding(boat, true, false), "corps dans le bateau");
				helper.assertTrue(take(pilot, drone), "prise en main dans le bateau");
				pilot.clearMessages();
				boat.setPos(boat.getX() + 3.0, boat.getY(), boat.getZ());
			})
			.thenExecuteAfter(RemoteRules.BODY_DRIFT_TICKS - 2, () -> helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()),
				"bateau déplacé depuis moins de 10 ticks : pas encore"))
			.thenExecuteAfter(4, () -> {
				try {
					assertTold(helper, pilot, ended(RemoteEnd.BODY_MOVED), "bateau qui dérive");
					assertReleased(helper, pilot, drone.ship());
					helper.assertTrue(pilot.getVehicle() == boat, "corps toujours dans le bateau");
				} finally {
					pilot.stopRiding();
					boat.discard();
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Commande éteinte : fin au tick suivant ; rallumée, reprise ; tombée sous son seuil (palier partiel), fin aussitôt et elle n'est
	 * plus suivie comme commande.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void brokenRemoteControlEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				drone.remote(helper).setEnabled(false);
			})
			.thenExecuteAfter(1, () -> {
				assertTold(helper, pilot, ended(RemoteEnd.CONTROL_LOST), "commande éteinte");
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(!take(pilot, drone), "commande éteinte : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.CONTROL_OFF), "commande éteinte");
				drone.remote(helper).setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).isPowered(), "rallumée"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "reprise");
				pilot.clearMessages();
				ConstructionDefinition def = ConstructionDefinitions.get(ModBlocks.REMOTE_CONTROL);
				ConstructionService.set(drone.ship().gridContext(), drone.control(), new ConstructionState(def.unitCount(), def.maxIntegrity() - 1.0F));
				helper.assertValueEqual(BuildStage.of(drone.ship().getBlockState(drone.control())), BuildStage.PARTIAL, "palier partiel");
				assertTold(helper, pilot, ended(RemoteEnd.CONTROL_LOST), "commande sous son seuil");
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(!drone.ship().seats().isRemoteControl(drone.control()), "plus suivie comme commande");
				helper.assertTrue(!take(pilot, drone), "en chantier : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.NOT_A_REMOTE_CONTROL), "en chantier");
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/** Un pilote assis aux commandes du drone l'emporte : la session distante finit, il commande. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void seatedPilotTakesPrecedence(GameTestHelper helper) {
		Probe remote = pilot(helper, GameType.SURVIVAL, "remote", false);
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Drone drone = slab(helper, remote);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(remote, drone), "prise en main");
				remote.clearMessages();
				helper.assertValueEqual(drone.ship().trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis au siège du drone");
				assertTold(helper, remote, ended(RemoteEnd.SEATED_PILOT), "pilote assis");
				assertReleased(helper, remote, drone.ship());
				helper.assertTrue(drone.ship().controllingPilot() == seated && drone.ship().commander() == seated, "le pilote assis commande");
				helper.assertValueEqual(drone.ship().seats().commanderId(), seated.getId(), "commandant");
				cleanup(helper, List.of(remote, seated), drone.ship());
			})
			.thenSucceed();
	}

	/** Quelqu'un assis aux commandes : refus ; lui-même, assis à bord du drone : refus « à bord » ; levé, la prise en main passe. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void refusedWhileSomeoneSeatedAtControls(GameTestHelper helper) {
		Probe remote = pilot(helper, GameType.SURVIVAL, "remote", false);
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Drone drone = slab(helper, remote);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.ship().trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis au siège du drone");
				helper.assertTrue(!take(remote, drone), "quelqu'un aux commandes : refus");
				assertTold(helper, remote, refused(RemoteRules.Refusal.OCCUPIED), "quelqu'un aux commandes");
				helper.assertTrue(!take(seated, drone), "à bord du drone : refus");
				assertTold(helper, seated, refused(RemoteRules.Refusal.ABOARD), "à bord");
				seated.stopRiding();
				helper.assertTrue(take(remote, drone), "personne aux commandes : prise en main");
				cleanup(helper, List.of(remote, seated), drone.ship());
			})
			.thenSucceed();
	}

	/** Origine d'un drone qui éperonne : au-dessus du plafond, à 3 blocs au sud d'un vaisseau posé en {@link #ABOVE_CEILING}. */
	static final BlockPos RAMMER_ORIGIN = ABOVE_CEILING.offset(0, 0, 8);

	/**
	 * Le responsable des chocs du drone est son pilote distant pendant la session, son propriétaire connecté sinon. Revue du lot 2
	 * (M-8) : vrai choc. Le drone commandé à distance éperonne le vaisseau d'un tiers ; le choc de la victime répond de son éperonneur
	 * ({@code GridDamage#blameOf}, tiré de {@code GridDamage#responsiblePlayer}) : le pilote distant, pour le compte du propriétaire
	 * du drone. L'éperonneur, au-delà de la zone du test, n'est dans un chunk forcé par le harnais que selon la place de la zone dans
	 * son chunk : des tickets de vaisseau (chargement et simulation, comme ceux qu'il pose lui-même dès son premier tick) le font
	 * vivre ; sinon, jamais simulé, il n'est jamais prêt.
	 */
	@GameTest(environment = REMOTE, maxTicks = 160)
	public void remotePilotIsResponsibleForCrash(GameTestHelper helper) {
		Probe owner = pilot(helper, GameType.SURVIVAL, "owner", false);
		Probe remote = pilot(helper, GameType.SURVIVAL, "remote", true);
		Probe victimOwner = pilot(helper, GameType.SURVIVAL, "victim", false);
		Drone drone = slab(helper, RAMMER_ORIGIN, owner, storage -> { });
		Drone victim = slab(helper, ABOVE_CEILING, victimOwner, storage -> { });
		ChunkPos rammerChunk = ChunkPos.containing(drone.ship().blockPosition());
		SharedTickets.acquire(helper.getLevel(), ShipChunkTicket.SIMULATION, rammerChunk, ShipChunkTicket.SIMULATION_RADIUS);
		SharedTickets.acquire(helper.getLevel(), ShipChunkTicket.LOADING, rammerChunk, ShipChunkTicket.MIN_LOAD_RADIUS);
		// Rendus quoi qu'il arrive (revue du lot 6, M-15), même si une étape échoue avant la dernière.
		TestCleanups.always(helper, () -> {
			SharedTickets.release(helper.getLevel(), ShipChunkTicket.SIMULATION, rammerChunk, ShipChunkTicket.SIMULATION_RADIUS);
			SharedTickets.release(helper.getLevel(), ShipChunkTicket.LOADING, rammerChunk, ShipChunkTicket.MIN_LOAD_RADIUS);
		});
		Shooter[] rammer = new Shooter[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(GridDamage.responsiblePlayer(helper.getLevel(), drone.ship()) == owner, "sans pilote : le propriétaire");
				helper.assertTrue(take(remote, drone), "prise en main");
				helper.assertTrue(GridDamage.responsiblePlayer(helper.getLevel(), drone.ship()) == remote, "en session : le pilote distant");
				helper.assertTrue(GridDamage.blameOf(helper.getLevel(), victim.ship()).guards().isEmpty(), "précondition : victime sans éperonneur");
				drone.ship().setVelocity(new Vector3d(0.0, 0.0, -12.0));
			})
			.thenWaitUntil(() -> {
				List<Shooter> guards = GridDamage.blameOf(helper.getLevel(), victim.ship()).guards();
				helper.assertTrue(!guards.isEmpty(), "pas encore éperonnée");
				rammer[0] = guards.getFirst();
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(remote.getUUID().equals(rammer[0].player()), "éperonneur du choc : le pilote distant (" + rammer[0].player() + ")");
					helper.assertTrue(owner.getUUID().equals(rammer[0].owner()), "pour le compte du propriétaire du drone (" + rammer[0].owner() + ")");
					helper.assertTrue(RemoteSessions.isPilotOf(remote, drone.ship()), "toujours en session");
					helper.assertTrue(release(remote), "main rendue");
					helper.assertTrue(GridDamage.responsiblePlayer(helper.getLevel(), drone.ship()) == owner, "après : le propriétaire");
				} finally {
					cleanup(helper, List.of(owner, remote, victimOwner), drone.ship(), victim.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Un drone commandé à distance est occupé : il garde ses chunks même endormi, comme un vaisseau à pilote assis ; son jumeau
	 * inoccupé, réveillé au même moment, les rend en s'endormant ; la main rendue, le drone endormi les rend aussi.
	 */
	@GameTest(environment = REMOTE, maxTicks = 300)
	public void remoteSessionKeepsDroneTicket(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		Drone twin = slab(helper, ABOVE_CEILING, pilot, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				helper.assertTrue(!drone.ship().isAsleep(), "réveillé à la prise en main");
				twin.ship().wakeUp();
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.ship().isAsleep() && twin.ship().isAsleep(), "les deux au repos, endormis"))
			.thenExecute(() -> {
				drone.ship().refreshChunkTicket();
				twin.ship().refreshChunkTicket();
				helper.assertTrue(twin.ship().ticketChunk() == null, "jumeau inoccupé endormi : chunks rendus");
				helper.assertTrue(RemoteSessions.isControlled(drone.ship()), "toujours commandé");
				helper.assertTrue(drone.ship().ticketChunk() != null && drone.ship().ticketRadius() > 0, "drone commandé endormi : chunks gardés");
				helper.assertTrue(release(pilot), "main rendue");
			})
			.thenExecuteAfter(1, () -> {
				drone.ship().refreshChunkTicket();
				helper.assertTrue(drone.ship().isAsleep() && drone.ship().ticketChunk() == null, "main rendue, endormi : chunks rendus");
				cleanup(helper, List.of(pilot), drone.ship(), twin.ship());
			})
			.thenSucceed();
	}

	/** Scission : la commande de la session part avec un morceau détaché ; la session finit, le morceau garde la commande. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void splitEndsSession(GameTestHelper helper) {
		BlockPos bridge = new BlockPos(2, 0, 5);
		BlockPos armControl = new BlockPos(2, 1, 6);
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, DRONE_ORIGIN, pilot, storage -> {
			storage.setBlockState(bridge, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			storage.setBlockState(bridge.south(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			Footprints.put(storage, ModBlocks.REMOTE_CONTROL, armControl, ShapeOrientation.EAST_UP);
		});
		ShipEntity ship = drone.ship();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper)
				&& TopologyTests.hosted(helper, ship, armControl, RemoteControlBlockEntity.class).isPowered(), "drone prêt"))
			.thenExecute(() -> {
				helper.assertValueEqual(ship.seats().remoteControlCount(), 2, "deux commandes suivies");
				helper.assertTrue(take(pilot, ship, armControl), "prise en main depuis le bras");
				pilot.clearMessages();
				TopologyTests.removeAndSplit(ship, bridge);
				ShipEntity child = TopologyTests.onlyChild(helper, ship);
				helper.assertTrue(pilot.told(ended(RemoteEnd.CONTROL_LOST)) || pilot.told(ended(RemoteEnd.DRONE_LOST)),
					"fin annoncée : " + pilot.messages);
				assertReleased(helper, pilot, ship);
				helper.assertTrue(!RemoteSessions.isControlled(child) && child.seats().remoteId() == -1, "morceau non commandé");
				helper.assertValueEqual(child.seats().remoteControlCount(), 1, "commande suivie dans le morceau");
				helper.assertValueEqual(ship.seats().remoteControlCount(), 1, "commande restante du drone");
				cleanup(helper, List.of(pilot), ship, child);
			})
			.thenSucceed();
	}

	/**
	 * Touche de verrouillage du pilote distant (paquet non numéroté) : les connecteurs prêts se verrouillent ; frein à main par une
	 * entrée numérotée (consommée au pré-tick du drone, au nom du commandant).
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void lockKeyAndHandbrakeWorkRemotely(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "remote", false);
		ShipBlockStorage storageA = DockingTests.simpleA();
		BlockPos control = new BlockPos(0, 1, 0);
		BlockPos battery = new BlockPos(0, 0, 1);
		BlockPos antenna = new BlockPos(1, 0, 1);
		Footprints.put(storageA, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		storageA.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		storageA.setBlockState(antenna, ModBlocks.ANTENNA.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 2, 3), storageA, DockingTests.simpleB(), new Vector3d(0.3, 0.0, 0.1), 3.0);
		ShipEntity a = pair.a();
		ShipEntity b = pair.b();
		a.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		charge(helper, a, battery);
		Drone drone = new Drone(a, control, antenna);
		DockingService docking = DockingTests.docking(helper);
		boolean[] pressed = {false};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> helper.assertTrue(take(pilot, drone), "prise en main"))
			.thenWaitUntil(() -> helper.assertTrue(docking.isReady(a, DockingTests.CONNECTOR_A) && docking.isReady(b, DockingTests.CONNECTOR_B),
				"connecteurs prêts"))
			.thenExecute(() -> {
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(a.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
				pressed[0] = true;
			})
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.linked(a, DockingTests.CONNECTOR_A, DockLink.Kind.CONNECTOR)
				&& DockingTests.linked(b, DockingTests.CONNECTOR_B, DockLink.Kind.CONNECTOR), "connecteurs verrouillés par la touche distante"))
			.thenExecute(() -> {
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, a), "toujours en session");
				helper.assertTrue(!a.control().handbrake(), "frein à main desserré");
				ShipServerHandlers.onPilotInput(pilot, new PilotInputPayload(a.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_HANDBRAKE, 1));
			})
			.thenExecuteAfter(2, () -> {
				try {
					helper.assertTrue(a.control().handbrake(), "frein à main serré par l'entrée numérotée du pilote distant");
				} finally {
					cleanup(helper, List.of(pilot), a, b);
				}
			})
			.thenSucceed();
	}

	/**
	 * Q4 : debout à bord d'un vaisseau, refus ; assis au poste d'un autre vaisseau, permis : le corps reste assis, l'entrée et la
	 * barre vont au drone (jamais au vaisseau du siège) ; la main rendue, il est toujours assis.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void bodyPlacementRules(GameTestHelper helper) {
		Probe walker = pilot(helper, GameType.SURVIVAL, "walker", true);
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Drone drone = slab(helper, walker);
		Drone carrier = slab(helper, ABOVE_CEILING, walker, storage -> { });
		PilotInput forward = new PilotInput(0, 0, 0.5F, 0, 0, 0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				ShipInteractGameTests.attach(helper, carrier.ship(), walker, Vec3.atBottomCenterOf(new BlockPos(1, 1, 4)), 0.0F, 0.0F);
				helper.assertTrue(!take(walker, drone), "debout à bord d'un vaisseau : refus");
				assertTold(helper, walker, refused(RemoteRules.Refusal.ATTACHED), "debout à bord");
				helper.assertValueEqual(carrier.ship().trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis au poste d'un autre vaisseau");
				helper.assertTrue(take(seated, drone), "assis ailleurs : prise en main");
				helper.assertTrue(seated.getVehicle() == carrier.ship(), "le corps reste assis");
				assertControls(helper, seated, drone);
				ShipServerHandlers.onPilotInput(seated, new PilotInputPayload(carrier.ship().getId(), forward, 0));
				helper.assertTrue(carrier.ship().control().inputAt(helper.getLevel().getGameTime()).isZero(), "le vaisseau du siège ne reçoit rien");
				ShipServerHandlers.onPilotInput(seated, new PilotInputPayload(drone.ship().getId(), forward, 0));
				helper.assertValueEqual(drone.ship().control().inputAt(helper.getLevel().getGameTime()).forward(), 0.5F, "le drone reçoit l'entrée");
				helper.assertTrue(release(seated), "main rendue");
				helper.assertTrue(seated.getVehicle() == carrier.ship(), "toujours assis");
				helper.assertTrue(drone.ship().control().inputAt(helper.getLevel().getGameTime()).isZero(), "entrée du drone remise à zéro");
				cleanup(helper, List.of(walker, seated), drone.ship(), carrier.ship());
			})
			.thenSucceed();
	}

	/**
	 * {@code remote.enabled = 0} : refus ; permis puis coupé pendant une session, elle finit au tick suivant ; la commande de test
	 * {@code /spacecraft remote take} et {@code release} trouvent la commande par sa case du monde.
	 */
	@GameTest(environment = REMOTE_OFF, maxTicks = 100)
	public void disabledServerRefusesAndEnds(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", true);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(!RemoteSettings.enabled(), "précondition : désactivée");
				helper.assertTrue(!take(pilot, drone), "désactivée : refus");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.DISABLED), "désactivée");
				RemoteSettings.ENABLED.set(1);
				BlockPos world = BlockPos.containing(drone.ship().getTransform().toWorld(Vec3.atCenterOf(drone.control())));
				RemoteServerHandlers.Target target = RemoteServerHandlers.targetAt(helper.getLevel(), world);
				helper.assertTrue(target != null && target.ship() == drone.ship() && target.local().equals(drone.control()),
					"commande trouvée par sa case du monde : " + target);
				helper.getLevel().getServer().getCommands().performPrefixedCommand(pilot.createCommandSourceStack(),
					"spacecraft remote take " + world.getX() + " " + world.getY() + " " + world.getZ());
				assertControls(helper, pilot, drone);
				helper.getLevel().getServer().getCommands().performPrefixedCommand(pilot.createCommandSourceStack(), "spacecraft remote release");
				assertReleased(helper, pilot, drone.ship());
				helper.assertTrue(take(pilot, drone), "permise : prise en main");
				pilot.clearMessages();
				RemoteSettings.ENABLED.set(0);
			})
			.thenExecuteAfter(1, () -> {
				try {
					assertTold(helper, pilot, ended(RemoteEnd.DISABLED), "coupée pendant la session");
					assertReleased(helper, pilot, drone.ship());
				} finally {
					RemoteSettings.ENABLED.reset();
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Revue du lot 2, B-1 : pas d'inventaire à distance -------------------------------------------------------------------

	/** Dalle de drone avec un petit conteneur de cargaison en {@link #CARGO}. */
	static final BlockPos CARGO = new BlockPos(0, 1, 4);

	/**
	 * Revue du lot 2 (B-1, comme Space Engineers et D13) : en session, le terminal du drone ouvre seulement l'écran de configuration
	 * générique d'un conteneur de sa construction (aucun emplacement), jamais son menu ; l'accès du terminal ne vaut pas pour le menu du
	 * conteneur. Le corps est loin (hors de portée d'interaction). Le même conteneur, ouvert par le terminal d'un joueur assis au poste
	 * du drone, reste accessible.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void remoteTerminalOpensNoInventory(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "remote", false);
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Drone drone = slab(helper, DRONE_ORIGIN, pilot, storage -> storage.setBlockState(CARGO, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState()));
		ShipEntity ship = drone.ship();
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, CARGO, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(Items.DIAMOND, 3));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				pilot.snapTo(pilot.getX() + 20.0, pilot.getY(), pilot.getZ(), 0.0F, 0.0F);
				helper.assertTrue(!cargo.stillValid(pilot), "précondition : corps hors de portée du conteneur");
				helper.assertTrue(take(pilot, drone), "prise en main");
				helper.assertTrue(TerminalService.open(pilot, ToolTarget.NONE) && pilot.containerMenu instanceof GridTerminalMenu,
					"terminal du drone ouvert en session");
				TerminalService.Outcome outcome = TerminalService.onEdit(pilot, new TerminalEditPayload(pilot.containerMenu.containerId, cargo.blockId(),
					TerminalEditPayload.OPEN_SCREEN, ""));
				helper.assertValueEqual(outcome, TerminalService.Outcome.CHANGED, "« Configurer… » : écran générique ouvert");
				helper.assertTrue(pilot.containerMenu.getClass() == BlockConfigMenu.class && pilot.containerMenu.slots.isEmpty(),
					"à distance : écran générique sans emplacement, pas le menu du conteneur (" + pilot.containerMenu.getClass().getSimpleName() + ")");
				helper.assertTrue(pilot.containerMenu.stillValid(pilot), "écran générique valide à distance");
				helper.assertTrue(!cargo.stillValid(pilot), "l'accès du terminal distant ne vaut pas pour le menu du conteneur");
				pilot.closeContainer();
				helper.assertTrue(release(pilot), "main rendue");
				helper.assertValueEqual(ship.trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis au poste du drone");
				helper.assertTrue(TerminalService.open(seated, ToolTarget.NONE) && seated.containerMenu instanceof GridTerminalMenu,
					"terminal du poste ouvert");
				outcome = TerminalService.onEdit(seated, new TerminalEditPayload(seated.containerMenu.containerId, cargo.blockId(),
					TerminalEditPayload.OPEN_SCREEN, ""));
				helper.assertValueEqual(outcome, TerminalService.Outcome.CHANGED, "assis : menu du conteneur ouvert");
				helper.assertTrue(!(seated.containerMenu instanceof BlockConfigMenu) && !seated.containerMenu.slots.isEmpty(),
					"assis sur place : le menu du conteneur (" + seated.containerMenu.getClass().getSimpleName() + ")");
				helper.assertTrue(seated.containerMenu.stillValid(seated) && cargo.stillValid(seated), "conteneur accessible assis sur place");
				seated.closeContainer();
				cleanup(helper, List.of(pilot, seated), ship);
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 3, M-e : en session, le terminal d'une cible visée par le corps ne s'ouvre pas, ni celui d'une grille du monde
	 * (batterie au pied du corps), ni celui d'un vaisseau à portée de main (le drone lui-même) ; la main rendue, les deux s'ouvrent.
	 * Débit des ouvertures remis à zéro avant chacune : seul le refus de la session est mesuré.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void bodyOpensNoTerminalDuringSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "noterm", false);
		Drone drone = slab(helper, pilot);
		BlockPos batteryPos = FEET.east();
		Footprints.place(helper, ModBlocks.BATTERY, batteryPos, ShapeOrientation.NORTH_UP);
		BlockPos world = helper.absolutePos(batteryPos);
		BlockPos local = new BlockPos(2, 0, 4);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					ShipEntity ship = drone.ship();
					ToolTarget aimedWorld = new ToolTarget.World(world, Direction.UP, Vec3.atCenterOf(world));
					ToolTarget aimedShip = new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.UP, Vec3.atCenterOf(local));
					helper.assertTrue(ship.isWithinInteractionRange(pilot, local, 1.0), "précondition : le drone à portée de main du corps");
					helper.assertTrue(take(pilot, drone), "prise en main");
					RateLimits.forget(pilot);
					helper.assertTrue(!TerminalService.open(pilot, aimedWorld) && !(pilot.containerMenu instanceof GridTerminalMenu),
						"terminal d'une grille du monde ouvert par le corps en session");
					RateLimits.forget(pilot);
					helper.assertTrue(!TerminalService.open(pilot, aimedShip) && !(pilot.containerMenu instanceof GridTerminalMenu),
						"terminal d'un vaisseau ouvert par le corps en session");
					helper.assertTrue(release(pilot), "main rendue");
					RateLimits.forget(pilot);
					helper.assertTrue(TerminalService.open(pilot, aimedWorld), "hors session : terminal de la grille du monde");
					pilot.closeContainer();
					RateLimits.forget(pilot);
					helper.assertTrue(TerminalService.open(pilot, aimedShip), "hors session : terminal du vaisseau");
					pilot.closeContainer();
				} finally {
					cleanup(helper, List.of(pilot), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Revue du lot 2 (B-1) : un écran ouvert par le corps (ici un conteneur du monde) est fermé à la prise en main. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void takeClosesTheBodyScreen(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		BlockPos chest = new BlockPos(2, 1, 7);
		helper.setBlock(chest, Blocks.CHEST);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				pilot.openMenu(helper.getBlockState(chest).getMenuProvider(helper.getLevel(), helper.absolutePos(chest)));
				helper.assertTrue(pilot.containerMenu != pilot.inventoryMenu, "coffre ouvert par le corps");
				helper.assertTrue(take(pilot, drone), "prise en main");
				helper.assertTrue(pilot.containerMenu == pilot.inventoryMenu, "écran du corps fermé à la prise en main");
				cleanup(helper, List.of(pilot), drone.ship());
				helper.setBlock(chest, Blocks.AIR);
			})
			.thenSucceed();
	}

	// --- Revue du lot 2, I-1 : le corps ne bouge ni n'agit pendant la session ------------------------------------------------

	/** Fin « corps à bord d'un vaisseau » (revue du lot 2, I-1). */
	static final String END_ATTACHED = "message.spacecraft.remote.end.attached";
	/** Fin « monture quittée ou prise » (revue du lot 2, I-1). */
	static final String END_MOUNT_CHANGED = "message.spacecraft.remote.end.mount_changed";

	/** Revue du lot 2 (I-1, Q4) : pris en main à pied, puis attaché à la coque d'un vaisseau (marche à bord) : fin au tick même. */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void attachedBodyEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", true);
		Drone drone = slab(helper, pilot);
		Drone carrier = slab(helper, ABOVE_CEILING, pilot, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main à pied");
				pilot.clearMessages();
				ShipInteractGameTests.attach(helper, carrier.ship(), pilot, Vec3.atBottomCenterOf(new BlockPos(1, 1, 4)), 0.0F, 0.0F);
			})
			.thenExecuteAfter(1, () -> {
				assertTold(helper, pilot, END_ATTACHED, "attaché à une coque");
				assertReleased(helper, pilot, drone.ship());
				cleanup(helper, List.of(pilot), drone.ship(), carrier.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 2 (I-1) : assis au poste d'un autre vaisseau, le joueur descend (Maj) : fin aussitôt, avant même la fin du tick ;
	 * pris en main à pied, il s'assoit au poste d'un vaisseau : fin au tick même.
	 */
	@GameTest(environment = REMOTE, maxTicks = 120)
	public void mountChangeEndsSession(GameTestHelper helper) {
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Probe walker = pilot(helper, GameType.SURVIVAL, "walker", true);
		Drone drone = slab(helper, seated);
		Drone carrier = slab(helper, ABOVE_CEILING, seated, storage -> { });
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertValueEqual(carrier.ship().trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis au poste d'un autre vaisseau");
				helper.assertTrue(take(seated, drone), "prise en main assis");
				seated.clearMessages();
				seated.stopRiding();
				assertTold(helper, seated, END_MOUNT_CHANGED, "descendu de son poste");
				assertReleased(helper, seated, drone.ship());
				helper.assertTrue(take(walker, drone), "prise en main à pied");
				walker.clearMessages();
				helper.assertValueEqual(carrier.ship().trySeat(walker, SEAT), InteractionResult.SUCCESS, "assis au poste pendant la session");
			})
			.thenExecuteAfter(1, () -> {
				assertTold(helper, walker, END_MOUNT_CHANGED, "assis pendant la session");
				assertReleased(helper, walker, drone.ship());
				cleanup(helper, List.of(seated, walker), drone.ship(), carrier.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 2 (I-1) : en session, les actions du corps sont refusées côté serveur, sans fin de session (défense contre un client
	 * modifié) : frapper ou casser un bloc, attaquer une entité, utiliser un objet, un bloc, une entité (rappels de Fabric), casse vanilla
	 * ({@code ServerPlayerGameMode#destroyBlock}), casse d'un bloc de vaisseau ({@code ShipInteractPayload}). La main rendue, tout repasse.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void bodyActionsRefusedDuringSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.CREATIVE, "remote", false);
		Probe target = pilot(helper, GameType.SURVIVAL, "target", false);
		Drone drone = slab(helper, pilot);
		BlockPos stone = new BlockPos(3, 1, 7);
		BlockPos hull = new BlockPos(0, 0, 4);
		helper.setBlock(stone, Blocks.STONE);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				ServerLevel level = helper.getLevel();
				BlockPos at = helper.absolutePos(stone);
				BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false);
				EntityHitResult onTarget = new EntityHitResult(target);
				helper.assertTrue(take(pilot, drone), "prise en main");
				helper.assertTrue(AttackBlockCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, at, Direction.UP)
					instanceof InteractionResult.Fail, "frapper un bloc : refusé");
				helper.assertTrue(AttackEntityCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, target, onTarget)
					instanceof InteractionResult.Fail, "attaquer une entité : refusé");
				helper.assertTrue(UseItemCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND) instanceof InteractionResult.Fail,
					"utiliser un objet : refusé");
				helper.assertTrue(UseBlockCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, hit) instanceof InteractionResult.Fail,
					"utiliser un bloc : refusé");
				helper.assertTrue(UseEntityCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, target, onTarget)
					instanceof InteractionResult.Fail, "utiliser une entité : refusé");
				helper.assertTrue(!pilot.gameMode.destroyBlock(at) && level.getBlockState(at).is(Blocks.STONE), "casse vanilla : refusée");
				ShipInteractionService.handle(pilot, ShipInteractGameTests.action(drone.ship(), hull, Direction.UP, ShipInteractPayload.Action.START_BREAK));
				helper.assertTrue(!drone.ship().getBlockState(hull).isAir(), "casse d'un bloc de vaisseau : refusée");
				helper.assertTrue(RemoteSessions.isPilotOf(pilot, drone.ship()), "actions refusées, la session continue");
				helper.assertTrue(release(pilot), "main rendue");
				helper.assertTrue(!(AttackBlockCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, at, Direction.UP)
					instanceof InteractionResult.Fail), "sans session : frapper un bloc passe");
				helper.assertTrue(!(UseBlockCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND, hit) instanceof InteractionResult.Fail),
					"sans session : utiliser un bloc passe");
				helper.assertTrue(!(UseItemCallback.EVENT.invoker().interact(pilot, level, InteractionHand.MAIN_HAND) instanceof InteractionResult.Fail),
					"sans session : utiliser un objet passe");
				helper.assertTrue(pilot.gameMode.destroyBlock(at) && level.getBlockState(at).isAir(), "sans session : casse vanilla");
				ShipInteractionService.handle(pilot, ShipInteractGameTests.action(drone.ship(), hull, Direction.UP, ShipInteractPayload.Action.START_BREAK));
				helper.assertTrue(drone.ship().getBlockState(hull).isAir(), "sans session : casse d'un bloc de vaisseau");
				cleanup(helper, List.of(pilot, target), drone.ship());
			})
			.thenSucceed();
	}

	// --- Revue du lot 2, I-2 : refus sans sonde des vaisseaux d'autrui -------------------------------------------------------

	/** Refus générique d'avant les droits : drone introuvable, ou pas le droit de le commander (revue du lot 2, I-2). */
	static final String REFUSED_UNAVAILABLE = "message.spacecraft.remote.refused.unavailable";

	/** Arguments du dernier message de clé {@code key} dit dans le chat, ou null s'il n'y en a pas. */
	static Object @Nullable [] chatArgs(Probe player, String key) {
		Object[] found = null;
		for (Component message : player.messages) {
			if (message.getContents() instanceof TranslatableContents contents && contents.getKey().equals(key)) {
				found = contents.getArgs();
			}
		}
		return found;
	}

	/**
	 * Revue du lot 2 (I-2, comme la sonde corrigée du terminal, audit 1.B2) : un étranger (protection active) n'apprend rien de l'état
	 * d'un drone d'autrui ni de son nom : commande éteinte, sans énergie ou hors de portée, drone sans propriétaire, identifiant
	 * inconnu, tout donne le même refus générique, sans le nom du vaisseau. Le propriétaire, lui, lit l'état de sa commande et le
	 * nom de son drone.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void refusalsRevealNothingBeforeRights(GameTestHelper helper) {
		Probe owner = pilot(helper, GameType.SURVIVAL, "owner", false);
		Probe stranger = pilot(helper, GameType.SURVIVAL, "stranger", false);
		Drone drone = slab(helper, owner);
		Drone ownerless = slab(helper, ABOVE_CEILING, null, storage -> { });
		drone.ship().setCustomName(Component.literal("Secret-7"));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper) && ownerless.ready(helper), "drones prêts"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "précondition : protection active");
				drone.remote(helper).setEnabled(false);
				helper.assertTrue(!take(stranger, drone), "étranger, commande éteinte : refus");
				helper.assertTrue(!stranger.told(refused(RemoteRules.Refusal.CONTROL_OFF)), "l'étranger n'apprend pas que la commande est éteinte");
				Object[] args = chatArgs(stranger, REFUSED_UNAVAILABLE);
				helper.assertTrue(args != null && args.length == 0, "refus générique, sans le nom du vaisseau : " + stranger.messages);
				stranger.clearMessages();
				helper.assertTrue(!take(stranger, ownerless), "étranger, drone sans propriétaire : refus");
				helper.assertTrue(chatArgs(stranger, REFUSED_UNAVAILABLE) != null, "même refus générique : " + stranger.messages);
				stranger.clearMessages();
				helper.assertTrue(!RemoteServerHandlers.onRequest(stranger, RemoteRequestPayload.take(Integer.MAX_VALUE - 7, CONTROL)), "identifiant inconnu");
				helper.assertTrue(chatArgs(stranger, REFUSED_UNAVAILABLE) != null, "même refus générique : " + stranger.messages);
				stranger.clearMessages();
				helper.assertTrue(!take(owner, drone), "propriétaire, commande éteinte : refus");
				Object[] named = chatArgs(owner, refused(RemoteRules.Refusal.CONTROL_OFF));
				helper.assertTrue(named != null && named.length == 1 && named[0] instanceof Component name && name.getString().equals("Secret-7"),
					"le propriétaire lit l'état de sa commande et le nom de son drone : " + owner.messages);
				cleanup(helper, List.of(owner, stranger), drone.ship(), ownerless.ship());
			})
			.thenSucceed();
	}

	// --- Revue du lot 2, M-1 et M-2 : effets de la prise en main --------------------------------------------------------------

	/**
	 * Revue du lot 2 (M-1) : corps en l'air, l'état « en l'air » et le compteur de vol vanilla ne sont pas remis à zéro par la prise en
	 * main : une boucle prise en main, main rendue n'évite pas l'éjection. Au sol, ils le sont.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void takeDoesNotResetFlyingTicksInTheAir(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		ServerGamePacketListenerImplAccessor anticheat = (ServerGamePacketListenerImplAccessor) pilot.connection;
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				pilot.setOnGround(false);
				anticheat.spacecraft$setClientFloating(true);
				anticheat.spacecraft$setAboveGroundTicks(50);
				for (int i = 0; i < 3; i++) {
					helper.assertTrue(take(pilot, drone), "prise en main " + i);
					helper.assertTrue(release(pilot), "main rendue " + i);
				}
				helper.assertTrue(anticheat.spacecraft$isClientFloating() && anticheat.spacecraft$aboveGroundTicks() == 50,
					"en l'air : compteur de vol gardé (" + anticheat.spacecraft$aboveGroundTicks() + ")");
				pilot.setOnGround(true);
				helper.assertTrue(take(pilot, drone), "prise en main au sol");
				helper.assertTrue(!anticheat.spacecraft$isClientFloating() && anticheat.spacecraft$aboveGroundTicks() == 0,
					"au sol : état « en l'air » oublié");
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 2 (M-2) : assis aux commandes d'un autre vaisseau, gâchette tenue et poussée vers l'avant : la prise en main remet
	 * aussitôt à zéro l'entrée de ce vaisseau (gâchette comprise).
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void takeClearsTheSeatShipInput(GameTestHelper helper) {
		Probe seated = pilot(helper, GameType.SURVIVAL, "seated", true);
		Drone drone = slab(helper, seated);
		Drone carrier = slab(helper, ABOVE_CEILING, seated, storage -> { });
		PilotInput forward = new PilotInput(0, 0, 0.5F, 0, 0, 0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				ShipEntity seatShip = carrier.ship();
				long now = helper.getLevel().getGameTime();
				helper.assertValueEqual(seatShip.trySeat(seated, SEAT), InteractionResult.SUCCESS, "assis aux commandes d'un autre vaisseau");
				ShipServerHandlers.onPilotInput(seated, new PilotInputPayload(seatShip.getId(), forward, PilotInputPayload.FLAG_FIRE));
				helper.assertTrue(seatShip.control().inputAt(now).forward() == 0.5F && seatShip.control().fireHeldAt(now),
					"précondition : poussée et gâchette tenues");
				helper.assertTrue(take(seated, drone), "prise en main assis");
				helper.assertTrue(seatShip.control().inputAt(now).isZero() && !seatShip.control().fireHeldAt(now),
					"entrée et gâchette du vaisseau du siège remises à zéro");
				cleanup(helper, List.of(seated), drone.ship(), seatShip);
			})
			.thenSucceed();
	}

	// --- Revue du lot 2, M-8 : trous des tests --------------------------------------------------------------------------------

	/**
	 * Revue du lot 2 (M-8, D4) : aucune antenne ne sert de relais. Antenne du drone éteinte, celle du vaisseau du joueur et celle d'un
	 * tiers, actives, couvrent le corps : refus (portée) ; en session, l'antenne du drone coupée, fin « plus de signal » malgré elles.
	 */
	@GameTest(environment = REMOTE, maxTicks = 150)
	public void foreignAntennaDoesNotRelay(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Probe third = pilot(helper, GameType.SURVIVAL, "third", false);
		Drone drone = slab(helper, pilot);
		Drone own = slab(helper, ABOVE_CEILING, pilot, storage -> { });
		Drone foreign = slab(helper, ABOVE_CEILING.offset(0, 4, 0), third, storage -> { });
		drone.transmitter(helper).setEnabled(false);
		long[] off = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).isPowered() && !drone.transmitter(helper).isActive()
				&& own.transmitter(helper).isActive() && foreign.transmitter(helper).isActive(), "antennes du joueur et du tiers actives"))
			.thenExecute(() -> {
				helper.assertTrue(!take(pilot, drone), "antenne du drone éteinte : refus malgré les autres");
				assertTold(helper, pilot, refused(RemoteRules.Refusal.OUT_OF_RANGE), "pas de relais");
				drone.transmitter(helper).setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "antenne du drone active"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				drone.transmitter(helper).setEnabled(false);
				off[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(pilot), "session encore ouverte"))
			.thenExecute(() -> {
				helper.assertTrue(helper.getLevel().getGameTime() - off[0] <= RemoteRules.CHECK_INTERVAL_TICKS + 2, "fin au contrôle suivant");
				assertTold(helper, pilot, ended(RemoteEnd.SIGNAL_LOST), "antennes d'autres constructions ignorées");
				cleanup(helper, List.of(pilot, third), drone.ship(), own.ship(), foreign.ship());
			})
			.thenSucceed();
	}

	/** Revue du lot 2 (M-8) : drone retiré du monde ({@code discard}) en pleine session : fin « drone perdu » aussitôt. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void discardedDroneEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				drone.ship().discard();
				assertTold(helper, pilot, ended(RemoteEnd.DRONE_LOST), "drone retiré");
				helper.assertTrue(!RemoteSessions.hasSession(pilot), "session terminée");
				cleanup(helper, List.of(pilot));
			})
			.thenSucceed();
	}

	/** Revue du lot 2 (M-8) : drone désassemblé en pleine session : fin « drone perdu » aussitôt ; ses blocs reviennent au monde. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void disassembledDroneEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", true);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper) && drone.ship().getVelocity().length() < 1.0e-3, "drone prêt, au repos"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(take(pilot, drone), "prise en main");
					pilot.clearMessages();
					ShipOperationResult result = ShipDisassembler.disassemble(drone.ship());
					helper.assertTrue(result.success(), "désassemblage : " + result.message().getString());
					assertTold(helper, pilot, ended(RemoteEnd.DRONE_LOST), "drone désassemblé");
					helper.assertTrue(!RemoteSessions.hasSession(pilot) && drone.ship().isRemoved(), "session terminée, drone retiré");
				} finally {
					cleanup(helper, List.of(pilot), drone.ship());
					for (BlockPos pos : BlockPos.betweenClosed(DRONE_ORIGIN.offset(-1, -1, -1), DRONE_ORIGIN.offset(5, 3, 5))) {
						helper.setBlock(pos, Blocks.AIR);
					}
				}
			})
			.thenSucceed();
	}

	/** Revue du lot 2 (M-8) : passage en spectateur pendant la session : fin « spectateur » au tick même. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void spectatorEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(take(pilot, drone), "prise en main");
				pilot.clearMessages();
				pilot.switchMode(GameType.SPECTATOR);
			})
			.thenExecuteAfter(1, () -> {
				assertTold(helper, pilot, ended(RemoteEnd.SPECTATOR), "spectateur");
				assertReleased(helper, pilot, drone.ship());
				pilot.switchMode(GameType.SURVIVAL);
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 2 (M-8) : un membre de l'équipe du propriétaire (équipage, protection active) prend la main ; retiré de l'équipe,
	 * sa session finit (droits) au plus tard au contrôle suivant.
	 */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void crewLossEndsSession(GameTestHelper helper) {
		Probe owner = pilot(helper, GameType.SURVIVAL, "owner", false);
		Probe crew = pilot(helper, GameType.SURVIVAL, "crew", false);
		Drone drone = slab(helper, owner);
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam team = scoreboard.addPlayerTeam("remote-crew-" + Integer.toHexString(System.identityHashCode(drone)));
		scoreboard.addPlayerToTeam(owner.getScoreboardName(), team);
		scoreboard.addPlayerToTeam(crew.getScoreboardName(), team);
		long[] lost = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				helper.assertTrue(ShipOwnership.protectionActive(helper.getLevel().getServer()), "précondition : protection active");
				helper.assertTrue(take(crew, drone), "équipage : prise en main");
				crew.clearMessages();
				scoreboard.removePlayerFromTeam(crew.getScoreboardName(), team);
				lost[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!RemoteSessions.hasSession(crew), "session encore ouverte"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(helper.getLevel().getGameTime() - lost[0] <= RemoteRules.CHECK_INTERVAL_TICKS + 2, "fin au plus tard au contrôle");
					assertTold(helper, crew, ended(RemoteEnd.RIGHTS_LOST), "hors de l'équipage");
					assertReleased(helper, crew, drone.ship());
				} finally {
					scoreboard.removePlayerTeam(team);
					cleanup(helper, List.of(owner, crew), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Bloc de fusion du drone, à l'ouest de la dalle (revue du lot 2, M-8). */
	static final BlockPos DRONE_MERGE = new BlockPos(-1, 0, 2);
	/** Bloc de fusion du vaisseau qui absorbe le drone, à l'est de son plateau. */
	static final BlockPos SURVIVOR_MERGE = new BlockPos(4, 0, 1);

	/** Revue du lot 2 (M-8) : drone fusionné dans un autre vaisseau (absorbé) : fin « drone perdu » ; le vaisseau fusionné n'est pas commandé. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void mergedDroneEndsSession(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, DRONE_ORIGIN, pilot, storage ->
			storage.setBlockState(DRONE_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST)));
		ShipBlockStorage plate = new ShipBlockStorage();
		TopologyTests.box(plate, BlockPos.ZERO, new BlockPos(3, 0, 2), TopologyTests.armor());
		plate.setBlockState(SURVIVOR_MERGE, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		ShipEntity survivor = TopologyTests.spawn(helper, plate, ABOVE_CEILING);
		survivor.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(take(pilot, drone), "prise en main");
					pilot.clearMessages();
					ShipMergeGameTests.align(survivor, SURVIVOR_MERGE, Direction.EAST, drone.ship(), DRONE_MERGE, AxisRotation.IDENTITY, new Vector3d(), 0.0);
					helper.assertValueEqual(MergeService.merge(survivor, SURVIVOR_MERGE, drone.ship(), DRONE_MERGE), MergeService.Result.MERGED, "fusion");
					helper.assertTrue(drone.ship().isRemoved() && !survivor.isRemoved(), "drone absorbé");
					assertTold(helper, pilot, ended(RemoteEnd.DRONE_LOST), "drone fusionné");
					helper.assertTrue(!RemoteSessions.hasSession(pilot) && !RemoteSessions.isControlled(survivor) && survivor.seats().remoteId() == -1,
						"session terminée ; le vaisseau fusionné n'est pas commandé");
				} finally {
					cleanup(helper, List.of(pilot), drone.ship(), survivor);
				}
			})
			.thenSucceed();
	}

	/** Revue du lot 2 (M-8) : {@code /spacecraft remote} est réservée aux opérateurs. */
	@GameTest(environment = REMOTE, maxTicks = 100)
	public void remoteCommandNeedsOperator(GameTestHelper helper) {
		Probe pilot = pilot(helper, GameType.SURVIVAL, "remote", false);
		Drone drone = slab(helper, pilot);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				BlockPos world = BlockPos.containing(drone.ship().getTransform().toWorld(Vec3.atCenterOf(drone.control())));
				helper.getLevel().getServer().getCommands().performPrefixedCommand(pilot.createCommandSourceStack(),
					"spacecraft remote take " + world.getX() + " " + world.getY() + " " + world.getZ());
				helper.assertTrue(!RemoteSessions.hasSession(pilot) && !RemoteSessions.isControlled(drone.ship()), "non-opérateur : aucune session");
				helper.assertTrue(take(pilot, drone), "le paquet, lui, reste permis au propriétaire");
				cleanup(helper, List.of(pilot), drone.ship());
			})
			.thenSucceed();
	}
}
