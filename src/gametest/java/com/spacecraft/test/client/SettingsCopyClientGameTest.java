package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.SettingsCopyBar;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.BlockSettingsPayload.Op;
import com.spacecraft.ship.wheel.WheelParams;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Report des réglages d'une roue dans l'écran générique (« Appliquer à tous », « Copier », « Coller » ; captures {@code reglages_*}
 * dans build/run/clientGameTest/screenshots) : cinq suspensions 1×1 et une 2×2 reliées par une barre de blindage. Chaque étape
 * attend l'état du serveur, puis le bandeau de l'écran.
 * <ul>
 *   <li>« 75 » tapé dans la force <b>sans Entrée</b>, puis « Appliquer à tous » : le nombre en cours de saisie part d'abord, les
 *       quatre autres 1×1 le reçoivent, la 2×2 ne bouge pas ({@code 01_en_applique}, infobulle {@code 02_en_infobulle}) ;</li>
 *   <li>« Copier » d'une roue inversée, « Coller » sur une autre : le sens est repris, contrairement à « Appliquer à tous »
 *       ({@code 03_en_colle}) ;</li>
 *   <li>écran de la 2×2 : « Coller » est grisé et ne fait rien ({@code 04_en_autre_taille}) ;</li>
 *   <li>les mêmes boutons en français, dont les libellés sont plus longs ({@code 05_fr_applique}, {@code 06_fr_infobulle}).</li>
 * </ul>
 * Dans les deux langues, chaque libellé doit tenir dans son bouton. Les boutons et les cases sont trouvés par les accès de test de
 * {@link SettingsCopyBar} et de {@link BlockConfigScreen}, jamais par des coordonnées écrites ici. Les écrans à mise en page propre sont
 * dans {@link SettingsCopyScreensClientGameTest}.
 */
