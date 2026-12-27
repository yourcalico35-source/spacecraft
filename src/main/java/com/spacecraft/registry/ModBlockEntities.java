package com.spacecraft.registry;

import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.blockentity.TestFootprintBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.content.blockentity.life.AirVentBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.power.HydrogenEngineBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.content.blockentity.ship.MergeBlockEntity;
import com.spacecraft.content.blockentity.ship.PassengerSeatBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.forcefield.ForceFieldFrameBlockEntity;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.screen.TextScreenBlockEntity;
import com.spacecraft.shield.ShieldGeneratorBlockEntity;
import com.spacecraft.tools.ShipToolBlockEntity;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * Types de block entities (après {@link ModBlocks}, dont ils référencent les blocs). Un ancien bloc d'une case et son successeur
 * ({@code BlockSuccessors}) partagent le même type : terminal, actions, groupes et programmes valent pour les deux.
 */
public final class ModBlockEntities {
	public static final BlockEntityType<MachineBlockEntity> SURVIVAL_KIT = register("survival_kit",
		(pos, state) -> new MachineBlockEntity(MachineKind.SURVIVAL_KIT, pos, state), ModBlocks.SURVIVAL_KIT);
	public static final BlockEntityType<MachineBlockEntity> REFINERY = register("refinery",
		(pos, state) -> new MachineBlockEntity(MachineKind.REFINERY, pos, state), ModBlocks.REFINERY);
	public static final BlockEntityType<MachineBlockEntity> ASSEMBLER = register("assembler",
		(pos, state) -> new MachineBlockEntity(MachineKind.ASSEMBLER, pos, state), ModBlocks.ASSEMBLER);
	/** Commun aux batteries : capacité et puissances se déduisent du bloc. */
	public static final BlockEntityType<BatteryBlockEntity> BATTERY = register("battery", BatteryBlockEntity::new,
		ModBlocks.BATTERY, ModBlocks.ADVANCED_BATTERY);
	/** Commun aux panneaux solaires : la puissance crête se déduit du bloc. */
	public static final BlockEntityType<SolarPanelBlockEntity> SOLAR_PANEL = register("solar_panel", SolarPanelBlockEntity::new,
		ModBlocks.SOLAR_PANEL, ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1);
	/** Commun aux deux tailles : la capacité se déduit du bloc. */
	public static final BlockEntityType<CargoContainerBlockEntity> CARGO_CONTAINER = register("cargo_container",
		CargoContainerBlockEntity::new, ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.LARGE_CARGO_CONTAINER, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3);
	/** Trieur de convoyeurs : identifiant du type de bloc des programmes ({@code blocks("conveyor_sorter")}). */
	public static final BlockEntityType<ConveyorSorterBlockEntity> CONVEYOR_SORTER = register("conveyor_sorter",
		ConveyorSorterBlockEntity::new, ModBlocks.CONVEYOR_SORTER);
	/** Commun aux propulseurs : le type (atmosphérique, ionique, hydrogène) se déduit du bloc. */
	public static final BlockEntityType<ThrusterBlockEntity> THRUSTER = register("thruster", ThrusterBlockEntity::new,
		ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER, ModBlocks.LARGE_ION_THRUSTER,
		ModBlocks.HYDROGEN_THRUSTER, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	public static final BlockEntityType<GyroscopeBlockEntity> GYROSCOPE = register("gyroscope", GyroscopeBlockEntity::new, ModBlocks.GYROSCOPE);
	/** Pressurisation (P7). */
	public static final BlockEntityType<AirVentBlockEntity> AIR_VENT = register("air_vent", AirVentBlockEntity::new, ModBlocks.AIR_VENT);
	/** Commun aux portes coulissantes et aux portes de hangar (mêmes actions et propriétés logiques, P9). */
	public static final BlockEntityType<SlidingDoorBlockEntity> SLIDING_DOOR = register("sliding_door", SlidingDoorBlockEntity::new,
		ModBlocks.SLIDING_DOOR, ModBlocks.HANGAR_DOOR);
	/** Caisson de la porte de hangar (HANGAR_SHUTTER_DESIGN) : longueur, redstone, animation du rideau. */
	public static final BlockEntityType<HangarShutterBlockEntity> HANGAR_SHUTTER = register("hangar_shutter", HangarShutterBlockEntity::new,
		ModBlocks.HANGAR_SHUTTER);

	// Survie spatiale (P5).
	public static final BlockEntityType<MedicalRoomBlockEntity> MEDICAL_ROOM = register("medical_room", MedicalRoomBlockEntity::new,
		ModBlocks.MEDICAL_ROOM, ModBlocks.MEDICAL_ROOM_2X1X2);
	public static final BlockEntityType<GasGeneratorBlockEntity> OXYGEN_HYDROGEN_GENERATOR = register("oxygen_hydrogen_generator",
		GasGeneratorBlockEntity::new, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1);
	/** Commun aux deux réservoirs : le gaz et la capacité se déduisent du bloc. */
	public static final BlockEntityType<GasTankBlockEntity> GAS_TANK = register("gas_tank", GasTankBlockEntity::new,
		ModBlocks.OXYGEN_TANK, ModBlocks.OXYGEN_TANK_1X2X1, ModBlocks.HYDROGEN_TANK, ModBlocks.HYDROGEN_TANK_1X2X1);
	public static final BlockEntityType<HydrogenEngineBlockEntity> HYDROGEN_ENGINE = register("hydrogen_engine", HydrogenEngineBlockEntity::new,
		ModBlocks.HYDROGEN_ENGINE, ModBlocks.HYDROGEN_ENGINE_1X1X2);

	// Espace II (P6b).
	/** Commun aux deux réacteurs : sortie et emplacements se déduisent du bloc. */
	public static final BlockEntityType<ReactorBlockEntity> REACTOR = register("reactor", ReactorBlockEntity::new,
		ModBlocks.SMALL_REACTOR, ModBlocks.LARGE_REACTOR);
	public static final BlockEntityType<GravityGeneratorBlockEntity> GRAVITY_GENERATOR = register("gravity_generator",
		GravityGeneratorBlockEntity::new, ModBlocks.GRAVITY_GENERATOR);
	/** Commun à la balise et à l'antenne : le type d'émetteur se déduit du bloc. */
	public static final BlockEntityType<TransmitterBlockEntity> TRANSMITTER = register("transmitter", TransmitterBlockEntity::new,
		ModBlocks.BEACON, ModBlocks.BEACON_1X2X1, ModBlocks.ANTENNA, ModBlocks.ANTENNA_1X6X2);

	// Interactions entre grilles (P8, lot B).
	public static final BlockEntityType<ConnectorBlockEntity> CONNECTOR = register("connector", ConnectorBlockEntity::new, ModBlocks.CONNECTOR);
	public static final BlockEntityType<MergeBlockEntity> MERGE_BLOCK = register("merge_block", MergeBlockEntity::new, ModBlocks.MERGE_BLOCK);

	// Logique (P9, lot 2) : blocs logiques et poste de pilotage (barre d'outils).
	public static final BlockEntityType<TimerBlockEntity> TIMER = register("timer", TimerBlockEntity::new, ModBlocks.TIMER_BLOCK);
	public static final BlockEntityType<SensorBlockEntity> SENSOR = register("sensor", SensorBlockEntity::new, ModBlocks.SENSOR);
	public static final BlockEntityType<EventControllerBlockEntity> EVENT_CONTROLLER = register("event_controller",
		EventControllerBlockEntity::new, ModBlocks.EVENT_CONTROLLER);
	public static final BlockEntityType<ButtonPanelBlockEntity> BUTTON_PANEL = register("button_panel", ButtonPanelBlockEntity::new,
		ModBlocks.BUTTON_PANEL);
	public static final BlockEntityType<InteriorLightBlockEntity> INTERIOR_LIGHT = register("interior_light", InteriorLightBlockEntity::new,
		ModBlocks.INTERIOR_LIGHT);
	/** Commun aux sièges de commande : poste de pilotage et siège de pilotage (même barre d'outils). */
	public static final BlockEntityType<CockpitBlockEntity> COCKPIT = register("cockpit", CockpitBlockEntity::new, ModBlocks.COCKPIT,
		ModBlocks.PILOT_SEAT);
	/** Commun au siège passager et à la cabine passager : ni barre d'outils ni équipement, donc pas une {@link CockpitBlockEntity}. */
	public static final BlockEntityType<PassengerSeatBlockEntity> PASSENGER_SEAT = register("passenger_seat", PassengerSeatBlockEntity::new,
		ModBlocks.PASSENGER_SEAT, ModBlocks.PASSENGER_CABIN);
	// Outils de vaisseau (P9, lot 3).
	/** Commun aux trois outils : le type (foreuse, soudeuse, meuleuse) se déduit du bloc. */
	public static final BlockEntityType<ShipToolBlockEntity> SHIP_TOOL = register("ship_tool", ShipToolBlockEntity::new,
		ModBlocks.SHIP_DRILL, ModBlocks.SHIP_DRILL_1X1X3, ModBlocks.SHIP_WELDER, ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_GRINDER,
		ModBlocks.SHIP_GRINDER_1X1X2);
	// Projecteur de plans (P9, lot 5).
	public static final BlockEntityType<ProjectorBlockEntity> PROJECTOR = register("projector", ProjectorBlockEntity::new, ModBlocks.PROJECTOR);
	// Armes (P9, lot 4).
	/** Commun aux armes fixes : le type (gatling, lance-missiles) se déduit du bloc. */
	public static final BlockEntityType<WeaponBlockEntity> WEAPON = register("weapon", WeaponBlockEntity::new, ModBlocks.GATLING_GUN,
		ModBlocks.MISSILE_LAUNCHER, ModBlocks.MISSILE_LAUNCHER_1X1X2);
	public static final BlockEntityType<TurretBlockEntity> TURRET = register("turret", TurretBlockEntity::new,
		ModBlocks.GATLING_TURRET, ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET, ModBlocks.MISSILE_TURRET_3X3X3);

	// Sous-grilles mécaniques (P9, lot 1) : une block entity commune aux trois bases (la nature se déduit du bloc).
	public static final BlockEntityType<JointBaseBlockEntity> JOINT_BASE = register("joint_base", JointBaseBlockEntity::new,
		ModBlocks.ROTOR, ModBlocks.HINGE, ModBlocks.PISTON, ModBlocks.PISTON_1X1X2);

	// Roues (WHEELS_DESIGN, lot R1) : une block entity commune aux trois tailles (la taille se déduit du bloc).
	public static final BlockEntityType<WheelSuspensionBlockEntity> WHEEL_SUSPENSION = register("wheel_suspension",
		WheelSuspensionBlockEntity::new, ModBlocks.WHEEL_SUSPENSION_1X1, ModBlocks.WHEEL_SUSPENSION_2X2, ModBlocks.WHEEL_SUSPENSION_3X3);

	// Bloc programmable (P9, lot 6).
	public static final BlockEntityType<ProgrammableBlockEntity> PROGRAMMABLE_BLOCK = register("programmable_block", ProgrammableBlockEntity::new,
		ModBlocks.PROGRAMMABLE_BLOCK);
	/** Commun aux trois écrans : la taille se déduit du bloc, et {@code blocks("screen")} les trouve tous. */
	public static final BlockEntityType<TextScreenBlockEntity> SCREEN = register("screen", TextScreenBlockEntity::new, ModBlocks.SCREEN_1X1,
		ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2);

	// Commande à distance et caméra (REMOTE_CONTROL_DESIGN, lot 1). La commande est un poste de pilotage (sous-classe de
	// CockpitBlockEntity), d'un type à elle : elle garde la marche/arrêt que le type COCKPIT n'a pas.
	public static final BlockEntityType<RemoteControlBlockEntity> REMOTE_CONTROL = register("remote_control", RemoteControlBlockEntity::new,
		ModBlocks.REMOTE_CONTROL);
	public static final BlockEntityType<CameraBlockEntity> CAMERA = register("camera", CameraBlockEntity::new, ModBlocks.CAMERA);

	// Bouclier et champ de force (SHIELD_FIELD_DESIGN).
	public static final BlockEntityType<ShieldGeneratorBlockEntity> SHIELD_GENERATOR = register("shield_generator",
		ShieldGeneratorBlockEntity::new, ModBlocks.SHIELD_GENERATOR);
	public static final BlockEntityType<ForceFieldFrameBlockEntity> FORCE_FIELD_FRAME = register("force_field_frame",
		ForceFieldFrameBlockEntity::new, ModBlocks.FORCE_FIELD_FRAME);

	private ModBlockEntities() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}

	/** Bloc de test des blocs de plusieurs cases (MULTICELL_DESIGN, étape 5) : conteneur de sa case principale. */
	public static final BlockEntityType<TestFootprintBlockEntity> TEST_FOOTPRINT = register("test_footprint", TestFootprintBlockEntity::new,
		ModBlocks.TEST_FOOTPRINT);

	private static <T extends BlockEntity> BlockEntityType<T> register(String name, FabricBlockEntityTypeBuilder.Factory<T> factory, Block... blocks) {
		return Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, SpaceCraft.id(name), FabricBlockEntityTypeBuilder.create(factory, blocks).build());
	}
}
