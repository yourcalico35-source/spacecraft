package com.spacecraft.test.client;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalSettings;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.test.FootprintThrusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Commandes de plusieurs blocs choisis au terminal de grille (2026-12-25 ; captures {@code terminal_lot_*} dans
 * build/run/clientGameTest/screenshots) : huit ioniques (groupe « Propulsion »), une batterie, deux connecteurs, deux suspensions et deux
 * cargos. Rien n'est appliqué par l'écran : chaque étape attend l'état du serveur, puis celui de l'écran.
 * <ul>
 *   <li>aucun bloc choisi : les groupes sont proposés ; un clic choisit les huit ioniques ;</li>
 *   <li>Maj+clic sur la liste : les huit, « Tous allumés » ; « Tout allumer » est inactif, « Tout éteindre » les éteint ; trois
 *       rallumés : « 3 sur 8 allumés », puis « Tout allumer » ; un allumé sous son seuil critique : le voyant n'est plus vert ;</li>
 *   <li>clics répétés au même endroit sur un groupe : il est choisi, et ses blocs n'en sortent pas ;</li>
 *   <li>Maj+clic sur la pastille d'un groupe, depuis un bloc qui n'y est pas : ses huit blocs, sans rien y ajouter ; un filtre qui les
 *       cachait est vidé ;</li>
 *   <li>deux connecteurs : leurs actions communes, sans marche/arrêt ; deux suspensions : plus de huit actions, la molette défile ; deux
 *       cargos : ni l'un ni l'autre ; un ionique et un cargo : la marche/arrêt du seul ionique ;</li>
 *   <li>les mêmes panneaux en français, avec trop de groupes pour la section, puis avec une liste coupée ; un lot au-delà du plafond ;</li>
 *   <li>tous les noms d'actions du mod tiennent dans un bouton, dans les deux langues.</li>
 * </ul>
 */
public class TerminalBatchClientGameTest implements FabricClientGameTest {
	private static final int ROW_Y = -59;
	/** Barre de blindage en z = {@value #BEAM_Z} ; ioniques et batterie devant (z + 1), le reste dessus. */
	private static final int BEAM_Z = -4;
	private static final int FIRST_X = -4;
	private static final int THRUSTERS = 8;
	private static final String GROUP = "Propulsion";
	private static final String POWER_GROUP = "Énergie";
	private static final String BATTERY = "Réserve";
	private static final List<String> CONNECTORS = List.of("Quai A", "Quai B");
	private static final List<String> WHEELS = List.of("Roue gauche", "Roue droite");
	private static final List<String> CARGOS = List.of("Soute A", "Soute B");
	private static final int BLOCKS = THRUSTERS + 1 + 2 + 2 + 2;
	/** Champ de filtre de la liste, relatif au panneau. */
	private static final int FILTER_X = 30;
	private static final int FILTER_Y = 38;
	/** Largeur du texte d'un bouton d'action sur toute la largeur du détail ; bas du panneau, marge comprise. */
	private static final int ACTION_TEXT_W = 178;
	private static final int PANEL_BOTTOM = 220;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			server.runOnServer(TerminalBatchClientGameTest::build);
			server.runCommand("tp @a 0.5 -60 1.5 180 10");
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			context.getInput().lookAt(thruster(4).south());
			context.waitTicks(2);
			context.getInput().pressKey(ModKeyMappings.TERMINAL);
			context.waitForScreen(TerminalScreen.class);
			int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
			context.waitFor(minecraft -> ClientTerminal.view(containerId).size() == BLOCKS && ClientTerminal.view(containerId).header().groups().size() == 2, 100);

