package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.terminal.TerminalEntry;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import org.lwjgl.glfw.GLFW;

/**
 * Groupes en un clic et sélection multiple au terminal de grille (2026-12-21 ; captures {@code terminal_groupes_*} dans
 * build/run/clientGameTest/screenshots) : quatorze lampes alignées, « Foreuse 01 » à « Foreuse 12 », « Lampe A » (dans le
 * groupe « Éclairage ») et « Lampe B ». Rien n'est appliqué par l'écran : chaque étape attend l'état du serveur, puis celui de
 * l'écran. Les pastilles sont dans l'ordre alphabétique, quel que soit leur état : elles ne changent pas de place quand le
 * serveur répond.
 * <ul>
 *   <li>terminal ouvert, aucun bloc choisi : l'aide de la sélection ({@code 00_aide}) ;</li>
 *   <li>un groupe tapé une fois (« Foreuses », Entrée) est proposé en pastille au bloc suivant ({@code 01_proposition}) : un
 *       clic l'y ajoute, sans rien taper ;</li>
 *   <li>champ de nom : deux blocs choisis, puis le premier retiré par Ctrl+clic ; le champ porte le nom du bloc resté, et
 *       Entrée ne renomme que lui ;</li>
 *   <li>Ctrl+clic : quatre blocs choisis, la pastille dit qu'un seul y est ({@code 02_selection}, infobulle
 *       {@code 02b_infobulle}) ; un clic les y met tous ;</li>
 *   <li>Maj+clic : la plage des douze foreuses ; « Mine », bouton « Ajouter » : les douze en un seul paquet (douze
 *       modifications simples dépasseraient le débit), pastille « × » ({@code 03_lot}) ; un clic les en retire toutes ;</li>
 *   <li>un filtre de la liste réduit la sélection aux blocs affichés, et ils ne reviennent pas quand il est effacé ;</li>
 *   <li>un clic sur le groupe d'un bloc seul l'en retire, comme avant ;</li>
 *   <li>« foreuses » tapé sur un bloc hors du groupe : il rejoint « Foreuses », aucun groupe « foreuses » n'est créé ;</li>
 *   <li>vingt groupes de plus : tout ne tient pas, repère « +N » ({@code 04a_debordement}) ; le champ de groupe filtre les
 *       pastilles ({@code 04_filtre}) ;</li>
 *   <li>les deux panneaux en français, dont les libellés sont plus longs ({@code 05_fr_bloc}, {@code 06_fr_selection}).</li>
 * </ul>
 */
