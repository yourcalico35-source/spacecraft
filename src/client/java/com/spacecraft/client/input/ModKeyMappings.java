package com.spacecraft.client.input;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.remote.ClientRemoteView;
import java.util.Arrays;
import java.util.stream.Stream;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.input.InputQuirks;
import net.minecraft.client.player.LocalPlayer;
import org.lwjgl.glfw.GLFW;

/**
 * Touches du mod (catégorie « SpaceCraft », toutes reconfigurables). Avant/arrière, gauche/droite et monter
 * réutilisent les touches de déplacement vanilla ; descendre = C (vaisseau et jetpack), roulis = Q/E, amortisseurs = Z
 * (ceux du vaisseau au poste de pilotage, sinon ceux de la combinaison), casque = J, jetpack = X. Construction (P4) :
 * palette = G ; rotation du bloc à la Space Engineers (ARMOR_SHAPES_DESIGN, « Rotation à la Space Engineers ») : Suppr / Page ↓
 * (lacet), Début / Fin (tangage), Inser / Page ↑ (roulis), Retour arrière (orientation automatique) ; actives seulement avec
 * l'outil de construction en main, hors écran. Peinture : réglages du pistolet à peinture = B. Couches d'une projection (P9_DESIGN
 * §9.11) : Page ↑, Page ↓ et Début, soudeuse à main tenue, hors écran. GPS (P6b) :
 * marqueurs du HUD = N. Logique (P9, lot 2) : terminal de grille = K ; assis à un poste dont la barre d'outils n'est pas vide,
 * les chiffres 1 à 9 déclenchent ses emplacements et Ctrl + 1 à 6 change de barre ({@code ClientToolbar}). Orientation libre
 * (P6, point 7) : en jetpack en apesanteur, Q/E (A/E en AZERTY) font rouler le joueur, C le fait descendre ; l'inventaire reste accessible par I.
 * Interfaces du mod (HUD) masquées ou affichées : F7. Frein à main des roues : P avec le verrouillage, ou touche dédiée facultative
 * (non assignée). Caméra à la troisième personne : Alt gauche tenue = orbite (souris) et zoom (molette), bascule caméra du mod /
 * vanilla (non assignée).
 *
 * <p>X et C ne sont prises par vanilla qu'en créatif, avec un chiffre (charger et sauvegarder la barre d'outils).
 */
public final class ModKeyMappings {
	public static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(SpaceCraft.id("main"));

