package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.attach.AttachFrames;
import java.util.Optional;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Raccourcis de construction de bout en bout côté client (P4_DESIGN §8.5), par la vraie souris et le vrai clavier, avec captures
 * (build/run/clientGameTest/screenshots) :
 * <ol>
 *   <li>palette (touche G) avec la rangée de la barre d'action en bas : outil et épée grisés ;</li>
 *   <li>glisser-déposer de blocs sur la barre (emplacement vide, épée rangée dans l'inventaire), glisser en cours ;</li>
 *   <li>déplacement d'un raccourci, suppression au clic droit et en le glissant hors de la barre, création à la touche 1–9 ;</li>
 *   <li>barre d'action en jeu (icônes des blocs, repère ambre), raccourci tenu : rotation (touche de rotation) puis pose au
 *       clic droit, orientation réglée sur le raccourci seul ;</li>
 *   <li>écran d'inventaire : raccourcis dans la barre ;</li>
 *   <li>corrections après revue : la répétition du clavier n'envoie qu'une demande (le débit reste aux vrais gestes), une
 *       édition de l'emplacement sélectionné oublie la sélection en attente.</li>
 * </ol>
 */
public class ConstructionShortcutClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Bloc posé avec le raccourci, devant le joueur. */
	private static final BlockPos TARGET = new BlockPos(0, FLOOR_Y, 3);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 30");
			server.runCommand("item replace entity @a hotbar.0 with spacecraft:construction_tool");
			server.runCommand("item replace entity @a hotbar.2 with minecraft:iron_sword");
			server.runCommand("item replace entity @a inventory.5 with spacecraft:steel_plate 16");
			server.runCommand("item replace entity @a hotbar.8 with minecraft:bread 12");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			// Échelle d'interface 1 : toute la palette tient dans la petite fenêtre de test, sans défilement.
			context.runOnClient(minecraft -> {
				minecraft.options.guiScale().set(1);
				minecraft.resizeGui();
			});

			paletteDragAndDrop(context, server);
			context.runOnClient(minecraft -> {
				minecraft.options.guiScale().set(scale);
				minecraft.resizeGui();
			});
			heldShortcutRotatesAndPlaces(context, server);
			inventoryScreen(context);
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.guiScale().set(scale);
				minecraft.resizeGui();
			});
		}
	}

	/** Palette par la touche G, glisser-déposer, déplacement, suppressions, touche 1–9. */
	private static void paletteDragAndDrop(ClientGameTestContext context, TestServerContext server) {
		context.getInput().pressKey(options -> ModKeyMappings.CONSTRUCTION_PALETTE);
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		Shots.take(context, "raccourcis_01_palette_barre");

		drag(context, cell(context, ModBlocks.SMALL_REACTOR), slot(context, 1));
		awaitSlot(context, 1, ModBlocks.SMALL_REACTOR);
		drag(context, cell(context, ModBlocks.SURVIVAL_KIT), slot(context, 2));
		awaitSlot(context, 2, ModBlocks.SURVIVAL_KIT);
		ItemStack swordSlot = server.computeOnServer(s -> player(s).getInventory().getItem(9).copy());
		if (!swordSlot.is(Items.IRON_SWORD)) {
			throw new AssertionError("L'épée n'a pas été rangée dans le premier emplacement libre de l'inventaire : " + swordSlot);
		}
		// Glisser en cours : le bloc suit la souris, l'emplacement visé est cerné d'ambre.
		double[] from = cell(context, ModBlocks.LIGHT_ARMOR_BLOCK);
		double[] to = slot(context, 5);
		moveTo(context, from);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
		moveTo(context, new double[] {(from[0] + to[0]) / 2.0, (from[1] + to[1]) / 2.0});
		context.waitTick();
		moveTo(context, to);
		context.waitTicks(2);
		Shots.take(context, "raccourcis_02_glisser_en_cours");
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		awaitSlot(context, 5, ModBlocks.LIGHT_ARMOR_BLOCK);
		moveTo(context, slot(context, 2));
		context.waitTicks(2);
		Shots.take(context, "raccourcis_03_palette_raccourcis");

		// Déplacement d'un raccourci vers un emplacement vide.
		drag(context, slot(context, 1), slot(context, 4));
		awaitSlot(context, 4, ModBlocks.SMALL_REACTOR);
		awaitEmpty(context, 1);
		// Clic droit : supprimé.
		moveTo(context, slot(context, 5));
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		awaitEmpty(context, 5);
		// Glissé hors de la barre (sur la palette) : supprimé.
		drag(context, slot(context, 2), cell(context, ModBlocks.SMALL_REACTOR));
		awaitEmpty(context, 2);
		// Touche 7 sur un bloc survolé : raccourci dans l'emplacement 6.
		moveTo(context, cell(context, ModBlocks.SURVIVAL_KIT));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyHotbarSlots[6]);
		awaitSlot(context, 6, ModBlocks.SURVIVAL_KIT);
		// Un raccourci glissé sur un vrai objet (le pain) : le pain est rangé, le raccourci prend sa place.
		drag(context, slot(context, 6), slot(context, 8));
		awaitSlot(context, 8, ModBlocks.SURVIVAL_KIT);
		boolean breadStored = server.computeOnServer(s -> player(s).getInventory().countItem(Items.BREAD) == 12
			&& !player(s).getInventory().getItem(8).is(Items.BREAD));
		if (!breadStored) {
			throw new AssertionError("Le pain n'a pas été rangé dans l'inventaire");
		}
		// Touche 3 tenue (douze appels de répétition sans relâchement) : une seule demande ; une autre touche suit aussitôt et passe,
		// le débit (8 par seconde) n'a pas été épuisé.
		moveTo(context, cell(context, ModBlocks.SMALL_REACTOR));
		context.waitTicks(2);
		context.runOnClient(minecraft -> {
			KeyEvent three = new KeyEvent(InputConstants.getKey(minecraft.options.keyHotbarSlots[2].saveString()).getValue(), 0, 0);
			for (int i = 0; i < 12; i++) {
				minecraft.gui.screen().keyPressed(three);
			}
			minecraft.gui.screen().keyReleased(three);
		});
		awaitSlot(context, 2, ModBlocks.SMALL_REACTOR);
		moveTo(context, cell(context, ModBlocks.LIGHT_ARMOR_BLOCK));
		context.waitTicks(1);
		context.getInput().pressKey(options -> options.keyHotbarSlots[7]);
		awaitSlot(context, 7, ModBlocks.LIGHT_ARMOR_BLOCK);
		int count = server.computeOnServer(s -> shortcutCount(player(s)));
		if (count != 4) {
			throw new AssertionError("Raccourcis attendus : 4 (petit réacteur ×2, kit de survie, armure), trouvés " + count);
		}
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(2);
	}

	/**
	 * Raccourci de petit réacteur tenu (emplacement 4 ; bloc à empreinte de 2×2×2 à 24 orientations, comme la raffinerie de 2×4×2) :
	 * barre d'action et HUD, une touche de rotation règle l'orientation du seul
	 * raccourci, le clic droit pose le squelette ainsi orienté.
	 */
	private static void heldShortcutRotatesAndPlaces(ClientGameTestContext context, TestServerContext server) {
		context.getInput().pressKey(options -> options.keyHotbarSlots[4]);
		context.waitTicks(3);
		lookAt(context, Vec3.atBottomCenterOf(TARGET));
		// Le temps que le message de barre d'action (sélection) s'efface.
		context.waitTicks(60);
		Shots.take(context, "raccourcis_04_barre_raccourci_tenu");
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(4);
		// Petit réacteur (2×2×2) : 24 orientations (orientation de la sélection ; le chemin FACING du raccourci est couvert par
		// ConstructionShortcutGameTests#heldShortcutPlacesLikeTheTool, avec la minuterie).
		ConstructionSelection selection = server.computeOnServer(s -> ConstructionToolItem.selection(player(s).getInventory().getItem(4)));
		if (selection == null || selection.orientation().isEmpty()) {
			throw new AssertionError("Touche de rotation sans effet sur le raccourci tenu : " + selection);
		}
		ShapeOrientation turned = selection.orientation().get();
		Shots.take(context, "raccourcis_05_rotation_raccourci");
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(TARGET));
		if (!placed.is(ModBlocks.SMALL_REACTOR) || BuildStage.of(placed) != BuildStage.FRAME || FootprintBlock.orientation(placed) != turned) {
			throw new AssertionError("Squelette posé avec le raccourci : " + placed + " (orientation attendue " + turned + ")");
		}
		ConstructionSelection tool = server.computeOnServer(s -> ConstructionToolItem.selection(player(s).getInventory().getItem(0)));
		if (tool != null) {
			throw new AssertionError("La sélection de l'outil a changé avec celle du raccourci : " + tool);
		}
		boolean held = server.computeOnServer(s -> isShortcutOf(player(s).getInventory().getItem(4), ModBlocks.SMALL_REACTOR));
		if (!held) {
			throw new AssertionError("Le raccourci a quitté la barre après la pose");
		}
		// Sélection en attente (rotation envoyée, pas encore revenue) puis raccourci d'un autre bloc dans le même emplacement :
		// l'attente est oubliée, l'aperçu et les touches repartiront du nouveau raccourci.
		String pending = context.computeOnClient(minecraft -> {
			int slot = minecraft.player.getInventory().getSelectedSlot();
			ConstructionClient.select(InteractionHand.MAIN_HAND, ModBlocks.SMALL_REACTOR, Optional.empty(), Optional.of(ShapeOrientation.NORTH_UP));
			boolean before = ConstructionClient.hasPendingSelection(slot);
			ConstructionClient.sendShortcut(ConstructionShortcutPayload.create(slot, BuiltInRegistries.BLOCK.getKey(ModBlocks.LIGHT_ARMOR_BLOCK)));
			boolean after = ConstructionClient.hasPendingSelection(slot);
			return before && !after ? "" : "attente avant " + before + ", après " + after;
		});
		if (!pending.isEmpty()) {
			throw new AssertionError("Sélection en attente gardée après une édition de l'emplacement : " + pending);
		}
		awaitSlot(context, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
	}

	/** Écran d'inventaire : les raccourcis dans la barre, icône du bloc et repère. */
	private static void inventoryScreen(ClientGameTestContext context) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitFor(minecraft -> minecraft.gui.screen() != null, 40);
		context.waitTicks(3);
		context.runOnClient(minecraft -> minecraft.gui.toastManager().clear());
		context.waitTick();
		Shots.take(context, "raccourcis_06_inventaire");
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 40);
		context.waitTicks(2);
	}

	// --- Aides -------------------------------------------------------------------------------------------------

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static boolean isShortcutOf(ItemStack stack, Block block) {
		return ConstructionShortcuts.isShortcut(stack) && ConstructionToolItem.selectedBlock(stack) == block;
	}

	private static int shortcutCount(ServerPlayer player) {
		int count = 0;
		for (ItemStack stack : player.getInventory()) {
			if (ConstructionShortcuts.isShortcut(stack)) {
				count++;
			}
		}
		return count;
	}

	private static double[] cell(ClientGameTestContext context, Block block) {
		return palette(context, screen -> {
			double[] center = screen.cellCenter(block);
			if (center == null) {
				throw new AssertionError("Case de la palette absente ou cachée : " + block);
			}
			return center;
		});
	}

	private static double[] slot(ClientGameTestContext context, int slot) {
		return palette(context, screen -> screen.toolbarSlotCenter(slot));
	}

	private static double[] palette(ClientGameTestContext context, Function<ConstructionPaletteScreen, double[]> query) {
		return context.computeOnClient(minecraft -> {
			if (!(minecraft.gui.screen() instanceof ConstructionPaletteScreen screen)) {
				throw new AssertionError("Palette fermée : " + minecraft.gui.screen());
			}
			return query.apply(screen);
		});
	}

	/** Place le curseur au point de l'interface (coordonnées mises à l'échelle) ; aussi pour {@code ConstructionClientGameTest}. */
	static void moveTo(ClientGameTestContext context, double[] gui) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
	}

	/** Glisser-déposer à la vraie souris : appui, déplacement en deux temps, relâchement. */
	private static void drag(ClientGameTestContext context, double[] from, double[] to) {
		moveTo(context, from);
		context.getInput().holdMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTick();
		moveTo(context, new double[] {(from[0] + to[0]) / 2.0, (from[1] + to[1]) / 2.0});
		moveTo(context, to);
		context.getInput().releaseMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	private static void awaitSlot(ClientGameTestContext context, int slot, Block block) {
		context.waitFor(minecraft -> isShortcutOf(minecraft.player.getInventory().getItem(slot), block), 40);
	}

	private static void awaitEmpty(ClientGameTestContext context, int slot) {
		context.waitFor(minecraft -> minecraft.player.getInventory().getItem(slot).isEmpty(), 40);
	}

	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			Vec3 direction = target.subtract(player.getEyePosition());
			player.setYRot(AttachFrames.yawOf(direction));
			player.setXRot(AttachFrames.pitchOf(direction));
		});
	}
}
