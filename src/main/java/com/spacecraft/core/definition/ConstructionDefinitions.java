package com.spacecraft.core.definition;

import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.ConstructionDefinition.ComponentGroup;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Listes de construction de tous les blocs constructibles (P4_DESIGN §2.5), source unique pour le serveur et le client
 * (même jar). Construites paresseusement à la première consultation, après l'enregistrement des blocs et des objets.
 *
 * <h2>Déclarer un nouveau bloc</h2>
 * Tout bloc dont l'état porte {@link BuildStage#PROPERTY} est constructible : c'est automatique pour toute sous-classe de
 * {@code SEBlock} (qui doit appeler {@code super.createBlockStateDefinition}). Pour lui donner sa liste, ajouter une
 * ligne dans {@link #declare()} :
 * <pre>{@code
 * define(ModBlocks.MEDICAL_ROOM, Category.LIFE_SUPPORT, 10)
 *     .with(ModItems.INTERIOR_PLATE, 20).with(ModItems.CONSTRUCTION_COMPONENT, 10)
 *     .critical(ModItems.MEDICAL_COMPONENT, 5).with(ModItems.STEEL_PLATE, 2);
 * }</pre>
 * Groupes dans l'ordre de montage ; {@code critical} marque le groupe dont la <b>dernière</b> unité est le seuil de
 * fonctionnement (sans {@code critical}, c'est la dernière unité de la liste : obligatoire pour un bloc sans block entity).
 * Les blocs déclarés apparaissent dans la palette de l'outil de construction ; leur objet de bloc reste posable complet.
 * Tout bloc de la palette a aussi une description d'une phrase pour l'infobulle, sous {@link #descriptionKey}
 * ({@code block.spacecraft.<id>.desc}), en français et en anglais (datagen : {@code BlockDescriptionTexts}) ;
 * {@code ActionLabelGameTests#everyPaletteBlockIsDescribed} échoue sinon.
 *
 * <h2>Bloc non déclaré (comportement par défaut)</h2>
 * Un bloc constructible sans déclaration reçoit une <b>définition de repli</b> : une seule unité, son propre objet de bloc
 * (intégrité {@value #FALLBACK_INTEGRITY}, critique). Il se fabrique comme avant (recette d'établi) et se pose complet ;
 * la meuleuse le démonte en rendant cet objet ; il n'est pas dans la palette. Aucune conversion ni duplication possible.
 */
public final class ConstructionDefinitions {
	/** Intégrité de l'unique unité d'une définition de repli (celle d'un bloc d'armure légère). */
	public static final float FALLBACK_INTEGRITY = 200.0F;
	private static final float FALLBACK_SECONDS = 3.0F;

	/**
	 * Catégories de la palette, dans l'ordre d'affichage ({@code LIFE_SUPPORT} : blocs de survie de P5 ; {@code UTILITY} :
	 * gravité artificielle et émetteurs GPS de P6b, lampe intérieure de P9 ; {@code LOGIC} : blocs logiques de P9, lot 2 ;
	 * {@code MECHANICAL} : articulations de P9, lot 1 ; {@code WEAPONS} : armes de P9, lot 4).
	 */
	public enum Category {
		ARMOR, LOGISTICS, PRODUCTION, ENERGY, LIFE_SUPPORT, UTILITY, SHIP, LOGIC, MECHANICAL, WEAPONS
	}

	/**
	 * Bloc déclaré : définition et catégorie de palette ; {@code hidden} : hors palette et hors outil de construction (têtes
	 * d'articulation, P9 : créées par leur base, sans objet), mais soudé et meulé comme les autres. {@code variantLeader} : tête
	 * du groupe de variantes dont le bloc fait partie (formes d'armure sous leur cube, ARMOR_SHAPES_DESIGN §5.5), sinon null ;
	 * {@code legacy} : ancien bloc gardé pour les mondes existants (ancienne pente), hors palette mais posable à la pipette ;
	 * {@code testOnly} : bloc de test (hors palette comme un ancien bloc), sélectionnable seulement en environnement de développement
	 * ou par un opérateur ({@link #mayToolSelect}).
	 */
	public record Entry(Block block, Category category, ConstructionDefinition definition, boolean hidden, @Nullable Block variantLeader,
		boolean legacy, boolean testOnly) {
		/** Tête de groupe (ou bloc seul) : affiché dans la palette repliée. */
		public boolean isLeader() {
			return variantLeader == null;
		}
	}

	private static final Map<Block, ConstructionDefinition> FALLBACKS = new ConcurrentHashMap<>();

	private ConstructionDefinitions() {
	}

	/** Table construite au premier accès (idiome du détenteur : initialisation unique et sûre entre threads). */
	private static final class Holder {
		static final Map<Block, Entry> DECLARED = build();
	}

	/**
	 * Définition du bloc : déclarée, sinon de repli pour un bloc constructible ; null pour un bloc qui ne l'est pas
	 * (sans {@link BuildStage#PROPERTY}).
	 */
	public static @Nullable ConstructionDefinition get(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		if (entry != null) {
			return entry.definition();
		}
		if (!block.defaultBlockState().hasProperty(BuildStage.PROPERTY)) {
			return null;
		}
		return FALLBACKS.computeIfAbsent(block, ConstructionDefinitions::fallback);
	}

	public static @Nullable ConstructionDefinition get(BlockState state) {
		return state.hasProperty(BuildStage.PROPERTY) ? get(state.getBlock()) : null;
	}

	/**
	 * Blocs déclarés de la palette (sans les blocs cachés ni les anciens), dans l'ordre de la palette (catégorie, puis ordre de
	 * déclaration) ; les variantes y figurent ({@link Entry#variantLeader()}), l'écran ne montre que les têtes repliées. Le successeur
	 * d'un ancien bloc remplacé ({@link BlockSuccessors}) prend sa place.
	 */
	public static List<Entry> declared() {
		List<Entry> entries = new ArrayList<>();
		for (Entry declared : Holder.DECLARED.values()) {
			Entry entry = Holder.DECLARED.get(BlockSuccessors.current(declared.block()));
			if (!entry.hidden() && !entry.legacy() && BlockSuccessors.predecessor(declared.block()) == null) {
				entries.add(entry);
			}
		}
		entries.sort((a, b) -> Integer.compare(a.category().ordinal(), b.category().ordinal()));
		return Collections.unmodifiableList(entries);
	}

	/** Variantes d'une tête de groupe, dans l'ordre de déclaration (vide si ce n'est pas une tête). */
	public static List<Entry> variants(Block leader) {
		List<Entry> entries = new ArrayList<>();
		for (Entry entry : Holder.DECLARED.values()) {
			if (entry.variantLeader() == leader && !entry.hidden() && !entry.legacy()) {
				entries.add(entry);
			}
		}
		return Collections.unmodifiableList(entries);
	}

	/** Tête du groupe de variantes du bloc (lui-même s'il n'est pas une variante). */
	public static Block leader(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		return entry == null || entry.variantLeader() == null ? block : entry.variantLeader();
	}

	/** Ancien bloc gardé pour les mondes existants : hors palette, mais soudé, meulé, copiable à la pipette et projetable. */
	public static boolean isLegacy(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		return entry != null && entry.legacy();
	}

	public static boolean isDeclared(Block block) {
		return Holder.DECLARED.containsKey(block);
	}

	/** Bloc de test (MULTICELL_DESIGN, étape 5) : hors palette, sélectionnable seulement en développement ou par un opérateur. */
	public static boolean isTestOnly(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		return entry != null && entry.testOnly();
	}

	/**
	 * {@code block} est-il ouvert aux joueurs dans ce jeu ? Oui, sauf pour un bloc de test (bloc d'essai, successeur dont le couple n'est
	 * pas activé : {@link BlockSuccessors}) hors d'un environnement de développement ou de test.
	 */
	public static boolean isAvailable(Block block) {
		return isAvailable(block, FabricLoader.getInstance().isDevelopmentEnvironment() || TestHooks.available());
	}

	/** Comme {@link #isAvailable(Block)}, dans un environnement de développement ou de test ({@code testing}) ou en jeu. */
	public static boolean isAvailable(Block block, boolean testing) {
		return testing || !isTestOnly(block);
	}

	/**
	 * L'outil de construction de {@code player} peut-il sélectionner {@code block} (pipette ou paquet de sélection) ? Oui s'il est ouvert
	 * aux joueurs ({@link #isAvailable(Block)}) ; un opérateur les sélectionne tous.
	 */
	public static boolean mayToolSelect(Block block, Player player) {
		return isAvailable(block) || player.canUseGameMasterBlocks();
	}

	/** Bloc déclaré mais caché : ni palette, ni outil de construction (têtes d'articulation, P9). */
	public static boolean isHidden(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		return entry != null && entry.hidden();
	}

	/** Bloc proposé par la palette (même liste que {@link #declared()}) : déclaré, ni caché ni ancien. */
	public static boolean isInPalette(Block block) {
		Entry entry = Holder.DECLARED.get(block);
		return entry != null && !entry.hidden() && !entry.legacy();
	}

	/**
	 * Clé de la description d'un bloc (infobulle de la palette) : {@code block.spacecraft.<id>.desc} ; un ancien bloc remplacé partage
	 * celle de son successeur.
	 */
	public static String descriptionKey(Block block) {
		return BlockSuccessors.current(block).getDescriptionId() + ".desc";
	}

	private static ConstructionDefinition fallback(Block block) {
		return new ConstructionDefinition(List.of(new ComponentGroup(block.asItem(), 1)), new float[]{FALLBACK_INTEGRITY}, 0,
			FALLBACK_SECONDS, ConstructionDefinition.ALL_FACINGS, false);
	}

	// --- Déclarations (P4_DESIGN §2.5) -----------------------------------------------------------------

	private static final List<Builder> PENDING = new ArrayList<>();

	private static Map<Block, Entry> build() {
		declare();
		Map<Block, Entry> table = new LinkedHashMap<>();
		for (Builder builder : PENDING) {
			Entry entry = builder.build();
			if (table.put(entry.block(), entry) != null) {
				throw new IllegalStateException("Liste de construction déclarée deux fois : " + BuiltInRegistries.BLOCK.getKey(entry.block()));
			}
		}
		PENDING.clear();
		return Collections.unmodifiableMap(table);
	}

	/**
	 * Listes de tous les blocs. Les groupes « plaque d'acier finale » (blindage posé en dernier, comme dans SE) font que
	 * les premiers dégâts n'ôtent pas la fonction. Les trois blocs de départ (objets vanilla) ont exactement leur recette
	 * d'établi : fabriquer, poser puis meuler rend les ingrédients.
	 */
	private static void declare() {
		Item steel = ModItems.STEEL_PLATE;
		Item interior = ModItems.INTERIOR_PLATE;
		Item construction = ModItems.CONSTRUCTION_COMPONENT;
		Item grid = ModItems.METAL_GRID;
		Item girder = ModItems.GIRDER;
		Item smallTube = ModItems.SMALL_STEEL_TUBE;
		Item largeTube = ModItems.LARGE_STEEL_TUBE;
		Item motor = ModItems.MOTOR;
		Item computer = ModItems.COMPUTER;
		Item display = ModItems.DISPLAY;
		Item glass = ModItems.BULLETPROOF_GLASS;

		// Armure et fenêtre (sans block entity : fonctionnelles une fois complètes).
		define(ModBlocks.LIGHT_ARMOR_BLOCK, Category.ARMOR, 2).with(steel, 2);
		// Ancienne pente (escalier de P1) : gardée pour les mondes existants, hors palette (ARMOR_SHAPES_DESIGN, décision 5).
		define(ModBlocks.LIGHT_ARMOR_SLOPE, Category.ARMOR, 1.5F).with(steel, 1).legacy();
		define(ModBlocks.HEAVY_ARMOR_BLOCK, Category.ARMOR, 6).with(steel, 4).with(grid, 2).with(steel, 2);
		define(ModBlocks.WINDOW_BLOCK, Category.ARMOR, 3).with(girder, 1).with(glass, 2);
		// Formes d'armure et de vitre (ARMOR_SHAPES_DESIGN §4) : composants et temps selon la part SE de la forme, variantes de leur cube.
		for (ArmorMaterial material : ArmorMaterial.values()) {
			for (ArmorShape shape : ArmorShape.values()) {
				int[] counts = material.componentCounts(shape);
				Builder builder = define(ModBlocks.armorShape(material, shape), Category.ARMOR, material.buildSeconds(shape))
					.variantOf(ModBlocks.armorBlock(material));
				switch (material) {
					case LIGHT -> builder.with(steel, counts[0]);
					case HEAVY -> {
						builder.with(steel, counts[0]).with(grid, counts[1]);
						if (counts[2] > 0) {
							builder.with(steel, counts[2]);
						}
					}
					case WINDOW -> builder.with(girder, counts[0]).with(glass, counts[1]);
				}
			}
		}

		// Logistique.
		define(ModBlocks.CONVEYOR_TUBE, Category.LOGISTICS, 1.5F).with(interior, 1).with(construction, 1).with(smallTube, 1);
		define(ModBlocks.CONVEYOR_JUNCTION, Category.LOGISTICS, 3).with(interior, 2).with(construction, 2).with(smallTube, 2).with(motor, 1);
		// Trieur : une jonction plus étoffée, avec un ordinateur critique (il porte une block entity et son filtre).
		define(ModBlocks.CONVEYOR_SORTER, Category.LOGISTICS, 4)
			.with(interior, 3).with(construction, 3).with(smallTube, 3).with(motor, 1).critical(computer, 2).with(interior, 1);
		define(ModBlocks.SMALL_CARGO_CONTAINER, Category.LOGISTICS, 4)
			.with(interior, 3).with(construction, 3).with(smallTube, 1).critical(computer, 1).with(interior, 1);
		define(ModBlocks.LARGE_CARGO_CONTAINER, Category.LOGISTICS, 8)
			.with(interior, 6).with(construction, 6).with(grid, 2).with(smallTube, 2).with(motor, 1).critical(computer, 1).with(interior, 2);

		// Production.
		define(ModBlocks.SURVIVAL_KIT, Category.PRODUCTION, 5)
			.with(Items.IRON_INGOT, 3).with(Items.CRAFTING_TABLE, 1).critical(Items.FURNACE, 1).with(Items.REDSTONE, 2).with(Items.IRON_INGOT, 2);
		define(ModBlocks.REFINERY, Category.PRODUCTION, 15)
			.with(steel, 3).with(construction, 2).with(largeTube, 2).with(motor, 2).with(grid, 1).critical(computer, 1).with(steel, 1);
		define(ModBlocks.ASSEMBLER, Category.PRODUCTION, 12)
			.with(steel, 3).with(construction, 2).with(motor, 2).with(grid, 1).with(display, 1).critical(computer, 1).with(steel, 1);
		// Bloc de test des blocs de plusieurs cases (MULTICELL_DESIGN, étape 5) : hors palette, sélectionnable seulement en
		// développement ou par un opérateur ; liste courte, une seule entrée pour ses 24 cases.
		define(ModBlocks.TEST_FOOTPRINT, Category.PRODUCTION, 4).with(steel, 2).with(construction, 2).critical(computer, 1).with(steel, 1).testOnly();

		// Énergie.
		define(ModBlocks.SOLAR_PANEL, Category.ENERGY, 4)
			.with(Items.IRON_INGOT, 3).with(Items.GLASS, 3).critical(Items.DAYLIGHT_DETECTOR, 1).with(Items.IRON_INGOT, 2);
		define(ModBlocks.BATTERY, Category.ENERGY, 6)
			.with(Items.IRON_INGOT, 2).with(Items.COPPER_INGOT, 2).critical(Items.REDSTONE, 3).with(Items.IRON_INGOT, 2);
		define(ModBlocks.ADVANCED_SOLAR_PANEL, Category.ENERGY, 6)
			.with(girder, 2).with(construction, 2).with(computer, 1).critical(ModItems.SOLAR_CELL, 4).with(steel, 1);
		// Batterie avancée 2×2×2 (REFONTE_BLOCS_PLAN D2) : huit fois la liste de l'ancienne batterie avancée d'une case, et huit fois
		// son temps (8 → 64 s). Le temps couvre toute la liste (vitesse de soudure = intégrité ÷ temps) : à 8 s, chaque composant se
		// serait soudé et meulé huit fois plus vite qu'avant. Même règle que les grands propulseurs (liste ×4, temps ×4 : 10 → 40 s) ;
		// 64 s, c'est aussi le temps de huit anciennes batteries avancées. Les deux réacteurs gardent leur liste, donc leur temps.
		define(ModBlocks.ADVANCED_BATTERY, Category.ENERGY, 64)
			.with(steel, 24).with(construction, 16).with(computer, 8).critical(ModItems.POWER_CELL, 24).with(steel, 8);

		// Vaisseau. Poste de pilotage à empreinte de 6 cases (COCKPIT_L_DESIGN, décision D1) : liste, temps et masse d'avant, 24
		// orientations par les touches de rotation de l'outil, comme les autres blocs à empreinte.
		define(ModBlocks.COCKPIT, Category.SHIP, 8)
			.with(steel, 1).with(interior, 1).with(construction, 1).with(display, 2).with(computer, 1).with(glass, 3).with(steel, 1);
		// Siège de pilotage : siège ouvert, sans verrière (pas de verre). Seuil = dernière unité, comme le poste (on ne s'assoit qu'à un
		// siège complet ou endommagé) ; la plaque d'acier finale encaisse les chocs (100 points) avant qu'une unité tombe.
		define(ModBlocks.PILOT_SEAT, Category.SHIP, 5).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(interior, 1).with(construction, 2).with(display, 1).with(computer, 1).with(steel, 1);
		// Siège passager : le siège de pilotage sans écran ni ordinateur, une plaque intérieure de plus.
		define(ModBlocks.PASSENGER_SEAT, Category.SHIP, 4).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(interior, 2).with(construction, 2).with(steel, 1);
		// Cabine passager : la cabine du poste (même empreinte, mêmes 24 orientations), sans l'électronique de commande : une plaque
		// intérieure de plus, un seul écran, pas d'ordinateur.
		define(ModBlocks.PASSENGER_CABIN, Category.SHIP, 7)
			.with(steel, 1).with(interior, 2).with(construction, 1).with(display, 1).with(glass, 3).with(steel, 1);
		// Commande à distance (REMOTE_CONTROL_DESIGN, liste proposée) : environ un tiers de celle de SE (10 plaques intérieures,
		// 10 composants de construction, 1 moteur, 15 ordinateurs), rangée après les sièges dans la palette. Seuil = dernière unité,
		// comme les sièges (D6) : fonctionnelle exactement quand elle est complète ou endommagée (BuildStage#isOperational), la même
		// règle au palier, au terminal et à la prise en main ; la plaque intérieure finale encaisse les chocs avant qu'une unité tombe.
		define(ModBlocks.REMOTE_CONTROL, Category.SHIP, 6)
			.with(interior, 3).with(construction, 3).with(motor, 1).with(computer, 5).with(interior, 1); // 195, seuil 195
		define(ModBlocks.LANDING_GEAR, Category.SHIP, 6)
			.with(steel, 2).with(construction, 2).with(largeTube, 1).with(motor, 1).with(steel, 1);
		define(ModBlocks.ATMOSPHERIC_THRUSTER, Category.SHIP, 10)
			.with(steel, 3).with(construction, 2).with(largeTube, 2).with(grid, 1).critical(motor, 3).with(steel, 1);
		// Grands propulseurs (inspirés de SE : grand atmosphérique 230 plaques, 60 composants, 50 tubes, 40 grilles, 1 100 moteurs ;
		// gros ionique 150 plaques, 100 composants, 40 tubes, 960 composants de propulseur), ramenés à l'échelle des listes du mod.
		define(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, Category.SHIP, 40)
			.with(steel, 12).with(construction, 8).with(largeTube, 8).with(grid, 6).critical(motor, 24).with(steel, 8);
		define(ModBlocks.LARGE_ION_THRUSTER, Category.SHIP, 45)
			.with(steel, 12).with(construction, 10).with(largeTube, 6).critical(ModItems.THRUSTER_COMPONENT, 32).with(steel, 8);
		define(ModBlocks.ION_THRUSTER, Category.SHIP, 12)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).critical(ModItems.THRUSTER_COMPONENT, 4).with(steel, 1);
		define(ModBlocks.GYROSCOPE, Category.SHIP, 10)
			.with(steel, 3).with(construction, 2).with(grid, 1).with(largeTube, 1).with(motor, 2).with(ModItems.SUPERCONDUCTOR, 2)
			.critical(computer, 1).with(steel, 1);

		// Pressurisation (P7, listes proposées). La porte fonctionne (s'ouvre) avant d'être étanche : étanche = complète ou
		// endommagée (BuildStage.isOperational).
		define(ModBlocks.AIR_VENT, Category.LIFE_SUPPORT, 6)
			.with(steel, 3).with(construction, 4).with(motor, 2).critical(computer, 2).with(steel, 1);
		// Porte coulissante : une pose = une porte de 2 blocs (P7_DESIGN §9.6), même liste pour ses deux cases ; panneau vertical.
		define(ModBlocks.SLIDING_DOOR, Category.ARMOR, 4).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(interior, 4).with(construction, 4).with(smallTube, 1).with(motor, 1).critical(computer, 1).with(steel, 2);
		// Ancienne porte de hangar (P7, étape 11) : un bloc de la grille du rideau. Cachée (HANGAR_SHUTTER_DESIGN, décision 7) :
		// hors palette, outil, pipette et projection, mais toujours soudée, meulée, cassée, assemblée et tournée.
		define(ModBlocks.HANGAR_DOOR, Category.ARMOR, 6).hidden()
			.with(steel, 3).with(construction, 4).with(smallTube, 2).with(motor, 2).critical(computer, 1).with(steel, 1);
		// Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN, décision 5, liste proposée) : une seule entrée, celle du caisson ; le
		// rideau est fait de cases rattachées. Moteurs et tubes pour l'enrouleur, plaques d'acier pour le rideau.
		define(ModBlocks.HANGAR_SHUTTER, Category.ARMOR, 8)
			.with(steel, 4).with(construction, 6).with(smallTube, 4).with(motor, 3).critical(computer, 1).with(steel, 2);
		// Rideau : jamais sélectionnable ni projetable (caché). Une case rattachée renvoie tout à son caisson : cette liste n'est
		// lue que pour une case orpheline (/setblock), d'où une liste nominale (une plaque d'acier) : elle ne rend jamais les
		// composants d'une porte qui n'a pas été construite.
		define(ModBlocks.HANGAR_SHUTTER_CURTAIN, Category.ARMOR, 1).hidden().with(steel, 1);

		// Survie spatiale (P5) : listes inspirées de SE (grand bloc) ramenées à nos quantités, même multiensemble que les
		// anciennes recettes d'établi (supprimées, D9). Le composant critique est celui qui porte la fonction.
		define(ModBlocks.MEDICAL_ROOM, Category.LIFE_SUPPORT, 10)
			.with(interior, 3).with(grid, 2).with(smallTube, 1).with(display, 1).critical(ModItems.MEDICAL_COMPONENT, 1).with(interior, 1);
		define(ModBlocks.OXYGEN_HYDROGEN_GENERATOR, Category.LIFE_SUPPORT, 10)
			.with(steel, 3).with(construction, 1).with(largeTube, 1).with(motor, 2).critical(computer, 1).with(steel, 1);
		define(ModBlocks.OXYGEN_TANK, Category.LIFE_SUPPORT, 8)
			.with(steel, 3).with(largeTube, 2).with(smallTube, 2).critical(computer, 1).with(steel, 1);
		define(ModBlocks.HYDROGEN_TANK, Category.LIFE_SUPPORT, 10)
			.with(steel, 3).with(largeTube, 4).critical(computer, 1).with(steel, 1);
		define(ModBlocks.HYDROGEN_ENGINE, Category.ENERGY, 10)
			.with(steel, 3).with(largeTube, 1).with(motor, 2).with(ModItems.POWER_CELL, 1).critical(computer, 1).with(steel, 1);
		define(ModBlocks.HYDROGEN_THRUSTER, Category.SHIP, 10)
			.with(steel, 3).with(construction, 1).with(grid, 1).critical(largeTube, 3).with(steel, 1);
		// Gros propulseur à hydrogène (liste proposée, sur le modèle du gros ionique) : la liste du petit à l'échelle des grands
		// propulseurs, les gros tubes (l'alimentation en H2) restant le composant critique.
		define(ModBlocks.LARGE_HYDROGEN_THRUSTER, Category.SHIP, 40)
			.with(steel, 12).with(construction, 8).with(grid, 6).critical(largeTube, 12).with(steel, 8);

		// Espace II (P6b, listes proposées, P6B_DESIGN §11) ; intégrité totale et seuil critique en commentaire.
		define(ModBlocks.SMALL_REACTOR, Category.ENERGY, 15)
			.with(steel, 3).with(construction, 2).with(largeTube, 2).with(grid, 1).with(computer, 1)
			.critical(ModItems.REACTOR_COMPONENT, 4).with(steel, 2); // 871, seuil 671 (77 %)
		define(ModBlocks.LARGE_REACTOR, Category.ENERGY, 30)
			.with(steel, 6).with(construction, 4).with(largeTube, 4).with(grid, 4).with(motor, 2).with(computer, 2)
			.with(ModItems.SUPERCONDUCTOR, 2).critical(ModItems.REACTOR_COMPONENT, 12).with(steel, 4); // 2162, seuil 1762 (81 %)
		define(ModBlocks.GRAVITY_GENERATOR, Category.UTILITY, 15)
			.with(steel, 3).with(construction, 3).with(largeTube, 1).with(motor, 2).with(computer, 1)
			.critical(ModItems.GRAVITY_COMPONENT, 2).with(steel, 1); // 1831, seuil 1731 (95 %)
		// Bouclier et champ de force (SHIELD_FIELD_DESIGN, listes de l'addon d'origine) : le bouclier est le bloc le plus cher du mod ; un
		// tour de cadre complet revient un peu plus cher que la porte de hangar du même passage.
		define(ModBlocks.SHIELD_GENERATOR, Category.SHIP, 30)
			.with(steel, 8).with(construction, 10).with(motor, 4).with(ModItems.POWER_CELL, 12).with(ModItems.SUPERCONDUCTOR, 16)
			.with(ModItems.THRUSTER_COMPONENT, 4).with(computer, 8).critical(ModItems.GRAVITY_COMPONENT, 8).with(glass, 4).with(steel, 4);
		define(ModBlocks.FORCE_FIELD_FRAME, Category.ARMOR, 6)
			.with(steel, 1).with(construction, 1).with(smallTube, 1).with(ModItems.SUPERCONDUCTOR, 1).critical(computer, 1).with(steel, 1);
		define(ModBlocks.ANTENNA, Category.UTILITY, 10)
			.with(steel, 2).with(largeTube, 2).with(smallTube, 3).with(construction, 2).with(computer, 1)
			.critical(ModItems.RADIO_COMPONENT, 3).with(steel, 1); // 616, seuil 516 (84 %)
		define(ModBlocks.BEACON, Category.UTILITY, 6)
			.with(steel, 2).with(construction, 2).with(smallTube, 2).with(computer, 1)
			.critical(ModItems.RADIO_COMPONENT, 2).with(steel, 1); // 451, seuil 351 (78 %)

		// Interactions entre grilles (P8, lot B, P8_DESIGN §12, listes proposées). La plaque magnétique, sans block entity,
		// n'a pas d'unité critique avant la dernière (règle D6, comme le train) : seuil = intégrité complète.
		define(ModBlocks.CONNECTOR, Category.SHIP, 8)
			.with(steel, 3).with(construction, 2).with(smallTube, 4).with(motor, 1).critical(computer, 2).with(steel, 1); // 562, seuil 462
		define(ModBlocks.MERGE_BLOCK, Category.SHIP, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).critical(motor, 2).with(computer, 1).with(steel, 1); // 601, seuil 500
		define(ModBlocks.MAGNETIC_PLATE, Category.SHIP, 4)
			.with(steel, 2).with(construction, 2).with(motor, 1).with(steel, 1); // 400, seuil 400

		// Logique (P9, lot 2, P9_DESIGN §14, listes proposées). La lampe, sans unité critique avant la dernière : seuil = complète.
		Item detector = ModItems.DETECTOR_COMPONENT;
		define(ModBlocks.TIMER_BLOCK, Category.LOGIC, 3)
			.with(interior, 2).with(construction, 2).critical(computer, 1).with(interior, 1); // 106, seuil 91
		define(ModBlocks.SENSOR, Category.LOGIC, 4)
			.with(interior, 2).with(construction, 1).with(computer, 1).critical(detector, 2).with(interior, 1); // 136, seuil 121
		// Caméra (REMOTE_CONTROL_DESIGN, liste proposée) : SE en demande 2 aciers, 3 ordinateurs et 2 vitrages blindés. Seuil =
		// dernière unité (D6), comme la commande à distance : palier et fonction disent la même chose.
		define(ModBlocks.CAMERA, Category.LOGIC, 3)
			.with(steel, 1).with(glass, 1).with(computer, 2).with(steel, 1); // 262, seuil 262
		define(ModBlocks.EVENT_CONTROLLER, Category.LOGIC, 3)
			.with(interior, 2).with(construction, 2).with(display, 1).critical(computer, 2).with(interior, 1); // 112, seuil 97
		define(ModBlocks.BUTTON_PANEL, Category.LOGIC, 2)
			.with(interior, 2).with(construction, 1).with(display, 1).critical(computer, 1).with(interior, 1); // 81, seuil 66
		define(ModBlocks.INTERIOR_LIGHT, Category.UTILITY, 1)
			.with(interior, 1).critical(construction, 1); // 45, seuil 45
		// Outils de vaisseau (P9, lot 3, P9_DESIGN §14, listes proposées).
		define(ModBlocks.SHIP_DRILL, Category.SHIP, 10)
			.with(steel, 3).with(construction, 2).with(largeTube, 2).critical(motor, 3).with(steel, 1); // 700, seuil 600
		define(ModBlocks.SHIP_WELDER, Category.SHIP, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).with(motor, 2).critical(computer, 1).with(steel, 1); // 601, seuil 501
		define(ModBlocks.SHIP_GRINDER, Category.SHIP, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).critical(motor, 3).with(steel, 1); // 640, seuil 540
		// Projecteur de plans (P9, lot 5, P9_DESIGN §14, liste proposée).
		define(ModBlocks.PROJECTOR, Category.UTILITY, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).with(motor, 1).critical(computer, 2).with(steel, 1); // 562, seuil 462

		// Sous-grilles mécaniques (P9, lot 1, P9_DESIGN §14, listes proposées). Les têtes, sans block entity, n'ont pas d'unité
		// critique avant la dernière (D6) ; elles sont cachées (créées par la base, première unité payée).
		define(ModBlocks.ROTOR, Category.MECHANICAL, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).critical(motor, 2).with(computer, 1).with(steel, 1); // 601, seuil 500
		define(ModBlocks.HINGE, Category.MECHANICAL, 8)
			.with(steel, 3).with(construction, 2).with(largeTube, 1).critical(motor, 2).with(computer, 1).with(steel, 1); // 601, seuil 500
		define(ModBlocks.PISTON, Category.MECHANICAL, 10)
			.with(steel, 3).with(construction, 2).with(largeTube, 3).critical(motor, 2).with(computer, 1).with(steel, 1); // 721, seuil 620
		for (Block head : ModBlocks.JOINT_HEADS) {
			define(head, Category.MECHANICAL, 3).hidden().with(steel, 2).with(construction, 1); // 230, seuil 230
		}

		// Roues (WHEELS_DESIGN, lot R1, « Blocs », listes du plan) : le moteur de roue est le seuil de fonctionnement. Orientation :
		// quatre faces horizontales (HORIZONTAL_FACING, pas de FACING ; l'outil de construction impose l'une d'elles, lacet seul).
		define(ModBlocks.WHEEL_SUSPENSION_1X1, Category.MECHANICAL, 6).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(steel, 2).with(construction, 2).with(smallTube, 2).with(largeTube, 1).critical(motor, 1).with(steel, 1);
		define(ModBlocks.WHEEL_SUSPENSION_2X2, Category.MECHANICAL, 9).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(steel, 3).with(construction, 3).with(smallTube, 3).with(largeTube, 2).critical(motor, 2).with(steel, 2);
		define(ModBlocks.WHEEL_SUSPENSION_3X3, Category.MECHANICAL, 14).facings(ConstructionDefinition.HORIZONTAL_FACINGS)
			.with(steel, 5).with(construction, 4).with(smallTube, 4).with(largeTube, 3).with(grid, 2).critical(motor, 4).with(steel, 3);

		// Bloc programmable (P9, lot 6, P9_DESIGN §14, liste proposée).
		define(ModBlocks.PROGRAMMABLE_BLOCK, Category.LOGIC, 6)
			.with(steel, 2).with(construction, 2).with(largeTube, 1).with(motor, 1).with(display, 1).critical(computer, 2)
			.with(steel, 1); // 467, seuil 367
		// Écrans des programmes (SCREENS_DESIGN §6, listes proposées).
		define(ModBlocks.SCREEN_1X1, Category.LOGIC, 3)
			.with(interior, 2).with(construction, 1).with(glass, 1).with(computer, 1).critical(display, 2).with(interior, 1); // 146, seuil 131
		define(ModBlocks.SCREEN_2X1, Category.LOGIC, 5)
			.with(interior, 2).with(construction, 2).with(glass, 2).with(computer, 1).critical(display, 4).with(interior, 1); // 246, seuil 231
		define(ModBlocks.SCREEN_3X2, Category.LOGIC, 10)
			.with(interior, 4).with(construction, 5).with(glass, 6).with(computer, 2).critical(display, 12).with(interior, 2); // 662, seuil 632

		// Armes (P9, lot 4, P9_DESIGN §14, listes proposées).
		define(ModBlocks.GATLING_GUN, Category.WEAPONS, 8)
			.with(steel, 3).with(construction, 2).with(smallTube, 2).with(motor, 1).critical(computer, 1).with(steel, 1); // 531, seuil 431
		define(ModBlocks.MISSILE_LAUNCHER, Category.WEAPONS, 10)
			.with(steel, 3).with(construction, 2).with(largeTube, 2).with(motor, 1).critical(computer, 1).with(steel, 1); // 621, seuil 521
		define(ModBlocks.GATLING_TURRET, Category.WEAPONS, 12)
			.with(steel, 3).with(construction, 2).with(smallTube, 2).with(motor, 2).with(detector, 1).critical(computer, 1)
			.with(steel, 1); // 601, seuil 501
		// Tourelle lance-missiles (2026-10-22, P9_DESIGN §8.13) : proportions de SE (acier 20, construction 30, grille 5, gros tube 6,
		// moteur 16, ordinateur 12) ramenées à l'échelle des autres armes.
		define(ModBlocks.MISSILE_TURRET, Category.WEAPONS, 15)
			.with(steel, 3).with(construction, 3).with(grid, 1).with(largeTube, 2).with(motor, 3).critical(computer, 2)
			.with(steel, 1); // 762, seuil 662

		// Successeurs à la vraie taille des anciens blocs d'une case (BLOCS_GRANDE_TAILLE_DESIGN).
		LargeBlockDefinitions.declare();
	}

	/**
	 * Déclare un bloc. Couple ancien bloc et successeur ({@link BlockSuccessors}) : l'ancien d'un couple activé est un ancien bloc
	 * ({@code legacy}), le successeur d'un couple qui ne l'est pas encore un bloc de test.
	 */
	static Builder define(Block block, Category category, float buildSeconds) {
		Builder builder = new Builder(block, category, buildSeconds);
		PENDING.add(builder);
		if (BlockSuccessors.current(block) != block) {
			builder.legacy();
		}
		Block predecessor = BlockSuccessors.predecessor(block);
		if (predecessor != null && BlockSuccessors.current(predecessor) == predecessor) {
			builder.testOnly();
		}
		return builder;
	}

	/**
	 * Déclare {@code block} avec la liste de {@code old}, déjà déclaré : même catégorie, même ordre de montage, même composant critique,
	 * quantités et temps × {@code factor}.
	 */
	static Builder defineLike(Block block, Block old, int factor) {
		for (Builder source : PENDING) {
			if (source.block == old) {
				Builder builder = define(block, source.category, source.buildSeconds * factor);
				for (ComponentGroup group : source.groups) {
					builder.with(group.item(), group.count() * factor);
				}
				builder.criticalUnit = source.criticalUnit < 0 ? -1 : (source.criticalUnit + 1) * factor - 1;
				return builder;
			}
		}
		throw new IllegalStateException("Liste pas encore déclarée : " + BuiltInRegistries.BLOCK.getKey(old));
	}

	/** Déclaration en cours d'un bloc. */
	public static final class Builder {
		private final Block block;
		private final Category category;
		private final float buildSeconds;
		private final List<ComponentGroup> groups = new ArrayList<>();
		private int criticalUnit = -1;
		private Set<Direction> facings = ConstructionDefinition.ALL_FACINGS;
		private boolean hidden;
		private @Nullable Block variantLeader;
		private boolean legacy;
		private boolean testOnly;

		private Builder(Block block, Category category, float buildSeconds) {
			this.block = block;
			this.category = category;
			this.buildSeconds = buildSeconds;
		}

		/** Groupe suivant dans l'ordre de montage. */
		public Builder with(Item item, int count) {
			groups.add(new ComponentGroup(item, count));
			return this;
		}

		/** Groupe dont la dernière unité est le seuil de fonctionnement (une seule fois par bloc). */
		public Builder critical(Item item, int count) {
			if (criticalUnit >= 0) {
				throw new IllegalStateException("Deux unités critiques pour " + BuiltInRegistries.BLOCK.getKey(block));
			}
			with(item, count);
			criticalUnit = unitCount() - 1;
			return this;
		}

		/** Orientations que l'outil de construction peut imposer (par défaut : toutes). */
		public Builder facings(Set<Direction> facings) {
			this.facings = facings;
			return this;
		}

		/** Hors palette et hors outil de construction (bloc créé par un autre, P9 : têtes d'articulation). */
		public Builder hidden() {
			this.hidden = true;
			return this;
		}

		/** Variante du bloc {@code leader} : la palette la montre dépliée sous lui (formes d'armure sous leur cube). */
		public Builder variantOf(Block leader) {
			this.variantLeader = leader;
			return this;
		}

		/** Ancien bloc : hors palette, mais soudé, meulé, posable à la pipette et dans les projections. */
		public Builder legacy() {
			this.legacy = true;
			return this;
		}

		/** Bloc de test : hors palette ; l'outil ne le sélectionne qu'en développement ou pour un opérateur. */
		public Builder testOnly() {
			this.legacy = true;
			this.testOnly = true;
			return this;
		}

		private int unitCount() {
			int total = 0;
			for (ComponentGroup group : groups) {
				total += group.count();
			}
			return total;
		}

		Entry build() {
			int last = unitCount() - 1;
			int critical = criticalUnit >= 0 ? criticalUnit : last;
			if (critical != last && !(block instanceof EntityBlock)) {
				// Sans block entity, la fonctionnalité est lue dans l'état de bloc : seul « complet » est sûr (D6).
				throw new IllegalStateException("Bloc sans block entity avec une unité critique avant la dernière : "
					+ BuiltInRegistries.BLOCK.getKey(block));
			}
			if (!block.defaultBlockState().hasProperty(BuildStage.PROPERTY)) {
				throw new IllegalStateException("Liste de construction pour un bloc sans palier de construction : "
					+ BuiltInRegistries.BLOCK.getKey(block));
			}
			return new Entry(block, category, ConstructionDefinition.of(groups, critical, buildSeconds, facings), hidden, variantLeader, legacy, testOnly);
		}
	}
}