	public static final KeyMapping SHIP_DOWN = register("ship_down", GLFW.GLFW_KEY_C);
	public static final KeyMapping ROLL_LEFT = register("roll_left", GLFW.GLFW_KEY_Q);
	public static final KeyMapping ROLL_RIGHT = register("roll_right", GLFW.GLFW_KEY_E);
	public static final KeyMapping DAMPENERS = register("dampeners", GLFW.GLFW_KEY_Z);
	public static final KeyMapping CONSTRUCTION_PALETTE = register("construction_palette", GLFW.GLFW_KEY_G);
	/**
	 * Rotation du bloc de l'outil de construction, comme dans Space Engineers : un quart de tour par appui autour d'un axe relatif à
	 * la vue ({@code BuildRotation}). Touches libres en vanilla (aucune touche du jeu ne les prend hors écran), et chez les mods de
	 * l'instance du joueur (JEI ne s'en sert que dans ses écrans). Lacet : Suppr (−) et Page ↓ (+).
	 */
	public static final KeyMapping ROTATE_YAW_MINUS = register("rotate_yaw_minus", GLFW.GLFW_KEY_DELETE);
	public static final KeyMapping ROTATE_YAW_PLUS = register("rotate_yaw_plus", GLFW.GLFW_KEY_PAGE_DOWN);
	/** Tangage : Début (+) et Fin (−). */
	public static final KeyMapping ROTATE_PITCH_PLUS = register("rotate_pitch_plus", GLFW.GLFW_KEY_HOME);
	public static final KeyMapping ROTATE_PITCH_MINUS = register("rotate_pitch_minus", GLFW.GLFW_KEY_END);
	/** Roulis : Inser (+) et Page ↑ (−). */
	public static final KeyMapping ROTATE_ROLL_PLUS = register("rotate_roll_plus", GLFW.GLFW_KEY_INSERT);
	public static final KeyMapping ROTATE_ROLL_MINUS = register("rotate_roll_minus", GLFW.GLFW_KEY_PAGE_UP);
	/**
	 * Retour à l'orientation automatique de l'outil de construction : Retour arrière, libre en jeu (vanilla ne s'en sert que dans
	 * les champs de saisie, qui ne transmettent pas les touches aux {@code KeyMapping}).
	 */
	public static final KeyMapping ROTATE_AUTO = register("rotate_auto", GLFW.GLFW_KEY_BACKSPACE);
	/** Écran du pistolet à peinture tenu en main (docs/PAINT_DESIGN.md) : B, libre en vanilla. */
	public static final KeyMapping PAINT_SETTINGS = register("paint_settings", GLFW.GLFW_KEY_B);
	/**
	 * Couches de la projection décrite par le HUD ({@code ProjectionLayerKeys}) : couche du dessus (Page ↑), du dessous (Page ↓),
	 * affichage suivant (Début : tout, une couche, jusqu'à). Partagées avec la rotation du bloc, sans conflit : elles n'agissent que la
	 * soudeuse à main tenue, la rotation que l'outil de construction en main.
	 */
	public static final KeyMapping PROJECTION_LAYER_UP = register("projection_layer_up", GLFW.GLFW_KEY_PAGE_UP);
	public static final KeyMapping PROJECTION_LAYER_DOWN = register("projection_layer_down", GLFW.GLFW_KEY_PAGE_DOWN);
	public static final KeyMapping PROJECTION_LAYER_MODE = register("projection_layer_mode", GLFW.GLFW_KEY_HOME);
	public static final KeyMapping HELMET = register("helmet", GLFW.GLFW_KEY_J);
	public static final KeyMapping JETPACK = register("jetpack", GLFW.GLFW_KEY_X);
	/** Marqueurs GPS du HUD affichés ou masqués (P6b) ; N est libre en vanilla. */
	public static final KeyMapping GPS_TOGGLE = register("gps_toggle", GLFW.GLFW_KEY_N);
	/**
	 * Verrouiller / déverrouiller connecteurs et patins (P8, lot B) : P, la touche vanilla « interactions sociales »,
	 * neutralisée pendant le pilotage tant qu'elles partagent la même touche.
	 */
	public static final KeyMapping SHIP_LOCK = register("ship_lock", GLFW.GLFW_KEY_P);
	/**
	 * Frein à main des roues (WHEELS_DESIGN, décision 1) : facultatif, <b>non assigné</b> par défaut. Tant qu'il n'est pas lié, P
	 * ({@link #SHIP_LOCK}) bascule aussi le frein à main d'un vaisseau à roues (comme le « parking » de SE) ; lié, lui seul le bascule.
	 */
	public static final KeyMapping HANDBRAKE = register("handbrake", GLFW.GLFW_KEY_UNKNOWN);
	/** Terminal de grille (P9, lot 2) : K, libre en vanilla. */
	public static final KeyMapping TERMINAL = register("terminal", GLFW.GLFW_KEY_K);
	/**
	 * Inventaire (P6, point 7) : I, libre en vanilla. Le roulis du vol libre prend E (« inventaire ») ; cette seconde touche
	 * ouvre l'inventaire en toutes circonstances (aussi au poste de pilotage, où E est le roulis du vaisseau) et ferme un
	 * écran de conteneur ({@link #registerScreenKeys}). Sans effet si elle partage la touche de l'inventaire vanilla.
	 */
	public static final KeyMapping INVENTORY = register("inventory", GLFW.GLFW_KEY_I);
	/**
	 * Écrans GPS et Groupe (onglets de l'inventaire, docs/SOCIAL_DESIGN.md §1) : raccourcis facultatifs, non assignés par
	 * défaut (décision du joueur) ; ouvrent leur écran hors de tout écran, le ferment depuis lui.
	 */
	public static final KeyMapping GPS_SCREEN = register("gps_screen", GLFW.GLFW_KEY_UNKNOWN);
	public static final KeyMapping GROUP_SCREEN = register("group_screen", GLFW.GLFW_KEY_UNKNOWN);
	/**
	 * Interfaces du mod masquées / affichées ({@code ModHud}) : F7, libre en vanilla (F1 à F6 et F11 y sont pris, F3 + F7 n'est
	 * pas un raccourci de débogage) comme chez les mods de l'instance du joueur (JEI, Iris, Distant Horizons, Dynamic FPS,
	 * Essential, Just Zoom) ; H, l'autre candidate, est prise par Essential (amis).
	 */
	public static final KeyMapping HUD_TOGGLE = register("hud_toggle", GLFW.GLFW_KEY_F7);
	/**
	 * Caméra à la troisième personne (CAMERA_DESIGN décision 6) : bascule caméra orbitale du mod / recul vanilla, avec un message.
	 * Facultative, <b>non assignée</b> par défaut.
	 */
	public static final KeyMapping CAMERA_MODE = register("camera_mode", GLFW.GLFW_KEY_UNKNOWN);
	/**
	 * Orbite de la caméra à la troisième personne (CAMERA_DESIGN décision 3) : tenue, la souris tourne la caméra autour de sa cible
	 * et la molette zoome (ni le joueur, ni le vaisseau, ni la barre ne réagissent) ; avec le clic molette, recentrage. Alt gauche,
	 * libre en vanilla ; sans effet à la première personne.
	 */
	public static final KeyMapping CAMERA_ORBIT = register("camera_orbit", GLFW.GLFW_KEY_LEFT_ALT);
	/**
	 * Caméras (REMOTE_CONTROL_DESIGN, lot 6) : suivante, précédente (assis à un poste ou en session ; après la dernière, retour à la
	 * vue normale), verrouiller la cible (vue ouverte). Lues seulement dans ces cas ({@code ClientCameraView#handleKeys}) ; un conflit
	 * avec la touche d'un autre mod n'est pas corrigé.
	 */
	public static final KeyMapping CAMERA_NEXT = register("camera_next", GLFW.GLFW_KEY_RIGHT_BRACKET);
	public static final KeyMapping CAMERA_PREV = register("camera_prev", GLFW.GLFW_KEY_LEFT_BRACKET);
	public static final KeyMapping CAMERA_LOCK = register("camera_lock", GLFW.GLFW_KEY_R);

