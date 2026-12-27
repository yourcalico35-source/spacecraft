package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.screen.ConveyorSorterScreen;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity.SorterStatus;
import com.spacecraft.content.menu.ConveyorSorterMenu;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * Trieur de convoyeurs côté client (captures {@code sorter_NN_*} dans build/run/clientGameTest/screenshots) : galerie (face avant,
 * biais, flanc, dos, à 12 blocs), paliers, tubes collés aux deux ports et à un flanc (bras vers les ports seulement), et l'écran du
 * trieur ouvert avec deux fantômes dans le filtre, en français, dans les deux sens de la liste (« Laisser passer », « Bloquer ») réglés
 * par de vrais clics ; puis l'écran générique.
 */
public class ConveyorSorterClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Trieur seul, avant au nord. */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 6, 8, 10, 12). */
	static final BlockPos STAGES = new BlockPos(6, GROUND, 40);
	/** Trieur avant à l'est, tube à chaque port et au flanc nord. */
	static final BlockPos TUBES = new BlockPos(18, GROUND, 40);
	/** Dans les boutons « Laisser passer » et « Bloquer », coordonnées relatives au panneau. */
	private static final int ALLOW_X = 30;
	private static final int BLOCK_X = 130;
	private static final int MODE_Y = 37;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			build(server);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			gallery(context, world, server);
			BuildRotationClientGameTest.setLanguage(context, "fr_fr");
			// Tant que l'écran de chargement s'efface, il couvre l'interface et prend les clics.
			context.waitFor(minecraft -> minecraft.gui.overlay() == null, 1200);
			screen(context, server);
			mode(context, server);
		} finally {
			BuildRotationClientGameTest.setLanguage(context, language);
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.gui.setScreen(null);
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	static String sorter(String orientation, String stage) {
		return "spacecraft:conveyor_sorter[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	static void build(TestServerContext server) {
		server.runCommand("setblock " + pos(SOLO) + " " + sorter("north_up", "complete"));
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + pos(STAGES.east(2 * i)) + " " + sorter("north_up", stages[i]));
		}
		server.runCommand("setblock " + pos(TUBES) + " " + sorter("east_up", "complete"));
		server.runCommand("setblock " + pos(TUBES.east()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.west()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.north()) + " spacecraft:conveyor_tube");
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = Vec3.atCenterOf(SOLO);
		look(server, c.add(0.0, 0.4, -1.8), c);
		shot(context, world, "sorter_01_avant");
		look(server, c.add(1.3, 1.0, -1.4), c);
		shot(context, world, "sorter_02_biais");
		look(server, c.add(1.8, 0.3, 0.0), c);
		shot(context, world, "sorter_03_flanc_est");
		look(server, c.add(-1.1, 0.9, 1.5), c);
		shot(context, world, "sorter_04_dos");
		look(server, c.add(-7.0, 5.0, -8.0), c);
		shot(context, world, "sorter_05_12_blocs");
		Vec3 stages = Vec3.atCenterOf(STAGES.east(3));
		look(server, stages.add(-0.8, 2.2, -4.4), stages);
		shot(context, world, "sorter_06_paliers");
		Vec3 tubes = Vec3.atCenterOf(TUBES);
		look(server, tubes.add(0.6, 1.6, 2.8), tubes);
		shot(context, world, "sorter_07_tubes");
	}

	/** Écran du trieur : deux fantômes, état (sans batterie : « sans énergie »), boutons. */
	static void screen(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		Vec3 c = Vec3.atCenterOf(SOLO);
		look(server, c.add(0.0, 0.4, -2.5), c);
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			if (!(s.overworld().getBlockEntity(SOLO) instanceof ConveyorSorterBlockEntity sorter)) {
				throw new AssertionError("Trieur absent en " + SOLO.toShortString());
			}
			sorter.setFilterSlot(0, new ItemStack(Items.COBBLESTONE));
			sorter.setFilterSlot(1, new ItemStack(Items.GRAVEL));
			player.openMenu(sorter);
		});
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof ConveyorSorterScreen, 100);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		// Ce que l'écran affiche, lu côté client (données synchronisées du menu) : état sans énergie, deux fantômes.
		String shown = context.computeOnClient(minecraft -> {
			if (!(minecraft.gui.screen() instanceof ConveyorSorterScreen screen)) {
				return "écran fermé";
			}
			ConveyorSorterMenu menu = screen.getMenu();
			int ghosts = 0;
			for (int slot = 0; slot < ConveyorSorterMenu.GHOST_SLOTS; slot++) {
				if (!menu.ghost(slot).isEmpty()) {
					ghosts++;
				}
			}
			return menu.status() + " " + ghosts + " " + menu.ghost(0).is(Items.COBBLESTONE) + " " + menu.ghost(1).is(Items.GRAVEL);
		});
		if (!shown.equals(SorterStatus.NO_POWER + " 2 true true")) {
			throw new AssertionError("Écran du trieur : attendu « sans énergie », deux fantômes (pierre taillée, gravier) ; lu : " + shown);
		}
		Shots.take(context, "sorter_08_ecran");
	}

	/** « Bloquer » puis « Laisser passer » à la souris : le serveur change le sens, l'écran le montre, les fantômes restent. */
	private static void mode(ClientGameTestContext context, TestServerContext server) {
		// Survol de « Laisser passer » : l'infobulle dit la règle en vigueur.
		hover(context, ALLOW_X, MODE_Y);
		Shots.take(context, "sorter_09_laisser_passer");
		click(context, BLOCK_X, MODE_Y);
		expectBlacklist(context, server, true);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(3);
		Shots.take(context, "sorter_10_bloquer");
		hover(context, BLOCK_X, MODE_Y);
		Shots.take(context, "sorter_11_bloquer_infobulle");
		click(context, BLOCK_X, MODE_Y);
		expectBlacklist(context, server, true);
		click(context, ALLOW_X, MODE_Y);
		expectBlacklist(context, server, false);
		click(context, BLOCK_X, MODE_Y);
		expectBlacklist(context, server, true);
		// Écran générique (clic accroupi, terminal) : le même réglage, en toutes lettres.
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			if (!(s.overworld().getBlockEntity(SOLO) instanceof ConveyorSorterBlockEntity sorter) || sorter.gridContext() == null
				|| !BlockConfigService.open(player, sorter.gridContext(), sorter.gridPos())) {
				throw new AssertionError("Écran générique du trieur pas ouvert");
			}
		});
		context.waitFor(minecraft -> minecraft.gui.screen() instanceof BlockConfigScreen, 100);
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "sorter_12_reglage_generique");
	}

	private static void hover(ClientGameTestContext context, int x, int y) {
		double[] point = context.computeOnClient(minecraft -> {
			int width = minecraft.getWindow().getGuiScaledWidth();
			int height = minecraft.getWindow().getGuiScaledHeight();
			return new double[] {((width - ConveyorSorterMenu.WIDTH) / 2 + x + 0.5) * minecraft.getWindow().getScreenWidth() / width,
				((height - ConveyorSorterMenu.HEIGHT) / 2 + y + 0.5) * minecraft.getWindow().getScreenHeight() / height};
		});
		context.getInput().setCursorPos(point[0], point[1]);
		context.waitTicks(3);
	}

	private static void click(ClientGameTestContext context, int x, int y) {
		hover(context, x, y);
		context.getInput().pressMouse(0);
		context.waitTicks(6);
	}

	/** Sens lu sur le serveur et à l'écran, et les deux fantômes toujours là. */
	private static void expectBlacklist(ClientGameTestContext context, TestServerContext server, boolean blacklist) {
		boolean served = server.computeOnServer(s -> s.overworld().getBlockEntity(SOLO) instanceof ConveyorSorterBlockEntity sorter
			&& sorter.filter().blacklist() == blacklist && sorter.filter().count() == 2);
		boolean shown = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof ConveyorSorterScreen screen
			&& screen.getMenu().blacklist() == blacklist && screen.getMenu().ghost(0).is(Items.COBBLESTONE) && screen.getMenu().ghost(1).is(Items.GRAVEL));
		if (!served || !shown) {
			throw new AssertionError("Sens de la liste attendu : " + (blacklist ? "noire" : "blanche") + " ; serveur " + served + ", écran " + shown);
		}
	}
}