public class SettingsCopyClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Un bloc au-dessus du sol : la roue 2×2, plus grande, ne le traverse pas. */
	private static final int ROW_Y = FLOOR_Y + 2;
	private static final int BEAM_Z = -3;
	private static final int FIRST_X = -2;
	private static final int WHEELS = 5;
	private static final BlockPos MEDIUM = new BlockPos(0, ROW_Y, BEAM_Z - 1);
	/** Roue inversée, copiée, et roue sur laquelle elle est collée. */
	private static final int COPIED = 1;
	private static final int PASTED = 3;

	/** Libellé d'un bouton et son opération, dont l'écran donne la largeur. */
	private record Label(String key, Op op) {
		int width() {
			return SettingsCopyBar.buttonWidth(op);
		}
	}

	private static final List<Label> LABELS = List.of(new Label("gui.spacecraft.config.copy", Op.COPY), new Label("gui.spacecraft.config.paste", Op.PASTE),
		new Label("gui.spacecraft.config.apply_all", Op.APPLY_ALL));
	/** Marge de chaque côté d'un libellé dans son bouton. */
	private static final int LABEL_MARGIN = 2;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		setLanguage(context, "en_us");
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			scene(context, server);
			world.getConnection().waitForChunksRender();

			applyTypedNumber(context, server);
			pasteRole(context, server);
			otherSize(context, server);
			french(context, server);
		}
	}

	// --- Scène -----------------------------------------------------------------------------------------------

	private static BlockPos small(int index) {
		return new BlockPos(FIRST_X + index, ROW_Y, BEAM_Z + 1);
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void scene(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode creative @a");
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 2.5 180 0");
		for (int i = 0; i < WHEELS; i++) {
			server.runCommand("setblock " + pos(small(i).north()) + " spacecraft:light_armor_block");
		}
		for (int i = 0; i < WHEELS; i++) {
			server.runCommand("setblock " + pos(small(i)) + " spacecraft:wheel_suspension_1x1[facing=south]");
		}
		server.runCommand("setblock " + pos(MEDIUM) + " spacecraft:wheel_suspension_2x2[facing=north]");
		waitServer(context, server, SettingsCopyClientGameTest::joined, "les six roues dans une seule grille");
	}

	/** Une grille du monde peut attendre quelques ticks avant d'absorber des blocs posés un par un. */
	private static boolean joined(MinecraftServer server) {
		GridContext first = wheel(server, MEDIUM).gridContext();
		if (first == null) {
			return false;
		}
		for (int i = 0; i < WHEELS; i++) {
			GridContext context = wheel(server, small(i)).gridContext();
			if (context == null || context.grid() != first.grid()) {
				return false;
			}
		}
		return true;
	}

	private static WheelSuspensionBlockEntity wheel(MinecraftServer server, BlockPos pos) {
		if (!(server.overworld().getBlockEntity(pos) instanceof WheelSuspensionBlockEntity wheel)) {
			throw new AssertionError("suspension absente en " + pos(pos));
		}
		return wheel;
	}

	private static WheelParams params(TestServerContext server, BlockPos pos) {
		return server.computeOnServer(minecraftServer -> wheel(minecraftServer, pos).params());
	}

	/** Attend une condition côté serveur (évaluée depuis le fil du test, un tick à la fois). */
	static void waitServer(ClientGameTestContext context, TestServerContext server, Predicate<MinecraftServer> condition, String what) {
		for (int i = 0; i < 100; i++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("Délai dépassé : " + what);
	}

	/** Attend que toutes les roues 1×1 aient cette force. */
	private static void waitStrength(ClientGameTestContext context, TestServerContext server, int strength) {
		waitServer(context, server, minecraftServer -> {
			for (int i = 0; i < WHEELS; i++) {
				if (wheel(minecraftServer, small(i)).params().strengthPct() != strength) {
					return false;
				}
			}
			return true;
		}, "force " + strength + " % sur les " + WHEELS + " roues 1×1");
	}

	// --- Écran -----------------------------------------------------------------------------------------------

	private static BlockConfigScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof BlockConfigScreen screen)) {
			throw new AssertionError("écran de réglages fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	/** « Copier », « Coller » et leur bandeau dans l'écran ouvert. */
	static SettingsCopyBar bar(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof SettingsCopyBar.Host host)) {
			throw new AssertionError("écran sans « Copier » ni « Coller » : " + minecraft.gui.screen());
		}
		return host.settingsCopy();
	}

	/** Ouvre l'écran de la roue en {@code pos}, l'écran précédent fermé, et attend ses champs. */
	private static void open(ClientGameTestContext context, TestServerContext server, BlockPos pos) {
		close(context);
		boolean opened = server.computeOnServer(minecraftServer -> {
			WheelSuspensionBlockEntity wheel = wheel(minecraftServer, pos);
			GridContext grid = wheel.gridContext();
			return grid != null && BlockConfigService.open(minecraftServer.getPlayerList().getPlayers().getFirst(), grid, wheel.gridPos());
		});
		if (!opened) {
			throw new AssertionError("écran de réglages non ouvert sur la roue en " + pos(pos));
		}
		context.waitForScreen(BlockConfigScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientBlockScreens.state(containerId) != null
			&& screen(minecraft).numberFieldCenter(WheelSuspensionBlockEntity.FIELD_STRENGTH) != null
			&& bar(minecraft).buttonCenter(Op.APPLY_ALL) != null, 100);
		context.waitTicks(2);
	}

	static void close(ClientGameTestContext context) {
		if (context.computeOnClient(minecraft -> minecraft.gui.screen() == null)) {
			return;
		}
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitFor(minecraft -> minecraft.gui.screen() == null, 100);
		context.waitTicks(3);
	}

	/** Clic gauche au point d'interface ({@code guiX}, {@code guiY}). */
	static void click(ClientGameTestContext context, double guiX, double guiY) {
		hover(context, guiX, guiY);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	/** Curseur au point d'interface ({@code guiX}, {@code guiY}), sans clic. */
	static void hover(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
	}

	private static int[] buttonCenter(ClientGameTestContext context, Op op) {
		int[] center = context.computeOnClient(minecraft -> bar(minecraft).buttonCenter(op));
		if (center == null) {
			throw new AssertionError("bouton absent de l'écran : " + op);
		}
		return center;
	}

	static void clickButton(ClientGameTestContext context, Op op) {
		int[] center = buttonCenter(context, op);
		click(context, center[0], center[1]);
	}

	/** Remplace le contenu de la case de la force, sans valider : ni Entrée, ni changement de case. */
	private static void typeStrength(ClientGameTestContext context, String text) {
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).numberFieldCenter(WheelSuspensionBlockEntity.FIELD_STRENGTH));
		if (center == null) {
			throw new AssertionError("case de la force absente de la première page");
		}
		click(context, center[0], center[1]);
		context.getInput().pressKey(GLFW.GLFW_KEY_END);
		for (int i = 0; i < 4; i++) {
			context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		}
		context.getInput().typeChars(text);
		context.waitTicks(2);
	}

	/** Attend ce texte, entier, dans le bandeau. */
	static void waitNotice(ClientGameTestContext context, String expected) {
		String shown = null;
		for (int i = 0; i < 60; i++) {
			shown = notice(context);
			if (expected.equals(shown)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("bandeau : « " + shown + " » au lieu de « " + expected + " »");
	}

	static @Nullable String notice(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			Component text = bar(minecraft).notice();
			return text == null ? null : text.getString();
		});
	}

	static boolean canPaste(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> bar(minecraft).canPaste());
	}

	/** Capture, curseur écarté (aucun bouton survolé). */
	static void shot(ClientGameTestContext context, String name) {
		hover(context, 0, 0);
		context.waitTicks(3);
		Shots.take(context, name);
	}

	/** Capture de l'infobulle d'un bouton. */
	static void tooltipShot(ClientGameTestContext context, Op op, String name) {
		int[] center = buttonCenter(context, op);
		hover(context, center[0], center[1]);
		context.waitTicks(3);
		Shots.take(context, name);
	}

	/** Chaque libellé tient dans son bouton, marges comprises, dans la langue courante. */
	private static void labelsFit(ClientGameTestContext context, String language) {
		for (Label label : LABELS) {
			int width = context.computeOnClient(minecraft -> minecraft.font.width(Component.translatable(label.key())));
			String text = context.computeOnClient(minecraft -> Component.translatable(label.key()).getString());
			SpaceCraft.LOGGER.info("[SettingsCopyTest] {} : « {} » {} px, bouton de {} px", language, text, width, label.width());
			if (text.equals(label.key())) {
				throw new AssertionError(language + " : texte manquant pour " + label.key());
			}
			if (width + 2 * LABEL_MARGIN > label.width()) {
				throw new AssertionError(language + " : « " + text + " » fait " + width + " px, trop pour un bouton de " + label.width() + " px");
			}
		}
	}

	// --- Étapes ----------------------------------------------------------------------------------------------

	/** Le nombre en cours de saisie part avant l'opération : sans cela, les autres roues recevraient l'ancienne force. */
	private static void applyTypedNumber(ClientGameTestContext context, TestServerContext server) {
		WheelParams mediumBefore = params(server, MEDIUM);
		int before = params(server, small(0)).strengthPct();
		open(context, server, small(0));
		labelsFit(context, "en_us");
		if (canPaste(context) || notice(context) != null) {
			throw new AssertionError("premier écran : ni copie ni bandeau attendus");
		}
		typeStrength(context, "75");
		if (params(server, small(0)).strengthPct() != before) {
			throw new AssertionError("« 75 » tapé sans Entrée : la force ne devrait pas encore avoir changé");
		}
		clickButton(context, Op.APPLY_ALL);
		waitStrength(context, server, 75);
		waitNotice(context, "Settings applied to 4 blocks");
		if (!params(server, MEDIUM).equals(mediumBefore)) {
			throw new AssertionError("la roue 2×2 a changé : " + params(server, MEDIUM));
		}
		shot(context, "reglages_01_en_applique");
		tooltipShot(context, Op.APPLY_ALL, "reglages_02_en_infobulle");
	}

	/** Roue inversée copiée, collée sur une autre : son sens est repris ; ses voisines gardent le leur. */
	private static void pasteRole(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> wheel(minecraftServer, small(COPIED)).update(params -> params.withInvertPropulsion(true)));
		open(context, server, small(COPIED));
		if (canPaste(context)) {
			throw new AssertionError("rien de copié : « Coller » devrait être grisé");
		}
		clickButton(context, Op.COPY);
		waitNotice(context, "Settings copied");

		open(context, server, small(PASTED));
		if (!canPaste(context)) {
			throw new AssertionError("roue du même type que la copie : « Coller » devrait répondre");
		}
		clickButton(context, Op.PASTE);
		waitServer(context, server, minecraftServer -> wheel(minecraftServer, small(PASTED)).params().invertPropulsion(), "sens de la roue collé");
		waitNotice(context, "Settings pasted");
		if (!params(server, small(PASTED)).equals(params(server, small(COPIED)))) {
			throw new AssertionError("collage incomplet : " + params(server, small(PASTED)) + " au lieu de " + params(server, small(COPIED)));
		}
		for (int i = 0; i < WHEELS; i++) {
			if (i != COPIED && i != PASTED && params(server, small(i)).invertPropulsion()) {
				throw new AssertionError("roue " + i + " inversée sans avoir été ouverte");
			}
		}
		shot(context, "reglages_03_en_colle");
	}

	/** Une 2×2 ne prend pas les réglages d'une 1×1 : « Coller » est grisé, et le clic ne demande rien au serveur. */
	private static void otherSize(ClientGameTestContext context, TestServerContext server) {
		WheelParams before = params(server, MEDIUM);
		open(context, server, MEDIUM);
		if (canPaste(context)) {
			throw new AssertionError("réglages d'une 1×1 copiés : « Coller » devrait être grisé sur une 2×2");
		}
		clickButton(context, Op.PASTE);
		context.waitTicks(10);
		if (notice(context) != null || !params(server, MEDIUM).equals(before)) {
			throw new AssertionError("« Coller » grisé a répondu : « " + notice(context) + " », " + params(server, MEDIUM));
		}
		shot(context, "reglages_04_en_autre_taille");
	}

	/** Les mêmes boutons en français. Le client revient ensuite à l'anglais. */
	private static void french(ClientGameTestContext context, TestServerContext server) {
		close(context);
		setLanguage(context, "fr_fr");
		try {
			open(context, server, small(0));
			labelsFit(context, "fr_fr");
			typeStrength(context, "60");
			clickButton(context, Op.APPLY_ALL);
			waitStrength(context, server, 60);
			waitNotice(context, "Réglages appliqués à 4 blocs");
			shot(context, "reglages_05_fr_applique");
			tooltipShot(context, Op.APPLY_ALL, "reglages_06_fr_infobulle");
			close(context);
		} finally {
			setLanguage(context, "en_us");
		}
	}

	/** Change la langue du client et attend la fin du rechargement, écran de chargement parti (il avale les clics). */
	static void setLanguage(ClientGameTestContext context, String code) {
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
