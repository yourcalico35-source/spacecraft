package com.spacecraft.test.client;

import static com.spacecraft.test.client.SettingsCopyClientGameTest.bar;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import com.spacecraft.logic.EventCondition;
import com.spacecraft.logic.EventControllerBlockEntity;
import com.spacecraft.logic.LogicBlockEntity;
import com.spacecraft.logic.SensorBlockEntity;
import com.spacecraft.logic.TimerBlockEntity;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.payload.BlockSettingsPayload.Op;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * « Copier » et « Coller » dans les écrans qui ont leur propre mise en page, et dans l'écran générique d'une articulation (captures
 * {@code copie_*} dans build/run/clientGameTest/screenshots). Pour chaque écran, en anglais puis en français, à la plus petite interface
 * que Minecraft garantit (427 × 240, la plus serrée) : copie d'un bloc, infobulle de « Coller » sur son voisin, collage, bandeau. Puis
 * trois écrans aux autres échelles d'interface. Les boutons et le bandeau doivent tenir dans l'écran.
 */
public class SettingsCopyScreensClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final String UNSAVED = "Save the program first";

	/** Un écran : nom de capture, bloc, réglage du bloc copié (différent à chaque passage), bandeau attendu après le collage. */
	private record Case(String name, String block, String notice, BiConsumer<SEBlockEntity, Integer> tune) {
	}

	private static final List<Case> CASES = List.of(
		new Case("minuterie", "timer_block", "paste_timer.done", (block, pass) -> {
			((TimerBlockEntity) block).setDelayTicks(100 + 20 * pass);
			action(block, 0);
		}),
		new Case("capteur", "sensor", "pasted", (block, pass) -> {
			((SensorBlockEntity) block).setExtent(0, 10 + pass);
			action(block, 0);
		}),
		new Case("evenements", "event_controller", "pasted", (block, pass) -> {
			((EventControllerBlockEntity) block).configureCondition("charge", EventCondition.Comparator.AT_MOST, 0.2 + pass, EventCondition.Combine.ALL);
			action(block, 0);
		}),
		new Case("boutons", "button_panel", "pasted", (block, pass) -> {
			((ButtonPanelBlockEntity) block).setLabel(0, "Porte " + pass);
			action(block, 1);
		}),
		new Case("programme", "programmable_block", "paste_program.done", (block, pass) ->
			((ProgrammableBlockEntity) block).setSource("echo(\"essai " + pass + "\")")),
		new Case("projecteur", "projector", "pasted", (block, pass) -> ((ProjectorBlockEntity) block).setOffset(new BlockPos(1, pass + 1, 0))),
		new Case("commande", "remote_control", "pasted", (block, pass) -> ((RemoteControlBlockEntity) block).setSpeedLimit(30 + pass)),
		new Case("batterie", "battery", "pasted", (block, pass) ->
			((BatteryBlockEntity) block).setChargeMode(pass == 0 ? BatteryBlockEntity.ChargeMode.RECHARGE : BatteryBlockEntity.ChargeMode.DISCHARGE)),
		new Case("gravite", "gravity_generator", "pasted", (block, pass) -> ((GravityGeneratorBlockEntity) block).configure(3, 4 + pass, 5, 0.5F, true)),
		new Case("balise", "beacon", "pasted", (block, pass) -> ((TransmitterBlockEntity) block).configure(null, "", 200 + 100 * pass, true)),
		new Case("trieur", "conveyor_sorter", "pasted", (block, pass) ->
			((ConveyorSorterBlockEntity) block).setFilterSlot(pass, new ItemStack(Items.IRON_INGOT))),
		new Case("articulation", "rotor", "paste_joint.done", (block, pass) -> ((JointBaseBlockEntity) block).setVelocity(0.5 + pass)));

	private static void action(SEBlockEntity block, int slot) {
		LogicBlockEntity logic = (LogicBlockEntity) block;
		logic.setActionList(0, logic.actionList(0).with(slot, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "dampeners_toggle", ActionArg.NONE))));
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		SettingsCopyClientGameTest.setLanguage(context, "en_us");
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			scene(context, server);
			world.getConnection().waitForChunksRender();
			for (Case screen : CASES) {
				copyAndPaste(context, server, screen, "en", 0);
			}
			SettingsCopyClientGameTest.close(context);
			SettingsCopyClientGameTest.setLanguage(context, "fr_fr");
			for (Case screen : CASES) {
				copyAndPaste(context, server, screen, "fr", 1);
			}
			scales(context, server);
			partlyPasted(context, server);
			SettingsCopyClientGameTest.close(context);
			SettingsCopyClientGameTest.setLanguage(context, "en_us");
			typedAndUnsaved(context, server);
			SettingsCopyClientGameTest.close(context);
		} finally {
			guiScale(context, scale);
			context.getInput().resizeWindow(854, 480);
			SettingsCopyClientGameTest.setLanguage(context, "en_us");
		}
	}

	// --- Scène -----------------------------------------------------------------------------------------------

	/** Bloc copié (rangée du fond) et bloc visé (devant), séparés d'un bloc. */
	private static BlockPos pos(int index, boolean target) {
		return new BlockPos(index * 2 - CASES.size(), FLOOR_Y + 1, target ? -2 : -5);
	}

	private static String text(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void scene(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 2.5 180 0");
		server.runCommand("fill " + text(pos(0, false).below()) + " " + text(pos(CASES.size() - 1, true).below()) + " spacecraft:light_armor_block");
		for (int i = 0; i < CASES.size(); i++) {
			for (boolean target : new boolean[] {false, true}) {
				server.runCommand("setblock " + text(pos(i, target)) + " spacecraft:" + CASES.get(i).block());
			}
		}
		server.runOnServer(minecraftServer -> {
			for (int i = 0; i < CASES.size(); i++) {
				for (boolean target : new boolean[] {false, true}) {
					switch (block(minecraftServer, pos(i, target))) {
						// Pas de tête automatique : elle ferait naître un vaisseau devant les captures.
						case JointBaseBlockEntity joint -> joint.setAutoHead(false);
						case ProjectorBlockEntity projector -> projector.setPlan(plan());
						case BatteryBlockEntity battery -> battery.setStored(battery.capacity() / 2.0);
						default -> {
						}
					}
				}
			}
		});
		SettingsCopyClientGameTest.waitServer(context, server, minecraftServer -> {
			GridContext first = block(minecraftServer, pos(0, false)).gridContext();
			for (int i = 0; i < CASES.size(); i++) {
				for (boolean target : new boolean[] {false, true}) {
					GridContext grid = block(minecraftServer, pos(i, target)).gridContext();
					if (first == null || grid == null || grid.grid() != first.grid()) {
						return false;
					}
				}
			}
			return true;
		}, "tous les blocs dans une seule grille");
	}

	private static BlueprintData plan() {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 0, 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		return BlueprintData.capture(UUID.randomUUID(), "Essai", UUID.randomUUID(), "Testeur", System.currentTimeMillis(), storage,
			state -> state.is(ModBlocks.PROJECTOR));
	}

	private static SEBlockEntity block(MinecraftServer server, BlockPos pos) {
		if (!(server.overworld().getBlockEntity(pos) instanceof SEBlockEntity block)) {
			throw new AssertionError("bloc absent en " + text(pos));
		}
		return block;
	}

	/** Ouvre l'écran du bloc, le sien s'il en a un, et attend son état et ses boutons. */
	private static void open(ClientGameTestContext context, TestServerContext server, BlockPos pos) {
		SettingsCopyClientGameTest.close(context);
		server.runCommand("tp @a " + (pos.getX() + 0.5) + " " + (FLOOR_Y + 1) + " 0.5 180 0");
		context.waitTicks(3);
		server.runOnServer(minecraftServer -> {
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			SEBlockEntity block = block(minecraftServer, pos);
			if (block instanceof MenuProvider provider) {
				player.openMenu(provider);
			} else {
				BlockConfigService.open(player, block.gridContext(), block.gridPos());
			}
		});
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof SettingsCopyBar.Host
			&& ClientBlockScreens.state(minecraft.player.containerMenu.containerId) != null && bar(minecraft).buttonCenter(Op.PASTE) != null, 100);
		context.waitTicks(3);
	}

	private static void waitNotice(ClientGameTestContext context, String key) {
		SettingsCopyClientGameTest.waitNotice(context, context.computeOnClient(minecraft -> Component.translatable("gui.spacecraft.config." + key).getString()));
	}

	/** Les deux boutons entiers dans la fenêtre. */
	private static void buttonsOnScreen(ClientGameTestContext context, String name) {
		for (Op op : new Op[] {Op.COPY, Op.PASTE}) {
			int[] center = context.computeOnClient(minecraft -> bar(minecraft).buttonCenter(op));
			int[] window = context.computeOnClient(minecraft -> new int[] {minecraft.getWindow().getGuiScaledWidth(), minecraft.getWindow().getGuiScaledHeight()});
			int half = SettingsCopyBar.buttonWidth(op) / 2;
			if (center[0] - half < 0 || center[0] + half > window[0] || center[1] - SettingsCopyBar.HEIGHT / 2 < 0
				|| center[1] + SettingsCopyBar.HEIGHT / 2 + 1 > window[1]) {
				throw new AssertionError(name + " : bouton " + op + " hors de la fenêtre " + window[0] + " × " + window[1]);
			}
		}
	}

	// --- Étapes ----------------------------------------------------------------------------------------------

	private static void copyAndPaste(ClientGameTestContext context, TestServerContext server, Case screen, String language, int pass) {
		int index = CASES.indexOf(screen);
		String name = "copie_%02d_%s_%s".formatted(index + 1, screen.name(), language);
		server.runOnServer(minecraftServer -> {
			screen.tune().accept(block(minecraftServer, pos(index, false)), pass);
			if (block(minecraftServer, pos(index, true)) instanceof TimerBlockEntity timer) {
				// Minuterie visée en marche, loin de son échéance : le collage l'arrête.
				timer.setDelayTicks(1200);
				timer.start();
			}
		});
		open(context, server, pos(index, false));
		buttonsOnScreen(context, name);
		SettingsCopyClientGameTest.clickButton(context, Op.COPY);
		waitNotice(context, "copied");
		open(context, server, pos(index, true));
		if (!SettingsCopyClientGameTest.canPaste(context)) {
			throw new AssertionError(name + " : « Coller » devrait répondre");
		}
		SettingsCopyClientGameTest.tooltipShot(context, Op.PASTE, name + "_a_infobulle");
		SettingsCopyClientGameTest.clickButton(context, Op.PASTE);
		waitNotice(context, screen.notice());
		SettingsCopyClientGameTest.shot(context, name + "_b_colle");
		if (server.computeOnServer(minecraftServer -> block(minecraftServer, pos(index, true)) instanceof TimerBlockEntity timer && timer.running())) {
			throw new AssertionError(name + " : minuterie encore en marche après le collage");
		}
	}

	private static int index(String name) {
		return CASES.stream().map(Case::name).toList().indexOf(name);
	}

	/**
	 * Collages dont une partie est refusée, en français (le plus long) : le bandeau dit aussi que la minuterie ou le programme a été arrêté.
	 * Puis un programme vide, qui n'efface pas celui en place.
	 */
	private static void partlyPasted(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			TimerBlockEntity timer = (TimerBlockEntity) block(minecraftServer, pos(index("minuterie"), false));
			timer.setDelayTicks(300);
			timer.setActionList(0, timer.actionList(0).with(1, Optional.of(new ActionSlot(ActionTarget.GridRef.INSTANCE, "action_inconnue", ActionArg.NONE))));
			ProgrammableBlockEntity program = (ProgrammableBlockEntity) block(minecraftServer, pos(index("programme"), false));
			program.setSource("echo(\"un texte trop long\")");
			program.setFrequency(ProgrammableBlockEntity.Frequency.TICK_100);
		});
		copyThenPaste(context, server, "minuterie", "paste_timer.partial", "copie_partielle_minuterie");
		int limit = server.computeOnServer(minecraftServer -> {
			int before = ProgramSettings.sourceMaxChars;
			ProgramSettings.sourceMaxChars = 4;
			return before;
		});
		try {
			copyThenPaste(context, server, "programme", "paste_program.partial", "copie_partielle_programme");
		} finally {
			server.runOnServer(minecraftServer -> ProgramSettings.sourceMaxChars = limit);
		}
		server.runOnServer(minecraftServer -> ((ProgrammableBlockEntity) block(minecraftServer, pos(index("programme"), false))).setSource(""));
		copyThenPaste(context, server, "programme", "paste_empty", "copie_programme_vide");
		server.runOnServer(minecraftServer -> ((ProgrammableBlockEntity) block(minecraftServer, pos(index("programme"), false))).setSource("echo(1)"));
	}

	private static void copyThenPaste(ClientGameTestContext context, TestServerContext server, String name, String notice, String shot) {
		open(context, server, pos(index(name), false));
		SettingsCopyClientGameTest.clickButton(context, Op.COPY);
		waitNotice(context, "copied");
		open(context, server, pos(index(name), true));
		SettingsCopyClientGameTest.clickButton(context, Op.PASTE);
		waitNotice(context, notice);
		SettingsCopyClientGameTest.shot(context, shot);
	}

	/** Trois écrans denses aux échelles 1 à 4, en français : plus grande fenêtre, puis la plus petite que Minecraft accorde à l'échelle 4. */
	private static void scales(ClientGameTestContext context, TestServerContext server) {
		for (int scale = 1; scale <= 4; scale++) {
			context.getInput().resizeWindow(scale == 4 ? 1280 : 1920, scale == 4 ? 960 : 1080);
			guiScale(context, scale);
			for (String name : List.of("minuterie", "programme", "trieur")) {
				open(context, server, pos(index(name), true));
				buttonsOnScreen(context, name + ", échelle " + scale);
				SettingsCopyClientGameTest.clickButton(context, Op.COPY);
				waitNotice(context, "copied");
				SettingsCopyClientGameTest.shot(context, "copie_echelle_" + scale + "_" + name);
			}
		}
		guiScale(context, 0);
		context.getInput().resizeWindow(854, 480);
		context.waitTicks(3);
	}

	private static void guiScale(ClientGameTestContext context, int scale) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(scale);
			minecraft.resizeGui();
		});
		context.waitTicks(3);
	}

	/**
	 * Délai tapé sans Entrée : « Copier » l'envoie d'abord. Programme modifié et pas enregistré : ni copié ni remplacé, le bandeau dit de
	 * l'enregistrer ; enregistré, il se copie.
	 */
	private static void typedAndUnsaved(ClientGameTestContext context, TestServerContext server) {
		BlockPos timer = pos(0, false);
		open(context, server, timer);
		int[] box = context.computeOnClient(minecraft -> minecraft.gui.screen().children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
			.map(edit -> new int[] {edit.getX() + edit.getWidth() / 2, edit.getY() + edit.getHeight() / 2}).reduce((first, last) -> last).orElseThrow());
		SettingsCopyClientGameTest.click(context, box[0], box[1]);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 8; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.getInput().typeChars("42");
		context.waitTicks(2);
		SettingsCopyClientGameTest.clickButton(context, Op.COPY);
		waitNotice(context, "copied");
		SettingsCopyClientGameTest.waitServer(context, server, minecraftServer -> ((TimerBlockEntity) block(minecraftServer, timer)).delayTicks() == 840,
			"délai tapé envoyé avant la copie");

		BlockPos program = pos(index("programme"), false);
		String saved = server.computeOnServer(minecraftServer -> ((ProgrammableBlockEntity) block(minecraftServer, program)).source());
		open(context, server, program);
		context.getInput().typeChars("x");
		context.waitTicks(3);
		for (Op op : new Op[] {Op.COPY, Op.PASTE}) {
			if (op == Op.COPY || SettingsCopyClientGameTest.canPaste(context)) {
				SettingsCopyClientGameTest.clickButton(context, op);
				SettingsCopyClientGameTest.waitNotice(context, UNSAVED);
			}
		}
		SettingsCopyClientGameTest.shot(context, "copie_programme_pas_enregistre");
		String after = server.computeOnServer(minecraftServer -> ((ProgrammableBlockEntity) block(minecraftServer, program)).source());
		if (!after.equals(saved)) {
			throw new AssertionError("programme changé sur le serveur : " + after);
		}
		SpaceCraft.LOGGER.info("[SettingsCopyTest] écrans propres vérifiés : {}, générique : {}", CASES.size() - 1, BlockConfigScreen.class.getSimpleName());
	}
}
