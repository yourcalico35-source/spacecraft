package com.spacecraft.test.client;

import com.spacecraft.client.logic.ProgramEditorScreen;
import com.spacecraft.client.projection.ClientProjections;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.logic.InteriorLightBlockEntity;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.script.ScriptError;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.lwjgl.glfw.GLFW;

/**
 * Bloc programmable (P9, lot 6 ; captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>éditeur ouvert par un clic, programme tapé au clavier (indentation automatique, coloration), capture
 *       {@code programme_01_editeur} ;</li>
 *   <li>Ctrl + S : source enregistrée côté serveur ; « Exécuter » : lampes allumées, sortie affichée
 *       ({@code programme_02_sortie}), bloc à l'écran allumé dans le monde ({@code programme_03_bloc}) ;</li>
 *   <li>erreur d'analyse vue en direct (ligne soulignée, message) : {@code programme_04_erreur} ;</li>
 *   <li>programme sans fin enregistré puis lancé : erreur de quota renvoyée par le serveur, aucune action exécutée
 *       ({@code programme_05_quota}).</li>
 * </ul>
 */
public class ProgramEditorClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos PROGRAM = new BlockPos(0, FLOOR_Y, -3);
	private static final BlockPos BATTERY = new BlockPos(1, FLOOR_Y, -3);
	private static final BlockPos LIGHT_A = new BlockPos(-1, FLOOR_Y, -3);
	private static final BlockPos LIGHT_B = new BlockPos(-2, FLOOR_Y, -3);
	private static final List<String> TYPED = List.of(
		"# Allume les lampes, compte les lancements",
		"persist var tours = 0",
		"tours = tours + 1",
		"var n = 0",
		"for l in group(\"Lampes\") do",
		"act(l, \"on\")",
		"n = n + 1",
		"end",
		"echo(\"Tour\", tours, \":\", n, \"lampes\")");
	/** Texte attendu après l'indentation automatique de l'éditeur. */
	private static final String EXPECTED = """
		# Allume les lampes, compte les lancements
		persist var tours = 0
		tours = tours + 1
		var n = 0
		for l in group("Lampes") do
		  act(l, "on")
		  n = n + 1
		end
		echo("Tour", tours, ":", n, "lampes")""";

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
			server.runCommand("setblock " + pos(PROGRAM) + " spacecraft:programmable_block[facing=south]");
			server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
			server.runCommand("setblock " + pos(LIGHT_A) + " spacecraft:interior_light");
			server.runCommand("setblock " + pos(LIGHT_B) + " spacecraft:interior_light");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 20");
			context.waitTicks(10);
			// Fusion du lot 6 : l'hologramme « Imprimante » du test du projecteur (monde précédent, même direction) restait affiché.
			int stale = context.computeOnClient(minecraft -> ClientProjections.all().size());
			if (stale != 0) {
				throw new AssertionError(stale + " projection(s) d'un monde quitté encore connue(s) du client");
			}
			server.runOnServer(minecraftServer -> {
				ServerLevel level = minecraftServer.overworld();
				BatteryBlockEntity battery = TestBatteries.at(level, BATTERY);
				battery.setStored(battery.capacity());
				for (BlockPos pos : List.of(LIGHT_A, LIGHT_B)) {
					if (level.getBlockEntity(pos) instanceof InteriorLightBlockEntity light) {
						light.addGroup("Lampes");
						light.setCustomName(pos.equals(LIGHT_A) ? "Lampe A" : "Lampe B");
						light.setEnabled(false);
					}
				}
			});
			world.getConnection().waitForChunksRender();
			writeAndRun(context, server);
			errors(context, server);
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Attend une condition côté serveur (évaluée depuis le fil du test, un tick à la fois). */
	private static void waitServer(ClientGameTestContext context, TestServerContext server, java.util.function.Predicate<MinecraftServer> condition,
			int ticks, String what) {
		for (int i = 0; i < ticks; i++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what);
	}

	private static ProgrammableBlockEntity program(MinecraftServer server) {
		return (ProgrammableBlockEntity) server.overworld().getBlockEntity(PROGRAM);
	}

	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	private static int[] panel(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - ProgramEditorScreen.WIDTH) / 2,
			(minecraft.getWindow().getGuiScaledHeight() - ProgramEditorScreen.HEIGHT) / 2});
	}

	private static ProgramEditorScreen openEditor(ClientGameTestContext context) {
		context.getInput().lookAt(PROGRAM);
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(ProgramEditorScreen.class);
		context.waitTicks(5);
		return context.computeOnClient(minecraft -> (ProgramEditorScreen) minecraft.gui.screen());
	}

	private static void save(ClientGameTestContext context) {
		context.getInput().holdControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_S);
		context.getInput().releaseControl();
		context.waitTicks(2);
	}

	private static void runButton(ClientGameTestContext context) {
		int[] origin = panel(context);
		click(context, origin[0] + 195, origin[1] + 164);
	}

	/** Programme tapé au clavier, enregistré (Ctrl + S), exécuté : lampes allumées, sortie affichée. */
	private static void writeAndRun(ClientGameTestContext context, TestServerContext server) {
		ProgramEditorScreen screen = openEditor(context);
		for (int i = 0; i < TYPED.size(); i++) {
			context.getInput().typeChars(TYPED.get(i));
			if (i < TYPED.size() - 1) {
				context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
			}
		}
		context.waitTicks(12);
		String typed = context.computeOnClient(minecraft -> screen.editorText());
		if (!typed.equals(EXPECTED)) {
			throw new AssertionError("Texte de l'éditeur :\n" + typed);
		}
		if (!context.computeOnClient(minecraft -> screen.shownErrorKey()).isEmpty()) {
			throw new AssertionError("Vérification locale : erreur inattendue " + context.computeOnClient(minecraft -> screen.shownErrorKey()));
		}
		Shots.take(context, "programme_01_editeur");
		save(context);
		waitServer(context, server, minecraftServer -> program(minecraftServer).source().equals(EXPECTED), 100, "source enregistrée");
		context.waitFor(minecraft -> !screen.isDirty(), 100);
		runButton(context);
		waitServer(context, server, minecraftServer -> program(minecraftServer).runs() == 1, 100, "premier lancement");
		context.waitFor(minecraft -> screen.outputLines().equals(List.of("Tour 1 : 2 lampes")), 100);
		boolean lit = server.computeOnServer(minecraftServer -> ((InteriorLightBlockEntity) minecraftServer.overworld().getBlockEntity(LIGHT_A)).isEnabled()
			&& ((InteriorLightBlockEntity) minecraftServer.overworld().getBlockEntity(LIGHT_B)).isEnabled());
		if (!lit) {
			throw new AssertionError("Les lampes devaient être allumées par le programme");
		}
		context.waitTicks(3);
		Shots.take(context, "programme_02_sortie");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(10);
		Shots.take(context, "programme_03_bloc");
	}

	/** Erreur d'analyse vue en direct, puis erreur de quota renvoyée par le serveur sans aucun effet. */
	private static void errors(ClientGameTestContext context, TestServerContext server) {
		ProgramEditorScreen screen = openEditor(context);
		context.waitFor(minecraft -> screen.editorText().equals(EXPECTED), 100);
		context.getInput().holdControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		context.getInput().releaseControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		context.getInput().typeChars("if n > 1 then");
		context.waitTicks(12);
		String key = context.computeOnClient(minecraft -> screen.shownErrorKey());
		if (!key.equals(ScriptError.UNCLOSED)) {
			throw new AssertionError("Erreur d'analyse attendue (bloc non fermé) : « " + key + " »");
		}
		Shots.take(context, "programme_04_erreur");
		// Programme sans fin : la lampe A éteinte avant la boucle ne doit jamais l'être (tout ou rien).
		context.getInput().holdControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_A);
		context.getInput().releaseControl();
		for (String line : List.of("act(block(\"Lampe A\"), \"off\")", "echo(\"avant la boucle\")", "while true do", "end")) {
			context.getInput().typeChars(line);
			context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		}
		context.waitTicks(12);
		save(context);
		waitServer(context, server, minecraftServer -> program(minecraftServer).source().startsWith("act(block"), 100, "programme sans fin enregistré");
		context.waitFor(minecraft -> !screen.isDirty(), 100);
		runButton(context);
		waitServer(context, server, minecraftServer -> program(minecraftServer).error() != null, 100, "erreur de quota");
		context.waitFor(minecraft -> screen.shownErrorKey().equals(ScriptError.TOO_MANY_STEPS), 100);
		boolean stillLit = server.computeOnServer(minecraftServer -> ((InteriorLightBlockEntity) minecraftServer.overworld().getBlockEntity(LIGHT_A))
			.isEnabled());
		if (!stillLit) {
			throw new AssertionError("Quota dépassé : aucune action ne devait être exécutée");
		}
		context.waitTicks(3);
		Shots.take(context, "programme_05_quota");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}
}
