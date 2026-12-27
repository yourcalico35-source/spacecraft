package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.combat.LargeWeaponBlock;
import com.spacecraft.combat.TurretBlock;
import com.spacecraft.combat.WeaponBlock;
import com.spacecraft.combat.WeaponKind;
import com.spacecraft.content.block.ArmorBlock;
import com.spacecraft.content.block.ArmorSlopeBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.WindowShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.WindowBlock;
import com.spacecraft.content.block.comms.LargeTransmitterBlock;
import com.spacecraft.content.block.comms.TransmitterBlock;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.life.AirVentBlock;
import com.spacecraft.content.block.life.GasGeneratorBlock;
import com.spacecraft.content.block.life.GasTankBlock;
import com.spacecraft.content.block.life.GravityGeneratorBlock;
import com.spacecraft.content.block.life.LargeGasGeneratorBlock;
import com.spacecraft.content.block.life.LargeGasTankBlock;
import com.spacecraft.content.block.life.LargeMedicalRoomBlock;
import com.spacecraft.content.block.life.MedicalRoomBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.block.logic.CameraBlock;
import com.spacecraft.content.block.logic.EventControllerBlock;
import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.block.logistics.CargoContainerBlock;
import com.spacecraft.content.block.logistics.ConveyorJunctionBlock;
import com.spacecraft.content.block.logistics.ConveyorSorterBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.logistics.LargeCargoContainerBlock;
import com.spacecraft.content.block.machine.MultiCellMachineBlock;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.mech.JointBaseBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.block.mech.LargePistonBlock;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.block.multicell.TestFootprintBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.HydrogenEngineBlock;
import com.spacecraft.content.block.power.LargeHydrogenEngineBlock;
import com.spacecraft.content.block.power.LargeSolarPanelBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.content.block.ship.AtmosphericThrusterBlock;
import com.spacecraft.content.block.ship.CockpitBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.block.ship.GyroscopeBlock;
import com.spacecraft.content.block.ship.HydrogenThrusterBlock;
import com.spacecraft.content.block.ship.IonThrusterBlock;
import com.spacecraft.content.block.ship.LargeAtmosphericThrusterBlock;
import com.spacecraft.content.block.ship.LargeHydrogenThrusterBlock;
import com.spacecraft.content.block.ship.LargeIonThrusterBlock;
import com.spacecraft.content.block.ship.LandingGearBlock;
import com.spacecraft.content.block.ship.LargeLandingGearBlock;
import com.spacecraft.content.block.ship.MagneticPlateBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.content.block.ship.PassengerCabinBlock;
import com.spacecraft.content.block.ship.PassengerSeatBlock;
import com.spacecraft.content.block.ship.PilotSeatBlock;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.item.SuccessorBlockItem;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.LargeBlockDefinitions;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlock;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.logic.screen.ScreenSize;
import com.spacecraft.shield.ShieldGeneratorBlock;
import com.spacecraft.tools.LargeShipToolBlock;
import com.spacecraft.tools.ShipToolBlock;
import com.spacecraft.tools.ShipToolKind;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DropExperienceBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;

/**
 * Blocs du mod ; chaque bloc reçoit son BlockItem. Les blocs de grille (armures, fenêtre, machines,
 * énergie, logistique) sont immobiles face aux pistons ({@link PushReaction#BLOCK}) : un piston ne
 * peut pas faire varier une grille en boucle, ni déplacer un convoyeur sans sa grille.
 *
 * <p>Construction (P4) : les blocs de grille sont constructibles et n'ont <b>aucune table de butin</b>
 * ({@code noLootTable}, posé par {@link #functionalProperties} et {@link #armorProperties}) : aucun chemin vanilla
 * (explosion, {@code destroyBlock}, mod tiers) ne rend l'objet de bloc complet d'un squelette. Seule la meuleuse les
 * démonte, en rendant leurs composants.
 */
public final class ModBlocks {
	/** Fin de la clé de nom d'un ancien bloc remplacé par son successeur ({@code block.spacecraft.<id>.legacy}). */
	public static final String LEGACY_SUFFIX = ".legacy";

	// Mêmes valeurs que les minerais vanilla (fer : 3.0 en pierre, 4.5 en deepslate) ; expérience selon la rareté (OreType).
	private static final Map<OreType, Block> ORES = registerPerOre(OreType::oreId,
		() -> oreProperties(MapColor.STONE, 3.0F, SoundType.STONE));
	private static final Map<OreType, Block> DEEPSLATE_ORES = registerPerOre(OreType::deepslateOreId,
		() -> oreProperties(MapColor.DEEPSLATE, 4.5F, SoundType.DEEPSLATE));
	/** Blocs de minerai brut : stockage de 9 minerais bruts, comme les blocs de fer, d'or et de cuivre bruts de vanilla. */
	private static final Map<OreType, Block> RAW_BLOCKS = registerRawBlocks();

	// Armures : très résistantes aux explosions, la lourde autant que l'obsidienne.
	public static final Block LIGHT_ARMOR_BLOCK = register("light_armor_block", ArmorBlock::new,
		armorProperties(MapColor.METAL, ModSoundTypes.METAL).strength(5.0F, 600.0F));
	public static final Block HEAVY_ARMOR_BLOCK = register("heavy_armor_block", ArmorBlock::new,
		armorProperties(MapColor.COLOR_GRAY, ModSoundTypes.HEAVY_ARMOR).strength(25.0F, 1200.0F));
	/**
	 * Ancienne pente (escalier vanilla de P1), conservée telle quelle pour les mondes existants (ARMOR_SHAPES_DESIGN,
	 * décision 5) : hors onglet créatif et hors palette ({@code legacy}), toujours soudable, meulable et copiable à la pipette.
	 */
	public static final Block LIGHT_ARMOR_SLOPE = register("light_armor_slope",
		properties -> new ArmorSlopeBlock(LIGHT_ARMOR_BLOCK.defaultBlockState(), properties),
		BlockBehaviour.Properties.ofFullCopy(LIGHT_ARMOR_BLOCK).noLootTable());

	// Formes d'armure (ARMOR_SHAPES_DESIGN) : pentes, coins, demi-blocs… en armure légère et lourde, solidité du cube.
	private static final Map<ArmorShape, Block> LIGHT_ARMOR_SHAPES = registerArmorShapes(ArmorMaterial.LIGHT);
	private static final Map<ArmorShape, Block> HEAVY_ARMOR_SHAPES = registerArmorShapes(ArmorMaterial.HEAVY);

	// Verre blindé : propriétés du verre vanilla, en beaucoup plus solide.
	public static final Block WINDOW_BLOCK = register("window_block", WindowBlock::new, windowProperties().strength(3.0F, 300.0F));
	/** Formes en vitre blindée : celles de l'armure, solidité et transparence de la fenêtre. */
	private static final Map<ArmorShape, Block> WINDOW_SHAPES = registerArmorShapes(ArmorMaterial.WINDOW);

