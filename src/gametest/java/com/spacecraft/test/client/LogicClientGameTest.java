package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.logic.TimerScreen;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Logique (P9, lot 2 ; captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>terminal de grille ouvert par K sur un bloc visé : liste ({@code terminal_01}), filtre, choix d'un bloc et
 *       renommage au clavier ({@code terminal_02}) ;</li>
 *   <li>écran de la minuterie ({@code timer_01}), choix d'une cible dans l'éditeur ({@code timer_02}), emplacement rempli
 *       par l'éditeur (grille, amortisseurs) ;</li>
 *   <li>assis au poste d'un vaisseau : barre d'outils au HUD à la place de la barre vanilla ({@code toolbar_01}) ; touche 3 :
 *       action exécutée, emplacement vanilla inchangé ; en créatif, C + 1 ne sauvegarde aucune barre ; F3 + 2 reste à
 *       vanilla (graphiques) ; K assis : terminal avec l'onglet « Barre d'outils » ({@code terminal_03}) ;</li>
 *   <li>K n'entre en conflit avec aucune touche.</li>
 * </ul>
 */
public class LogicClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos BATTERY = new BlockPos(0, FLOOR_Y, -3);
	private static final BlockPos TIMER = new BlockPos(1, FLOOR_Y, -3);
	private static final BlockPos LIGHT = new BlockPos(-1, FLOOR_Y, -3);
	private static final BlockPos DECK = new BlockPos(10, FLOOR_Y, -6);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		checkKeyConflicts(context);
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			server.runCommand("setblock " + pos(LIGHT.west()) + " spacecraft:small_cargo_container");
			server.runCommand("setblock " + pos(LIGHT) + " spacecraft:interior_light");
			server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
			server.runCommand("setblock " + pos(TIMER) + " spacecraft:timer_block[facing=south]");
			server.runCommand("setblock " + pos(TIMER.east()) + " spacecraft:sensor[facing=south]");
			server.runCommand("setblock " + pos(TIMER.east(2)) + " spacecraft:event_controller[facing=south]");
			server.runCommand("setblock " + pos(TIMER.east(3)) + " spacecraft:button_panel[facing=south]");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 20");
			context.waitTicks(10);
			server.runOnServer(minecraftServer -> {
				ServerLevel level = minecraftServer.overworld();
				BatteryBlockEntity battery = TestBatteries.at(level, BATTERY);
				battery.setStored(battery.capacity());
				battery.setCustomName("Batterie principale");
				battery.addGroup("Énergie");
				if (level.getBlockEntity(LIGHT) instanceof InteriorLightBlockEntity light && level.getBlockEntity(TIMER) instanceof TimerBlockEntity timer) {
					light.addGroup("Éclairage");
					timer.setCustomName("Minuterie sas");
					timer.setDelayTicks(60);
					timer.setActionList(0, ActionList.EMPTY
						.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff")))
						.with(1, Optional.of(new ActionSlot(new ActionTarget.BlockRef(timer.blockId()), "start"))));
				}
			});
			world.getConnection().waitForChunksRender();

			terminal(context, server);
			timer(context, server);
			otherScreens(context, server);
			toolbar(context, server, world);
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** K n'est prise par aucune autre touche (vanilla ou du mod). */
	private static void checkKeyConflicts(ClientGameTestContext context) {
		String conflicts = context.computeOnClient(minecraft -> {
			StringBuilder found = new StringBuilder();
			for (KeyMapping mapping : minecraft.options.keyMappings) {
				if (mapping != ModKeyMappings.TERMINAL && mapping.same(ModKeyMappings.TERMINAL)) {
					found.append(mapping.getName()).append(' ');
				}
			}
			return found.toString();
		});
		if (!conflicts.isEmpty()) {
			throw new AssertionError("Touche du terminal en conflit avec : " + conflicts);
		}
	}

	/** Clic gauche au point de l'interface (coordonnées mises à l'échelle). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Coin haut-gauche du panneau de l'écran ouvert (coordonnées de l'interface). */
	private static int[] panel(ClientGameTestContext context, int width, int height) {
		return context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - width) / 2, (minecraft.getWindow().getGuiScaledHeight() - height) / 2});
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Terminal du monde : liste, filtre, choix de la minuterie, renommage au clavier. */
	private static void terminal(ClientGameTestContext context, TestServerContext server) {
		context.getInput().lookAt(BATTERY);
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).size() >= 6, 100);
		context.waitTicks(3);
		Shots.take(context, "terminal_01_liste");
		int[] origin = panel(context, 400, 226);
		// Filtre : clic dans le champ, saisie ; première ligne : la minuterie.
		click(context, origin[0] + 30, origin[1] + 38);
		context.getInput().typeChars("Minut");
		context.waitTicks(2);
		click(context, origin[0] + 40, origin[1] + 49 + 5);
		// Nom : effacer (fin puis retours arrière), retaper, Entrée.
		click(context, origin[0] + 240, origin[1] + 63);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 20; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.getInput().typeChars("Minuterie B");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).entries().stream().anyMatch(entry -> entry.name().equals("Minuterie B")), 100);
		context.waitTicks(3);
		Shots.take(context, "terminal_02_detail");
		String name = server.computeOnServer(minecraftServer -> ((TimerBlockEntity) minecraftServer.overworld().getBlockEntity(TIMER)).customName());
		if (!name.equals("Minuterie B")) {
			throw new AssertionError("Renommage par le terminal : " + name);
		}
		closeScreen(context);
	}

	/** Écran de la minuterie : liste existante, choix d'une cible, puis amortisseurs de la grille dans l'emplacement 3. */
	private static void timer(ClientGameTestContext context, TestServerContext server) {
		context.getInput().lookAt(TIMER);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(TimerScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).received(), 100);
		context.waitTicks(5);
		Shots.take(context, "timer_01_ecran");
		int[] origin = panel(context, 320, 229);
		// Éditeur : sous l'en-tête et les réglages (33 + 34 + 2 + 2), titre puis lignes de 11 pixels.
		int editorY = origin[1] + 71;
		click(context, origin[0] + 60, editorY + 12 + 2 * 11 + 5);
		context.waitTicks(3);
		Shots.take(context, "timer_02_choix_cible");
		// Première ligne des cibles (sous le filtre) : la grille ; puis première action : amortisseurs.
		click(context, origin[0] + 40, editorY + 27 + 5);
		click(context, origin[0] + 40, editorY + 13 + 5);
		String slot = server.computeOnServer(minecraftServer -> ((TimerBlockEntity) minecraftServer.overworld().getBlockEntity(TIMER)).actionList(0)
			.get(2).map(ActionSlot::actionId).orElse("vide"));
		SpaceCraft.LOGGER.info("[LogicTest] emplacement 3 rempli par l'éditeur : {}", slot);
		if (!slot.equals("dampeners_toggle")) {
			throw new AssertionError("Emplacement 3 de la minuterie : " + slot);
		}
		closeScreen(context);
	}

	/** Écrans du capteur, du contrôleur d'événements et du panneau de boutons (accroupi : configuration). */
	private static void otherScreens(ClientGameTestContext context, TestServerContext server) {
		// Plus près de la rangée : le panneau de boutons serait hors de portée depuis l'origine.
		server.runCommand("tp @a 2.5 " + FLOOR_Y + " 0.5 180 20");
		context.waitTicks(5);
		String[] names = {"logic_01_capteur", "logic_02_controleur", "logic_03_boutons"};
		for (int i = 0; i < names.length; i++) {
			context.getInput().lookAt(TIMER.east(i + 1));
			context.waitTicks(2);
			boolean sneak = i == 2;
			if (sneak) {
				context.getInput().holdKey(options -> options.keyShift);
				context.waitTicks(2);
			}
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(minecraft -> minecraft.gui.screen() instanceof com.spacecraft.client.logic.LogicBlockScreen, 100);
			if (sneak) {
				context.getInput().releaseKey(options -> options.keyShift);
			}
			int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
			context.waitFor(minecraft -> ClientTerminal.view(containerId).received(), 100);
			context.waitTicks(5);
			Shots.take(context, names[i]);
			closeScreen(context);
		}
	}

	/** Assis au poste : barre du poste au HUD, chiffres, C + chiffre, F3 + chiffre, terminal assis. */
	private static void toolbar(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("fill " + pos(DECK) + " " + pos(DECK.offset(3, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(DECK.offset(1, 1, 1)) + " spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock " + pos(DECK.offset(2, 1, 1)) + " spacecraft:battery");
		server.runCommand("setblock " + pos(DECK.offset(0, 1, 1)) + " spacecraft:interior_light");
		server.runCommand("setblock " + pos(DECK.offset(3, 1, 1)) + " spacecraft:atmospheric_thruster[orientation=up_north]");
		// Minuterie à côté du nez du poste de 6 cases (le nez est en (1, 1, 0), devant le siège).
		server.runCommand("setblock " + pos(DECK.offset(2, 1, 0)) + " spacecraft:timer_block[facing=north]");
		context.waitTicks(2);
		server.runCommand("spacecraft ship assemble " + pos(DECK));
		server.runCommand("spacecraft ship anchor nearest on");
		context.waitTicks(10);
		server.runCommand("give @a minecraft:diamond 7");
		String seated = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).nearest(Vec3.atCenterOf(DECK), 8.0).orElse(null);
			if (ship == null || ship.blockEntityHost() == null) {
				return "pas de vaisseau";
			}
			CockpitBlockEntity cockpit = null;
			InteriorLightBlockEntity light = null;
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				switch (blockEntity) {
					case CockpitBlockEntity found -> cockpit = found;
					case InteriorLightBlockEntity found -> light = found;
					case BatteryBlockEntity battery -> battery.setStored(battery.capacity());
					case ThrusterBlockEntity thruster -> thruster.addGroup("Propulseurs");
					default -> {
					}
				}
			}
			if (cockpit == null || light == null) {
				return "poste ou lampe absents";
			}
			ActionTarget lamp = new ActionTarget.BlockRef(light.blockId());
			ActionTarget thrusters = new ActionTarget.GroupRef("Propulseurs");
			cockpit.setToolbar(ActionList.EMPTY
				.with(0, Optional.of(new ActionSlot(lamp, "onoff")))
				.with(1, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle")))
				.with(2, Optional.of(new ActionSlot(thrusters, "off")))
				.with(3, Optional.of(new ActionSlot(thrusters, "on")))
				.with(5, Optional.of(new ActionSlot(new ActionTarget.GroupRef("Inconnu"), "on"))));
			InteractionResult result = ship.trySeat(player(minecraftServer), cockpit.gridPos());
			return result.toString();
		});
		SpaceCraft.LOGGER.info("[LogicTest] assis au poste : {}", seated);
		context.waitFor(minecraft -> ClientToolbar.active(), 100);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "toolbar_01_hud");

		// Touche 3 : arrêt du groupe de propulseurs ; l'emplacement vanilla ne bouge pas.
		int selectedBefore = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		context.getInput().pressKey(options -> options.keyHotbarSlots[2]);
		context.waitTicks(5);
		boolean thrustersOff = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ShipManager.get(minecraftServer.overworld()).nearest(Vec3.atCenterOf(DECK), 8.0).orElse(null);
			return ship != null && ship.blockEntityHost().blockEntities().stream().filter(be -> be instanceof ThrusterBlockEntity).noneMatch(SEBlockEntity::isEnabled);
		});
		int selectedAfter = context.computeOnClient(minecraft -> minecraft.player.getInventory().getSelectedSlot());
		if (!thrustersOff || selectedAfter != selectedBefore) {
			throw new AssertionError("Touche 3 assis : propulseurs arrêtés " + thrustersOff + ", emplacement vanilla " + selectedBefore + " → " + selectedAfter);
		}
		Shots.take(context, "toolbar_02_apres_touche");

		// Créatif : C (sauvegarder la barre) + 1 ne sauvegarde rien (la touche va à la barre du poste).
		List<ItemStack> savedBefore = context.computeOnClient(LogicClientGameTest::savedHotbar);
		int triggersBefore = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		context.getInput().holdKey(options -> options.keySaveHotbarActivator);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keySaveHotbarActivator);
		context.waitTicks(2);
		List<ItemStack> savedAfter = context.computeOnClient(LogicClientGameTest::savedHotbar);
		int triggersAfter = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		if (!ItemStack.listMatches(savedBefore, savedAfter) || triggersAfter != triggersBefore + 1) {
			throw new AssertionError("C + 1 assis : barre sauvegardée modifiée " + !ItemStack.listMatches(savedBefore, savedAfter)
				+ ", déclenchements " + triggersBefore + " → " + triggersAfter);
		}

		// F3 + 2 : graphiques vanilla, rien vers la barre du poste.
		boolean chartsBefore = context.computeOnClient(minecraft -> minecraft.getDebugOverlay().showFpsCharts());
		context.getInput().holdKey(GLFW.GLFW_KEY_F3);
		context.waitTicks(1);
		context.getInput().pressKey(GLFW.GLFW_KEY_2);
		context.waitTicks(1);
		context.getInput().releaseKey(GLFW.GLFW_KEY_F3);
		context.waitTicks(3);
		boolean chartsAfter = context.computeOnClient(minecraft -> minecraft.getDebugOverlay().showFpsCharts());
		int triggersDebug = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		if (chartsAfter == chartsBefore || triggersDebug != triggersAfter) {
			throw new AssertionError("F3 + 2 assis : graphiques " + chartsBefore + " → " + chartsAfter + ", déclenchements " + triggersAfter + " → " + triggersDebug);
		}
		context.runOnClient(minecraft -> {
			if (minecraft.getDebugOverlay().showFpsCharts()) {
				minecraft.getDebugOverlay().toggleFpsCharts();
			}
			if (minecraft.getDebugOverlay().showDebugScreen()) {
				minecraft.debugEntries.toggleDebugOverlay();
			}
		});

		// K assis : terminal du vaisseau, onglet de la barre d'outils.
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().seated(), 100);
		int[] toolbar = context.computeOnClient(minecraft -> ((TerminalScreen) minecraft.gui.screen()).tabCenter(TerminalScreen.Tab.TOOLBAR));
		click(context, toolbar[0], toolbar[1]);
		context.waitTicks(3);
		Shots.take(context, "terminal_03_barre");
		closeScreen(context);
		context.runOnClient(minecraft -> {
			if (minecraft.gui.screen() instanceof AbstractContainerScreen<?>) {
				minecraft.player.closeContainer();
			}
		});
	}

	private static List<ItemStack> savedHotbar(Minecraft minecraft) {
		return minecraft.getHotbarManager().get(0).load(minecraft.player.level().registryAccess());
	}
}
