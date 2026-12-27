package com.spacecraft.registry;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.ProjectorMenu;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.menu.BatteryMenu;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.content.menu.GasGeneratorMenu;
import com.spacecraft.content.menu.GravityGeneratorMenu;
import com.spacecraft.content.menu.LargeCargoMenu;
import com.spacecraft.content.menu.LogicBlockMenu;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.content.menu.ProgramMenu;
import com.spacecraft.content.menu.ReactorMenu;
import com.spacecraft.content.menu.TransmitterMenu;
import com.spacecraft.logic.terminal.GridTerminalMenu;
import com.spacecraft.shield.ShieldMenu;
import net.fabricmc.fabric.api.menu.v1.ExtendedMenuType;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;

/** Types de menus ; les cargos d'une case réutilisent les menus coffre vanilla (9×3, 9×6). */
public final class ModMenus {
	public static final MenuType<MachineMenu> SURVIVAL_KIT = register("survival_kit",
		(containerId, inventory) -> new MachineMenu(MachineKind.SURVIVAL_KIT, containerId, inventory));
	public static final MenuType<MachineMenu> REFINERY = register("refinery",
		(containerId, inventory) -> new MachineMenu(MachineKind.REFINERY, containerId, inventory));
	public static final MenuType<MachineMenu> ASSEMBLER = register("assembler",
		(containerId, inventory) -> new MachineMenu(MachineKind.ASSEMBLER, containerId, inventory));
	/** Grand conteneur de 729 emplacements : fenêtre de six rangées qui défile côté client. */
	public static final MenuType<LargeCargoMenu> LARGE_CARGO = register("large_cargo", LargeCargoMenu::new);
	public static final MenuType<BatteryMenu> BATTERY = register("battery", BatteryMenu::new);
	/** Trieur de convoyeurs : emplacements fantômes du filtre, synchronisés par vanilla. */
	public static final MenuType<ConveyorSorterMenu> CONVEYOR_SORTER = register("conveyor_sorter", ConveyorSorterMenu::new);
	public static final MenuType<GasGeneratorMenu> OXYGEN_HYDROGEN_GENERATOR = register("oxygen_hydrogen_generator", GasGeneratorMenu::new);
	public static final MenuType<MedicalRoomMenu> MEDICAL_ROOM = register("medical_room", MedicalRoomMenu::new);
	// Espace II (P6b). Deux types de réacteur : le client doit connaître le nombre d'emplacements à l'ouverture.
	public static final MenuType<ReactorMenu> SMALL_REACTOR = register("small_reactor", ReactorMenu::small);
	public static final MenuType<ReactorMenu> LARGE_REACTOR = register("large_reactor", ReactorMenu::large);
	/** Menus étendus (Fabric) : position du générateur (aperçu du champ), nom de l'émetteur. */
	public static final ExtendedMenuType<GravityGeneratorMenu, GravityGeneratorMenu.Target> GRAVITY_GENERATOR = Registry.register(
		BuiltInRegistries.MENU, SpaceCraft.id("gravity_generator"),
		new ExtendedMenuType<>(GravityGeneratorMenu::new, GravityGeneratorMenu.Target.STREAM_CODEC));
	public static final ExtendedMenuType<TransmitterMenu, TransmitterMenu.Opening> TRANSMITTER = Registry.register(BuiltInRegistries.MENU,
		SpaceCraft.id("transmitter"), new ExtendedMenuType<>(TransmitterMenu::new, TransmitterMenu.Opening.STREAM_CODEC));
	/** Écran générique de configuration d'un bloc (P9, lot S) : état par {@code BlockScreenStatePayload}. */
	public static final MenuType<BlockConfigMenu> BLOCK_CONFIG = register("block_config", BlockConfigMenu::new);
	/** Écrans propres des blocs logiques (P9, lot 2) : même menu, un type par bloc pour choisir l'écran. */
	public static final MenuType<LogicBlockMenu> TIMER = logic("timer");
	public static final MenuType<LogicBlockMenu> SENSOR = logic("sensor");
	public static final MenuType<LogicBlockMenu> EVENT_CONTROLLER = logic("event_controller");
	public static final MenuType<LogicBlockMenu> BUTTON_PANEL = logic("button_panel");
	/** Terminal de grille (P9, lot 2, touche K) : contenu par {@code GridTerminalPayload}. */
	public static final MenuType<GridTerminalMenu> GRID_TERMINAL = register("grid_terminal", GridTerminalMenu::new);
	/** Projecteur de plans (P9, lot 5) : écran propre sur le menu de configuration générique. */
	public static final MenuType<ProjectorMenu> PROJECTOR = register("projector", ProjectorMenu::new);
	/** Éditeur du bloc programmable (P9, lot 6) : menu des blocs logiques, plus la source ({@code ProgramSourcePayload}). */
	public static final MenuType<LogicBlockMenu> PROGRAMMABLE_BLOCK = program("programmable_block");
	/**
	 * Commande à distance et caméra (REMOTE_CONTROL_DESIGN, lot 1) : écran provisoire de la configuration générique, un type par
	 * bloc (leurs écrans propres viendront aux lots 5 et 6). Menu de configuration seul : ni liste d'actions ni contenu de la
	 * construction à envoyer.
	 */
	public static final MenuType<BlockConfigMenu> REMOTE_CONTROL = config("remote_control");
	public static final MenuType<BlockConfigMenu> CAMERA = config("camera");

	/** Générateur de bouclier (SHIELD_FIELD_DESIGN) : écran propre sur le menu de configuration générique. */
	public static final MenuType<ShieldMenu> SHIELD_GENERATOR = register("shield_generator", ShieldMenu::new);

	private ModMenus() {
	}

	/** Force le chargement de la classe, donc l'enregistrement de ses champs statiques. */
	public static void initialize() {
	}

	/** Type d'un écran de bloc logique : le constructeur client reçoit son propre type. */
	private static MenuType<LogicBlockMenu> logic(String name) {
		@SuppressWarnings("unchecked")
		MenuType<LogicBlockMenu>[] holder = new MenuType[1];
		holder[0] = register(name, (containerId, inventory) -> new LogicBlockMenu(holder[0], containerId, inventory));
		return holder[0];
	}

	/** Type d'un écran sur le menu de configuration générique : le constructeur client reçoit son propre type. */
	private static MenuType<BlockConfigMenu> config(String name) {
		@SuppressWarnings("unchecked")
		MenuType<BlockConfigMenu>[] holder = new MenuType[1];
		holder[0] = register(name, (containerId, inventory) -> new BlockConfigMenu(holder[0], containerId, inventory, null));
		return holder[0];
	}

	/** Type de l'éditeur de programme : même famille que les blocs logiques, menu {@link ProgramMenu}. */
	private static MenuType<LogicBlockMenu> program(String name) {
		@SuppressWarnings("unchecked")
		MenuType<LogicBlockMenu>[] holder = new MenuType[1];
		holder[0] = register(name, (containerId, inventory) -> new ProgramMenu(holder[0], containerId, inventory));
		return holder[0];
	}

	private static <T extends AbstractContainerMenu> MenuType<T> register(String name, MenuType.MenuSupplier<T> supplier) {
		return Registry.register(BuiltInRegistries.MENU, SpaceCraft.id(name), new MenuType<>(supplier, FeatureFlags.VANILLA_SET));
	}
}
