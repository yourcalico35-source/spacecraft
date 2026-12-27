package com.spacecraft.client.datagen;

import com.google.gson.JsonObject;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.client.construction.ConstructionShortcutItemModel;
import com.spacecraft.client.paint.PaintGunClient;
import com.spacecraft.client.paint.PaintGunTint;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.block.logic.EventControllerBlock;
import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.core.OreType;
import com.spacecraft.forcefield.ForceFieldBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlock;
import com.spacecraft.forcefield.ForceFieldPlane;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.shield.ShieldGeneratorBlock;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.datagen.v1.provider.FabricModelProvider;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.minecraft.client.data.models.BlockModelGenerators;
import net.minecraft.client.data.models.ItemModelGenerators;
import net.minecraft.client.data.models.MultiVariant;
import net.minecraft.client.data.models.blockstates.BlockModelDefinitionGenerator;
import net.minecraft.client.data.models.blockstates.ConditionBuilder;
import net.minecraft.client.data.models.blockstates.MultiPartGenerator;
import net.minecraft.client.data.models.blockstates.MultiVariantGenerator;
import net.minecraft.client.data.models.blockstates.PropertyDispatch;
import net.minecraft.client.data.models.model.ItemModelUtils;
import net.minecraft.client.data.models.model.ModelLocationUtils;
import net.minecraft.client.data.models.model.ModelTemplate;
import net.minecraft.client.data.models.model.ModelTemplates;
import net.minecraft.client.data.models.model.TextureMapping;
import net.minecraft.client.data.models.model.TextureSlot;
import net.minecraft.client.renderer.block.dispatch.VariantMutator;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.StairsShape;
import org.jspecify.annotations.Nullable;

/**
 * Blockstates, modèles de blocs/items et définitions d'items (assets/spacecraft/items).
 * En 26.1 la couche de rendu (solid/cutout/translucent) se déduit de la transparence des
 * textures : rien à enregistrer côté client, mais le verre doit forcer « force_translucent ».
 *
 * <p>Construction (P4) : chaque bloc constructible a un modèle par palier ({@link BuildStage}) : complet (le modèle
 * habituel, aussi celui de l'objet), partiel et endommagé (même gabarit, textures {@code <nom>_partial} et
 * {@code <nom>_damaged} dérivées par {@code tools/gen_textures.py}), squelette (treillis {@code construction_frame}). Les
 * aides {@link #createOrientable}, {@link #createShipPart} et {@link #createRelief} (blocs en relief : {@link MultiCellModels}) le font
 * d'office : un nouveau bloc qui passe par elles a ses paliers sans rien de plus.
 */
public class ModModelProvider extends FabricModelProvider {
	private static final TextureSlot BASE = TextureSlot.create("base");
	private static final TextureSlot OVERLAY = TextureSlot.create("overlay");
	/** Fuselage du missile (gabarit {@code template_missile}). */
	private static final TextureSlot BODY = TextureSlot.create("body");
	/** Caisson d'enroulement de la porte de hangar. */
	private static final TextureSlot HOUSING = TextureSlot.create("housing");
	/** Porte de hangar à caisson : face de sortie du rideau (fente) ; rideau : panneau, chants, barre de joint. */
	private static final TextureSlot SLOT = TextureSlot.create("slot");
	private static final TextureSlot CURTAIN = TextureSlot.create("curtain");
	private static final TextureSlot EDGE = TextureSlot.create("edge");
	private static final TextureSlot SEAL = TextureSlot.create("seal");
	/** Parent écrit à la main (models/block/ore_overlay.json) : un cube de roche + un cube calque du minerai. */
	private static final ModelTemplate ORE_OVERLAY = new ModelTemplate(Optional.of(SpaceCraft.id("block/ore_overlay")), Optional.empty(), BASE, OVERLAY);
	/**
	 * Poses en main des outils, écrites à la main (models/item). {@code handheld_gun} : image d'un pistolet de profil, poignée à gauche,
	 * bouche à droite ; bouche vers l'avant (la pose d'épée vanilla, {@code item/handheld}, la tourne vers le joueur).
	 * {@code handheld_device} : appareil à écran vu de face, écran vers celui qui le tient.
	 */
	private static final ModelTemplate HANDHELD_GUN = new ModelTemplate(Optional.of(SpaceCraft.id("item/handheld_gun")), Optional.empty(), TextureSlot.LAYER0);
	private static final ModelTemplate HANDHELD_DEVICE = new ModelTemplate(Optional.of(SpaceCraft.id("item/handheld_device")), Optional.empty(),
		TextureSlot.LAYER0);
	private static final Material STONE = new Material(Identifier.withDefaultNamespace("block/stone"));
	/** Treillis des squelettes (texture ajourée : couche « cutout »). */
	private static final Material FRAME_TEXTURE = blockMaterial("construction_frame");
	/** Emplacement factice servant seulement à copier une table de textures ({@link #suffixed}). */
	private static final TextureSlot COPY_SLOT = TextureSlot.create("spacecraft_copy");
	/** Modèle commun des squelettes (cube du treillis), créé une fois. */
	private static final Identifier FRAME_MODEL = SpaceCraft.id("block/construction_frame");
	private static final Material DEEPSLATE = new Material(Identifier.withDefaultNamespace("block/deepslate"));
	/** Orientation 6 directions d'un modèle dont la face avant regarde le nord (comme l'observateur vanilla). */
	private static final PropertyDispatch<VariantMutator> FACING = PropertyDispatch.modify(SEBlock.FACING)
		.select(Direction.DOWN, BlockModelGenerators.X_ROT_90)
		.select(Direction.UP, BlockModelGenerators.X_ROT_270)
		.select(Direction.NORTH, BlockModelGenerators.NOP)
		.select(Direction.SOUTH, BlockModelGenerators.Y_ROT_180)
		.select(Direction.WEST, BlockModelGenerators.Y_ROT_270)
		.select(Direction.EAST, BlockModelGenerators.Y_ROT_90);
	/**
	 * Orientation à 24 valeurs d'un {@code FacingRollBlock} (FACING_ROLL_DESIGN) : face et roulis, quadrants (x, y, z) de
	 * {@link FacingRoll#orientation} ({@code ShapeOrientation#modelRotation}), rotations nulles omises. Au roulis 0, exactement les
	 * variantes de {@link #FACING} (z absent) : les blocs posés avant le roulis gardent leur rendu ({@code FacingRotationTest}).
	 */
	private static final PropertyDispatch<VariantMutator> FACING_ROLL = PropertyDispatch.modify(SEBlock.FACING, SEBlock.ROLL)
		.generate((facing, roll) -> rotation(FacingRoll.orientation(facing, roll).modelRotation()));
	/** Emplacements des gabarits de roue (pneu, flanc, moyeu, jambe), écrits à la main (tools/gen_wheel_models.py). */
	private static final TextureSlot TREAD = TextureSlot.create("tread");
	private static final TextureSlot FLANK = TextureSlot.create("side");
	private static final TextureSlot STRUT = TextureSlot.create("strut");
	/** Orientation des suspensions de roue : quatre faces de montage horizontales (modèle dont la face de montage regarde le nord). */
	private static final PropertyDispatch<VariantMutator> MOUNT = PropertyDispatch.modify(WheelSuspensionBlock.MOUNT)
		.select(Direction.NORTH, BlockModelGenerators.NOP)
		.select(Direction.SOUTH, BlockModelGenerators.Y_ROT_180)
		.select(Direction.WEST, BlockModelGenerators.Y_ROT_270)
		.select(Direction.EAST, BlockModelGenerators.Y_ROT_90);
	/** Rotation du bras de convoyeur (modèle orienté vers le nord) vers chaque face. */
	private static final Map<Direction, VariantMutator> ARM_ROTATION = Map.of(
		Direction.NORTH, BlockModelGenerators.NOP,
		Direction.EAST, BlockModelGenerators.Y_ROT_90,
		Direction.SOUTH, BlockModelGenerators.Y_ROT_180,
		Direction.WEST, BlockModelGenerators.Y_ROT_270,
		Direction.UP, BlockModelGenerators.X_ROT_270,
		Direction.DOWN, BlockModelGenerators.X_ROT_90);

	public ModModelProvider(FabricPackOutput output) {
		super(output);
	}