			actionNamesFit(context);
			wholeGroup(context, containerId);
			repeatedClicks(context, server, containerId);
			switchAll(context, server, containerId);
			shiftClickGroup(context, server, containerId);
			sharedActions(context, server, containerId);
			french(context, server, containerId);
		} finally {
			setLanguage(context, "en_us");
		}
	}

	// --- Scène -----------------------------------------------------------------------------------------------

	private static BlockPos thruster(int index) {
		return new BlockPos(FIRST_X + index, ROW_Y, BEAM_Z + 1);
	}

	/** Bloc {@code index} posé sur la barre, un bloc sur deux : connecteurs, suspensions, cargos. */
	private static BlockPos onTop(int index) {
		return new BlockPos(FIRST_X + index, ROW_Y + 1, BEAM_Z);
	}

	private static String thrusterName(int index) {
		return "Propulseur " + (index + 1);
	}

	private static void build(MinecraftServer server) {
		for (int x = FIRST_X; x <= FIRST_X + THRUSTERS; x++) {
			server.overworld().setBlockAndUpdate(new BlockPos(x, ROW_Y, BEAM_Z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		for (int i = 0; i < THRUSTERS; i++) {
			place(server, thruster(i), FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.SOUTH), thrusterName(i)).addGroup(GROUP);
		}
		place(server, thruster(THRUSTERS), ModBlocks.BATTERY.defaultBlockState(), BATTERY).addGroup(POWER_GROUP);
		for (int i = 0; i < 2; i++) {
			place(server, onTop(i), ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP), CONNECTORS.get(i));
			place(server, onTop(3 + 2 * i), ModBlocks.WHEEL_SUSPENSION_1X1.defaultBlockState(), WHEELS.get(i));
			place(server, onTop(7 + i), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), CARGOS.get(i));
		}
	}

	private static SEBlockEntity place(MinecraftServer server, BlockPos pos, BlockState state, String name) {
		server.overworld().setBlockAndUpdate(pos, state);
		SEBlockEntity block = at(server, pos, SEBlockEntity.class);
		block.setCustomName(name);
		return block;
	}

	private static <T> T at(MinecraftServer server, BlockPos pos, Class<T> type) {
		if (!type.isInstance(server.overworld().getBlockEntity(pos))) {
			throw new AssertionError("bloc absent en " + pos + " : " + server.overworld().getBlockState(pos));
		}
		return type.cast(server.overworld().getBlockEntity(pos));
	}

	/** Ioniques en marche, côté serveur. */
	private static int running(MinecraftServer server) {
		int running = 0;
		for (int i = 0; i < THRUSTERS; i++) {
			running += at(server, thruster(i), SEBlockEntity.class).isEnabled() ? 1 : 0;
		}
		return running;
	}

	// --- Écran -----------------------------------------------------------------------------------------------

	private static TerminalScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	private static void click(ClientGameTestContext context, int @Nullable [] point, String what) {
		if (point == null) {
			throw new AssertionError("absent de l'écran : " + what);
		}
		hover(context, point);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Curseur au milieu du pixel d'interface {@code point}, sans clic. */
	private static void hover(ClientGameTestContext context, int[] point) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			(point[0] + 0.5) * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			(point[1] + 0.5) * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
	}

	/** Capture, curseur écarté. */
	private static void shot(ClientGameTestContext context, String name) {
		hover(context, new int[] {0, 0});
		context.waitTicks(3);
		Shots.take(context, "terminal_lot_" + name);
	}

	private static long id(int containerId, String name) {
		return ClientTerminal.view(containerId).entries().stream().filter(entry -> entry.name().equals(name)).mapToLong(TerminalEntry::blockId).findFirst()
			.orElseThrow(() -> new AssertionError("bloc absent du terminal : " + name));
	}

	private static void clickRow(ClientGameTestContext context, int containerId, String name) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).rowCenter(id(containerId, name))), name);
	}

	/** Choisit la plage de {@code first} à {@code last} : clic, puis Maj+clic. */
	private static void selectRange(ClientGameTestContext context, int containerId, String first, String last) {
		clickRow(context, containerId, first);
		context.getInput().holdShift();
		clickRow(context, containerId, last);
		context.getInput().releaseShift();
	}

	/** Tape {@code text} dans le filtre de la liste (vide au départ). */
	private static void typeFilter(ClientGameTestContext context, String text) {
		focusFilter(context);
		context.getInput().typeChars(text);
		context.waitTicks(2);
	}

	private static void clearFilter(ClientGameTestContext context) {
		focusFilter(context);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 32; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.waitTicks(2);
	}

	private static void focusFilter(ClientGameTestContext context) {
		click(context, context.computeOnClient(minecraft -> new int[] {(minecraft.getWindow().getGuiScaledWidth() - 400) / 2 + FILTER_X,
			(minecraft.getWindow().getGuiScaledHeight() - 226) / 2 + FILTER_Y}), "filtre");
	}

	private static void clickChip(ClientGameTestContext context, String group) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).groupChipCenter(group)), "pastille " + group);
	}

	/** Le même point, cliqué encore deux fois : tout de suite, puis après le délai d'un double-clic. */
	private static void clickAgain(ClientGameTestContext context, int[] point) {
		click(context, point, "second clic");
		context.waitTicks(10);
		click(context, point, "troisième clic");
		context.waitTicks(10);
	}

	private static int[] chip(ClientGameTestContext context, String group) {
		int[] point = context.computeOnClient(minecraft -> screen(minecraft).groupChipCenter(group));
		if (point == null) {
			throw new AssertionError("absent de l'écran : pastille " + group);
		}
		return point;
	}

	/** Les huit ioniques dans « Propulsion » seul, la batterie dans « Énergie » seul, côté serveur. */
	private static void expectGroupsIntact(TestServerContext server, String what) {
		String seen = server.computeOnServer(s -> {
			StringBuilder wrong = new StringBuilder();
			for (int i = 0; i <= THRUSTERS; i++) {
				List<String> groups = List.copyOf(at(s, thruster(i), SEBlockEntity.class).groups());
				if (!groups.equals(List.of(i < THRUSTERS ? GROUP : POWER_GROUP))) {
					wrong.append(' ').append(i).append(groups);
				}
			}
			return wrong.toString();
		});
		if (!seen.isEmpty()) {
			throw new AssertionError(what + " : groupes changés" + seen);
		}
	}

	private static void expectNoFocus(ClientGameTestContext context, String what) {
		String focused = context.computeOnClient(minecraft -> String.valueOf(minecraft.gui.screen().getFocused()));
		if (!focused.equals("null")) {
			throw new AssertionError(what + " : le clavier est à " + focused);
		}
	}

	/** Ctrl+clic sur la ligne d'un bloc : l'ajoute ou le retire. */
	private static void toggleRow(ClientGameTestContext context, int containerId, String name) {
		context.getInput().holdControl();
		clickRow(context, containerId, name);
		context.getInput().releaseControl();
	}

	/** Clique l'action {@code action}, en faisant défiler la section jusqu'à elle depuis l'action {@code from}, affichée. */
	private static void scrollToAction(ClientGameTestContext context, String from, String action) {
		hover(context, context.computeOnClient(minecraft -> screen(minecraft).actionCenter(from)));
		for (int i = 0; i < 20 && context.computeOnClient(minecraft -> screen(minecraft).actionCenter(action) == null); i++) {
			context.getInput().scroll(-1.0);
			context.waitTick();
		}
		clickAction(context, action);
	}

	private static void clickOnOff(ClientGameTestContext context, boolean on) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).onOffButtonCenter(on)), "marche/arrêt");
	}

	private static void clickAction(ClientGameTestContext context, String action) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).actionCenter(action)), "action " + action);
	}

	private static void expectSelected(ClientGameTestContext context, int containerId, String what, String... names) {
		long[] seen = context.computeOnClient(minecraft -> screen(minecraft).selection());
		long[] wanted = context.computeOnClient(minecraft -> Arrays.stream(names).mapToLong(name -> id(containerId, name)).toArray());
		if (!Arrays.equals(seen, wanted)) {
			throw new AssertionError(what + " : " + seen.length + " bloc(s) choisi(s), attendu " + List.of(names));
		}
	}

	private static String[] thrusters() {
		String[] names = new String[THRUSTERS];
		Arrays.setAll(names, TerminalBatchClientGameTest::thrusterName);
		return names;
	}

	private static void expectActions(ClientGameTestContext context, String what, List<String> expected) {
		List<String> seen = context.computeOnClient(minecraft -> screen(minecraft).actionIds());
		if (!seen.equals(expected)) {
			throw new AssertionError(what + " : actions " + seen + " (attendu " + expected + ")");
		}
	}

	/** Attend que la marche/arrêt d'ensemble soit {@code expected} (null : pas affichée). */
	private static void waitOnOff(ClientGameTestContext context, @Nullable String expected, String what) {
		String seen = null;
		for (int i = 0; i < 100; i++) {
			seen = context.computeOnClient(minecraft -> screen(minecraft).onOffText());
			if (Objects.equals(seen, expected)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(what + " : « " + seen + " » (attendu « " + expected + " »)");
	}

	private static void waitServer(ClientGameTestContext context, TestServerContext server, Predicate<MinecraftServer> condition, String what) {
		for (int i = 0; i < 100; i++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what + ", " + server.computeOnServer(TerminalBatchClientGameTest::running) + " ionique(s) en marche");
	}

	// --- Scénario --------------------------------------------------------------------------------------------

	/** Terminal ouvert, rien de choisi : un clic sur un groupe choisit tous ses blocs. */
	private static void wholeGroup(ClientGameTestContext context, int containerId) {
		shot(context, "00_aucun_bloc_en");
		clickChip(context, GROUP);
		expectSelected(context, containerId, "clic sur un groupe", thrusters());
	}

	/** Chaque action sans argument du mod a un nom qui tient dans un bouton sur toute la largeur du détail. */
	private static void actionNamesFit(ClientGameTestContext context) {
		List<String> tooLong = context.computeOnClient(minecraft -> BuiltInRegistries.BLOCK_ENTITY_TYPE.stream()
			.flatMap(type -> BlockActions.of(type).stream()).filter(def -> def.arg().kind() == ActionArg.Kind.NONE)
			.map(def -> Component.translatable(def.labelKey())).filter(label -> minecraft.font.width(label) > ACTION_TEXT_W)
			.map(Component::getString).distinct().toList());
		if (!tooLong.isEmpty()) {
			throw new AssertionError("noms d'actions coupés : " + tooLong);
		}
	}

	/**
	 * Clics répétés au même endroit sur un groupe : le premier le choisit, les suivants ne font rien tant que le curseur n'a pas bougé (la
	 * pastille qui se trouve alors dessous retirerait le groupe, ou en ajouterait un autre). Un groupe d'un bloc ; des propulseurs, dont la
	 * section descend et met le champ de groupe sous le curseur ; un filtre, dont les pastilles changent de place ; Maj+clic.
	 */
	private static void repeatedClicks(ClientGameTestContext context, TestServerContext server, int containerId) {
		selectNone(context, containerId);
		int[] point = chip(context, POWER_GROUP);
		click(context, point, "groupe d'un bloc");
		clickAgain(context, point);
		expectSelected(context, containerId, "groupe d'un bloc", BATTERY);
		expectGroupsIntact(server, "groupe d'un bloc");

		selectNone(context, containerId);
		// Haut droit de la pastille : le champ de groupe y arrive quand la section des propulseurs descend.
		point = chip(context, GROUP);
		point = new int[] {point[0] + 24, point[1] - 4};
		click(context, point, "groupe de propulseurs");
		expectNoFocus(context, "groupe de propulseurs");
		clickAgain(context, point);
		expectNoFocus(context, "groupe de propulseurs, clics suivants");
		expectSelected(context, containerId, "groupe de propulseurs", thrusters());
		expectGroupsIntact(server, "groupe de propulseurs");

		selectNone(context, containerId);
		typeFilter(context, "énergie");
		point = chip(context, POWER_GROUP);
		click(context, point, "groupe filtré");
		clickAgain(context, point);
		expectSelected(context, containerId, "groupe filtré", BATTERY);
		expectGroupsIntact(server, "groupe filtré");
		clearFilter(context);

		clickRow(context, containerId, BATTERY);
		point = chip(context, GROUP);
		context.getInput().holdShift();
		click(context, point, "Maj+clic");
		context.getInput().releaseShift();
		clickAgain(context, point);
		expectSelected(context, containerId, "Maj+clic répété", thrusters());
		expectGroupsIntact(server, "Maj+clic répété");

		// Curseur déplacé : une pastille ajoute et retire de nouveau, au même endroit aussi.
		clickChip(context, POWER_GROUP);
		waitServer(context, server, s -> at(s, thruster(0), SEBlockEntity.class).inGroup(POWER_GROUP), "groupe ajouté aux ioniques");
		context.waitFor(minecraft -> screen(minecraft).groupChips().contains(Map.entry(POWER_GROUP, THRUSTERS)), 100);
		clickChip(context, POWER_GROUP);
		waitServer(context, server, s -> !at(s, thruster(0), SEBlockEntity.class).inGroup(POWER_GROUP), "groupe retiré des ioniques");
		expectGroupsIntact(server, "groupe ajouté puis retiré");
		context.waitFor(minecraft -> screen(minecraft).groupChips().contains(Map.entry(POWER_GROUP, 0)), 100);
	}

	private static void selectNone(ClientGameTestContext context, int containerId) {
		clickRow(context, containerId, CARGOS.get(0));
		toggleRow(context, containerId, CARGOS.get(0));
		expectSelected(context, containerId, "aucun bloc choisi");
	}

	/** Un ionique passe sous son seuil critique, ou en revient. */
	private static void setBroken(TestServerContext server, int index, boolean broken) {
		server.runOnServer(s -> {
			SEBlockEntity ion = at(s, thruster(index), SEBlockEntity.class);
			ConstructionDefinition definition = ConstructionDefinitions.get(ModBlocks.ION_THRUSTER);
			ConstructionService.set(ion.gridContext(), ion.gridPos(), broken
				? new ConstructionState(definition.criticalUnit() + 1, definition.criticalIntegrity() - 1.0F)
				: new ConstructionState(definition.unitCount(), definition.maxIntegrity()));
			if (ion.isFunctional() == broken) {
				throw new AssertionError("ionique " + index + " en service : " + ion.isFunctional());
			}
		});
	}

	private static void waitDot(ClientGameTestContext context, int color) {
		context.waitFor(minecraft -> screen(minecraft).onOffColor() == color, 100);
	}

	private static void switchAll(ClientGameTestContext context, TestServerContext server, int containerId) {
		selectRange(context, containerId, thrusterName(0), thrusterName(THRUSTERS - 1));
		expectSelected(context, containerId, "Maj+clic sur la liste", thrusters());
		waitOnOff(context, "All on", "huit ioniques neufs");
		expectActions(context, "des propulseurs : leur ligne de puissance à la place", List.of());
		shot(context, "01_tous_en_marche_en");
		clickOnOff(context, true);
		context.waitTicks(5);
		if (server.computeOnServer(TerminalBatchClientGameTest::running) != THRUSTERS) {
			throw new AssertionError("« Tout allumer » inactif : rien ne devrait changer");
		}
		clickOnOff(context, false);
		waitServer(context, server, s -> running(s) == 0, "« Tout éteindre »");
		waitOnOff(context, "All off", "tout éteint");
		shot(context, "02_tous_arretes_en");
		server.runOnServer(s -> {
			for (int i = 0; i < 3; i++) {
				at(s, thruster(2 * i), SEBlockEntity.class).setEnabled(true);
			}
		});
		waitOnOff(context, "3 of 8 on", "état mélangé");
		shot(context, "03_melange_en");
		clickOnOff(context, true);
		waitServer(context, server, s -> running(s) == THRUSTERS, "« Tout allumer » depuis un état mélangé");
		waitOnOff(context, "All on", "tout rallumé");
		waitDot(context, LogicUi.GOOD);
		setBroken(server, 2, true);
		waitDot(context, LogicUi.BAD);
		waitOnOff(context, "All on", "un ionique allumé, sous son seuil critique");
		shot(context, "08_un_en_panne_en");
		setBroken(server, 2, false);
		waitDot(context, LogicUi.GOOD);
	}

	/** Maj+clic sur une pastille : les blocs du groupe sont choisis, le bloc de départ n'y entre pas ; un filtre qui les cachait est vidé. */
	private static void shiftClickGroup(ClientGameTestContext context, TestServerContext server, int containerId) {
		typeFilter(context, "Réserve");
		clickRow(context, containerId, BATTERY);
		hover(context, context.computeOnClient(minecraft -> screen(minecraft).groupChipCenter(GROUP)));
		context.waitTicks(3);
		Shots.take(context, "terminal_lot_04_infobulle_en");
		context.getInput().holdShift();
		clickChip(context, GROUP);
		context.getInput().releaseShift();
		expectSelected(context, containerId, "Maj+clic sur un groupe", thrusters());
		context.waitTicks(5);
		if (server.computeOnServer(s -> at(s, thruster(THRUSTERS), SEBlockEntity.class).inGroup(GROUP))) {
			throw new AssertionError("Maj+clic sur un groupe : la batterie ne devait pas y entrer");
		}
	}

	private static void sharedActions(ClientGameTestContext context, TestServerContext server, int containerId) {
		selectRange(context, containerId, CONNECTORS.get(0), CONNECTORS.get(1));
		waitOnOff(context, null, "des connecteurs : pas de marche/arrêt");
		expectActions(context, "connecteurs", List.of("lock", "unlock", "auto_lock_toggle", "transfer_normal", "transfer_drain", "transfer_receive",
			"transfer_eject"));
		shot(context, "05_connecteurs_en");
		if (context.computeOnClient(minecraft -> screen(minecraft).actionCenter("lock") == null || screen(minecraft).actionCenter("transfer_eject") == null)) {
			throw new AssertionError("les actions de deux connecteurs doivent tenir sans défiler");
		}
		clickAction(context, "transfer_drain");
		waitServer(context, server, s -> at(s, onTop(0), ConnectorBlockEntity.class).transferMode() == TransferMode.DRAIN
			&& at(s, onTop(1), ConnectorBlockEntity.class).transferMode() == TransferMode.DRAIN, "les deux connecteurs en transfert « vider »");

		// Suspensions (« Roue droite » avant « Roue gauche ») : plus de huit actions ; « Diminuer la puissance » vient à la molette.
		selectRange(context, containerId, WHEELS.get(1), WHEELS.get(0));
		waitOnOff(context, "All on", "des suspensions");
		shot(context, "06_suspensions_en");
		int power = server.computeOnServer(s -> at(s, onTop(3), WheelSuspensionBlockEntity.class).params().powerPct());
		scrollToAction(context, "brake_toggle", "power_dec");
		waitServer(context, server, s -> at(s, onTop(3), WheelSuspensionBlockEntity.class).params().powerPct() < power
			&& at(s, onTop(5), WheelSuspensionBlockEntity.class).params().powerPct() < power, "puissance des deux suspensions diminuée");

		selectRange(context, containerId, CARGOS.get(0), CARGOS.get(1));
		waitOnOff(context, null, "des cargos : pas de marche/arrêt");
		expectActions(context, "cargos", List.of());
		shot(context, "07_cargos_en");
		clickRow(context, containerId, CARGOS.get(0));
		context.getInput().holdControl();
		clickRow(context, containerId, thrusterName(0));
		context.getInput().releaseControl();
		waitOnOff(context, "All on", "un cargo et un ionique");
		clickOnOff(context, false);
		waitServer(context, server, s -> running(s) == THRUSTERS - 1, "l'ionique éteint, le cargo ignoré");
		waitOnOff(context, "All off", "un cargo et un ionique éteint");
	}

	/** Les panneaux en français, avec trop de groupes pour la section. */
	private static void french(ClientGameTestContext context, TestServerContext server, int containerId) {
		List<String> names = new ArrayList<>();
		for (String side : List.of("avant", "arrière", "gauche", "droite")) {
			for (String use : List.of("Poussée", "Freinage", "Décollage", "Secours", "Amarrage", "Vol lent")) {
				names.add(use + " " + side);
			}
		}
		server.runOnServer(s -> {
			for (int i = 0; i < names.size(); i++) {
				at(s, thruster(i % THRUSTERS), SEBlockEntity.class).addGroup(names.get(i));
			}
		});
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().groups().size() == names.size() + 2, 100);
		setLanguage(context, "fr_fr");
		actionNamesFit(context);
		selectRange(context, containerId, thrusterName(0), thrusterName(THRUSTERS - 1));
		waitOnOff(context, "7 sur 8 allumés", "en français");
		shot(context, "10_melange_fr");
		clickOnOff(context, false);
		waitServer(context, server, s -> running(s) == 0, "« Tout éteindre », en français");
		waitOnOff(context, "Tous éteints", "tout éteint, en français");
		shot(context, "11_tous_arretes_fr");
		selectRange(context, containerId, CONNECTORS.get(0), CONNECTORS.get(1));
		shot(context, "12_connecteurs_fr");
		selectRange(context, containerId, WHEELS.get(1), WHEELS.get(0));
		shot(context, "13_suspensions_fr");
		clickRow(context, containerId, WHEELS.get(0));
		shot(context, "14_une_suspension_fr");
		context.getInput().holdControl();
		clickRow(context, containerId, WHEELS.get(0));
		context.getInput().releaseControl();
		shot(context, "15_aucun_bloc_fr");
		// Trop de groupes : le filtre de la liste ne garde que ceux qu'il nomme.
		typeFilter(context, "vol lent");
		List<String> chips = context.computeOnClient(minecraft -> screen(minecraft).groupChips().stream().map(Map.Entry::getKey).toList());
		if (!chips.equals(List.of("Vol lent arrière", "Vol lent avant", "Vol lent droite", "Vol lent gauche"))) {
			throw new AssertionError("groupes filtrés par le champ de la liste : " + chips);
		}
		shot(context, "16_groupes_filtres_fr");
		clickChip(context, "Vol lent avant");
		expectSelected(context, containerId, "clic sur un groupe filtré", thrusterName(names.indexOf("Vol lent avant") % THRUSTERS));
		clearFilter(context);
		cutList(context, server, containerId);
		beyondTheBudget(context, server, containerId);
	}

	/** Liste coupée à sa limite : le panneau le dit, et la section des groupes, plus basse, y tient encore. */
	private static void cutList(ClientGameTestContext context, TestServerContext server, int containerId) {
		int saved = TerminalSettings.MAX_BLOCKS.get();
		try {
			server.runOnServer(s -> TerminalSettings.MAX_BLOCKS.set(BLOCKS - 1));
			context.waitFor(minecraft -> ClientTerminal.view(containerId).header().truncated(), 100);
			String[] listed = context.computeOnClient(minecraft -> ClientTerminal.view(containerId).entries().stream().map(TerminalEntry::name)
				.filter(name -> name.startsWith("Propulseur")).sorted().toArray(String[]::new));
			selectRange(context, containerId, listed[0], listed[listed.length - 1]);
			shot(context, "17_liste_coupee_fr");
			int bottom = context.computeOnClient(minecraft -> {
				TerminalScreen screen = screen(minecraft);
				return screen.groupChips().stream().mapToInt(chip -> Objects.requireNonNull(screen.groupChipCenter(chip.getKey()))[1]).max().orElse(0) + 6
					- (minecraft.getWindow().getGuiScaledHeight() - 226) / 2;
			});
			if (bottom > PANEL_BOTTOM) {
				throw new AssertionError("pastilles hors du panneau : " + bottom);
			}
			toggleRowsOff(context, containerId, listed);
			shot(context, "18_liste_coupee_aucun_bloc_fr");
		} finally {
			server.runOnServer(s -> TerminalSettings.MAX_BLOCKS.set(saved));
		}
		context.waitFor(minecraft -> !ClientTerminal.view(containerId).header().truncated(), 100);
	}

	private static void toggleRowsOff(ClientGameTestContext context, int containerId, String[] names) {
		clickRow(context, containerId, names[0]);
		toggleRow(context, containerId, names[0]);
		expectSelected(context, containerId, "aucun bloc choisi, liste coupée");
	}

	/** Plafond d'une action par tick : le joueur lit dans le chat combien de blocs n'ont pas été traités. */
	private static void beyondTheBudget(ClientGameTestContext context, TestServerContext server, int containerId) {
		int saved = LogicSettings.actionsPerConstructPerTick;
		try {
			server.runOnServer(s -> LogicSettings.actionsPerConstructPerTick = 1);
			selectRange(context, containerId, CONNECTORS.get(0), CONNECTORS.get(1));
			scrollToAction(context, "lock", "transfer_receive");
			waitServer(context, server, s -> at(s, onTop(0), ConnectorBlockEntity.class).transferMode() == TransferMode.RECEIVE
				^ at(s, onTop(1), ConnectorBlockEntity.class).transferMode() == TransferMode.RECEIVE, "un seul des deux connecteurs changé");
		} finally {
			server.runOnServer(s -> LogicSettings.actionsPerConstructPerTick = saved);
		}
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(3);
		Shots.take(context, "terminal_lot_19_message_fr");
	}

	/** Change la langue du client et attend la fin du rechargement, écran de chargement parti (il avale les clics). */
	private static void setLanguage(ClientGameTestContext context, String code) {
		if (context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected().equals(code))) {
			return;
		}
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		context.runOnClient(minecraft -> {
			minecraft.getLanguageManager().setSelected(code);
			minecraft.options.languageCode = code;
			reload.set(minecraft.reloadResourcePacks());
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(3);
	}
}