public class TerminalGroupsClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final int ROW_Z = -3;
	private static final int FIRST_X = -7;
	/** Lampes 0 à 11 : les foreuses ; 12 : « Lampe A » ; 13 : « Lampe B ». */
	private static final int DRILLS = 12;
	private static final int LAMPS = 14;
	private static final int LAMP_A = 12;
	/** Groupes ajoutés à la dernière étape, répartis sur les lampes. */
	private static final int MANY_GROUPS = 20;
	/**
	 * Champ de nom (à droite du texte : le curseur va en fin de nom), champ de groupe et bouton « Ajouter » du détail, champ de
	 * filtre de la liste : relatifs au panneau de 400 × 226.
	 */
	private static final int RENAME_FIELD_X = 210 + 100;
	private static final int RENAME_FIELD_Y = 60 + 6;
	private static final int GROUP_FIELD_X = 210 + 48 + 30;
	private static final int GROUP_FIELD_Y = 92 + 6;
	private static final int ADD_BUTTON_X = 210 + 136 + 23;
	private static final int ADD_BUTTON_Y = 92 + 6;
	private static final int FILTER_X = 30;
	private static final int FILTER_Y = 38;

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
			for (int i = 0; i < LAMPS; i++) {
				server.runCommand("setblock " + pos(lamp(i)) + " spacecraft:interior_light");
			}
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 180 20");
			context.waitTicks(10);
			server.runOnServer(minecraftServer -> {
				for (int i = 0; i < LAMPS; i++) {
					light(minecraftServer, i).setCustomName(name(i));
				}
				light(minecraftServer, LAMP_A).addGroup("Éclairage");
			});
			world.getConnection().waitForChunksRender();

			// K sur la lampe en face du joueur (x = 0).
			context.getInput().lookAt(lamp(-FIRST_X));
			context.waitTicks(2);
			context.getInput().pressKey(ModKeyMappings.TERMINAL);
			context.waitForScreen(TerminalScreen.class);
			int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
			context.waitFor(minecraft -> ClientTerminal.view(containerId).size() == LAMPS
				&& ClientTerminal.view(containerId).header().groups().equals(List.of("Éclairage")), 100);
			// Aucun bloc choisi : l'aide de la sélection (Ctrl+clic, Maj+clic).
			if (context.computeOnClient(minecraft -> screen(minecraft).selection()).length != 0) {
				throw new AssertionError("terminal ouvert : aucun bloc ne devrait être choisi");
			}
			shot(context, "terminal_groupes_00_aide");

			firstGroup(context, server, containerId);
			proposedGroup(context, server, containerId);
			renameFollowsSelection(context, server, containerId);
			controlSelection(context, server, containerId);
			rangeBatch(context, server, containerId);
			filteredSelection(context, containerId);
			singleRemoval(context, server, containerId);
			sameGroupWhateverTheCase(context, server, containerId);
			manyGroups(context, server, containerId);
			french(context, containerId);
			context.runOnClient(minecraft -> minecraft.player.closeContainer());
			context.waitTicks(5);
		}
	}

	// --- Scène -----------------------------------------------------------------------------------------------

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static BlockPos lamp(int index) {
		return new BlockPos(FIRST_X + index, FLOOR_Y, ROW_Z);
	}

	private static String name(int index) {
		return index < DRILLS ? "Foreuse " + (index < 9 ? "0" : "") + (index + 1) : index == LAMP_A ? "Lampe A" : "Lampe B";
	}

	private static SEBlockEntity light(MinecraftServer server, int index) {
		if (!(server.overworld().getBlockEntity(lamp(index)) instanceof SEBlockEntity light)) {
			throw new AssertionError("lampe absente : " + name(index));
		}
		return light;
	}

	/** Lampes dans le groupe, côté serveur, parmi les {@code count} premières. */
	private static int members(MinecraftServer server, String group, int count) {
		int members = 0;
		for (int i = 0; i < count; i++) {
			if (light(server, i).inGroup(group)) {
				members++;
			}
		}
		return members;
	}

	/** Attend une condition côté serveur (évaluée depuis le fil du test, un tick à la fois). */
	private static void waitServer(ClientGameTestContext context, TestServerContext server, Predicate<MinecraftServer> condition, String what) {
		for (int i = 0; i < 100; i++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what);
	}

	// --- Écran -----------------------------------------------------------------------------------------------

	private static TerminalScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	/** Clic gauche au point d'interface ({@code guiX}, {@code guiY}) (même calcul que {@code LogicClientGameTest}). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		hover(context, guiX, guiY);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Curseur au point d'interface ({@code guiX}, {@code guiY}), sans clic. */
	private static void hover(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
	}

	/** Clic dans le panneau de l'écran, au point ({@code x}, {@code y}) relatif à son coin. */
	private static void clickPanel(ClientGameTestContext context, int x, int y) {
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 400) / 2, (minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		click(context, origin[0] + x, origin[1] + y);
	}

	/** Capture, curseur écarté (aucune ligne ni pastille survolée). */
	private static void shot(ClientGameTestContext context, String name) {
		hover(context, 0, 0);
		context.waitTicks(3);
		Shots.take(context, name);
	}

	/** La vue reçue liste-t-elle un bloc de ce nom ? (fil du client) */
	private static boolean listed(int containerId, String name) {
		return ClientTerminal.view(containerId).entries().stream().anyMatch(entry -> entry.name().equals(name));
	}

	/** Identifiant du bloc de ce nom dans la vue reçue. */
	private static long id(ClientGameTestContext context, int containerId, String name) {
		return context.computeOnClient(minecraft -> ClientTerminal.view(containerId).entries().stream().filter(entry -> entry.name().equals(name))
			.mapToLong(TerminalEntry::blockId).findFirst().orElseThrow(() -> new AssertionError("bloc absent du terminal : " + name)));
	}

	/** Identifiants des lampes {@code from} à {@code to} (exclue), dans l'ordre de la liste triée par nom. */
	private static long[] ids(ClientGameTestContext context, int containerId, int from, int to) {
		long[] ids = new long[to - from];
		for (int i = from; i < to; i++) {
			ids[i - from] = id(context, containerId, name(i));
		}
		return ids;
	}

	private static void clickRow(ClientGameTestContext context, int containerId, int lamp) {
		long id = id(context, containerId, name(lamp));
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).rowCenter(id));
		if (center == null) {
			throw new AssertionError("ligne absente de la liste : " + name(lamp));
		}
		click(context, center[0], center[1]);
	}

	private static void controlClickRow(ClientGameTestContext context, int containerId, int lamp) {
		context.getInput().holdControl();
		clickRow(context, containerId, lamp);
		context.getInput().releaseControl();
	}

	private static void shiftClickRow(ClientGameTestContext context, int containerId, int lamp) {
		context.getInput().holdShift();
		clickRow(context, containerId, lamp);
		context.getInput().releaseShift();
	}

	private static List<Map.Entry<String, Integer>> chips(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> screen(minecraft).groupChips());
	}

	private static int[] chipCenter(ClientGameTestContext context, String group) {
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).groupChipCenter(group));
		if (center == null) {
			throw new AssertionError("pastille absente : " + group + " parmi " + chips(context));
		}
		return center;
	}

	private static void clickChip(ClientGameTestContext context, String group) {
		int[] center = chipCenter(context, group);
		click(context, center[0], center[1]);
	}

	/** Attend que les pastilles affichées soient {@code expected} : nom et blocs choisis qui y sont, dans l'ordre. */
	private static void waitChips(ClientGameTestContext context, List<Map.Entry<String, Integer>> expected, String what) {
		List<Map.Entry<String, Integer>> seen = List.of();
		for (int i = 0; i < 100; i++) {
			seen = chips(context);
			if (seen.equals(expected)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(what + " : pastilles " + seen + " (attendu " + expected + ")");
	}

	/** La sélection de l'écran est exactement ces lampes, dans l'ordre affiché. */
	private static void expectSelection(ClientGameTestContext context, int containerId, int from, int to, String what) {
		long[] selection = context.computeOnClient(minecraft -> screen(minecraft).selection());
		if (!Arrays.equals(selection, ids(context, containerId, from, to))) {
			throw new AssertionError(what + " : " + selection.length + " bloc(s) choisi(s), attendu " + name(from) + " à " + name(to - 1));
		}
	}

	// --- Scénario --------------------------------------------------------------------------------------------

	/** Un bloc choisi, le groupe tapé une fois : « Foreuses », Entrée. */
	private static void firstGroup(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, 0);
		waitChips(context, List.of(Map.entry("Éclairage", 0)), "premier bloc choisi");
		clickPanel(context, GROUP_FIELD_X, GROUP_FIELD_Y);
		context.getInput().typeChars("Foreuses");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		waitServer(context, server, s -> light(s, 0).inGroup("Foreuses"), "groupe tapé posé sur " + name(0));
		waitChips(context, List.of(Map.entry("Foreuses", 1), Map.entry("Éclairage", 0)), "groupe créé");
	}

	/** Le bloc suivant : le groupe déjà créé est proposé, un clic l'y ajoute sans rien taper. */
	private static void proposedGroup(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, 1);
		// Aucun des deux n'a ce bloc ; ordre alphabétique (« É » après les lettres sans accent).
		waitChips(context, List.of(Map.entry("Foreuses", 0), Map.entry("Éclairage", 0)), "groupes proposés au bloc suivant");
		shot(context, "terminal_groupes_01_proposition");
		clickChip(context, "Foreuses");
		waitServer(context, server, s -> light(s, 1).inGroup("Foreuses"), "groupe posé d'un clic sur " + name(1));
		waitChips(context, List.of(Map.entry("Foreuses", 1), Map.entry("Éclairage", 0)), "groupe ajouté d'un clic");
	}

	/**
	 * Champ de nom : deux blocs choisis, puis le premier retiré par Ctrl+clic. Le champ doit porter le nom du bloc resté : « X »
	 * tapé à la fin, Entrée, et lui seul est renommé. Son nom est remis ensuite (les étapes suivantes cherchent les blocs par
	 * leur nom).
	 */
	private static void renameFollowsSelection(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, 0);
		controlClickRow(context, containerId, 1);
		controlClickRow(context, containerId, 0);
		expectSelection(context, containerId, 1, 2, "Ctrl+clic qui retire le premier bloc");
		clickPanel(context, RENAME_FIELD_X, RENAME_FIELD_Y);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		context.getInput().typeChars("X");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		String renamed = name(1) + "X";
		waitServer(context, server, s -> !light(s, 1).customName().equals(name(1)), "renommage de " + name(1));
		String[] names = server.computeOnServer(s -> new String[] {light(s, 0).customName(), light(s, 1).customName()});
		if (!names[0].equals(name(0)) || !names[1].equals(renamed)) {
			throw new AssertionError("champ de nom après le retour à un seul bloc : « " + names[0] + " » et « " + names[1] + " » (attendu « "
				+ name(0) + " » inchangé et « " + renamed + " »)");
		}
		// L'écran a reçu le nouveau nom ; l'ancien est remis côté serveur, et attendu à l'écran.
		context.waitFor(minecraft -> listed(containerId, renamed), 100);
		server.runOnServer(s -> light(s, 1).setCustomName(name(1)));
		context.waitFor(minecraft -> listed(containerId, name(1)) && !listed(containerId, renamed), 100);
	}

	/** Ctrl+clic : quatre blocs, dont un seul dans le groupe ; un clic sur la pastille les y met tous. */
	private static void controlSelection(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, 2);
		controlClickRow(context, containerId, 3);
		controlClickRow(context, containerId, 4);
		controlClickRow(context, containerId, 1);
		expectSelection(context, containerId, 1, 5, "Ctrl+clic");
		waitChips(context, List.of(Map.entry("Foreuses", 1), Map.entry("Éclairage", 0)), "sélection de quatre blocs");
		shot(context, "terminal_groupes_02_selection");
		int[] chip = chipCenter(context, "Foreuses");
		hover(context, chip[0], chip[1]);
		context.waitTicks(3);
		Shots.take(context, "terminal_groupes_02b_infobulle");
		clickChip(context, "Foreuses");
		waitServer(context, server, s -> members(s, "Foreuses", LAMPS) == 5 && members(s, "Foreuses", 5) == 5, "groupe posé sur les blocs choisis");
		waitChips(context, List.of(Map.entry("Foreuses", 4), Map.entry("Éclairage", 0)), "groupe ajouté aux quatre blocs");
	}

	/**
	 * Maj+clic : la plage des douze foreuses ; un groupe tapé, ajouté par le bouton « Ajouter », part en un lot ; puis un clic sur
	 * sa pastille le retire de toutes.
	 */
	private static void rangeBatch(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, 0);
		shiftClickRow(context, containerId, DRILLS - 1);
		expectSelection(context, containerId, 0, DRILLS, "Maj+clic");
		clickPanel(context, GROUP_FIELD_X, GROUP_FIELD_Y);
		context.getInput().typeChars("Mine");
		// Par le bouton « Ajouter » (les autres étapes valident par Entrée).
		clickPanel(context, ADD_BUTTON_X, ADD_BUTTON_Y);
		// Douze blocs d'un coup : des modifications simples s'arrêteraient au débit par seconde (TerminalService#onEdit).
		waitServer(context, server, s -> members(s, "Mine", LAMPS) == DRILLS && members(s, "Mine", DRILLS) == DRILLS, "lot « Mine » sur les douze foreuses");
		// Ordre alphabétique, quel que soit l'état : « Mine » (tous) ne passe pas devant « Foreuses » (certains).
		waitChips(context, List.of(Map.entry("Foreuses", 5), Map.entry("Mine", DRILLS), Map.entry("Éclairage", 0)), "lot ajouté");
		shot(context, "terminal_groupes_03_lot");
		clickChip(context, "Mine");
		waitServer(context, server, s -> members(s, "Mine", LAMPS) == 0, "lot « Mine » retiré");
		waitChips(context, List.of(Map.entry("Foreuses", 5), Map.entry("Éclairage", 0)), "lot retiré");
	}

	/** Filtre de la liste : la sélection se réduit aux blocs affichés, et ne les retrouve pas quand le filtre est effacé. */
	private static void filteredSelection(ClientGameTestContext context, int containerId) {
		String needle = "Foreuse 0";
		clickPanel(context, FILTER_X, FILTER_Y);
		context.getInput().typeChars(needle);
		context.waitTicks(2);
		expectSelection(context, containerId, 0, 9, "filtre « " + needle + " »");
		for (int i = 0; i < needle.length(); i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.waitTicks(2);
		long last = id(context, containerId, name(LAMPS - 1));
		if (context.computeOnClient(minecraft -> screen(minecraft).rowCenter(last)) == null) {
			throw new AssertionError("filtre effacé : la liste devrait être entière");
		}
		expectSelection(context, containerId, 0, 9, "filtre effacé");
	}

	/** Un bloc seul : un clic sur son groupe l'en retire (comportement d'avant). */
	private static void singleRemoval(ClientGameTestContext context, TestServerContext server, int containerId) {
		clickRow(context, containerId, LAMP_A);
		waitChips(context, List.of(Map.entry("Foreuses", 0), Map.entry("Éclairage", 1)), "groupes de " + name(LAMP_A));
		clickChip(context, "Éclairage");
		waitServer(context, server, s -> !light(s, LAMP_A).inGroup("Éclairage"), "groupe retiré de " + name(LAMP_A));
		waitChips(context, List.of(Map.entry("Foreuses", 0)), "groupe retiré d'un clic");
	}

	/**
	 * Un nom tapé qui ne diffère d'un groupe de la construction que par la casse reprend ce groupe : « foreuses », Entrée, sur un
	 * bloc hors du groupe, le met dans « Foreuses » sans créer de groupe « foreuses ».
	 */
	private static void sameGroupWhateverTheCase(ClientGameTestContext context, TestServerContext server, int containerId) {
		int lamp = LAMPS - 1;
		clickRow(context, containerId, lamp);
		waitChips(context, List.of(Map.entry("Foreuses", 0)), "groupes proposés à " + name(lamp));
		clickPanel(context, GROUP_FIELD_X, GROUP_FIELD_Y);
		context.getInput().typeChars("foreuses");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		waitServer(context, server, s -> !light(s, lamp).groups().isEmpty(), "groupe tapé posé sur " + name(lamp));
		List<String> groups = server.computeOnServer(s -> List.copyOf(light(s, lamp).groups()));
		int lowercase = server.computeOnServer(s -> members(s, "foreuses", LAMPS));
		if (!groups.equals(List.of("Foreuses")) || lowercase != 0) {
			throw new AssertionError("« foreuses » tapé : " + name(lamp) + " dans " + groups + ", " + lowercase
				+ " bloc(s) dans « foreuses » (attendu le groupe existant « Foreuses » seul)");
		}
		waitChips(context, List.of(Map.entry("Foreuses", 1)), "groupe existant repris à la casse près");
	}

	/** Vingt groupes de plus : tout ne tient pas sous un bloc (repère « +N ») ; le champ de groupe filtre les pastilles. */
	private static void manyGroups(ClientGameTestContext context, TestServerContext server, int containerId) {
		server.runOnServer(s -> {
			for (int i = 1; i <= MANY_GROUPS; i++) {
				if (!light(s, (i - 1) % LAMPS).addGroup("G" + i)) {
					throw new AssertionError("groupe G" + i + " refusé");
				}
			}
		});
		int groups = MANY_GROUPS + 1;
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().groups().size() == groups, 100);
		clickRow(context, containerId, 0);
		context.waitTicks(2);
		List<Map.Entry<String, Integer>> shown = chips(context);
		int hidden = context.computeOnClient(minecraft -> screen(minecraft).hiddenGroups());
		SpaceCraft.LOGGER.info("[TerminalGroupsTest] {} groupes : {} pastilles, {} de plus", groups, shown.size(), hidden);
		// « Foreuse 01 » est dans « Foreuses », « G1 » et « G15 » ; ordre alphabétique : « G10 », où elle n'est pas, passe avant « G15 ».
		if (hidden <= 0 || shown.size() + hidden != groups
			|| !shown.subList(0, 3).equals(List.of(Map.entry("Foreuses", 1), Map.entry("G1", 1), Map.entry("G10", 0)))) {
			throw new AssertionError("groupes trop nombreux : " + shown.size() + " pastilles et " + hidden + " de plus, " + shown);
		}
		shot(context, "terminal_groupes_04a_debordement");
		clickPanel(context, GROUP_FIELD_X, GROUP_FIELD_Y);
		context.getInput().typeChars("G2");
		waitChips(context, List.of(Map.entry("G2", 0), Map.entry("G20", 0)), "pastilles filtrées par le champ de groupe");
		if (context.computeOnClient(minecraft -> screen(minecraft).hiddenGroups()) != 0) {
			throw new AssertionError("pastilles filtrées : plus aucune ne devrait manquer");
		}
		shot(context, "terminal_groupes_04_filtre");
	}

	/**
	 * Les deux panneaux en français, où les libellés sont plus longs qu'en anglais (« Renommer », « Ajouter », « Nom du groupe ») :
	 * un bloc seul, puis les douze foreuses, avec les vingt et un groupes. Le client revient ensuite à l'anglais.
	 */
	private static void french(ClientGameTestContext context, int containerId) {
		setLanguage(context, "fr_fr");
		try {
			// Champ de groupe vidé (« G2 ») : toutes les pastilles reviennent.
			clickPanel(context, GROUP_FIELD_X, GROUP_FIELD_Y);
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
			clickRow(context, containerId, 0);
			context.waitTicks(2);
			shot(context, "terminal_groupes_05_fr_bloc");
			shiftClickRow(context, containerId, DRILLS - 1);
			expectSelection(context, containerId, 0, DRILLS, "Maj+clic, en français");
			shot(context, "terminal_groupes_06_fr_selection");
		} finally {
			setLanguage(context, "en_us");
		}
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