	@Override
	public void generateBlockStateModels(BlockModelGenerators generators) {
		for (OreType ore : OreType.values()) {
			Material overlay = new Material(SpaceCraft.id("block/" + ore.oreId() + "_overlay"));
			createOre(generators, ModBlocks.ore(ore), STONE, overlay);
			createOre(generators, ModBlocks.deepslateOre(ore), DEEPSLATE, overlay);
			generators.createTrivialCube(ModBlocks.rawBlock(ore));
		}
		ModelTemplates.CUBE_ALL.create(FRAME_MODEL, TextureMapping.cube(FRAME_TEXTURE), generators.modelOutput);
		// Blocs à empreinte (MULTICELL_DESIGN) : type d'état des cases (levier L2) enregistré avant l'encodage des états (rien ne garantit
		// que le datagen passe après les initialiseurs client), case intérieure vide et cages partagées du squelette, puis le bloc de test.
		MultiCellPartModel.register();
		MultiCellModels.createShared(generators);
		MultiCellModels.createDebug(generators, ModBlocks.TEST_FOOTPRINT);

		// Armures et fenêtre (verre : translucide forcé), cubes puis formes, à textures connectées ; ancienne pente (escalier)
		// partageant la texture light_armor_block, sans raccord.
		ConnectedModel.register();
		for (ArmorMaterial material : ArmorMaterial.values()) {
			createArmorCube(generators, material);
		}
		createSlope(generators);
		// Formes d'armure (ARMOR_SHAPES_DESIGN) : gabarits à géométrie calculée, un modèle de squelette par forme.
		for (ArmorShape shape : ArmorShape.values()) {
			armorTemplate(shape).create(armorFrameModel(shape), TextureMapping.cube(FRAME_TEXTURE), generators.modelOutput);
			for (ArmorMaterial material : ArmorMaterial.values()) {
				createArmorShape(generators, material, shape);
			}
		}

		// Blocs orientables : textures <nom>_front, _side, _top (le dessous reprend _top).
		// Kit de survie : bloc d'une case en relief, deux dévidoirs (reel) et un pupitre éclairé (desk).
		createRelief(generators, ModBlocks.SURVIVAL_KIT, "desk", "reel");
		// Assembleur (MULTICELL_DESIGN, fiche 01) : 2 gabarits découpés depuis tools/maquettes/assembler.json (source Blockbench) ; rôles du
		// peintre assembler de tools/block_art.py, matières se_*.
		MultiCellModels.of(ModBlocks.ASSEMBLER).particle("se_plate").roles("arm", "bench", "console", "rack").create(generators);
		// Raffinerie (fiche 02) : 16 gabarits ; le métal en fusion (melt) s'allume en marche.
		relief(ModBlocks.REFINERY, "desk", "forge", "melt").state(RefineryBlock.ACTIVE).create(generators);
		// Blocs d'une case en relief qui gardent leurs propriétés (face, face et roulis, montage, ou aucune) : gabarit découpé depuis
		// tools/maquettes/<bloc>.json (source Blockbench tools/maquettes/blockbench/<bloc>.bbmodel), rôles des peintres
		// tools/art_<famille>.py, matières se_*, particule de la tôle commune (createRelief).
		createRelief(generators, ModBlocks.SMALL_CARGO_CONTAINER, "door", "hull");
		createOrientable(generators, ModBlocks.LARGE_CARGO_CONTAINER);
		// Batteries : la charge (0 à 3) allume les segments du compteur (meter), une variante de gabarit par valeur ; sur l'avancée, 2×2×2,
		// les quatre cases du bas seulement.
		relief(ModBlocks.BATTERY, "cell", "meter").state(BatteryBlock.CHARGE).create(generators);
		relief(ModBlocks.ADVANCED_BATTERY, "cell", "meter", "top").state(BatteryBlock.CHARGE).create(generators);
		// Panneau solaire : _top (cellules), _side, _bottom ; l'avancé reprend le dessous du panneau de base. 24 orientations, la face
		// active étant l'image du dessus du modèle.
		createSolarPanel(generators, ModBlocks.SOLAR_PANEL, TextureMapping.cubeBottomTop(ModBlocks.SOLAR_PANEL));
		createSolarPanel(generators, ModBlocks.ADVANCED_SOLAR_PANEL, new TextureMapping()
			.put(TextureSlot.TOP, blockMaterial("advanced_solar_panel_top"))
			.put(TextureSlot.SIDE, blockMaterial("advanced_solar_panel_side"))
			.put(TextureSlot.BOTTOM, blockMaterial("solar_panel_bottom")));
		createRelief(generators, ModBlocks.CONVEYOR_JUNCTION, "node");
		// Trieur de convoyeurs (fiche 10) : sas de tri et manchons avant et arrière.
		createRelief(generators, ModBlocks.CONVEYOR_SORTER, "manchon", "sas");
		// Commande à distance et caméra (fiches 11 et 12) : palier partiel sur le gabarit _unlit (écran et voyant éteints). Aucun témoin
		// dans l'état de bloc : les modèles validés peignent l'écran et le voyant allumés.
		createRelief(generators, ModBlocks.REMOTE_CONTROL, "liaison");
		createRelief(generators, ModBlocks.CAMERA, "viseur");
		createConveyorTube(generators);
		createLandingGear(generators);

		createSized(generators);

		// Vaisseaux : poste (verrière à l'avant), propulseurs (tuyère à l'avant), gyroscope (boule dans sa monture).
		// Poste de pilotage 1×2×3 (COCKPIT_L_DESIGN §6) : 6 gabarits découpés depuis tools/maquettes/cockpit.json (source Blockbench),
		// feux du nez et écran du pupitre émissifs (_000_unlit, _010_unlit au palier partiel), vitrage teinté translucide (couche
		// translucide déduite de la texture verriere). Icône composite. Rôles du peintre cockpit de tools/art_pilotage.py, matières se_*.
		createRelief(generators, ModBlocks.COCKPIT, "coque", "livree", "siege", "verriere");
		// Cabine passager : gabarits, icône, vitrage et coque du poste ; livrée et siège bleus à elle.
		MultiCellModels.of(ModBlocks.PASSENGER_CABIN).templatesOf(ModBlocks.COCKPIT).sharedRoles("coque", "verriere").particle("se_plate")
			.roles("coque", "livree", "siege", "verriere").create(generators);
		// Sièges ouverts : siège de pilotage (consoles et manches ; écrans éteints au palier partiel) et siège passager, le même sans
		// commandes, au cuir bleu. Squelette au gabarit _frame, la même forme en treillis : la collision suit le siège à tous les paliers.
		createRelief(generators, ModBlocks.PILOT_SEAT, "commandes", "cuir");
		createRelief(generators, ModBlocks.PASSENGER_SEAT, "cuir");
		// Propulseurs (fiches 07 à 09b) : particule de leur carénage, toujours chargée avec le bloc. Les pales des atmosphériques sont les
		// éléments teintés 9 de leurs gabarits.
		MultiCellModels.of(ModBlocks.ATMOSPHERIC_THRUSTER).particle("nacelle").roles("nacelle", "tuyere").create(generators);
		MultiCellModels.of(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER).particle("nacelle").roles("capot", "nacelle", "soufflante", "tuyere")
			.create(generators);
		MultiCellModels.of(ModBlocks.ION_THRUSTER).particle("coque").roles("buse", "coque", "queue").create(generators);
		MultiCellModels.of(ModBlocks.LARGE_ION_THRUSTER).particle("coque").roles("buse", "coque", "dessus", "emission", "queue")
			.create(generators);
		createRelief(generators, ModBlocks.GYROSCOPE, "boule", "monture");

		// Pressurisation (P7) : bouche orientable (sortie d'air à l'avant, mode ignoré par le modèle), porte coulissante.
		createRelief(generators, ModBlocks.AIR_VENT, "flanc", "souffle");
		createSlidingDoor(generators);
		createHangarDoor(generators);
		createHangarShutter(generators);
		createHangarShutterCurtain(generators);

		// Bouclier et champs de force (SHIELD_FIELD_DESIGN) : modèles écrits à la main de l'addon de Maxou, repris tels quels.
		createShieldGenerator(generators);
		createForceFieldFrame(generators);
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(ModBlocks.FORCE_FIELD).with(PropertyDispatch.initial(ForceFieldBlock.AXIS)
			.generate(axis -> BlockModelGenerators.plainVariant(SpaceCraft.id("block/force_field/veil_" + axis.getSerializedName())))));

		// Survie spatiale (P5) : blocs orientables <nom>_front/_side/_top ; propulseur H2 comme les autres propulseurs.
		createOrientable(generators, ModBlocks.MEDICAL_ROOM);
		createOrientable(generators, ModBlocks.OXYGEN_HYDROGEN_GENERATOR);
		createOrientable(generators, ModBlocks.OXYGEN_TANK);
		createOrientable(generators, ModBlocks.HYDROGEN_TANK);
		createOrientable(generators, ModBlocks.HYDROGEN_ENGINE);
		// Propulseurs à hydrogène (fiches 09 et 09b) : moteurs-fusées (cloche, chambre, turbopompes, platine).
		MultiCellModels.of(ModBlocks.HYDROGEN_THRUSTER).particle("moteur").roles("cloche", "gorge", "moteur").create(generators);
		MultiCellModels.of(ModBlocks.LARGE_HYDROGEN_THRUSTER).particle("corps").roles("cloche_avant", "cloche_col", "cloche_milieu", "corps",
			"echine", "flanc", "gorge", "lueur", "pompe").create(generators);

