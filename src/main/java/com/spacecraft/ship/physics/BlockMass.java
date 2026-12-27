package com.spacecraft.ship.physics;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.LargeBlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.wheel.WheelSize;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMap;
import it.unimi.dsi.fastutil.objects.Reference2DoubleMaps;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Masse d'un bloc embarqué (kg).
 * <ul>
 *   <li>Nos blocs de construction et de vaisseau ont une masse fixe (ordres de grandeur d'un bloc de grande grille de
 *       Space Engineers ; blocs de vaisseau dans {@link BlockDefinitions}). Nos blocs de minerai brut pèsent
 *       {@value #STONE_KG} kg, comme ceux de vanilla. Nos autres blocs (batteries, panneaux solaires, conteneurs, kit de
 *       survie) pèsent {@link ShipSettings#defaultBlockMass}.</li>
 *   <li>Les autres blocs (vanilla ou d'autres mods) pèsent selon leur matériau, déduit de leur {@link SoundType}, et
 *       leur volume, celui de leur forme de contour (dalle : 1/2, escalier : 3/4, tapis : 1/16, vitre : son montant
 *       et ses bras) : laine {@value #WOOL_KG} kg pour un bloc plein, verre {@value #GLASS_KG} kg, bois
 *       {@value #WOOD_KG} kg, pierre, briques et béton {@value #STONE_KG} kg, métal {@value #METAL_KG} kg ; les
 *       matériaux non classés valent {@link ShipSettings#defaultBlockMass}. Jamais moins de {@value #MIN_BLOCK_MASS_KG}
 *       kg.</li>
 * </ul>
 * Le contenu des inventaires embarqués ne pèse rien (limite connue) : la masse d'un vaisseau ne dépend que de ses états
 * de bloc, ce qui la garde incrémentale.
 *
 * <p>Un bloc de plusieurs cases ({@link MultiCellBlock} : porte coulissante de 2 blocs) répartit sa masse fixe sur ses cases :
 * la porte entière pèse sa masse une fois, centrée entre ses deux moitiés.
 *
 * <p>{@link #of} est une fonction pure de l'état de bloc, figée à la première utilisation (après l'enregistrement des
 * blocs et la lecture de la configuration) : retirer un bloc d'un vaisseau soustrait exactement la masse ajoutée à sa
 * pose ({@link MassProperties} est incrémental), et le client et le serveur calculent la même masse.
 */
public final class BlockMass {
	/** Masse d'un bloc plein de laine (kg). */
	public static final double WOOL_KG = 100.0;
	/** Masse d'un bloc plein de verre (kg). */
	public static final double GLASS_KG = 300.0;
	/** Masse d'un bloc plein de bois ouvré (kg). */
	public static final double WOOD_KG = 500.0;
	/** Masse d'un bloc plein de pierre, de briques ou de béton (kg). */
	public static final double STONE_KG = 2000.0;
	/** Masse d'un bloc plein de métal (kg). */
	public static final double METAL_KG = 4000.0;
	/** Masse minimale d'un bloc non vide (kg) : un tapis, un montant de vitre ou une chaîne pèsent quelques kilos. */
	public static final double MIN_BLOCK_MASS_KG = 5.0;

	private BlockMass() {
	}

	public static double of(BlockState state) {
		if (state.isAir()) {
			return 0.0;
		}
		double fixed = Table.FIXED.getDouble(state.getBlock());
		// Bloc de plusieurs cases (porte coulissante de 2 blocs) : sa masse se répartit sur ses cases, comptée une fois en tout.
		return Double.isNaN(fixed) ? Table.ESTIMATED.computeIfAbsent(state, BlockMass::estimate) : fixed / MultiCellBlock.cells(state);
	}

	/**
	 * Masse (kg) de tout ce que pose un bloc, d'après son état par défaut, pour l'affichage : toutes ses cases ({@link MultiCellBlock}),
	 * et la tête d'un rotor, d'une charnière ou d'un piston, créée avec sa base.
	 */
	public static double whole(Block block) {
		BlockState state = block.defaultBlockState();
		return of(state) * MultiCellBlock.cells(state) + (block instanceof JointBase ? BlockDefinitions.JOINT_HEAD_MASS_KG : 0.0);
	}

	/** Masse d'un bloc sans masse fixe : matériau × volume, ou valeur par défaut pour nos autres blocs. */
	private static double estimate(BlockState state) {
		Block block = state.getBlock();
		if (SpaceCraft.MOD_ID.equals(BuiltInRegistries.BLOCK.getKey(block).getNamespace())) {
			return Table.DEFAULT_KG;
		}
		return Math.max(MIN_BLOCK_MASS_KG, fullBlockMass(state.getSoundType()) * volume(state));
	}

	/** Masse d'un bloc plein du matériau qui sonne comme {@code sound}. */
	static double fullBlockMass(SoundType sound) {
		if (sound == SoundType.WOOL || sound == SoundType.MOSS_CARPET) {
			return WOOL_KG;
		}
		if (sound == SoundType.GLASS) {
			return GLASS_KG;
		}
		if (sound == SoundType.WOOD || sound == SoundType.NETHER_WOOD || sound == SoundType.CHERRY_WOOD || sound == SoundType.BAMBOO_WOOD
			|| sound == SoundType.BAMBOO || sound == SoundType.SCAFFOLDING || sound == SoundType.LADDER
			|| sound == SoundType.CHISELED_BOOKSHELF || sound == SoundType.SHELF) {
			return WOOD_KG;
		}
		if (sound == SoundType.METAL || sound == SoundType.IRON || sound == SoundType.COPPER || sound == SoundType.COPPER_BULB
			|| sound == SoundType.COPPER_GRATE || sound == SoundType.NETHERITE_BLOCK || sound == SoundType.ANVIL || sound == SoundType.CHAIN
			|| sound == SoundType.LANTERN || sound == SoundType.HEAVY_CORE || sound == SoundType.LODESTONE) {
			return METAL_KG;
		}
		if (sound == SoundType.STONE || sound == SoundType.DEEPSLATE || sound == SoundType.DEEPSLATE_BRICKS || sound == SoundType.DEEPSLATE_TILES
			|| sound == SoundType.POLISHED_DEEPSLATE || sound == SoundType.TUFF || sound == SoundType.TUFF_BRICKS || sound == SoundType.POLISHED_TUFF
			|| sound == SoundType.CALCITE || sound == SoundType.BASALT || sound == SoundType.NETHER_BRICKS || sound == SoundType.NETHERRACK
			|| sound == SoundType.MUD_BRICKS || sound == SoundType.PACKED_MUD || sound == SoundType.DRIPSTONE_BLOCK
			|| sound == SoundType.GILDED_BLACKSTONE || sound == SoundType.RESIN_BRICKS || sound == SoundType.BONE_BLOCK
			|| sound == SoundType.AMETHYST || sound == SoundType.DECORATED_POT) {
			return STONE_KG;
		}
		return Table.DEFAULT_KG;
	}

	/** Volume de la forme de contour (fraction du cube, de 0 à 1) ; 1 si la forme ne peut pas être calculée hors monde. */
	static double volume(BlockState state) {
		try {
			VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
			double[] volume = new double[1];
			// Les boîtes d'une forme sont disjointes (décomposition de sa grille de voxels).
			shape.forAllBoxes((minX, minY, minZ, maxX, maxY, maxZ) -> volume[0] += (maxX - minX) * (maxY - minY) * (maxZ - minZ));
			return Math.clamp(volume[0], 0.0, 1.0);
		} catch (RuntimeException exception) {
			return 1.0;
		}
	}

	/** Initialisation paresseuse et sûre entre threads (chargement de classe), sans verrou à chaque appel. */
	private static final class Table {
		/** Valeur par défaut figée à la première utilisation. */
		static final double DEFAULT_KG = ShipSettings.defaultBlockMass;
		static final Reference2DoubleMap<Block> FIXED = create();
		/** Masses estimées, par état (identité) : calculées une fois, partagées par le client et le serveur intégré. */
		static final Map<BlockState, Double> ESTIMATED = new ConcurrentHashMap<>();

		private static Reference2DoubleMap<Block> create() {
			Reference2DoubleOpenHashMap<Block> masses = new Reference2DoubleOpenHashMap<>();
			masses.defaultReturnValue(Double.NaN);
			// Ordres de grandeur d'un bloc de grande grille de Space Engineers.
			masses.put(ModBlocks.LIGHT_ARMOR_BLOCK, 500.0);
			masses.put(ModBlocks.LIGHT_ARMOR_SLOPE, 300.0);
			masses.put(ModBlocks.HEAVY_ARMOR_BLOCK, 3300.0);
			masses.put(ModBlocks.WINDOW_BLOCK, 400.0);
			// Formes d'armure et de vitre (ARMOR_SHAPES_DESIGN §4) : masse du cube du matériau × part SE de la forme, arrondie à 10 kg ; centre
			// de masse au centre de la case (approximation assumée, au plus 0,17 bloc par bloc).
			for (ArmorMaterial material : ArmorMaterial.values()) {
				for (ArmorShape shape : ArmorShape.values()) {
					masses.put(ModBlocks.armorShape(material, shape), material.massKg(shape));
				}
			}
			masses.put(ModBlocks.LANDING_GEAR, 700.0);
			// Blocs de vaisseau : valeurs centralisées dans BlockDefinitions (calibrage de la poussée).
			masses.put(ModBlocks.COCKPIT, BlockDefinitions.COCKPIT_MASS_KG);
			masses.put(ModBlocks.PILOT_SEAT, BlockDefinitions.PILOT_SEAT_MASS_KG);
			masses.put(ModBlocks.PASSENGER_SEAT, BlockDefinitions.PASSENGER_SEAT_MASS_KG);
			masses.put(ModBlocks.PASSENGER_CABIN, BlockDefinitions.PASSENGER_CABIN_MASS_KG);
			masses.put(ModBlocks.ATMOSPHERIC_THRUSTER, BlockDefinitions.ATMOSPHERIC_THRUSTER.massKg());
			masses.put(ModBlocks.ION_THRUSTER, BlockDefinitions.ION_THRUSTER.massKg());
			masses.put(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, BlockDefinitions.LARGE_ATMOSPHERIC_THRUSTER.massKg());
			masses.put(ModBlocks.LARGE_ION_THRUSTER, BlockDefinitions.LARGE_ION_THRUSTER.massKg());
			masses.put(ModBlocks.GYROSCOPE, BlockDefinitions.GYROSCOPE.massKg());
			masses.put(ModBlocks.REMOTE_CONTROL, BlockDefinitions.REMOTE_CONTROL.massKg());
			// Pressurisation (P7).
			masses.put(ModBlocks.AIR_VENT, 1000.0);
			masses.put(ModBlocks.SLIDING_DOOR, 800.0);
			// Blocs à empreinte (MULTICELL_DESIGN, décision 5) : masse totale, répartie sur les cases par of().
			masses.put(ModBlocks.TEST_FOOTPRINT, 24 * 1000.0);
			// Assembleur de 2 cases (MULTICELL_DESIGN, étape 8) : deux fois la masse par défaut. D'une case, il pesait le défaut seul
			// (1 t) : il pèse désormais 2 t, comme deux blocs de grande grille.
			masses.put(ModBlocks.ASSEMBLER, 2 * ShipSettings.defaultBlockMass);
			// Raffinerie de 16 cases (fiche 02) : une tonne par case, la densité de l'assembleur et des blocs fonctionnels du mod (1 à
			// 2 t par bloc). D'une case, elle pesait le défaut seul (1 t) ; 16 t en font le bloc de production le plus lourd, au-dessus
			// du grand réacteur d'aujourd'hui (9 t, une case), comme dans SE où la raffinerie pèse plusieurs fois l'assembleur.
			masses.put(ModBlocks.REFINERY, 16 * ShipSettings.defaultBlockMass);
			masses.put(ModBlocks.HANGAR_DOOR, 1500.0);
			// Porte de hangar à caisson : toute la masse dans le caisson, rideau sans masse (masse et centre de masse du vaisseau
			// invariants quand la porte s'ouvre ou se ferme).
			masses.put(ModBlocks.HANGAR_SHUTTER, 2000.0);
			masses.put(ModBlocks.HANGAR_SHUTTER_CURTAIN, 0.0);
			// Survie spatiale (P5) : valeurs de BlockDefinitions.
			masses.put(ModBlocks.HYDROGEN_THRUSTER, BlockDefinitions.HYDROGEN_THRUSTER.massKg());
			masses.put(ModBlocks.LARGE_HYDROGEN_THRUSTER, BlockDefinitions.LARGE_HYDROGEN_THRUSTER.massKg());
			masses.put(ModBlocks.OXYGEN_TANK, BlockDefinitions.OXYGEN_TANK.massKg());
			masses.put(ModBlocks.HYDROGEN_TANK, BlockDefinitions.HYDROGEN_TANK.massKg());
			masses.put(ModBlocks.OXYGEN_HYDROGEN_GENERATOR, BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.massKg());
			masses.put(ModBlocks.HYDROGEN_ENGINE, BlockDefinitions.HYDROGEN_ENGINE.massKg());
			masses.put(ModBlocks.MEDICAL_ROOM, BlockDefinitions.MEDICAL_ROOM.massKg());
			// Espace II (P6b).
			masses.put(ModBlocks.SMALL_REACTOR, BlockDefinitions.SMALL_REACTOR.massKg());
			masses.put(ModBlocks.LARGE_REACTOR, BlockDefinitions.LARGE_REACTOR.massKg());
			masses.put(ModBlocks.GRAVITY_GENERATOR, BlockDefinitions.GRAVITY_GENERATOR.massKg());
			// Bouclier et champ de force (SHIELD_FIELD_DESIGN) : voile sans masse (il s'étend et se retire sans changer le vol).
			masses.put(ModBlocks.SHIELD_GENERATOR, 4000.0);
			masses.put(ModBlocks.FORCE_FIELD_FRAME, 300.0);
			masses.put(ModBlocks.FORCE_FIELD, 0.0);
			masses.put(ModBlocks.BEACON, BlockDefinitions.BEACON.massKg());
			masses.put(ModBlocks.ANTENNA, BlockDefinitions.ANTENNA.massKg());
			// Interactions entre grilles (P8, lot B, P8_DESIGN §12).
			masses.put(ModBlocks.CONNECTOR, 1500.0);
			masses.put(ModBlocks.MERGE_BLOCK, 1200.0);
			masses.put(ModBlocks.MAGNETIC_PLATE, 500.0);
			// Convoyeurs : le trieur (valeur de BlockDefinitions) donne environ 60 kg par composant monté ; le tube en a 3, la jonction 7.
			masses.put(ModBlocks.CONVEYOR_SORTER, BlockDefinitions.CONVEYOR_SORTER.massKg());
			masses.put(ModBlocks.CONVEYOR_TUBE, 200.0);
			masses.put(ModBlocks.CONVEYOR_JUNCTION, 450.0);
			// Logique (P9, lot 2, P9_DESIGN §14).
			masses.put(ModBlocks.TIMER_BLOCK, BlockDefinitions.TIMER.massKg());
			masses.put(ModBlocks.SENSOR, BlockDefinitions.SENSOR.massKg());
			masses.put(ModBlocks.CAMERA, BlockDefinitions.CAMERA.massKg());
			masses.put(ModBlocks.EVENT_CONTROLLER, BlockDefinitions.EVENT_CONTROLLER.massKg());
			masses.put(ModBlocks.BUTTON_PANEL, BlockDefinitions.BUTTON_PANEL.massKg());
			masses.put(ModBlocks.INTERIOR_LIGHT, BlockDefinitions.INTERIOR_LIGHT.massKg());
			// Outils de vaisseau (P9, lot 3) : valeurs de BlockDefinitions.
			masses.put(ModBlocks.SHIP_DRILL, BlockDefinitions.SHIP_DRILL.massKg());
			masses.put(ModBlocks.SHIP_WELDER, BlockDefinitions.SHIP_WELDER.massKg());
			masses.put(ModBlocks.SHIP_GRINDER, BlockDefinitions.SHIP_GRINDER.massKg());
			// Projecteur de plans (P9, lot 5).
			masses.put(ModBlocks.PROJECTOR, BlockDefinitions.PROJECTOR.massKg());
			// Sous-grilles mécaniques (P9, lot 1, P9_DESIGN §14).
			masses.put(ModBlocks.ROTOR, BlockDefinitions.ROTOR.massKg());
			masses.put(ModBlocks.HINGE, BlockDefinitions.HINGE.massKg());
			masses.put(ModBlocks.PISTON, BlockDefinitions.PISTON.massKg());
			for (Block head : ModBlocks.JOINT_HEADS) {
				masses.put(head, BlockDefinitions.JOINT_HEAD_MASS_KG);
			}
			// Roues (WHEELS_DESIGN, lot R1) : masse du bloc de suspension, roue comprise.
			for (WheelSize size : WheelSize.values()) {
				masses.put(ModBlocks.wheelSuspension(size), size.definition().massKg());
			}
			// Bloc programmable (P9, lot 6).
			masses.put(ModBlocks.PROGRAMMABLE_BLOCK, BlockDefinitions.PROGRAMMABLE_BLOCK.massKg());
			// Écrans (SCREENS_DESIGN) : masse totale, répartie sur les cases.
			masses.put(ModBlocks.SCREEN_1X1, BlockDefinitions.SCREEN_1X1.massKg());
			masses.put(ModBlocks.SCREEN_2X1, BlockDefinitions.SCREEN_2X1.massKg());
			masses.put(ModBlocks.SCREEN_3X2, BlockDefinitions.SCREEN_3X2.massKg());
			// Armes (P9, lot 4).
			masses.put(ModBlocks.GATLING_GUN, BlockDefinitions.GATLING.massKg());
			masses.put(ModBlocks.MISSILE_LAUNCHER, BlockDefinitions.MISSILE.massKg());
			masses.put(ModBlocks.GATLING_TURRET, BlockDefinitions.GATLING_TURRET.massKg());
			masses.put(ModBlocks.MISSILE_TURRET, BlockDefinitions.MISSILE_TURRET.massKg());
			// Blocs agrandis (BLOCS_GRANDE_TAILLE_DESIGN §5) : masse totale, répartie sur les cases. Panneaux (masse par
			// défaut d'un bloc), moteur, générateur, soudeuse, meuleuse, armes et piston gardent celle de l'ancien ; conteneur : 4 fois.
			masses.put(ModBlocks.OXYGEN_TANK_1X2X1, LargeBlockDefinitions.OXYGEN_TANK.massKg());
			masses.put(ModBlocks.HYDROGEN_TANK_1X2X1, LargeBlockDefinitions.HYDROGEN_TANK.massKg());
			masses.put(ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1, BlockDefinitions.OXYGEN_HYDROGEN_GENERATOR.massKg());
			masses.put(ModBlocks.HYDROGEN_ENGINE_1X1X2, BlockDefinitions.HYDROGEN_ENGINE.massKg());
			masses.put(ModBlocks.SOLAR_PANEL_4X2X1, ShipSettings.defaultBlockMass);
			masses.put(ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, ShipSettings.defaultBlockMass);
			masses.put(ModBlocks.LARGE_CARGO_CONTAINER_3X3X3, 4 * ShipSettings.defaultBlockMass);
			masses.put(ModBlocks.MEDICAL_ROOM_2X1X2, LargeBlockDefinitions.MEDICAL_ROOM_MASS_KG);
			masses.put(ModBlocks.BEACON_1X2X1, LargeBlockDefinitions.BEACON_MASS_KG);
			masses.put(ModBlocks.ANTENNA_1X6X2, LargeBlockDefinitions.ANTENNA_MASS_KG);
			masses.put(ModBlocks.SHIP_DRILL_1X1X3, LargeBlockDefinitions.SHIP_DRILL_MASS_KG);
			masses.put(ModBlocks.SHIP_WELDER_1X1X2, BlockDefinitions.SHIP_WELDER.massKg());
			masses.put(ModBlocks.SHIP_GRINDER_1X1X2, BlockDefinitions.SHIP_GRINDER.massKg());
			masses.put(ModBlocks.MISSILE_LAUNCHER_1X1X2, BlockDefinitions.MISSILE.massKg());
			masses.put(ModBlocks.GATLING_TURRET_3X3X3, BlockDefinitions.GATLING_TURRET.massKg());
			masses.put(ModBlocks.MISSILE_TURRET_3X3X3, BlockDefinitions.MISSILE_TURRET.massKg());
			masses.put(ModBlocks.LANDING_GEAR_1X3X2, LargeBlockDefinitions.LANDING_GEAR_MASS_KG);
			masses.put(ModBlocks.PISTON_1X1X2, BlockDefinitions.PISTON.massKg());
			// Blocs de minerai brut : la masse de raw_iron_block (son de pierre, bloc plein), pas notre valeur par défaut.
			for (OreType ore : OreType.values()) {
				masses.put(ModBlocks.rawBlock(ore), STONE_KG);
			}
			return Reference2DoubleMaps.unmodifiable(masses);
		}
	}
}
