package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.thrust.ThrusterIndex;
import com.spacecraft.test.FootprintThrusters;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Limite de puissance des propulseurs, côté client (2026-12-22 ; captures {@code puissance_*} dans
 * build/run/clientGameTest/screenshots).
 * <ol>
 *   <li>Terminal de grille (K) sur trois ioniques et une batterie du monde : ligne de puissance d'un propulseur (« − », « + »,
 *       jauge), de plusieurs aux limites différentes (intervalle, décalage de chacun, même valeur pour tous par la jauge), absente dès
 *       qu'un autre bloc est choisi ; en anglais puis en français, avec des groupes sur trois rangs. « Configurer… » ouvre l'écran du
 *       propulseur, avec le même réglage. Rien n'est appliqué par l'écran : chaque étape attend l'état du serveur, puis la ligne.</li>
 *   <li>Vaisseau de quatre petits hydrogènes à pleine poussée, ceux de gauche à 100 %, ceux de droite à 30 % : flammes de longueurs
 *       différentes côte à côte ; un changement en vol (30 % puis 0 %) se voit sans reconstruire le vaisseau.</li>
 * </ol>
 */
public class ThrusterPowerClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Barre de blindage en z = {@value #BEAM_Z}, blocs contre elle en z + 1 : ioniques en x = −1, 0, 1, batterie en x = 2. */
	private static final int BEAM_Z = -4;
	private static final int ROW_Y = GROUND + 1;
	private static final List<String> NAMES = List.of("Propulseur A", "Propulseur B", "Propulseur C");
	private static final String BATTERY = "Réserve";
	/** Assez de groupes pour remplir les trois rangs de pastilles au-dessus de la ligne de puissance. */
	private static final List<String> GROUPS = List.of("Poussée avant", "Décollage", "Freinage", "Vol lent", "Secours", "Amarrage", "Cargaison");
	private static final BlockPos SHIP = new BlockPos(28, GROUND + 4, 30);
	/** Bouton « Configurer… » du détail, relatif au panneau. */
	private static final int CONFIGURE_X = 210 + 182 - 45;
	private static final int CONFIGURE_Y = 76 + 6;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		ThrusterEffectsClientGameTest.registerDriver();
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			terminal(context, world, server);
			flames(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			setLanguage(context, "en_us");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	// --- Terminal ----------------------------------------------------------------------------------------------

	private static BlockPos thruster(int index) {
		return new BlockPos(index - 1, ROW_Y, BEAM_Z + 1);
	}

	private static ThrusterBlockEntity thruster(MinecraftServer server, int index) {
		if (!(server.overworld().getBlockEntity(thruster(index)) instanceof ThrusterBlockEntity thruster)) {
			throw new AssertionError("propulseur absent : " + NAMES.get(index));
		}
		return thruster;
	}

	private static List<Integer> limits(MinecraftServer server) {
		return List.of(thruster(server, 0).powerLimitPct(), thruster(server, 1).powerLimitPct(), thruster(server, 2).powerLimitPct());
	}

	private static void terminal(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos battery = new BlockPos(2, ROW_Y, BEAM_Z + 1);
		server.runOnServer(s -> {
			for (int x = -1; x <= 2; x++) {
				s.overworld().setBlockAndUpdate(new BlockPos(x, ROW_Y, BEAM_Z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			for (int i = 0; i < NAMES.size(); i++) {
				s.overworld().setBlockAndUpdate(thruster(i), FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.SOUTH));
				thruster(s, i).setCustomName(NAMES.get(i));
			}
			s.overworld().setBlockAndUpdate(battery, ModBlocks.BATTERY.defaultBlockState());
			for (String group : GROUPS) {
				thruster(s, 0).addGroup(group);
			}
			((SEBlockEntity) s.overworld().getBlockEntity(battery)).setCustomName(BATTERY);
		});
		server.runCommand("tp @a 0.5 " + GROUND + " 1.5 180 10");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		int containerId = openTerminal(context);

		// Un seul propulseur : boutons, puis jauge.
		clickRow(context, containerId, NAMES.get(0));
		waitPower(context, "100 %", "propulseur neuf");
		clickButton(context, false);
		waitServer(context, server, s -> limits(s).equals(List.of(90, 100, 100)), "« − » : 90 %");
		waitPower(context, "90 %", "« − »");
		clickButton(context, true);
		waitPower(context, "100 %", "« + »");
		clickGauge(context, 70);
		waitServer(context, server, s -> limits(s).equals(List.of(70, 100, 100)), "jauge à 70 %");
		waitPower(context, "70 %", "jauge");
		shot(context, "puissance_01_un_en");
		hoverGauge(context, 45);
		Shots.take(context, "puissance_01b_jauge_survolee_en");

		// Plusieurs, aux limites différentes.
		server.runOnServer(s -> thruster(s, 1).setPowerLimitPct(40));
		context.waitFor(minecraft -> entry(containerId, NAMES.get(1)).powerLimit() == 40, 100);
		controlClickRow(context, containerId, NAMES.get(1));
		controlClickRow(context, containerId, NAMES.get(2));
		waitPower(context, "40–100 %", "trois limites");
		shot(context, "puissance_02_plusieurs_en");
		clickButton(context, true);
		waitServer(context, server, s -> limits(s).equals(List.of(80, 50, 100)), "« + » décale chacun dans ses bornes");
		waitPower(context, "50–100 %", "« + » sur trois");
		clickButton(context, false);
		waitServer(context, server, s -> limits(s).equals(List.of(70, 40, 90)), "« − » décale chacun");
		setLanguage(context, "fr_fr");
		waitPower(context, "40–90 %", "en français");
		shot(context, "puissance_03_plusieurs_fr");
		clickGauge(context, 100);
		waitServer(context, server, s -> limits(s).equals(List.of(100, 100, 100)), "bout droit de la jauge : 100 %");
		clickGauge(context, 0);
		waitServer(context, server, s -> limits(s).equals(List.of(0, 0, 0)), "bout gauche de la jauge : 0 %");
		clickGauge(context, 30);
		waitServer(context, server, s -> limits(s).equals(List.of(30, 30, 30)), "même valeur pour tous");
		waitPower(context, "30 %", "même valeur pour tous");

		// Une batterie dans la sélection : plus de ligne de puissance ; la batterie seule garde ses actions.
		controlClickRow(context, containerId, BATTERY);
		waitPower(context, null, "une batterie dans la sélection");
		clickRow(context, containerId, BATTERY);
		waitPower(context, null, "batterie seule");
		clickRow(context, containerId, NAMES.get(0));
		waitPower(context, "30 %", "un propulseur, en français");
		shot(context, "puissance_04_un_fr");

		// « Configurer… » : l'écran du propulseur, avec le même réglage.
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 400) / 2, (minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		click(context, new int[] {origin[0] + CONFIGURE_X, origin[1] + CONFIGURE_Y});
		context.waitForScreen(BlockConfigScreen.class);
		context.waitTicks(5);
		shot(context, "puissance_05_configurer_fr");
		setLanguage(context, "en_us");
		shot(context, "puissance_06_configurer_en");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	private static int openTerminal(ClientGameTestContext context) {
		context.getInput().lookAt(thruster(1).south());
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).size() == NAMES.size() + 1, 100);
		return containerId;
	}

	private static TerminalScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	private static TerminalEntry entry(int containerId, String name) {
		return ClientTerminal.view(containerId).entries().stream().filter(entry -> entry.name().equals(name)).findFirst()
			.orElseThrow(() -> new AssertionError("bloc absent du terminal : " + name));
	}

	private static void clickRow(ClientGameTestContext context, int containerId, String name) {
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).rowCenter(entry(containerId, name).blockId()));
		if (center == null) {
			throw new AssertionError("ligne absente de la liste : " + name);
		}
		click(context, center);
	}