		// Espace II (P6b) : réacteurs (cœur allumé quand ils produisent), générateur de gravité, émetteurs GPS.
		// Petit réacteur : 2×2×2, le cœur (core) s'allume en marche sur les huit cases. Grand réacteur : 3×3×3, case centrale vide, la
		// ceinture (belt) s'allume en marche sur la couche du milieu ; icône au 1/2 (item --half).
		relief(ModBlocks.SMALL_REACTOR, "core", "desk", "gear").state(ReactorBlock.ACTIVE).create(generators);
		relief(ModBlocks.LARGE_REACTOR, "belt", "desk", "shell").state(ReactorBlock.ACTIVE).create(generators);
		// Générateur de gravité : la couronne est l'avant du modèle ; posé face vers le haut, elle regarde le ciel.
		createRelief(generators, ModBlocks.GRAVITY_GENERATOR, "noyau", "plateau");
		createOrientable(generators, ModBlocks.BEACON);
		createOrientable(generators, ModBlocks.ANTENNA);

		// Interactions entre grilles (P8, lot B) : connecteur (anneau ambre quand il est prêt, vert verrouillé), bloc de fusion (griffes
		// allumées pendant l'alignement), plaque magnétique (collision réduite : squelette au gabarit _frame, semelle et fût en treillis).
		relief(ModBlocks.CONNECTOR, "ring").state(ConnectorBlock.LINK).create(generators);
		relief(ModBlocks.MERGE_BLOCK, "back", "claw").state(MergeBlock.MERGE).create(generators);
		createRelief(generators, ModBlocks.MAGNETIC_PLATE, "coil", "rim");

		// Logique (P9, lot 2) : l'état (en cours, actif, appuyé, allumé) change une pièce du modèle.
		relief(ModBlocks.TIMER_BLOCK, "bezel", "dial").state(TimerBlock.RUNNING).create(generators);
		relief(ModBlocks.SENSOR, "disc", "eye").state(SensorBlock.ACTIVE).create(generators);
		relief(ModBlocks.EVENT_CONTROLLER, "quadrant", "signal").state(EventControllerBlock.ACTIVE).create(generators);
		// Panneau de boutons : appuyé, il n'allume que le dernier bouton (un gabarit par bouton) ; ButtonPanelLayout suit ses rotations.
		relief(ModBlocks.BUTTON_PANEL, "glow", "keys").drawnState("lit", ButtonPanelBlock.PRESSED, ButtonPanelBlock.BUTTON,
			(pressed, button) -> pressed ? Integer.toString(button) : "none").create(generators);
		relief(ModBlocks.INTERIOR_LIGHT, "lentille", "lueur").state(InteriorLightBlock.LIT).create(generators);
		// Outils de vaisseau (P9, lot 3) : tête de travail à l'avant (<nom>_front), platine de convoyeur à l'arrière (_back),
		// carter symétrique sur les quatre autres faces (_side).
		for (Block tool : List.of(ModBlocks.SHIP_DRILL, ModBlocks.SHIP_WELDER, ModBlocks.SHIP_GRINDER)) {
			String side = BuiltInRegistries.BLOCK.getKey(tool).getPath() + "_side";
			createShipPart(generators, tool, side, side);
		}
		// Projecteur de plans (P9, lot 5) : lentille allumée pendant la projection.
		relief(ModBlocks.PROJECTOR, "optic").state(ProjectorBlock.ACTIVE).create(generators);
		// Bloc programmable (P9, lot 6) : écran de code allumé quand le programme est prêt.
		relief(ModBlocks.PROGRAMMABLE_BLOCK, "code", "rack").state(ProgrammableBlock.RUNNING).create(generators);
		// Écrans des programmes (SCREENS_DESIGN) : dalle unie, allumée sur toutes les cases ; le client dessine la page devant elle.
		for (Block screen : List.of(ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2)) {
			relief(screen, "cadre", "dalle", "eteinte").state(TextScreenBlock.LIT).create(generators);
		}

		// Sous-grilles mécaniques (P9, lot 1) : bases et têtes en relief (piston : base encore à six faces, <nom>_front, _back, _side),
		// tube de piston (bloc interne, gabarit écrit à la main template_piston_tube, jamais posé : seul son modèle sert au rendu).
		createRelief(generators, ModBlocks.ROTOR, "crown");
		createRelief(generators, ModBlocks.HINGE, "yoke");
		createShipPart(generators, ModBlocks.PISTON, "piston_side", "piston_side");
		createRelief(generators, ModBlocks.ROTOR_HEAD, "plate");
		createRelief(generators, ModBlocks.HINGE_HEAD, "knuckle", "ring", "tongue");
		createRelief(generators, ModBlocks.PISTON_HEAD, "pad");
		createPistonTube(generators);

		// Roues (WHEELS_DESIGN, lot R1) : carters en relief (moyeu à la face de montage), pièces de rendu (blocs internes sans objet, gabarits écrits par tools/gen_wheel_models.py :
		// template_wheel_1x1/2x2/3x3 à flanc propre à la taille, corps et tige de la jambe ; textures de tools/wheel_textures.py).
		for (WheelSize size : WheelSize.values()) {
			createRelief(generators, ModBlocks.wheelSuspension(size), "coil", "deck", "hub");
			createRenderPart(generators, ModBlocks.wheelPart(size), "template_wheel_" + size.suffix(), new TextureMapping()
				.put(TREAD, blockMaterial("wheel_tread"))
				.put(FLANK, blockMaterial("wheel_side_" + size.suffix())), TREAD, FLANK);
		}
		createRenderPart(generators, ModBlocks.WHEEL_STRUT_PART, "template_wheel_strut", new TextureMapping()
			.put(STRUT, blockMaterial("wheel_strut")), STRUT);
		createRenderPart(generators, ModBlocks.WHEEL_ROD_PART, "template_wheel_rod", new TextureMapping()
			.put(STRUT, blockMaterial("wheel_strut")), STRUT);

