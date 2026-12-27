package com.spacecraft.test.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Six barres d'outils d'un poste, au clavier (captures {@code barres_*} dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>Ctrl + chiffre change de barre sans rien déclencher ni toucher à l'emplacement de Minecraft, même vers une barre vide ; Ctrl
 *       relâché avant la fin du tick, chiffre gardé enfoncé (répétitions du clavier) et Ctrl + 7 à 9 compris ; F3 reste au
 *       débogage ;</li>
 *   <li>un chiffre seul déclenche la barre affichée ; un équipement reste équipé d'une barre à l'autre ;</li>
 *   <li>Ctrl gauche donné à une commande de vol ou à « s'accroupir » : il ne change plus de barre, Ctrl droit si ;</li>
 *   <li>course de Minecraft en mode « basculer » : Ctrl + chiffre ne la bascule pas, Ctrl seul si ;</li>
 *   <li>interfaces du mod masquées (F7) : la barre choisie s'affiche seule, deux secondes ; F1 cache tout ;</li>
 *   <li>terminal : ouvert sur la barre affichée, une autre barre réglée à la souris ; en français et en anglais, à plusieurs
 *       échelles ;</li>
 *   <li>six barres vides : la barre de Minecraft reste, Ctrl + chiffre répond quand même ; levé puis rassis : barre 1 ;</li>
 *   <li>vaisseau passé dans une autre dimension : la barre affichée reste, et ses chiffres la déclenchent ; changer de poste ramène à la
 *       barre 1.</li>
 * </ul>
 */
public class SeatToolbarsClientGameTest implements FabricClientGameTest {
	private static final BlockPos DECK = new BlockPos(0, -58, 0);
	/** Emplacement de Minecraft choisi avant de s'asseoir : il ne doit jamais changer aux commandes. */
	private static final int VANILLA_SLOT = 6;
	private static final InputConstants.Key LEFT_CONTROL = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_LEFT_CONTROL);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			setLanguage(context, "fr_fr");
			buildShip(context, server);
			context.runOnClient(minecraft -> minecraft.player.getInventory().setSelectedSlot(VANILLA_SLOT));
			context.waitTicks(3);
			sit(context, server);
			world.getConnection().waitForChunksRender();
			context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));

			keys(context, server);
			equipment(context, server);
			reboundControl(context);
			toggledSprint(context);
			hiddenHud(context);
			terminal(context, server);
			emptyBars(context, server);
			reseated(context, server);
		} finally {
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				ModHud.setHidden(false);
			});
			setLanguage(context, language);
			context.getInput().resizeWindow(854, 480);
			guiScale(context, 0);
		}
	}

	// --- Scènes --------------------------------------------------------------------------------------------

	private static void keys(ClientGameTestContext context, TestServerContext server) {
		expectBar(context, 0, "assis : barre 1");
		Shots.take(context, "barres_01_barre_1");

		int before = triggers(context);
		chooseBar(context, 1);
		Shots.take(context, "barres_02_barre_2_choisie");
		expectBar(context, 1, "Ctrl + 2");
		expectNothing(context, before, "Ctrl + 2");
		expect(lampOn(server), "Ctrl + 2 n'a pas touché à la lampe");

		press(context, 0);
		expect(triggers(context) == before + 1 && !lampOn(server), "1 seul : premier emplacement de la barre 2, lampe éteinte");
		expect(vanillaSlot(context) == VANILLA_SLOT, "1 seul : emplacement de Minecraft inchangé");

		// Accord rapide vers une barre vide : Ctrl relâché avant que le tick ne lise le chiffre.
		int fast = triggers(context);
		context.getInput().holdControl();
		context.getInput().holdKey(options -> options.keyHotbarSlots[2]);
		context.getInput().releaseControl();
		context.waitTicks(2);
		expectBar(context, 2, "Ctrl + 3 rapide");
		// Chiffre gardé enfoncé, Ctrl relâché : le clavier répète l'appui.
		for (int i = 0; i < 4; i++) {
			context.runOnClient(minecraft -> KeyMapping.click(KeyMappingHelper.getBoundKeyOf(minecraft.options.keyHotbarSlots[2])));
			context.waitTick();
		}
		context.getInput().releaseKey(options -> options.keyHotbarSlots[2]);
		context.waitTicks(2);
		expectNothing(context, fast, "Ctrl + 3 rapide, puis répété");
		Shots.take(context, "barres_03_barre_vide_choisie");
		context.waitTicks(45);
		Shots.take(context, "barres_04_barre_vide");
		press(context, 4);
		expectNothing(context, fast, "5 sur une barre vide");

		// Chiffre pressé juste avant Ctrl + chiffre, dans le même tick : il vaut pour la barre qu'on quitte.
		chooseBar(context, 1);
		int order = triggers(context);
		context.getInput().holdKey(options -> options.keyHotbarSlots[0]);
		context.getInput().holdControl();
		context.getInput().holdKey(options -> options.keyHotbarSlots[3]);
		context.getInput().releaseKey(options -> options.keyHotbarSlots[3]);
		context.getInput().releaseControl();
		context.getInput().releaseKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(5);
		expectBar(context, 3, "1 puis Ctrl + 4");
		expect(triggers(context) == order + 1 && lampOn(server), "1 puis Ctrl + 4 : la barre 2 a rallumé la lampe");

		int none = triggers(context);
		for (int slot = 6; slot < 9; slot++) {
			chooseBar(context, slot);
			expectBar(context, 3, "Ctrl + " + (slot + 1));
		}
		expectNothing(context, none, "Ctrl + 7 à 9");

		context.getInput().holdKey(GLFW.GLFW_KEY_F3);
		context.waitTick();
		chooseBar(context, 1);
		context.getInput().releaseKey(GLFW.GLFW_KEY_F3);
		context.waitTicks(3);
		expectBar(context, 3, "F3 + Ctrl + 2 : débogage");
		context.runOnClient(minecraft -> {
			if (minecraft.getDebugOverlay().showFpsCharts()) {
				minecraft.getDebugOverlay().toggleFpsCharts();
			}
			if (minecraft.getDebugOverlay().showDebugScreen()) {
				minecraft.debugEntries.toggleDebugOverlay();
			}
		});
		SpaceCraft.LOGGER.info("[SeatToolbarsTest] clavier : changement de barre sans action ni emplacement de Minecraft touché");
	}

	/** Gatling de la barre 1 équipée : toujours équipée, et nommée avec sa barre, quand une autre barre est affichée. */
	private static void equipment(ClientGameTestContext context, TestServerContext server) {
		chooseBar(context, 0);
		press(context, 4);
		context.waitFor(minecraft -> ClientToolbar.hasEquipment(), 40);
		context.waitTicks(45);
		Shots.take(context, "barres_05_equipe");
		chooseBar(context, 1);
		context.waitTicks(45);
		expect(context.computeOnClient(minecraft -> ClientToolbar.hasEquipment()), "équipement gardé en changeant de barre");
		expect(server.computeOnServer(minecraftServer -> cockpit(minecraftServer).seatControl().equipped()) == CockpitBlockEntity.slotId(0, 4),
			"serveur : barre 1, emplacement 5 toujours équipé");
		Shots.take(context, "barres_06_equipe_autre_barre");
	}

	/** Ctrl gauche donné à « descendre » : tenu pour voler, il laisse les chiffres déclencher ; Ctrl droit change de barre. */
	private static void reboundControl(ClientGameTestContext context) {
		InputConstants.Key down = bind(context, options -> ModKeyMappings.SHIP_DOWN, LEFT_CONTROL);
		try {
			int before = triggers(context);
			context.getInput().holdKey(GLFW.GLFW_KEY_LEFT_CONTROL);
			press(context, 0);
			context.getInput().releaseKey(GLFW.GLFW_KEY_LEFT_CONTROL);
			context.waitTicks(2);
			expectBar(context, 1, "Ctrl gauche = descendre");
			expect(triggers(context) == before + 1, "Ctrl gauche = descendre : le chiffre déclenche");
			context.getInput().holdKey(GLFW.GLFW_KEY_RIGHT_CONTROL);
			press(context, 3);
			context.getInput().releaseKey(GLFW.GLFW_KEY_RIGHT_CONTROL);
			context.waitTicks(2);
			expectBar(context, 3, "Ctrl droit + 4");
			expect(triggers(context) == before + 1, "Ctrl droit + 4 ne déclenche rien");
		} finally {
			bind(context, options -> ModKeyMappings.SHIP_DOWN, down);
		}

		// « S'accroupir » fait se lever : accord rapide, relâché avant que le tick ne le voie.
		InputConstants.Key sneak = bind(context, options -> options.keyShift, LEFT_CONTROL);
		try {
			context.getInput().holdControl();
			context.getInput().holdKey(options -> options.keyHotbarSlots[1]);
			expectBar(context, 3, "Ctrl gauche = s'accroupir");
			context.getInput().releaseKey(options -> options.keyHotbarSlots[1]);
			context.getInput().releaseControl();
		} finally {
			bind(context, options -> options.keyShift, sneak);
		}
		context.waitTicks(5);
	}

	/** Course en mode « basculer », portée par Ctrl gauche : la barre change, la course non ; Ctrl seul la bascule toujours. */
	private static void toggledSprint(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.options.toggleSprint().set(true));
		try {
			expect(!sprinting(context), "course coupée au départ");
			chooseBar(context, 1);
			expectBar(context, 1, "course à bascule, Ctrl + 2");
			expect(!sprinting(context), "Ctrl + 2 n'a pas mis la course en marche");
			context.getInput().holdControl();
			context.getInput().pressKey(options -> options.keyHotbarSlots[2]);
			context.getInput().pressKey(options -> options.keyHotbarSlots[3]);
			context.getInput().releaseControl();
			context.waitTicks(2);
			expectBar(context, 3, "Ctrl tenu, 3 puis 4");
			expect(!sprinting(context), "Ctrl tenu, 3 puis 4 : course toujours coupée");

			context.getInput().holdControl();
			context.getInput().releaseControl();
			context.waitTick();
			expect(sprinting(context), "Ctrl seul met la course en marche");
			chooseBar(context, 1);
			expect(sprinting(context), "Ctrl + 2 ne la coupe pas");
			context.getInput().holdKey(GLFW.GLFW_KEY_RIGHT_CONTROL);
			press(context, 3);
			context.getInput().releaseKey(GLFW.GLFW_KEY_RIGHT_CONTROL);
			context.waitTicks(2);
			expectBar(context, 3, "Ctrl droit + 4");
			expect(sprinting(context), "Ctrl droit + 4 ne touche pas à la course");
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.toggleSprint().set(false);
				minecraft.options.keySprint.setDown(false);
			});
		}
	}

	/** F7 : Ctrl + chiffre montre le numéro de la barre, et lui seul, deux secondes. F1 : rien. */
	private static void hiddenHud(ClientGameTestContext context) {
		context.waitTicks(45);
		context.getInput().pressKey(ModKeyMappings.HUD_TOGGLE);
		context.waitTicks(2);
		expect(context.computeOnClient(minecraft -> ModHud.hidden()), "F7 : interfaces du mod masquées");
		// Message d'action de F7 effacé.
		context.waitTicks(70);
		Shots.take(context, "barres_14_f7_avant");
		chooseBar(context, 1);
		Shots.take(context, "barres_15_f7_barre_choisie");
		chooseBar(context, 2);
		Shots.take(context, "barres_16_f7_barre_vide");
		context.waitTicks(45);
		Shots.take(context, "barres_17_f7_apres");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		chooseBar(context, 1);
		expectBar(context, 1, "F1, Ctrl + 2");
		Shots.take(context, "barres_18_f1_barre_choisie");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.getInput().pressKey(ModKeyMappings.HUD_TOGGLE);
		context.waitTicks(2);
		expect(!context.computeOnClient(minecraft -> ModHud.hidden()), "F7 : interfaces du mod rendues");
	}

	private static void terminal(ClientGameTestContext context, TestServerContext server) {
		chooseBar(context, 1);
		openToolbarTab(context);
		expect(context.computeOnClient(minecraft -> ((TerminalScreen) minecraft.gui.screen()).editedBar()) == 1, "terminal ouvert sur la barre affichée");
		context.getInput().setCursorPos(1, 1);
		context.waitTicks(3);
		Shots.take(context, "barres_07_terminal_fr");

		// Barre 6 : premier emplacement, grille, première action (amortisseurs). Lignes de 11 pixels sous les onglets des barres.
		clickOn(context, screen -> screen.barTabCenter(5));
		expect(context.computeOnClient(minecraft -> ((TerminalScreen) minecraft.gui.screen()).editedBar()) == 5, "barre 6 choisie à la souris");
		clickOn(context, screen -> below(screen, 28));
		context.getInput().setCursorPos(1, 1);
		context.waitTicks(3);
		Shots.take(context, "barres_08_terminal_cible");
		clickOn(context, screen -> below(screen, 43));
		clickOn(context, screen -> below(screen, 29));
		context.waitTicks(5);
		Optional<ActionSlot> set = server.computeOnServer(minecraftServer -> cockpit(minecraftServer).actionList(5).get(0));
		expect(set.isPresent() && set.get().target() instanceof ActionTarget.GridRef, "barre 6, emplacement 1 réglé par le terminal : " + set);
		context.getInput().setCursorPos(1, 1);
		context.waitTicks(3);
		Shots.take(context, "barres_09_terminal_barre_6");
		expect(server.computeOnServer(minecraftServer -> cockpit(minecraftServer).seatControl().equipped()) == CockpitBlockEntity.slotId(0, 4),
			"régler la barre 6 ne range pas l'équipement de la barre 1");
		expectBar(context, 1, "régler une barre ne change pas celle qui est affichée");
		closeScreen(context);

		setLanguage(context, "en_us");
		openToolbarTab(context);
		Shots.take(context, "barres_10_terminal_en");
		closeScreen(context);
		context.getInput().resizeWindow(1920, 1080);
		for (int scale : new int[] {2, 3, 4}) {
			guiScale(context, scale);
			chooseBar(context, 1);
			Shots.take(context, "barres_11_hud_en_echelle_" + scale);
			openToolbarTab(context);
			Shots.take(context, "barres_12_terminal_en_echelle_" + scale);
			closeScreen(context);
		}
		context.getInput().resizeWindow(854, 480);
		guiScale(context, 0);
		setLanguage(context, "fr_fr");
	}

	private static void emptyBars(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			for (int bar = 0; bar < CockpitBlockEntity.BARS; bar++) {
				cockpit(minecraftServer).setActionList(bar, ActionList.EMPTY);
			}
		});
		context.waitFor(minecraft -> !ClientToolbar.active(), 40);
		int before = triggers(context);
		chooseBar(context, 4);
		Shots.take(context, "barres_13_toutes_vides");
		expectBar(context, 4, "Ctrl + 5, six barres vides");
		expectNothing(context, before, "Ctrl + 5, six barres vides");
		press(context, 2);
		expect(vanillaSlot(context) == 2, "six barres vides : un chiffre seul reste à Minecraft");

		server.runOnServer(minecraftServer -> player(minecraftServer).stopRiding());
		context.waitFor(minecraft -> ClientToolbar.toolbar() == null, 40);
		context.waitTicks(5);
		chooseBar(context, 3);
		expect(vanillaSlot(context) == 3, "debout : Ctrl + 4 choisit l'emplacement 4 de Minecraft, comme avant");
		sit(context, server);
		expectBar(context, 0, "rassis : barre 1");
	}

	/** Vaisseau recréé dans le Nether, pilote rassis d'office : barre 3 toujours affichée. Un autre poste du même vaisseau : barre 1. */
	private static void reseated(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> cockpit(minecraftServer).setActionList(2, ActionList.EMPTY.with(0,
			Optional.of(new ActionSlot(new ActionTarget.BlockRef(hosted(minecraftServer, InteriorLightBlockEntity.class).blockId()), "onoff")))));
		context.waitFor(minecraft -> ClientToolbar.active(), 40);
		chooseBar(context, 2);
		expectBar(context, 2, "avant le passage");
		boolean lit = lampOn(server);

		server.runCommand("execute in minecraft:the_nether run forceload add -16 -16 16 16");
		boolean gone = false;
		for (int tick = 0; tick < 600 && !gone; tick++) {
			gone = server.computeOnServer(minecraftServer -> ShipTransfer.transfer(ship(minecraftServer), minecraftServer.getLevel(Level.NETHER),
				new Vec3(0.5, 170.0, 0.5), null) != null);
			context.waitTick();
		}
		expect(gone, "vaisseau passé dans le Nether");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == Level.NETHER && ClientToolbar.toolbar() != null, 600);
		context.waitTicks(10);
		expectBar(context, 2, "changement de dimension");
		int before = triggers(context);
		press(context, 0);
		expect(triggers(context) == before + 1 && lampOn(server) != lit, "1 après le passage : premier emplacement de la barre 3");
		Shots.take(context, "barres_19_autre_dimension");

		BlockPos other = server.computeOnServer(minecraftServer -> {
			BlockPos seat = cockpit(minecraftServer).gridPos().offset(2, 0, 1);
			ShipEntity ship = ship(minecraftServer);
			ship.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
			InteractionResult result = ship.trySeat(player(minecraftServer), seat);
			expect(result == InteractionResult.SUCCESS, "passé à l'autre poste : " + result);
			return seat;
		});
		context.waitFor(minecraft -> ClientToolbar.toolbar() != null && ClientToolbar.toolbar().seat().equals(other), 40);
		expectBar(context, 0, "autre poste du même vaisseau : barre 1");
	}

	// --- Construction --------------------------------------------------------------------------------------

	private static void buildShip(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("tp @a 1.5 -57 8.5 180 20");
		server.runCommand("fill " + pos(DECK) + " " + pos(DECK.offset(3, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(DECK.offset(1, 1, 1)) + " spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock " + pos(DECK.offset(2, 1, 1)) + " spacecraft:battery");
		server.runCommand("setblock " + pos(DECK.offset(0, 1, 1)) + " spacecraft:interior_light");
		server.runCommand("setblock " + pos(DECK.offset(3, 1, 0)) + " spacecraft:gatling_gun[facing=north]");
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble " + pos(DECK));
		server.runCommand("spacecraft ship anchor nearest on");
		context.waitTicks(10);
		server.runOnServer(minecraftServer -> {
			InteriorLightBlockEntity light = hosted(minecraftServer, InteriorLightBlockEntity.class);
			BatteryBlockEntity battery = hosted(minecraftServer, BatteryBlockEntity.class);
			WeaponBlockEntity gun = hosted(minecraftServer, WeaponBlockEntity.class);
			battery.setStored(battery.capacity());
			light.setCustomName("Phare avant");
			gun.setCustomName("Gatling bâbord");
			CockpitBlockEntity cockpit = cockpit(minecraftServer);
			cockpit.setToolbar(ActionList.EMPTY
				.with(0, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")))
				.with(1, Optional.of(new ActionSlot(new ActionTarget.BlockRef(battery.blockId()), "onoff")))
				.with(4, Optional.of(new ActionSlot(new ActionTarget.BlockRef(gun.blockId()), EquipService.EQUIP))));
			cockpit.setActionList(1, ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff"))));
			cockpit.setActionList(3, ActionList.EMPTY.with(8, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "lock_toggle"))));
		});
	}

	private static void sit(ClientGameTestContext context, TestServerContext server) {
		InteractionResult result = server.computeOnServer(minecraftServer -> ship(minecraftServer).trySeat(player(minecraftServer),
			cockpit(minecraftServer).gridPos()));
		expect(result == InteractionResult.SUCCESS, "assis au poste : " + result);
		context.waitFor(minecraft -> ClientToolbar.toolbar() != null, 100);
		context.waitTicks(10);
	}

	/** Le vaisseau du test, dans le niveau du joueur. */
	private static ShipEntity ship(MinecraftServer server) {
		ServerPlayer player = player(server);
		return ShipManager.get(player.level()).nearest(player.position(), 16.0).orElseThrow(() -> new AssertionError("Aucun vaisseau"));
	}

	private static <T extends SEBlockEntity> T hosted(MinecraftServer server, Class<T> type) {
		for (SEBlockEntity blockEntity : List.copyOf(ship(server).blockEntityHost().blockEntities())) {
			if (type.isInstance(blockEntity)) {
				return type.cast(blockEntity);
			}
		}
		throw new AssertionError("Bloc absent du vaisseau : " + type.getSimpleName());
	}

	private static CockpitBlockEntity cockpit(MinecraftServer server) {
		return hosted(server, CockpitBlockEntity.class);
	}

	private static boolean lampOn(TestServerContext server) {
		return server.computeOnServer(minecraftServer -> hosted(minecraftServer, InteriorLightBlockEntity.class).isEnabled());
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	// --- Clavier, souris et contrôles ------------------------------------------------------------------------

	/** Ctrl + le chiffre de l'emplacement {@code slot} (0 à 8), par le clavier. */
	private static void chooseBar(ClientGameTestContext context, int slot) {
		context.getInput().holdControl();
		context.getInput().pressKey(options -> options.keyHotbarSlots[slot]);
		context.getInput().releaseControl();
		context.waitTicks(2);
	}

	private static void press(ClientGameTestContext context, int slot) {
		context.getInput().pressKey(options -> options.keyHotbarSlots[slot]);
		context.waitTicks(5);
	}

	/** Donne la touche {@code key} à une commande ; rend celle qu'elle avait. */
	private static InputConstants.Key bind(ClientGameTestContext context, Function<Options, KeyMapping> command, InputConstants.Key key) {
		return context.computeOnClient(minecraft -> {
			KeyMapping mapping = command.apply(minecraft.options);
			InputConstants.Key before = KeyMappingHelper.getBoundKeyOf(mapping);
			mapping.setKey(key);
			KeyMapping.resetMapping();
			return before;
		});
	}

	private static boolean sprinting(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.options.keySprint.isDown());
	}

	private static int triggers(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ClientToolbar.triggers);
	}

	private static int vanillaSlot(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
	}

	private static void expectBar(ClientGameTestContext context, int bar, String what) {
		int shown = context.computeOnClient(minecraft -> ClientToolbar.bar());
		expect(shown == bar, what + " : barre " + (shown + 1) + " affichée au lieu de " + (bar + 1));
	}

	/** Aucun déclenchement depuis {@code triggers}, emplacement de Minecraft inchangé. */
	private static void expectNothing(ClientGameTestContext context, int triggers, String what) {
		expect(triggers(context) == triggers, what + " : une action est partie");
		expect(vanillaSlot(context) == VANILLA_SLOT, what + " : emplacement de Minecraft changé");
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void openToolbarTab(ClientGameTestContext context) {
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().seated(), 100);
		clickOn(context, screen -> screen.tabCenter(TerminalScreen.Tab.TOOLBAR));
		context.waitTicks(3);
	}

	/** Point de la première colonne de l'éditeur, {@code dy} pixels sous le centre des onglets de barre. */
	private static int[] below(TerminalScreen screen, int dy) {
		int[] first = screen.barTabCenter(0);
		return new int[] {first[0] + 30, first[1] + dy};
	}

	private static void clickOn(ClientGameTestContext context, Function<TerminalScreen, int[]> point) {
		double[] window = context.computeOnClient(minecraft -> {
			int[] gui = point.apply((TerminalScreen) minecraft.gui.screen());
			return new double[] {(double) gui[0] * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				(double) gui[1] * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(3);
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	private static void guiScale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
	}

	private static void setLanguage(ClientGameTestContext context, String code) {
		if (context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected().equals(code))) {
			return;
		}
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient((Minecraft minecraft) -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}
}