	private static void controlClickRow(ClientGameTestContext context, int containerId, String name) {
		context.getInput().holdControl();
		clickRow(context, containerId, name);
		context.getInput().releaseControl();
	}

	private static void clickButton(ClientGameTestContext context, boolean more) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).powerButtonCenter(more)));
	}

	private static void clickGauge(ClientGameTestContext context, int percent) {
		click(context, context.computeOnClient(minecraft -> screen(minecraft).powerGaugePoint(percent)));
	}

	private static void hoverGauge(ClientGameTestContext context, int percent) {
		hover(context, context.computeOnClient(minecraft -> screen(minecraft).powerGaugePoint(percent)));
		context.waitTicks(3);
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

	/** Attend que la ligne de puissance affiche {@code expected} (null : pas de ligne). */
	private static void waitPower(ClientGameTestContext context, @Nullable String expected, String what) {
		String seen = null;
		for (int i = 0; i < 100; i++) {
			seen = context.computeOnClient(minecraft -> screen(minecraft).powerText());
			if (java.util.Objects.equals(seen, expected)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(what + " : ligne de puissance « " + seen + " » (attendu « " + expected + " »)");
	}

	private static void waitServer(ClientGameTestContext context, TestServerContext server, Predicate<MinecraftServer> condition, String what) {
		for (int i = 0; i < 100; i++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what + ", limites " + server.computeOnServer(ThrusterPowerClientGameTest::limits));
	}

	/** Capture, curseur écarté. */
	private static void shot(ClientGameTestContext context, String name) {
		hover(context, new int[] {0, 0});
		context.waitTicks(3);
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

	// --- Flammes -----------------------------------------------------------------------------------------------

	private static void flames(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		int ship = ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, ThrusterEffectsClientGameTest.Kind.HYDROGEN, 2, SHIP,
			created -> setRight(created, 30));
		ThrusterEffectsClientGameTest.drive(ship, new PilotInput(0, 0, 1, 0, 0, 0));
		Vec3 nozzles = ThrusterEffectsClientGameTest.center(SHIP, 1.0, 1.0, ThrusterEffectsClientGameTest.NOZZLE_PLANE);
		// De dessus, un peu en arrière : les deux colonnes de flammes partent côte à côte vers le bas de l'image.
		ThrusterEffectsClientGameTest.look(server, Level.OVERWORLD, nozzles.add(0.0, 5.0, 4.5), nozzles.add(0.0, 0.0, 1.3));
		try {
			waitIntensities(context, ship, 1.0, 0.3);
			ThrusterEffectsClientGameTest.shot(context, world, "puissance_10_flammes_100_et_30_dessus");
			ThrusterEffectsClientGameTest.look(server, Level.OVERWORLD, nozzles.add(4.5, 1.2, 4.0), nozzles.add(0.0, 0.0, 1.0));
			ThrusterEffectsClientGameTest.shot(context, world, "puissance_11_flammes_100_et_30_cote");
			server.runOnServer(s -> setRight((ShipEntity) s.overworld().getEntity(ship), 0));
			waitIntensities(context, ship, 1.0, 0.0);
			ThrusterEffectsClientGameTest.look(server, Level.OVERWORLD, nozzles.add(0.0, 5.0, 4.5), nozzles.add(0.0, 0.0, 1.3));
			ThrusterEffectsClientGameTest.shot(context, world, "puissance_12_flammes_100_et_0_dessus");
		} finally {
			ThrusterEffectsClientGameTest.drive(ship, null);
		}
	}

	/** Règle les deux propulseurs de la colonne x = 1 du vaisseau d'essai. */
	private static void setRight(ShipEntity ship, int percent) {
		for (int y = 0; y < 2; y++) {
			ThrusterEffectsClientGameTest.hosted(ship, new BlockPos(1, y, 2), ThrusterBlockEntity.class).setPowerLimitPct(percent);
		}
	}

	/** Attend les intensités dessinées des deux colonnes ({@code left} : x = 0, {@code right} : x = 1), à 0,02 près. */
	private static void waitIntensities(ClientGameTestContext context, int shipId, double left, double right) {
		Map<Integer, Double> seen = Map.of();
		for (int i = 0; i < 100; i++) {
			seen = context.computeOnClient(minecraft -> {
				Map<Integer, Double> values = new TreeMap<>();
				ClientThrust.Ship thrust = ClientThrust.of(shipId);
				if (thrust != null) {
					for (ThrusterIndex.Entry entry : thrust.index.entries()) {
						values.merge(BlockPos.getX(entry.pos()), thrust.currentIntensity(entry), Math::max);
					}
				}
				return values;
			});
			if (seen.size() == 2 && Math.abs(seen.get(0) - left) < 0.02 && Math.abs(seen.get(1) - right) < 0.02) {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterPower] intensités dessinées : %.3f et %.3f", seen.get(0), seen.get(1)));
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("intensités dessinées par colonne : " + seen + " (attendu " + left + " et " + right + ")");
	}
}