	private static final KeyMapping[] PILOT_KEYS = {SHIP_DOWN, ROLL_LEFT, ROLL_RIGHT, DAMPENERS, SHIP_LOCK, HANDBRAKE};
	/** Commandes du vol libre en jetpack : roulis et descente (P6, point 7). */
	public static final KeyMapping[] FREE_FLIGHT_KEYS = {ROLL_LEFT, ROLL_RIGHT, SHIP_DOWN};

	/** Touches Ctrl, gauche et droite ; sur un Mac, Cmd aussi (macOS peut réserver Ctrl + chiffre au changement de bureau). */
	private static final int[] TOOLBAR_MODIFIERS = InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY
		? new int[] {GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL, GLFW.GLFW_KEY_LEFT_SUPER, GLFW.GLFW_KEY_RIGHT_SUPER}
		: new int[] {GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL};

	private ModKeyMappings() {
	}

	/** Force le chargement de la classe (enregistrement avant la création des options du jeu). */
	public static void initialize() {
	}

	/**
	 * I ferme aussi un écran d'inventaire ou de conteneur ouvert, comme la touche vanilla
	 * ({@code AbstractContainerScreen#keyPressed}, l.588, qui ne connaît que {@code keyInventory}) et dans le même ordre :
	 * l'écran et son focus traitent d'abord l'appui ({@code keyPressed} : champ de texte, recherche du livre de recettes,
	 * widgets), et l'écran n'est fermé que s'il ne l'a pas consommé. Un champ de texte focalisé qui accepte la saisie
	 * ({@code EditBox#canConsumeInput}, test de vanilla dans {@code KeyboardHandler}) garde la touche sans détour. Sans effet si
	 * I partage la touche de l'inventaire vanilla. Par l'API Fabric des écrans, avant que l'écran ne reçoive la touche.
	 */
	public static void registerScreenKeys() {
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (!(screen instanceof AbstractContainerScreen<?>)) {
				return;
			}
			ScreenKeyboardEvents.allowKeyPress(screen).register((current, event) -> {
				if (!INVENTORY.matches(event) || sharesKey(INVENTORY, client.options.keyInventory) || typing(current)) {
					return true;
				}
				// L'écran d'abord (recherche du livre de recettes, widgets focalisés) ; appui traité ici, vanilla ne le relit pas.
				if (!current.keyPressed(event) && client.gui.screen() == current) {
					current.onClose();
				}
				return false;
			});
		});
	}

	/** Un champ de texte focalisé de l'écran accepte la saisie : les lettres sont pour lui. */
	public static boolean typing(Screen screen) {
		if (screen.getFocused() instanceof EditBox box && box.canConsumeInput()) {
			return true;
		}
		for (GuiEventListener child : screen.children()) {
			if (child instanceof EditBox box && box.isFocused() && box.canConsumeInput()) {
				return true;
			}
		}
		return false;
	}

	/** La touche d'orbite de la caméra est-elle la touche « choisir le bloc » (recentrage sans objet) ? */
	public static boolean orbitIsPickKey(Options options) {
		return sharesKey(CAMERA_ORBIT, options.keyPickItem);
	}

	/**
	 * Ctrl est-il tenu pour changer de barre d'outils (Ctrl + chiffre, {@code ClientToolbar#onPress}) ? Par défaut, Ctrl gauche est la
	 * course de Minecraft, sans effet tant que le joueur est assis ; en mode « basculer », où l'appui compterait encore une fois debout,
	 * {@code ClientToolbar} rend à la course son état d'avant. Une touche Ctrl à laquelle le joueur a donné une commande de vol,
	 * « s'accroupir » (se lever), la gâchette, l'orbite de la caméra ou un chiffre de la barre garde ce seul rôle : tenue pour voler, elle
	 * ne change pas de barre ; l'autre Ctrl le fait.
	 */
	public static boolean toolbarModifierDown(Minecraft minecraft) {
		return Arrays.stream(TOOLBAR_MODIFIERS).anyMatch(modifier -> toolbarModifierDown(minecraft, modifier));
	}

	/** La touche de {@code mapping} est-elle un Ctrl tenu qui change de barre d'outils ({@link #toolbarModifierDown}) ? */
	public static boolean isToolbarModifierDown(Minecraft minecraft, KeyMapping mapping) {
		InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(mapping);
		return Arrays.stream(TOOLBAR_MODIFIERS).anyMatch(modifier -> InputConstants.Type.KEYSYM.getOrCreate(modifier).equals(key)
			&& toolbarModifierDown(minecraft, modifier));
	}

	private static boolean toolbarModifierDown(Minecraft minecraft, int modifier) {
		return InputConstants.isKeyDown(minecraft.getWindow(), modifier) && !usedAtControls(minecraft.options, modifier);
	}

	/** La touche {@code code} porte-t-elle une commande du pilote (se lever comprise) ou un chiffre de la barre ? */
	private static boolean usedAtControls(Options options, int code) {
		InputConstants.Key key = InputConstants.Type.KEYSYM.getOrCreate(code);
		KeyMapping[] flight = {options.keyUp, options.keyDown, options.keyLeft, options.keyRight, options.keyJump, options.keyShift,
			options.keyAttack, CAMERA_ORBIT};
		return Stream.of(flight, PILOT_KEYS, options.keyHotbarSlots).flatMap(Arrays::stream)
			.anyMatch(mapping -> KeyMappingHelper.getBoundKeyOf(mapping).equals(key));
	}

	private static boolean sharesKey(KeyMapping a, KeyMapping b) {
		return KeyMappingHelper.getBoundKeyOf(a).equals(KeyMappingHelper.getBoundKeyOf(b));
	}

	private static KeyMapping register(String name, int key) {
		return KeyMappingHelper.registerKeyMapping(new KeyMapping("key.spacecraft." + name, InputConstants.Type.KEYSYM, key, CATEGORY));
	}

	/**
	 * Pendant le pilotage, vide les appuis des touches vanilla « lâcher » et « inventaire » quand elles partagent leur
	 * touche avec une commande de vol (Q/E par défaut) : le roulis ne jette pas l'objet en main et n'ouvre pas
	 * l'inventaire. De même, « descendre » (C par défaut) est aussi l'activateur « sauvegarder la barre d'outils » du
	 * créatif : tant qu'il est tenu pour descendre, un chiffre choisit l'emplacement de la barre au lieu d'écraser une
	 * barre sauvegardée (appuis consommés ici, avant {@code handleKeybinds}). Sans conflit (touches réassignées), elles
	 * gardent leur effet.
	 */
	public static void suppressConflictingVanillaKeys(Options options, LocalPlayer player) {
		suppressConflictingVanillaKeys(options, player, PILOT_KEYS);
	}

	/**
	 * Même neutralisation pour un jeu de commandes actives donné : celles du pilote ({@link #PILOT_KEYS}) ou celles du vol
	 * libre en jetpack ({@link #FREE_FLIGHT_KEYS} : A ne jette pas, E n'ouvre pas l'inventaire, C + chiffre choisit
	 * l'emplacement).
	 */
	public static void suppressConflictingVanillaKeys(Options options, LocalPlayer player, KeyMapping[] actives) {
		for (KeyMapping vanilla : new KeyMapping[] {options.keyDrop, options.keyInventory, options.keySocialInteractions}) {
			if (sharesKeyWith(vanilla, actives)) {
				while (vanilla.consumeClick()) {
					// Appui absorbé par la commande de vol.
				}
			}
		}
		for (KeyMapping activator : new KeyMapping[] {options.keySaveHotbarActivator, options.keyLoadHotbarActivator}) {
			if (activator.isDown() && sharesKeyWith(activator, actives)) {
				for (int slot = 0; slot < options.keyHotbarSlots.length; slot++) {
					while (options.keyHotbarSlots[slot].consumeClick()) {
						player.getInventory().setSelectedSlot(slot);
					}
				}
			}
		}
	}

	/**
	 * Touche I ({@link #INVENTORY}), dans {@code handleKeybinds} (mixin M10, aucun écran ouvert) : ouvre l'inventaire comme
	 * la touche vanilla ({@code Minecraft#handleKeybinds}) : inventaire du véhicule s'il est géré par le serveur, sinon
	 * l'écran d'inventaire. Appuis ignorés si elle partage la touche de l'inventaire vanilla (qui s'en charge déjà).
	 */
	public static void handleInventoryKey(Minecraft minecraft, LocalPlayer player) {
		boolean duplicate = sharesKey(INVENTORY, minecraft.options.keyInventory);
		while (INVENTORY.consumeClick()) {
			if (!duplicate) {
				openInventory(minecraft, player);
			}
		}
	}

	/**
	 * Ouvre l'inventaire comme la touche vanilla ({@code Minecraft#handleKeybinds}) : inventaire du véhicule s'il est géré par
	 * le serveur, sinon l'écran d'inventaire (le créatif s'y substitue de lui-même). Sert aussi à l'onglet « Inventaire » des
	 * écrans GPS et Groupe.
	 */
	public static void openInventory(Minecraft minecraft, LocalPlayer player) {
		// Session distante (revue du lot 5, reste du lot 4) : pas d'inventaire, le serveur y refuserait tout clic.
		if (minecraft.gameMode == null || ClientRemoteView.hasSession()) {
			return;
		}
		if (minecraft.gameMode.isServerControlledInventory()) {
			player.sendOpenInventory();
		} else {
			minecraft.getTutorial().onOpenInventory();
			minecraft.gui.setScreen(new InventoryScreen(player));
		}
	}

	private static boolean sharesKeyWith(KeyMapping vanilla, KeyMapping[] actives) {
		InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(vanilla);
		for (KeyMapping active : actives) {
			if (KeyMappingHelper.getBoundKeyOf(active).equals(key)) {
				return true;
			}
		}
		return false;
	}
}