	// Machines, énergie et logistique (blocs fonctionnels, membres de grille).
	/**
	 * Kit de survie (MULTICELL_DESIGN, refonte M1) : bloc d'une case en relief (deux dévidoirs à l'air libre autour d'une colonne à
	 * écran, livrée gris SE), 24 orientations, deux ports de flanc aux moyeux des dévidoirs (est et ouest du modèle, REFONTE_BLOCS_PLAN
	 * D5) ; sans occlusion (lumière par {@code getLightDampening}).
	 */
	public static final Block SURVIVAL_KIT = register("survival_kit",
		properties -> new MultiCellMachineBlock(properties, MachineKind.SURVIVAL_KIT, MultiCellSpecs.SURVIVAL_KIT),
		functionalProperties(MapColor.COLOR_ORANGE).noOcclusion());
	/**
	 * Raffinerie (MULTICELL_DESIGN, fiche 02, refonte M7) : bloc à empreinte de 2×4×2 en relief, debout (tour de fonte : socle, cuve en
	 * gradins, bouche de fonte, conduites cuivre, trémie), quatre ports dessinés, état visible {@code active} (four allumé pendant le
	 * raffinage, sur ses seize cases) ; sans occlusion (lumière par {@code getLightDampening}).
	 */
	public static final Block REFINERY = register("refinery",
		properties -> new RefineryBlock(properties, MultiCellSpecs.REFINERY),
		functionalProperties(MapColor.METAL).noOcclusion());
	/**
	 * Assembleur (MULTICELL_DESIGN, fiche 01) : bloc à empreinte de 1×1×2 en relief, couché (tête-pupitre à l'avant, cellule ouverte à
	 * l'arrière), quatre ports dessinés ; sans occlusion (modèle en relief, lumière par {@code getLightDampening}).
	 */
	public static final Block ASSEMBLER = register("assembler",
		properties -> new MultiCellMachineBlock(properties, MachineKind.ASSEMBLER, MultiCellSpecs.ASSEMBLER),
		functionalProperties(MapColor.METAL).noOcclusion());
	/**
	 * Batterie (fiche 04) : bloc d'une case en relief à état visible ({@code charge}), 24 orientations, sans port ; sans occlusion
	 * (lumière par {@code getLightDampening}).
	 */
	public static final Block BATTERY = register("battery",
		properties -> new BatteryBlock(properties, BlockDefinitions.BATTERY, MultiCellSpecs.BATTERY),
		functionalProperties(MapColor.METAL).noOcclusion());
	public static final Block SOLAR_PANEL = registerLegacy("solar_panel", properties -> new SolarPanelBlock(properties, BlockDefinitions.SOLAR_PANEL),
		functionalProperties(MapColor.COLOR_BLUE));
	// Variantes avancées, fabriquées avec les cellules d'énergie et les cellules solaires.
	/**
	 * Batterie avancée (fiche 05, REFONTE_BLOCS_PLAN D2) : bloc à empreinte de 2×2×2 en relief à état visible ({@code charge}, sur ses
	 * huit cases), 24 orientations, sans port ; huit fois la batterie avancée d'une case (capacité, puissances, liste, masse). Sans
	 * occlusion (lumière par {@code getLightDampening}).
	 */
	public static final Block ADVANCED_BATTERY = register("advanced_battery",
		properties -> new BatteryBlock(properties, BlockDefinitions.ADVANCED_BATTERY, MultiCellSpecs.ADVANCED_BATTERY),
		functionalProperties(MapColor.COLOR_CYAN).noOcclusion());
	public static final Block ADVANCED_SOLAR_PANEL = registerLegacy("advanced_solar_panel",
		properties -> new SolarPanelBlock(properties, BlockDefinitions.ADVANCED_SOLAR_PANEL), functionalProperties(MapColor.COLOR_PURPLE));
	// Blocs d'une case en relief qui gardent leurs propriétés d'orientation (petit conteneur, jonction, gyroscope, bouche d'aération,
	// générateur de gravité, connecteur, logique, projecteur, gatling fixe, articulations, suspensions…) : modèle sans occlusion, mais
	// collision en cube plein. Lumière (SEBlock.getLightDampening) : atténuée de 1, comme dans une case de bloc à empreinte.
	public static final Block SMALL_CARGO_CONTAINER = register("small_cargo_container", properties -> new CargoContainerBlock(properties, 3),
		functionalProperties(MapColor.METAL).noOcclusion());
	public static final Block LARGE_CARGO_CONTAINER = registerLegacy("large_cargo_container", properties -> new CargoContainerBlock(properties, 6),
		functionalProperties(MapColor.METAL));
	public static final Block CONVEYOR_TUBE = register("conveyor_tube", ConveyorTubeBlock::new,
		functionalProperties(MapColor.METAL).strength(2.0F, 6.0F).noOcclusion().forceSolidOn());
	public static final Block CONVEYOR_JUNCTION = register("conveyor_junction", ConveyorJunctionBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion());
	/**
	 * Trieur de convoyeurs (fiche 10) : bloc d'une case en relief, 24 orientations, deux ports (avant et arrière) ; frontière entre deux
	 * réseaux, il fait passer de l'arrière vers l'avant les objets que permet son filtre. Sans occlusion (lumière par
	 * {@code getLightDampening}).
	 */
	public static final Block CONVEYOR_SORTER = register("conveyor_sorter", ConveyorSorterBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion());

	// Train d'atterrissage (collisions vaisseau-monde : garage automatique au contact du sol).
	public static final Block LANDING_GEAR = registerLegacy("landing_gear", LandingGearBlock::new, functionalProperties(MapColor.COLOR_YELLOW));

