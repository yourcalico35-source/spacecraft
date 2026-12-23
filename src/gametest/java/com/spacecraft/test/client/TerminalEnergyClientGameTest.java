package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.EnergyTable;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.UUID;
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
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Onglet « Énergie » du terminal de grille (2026-12-22 ; captures {@code energie_*} dans build/run/clientGameTest/screenshots).
 * <ol>
 *   <li>Vaisseau d'essai de quatre ioniques à pleine poussée contre un mur, l'un limité à 40 % : bilan, types du plus gourmand au moins
 *       gourmand, type déplié, infobulles, clic sur un appareil (choisi dans l'onglet des blocs, sa puissance à côté de son état),
 *       plusieurs blocs choisis (leur somme), propulseur éteint (0 kW). En anglais puis en français.</li>
 *   <li>Base du monde de nombreux types, avec un vaisseau amarré et une lampe posée par un autre joueur, protection active : la lampe
 *       d'autrui n'est ni dans les lignes ni dans le total ; la légende filtre le bilan et les lignes ; liste qui défile.</li>
 *   <li>Terminal ouvert assis : trois onglets sans chevauchement, la barre d'outils au bout.</li>
 * </ol>
 * À chaque capture, la consommation du bilan est la somme exacte des lignes de premier niveau.
 */
public class TerminalEnergyClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos SHIP = new BlockPos(30, GROUND + 1, 30);
	private static final int ION_WATTS = 450_000;
	/** Base : une rangée de blocs en z = −3, port vers l'est au bout ; la lampe d'autrui et celles du joueur d'un côté. */
	private static final int BASE_Y = GROUND + 1;
	private static final int BASE_Z = -3;
	private static final BlockPos BATTERY = new BlockPos(0, BASE_Y, BASE_Z);
	private static final BlockPos FOREIGN_LIGHT = new BlockPos(-1, BASE_Y, BASE_Z);
	private static final List<String> EAST = List.of("interior_light", "interior_light", "sensor", "gyroscope");
	private static final List<String> WEST = List.of("interior_light", "timer_block", "event_controller", "button_panel[facing=south]", "programmable_block",
		"camera[facing=south]", "remote_control", "solar_panel", "air_vent[facing=south]", "conveyor_sorter", "battery");
	private static final BlockPos PORT = new BlockPos(EAST.size() + 1, BASE_Y, BASE_Z);
	private static final UUID INTRUDER = UUID.fromString("00000000-0000-0000-0000-00000000e4e6");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		ThrusterEffectsClientGameTest.registerDriver();
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.Protection protection = ShipSettings.shipProtection;
		ShipSettings.gravityEnabled = false;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			int ship = flyingShip(context, world, server);
			base(context, world, server);
			seated(context, world, server, ship);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			ShipSettings.shipProtection = protection;
			setLanguage(context, "en_us");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	// --- Vaisseau à pleine poussée ---------------------------------------------------------------------------

	private static BlockPos ion(int index) {
		return new BlockPos(index % 2, index / 2, 2);
	}

	private static int flyingShip(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int ship = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.ION, 2, SHIP, created -> {
			created.setCustomName(Component.literal("Navette"));
			for (int i = 0; i < 4; i++) {
				ThrusterEffectsClientGameTest.hosted(created, ion(i), ThrusterBlockEntity.class).setCustomName("Propulseur " + (char) ('A' + i));
			}
			ThrusterEffectsClientGameTest.hosted(created, ion(3), ThrusterBlockEntity.class).setPowerLimitPct(40);
		});
		// Batterie de proue en (0, 3, 1) : cible du terminal, à portée d'un joueur debout à l'ouest du vaisseau, hors des flammes.
		BlockPos target = new BlockPos(0, 3, 1);
		server.runCommand("tp @a " + (SHIP.getX() - 1.5) + " " + GROUND + " " + (SHIP.getZ() + 2.5) + " -90 0");
		ThrusterEffectsClientGameTest.drive(ship, new PilotInput(0, 0, 1, 0, 0, 0));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		try {
			open(server, new ToolTarget.Ship(ship, 0.0, target, Direction.UP, new Vec3(0.5, 1.0, 0.5)));
			context.waitForScreen(TerminalScreen.class);
			clickTab(context, TerminalScreen.Tab.ENERGY);
			long expected = 3L * ION_WATTS + ION_WATTS * 40 / 100;
			waitScreen(context, screen -> !screen.energyLinesShown().isEmpty() && screen.energyLinesShown().getFirst().nowW() == expected,
				"ioniques à pleine poussée en tête : " + expected + " W");
			EnergyTable.Line first = context.computeOnClient(minecraft -> screen(minecraft).energyLinesShown().getFirst());
			check(first.block() == ModBlocks.ION_THRUSTER && first.count() == 4 && first.active() == 4 && first.maxW() == expected,
				"ligne des ioniques : " + first);
			shot(context, "energie_01_types_en");
			clickLine(context, line -> line.block() == ModBlocks.ION_THRUSTER);
			waitScreen(context, screen -> devices(screen).size() == 4, "type déplié : quatre appareils");
			List<Long> devices = context.computeOnClient(minecraft -> devices(screen(minecraft)).stream().map(EnergyTable.Line::nowW).toList());
			check(devices.equals(List.of((long) ION_WATTS, (long) ION_WATTS, (long) ION_WATTS, ION_WATTS * 40L / 100)), "appareils triés : " + devices);
			shot(context, "energie_02_deplie_en");
			setLanguage(context, "fr_fr");
			shot(context, "energie_03_deplie_fr");
			hoverLine(context, line -> line.block() == ModBlocks.ION_THRUSTER);
			Shots.take(context, "energie_04_infobulle_type_fr");
			hoverLine(context, line -> line.kind() == EnergyTable.Kind.DEVICE);
			Shots.take(context, "energie_05_infobulle_appareil_fr");

			// Un appareil éteint ne tire plus rien ; son maximum reste compté.
			server.runOnServer(s -> ThrusterEffectsClientGameTest.hosted((ShipEntity) s.overworld().getEntity(ship), ion(0), ThrusterBlockEntity.class)
				.setEnabled(false));
			waitScreen(context, screen -> screen.energyLinesShown().getFirst().active() == 3, "un propulseur éteint");
			waitScreen(context, screen -> screen.energyLinesShown().getFirst().nowW() == expected - ION_WATTS
				&& screen.energyLinesShown().getFirst().maxW() == expected, "propulseur éteint : 0 W, maximum gardé");
			shot(context, "energie_06_un_eteint_fr");

			// Clic sur un appareil : il est choisi dans l'onglet des blocs, sa puissance à côté de son état.
			clickLine(context, line -> line.entry() != null && line.entry().name().equals("Propulseur B"));
			waitScreen(context, screen -> screen.tab() == TerminalScreen.Tab.BLOCKS && "450 kW / 450 kW".equals(screen.usageText()),
				"appareil choisi dans l'onglet des blocs");
			shot(context, "energie_07_bloc_fr");
			context.getInput().holdControl();
			clickBlock(context, "Propulseur A");
			clickBlock(context, "Propulseur D");
			context.getInput().releaseControl();
			waitScreen(context, screen -> "630 kW / 1.08 MW".equals(screen.usageText()), "somme de trois propulseurs, dont un éteint");
			shot(context, "energie_08_selection_fr");
			clickBlock(context, "Propulseur A");
			waitScreen(context, screen -> "0 kW / 450 kW".equals(screen.usageText()), "propulseur éteint : 0 kW");
			shot(context, "energie_09_bloc_eteint_fr");

			// Appareil cliqué là où le champ de groupe va apparaître : le clic ne lui donne pas le clavier.
			clickTab(context, TerminalScreen.Tab.ENERGY);
			int[] line = lineCenter(context, each -> each.entry() != null && each.entry().name().equals("Propulseur C"));
			click(context, new int[] {line[0] + 100, line[1]});
			waitScreen(context, screen -> screen.tab() == TerminalScreen.Tab.BLOCKS && "450 kW / 450 kW".equals(screen.usageText()), "propulseur C choisi");
			check(context.computeOnClient(minecraft -> screen(minecraft).getFocused() == null), "aucun champ n'a pris le clavier");

			// Curseur sur la liste : une réception change les valeurs, pas l'ordre ; il est refait quand le curseur en sort.
			clickTab(context, TerminalScreen.Tab.ENERGY);
			hoverLine(context, each -> each.entry() != null && each.entry().name().equals("Propulseur B"));
			context.waitTicks(2);
			List<String> order = context.computeOnClient(minecraft -> deviceNames(screen(minecraft)));
			check(order.equals(List.of("Propulseur B", "Propulseur C", "Propulseur D", "Propulseur A")), "ordre de départ : " + order);
			server.runOnServer(s -> ThrusterEffectsClientGameTest.hosted((ShipEntity) s.overworld().getEntity(ship), ion(1), ThrusterBlockEntity.class)
				.setEnabled(false));
			waitScreen(context, screen -> screen.energyLinesShown().getFirst().active() == 2, "propulseur B éteint sous le curseur");
			check(context.computeOnClient(minecraft -> deviceNames(screen(minecraft))).equals(order), "ordre gardé sous le curseur");
			hover(context, new int[] {0, 0});
			waitScreen(context, screen -> deviceNames(screen).equals(List.of("Propulseur C", "Propulseur D", "Propulseur A", "Propulseur B")),
				"ordre refait hors de la liste");
		} finally {
			ThrusterEffectsClientGameTest.drive(ship, null);
		}
		close(context);
		setLanguage(context, "en_us");
		return ship;
	}

	private static List<EnergyTable.Line> devices(TerminalScreen screen) {
		return screen.energyLinesShown().stream().filter(line -> line.kind() == EnergyTable.Kind.DEVICE).toList();
	}

	private static List<String> deviceNames(TerminalScreen screen) {
		return devices(screen).stream().map(line -> line.entry().name()).toList();
	}

	// --- Base, vaisseau amarré, bloc d'autrui ----------------------------------------------------------------

	private static void base(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
		server.runCommand("setblock " + pos(FOREIGN_LIGHT) + " spacecraft:interior_light");
		for (int i = 0; i < EAST.size(); i++) {
			server.runCommand("setblock " + pos(BATTERY.east(i + 1)) + " spacecraft:" + EAST.get(i));
		}
		for (int i = 0; i < WEST.size(); i++) {
			server.runCommand("setblock " + pos(FOREIGN_LIGHT.west(i + 1)) + " spacecraft:" + WEST.get(i));
		}
		server.runCommand("setblock " + pos(PORT) + " spacecraft:connector[facing=east]");
		server.runCommand("tp @a 0.5 " + GROUND + " 0.5 180 20");
		context.waitTicks(10);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			ShipBlockStorage cargo = new ShipBlockStorage();
			cargo.setBlockState(BlockPos.ZERO, ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
			cargo.setBlockState(new BlockPos(1, 0, 0), ModBlocks.BATTERY.defaultBlockState());
			for (int x = 2; x <= 5; x++) {
				cargo.setBlockState(new BlockPos(x, 0, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
			}
			ShipEntity ship = ShipEntity.create(level, cargo, PORT.east());
			if (!level.addFreshEntity(ship)) {
				throw new AssertionError("vaisseau refusé");
			}
			ship.setCustomName(Component.literal("Cargo"));
			if (DockingService.get(level).lockForTests(null, PORT, ship, BlockPos.ZERO) != DockingService.LockResult.LOCKED) {
				throw new AssertionError("Cargo non verrouillé");
			}
			battery(level).setStored(battery(level).capacity() * 0.6);
			ServerPlayer player = player(s);
			battery(level).setPlacer(player.getUUID(), player.getScoreboardName());
			((SEBlockEntity) level.getBlockEntity(FOREIGN_LIGHT)).setPlacer(INTRUDER, "Intrus");
			ShipSettings.shipProtection = ShipSettings.Protection.ON;
		});
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.getInput().lookAt(BATTERY);
		context.waitTicks(2);
		server.runOnServer(s -> RateLimits.forget(player(s)));
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		clickTab(context, TerminalScreen.Tab.ENERGY);
		// Lampes du joueur : trois à la base, quatre au vaisseau ; pas celle d'« Intrus ». 500 W chacune.
		waitScreen(context, screen -> lights(screen) != null && lights(screen).count() == 7 && lights(screen).nowW() == 3_500, "sept lampes à 500 W");
		check(context.computeOnClient(minecraft -> ClientTerminal.view(screen(minecraft).terminalContainerId()).header().foreign()) == 1,
			"la lampe d'autrui est signalée");
		shot(context, "energie_10_base_en");
		setLanguage(context, "fr_fr");
		shot(context, "energie_11_base_fr");
		clickLine(context, line -> line.block() == ModBlocks.INTERIOR_LIGHT);
		waitScreen(context, screen -> devices(screen).size() == 7, "sept lampes dépliées");
		shot(context, "energie_12_base_deplie_fr");
		int[] slots = context.computeOnClient(minecraft -> screen(minecraft).legendGrids().stream().mapToInt(java.util.Map.Entry::getValue).toArray());
		check(slots.length == 2, "légende de deux grilles");
		int[] chip = context.computeOnClient(minecraft -> screen(minecraft).legendChipCenter(slots[1]));
		click(context, chip);
		waitScreen(context, screen -> lights(screen) != null && lights(screen).count() == 4 && screen.energyTotalsShown().usedW() == 2_000,
			"filtre sur Cargo : quatre lampes, 2 kW");
		shot(context, "energie_13_filtre_fr");
		close(context);
		setLanguage(context, "en_us");
		server.runOnServer(s -> ShipSettings.shipProtection = ShipSettings.Protection.OFF);
	}

	private static BatteryBlockEntity battery(ServerLevel level) {
		if (!(level.getBlockEntity(BATTERY) instanceof BatteryBlockEntity battery)) {
			throw new AssertionError("batterie de la base absente");
		}
		return battery;
	}

	private static EnergyTable.Line lights(TerminalScreen screen) {
		return screen.energyLinesShown().stream().filter(line -> line.kind() == EnergyTable.Kind.TYPE && line.block() == ModBlocks.INTERIOR_LIGHT)
			.findFirst().orElse(null);
	}

	// --- Assis -----------------------------------------------------------------------------------------------

	private static void seated(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, int shipId) {
		server.runCommand("tp @a " + (SHIP.getX() - 1.5) + " " + GROUND + " " + (SHIP.getZ() + 2.5) + " -90 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(shipId);
			RateLimits.forget(player(s));
			SpaceCraft.LOGGER.info("[TerminalEnergyTest] assis : {}", ship.trySeat(player(s), ship.seats().firstCockpit()));
		});
		context.waitFor(minecraft -> minecraft.player.getVehicle() != null, 100);
		context.waitTicks(5);
		for (String language : List.of("en_us", "fr_fr")) {
			setLanguage(context, language);
			context.getInput().pressKey(ModKeyMappings.TERMINAL);
			context.waitForScreen(TerminalScreen.class);
			waitScreen(context, screen -> screen.tabCenter(TerminalScreen.Tab.TOOLBAR) != null, "onglet de la barre d'outils");
			clickTab(context, TerminalScreen.Tab.ENERGY);
			waitScreen(context, screen -> !screen.energyLinesShown().isEmpty(), "énergie reçue, assis");
			shot(context, "energie_20_assis_" + language.substring(0, 2));
			clickTab(context, TerminalScreen.Tab.TOOLBAR);
			shot(context, "energie_21_barre_" + language.substring(0, 2));
			clickTab(context, TerminalScreen.Tab.BLOCKS);
			close(context);
		}
	}

	// --- Outils ----------------------------------------------------------------------------------------------

	private static void open(TestServerContext server, ToolTarget target) {
		server.runOnServer(s -> {
			RateLimits.forget(player(s));
			if (!TerminalService.open(player(s), target)) {
				throw new AssertionError("terminal refusé");
			}
		});
	}

	private static void close(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static TerminalScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void waitScreen(ClientGameTestContext context, Predicate<TerminalScreen> condition, String what) {
		for (int i = 0; i < 100; i++) {
			if (context.computeOnClient(minecraft -> condition.test(screen(minecraft)))) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what + " ; bilan " + context.computeOnClient(minecraft -> screen(minecraft).energyBalance()
			+ ", détail " + screen(minecraft).usageText() + ", lignes " + screen(minecraft).energyLinesShown().stream()
			.map(line -> line.kind() + " " + name(line.block()) + " ×" + line.count() + " " + line.nowW() + "/" + line.maxW()).toList()));
	}

	private static String name(Block block) {
		return block == null ? "" : block.getName().getString();
	}

	private static void clickTab(ClientGameTestContext context, TerminalScreen.Tab tab) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).tabCenter(tab)));
		waitScreen(context, screen -> screen.tab() == tab, "onglet " + tab);
	}

	/** Centre de la première ligne qui convient. */
	private static int[] lineCenter(ClientGameTestContext context, Predicate<EnergyTable.Line> wanted) {
		int[] center = context.computeOnClient(minecraft -> {
			List<EnergyTable.Line> lines = screen(minecraft).energyLinesShown();
			for (int i = 0; i < lines.size(); i++) {
				if (wanted.test(lines.get(i))) {
					return screen(minecraft).energyLineCenter(i);
				}
			}
			return null;
		});
		if (center == null) {
			throw new AssertionError("ligne absente de l'écran");
		}
		return center;
	}

	private static void clickLine(ClientGameTestContext context, Predicate<EnergyTable.Line> wanted) {
		click(context, lineCenter(context, wanted));
	}

	private static void hoverLine(ClientGameTestContext context, Predicate<EnergyTable.Line> wanted) {
		hover(context, lineCenter(context, wanted));
		context.waitTicks(3);
	}

	private static void clickBlock(ClientGameTestContext context, String name) {
		int[] center = context.computeOnClient(minecraft -> {
			TerminalScreen screen = screen(minecraft);
			for (TerminalEntry entry : ClientTerminal.view(screen.terminalContainerId()).entries()) {
				if (entry.name().equals(name)) {
					return screen.rowCenter(entry.blockId());
				}
			}
			return null;
		});
		if (center == null) {
			throw new AssertionError("bloc absent de la liste affichée : " + name);
		}
		click(context, center);
	}

	private static void click(ClientGameTestContext context, int[] point) {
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

	/** Capture, curseur écarté ; la consommation du bilan doit être la somme des lignes de premier niveau. */
	private static void shot(ClientGameTestContext context, String name) {
		hover(context, new int[] {0, 0});
		context.waitTicks(3);
		context.runOnClient(minecraft -> {
			TerminalScreen screen = screen(minecraft);
			long now = 0;
			long max = 0;
			for (EnergyTable.Line line : screen.energyLinesShown()) {
				if (line.kind() == EnergyTable.Kind.TYPE || line.kind() == EnergyTable.Kind.SUITS) {
					now += line.nowW();
					max += line.maxW();
				}
			}
			check(screen.energyTotalsShown().usedW() == now && screen.energyTotalsShown().usedMaxW() == max,
				name + " : total " + screen.energyTotalsShown() + " différent de la somme des lignes " + now + "/" + max);
			SpaceCraft.LOGGER.info("[TerminalEnergyTest] {} : {}", name, screen.energyBalance());
		});
		Shots.take(context, name);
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