		// Armes (P9, lot 4) : bouche à l'avant (<nom>_front), port de convoyeur à l'arrière (_back), carter sur les autres faces ;
		// les tourelles : couronne de la monture à l'avant (face de pose, haut par défaut). Têtes de tourelle et missile : blocs
		// internes dessinés par le client, gabarits écrits à la main (template_turret_head, template_missile_turret_head : caisson
		// à six tubes de la tourelle lance-missiles, 2026-10-22 ; template_missile).
		// Gatling fixe : en relief.
		createRelief(generators, ModBlocks.GATLING_GUN, "ammo", "barrel");
		for (Block weapon : List.of(ModBlocks.MISSILE_LAUNCHER, ModBlocks.GATLING_TURRET, ModBlocks.MISSILE_TURRET)) {
			String side = BuiltInRegistries.BLOCK.getKey(weapon).getPath() + "_side";
			createShipPart(generators, weapon, side, side);
		}
		createRenderPart(generators, ModBlocks.TURRET_HEAD_PART, "template_turret_head", new TextureMapping()
			.put(TextureSlot.FRONT, blockMaterial("gatling_turret_head_front"))
			.put(TextureSlot.SIDE, blockMaterial("gatling_turret_head_side"))
			.put(TextureSlot.BACK, blockMaterial("gatling_turret_head_back")), TextureSlot.FRONT, TextureSlot.SIDE, TextureSlot.BACK);
		createRenderPart(generators, ModBlocks.MISSILE_TURRET_HEAD_PART, "template_missile_turret_head", new TextureMapping()
			.put(TextureSlot.FRONT, blockMaterial("missile_turret_head_front"))
			.put(TextureSlot.SIDE, blockMaterial("missile_turret_head_side"))
			.put(TextureSlot.BACK, blockMaterial("missile_turret_head_back")), TextureSlot.FRONT, TextureSlot.SIDE, TextureSlot.BACK);
		// Têtes des tourelles de 3 × 3 × 3 cases, en deux pièces (blockbench_maquette.py pieces).
		createTurretHead(generators, ModBlocks.GATLING_TURRET_YAW_PART, "gatling_turret_head", "yaw", GATLING_HEAD);
		createTurretHead(generators, ModBlocks.GATLING_TURRET_PITCH_PART, "gatling_turret_head", "pitch", GATLING_HEAD);
		createTurretHead(generators, ModBlocks.MISSILE_TURRET_YAW_PART, "missile_turret_head", "yaw", MISSILE_HEAD);
		createTurretHead(generators, ModBlocks.MISSILE_TURRET_PITCH_PART, "missile_turret_head", "pitch", MISSILE_HEAD);
		createRenderPart(generators, ModBlocks.MISSILE_PART, "template_missile", new TextureMapping().put(BODY, blockMaterial("missile_body")), BODY);
	}

	/**
	 * Bloc d'une case en relief ({@code template_<bloc>_000}) : rôles propres {@code <bloc>_<rôle>}, particule de la tôle commune
	 * {@code se_plate} ; l'état visible s'ajoute avant {@code create}.
	 */
	private static MultiCellModels.Builder relief(Block block, String... roles) {
		return MultiCellModels.of(block).particle("se_plate").roles(roles);
	}

	/** {@link #relief} sans état visible. */
	private static void createRelief(BlockModelGenerators generators, Block block, String... roles) {
		relief(block, roles).create(generators);
	}

	/** Emplacements des têtes de tourelle de 3 × 3 × 3 cases : rôles propres {@code <tête>_<rôle>}, puis matières communes. */
	private static final String[] GATLING_HEAD = {"yoke", "breech", "barrel", "se_plate", "se_dark", "se_chrome", "se_hazard"};
	private static final String[] MISSILE_HEAD = {"basket", "tube", "sensor", "se_plate", "se_dark", "se_hazard"};

	/** Pièce mobile d'une tête de tourelle : gabarit {@code template_<tête>_<pièce>}. */
	private static void createTurretHead(BlockModelGenerators generators, Block block, String head, String piece, String[] roles) {
		TextureMapping textures = new TextureMapping().put(TextureSlot.PARTICLE, blockMaterial("se_plate"));
		List<TextureSlot> slots = new ArrayList<>(List.of(TextureSlot.PARTICLE));
		for (String role : roles) {
			TextureSlot slot = TextureSlot.create(role);
			textures.put(slot, blockMaterial(MultiCellModels.SE_MATERIALS.contains(role) ? role : head + "_" + role));
			slots.add(slot);
		}
		createRenderPart(generators, block, "template_" + head + "_" + piece, textures, slots.toArray(TextureSlot[]::new));
	}

	/** Tube de piston : modèle du gabarit {@code template_piston_tube} (colonne de 6/16) à la texture {@code piston_tube}. */
	private static void createPistonTube(BlockModelGenerators generators) {
		Block block = ModBlocks.PISTON_TUBE_PART;
		TextureSlot tube = TextureSlot.create("tube");
		ModelTemplate template = new ModelTemplate(Optional.of(SpaceCraft.id("block/template_piston_tube")), Optional.empty(), tube);
		Identifier model = template.create(block, new TextureMapping().put(tube, blockMaterial("piston_tube")), generators.modelOutput);
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block, BlockModelGenerators.plainVariant(model)));
	}

	/** Bloc interne de rendu (sans objet, jamais posé) : un seul modèle, enfant d'un gabarit écrit à la main. */
	private static void createRenderPart(BlockModelGenerators generators, Block block, String template, TextureMapping textures,
		TextureSlot... slots) {
		Identifier model = new ModelTemplate(Optional.of(SpaceCraft.id("block/" + template)), Optional.empty(), slots)
			.create(block, textures, generators.modelOutput);
		generators.blockStateOutput.accept(BlockModelGenerators.createSimpleBlock(block, BlockModelGenerators.plainVariant(model)));
	}

	/**
	 * Porte coulissante : un modèle par moitié, par phase et par palier, tourné selon {@code facing} ; la cible {@code open} et le
	 * signal {@code powered} sont ignorés (seule la phase se voit).
	 * <ul>
	 *   <li>Porte de 2 blocs (P7_DESIGN §9.6) : gabarits écrits à la main {@code template_sliding_door_lower_phase0..3} et
	 *       {@code template_sliding_door_upper_phase0..3} (sans les faces de la jonction), textures {@code sliding_door_front_lower}
	 *       / {@code _upper} et {@code sliding_door_side_lower} / {@code _upper}, dessinées d'un seul tenant sur deux blocs :
	 *       panneau et montants continus, sans couture au milieu ; dessus et dessous {@code sliding_door_top}.</li>
	 *   <li>Ancienne porte d'une case ({@code half=single}) : gabarits et textures d'avant, inchangés.</li>
	 * </ul>
	 * Paliers : textures suffixées, treillis pour le squelette. L'objet est une icône plate de la porte entière (comme une porte
	 * vanilla), texture {@code item/sliding_door}.
	 */
	private static void createSlidingDoor(BlockModelGenerators generators) {
		Block block = ModBlocks.SLIDING_DOOR;
		TextureMapping frame = new TextureMapping()
			.put(TextureSlot.FRONT, FRAME_TEXTURE)
			.put(TextureSlot.SIDE, FRAME_TEXTURE)
			.put(TextureSlot.TOP, FRAME_TEXTURE);
		int phases = SlidingDoorBlock.OPEN_PHASE + 1;
		Identifier[][][] models = new Identifier[DoorHalf.values().length][BuildStage.values().length][phases];
		for (DoorHalf half : DoorHalf.values()) {
			String kind = half == DoorHalf.SINGLE ? "" : "_" + half.getSerializedName();
			TextureMapping base = new TextureMapping()
				.put(TextureSlot.FRONT, blockMaterial("sliding_door_front" + kind))
				.put(TextureSlot.SIDE, blockMaterial("sliding_door_side" + kind))
				.put(TextureSlot.TOP, blockMaterial("sliding_door_top"));
			for (int phase = 0; phase < phases; phase++) {
				ModelTemplate template = new ModelTemplate(Optional.of(SpaceCraft.id("block/template_sliding_door" + kind + "_phase" + phase)),
					Optional.empty(), TextureSlot.FRONT, TextureSlot.SIDE, TextureSlot.TOP);
				for (BuildStage stage : BuildStage.values()) {
					String stageSuffix = stage == BuildStage.COMPLETE ? "" : "_" + stage.getSerializedName();
					TextureMapping textures = switch (stage) {
						case COMPLETE -> base;
						case FRAME -> frame;
						default -> suffixed(base, stageSuffix);
					};
					models[half.ordinal()][stage.ordinal()][phase] = template.createWithSuffix(block, kind + "_phase" + phase + stageSuffix, textures,
						generators.modelOutput);
				}
			}
		}
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block)
			.with(PropertyDispatch.initial(BuildStage.PROPERTY, SlidingDoorBlock.PHASE, SlidingDoorBlock.HALF)
				.generate((stage, phase, half) -> BlockModelGenerators.plainVariant(models[half.ordinal()][stage.ordinal()][phase])))
			.with(FACING));
		generators.registerSimpleFlatItemModel(block.asItem());
	}

	/**
	 * Porte de hangar : un modèle par phase et par rangée (gabarits écrits à la main {@code template_hangar_door_phase0..3} et,
	 * pour la rangée du caisson, {@code template_hangar_door_housing_phase0..3} ; emplacements {@code front}, {@code side},
	 * {@code top}, {@code housing}) et par palier, tourné selon {@code facing} ; la cible {@code open} est ignorée.
	 */
	private static void createHangarDoor(BlockModelGenerators generators) {
		Block block = ModBlocks.HANGAR_DOOR;
		TextureMapping base = new TextureMapping()
			.put(TextureSlot.FRONT, blockMaterial("hangar_door_front"))
			.put(TextureSlot.SIDE, blockMaterial("hangar_door_side"))
			.put(TextureSlot.TOP, blockMaterial("hangar_door_top"))
			.put(HOUSING, blockMaterial("hangar_door_housing"));
		TextureMapping frame = new TextureMapping()
			.put(TextureSlot.FRONT, FRAME_TEXTURE)
			.put(TextureSlot.SIDE, FRAME_TEXTURE)
			.put(TextureSlot.TOP, FRAME_TEXTURE)
			.put(HOUSING, FRAME_TEXTURE);
		int phases = SlidingDoorBlock.OPEN_PHASE + 1;
		Identifier[][][] models = new Identifier[BuildStage.values().length][phases][2];
		for (int phase = 0; phase < phases; phase++) {
			for (int housing = 0; housing < 2; housing++) {
				String kind = housing == 1 ? "_housing" : "";
				ModelTemplate template = new ModelTemplate(Optional.of(SpaceCraft.id("block/template_hangar_door" + kind + "_phase" + phase)),
					Optional.empty(), TextureSlot.FRONT, TextureSlot.SIDE, TextureSlot.TOP, HOUSING);
				for (BuildStage stage : BuildStage.values()) {
					String stageSuffix = stage == BuildStage.COMPLETE ? "" : "_" + stage.getSerializedName();
					TextureMapping textures = switch (stage) {
						case COMPLETE -> base;
						case FRAME -> frame;
						default -> suffixed(base, stageSuffix);
					};
					models[stage.ordinal()][phase][housing] = template.createWithSuffix(block, kind + "_phase" + phase + stageSuffix, textures,
						generators.modelOutput);
				}
			}
		}
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block)
			.with(PropertyDispatch.initial(BuildStage.PROPERTY, SlidingDoorBlock.PHASE, HangarDoorBlock.HOUSING)
				.generate((stage, phase, housing) -> BlockModelGenerators.plainVariant(models[stage.ordinal()][phase][housing ? 1 : 0])))
			.with(FACING));
		generators.registerSimpleItemModel(block, models[BuildStage.COMPLETE.ordinal()][0][1]);
	}

	/**
	 * Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : gabarit écrit à la main {@code template_hangar_shutter} (cube : {@code front}
	 * sur les faces de la normale, {@code side} sur celles de la largeur, {@code slot} sur la face de sortie, {@code top} côté
	 * support), un modèle par palier (textures suffixées, treillis pour le squelette), tourné selon l'orientation par les quadrants
	 * de {@code ShutterOrientation#toShape} ; {@code open} et {@code powered} ne se voient pas. Objet : icône plate.
	 */
	private static void createHangarShutter(BlockModelGenerators generators) {
		Block block = ModBlocks.HANGAR_SHUTTER;
		ModelTemplate template = new ModelTemplate(Optional.of(SpaceCraft.id("block/template_hangar_shutter")), Optional.empty(),
			TextureSlot.FRONT, TextureSlot.SIDE, TextureSlot.TOP, SLOT);
		TextureMapping base = new TextureMapping()
			.put(TextureSlot.FRONT, blockMaterial("hangar_shutter_front"))
			.put(TextureSlot.SIDE, blockMaterial("hangar_shutter_side"))
			.put(TextureSlot.TOP, blockMaterial("hangar_shutter_top"))
			.put(SLOT, blockMaterial("hangar_shutter_slot"));
		TextureMapping frame = new TextureMapping().put(TextureSlot.FRONT, FRAME_TEXTURE).put(TextureSlot.SIDE, FRAME_TEXTURE)
			.put(TextureSlot.TOP, FRAME_TEXTURE).put(SLOT, FRAME_TEXTURE);
		Map<BuildStage, Identifier> models = new EnumMap<>(BuildStage.class);
		for (BuildStage stage : BuildStage.values()) {
			String suffix = stage == BuildStage.COMPLETE ? "" : "_" + stage.getSerializedName();
			TextureMapping textures = switch (stage) {
				case COMPLETE -> base;
				case FRAME -> frame;
				default -> suffixed(base, suffix);
			};
			models.put(stage, template.createWithSuffix(block, suffix, textures, generators.modelOutput));
		}
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block)
			.with(PropertyDispatch.initial(BuildStage.PROPERTY, HangarShutterBlock.ORIENTATION)
				.generate((stage, orientation) -> rotated(BlockModelGenerators.plainVariant(models.get(stage)), orientation.toShape().modelRotation()))));
		generators.registerSimpleFlatItemModel(block.asItem());
	}

	/**
	 * Rideau de la porte de hangar à caisson : gabarits écrits à la main {@code template_hangar_shutter_curtain_extent1..4}
	 * (panneau de 4/16 déroulé sur {@code extent} quarts depuis le haut du modèle, barre de joint au bord mobile), un modèle par
	 * avancement et par palier, tourné selon l'orientation ; l'indice ({@code index}) ne se voit pas.
	 */
	private static void createHangarShutterCurtain(BlockModelGenerators generators) {
		Block block = ModBlocks.HANGAR_SHUTTER_CURTAIN;
		TextureMapping base = new TextureMapping()
			.put(CURTAIN, blockMaterial("hangar_shutter_curtain"))
			.put(EDGE, blockMaterial("hangar_shutter_curtain_edge"))
			.put(SEAL, blockMaterial("hangar_shutter_seal"));
		TextureMapping frame = new TextureMapping().put(CURTAIN, FRAME_TEXTURE).put(EDGE, FRAME_TEXTURE).put(SEAL, FRAME_TEXTURE);
		int extents = HangarShutterCurtainBlock.FULL;
		Identifier[][] models = new Identifier[BuildStage.values().length][extents + 1];
		for (int extent = 1; extent <= extents; extent++) {
			ModelTemplate template = new ModelTemplate(Optional.of(SpaceCraft.id("block/template_hangar_shutter_curtain_extent" + extent)),
				Optional.empty(), CURTAIN, EDGE, SEAL);
			for (BuildStage stage : BuildStage.values()) {
				String suffix = stage == BuildStage.COMPLETE ? "" : "_" + stage.getSerializedName();
				TextureMapping textures = switch (stage) {
					case COMPLETE -> base;
					case FRAME -> frame;
					default -> suffixed(base, suffix);
				};
				models[stage.ordinal()][extent] = template.createWithSuffix(block, "_extent" + extent + suffix, textures, generators.modelOutput);
			}
		}
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block)
			.with(PropertyDispatch.initial(BuildStage.PROPERTY, HangarShutterCurtainBlock.ORIENTATION, HangarShutterCurtainBlock.EXTENT)
				.generate((stage, orientation, extent) -> rotated(BlockModelGenerators.plainVariant(models[stage.ordinal()][extent]),
					orientation.toShape().modelRotation()))));
	}

	/**
	 * Panneau solaire (FACING_ROLL_DESIGN, annexe « Panneaux solaires ») : modèles des paliers ({@code cube_bottom_top}, cellules
	 * dessus), tournés par les quadrants de chaque valeur de {@link SolarPanelBlock#ORIENTATION} ({@code ShapeOrientation#modelRotation},
	 * sans {@code uvlock}). {@code north_up} n'a aucune rotation : la variante des panneaux posés avant l'orientation, mêmes modèles.
	 */
	private static void createSolarPanel(BlockModelGenerators generators, Block block, TextureMapping textures) {
		Map<BuildStage, Identifier> models = stagedModels(generators, block, ModelTemplates.CUBE_BOTTOM_TOP, textures);
		acceptStaged(generators, models, MultiVariantGenerator.dispatch(block).with(stageDispatch(models))
			.with(PropertyDispatch.modify(SolarPanelBlock.ORIENTATION).generate(orientation -> rotation(orientation.modelRotation()))));
	}

	/** Rotation par des quadrants (x, y, z) ({@code ShapeOrientation#modelRotation}), rotations nulles omises. */
	private static VariantMutator rotation(Quadrant[] rotation) {
		VariantMutator result = BlockModelGenerators.NOP;
		if (rotation[0] != Quadrant.R0) {
			result = result.then(VariantMutator.X_ROT.withValue(rotation[0]));
		}
		if (rotation[1] != Quadrant.R0) {
			result = result.then(VariantMutator.Y_ROT.withValue(rotation[1]));
		}
		if (rotation[2] != Quadrant.R0) {
			result = result.then(VariantMutator.Z_ROT.withValue(rotation[2]));
		}
		return result;
	}

	/** Variante tournée par des quadrants (x, y, z) ({@code ShapeOrientation#modelRotation}), rotations nulles omises. */
	private static MultiVariant rotated(MultiVariant variant, Quadrant[] rotation) {
		MultiVariant result = variant;
		if (rotation[0] != Quadrant.R0) {
			result = result.with(VariantMutator.X_ROT.withValue(rotation[0]));
		}
		if (rotation[1] != Quadrant.R0) {
			result = result.with(VariantMutator.Y_ROT.withValue(rotation[1]));
		}
		if (rotation[2] != Quadrant.R0) {
			result = result.with(VariantMutator.Z_ROT.withValue(rotation[2]));
		}
		return result;
	}

	// --- Paliers de construction (P4) -------------------------------------------------------------

	/**
	 * Bloc orienté d'un seul gabarit avec ses paliers, tourné selon {@code SEBlock#FACING} (et {@code SEBlock#ROLL} :
	 * {@link #orientationDispatch}).
	 */
	private static void createStaged(BlockModelGenerators generators, Block block, ModelTemplate template, TextureMapping textures) {
		Map<BuildStage, Identifier> models = stagedModels(generators, block, template, textures);
		acceptStaged(generators, models, MultiVariantGenerator.dispatch(block).with(stageDispatch(models)).with(orientationDispatch(block)));
	}

	/**
	 * États d'un cube tourné : levier L2 des blocs en relief ({@link MultiCellPartGenerator}), chaque palier cuit une fois et tourné à la
	 * demande au lieu de 24 fois ; même rendu au bit près ({@code L2EquivalenceClientGameTest}). Le squelette commun reste vanilla.
	 */
	private static void acceptStaged(BlockModelGenerators generators, Map<BuildStage, Identifier> models, BlockModelDefinitionGenerator states) {
		Set<Identifier> lazy = new LinkedHashSet<>(models.values());
		lazy.remove(FRAME_MODEL);
		generators.blockStateOutput.accept(MultiCellModels.LAZY_ROTATION ? new MultiCellPartGenerator(states, lazy) : states);
	}

	/**
	 * Rotation d'un bloc selon ses propriétés : 24 orientations ({@link #FACING_ROLL}) s'il porte le roulis, les six faces
	 * ({@link #FACING}), ou les quatre faces de montage d'une suspension ({@link #MOUNT}) ; null s'il n'est pas orientable.
	 */
	static @Nullable PropertyDispatch<VariantMutator> orientationDispatch(Block block) {
		BlockState state = block.defaultBlockState();
		return state.hasProperty(SEBlock.ROLL) ? FACING_ROLL : state.hasProperty(SEBlock.FACING) ? FACING
			: block instanceof WheelSuspensionBlock ? MOUNT : null;
	}

	/**
	 * Modèles des quatre paliers : complet = modèle habituel du bloc ; partiel et endommagé = même gabarit, textures
	 * suffixées ; squelette = cube du treillis commun.
	 */
	private static Map<BuildStage, Identifier> stagedModels(BlockModelGenerators generators, Block block, ModelTemplate template,
		TextureMapping textures) {
		Map<BuildStage, Identifier> models = new EnumMap<>(BuildStage.class);
		models.put(BuildStage.COMPLETE, template.create(block, textures, generators.modelOutput));
		models.put(BuildStage.PARTIAL, template.createWithSuffix(block, "_partial", suffixed(textures, "_partial"), generators.modelOutput));
		models.put(BuildStage.DAMAGED, template.createWithSuffix(block, "_damaged", suffixed(textures, "_damaged"), generators.modelOutput));
		models.put(BuildStage.FRAME, FRAME_MODEL);
		return models;
	}

	private static PropertyDispatch<MultiVariant> stageDispatch(Map<BuildStage, Identifier> models) {
		return PropertyDispatch.initial(BuildStage.PROPERTY).generate(stage -> BlockModelGenerators.plainVariant(models.get(stage)));
	}

	/**
	 * Mêmes emplacements, textures dérivées {@code <texture><suffixe>} (translucide forcé conservé). {@code updateSlots}
	 * modifie la table en place : on travaille sur une copie ({@code copyAndUpdate} copie ; l'emplacement factice qu'il
	 * ajoute est ignoré des gabarits, qui ne lisent que leurs emplacements requis).
	 */
	private static TextureMapping suffixed(TextureMapping textures, String suffix) {
		return textures.copyAndUpdate(COPY_SLOT, FRAME_TEXTURE)
			.updateSlots((slot, material) -> new Material(material.sprite().withSuffix(suffix), material.forceTranslucent()));
	}

	/** Gabarit écrit à la main d'une forme d'armure ({@code models/block/template_armor_<forme>.json}), emplacement {@code all}. */
	private static ModelTemplate armorTemplate(ArmorShape shape) {
		return new ModelTemplate(Optional.of(SpaceCraft.id("block/template_armor_" + shape.id())), Optional.empty(), TextureSlot.ALL);
	}

	/** Modèle du squelette d'une forme (treillis), commun à tous les matériaux. */
	private static Identifier armorFrameModel(ArmorShape shape) {
		return SpaceCraft.id("block/armor_" + shape.id() + "_frame");
	}

	/** Textures du cube d'un matériau d'armure ; vitre : translucide forcé. */
	private static TextureMapping armorTextures(ArmorMaterial material) {
		TextureMapping textures = TextureMapping.cube(blockMaterial(material.texture()));
		return material.translucent() ? textures.forceAllTranslucent() : textures;
	}

	/**
	 * États à textures connectées ({@code ConnectedStatesGenerator}) : les paliers complet et endommagé passent aux tuiles de leur texture
	 * ({@code textures/block/connected}, {@code tools/gen_textures.py}) ; partiel et squelette restent des variantes vanilla.
	 */
	private static BlockModelDefinitionGenerator connected(BlockModelDefinitionGenerator states, ArmorMaterial material, Map<BuildStage, Identifier> models) {
		return new ConnectedStatesGenerator(states, Map.of(models.get(BuildStage.COMPLETE), connectedTiles(material, ""),
			models.get(BuildStage.DAMAGED), connectedTiles(material, "_damaged")));
	}

	/** Tuiles d'un matériau à un palier ; la vitre, déjà bleue, a en plus des tuiles neutres pour la peinture. */
	private static ConnectedStatesGenerator.Tiles connectedTiles(ArmorMaterial material, String stage) {
		Identifier prefix = SpaceCraft.id("block/connected/" + material.texture());
		return new ConnectedStatesGenerator.Tiles(new Material(prefix.withSuffix(stage), material.translucent()), material == ArmorMaterial.WINDOW
			? Optional.of(new Material(prefix.withSuffix("_painted" + stage), true)) : Optional.empty());
	}

	/** Cube d'armure ou de vitre : un modèle par palier, complet et endommagé raccordés à leurs voisins. */
	private static void createArmorCube(BlockModelGenerators generators, ArmorMaterial material) {
		Block block = ModBlocks.armorBlock(material);
		Map<BuildStage, Identifier> models = stagedModels(generators, block, ModelTemplates.CUBE_ALL, armorTextures(material));
		generators.blockStateOutput.accept(connected(MultiVariantGenerator.dispatch(block).with(stageDispatch(models)), material, models));
	}

	/**
	 * Forme d'armure : complet, partiel et endommagé = gabarit de la forme avec la texture du cube du matériau et ses dérivées,
	 * squelette = même forme en treillis ; vitre : translucide forcé, comme son cube ; chaque état tourne le modèle canonique par les quadrants x/y/z de son orientation
	 * ({@code ShapeOrientation#modelRotation}, z compris : les 24 orientations sont exprimables).
	 */
	private static void createArmorShape(BlockModelGenerators generators, ArmorMaterial material, ArmorShape shape) {
		Block block = ModBlocks.armorShape(material, shape);
		ModelTemplate template = armorTemplate(shape);
		TextureMapping textures = armorTextures(material);
		Map<BuildStage, Identifier> models = new EnumMap<>(BuildStage.class);
		models.put(BuildStage.COMPLETE, template.create(block, textures, generators.modelOutput));
		models.put(BuildStage.PARTIAL, template.createWithSuffix(block, "_partial", suffixed(textures, "_partial"), generators.modelOutput));
		models.put(BuildStage.DAMAGED, template.createWithSuffix(block, "_damaged", suffixed(textures, "_damaged"), generators.modelOutput));
		models.put(BuildStage.FRAME, armorFrameModel(shape));
		generators.blockStateOutput.accept(connected(MultiVariantGenerator.dispatch(block).with(PropertyDispatch.initial(BuildStage.PROPERTY, ArmorShapeBlock.ORIENTATION)
			.generate((stage, orientation) -> {
				MultiVariant variant = BlockModelGenerators.plainVariant(models.get(stage));
				Quadrant[] rotation = orientation.modelRotation();
				if (rotation[0] != Quadrant.R0) {
					variant = variant.with(VariantMutator.X_ROT.withValue(rotation[0]));
				}
				if (rotation[1] != Quadrant.R0) {
					variant = variant.with(VariantMutator.Y_ROT.withValue(rotation[1]));
				}
				if (rotation[2] != Quadrant.R0) {
					variant = variant.with(VariantMutator.Z_ROT.withValue(rotation[2]));
				}
				return variant;
			})), material, models));
		generators.registerSimpleItemModel(block, models.get(BuildStage.COMPLETE));
	}

	/**
	 * Pente d'armure : modèles d'escalier vanilla (droit, intérieur, extérieur) pour chaque palier, le squelette compris
	 * (escalier en treillis : la forme reste lisible) ; rotations et verrouillage UV comme {@code createStairs}.
	 */
	private static void createSlope(BlockModelGenerators generators) {
		Block block = ModBlocks.LIGHT_ARMOR_SLOPE;
		TextureMapping base = TextureMapping.cube(blockMaterial("light_armor_block"));
		Map<BuildStage, MultiVariant[]> models = new EnumMap<>(BuildStage.class);
		for (BuildStage stage : BuildStage.values()) {
			String suffix = stage == BuildStage.COMPLETE ? "" : "_" + stage.getSerializedName();
			TextureMapping textures = switch (stage) {
				case COMPLETE -> base;
				case FRAME -> TextureMapping.cube(FRAME_TEXTURE);
				default -> suffixed(base, suffix);
			};
			models.put(stage, new MultiVariant[]{
				BlockModelGenerators.plainVariant(ModelTemplates.STAIRS_INNER.createWithSuffix(block, suffix, textures, generators.modelOutput)),
				BlockModelGenerators.plainVariant(ModelTemplates.STAIRS_STRAIGHT.createWithSuffix(block, suffix, textures, generators.modelOutput)),
				BlockModelGenerators.plainVariant(ModelTemplates.STAIRS_OUTER.createWithSuffix(block, suffix, textures, generators.modelOutput))});
		}
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block).with(PropertyDispatch.initial(BuildStage.PROPERTY,
				StairBlock.FACING, StairBlock.HALF, StairBlock.SHAPE)
			.generate((stage, facing, half, shape) -> stairVariant(models.get(stage), facing, half, shape))));
		generators.registerSimpleItemModel(block, ModelLocationUtils.getModelLocation(block));
	}

	/**
	 * Variante d'escalier, règle de {@code BlockModelGenerators#createStairs} : rotation de base selon l'orientation (est
	 * 0°, sud 90°, ouest 180°, nord 270°), −90° pour les formes « gauche » posées en bas, +90° pour les formes « droite »
	 * posées en haut (retournées de 180° autour de X).
	 */
	private static MultiVariant stairVariant(MultiVariant[] models, Direction facing, Half half, StairsShape shape) {
		MultiVariant model = switch (shape) {
			case STRAIGHT -> models[1];
			case INNER_LEFT, INNER_RIGHT -> models[0];
			case OUTER_LEFT, OUTER_RIGHT -> models[2];
		};
		int rotation = switch (facing) {
			case SOUTH -> 90;
			case WEST -> 180;
			case NORTH -> 270;
			default -> 0;
		};
		boolean left = shape == StairsShape.INNER_LEFT || shape == StairsShape.OUTER_LEFT;
		boolean right = shape == StairsShape.INNER_RIGHT || shape == StairsShape.OUTER_RIGHT;
		if (half == Half.BOTTOM && left) {
			rotation -= 90;
		} else if (half == Half.TOP && right) {
			rotation += 90;
		}
		rotation = Math.floorMod(rotation, 360);
		if (half == Half.TOP) {
			model = model.with(BlockModelGenerators.X_ROT_180);
		}
		model = switch (rotation) {
			case 90 -> model.with(BlockModelGenerators.Y_ROT_90);
			case 180 -> model.with(BlockModelGenerators.Y_ROT_180);
			case 270 -> model.with(BlockModelGenerators.Y_ROT_270);
			default -> model;
		};
		return half == Half.TOP || rotation != 0 ? model.with(BlockModelGenerators.UV_LOCK) : model;
	}


	/**
	 * Successeurs à la vraie taille des anciens blocs d'une case (BLOCS_GRANDE_TAILLE_DESIGN) : gabarits au nouvel identifiant
	 * ({@code template_oxygen_tank_1x2x1_<ijk>}, découpés depuis {@code tools/maquettes/<nouvel id>.json}), textures au nom de l'ancien.
	 * Ceux dont le lot n'est pas fait gardent des gabarits de débogage ({@code multicell_models.py debug}).
	 */
	private static void createSized(BlockModelGenerators generators) {
		Set<Block> done = new HashSet<>();
		sized(done, ModBlocks.OXYGEN_TANK_1X2X1).particle("se_plate").roles("shell", "fittings").create(generators);
		sized(done, ModBlocks.HYDROGEN_TANK_1X2X1).particle("se_plate").roles("shell", "gear").create(generators);
		sized(done, ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1).particle("se_plate").roles("ice", "hopper", "cell").create(generators);
		sized(done, ModBlocks.HYDROGEN_ENGINE_1X1X2).particle("se_plate").roles("console", "block", "cooler").create(generators);
		sized(done, ModBlocks.BEACON_1X2X1).particle("se_plate").roles("borne", "phare").create(generators);
		sized(done, ModBlocks.ANTENNA_1X6X2).particle("se_plate").roles("coffre", "radio").create(generators);
		sized(done, ModBlocks.MEDICAL_ROOM_2X1X2).particle("se_plate").roles("scan", "poste").create(generators);
		sized(done, ModBlocks.SOLAR_PANEL_4X2X1).particle("cells").roles("cells", "rear").create(generators);
		sized(done, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1).particle("cells").roles("cells", "rear").create(generators);
		sized(done, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3).particle("se_plate").roles("gear", "skin", "wall", "leaf").create(generators);
		sized(done, ModBlocks.SHIP_DRILL_1X1X3).particle("se_plate").roles("bit", "motor").create(generators);
		sized(done, ModBlocks.SHIP_WELDER_1X1X2).particle("se_plate").roles("torch", "bottle").create(generators);
		sized(done, ModBlocks.SHIP_GRINDER_1X1X2).particle("se_plate").roles("disc", "guard").create(generators);
		sized(done, ModBlocks.MISSILE_LAUNCHER_1X1X2).particle("se_plate").roles("pod", "tube").create(generators);
		sized(done, ModBlocks.LANDING_GEAR_1X3X2).particle("se_plate").roles("sole", "leg", "strut").create(generators);
		sized(done, ModBlocks.PISTON_1X1X2).particle("se_plate").roles("sleeve", "gland").create(generators);
		sized(done, ModBlocks.GATLING_TURRET_3X3X3).particle("se_plate").roles("base").itemPieces("gatling_turret_head", GATLING_HEAD).create(generators);
		sized(done, ModBlocks.MISSILE_TURRET_3X3X3).particle("se_plate").roles("base").itemPieces("missile_turret_head", MISSILE_HEAD).create(generators);
		for (Block block : ModBlocks.SIZED) {
			if (!done.contains(block)) {
				MultiCellModels.createDebug(generators, block);
			}
		}
	}

	private static MultiCellModels.Builder sized(Set<Block> done, Block block) {
		done.add(block);
		return MultiCellModels.of(block);
	}

	/** Train d'atterrissage : patin (landing_gear_front) sur la face avant, landing_gear_side sur les autres faces. */
	private static void createLandingGear(BlockModelGenerators generators) {
		Block block = ModBlocks.LANDING_GEAR;
		Material side = new Material(SpaceCraft.id("block/landing_gear_side"));
		TextureMapping textures = new TextureMapping()
			.put(TextureSlot.FRONT, new Material(SpaceCraft.id("block/landing_gear_front")))
			.put(TextureSlot.SIDE, side)
			.put(TextureSlot.TOP, side);
		createStaged(generators, block, ModelTemplates.CUBE_ORIENTABLE, textures);
	}

	/**
	 * Bloc orienté à six faces distinctes : {@code <nom>_front} au nord (face avant), {@code <nom>_back} au sud, les
	 * côtés et le dessus/dessous donnés ; tourné selon {@code facing} comme les autres blocs orientables.
	 */
	private static void createShipPart(BlockModelGenerators generators, Block block, String top, String bottom) {
		String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
		Material side = blockMaterial(name + "_side");
		TextureMapping textures = new TextureMapping()
			.put(TextureSlot.PARTICLE, side)
			.put(TextureSlot.NORTH, blockMaterial(name + "_front"))
			.put(TextureSlot.SOUTH, blockMaterial(name + "_back"))
			.put(TextureSlot.EAST, side)
			.put(TextureSlot.WEST, side)
			.put(TextureSlot.UP, blockMaterial(top))
			.put(TextureSlot.DOWN, blockMaterial(bottom));
		createStaged(generators, block, ModelTemplates.CUBE, textures);
	}

	private static Material blockMaterial(String texture) {
		return new Material(SpaceCraft.id("block/" + texture));
	}

	/** Bloc orientable {@code <nom>_front/_side/_top}, avec ses paliers. */
	private static void createOrientable(BlockModelGenerators generators, Block block) {
		createStaged(generators, block, ModelTemplates.CUBE_ORIENTABLE, TextureMapping.orientableCubeOnlyTop(block));
	}

	/**
	 * Multipart : noyau + un bras par connexion (modèles écrits à la main, texture conveyor_tube), un jeu par palier : les
	 * paliers non complets sont des enfants des modèles écrits à la main dont seule la texture {@code #tube} change.
	 */
	private static void createConveyorTube(BlockModelGenerators generators) {
		Block block = ModBlocks.CONVEYOR_TUBE;
		MultiPartGenerator multipart = MultiPartGenerator.multiPart(block);
		for (BuildStage stage : BuildStage.values()) {
			String texture = switch (stage) {
				case COMPLETE -> null;
				case FRAME -> FRAME_TEXTURE.sprite().toString();
				default -> SpaceCraft.id("block/conveyor_tube_" + stage.getSerializedName()).toString();
			};
			MultiVariant core = BlockModelGenerators.plainVariant(tubePart(generators, "conveyor_tube_core", stage, texture));
			MultiVariant arm = BlockModelGenerators.plainVariant(tubePart(generators, "conveyor_tube_arm", stage, texture));
			multipart.with(BlockModelGenerators.condition().term(BuildStage.PROPERTY, stage), core);
			for (Map.Entry<Direction, BooleanProperty> entry : ConveyorTubeBlock.PROPERTY_BY_DIRECTION.entrySet()) {
				multipart.with(BlockModelGenerators.condition().term(entry.getValue(), true).term(BuildStage.PROPERTY, stage),
					arm.with(ARM_ROTATION.get(entry.getKey())));
			}
		}
		generators.blockStateOutput.accept(multipart);
		generators.registerSimpleItemModel(block, SpaceCraft.id("block/conveyor_tube_inventory"));
	}

	/** Générateur de bouclier : cage allumée ou éteinte, son cœur est dessiné par le client. */
	private static void createShieldGenerator(BlockModelGenerators generators) {
		Block block = ModBlocks.SHIELD_GENERATOR;
		generators.blockStateOutput.accept(MultiVariantGenerator.dispatch(block)
			.with(PropertyDispatch.initial(BuildStage.PROPERTY, ShieldGeneratorBlock.LIT).generate((stage, lit) -> {
				String state = lit ? "_on" : "_off";
				return BlockModelGenerators.plainVariant(switch (stage) {
					case FRAME -> SpaceCraft.id("block/construction_frame");
					case PARTIAL -> SpaceCraft.id("block/shield_generator_partial");
					case COMPLETE -> SpaceCraft.id("block/shield_generator" + state);
					case DAMAGED -> SpaceCraft.id("block/shield_generator_damaged" + state);
				});
			})));
		generators.registerSimpleItemModel(block, SpaceCraft.id("block/shield_generator_item"));
	}

	/**
	 * Cadre de champ de force : une coque selon ses quatre raccords, puis son tube, d'une seule pièce entre deux cadres opposés, sinon un
	 * nœud et un bras (ou une bande) par côté.
	 */
	private static void createForceFieldFrame(BlockModelGenerators generators) {
		Block block = ModBlocks.FORCE_FIELD_FRAME;
		BooleanProperty[] links = ForceFieldFrameBlock.LINKS;
		MultiPartGenerator multipart = MultiPartGenerator.multiPart(block);
		multipart.with(BlockModelGenerators.condition().term(BuildStage.PROPERTY, BuildStage.FRAME), forceField("../construction_frame"));
		multipart.with(BlockModelGenerators.condition().term(BuildStage.PROPERTY, BuildStage.PARTIAL), forceField("../force_field_frame_partial"));
		for (Direction.Axis axis : Direction.Axis.values()) {
			Direction[] sides = ForceFieldPlane.sides(axis);
			String name = axis.getSerializedName();
			for (BuildStage stage : List.of(BuildStage.COMPLETE, BuildStage.DAMAGED)) {
				String worn = stage == BuildStage.DAMAGED ? "_damaged" : "";
				for (int n = 0; n < 16; n++) {
					multipart.with(BlockModelGenerators.condition().term(BuildStage.PROPERTY, stage).term(ForceFieldFrameBlock.AXIS, axis)
						.term(links[0], (n & 1) != 0).term(links[1], (n & 2) != 0).term(links[2], (n & 4) != 0).term(links[3], (n & 8) != 0),
						forceField("frame_" + name + "_" + (n < 10 ? "0" : "") + n + worn));
				}
				for (int side = 0; side < 4; side++) {
					// Chaque flanc ne dépend que des deux raccords qui le bordent.
					int first = side < 2 ? 2 : 0;
					for (int k = 0; k < 4; k++) {
						multipart.with(BlockModelGenerators.condition().term(BuildStage.PROPERTY, stage).term(ForceFieldFrameBlock.AXIS, axis)
							.term(links[first], (k & 1) != 0).term(links[first + 1], (k & 2) != 0),
							forceField("frame_" + name + "_" + sides[side].getSerializedName() + "_" + k + worn));
					}
				}
				for (boolean lit : new boolean[] {true, false}) {
					String glow = !lit ? "_off" : stage == BuildStage.DAMAGED ? "_broken" : "";
					for (int n = 0; n < 16; n++) {
						Supplier<ConditionBuilder> joined = linked(stage, axis, lit, n);
						if (n == 3 || n == 12) {
							multipart.with(joined.get(), forceField("neon_" + name + "_line_" + sides[n == 3 ? 0 : 2].getAxis().getSerializedName() + glow));
							continue;
						}
						multipart.with(joined.get(), forceField("neon_" + name + "_hub" + glow));
						for (int side = 0; side < 4; side++) {
							multipart.with(joined.get(), forceField("neon_" + name + ((n >> side & 1) != 0 ? "_arm_" : "_strip_") + sides[side].getSerializedName() + glow));
						}
					}
				}
			}
		}
		generators.blockStateOutput.accept(multipart);
		generators.registerSimpleItemModel(block, SpaceCraft.id("block/force_field_frame_item"));
	}

	private static Supplier<ConditionBuilder> linked(BuildStage stage, Direction.Axis axis, boolean lit, int links) {
		return () -> {
			ConditionBuilder condition = BlockModelGenerators.condition().term(BuildStage.PROPERTY, stage).term(ForceFieldFrameBlock.AXIS, axis)
				.term(ForceFieldFrameBlock.LIT, lit);
			for (int i = 0; i < 4; i++) {
				condition.term(ForceFieldFrameBlock.LINKS[i], (links >> i & 1) != 0);
			}
			return condition;
		};
	}

	private static MultiVariant forceField(String model) {
		return BlockModelGenerators.plainVariant(SpaceCraft.id(model.startsWith("../") ? "block/" + model.substring(3) : "block/force_field/" + model));
	}

	@Override
	public void generateItemModels(ItemModelGenerators generators) {
		for (OreType ore : OreType.values()) {
			generators.generateFlatItem(ModItems.raw(ore), ModelTemplates.FLAT_ITEM);
			generators.generateFlatItem(ModItems.refined(ore), ModelTemplates.FLAT_ITEM);
		}
		generators.generateFlatItem(ModItems.REFINED_GRAVEL, ModelTemplates.FLAT_ITEM);
		ModItems.COMPONENTS.forEach(item -> generators.generateFlatItem(item, ModelTemplates.FLAT_ITEM));
		// Outils tenus en main : textures spacecraft:item/<nom>.
		generators.generateFlatItem(ModItems.GRID_CONVERTER, HANDHELD_DEVICE);
		ModItems.CONSTRUCTION_TOOLS.forEach(item -> generators.generateFlatItem(item, item == ModItems.CONSTRUCTION_TOOL ? HANDHELD_DEVICE : HANDHELD_GUN));
		// Pistolet à peinture : modèle écrit à la main (tenue de SC Painter), réservoir à la couleur choisie.
		PaintGunClient.registerTint();
		generators.itemModelOutput.accept(ModItems.PAINT_GUN, ItemModelUtils.tintedModel(ModelLocationUtils.getModelLocation(ModItems.PAINT_GUN),
			ItemModelUtils.constantTint(-1), new PaintGunTint()));
		// Raccourci de construction : icône du bloc choisi dans l'interface, modèle de l'outil de construction ailleurs.
		ConstructionShortcutItemModel.register();
		generators.itemModelOutput.accept(ModItems.CONSTRUCTION_SHORTCUT,
			new ConstructionShortcutItemModel.Unbaked(ItemModelUtils.plainModel(ModelLocationUtils.getModelLocation(ModItems.CONSTRUCTION_TOOL))));
		generators.generateFlatItem(ModItems.OXYGEN_BOTTLE, ModelTemplates.FLAT_ITEM);
		generators.generateFlatItem(ModItems.HYDROGEN_BOTTLE, ModelTemplates.FLAT_ITEM);
		// Plan (P9, lot 5) : même modèle vierge ou écrit (l'objet écrit brille).
		generators.generateFlatItem(ModItems.BLUEPRINT, ModelTemplates.FLAT_ITEM);
		// Munitions (P9, lot 4).
		ModItems.AMMO.forEach(item -> generators.generateFlatItem(item, ModelTemplates.FLAT_ITEM));
	}

	/** Modèle de tube écrit à la main ({@code texture} nulle) ou son enfant à texture {@code #tube} remplacée. */
	private static Identifier tubePart(BlockModelGenerators generators, String part, BuildStage stage, @Nullable String texture) {
		Identifier parent = SpaceCraft.id("block/" + part);
		if (texture == null) {
			return parent;
		}
		Identifier child = SpaceCraft.id("block/" + part + "_" + stage.getSerializedName());
		generators.modelOutput.accept(child, () -> {
			JsonObject textures = new JsonObject();
			textures.addProperty("tube", texture);
			textures.addProperty("particle", texture);
			JsonObject model = new JsonObject();
			model.addProperty("parent", parent.toString());
			model.add("textures", textures);
			return model;
		});
		return child;
	}

	private static void createOre(BlockModelGenerators generators, Block block, Material base, Material overlay) {
		TextureMapping textures = new TextureMapping().put(BASE, base).put(OVERLAY, overlay);
		Identifier model = ORE_OVERLAY.create(block, textures, generators.modelOutput);
		generators.blockStateOutput.accept(BlockModelGenerators.createSimpleBlock(block, BlockModelGenerators.plainVariant(model)));
	}
}