	// Blocs de pilotage. Le poste de pilotage n'occulte rien : depuis la place du pilote, on voit les parois.
	public static final Block COCKPIT = register("cockpit", CockpitBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	// Cabine passager : la cabine du poste de pilotage, sans les commandes.
	public static final Block PASSENGER_CABIN = register("passenger_cabin", PassengerCabinBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	// Siège de pilotage : siège ouvert (cockpits sur mesure), forme de siège, n'occulte rien.
	public static final Block PILOT_SEAT = register("pilot_seat", PilotSeatBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	// Siège passager : le siège de pilotage, sans les commandes.
	public static final Block PASSENGER_SEAT = register("passenger_seat", PassengerSeatBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	/**
	 * Propulseur atmosphérique (fiche 07) : bloc à empreinte de 1×1×2 en relief, 24 orientations ({@code FACE_OUT}), ventilateur à
	 * l'avant, dos en case principale ; sans occlusion (lumière par {@code getLightDampening}).
	 */
	public static final Block ATMOSPHERIC_THRUSTER = register("atmospheric_thruster", AtmosphericThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());
	/** Propulseur ionique (fiche 08) : bloc à empreinte de 1×1×2 en relief, 24 orientations ({@code FACE_OUT}), dos en case principale. */
	public static final Block ION_THRUSTER = register("ion_thruster", IonThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());
	/** Grand propulseur atmosphérique (fiche 07b) : le petit agrandi deux fois, 2×2×4, 24 orientations ({@code FACE_OUT}). */
	public static final Block LARGE_ATMOSPHERIC_THRUSTER = register("large_atmospheric_thruster", LargeAtmosphericThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());
	/** Gros propulseur ionique (fiche 08b) : 3×2×4, 24 orientations ({@code FACE_OUT}). */
	public static final Block LARGE_ION_THRUSTER = register("large_ion_thruster", LargeIonThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());
	public static final Block GYROSCOPE = register("gyroscope", GyroscopeBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion().pushReaction(PushReaction.BLOCK));

	// Pressurisation (P7) : bouche d'aération (bloc en relief à collision pleine, composant convoyeur) et porte coulissante (panneau
	// animé, sans occlusion : on voit au travers quand elle est ouverte).
	public static final Block AIR_VENT = register("air_vent", AirVentBlock::new, functionalProperties(MapColor.METAL).noOcclusion());
	public static final Block SLIDING_DOOR = register("sliding_door", SlidingDoorBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	/**
	 * Ancienne porte de hangar (P7, étape 11) : rideau étanche qui remonte, en grille de blocs. Gardée pour les mondes existants
	 * (HANGAR_SHUTTER_DESIGN, décision 7) : elle fonctionne toujours mais ne se pose plus (son objet est refusé), hors palette et
	 * hors onglet créatif.
	 */
	public static final Block HANGAR_DOOR = register("hangar_door", HangarDoorBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion().forceSolidOn()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));
	/**
	 * Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : le caisson, cube plein, qui déroule son rideau sur une longueur réglable.
	 */
	public static final Block HANGAR_SHUTTER = register("hangar_shutter", HangarShutterBlock::new, functionalProperties(MapColor.METAL));
	/** Case du rideau de la porte de hangar à caisson : sans objet, posée et retirée par le caisson. */
	public static final Block HANGAR_SHUTTER_CURTAIN = registerNoItem("hangar_shutter_curtain", HangarShutterCurtainBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion()
			.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never));

	// Survie spatiale (P5) : gaz, soin et propulsion à hydrogène.
	public static final Block MEDICAL_ROOM = registerLegacy("medical_room", MedicalRoomBlock::new, functionalProperties(MapColor.COLOR_LIGHT_GRAY));
	public static final Block OXYGEN_HYDROGEN_GENERATOR = registerLegacy("oxygen_hydrogen_generator", GasGeneratorBlock::new,
		functionalProperties(MapColor.COLOR_LIGHT_BLUE));
	public static final Block OXYGEN_TANK = registerLegacy("oxygen_tank",
		properties -> new GasTankBlock(properties, GasType.OXYGEN, BlockDefinitions.OXYGEN_TANK), functionalProperties(MapColor.COLOR_LIGHT_BLUE));
	public static final Block HYDROGEN_TANK = registerLegacy("hydrogen_tank",
		properties -> new GasTankBlock(properties, GasType.HYDROGEN, BlockDefinitions.HYDROGEN_TANK), functionalProperties(MapColor.COLOR_ORANGE));
	public static final Block HYDROGEN_ENGINE = registerLegacy("hydrogen_engine", HydrogenEngineBlock::new, functionalProperties(MapColor.COLOR_ORANGE));
	/**
	 * Propulseur à hydrogène (fiche 09) : bloc à empreinte de 1×1×2 en relief, 24 orientations ({@code FACE_OUT}), cloche à l'avant,
	 * ports au dos et aux flancs de la case du fond (case principale).
	 */
	public static final Block HYDROGEN_THRUSTER = register("hydrogen_thruster", HydrogenThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());
	/** Gros propulseur à hydrogène (fiche 09b) : 4×3×4, 24 orientations ({@code FACE_OUT}), ports sur la tranche du fond. */
	public static final Block LARGE_HYDROGEN_THRUSTER = register("large_hydrogen_thruster", LargeHydrogenThrusterBlock::new,
		functionalProperties(MapColor.METAL).pushReaction(PushReaction.BLOCK).noOcclusion());

	// Espace II (P6b) : réacteurs à uranium, générateur de gravité artificielle, émetteurs GPS.
	/**
	 * Petit réacteur (fiche 06, REFONTE_BLOCS_PLAN D3) : bloc à empreinte de 2×2×2 à état visible ({@code active} : cœur allumé, sur
	 * ses huit cases), 24 orientations, deux ports (dos et flanc est du bas) ; sans occlusion (lumière par {@code getLightDampening}).
	 */
	public static final Block SMALL_REACTOR = register("small_reactor",
		properties -> new ReactorBlock(properties, BlockDefinitions.SMALL_REACTOR, MultiCellSpecs.SMALL_REACTOR),
		functionalProperties(MapColor.COLOR_GREEN).noOcclusion());
	/**
	 * Grand réacteur (REFONTE_BLOCS_PLAN D4) : bloc à empreinte de 3×3×3 à état visible ({@code active}, sur la ceinture du milieu),
	 * 24 orientations, deux ports (dos et flanc est du berceau), case centrale vide ; sans occlusion.
	 */
	public static final Block LARGE_REACTOR = register("large_reactor",
		properties -> new ReactorBlock(properties, BlockDefinitions.LARGE_REACTOR, MultiCellSpecs.LARGE_REACTOR),
		functionalProperties(MapColor.COLOR_GREEN).noOcclusion());
	public static final Block GRAVITY_GENERATOR = register("gravity_generator", GravityGeneratorBlock::new,
		functionalProperties(MapColor.COLOR_PURPLE).noOcclusion());
	/**
	 * Générateur de bouclier (SHIELD_FIELD_DESIGN) : cage où un cœur tourne quand il protège le vaisseau ({@code lit}).
	 */
	public static final Block SHIELD_GENERATOR = register("shield_generator", ShieldGeneratorBlock::new,
		functionalProperties(MapColor.METAL).noOcclusion().lightLevel(state -> state.getValue(ShieldGeneratorBlock.LIT) ? 10 : 0));
	/** Cadre du champ de force (SHIELD_FIELD_DESIGN) : posé tout autour d'un passage, il y tend un voile. */
	public static final Block FORCE_FIELD_FRAME = register("force_field_frame", ForceFieldFrameBlock::new,
		functionalProperties(MapColor.METAL).lightLevel(state -> state.getValue(ForceFieldFrameBlock.LIT) ? 15 : 0));
	/** Case du voile d'un champ de force : sans objet ni collision, posée et retirée par le cadre ; aucun outil ne la prend. */
	public static final Block FORCE_FIELD = registerNoItem("force_field", ForceFieldBlock::new, BlockBehaviour.Properties.of()
		.noLootTable().noCollision().noOcclusion().strength(-1.0F, 3_600_000.0F).sound(ModSoundTypes.ARMORED_GLASS).pushReaction(PushReaction.BLOCK)
		.isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never).isSuffocating(Blocks::never).isViewBlocking(Blocks::never)
		.lightLevel(state -> 7));
	public static final Block BEACON = registerLegacy("beacon", properties -> new TransmitterBlock(properties, TransmitterKind.BEACON),
		functionalProperties(MapColor.COLOR_ORANGE));
	public static final Block ANTENNA = registerLegacy("antenna", properties -> new TransmitterBlock(properties, TransmitterKind.ANTENNA),
		functionalProperties(MapColor.COLOR_CYAN));

	// Interactions entre grilles (P8, lot B) : connecteur (amarrage, réseaux partagés), bloc de fusion (lot C), plaque
	// magnétique (patin plat : garage et verrouillage sur un autre vaisseau, comme un train). La plaque n'occulte rien
	// (collision en semelle et fût, pas un cube plein).
	public static final Block CONNECTOR = register("connector", ConnectorBlock::new, functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());
	public static final Block MERGE_BLOCK = register("merge_block", MergeBlock::new, functionalProperties(MapColor.COLOR_YELLOW).noOcclusion());
	public static final Block MAGNETIC_PLATE = register("magnetic_plate", MagneticPlateBlock::new,
		functionalProperties(MapColor.COLOR_GRAY).noOcclusion().isValidSpawn(Blocks::never).isRedstoneConductor(Blocks::never)
			.isSuffocating(Blocks::never).isViewBlocking(Blocks::never));

	// Logique (P9, lot 2) : minuterie, capteur, contrôleur d'événements, panneau de boutons, lampe intérieure (lumière 15
	// allumée, prise en compte par la lumière interne des vaisseaux).
	public static final Block TIMER_BLOCK = register("timer_block", TimerBlock::new, functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());
	public static final Block SENSOR = register("sensor", SensorBlock::new, functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());
	public static final Block EVENT_CONTROLLER = register("event_controller", EventControllerBlock::new,
		functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());
	public static final Block BUTTON_PANEL = register("button_panel", ButtonPanelBlock::new, functionalProperties(MapColor.COLOR_GRAY).noOcclusion());
	public static final Block INTERIOR_LIGHT = register("interior_light", InteriorLightBlock::new,
		functionalProperties(MapColor.QUARTZ).noOcclusion().lightLevel(InteriorLightBlock::lightLevel));
	// Outils de vaisseau (P9, lot 3) : foreuse, soudeuse, meuleuse (face de travail orientée, convoyeurs par les autres faces).
	public static final Block SHIP_DRILL = registerLegacy("ship_drill", properties -> new ShipToolBlock(properties, ShipToolKind.DRILL),
		functionalProperties(MapColor.COLOR_ORANGE));
	public static final Block SHIP_WELDER = registerLegacy("ship_welder", properties -> new ShipToolBlock(properties, ShipToolKind.WELDER),
		functionalProperties(MapColor.COLOR_LIGHT_BLUE));
	public static final Block SHIP_GRINDER = registerLegacy("ship_grinder", properties -> new ShipToolBlock(properties, ShipToolKind.GRINDER),
		functionalProperties(MapColor.COLOR_RED));
	// Projecteur de plans (P9, lot 5) : face avant allumée pendant la projection.
	public static final Block PROJECTOR = register("projector", ProjectorBlock::new, functionalProperties(MapColor.COLOR_CYAN).noOcclusion());
	// Armes (P9, lot 4) : armes fixes (bouche à l'avant), tourelle (socle ; tête dessinée par un bloc interne sans objet).
	public static final Block GATLING_GUN = register("gatling_gun", properties -> new WeaponBlock(properties, WeaponKind.GATLING),
		functionalProperties(MapColor.COLOR_GRAY).noOcclusion());
	public static final Block MISSILE_LAUNCHER = registerLegacy("missile_launcher", properties -> new WeaponBlock(properties, WeaponKind.MISSILE),
		functionalProperties(MapColor.COLOR_GRAY));
	public static final Block GATLING_TURRET = registerLegacy("gatling_turret", properties -> new TurretBlock(properties, WeaponKind.GATLING_TURRET),
		functionalProperties(MapColor.COLOR_GRAY));
	/** Têtes de tourelle et missile en vol : blocs internes de rendu (P9_DESIGN §4.7), jamais posés. */
	public static final Block TURRET_HEAD_PART = registerNoItem("turret_head_part", Block::new, partProperties());
	public static final Block MISSILE_PART = registerNoItem("missile_part", Block::new, partProperties());
	// Tourelle lance-missiles (2026-10-22, P9_DESIGN §8.13) : socle comme la tourelle gatling, tête à six tubes (bloc interne).
	public static final Block MISSILE_TURRET = registerLegacy("missile_turret", properties -> new TurretBlock(properties, WeaponKind.MISSILE_TURRET),
		functionalProperties(MapColor.COLOR_GRAY));
	public static final Block MISSILE_TURRET_HEAD_PART = registerNoItem("missile_turret_head_part", Block::new, partProperties());

	// Sous-grilles mécaniques (P9, lot 1) : bases (rotor, charnière, piston) et leurs têtes, blocs sans objet ni palette créés
	// par la base (payés) dans un vaisseau à part, membre du même groupe rigide.
	public static final Block ROTOR = register("rotor", properties -> new JointBaseBlock(properties, JointKind.ROTOR),
		functionalProperties(MapColor.COLOR_ORANGE).noOcclusion());
	public static final Block HINGE = register("hinge", properties -> new JointBaseBlock(properties, JointKind.HINGE),
		functionalProperties(MapColor.COLOR_ORANGE).noOcclusion());
	public static final Block PISTON = registerLegacy("piston", properties -> new JointBaseBlock(properties, JointKind.PISTON),
		functionalProperties(MapColor.COLOR_ORANGE));
	public static final Block ROTOR_HEAD = registerNoItem("rotor_head", properties -> new JointHeadBlock(properties, JointKind.ROTOR),
		functionalProperties(MapColor.COLOR_YELLOW).noOcclusion());
	public static final Block HINGE_HEAD = registerNoItem("hinge_head", properties -> new JointHeadBlock(properties, JointKind.HINGE),
		functionalProperties(MapColor.COLOR_YELLOW).noOcclusion());
	public static final Block PISTON_HEAD = registerNoItem("piston_head", properties -> new JointHeadBlock(properties, JointKind.PISTON),
		functionalProperties(MapColor.COLOR_YELLOW).noOcclusion());
	/**
	 * Bloc interne de rendu (P9_DESIGN §4.7, §5.10) : tube de piston, jamais posé ; son modèle (colonne de 6/16 sur la hauteur de
	 * la case) est étiré entre la face de la base et la tête par le rendu des pièces animées.
	 */
	public static final Block PISTON_TUBE_PART = registerNoItem("piston_tube_part", Block::new,
		BlockBehaviour.Properties.of().noLootTable().noOcclusion().strength(-1.0F, 3600000.0F).sound(ModSoundTypes.METAL)
			.pushReaction(PushReaction.BLOCK));

	// Roues (WHEELS_DESIGN, lot R1) : suspension + roue électrique, un bloc par taille (carter = bloc en relief à collision pleine, roue
	// hors du bloc du côté de la face de montage), et les blocs internes de rendu (sans objet, jamais posés) : une roue par taille, le
	// corps de la jambe de suspension et sa tige télescopique.
	public static final Block WHEEL_SUSPENSION_1X1 = register("wheel_suspension_1x1",
		properties -> new WheelSuspensionBlock(properties, WheelSize.SMALL), functionalProperties(MapColor.COLOR_GRAY).noOcclusion());
	public static final Block WHEEL_SUSPENSION_2X2 = register("wheel_suspension_2x2",
		properties -> new WheelSuspensionBlock(properties, WheelSize.MEDIUM), functionalProperties(MapColor.COLOR_GRAY).noOcclusion());
	public static final Block WHEEL_SUSPENSION_3X3 = register("wheel_suspension_3x3",
		properties -> new WheelSuspensionBlock(properties, WheelSize.LARGE), functionalProperties(MapColor.COLOR_GRAY).noOcclusion());
	public static final Block WHEEL_PART_1X1 = registerNoItem("wheel_part_1x1", Block::new, partProperties());
	public static final Block WHEEL_PART_2X2 = registerNoItem("wheel_part_2x2", Block::new, partProperties());
	public static final Block WHEEL_PART_3X3 = registerNoItem("wheel_part_3x3", Block::new, partProperties());
	public static final Block WHEEL_STRUT_PART = registerNoItem("wheel_strut_part", Block::new, partProperties());
	public static final Block WHEEL_ROD_PART = registerNoItem("wheel_rod_part", Block::new, partProperties());

	// Bloc programmable (P9, lot 6) : programme GS interprété, éditeur en jeu.
	public static final Block PROGRAMMABLE_BLOCK = register("programmable_block", ProgrammableBlock::new,
		functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());

	// Écrans des programmes (SCREENS_DESIGN) : panneaux minces à empreinte, 24 orientations ; solides ({@code forceSolidOn}), sinon l'eau
	// qui coule les emporterait.
	public static final Block SCREEN_1X1 = registerScreen("screen_1x1", ScreenSize.SMALL);
	public static final Block SCREEN_2X1 = registerScreen("screen_2x1", ScreenSize.WIDE);
	public static final Block SCREEN_3X2 = registerScreen("screen_3x2", ScreenSize.LARGE);

	// Commande à distance et caméra (REMOTE_CONTROL_DESIGN, fiches 11 et 12) : blocs à empreinte d'une case en relief, 24 orientations,
	// sans occlusion (lumière par getLightDampening).
	public static final Block REMOTE_CONTROL = register("remote_control", RemoteControlBlock::new,
		functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());
	public static final Block CAMERA = register("camera", CameraBlock::new, functionalProperties(MapColor.COLOR_LIGHT_GRAY).noOcclusion());

	/**
	 * Bloc de test des blocs de plusieurs cases (MULTICELL_DESIGN, étape 5) : empreinte 2×3×4 asymétrique, gabarits de débogage.
	 * Toujours enregistré (GameTests, tests client), hors onglet créatif, hors palette et sans recette. Comme tout bloc à
	 * empreinte, sans occlusion (modèles en relief, lumière gérée par {@code getLightDampening}).
	 */
	public static final Block TEST_FOOTPRINT = register("test_footprint", TestFootprintBlock::new,
		functionalProperties(MapColor.COLOR_MAGENTA).noOcclusion());

	/**
	 * Successeurs à la vraie taille des anciens blocs d'une case (BLOCS_GRANDE_TAILLE_DESIGN) : blocs à empreinte en relief, sans
	 * occlusion. L'ancien garde son identifiant ; l'objet, au même identifiant, pose le successeur une fois le couple activé
	 * ({@link BlockSuccessors}).
	 */
	public static final Block SOLAR_PANEL_4X2X1 = registerSized("solar_panel", "4x2x1", SOLAR_PANEL, MapColor.COLOR_BLUE,
		properties -> new LargeSolarPanelBlock(properties, BlockDefinitions.SOLAR_PANEL, MultiCellSpecs.SOLAR_PANEL_4X2X1));
	public static final Block ADVANCED_SOLAR_PANEL_4X2X1 = registerSized("advanced_solar_panel", "4x2x1", ADVANCED_SOLAR_PANEL, MapColor.COLOR_PURPLE,
		properties -> new LargeSolarPanelBlock(properties, BlockDefinitions.ADVANCED_SOLAR_PANEL, MultiCellSpecs.SOLAR_PANEL_4X2X1));
	public static final Block LARGE_CARGO_CONTAINER_3X3X3 = registerSized("large_cargo_container", "3x3x3", LARGE_CARGO_CONTAINER, MapColor.METAL,
		properties -> new LargeCargoContainerBlock(properties, LargeBlockDefinitions.LARGE_CARGO_ROWS, MultiCellSpecs.LARGE_CARGO_CONTAINER_3X3X3));
	public static final Block LANDING_GEAR_1X3X2 = registerSized("landing_gear", "1x3x2", LANDING_GEAR, MapColor.COLOR_YELLOW,
		properties -> new LargeLandingGearBlock(properties, MultiCellSpecs.LANDING_GEAR_1X3X2));
	public static final Block MEDICAL_ROOM_2X1X2 = registerSized("medical_room", "2x1x2", MEDICAL_ROOM, MapColor.COLOR_LIGHT_GRAY,
		properties -> new LargeMedicalRoomBlock(properties, MultiCellSpecs.MEDICAL_ROOM_2X1X2));
	public static final Block OXYGEN_HYDROGEN_GENERATOR_1X2X1 = registerSized("oxygen_hydrogen_generator", "1x2x1",
		OXYGEN_HYDROGEN_GENERATOR, MapColor.COLOR_LIGHT_BLUE, properties -> new LargeGasGeneratorBlock(properties, MultiCellSpecs.OXYGEN_HYDROGEN_GENERATOR_1X2X1));
	public static final Block OXYGEN_TANK_1X2X1 = registerSized("oxygen_tank", "1x2x1", OXYGEN_TANK, MapColor.COLOR_LIGHT_BLUE,
		properties -> new LargeGasTankBlock(properties, GasType.OXYGEN, LargeBlockDefinitions.OXYGEN_TANK, MultiCellSpecs.GAS_TANK_1X2X1));
	public static final Block HYDROGEN_TANK_1X2X1 = registerSized("hydrogen_tank", "1x2x1", HYDROGEN_TANK, MapColor.COLOR_ORANGE,
		properties -> new LargeGasTankBlock(properties, GasType.HYDROGEN, LargeBlockDefinitions.HYDROGEN_TANK, MultiCellSpecs.GAS_TANK_1X2X1));
	public static final Block HYDROGEN_ENGINE_1X1X2 = registerSized("hydrogen_engine", "1x1x2", HYDROGEN_ENGINE, MapColor.COLOR_ORANGE,
		properties -> new LargeHydrogenEngineBlock(properties, MultiCellSpecs.HYDROGEN_ENGINE_1X1X2));
	public static final Block BEACON_1X2X1 = registerSized("beacon", "1x2x1", BEACON, MapColor.COLOR_ORANGE,
		properties -> new LargeTransmitterBlock(properties, TransmitterKind.BEACON, MultiCellSpecs.BEACON_1X2X1));
	public static final Block ANTENNA_1X6X2 = registerSized("antenna", "1x6x2", ANTENNA, MapColor.COLOR_CYAN,
		properties -> new LargeTransmitterBlock(properties, TransmitterKind.ANTENNA, MultiCellSpecs.ANTENNA_1X6X2));
	public static final Block SHIP_DRILL_1X1X3 = registerSized("ship_drill", "1x1x3", SHIP_DRILL, MapColor.COLOR_ORANGE,
		properties -> new LargeShipToolBlock(properties, ShipToolKind.DRILL, MultiCellSpecs.SHIP_DRILL_1X1X3));
	public static final Block SHIP_WELDER_1X1X2 = registerSized("ship_welder", "1x1x2", SHIP_WELDER, MapColor.COLOR_LIGHT_BLUE,
		properties -> new LargeShipToolBlock(properties, ShipToolKind.WELDER, MultiCellSpecs.SHIP_WELDER_1X1X2));
	public static final Block SHIP_GRINDER_1X1X2 = registerSized("ship_grinder", "1x1x2", SHIP_GRINDER, MapColor.COLOR_RED,
		properties -> new LargeShipToolBlock(properties, ShipToolKind.GRINDER, MultiCellSpecs.SHIP_GRINDER_1X1X2));
	public static final Block MISSILE_LAUNCHER_1X1X2 = registerSized("missile_launcher", "1x1x2", MISSILE_LAUNCHER, MapColor.COLOR_GRAY,
		properties -> new LargeWeaponBlock(properties, WeaponKind.MISSILE, MultiCellSpecs.MISSILE_LAUNCHER_1X1X2));
	public static final Block GATLING_TURRET_3X3X3 = registerSized("gatling_turret", "3x3x3", GATLING_TURRET, MapColor.COLOR_GRAY,
		properties -> new LargeWeaponBlock(properties, WeaponKind.GATLING_TURRET, MultiCellSpecs.TURRET_3X3X3));
	public static final Block MISSILE_TURRET_3X3X3 = registerSized("missile_turret", "3x3x3", MISSILE_TURRET, MapColor.COLOR_GRAY,
		properties -> new LargeWeaponBlock(properties, WeaponKind.MISSILE_TURRET, MultiCellSpecs.TURRET_3X3X3));
	/** Têtes des tourelles de 3 × 3 × 3 cases, en deux pièces : celle qui suit le lacet, puis celle qui suit aussi le tangage. */
	public static final Block GATLING_TURRET_YAW_PART = registerNoItem("gatling_turret_yaw_part", Block::new, partProperties());
	public static final Block GATLING_TURRET_PITCH_PART = registerNoItem("gatling_turret_pitch_part", Block::new, partProperties());
	public static final Block MISSILE_TURRET_YAW_PART = registerNoItem("missile_turret_yaw_part", Block::new, partProperties());
	public static final Block MISSILE_TURRET_PITCH_PART = registerNoItem("missile_turret_pitch_part", Block::new, partProperties());
	public static final Block PISTON_1X1X2 = registerSized("piston", "1x1x2", PISTON, MapColor.COLOR_ORANGE,
		properties -> new LargePistonBlock(properties, MultiCellSpecs.PISTON_1X1X2));

	/** Anciens blocs d'une case qui ont un successeur, activé ou non : gardés pour les mondes existants (étiquettes, noms, modèles). */
	public static final List<Block> LEGACY_ONE_CELL = BlockSuccessors.legacyBlocks();
	/** Leurs successeurs, dans le même ordre. */
	public static final List<Block> SIZED = LEGACY_ONE_CELL.stream().map(BlockSuccessors::successor).toList();

	/** Blocs fonctionnels (machines, énergie, logistique, train d'atterrissage), dans l'ordre de l'onglet créatif. */
	public static final List<Block> FUNCTIONAL = current(SURVIVAL_KIT, REFINERY, ASSEMBLER, BATTERY, ADVANCED_BATTERY, SOLAR_PANEL,
		ADVANCED_SOLAR_PANEL, HYDROGEN_ENGINE, SMALL_REACTOR, LARGE_REACTOR, SMALL_CARGO_CONTAINER, LARGE_CARGO_CONTAINER, CONVEYOR_TUBE,
		CONVEYOR_JUNCTION, CONVEYOR_SORTER, LANDING_GEAR);

	/** Blocs utilitaires (P6b : gravité artificielle, émetteurs GPS), dans l'ordre de l'onglet créatif. */
	public static final List<Block> UTILITY = current(GRAVITY_GENERATOR, BEACON, ANTENNA);

	/**
	 * Batteries : un objet de batterie qui porte une charge ({@code spacecraft:stored_energy} : copie créative avec données,
	 * monde d'avant P4) la rend à la pose. Cassées, elles ne lâchent rien (P4 : sans table de butin, démontées à la meuleuse).
	 */
	public static final List<Block> BATTERIES = List.of(BATTERY, ADVANCED_BATTERY);

	/** Blocs de vaisseau (pilotage, propulsion), dans l'ordre de l'onglet créatif. */
	public static final List<Block> SHIP_PARTS = List.of(COCKPIT, PILOT_SEAT, PASSENGER_SEAT, PASSENGER_CABIN, REMOTE_CONTROL, ATMOSPHERIC_THRUSTER,
		LARGE_ATMOSPHERIC_THRUSTER, ION_THRUSTER, LARGE_ION_THRUSTER, HYDROGEN_THRUSTER, LARGE_HYDROGEN_THRUSTER, GYROSCOPE);

	/** Formes (ARMOR_SHAPES_DESIGN), légères, lourdes, puis en vitre, dans l'ordre du catalogue. */
	public static final List<Block> ARMOR_SHAPES = Stream.of(LIGHT_ARMOR_SHAPES, HEAVY_ARMOR_SHAPES, WINDOW_SHAPES)
		.flatMap(shapes -> shapes.values().stream()).toList();

	/**
	 * Armures et fenêtre, dans l'ordre de l'onglet créatif : cube léger et ses formes, cube lourd et ses formes, fenêtre et ses formes.
	 * L'ancienne pente n'y est plus (ARMOR_SHAPES_DESIGN, décision 5).
	 */
	public static final List<Block> ARMOR = Stream.of(Stream.of(LIGHT_ARMOR_BLOCK), LIGHT_ARMOR_SHAPES.values().stream(), Stream.of(HEAVY_ARMOR_BLOCK),
		HEAVY_ARMOR_SHAPES.values().stream(), Stream.of(WINDOW_BLOCK), WINDOW_SHAPES.values().stream()).flatMap(stream -> stream).toList();

	/** Blocs de survie (P5 : soin et gaz ; P7 : bouche d'aération), dans l'ordre de l'onglet créatif. */
	public static final List<Block> LIFE_SUPPORT = current(MEDICAL_ROOM, OXYGEN_HYDROGEN_GENERATOR, OXYGEN_TANK, HYDROGEN_TANK, AIR_VENT);

	/**
	 * Portes étanches posables (P7 ; porte de hangar à caisson), rangées avec les armures dans l'onglet créatif. L'ancienne porte
	 * de hangar n'y est plus (HANGAR_SHUTTER_DESIGN, décision 7).
	 */
	public static final List<Block> DOORS = List.of(SLIDING_DOOR, HANGAR_SHUTTER);

	/** Tous les blocs de portes, ancienne porte de hangar et rideau compris (étiquettes : pioche, membres de grille). */
	public static final List<Block> DOOR_BLOCKS = List.of(SLIDING_DOOR, HANGAR_DOOR, HANGAR_SHUTTER, HANGAR_SHUTTER_CURTAIN);

	/** Bouclier et cadre de champ de force (SHIELD_FIELD_DESIGN), dans l'ordre de l'onglet créatif ; le voile, sans objet, n'y est pas. */
	public static final List<Block> SHIELDS = List.of(SHIELD_GENERATOR, FORCE_FIELD_FRAME);

	/** Amarrage et fusion (P8, lot B), dans l'ordre de l'onglet créatif. */
	public static final List<Block> DOCKING = List.of(CONNECTOR, MERGE_BLOCK, MAGNETIC_PLATE);

	/** Logique (P9, lot 2 ; bloc programmable du lot 6 ; caméra de REMOTE_CONTROL_DESIGN), dans l'ordre de l'onglet créatif. */
	public static final List<Block> LOGIC = List.of(TIMER_BLOCK, SENSOR, CAMERA, EVENT_CONTROLLER, BUTTON_PANEL, INTERIOR_LIGHT,
		PROGRAMMABLE_BLOCK, SCREEN_1X1, SCREEN_2X1, SCREEN_3X2);
	/** Outils de vaisseau (P9, lot 3), dans l'ordre de l'onglet créatif. */
	public static final List<Block> SHIP_TOOLS = current(SHIP_DRILL, SHIP_WELDER, SHIP_GRINDER);
	/** Plans (P9, lot 5), dans l'ordre de l'onglet créatif. */
	public static final List<Block> BLUEPRINTS = List.of(PROJECTOR);
	/** Armes (P9, lot 4), dans l'ordre de l'onglet créatif. */
	public static final List<Block> WEAPONS = current(GATLING_GUN, MISSILE_LAUNCHER, GATLING_TURRET, MISSILE_TURRET);

	/** Bases d'articulation (P9, lot 1), dans l'ordre de l'onglet créatif. */
	public static final List<Block> MECHANICAL = current(ROTOR, HINGE, PISTON);

	/** Suspensions à roue (WHEELS_DESIGN, lot R1), de la plus petite à la plus grande, dans l'ordre de l'onglet créatif. */
	public static final List<Block> WHEELS = List.of(WHEEL_SUSPENSION_1X1, WHEEL_SUSPENSION_2X2, WHEEL_SUSPENSION_3X3);

	/**
	 * Blocs internes de rendu des roues : une roue par taille, puis le corps de la jambe (fixé au carter) et sa tige (qui suit la roue).
	 * Sans objet, hors palette et onglet.
	 */
	public static final List<Block> WHEEL_PARTS = List.of(WHEEL_PART_1X1, WHEEL_PART_2X2, WHEEL_PART_3X3, WHEEL_STRUT_PART, WHEEL_ROD_PART);

	/** Bloc de suspension d'une taille de roue. */
	public static Block wheelSuspension(WheelSize size) {
		return switch (size) {
			case SMALL -> WHEEL_SUSPENSION_1X1;
			case MEDIUM -> WHEEL_SUSPENSION_2X2;
			case LARGE -> WHEEL_SUSPENSION_3X3;
		};
	}

	/** Bloc interne de rendu de la roue d'une taille. */
	public static Block wheelPart(WheelSize size) {
		return switch (size) {
			case SMALL -> WHEEL_PART_1X1;
			case MEDIUM -> WHEEL_PART_2X2;
			case LARGE -> WHEEL_PART_3X3;
		};
	}

	/** Têtes d'articulation (P9, lot 1) : sans objet, hors palette et hors onglet créatif. */
	public static final List<Block> JOINT_HEADS = List.of(ROTOR_HEAD, HINGE_HEAD, PISTON_HEAD);

	/** Tête correspondant à une nature d'articulation. */
	public static Block jointHead(JointKind kind) {
		return switch (kind) {
			case ROTOR -> ROTOR_HEAD;
			case HINGE -> HINGE_HEAD;
			case PISTON -> PISTON_HEAD;
		};
	}

	private ModBlocks() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}

	/**
	 * Tous les blocs constructibles du mod (palier {@code build_stage}), dans l'ordre d'enregistrement : calculé depuis le
	 * registre, il inclut d'office les blocs ajoutés plus tard (P5).
	 */
	public static List<Block> constructible() {
		return BuiltInRegistries.BLOCK.stream()
			.filter(block -> BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals(SpaceCraft.MOD_ID))
			.filter(block -> block.defaultBlockState().hasProperty(BuildStage.PROPERTY))
			.toList();
	}

	/** Bloc de la forme et du matériau donnés (armure légère, lourde, ou vitre). */
	public static Block armorShape(ArmorMaterial material, ArmorShape shape) {
		Map<ArmorShape, Block> shapes = switch (material) {
			case LIGHT -> LIGHT_ARMOR_SHAPES;
			case HEAVY -> HEAVY_ARMOR_SHAPES;
			case WINDOW -> WINDOW_SHAPES;
		};
		return shapes.get(shape);
	}

	/** Cube plein du matériau (tête du groupe de variantes de la palette). */
	public static Block armorBlock(ArmorMaterial material) {
		return switch (material) {
			case LIGHT -> LIGHT_ARMOR_BLOCK;
			case HEAVY -> HEAVY_ARMOR_BLOCK;
			case WINDOW -> WINDOW_BLOCK;
		};
	}

	public static Block ore(OreType ore) {
		return ORES.get(ore);
	}

	public static Block deepslateOre(OreType ore) {
		return DEEPSLATE_ORES.get(ore);
	}

	/** Bloc de minerai brut (9 minerais bruts) : ni gisement, ni membre de grille, ni constructible. */
	public static Block rawBlock(OreType ore) {
		return RAW_BLOCKS.get(ore);
	}

	private static Block register(String name, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, SpaceCraft.id(name));
		Block block = Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(properties.setId(key)));
		ModItems.register(name, itemProperties -> new BlockItem(block, itemProperties), new Item.Properties().useBlockDescriptionPrefix());
		return block;
	}

	/** Blocs d'une liste d'onglet : un ancien bloc remplacé y laisse sa place à son successeur. */
	private static List<Block> current(Block... blocks) {
		return Stream.of(blocks).map(BlockSuccessors::current).toList();
	}

	private static Block registerScreen(String name, ScreenSize size) {
		return register(name, properties -> new TextScreenBlock(properties, size), functionalProperties(MapColor.COLOR_GRAY).noOcclusion().forceSolidOn());
	}

	/** Bloc d'une case qui a un successeur : son objet est celui du couple ({@link #registerSized}) ; remplacé, il s'appelle « ancien modèle ». */
	private static Block registerLegacy(String name, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		return registerNoItem(name, factory, BlockSuccessors.isActive(name) ? properties.overrideDescription(descriptionId(name) + LEGACY_SUFFIX)
			: properties);
	}

	/**
	 * Successeur {@code <name>_<size>} de {@code legacy}, au nom de celui-ci, et l'objet du couple, à l'identifiant {@code name}. Toujours
	 * solide ({@code forceSolidOn}) : sans cela, l'eau qui coule emporterait un panneau ou un mât, dont la collision est petite.
	 */
	private static Block registerSized(String name, String size, Block legacy, MapColor color, Function<BlockBehaviour.Properties, Block> factory) {
		Block block = registerNoItem(name + "_" + size, factory, functionalProperties(color).noOcclusion().forceSolidOn()
			.overrideDescription(descriptionId(name)));
		BlockSuccessors.register(name, legacy, block);
		ModItems.register(name, itemProperties -> new SuccessorBlockItem(legacy, block, itemProperties), new Item.Properties().useBlockDescriptionPrefix());
		return block;
	}

	private static String descriptionId(String name) {
		return "block." + SpaceCraft.MOD_ID + "." + name;
	}

	/**
	 * Bloc sans objet (P9_DESIGN §4.7) : têtes d'articulation, blocs internes de rendu (tube de piston, tête de tourelle),
	 * jamais dans l'inventaire ni la palette. Posé au lot S pour les lots 1 et 4.
	 */
	static Block registerNoItem(String name, Function<BlockBehaviour.Properties, Block> factory, BlockBehaviour.Properties properties) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, SpaceCraft.id(name));
		return Registry.register(BuiltInRegistries.BLOCK, key, factory.apply(properties.setId(key)));
	}

	/**
	 * Minerais : {@link DropExperienceBlock} comme ceux de vanilla (expérience à la casse par un joueur, aucune avec Toucher de
	 * soie ni en créatif, ni par une explosion sans joueur), tirée dans [{@link OreType#minExperience} ;
	 * {@link OreType#maxExperience}]. Les propriétés sont mutables (setId) : il en faut une instance neuve par bloc, d'où le
	 * Supplier.
	 */
	private static Map<OreType, Block> registerPerOre(Function<OreType, String> name, Supplier<BlockBehaviour.Properties> properties) {
		Map<OreType, Block> blocks = new EnumMap<>(OreType.class);
		for (OreType ore : OreType.values()) {
			IntProvider experience = UniformInt.of(ore.minExperience(), ore.maxExperience());
			blocks.put(ore, register(name.apply(ore), props -> new DropExperienceBlock(experience, props), properties.get()));
		}
		return blocks;
	}

	/** Mêmes propriétés que {@code raw_iron_block} (dureté 5, résistance 6, son de pierre, outil exigé), à la couleur de carte près. */
	private static Map<OreType, Block> registerRawBlocks() {
		Map<OreType, Block> blocks = new EnumMap<>(OreType.class);
		for (OreType ore : OreType.values()) {
			blocks.put(ore, register(ore.rawBlockId(), Block::new, BlockBehaviour.Properties.of()
				.mapColor(rawColor(ore))
				.instrument(NoteBlockInstrument.BASEDRUM)
				.requiresCorrectToolForDrops()
				.strength(5.0F, 6.0F)));
		}
		return blocks;
	}

	/** Couleur de carte la plus proche de la teinte du minerai brut. */
	private static MapColor rawColor(OreType ore) {
		return switch (ore) {
			case NICKEL -> MapColor.GLOW_LICHEN;
			case SILICON -> MapColor.TERRACOTTA_LIGHT_BLUE;
			case COBALT -> MapColor.COLOR_BLUE;
			case MAGNESIUM -> MapColor.WOOL;
			case SILVER -> MapColor.METAL;
			case PLATINUM -> MapColor.CLAY;
			case URANIUM -> MapColor.COLOR_LIGHT_GREEN;
		};
	}

	/**
	 * Formes d'un matériau, dans l'ordre du catalogue ; mêmes propriétés que le cube (sans butin, immobiles ; vitre : sans occlusion).
	 * Toujours solides ({@code forceSolidOn}, comme tout bloc du mod dont la boîte de collision est petite) : la plus petite pointe ne
	 * l'était pas pour vanilla, et l'eau qui coule l'emportait.
	 */
	private static Map<ArmorShape, Block> registerArmorShapes(ArmorMaterial material) {
		boolean window = material == ArmorMaterial.WINDOW;
		Map<ArmorShape, Block> blocks = new EnumMap<>(ArmorShape.class);
		for (ArmorShape shape : ArmorShape.values()) {
			blocks.put(shape, register(material.blockId(shape),
				properties -> window ? new WindowShapeBlock(shape, properties) : new ArmorShapeBlock(shape, material, properties),
				(window ? windowProperties() : armorProperties(material.mapColor(), material.sound())).strength(material.hardness(), material.resistance())
					.forceSolidOn()));
		}
		return blocks;
	}

	private static BlockBehaviour.Properties oreProperties(MapColor color, float hardness, SoundType sound) {
		return BlockBehaviour.Properties.of()
			.mapColor(color)
			.instrument(NoteBlockInstrument.BASEDRUM)
			.requiresCorrectToolForDrops()
			.strength(hardness, 3.0F)
			.sound(sound);
	}

	private static BlockBehaviour.Properties functionalProperties(MapColor color) {
		return BlockBehaviour.Properties.of()
			.noLootTable()
			.mapColor(color)
			.instrument(NoteBlockInstrument.IRON_XYLOPHONE)
			.requiresCorrectToolForDrops()
			.strength(3.5F, 6.0F)
			.sound(ModSoundTypes.METAL)
			.pushReaction(PushReaction.BLOCK);
	}

	/** Bloc interne de rendu : ni butin, ni collision, ni occlusion (il n'est jamais posé dans un monde). */
	private static BlockBehaviour.Properties partProperties() {
		return BlockBehaviour.Properties.of().noLootTable().noCollision().noOcclusion().mapColor(MapColor.METAL).sound(ModSoundTypes.METAL);
	}

	/** Fenêtre et ses formes : verre sans butin, immobile, qui n'occulte rien. */
	private static BlockBehaviour.Properties windowProperties() {
		return BlockBehaviour.Properties.of()
			.requiresCorrectToolForDrops()
			.noLootTable()
			.sound(ModSoundTypes.ARMORED_GLASS)
			.pushReaction(PushReaction.BLOCK)
			.noOcclusion()
			.isValidSpawn(Blocks::never)
			.isRedstoneConductor(Blocks::never)
			.isSuffocating(Blocks::never)
			.isViewBlocking(Blocks::never);
	}

	private static BlockBehaviour.Properties armorProperties(MapColor color, SoundType sound) {
		return BlockBehaviour.Properties.of()
			.noLootTable()
			.mapColor(color)
			.instrument(NoteBlockInstrument.IRON_XYLOPHONE)
			.requiresCorrectToolForDrops()
			.sound(sound)
			.pushReaction(PushReaction.BLOCK);
	}
}
