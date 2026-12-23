package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.GridSlots;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

/**
 * Couleurs des grilles au terminal (2026-10-22 ; captures {@code terminal_grilles_*} dans build/run/clientGameTest/screenshots) :
 * une base du monde (batterie, lampe, deux connecteurs) et deux vaisseaux amarrés, « Navette » et « Cargo ».
 * <ul>
 *   <li>K sur la batterie de la base : la base en blanc, chaque vaisseau dans sa couleur, légende des trois grilles sous la
 *       liste ({@code 01_base}) ; clic sur la légende : seule la grille choisie est listée ({@code 02_filtre}), second clic :
 *       toutes ;</li>
 *   <li>écran ouvert, Cargo se déverrouille puis se reverrouille : la liste suit, Navette garde sa couleur, Cargo retrouve la
 *       sienne ({@code 03_reconnecte}) ;</li>
 *   <li>terminal ouvert depuis Navette : elle devient blanche, la base prend la première couleur, Cargo la suivante
 *       ({@code 04_vaisseau}) ;</li>
 *   <li>blocs d'autrui (audit du 2026-12-05, 2.B6) : protection forcée (en solo, rien n'est signalé), la batterie de la base
 *       posée par le joueur (ancre possédée : une ancre publique ne signale rien), la lampe par « Intrus » ; K sur la batterie :
 *       « 1 bloc(s) d'autrui » en rouge au bout des onglets ({@code 05_autrui}), le détail au survol
 *       ({@code 05b_autrui_infobulle}).</li>
 * </ul>
 */
public class TerminalGridsClientGameTest implements FabricClientGameTest {
	private static final int Y = -59;
	private static final BlockPos PORT_B = new BlockPos(-2, Y, -3);
	private static final BlockPos LIGHT = new BlockPos(-1, Y, -3);
	private static final BlockPos BATTERY = new BlockPos(0, Y, -3);
	private static final BlockPos PORT_A = new BlockPos(1, Y, -3);
	/** Navette : connecteur vers l'ouest, batterie, lampe ; Cargo : lampe, batterie, connecteur vers l'est. */
	private static final BlockPos NAVETTE_ORIGIN = PORT_A.east();
	private static final BlockPos CARGO_ORIGIN = PORT_B.west(3);
	private static final BlockPos NAVETTE_CONNECTOR = BlockPos.ZERO;
	private static final BlockPos NAVETTE_BATTERY = new BlockPos(1, 0, 0);
	private static final BlockPos CARGO_CONNECTOR = new BlockPos(2, 0, 0);
	private static final UUID INTRUDER = UUID.fromString("00000000-0000-0000-0000-00000000b0b6");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.Protection protection = ShipSettings.shipProtection;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			server.runCommand("setblock " + pos(PORT_B) + " spacecraft:connector[facing=west]");
			server.runCommand("setblock " + pos(LIGHT) + " spacecraft:interior_light");
			server.runCommand("setblock " + pos(BATTERY) + " spacecraft:battery");
			server.runCommand("setblock " + pos(PORT_A) + " spacecraft:connector[facing=east]");
			server.runCommand("tp @a 0.5 -60 0.5 180 20");
			context.waitTicks(10);
			int[] ids = server.computeOnServer(TerminalGridsClientGameTest::spawn);
			context.waitTicks(10);
			server.runOnServer(s -> lock(s, ids, true, true));
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();

			fromBase(context, server, ids);
			fromShip(context, server, ids);
			foreignBlocks(context, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			ShipSettings.shipProtection = protection;
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	/** Les deux vaisseaux, face à leur port, et les noms des blocs ; renvoie leurs identifiants (Navette, Cargo). */
	private static int[] spawn(MinecraftServer server) {
		ServerLevel level = server.overworld();
		name(level.getBlockEntity(BATTERY), "Batterie base");
		name(level.getBlockEntity(LIGHT), "Lampe base");
		ShipBlockStorage navette = new ShipBlockStorage();
		navette.setBlockState(NAVETTE_CONNECTOR, connector(Direction.WEST));
		navette.setBlockState(NAVETTE_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		navette.setBlockState(new BlockPos(2, 0, 0), ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		ShipBlockStorage cargo = new ShipBlockStorage();
		cargo.setBlockState(BlockPos.ZERO, ModBlocks.INTERIOR_LIGHT.defaultBlockState());
		cargo.setBlockState(new BlockPos(1, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		cargo.setBlockState(CARGO_CONNECTOR, connector(Direction.EAST));
		ShipEntity a = ShipEntity.create(level, navette, NAVETTE_ORIGIN);
		ShipEntity b = ShipEntity.create(level, cargo, CARGO_ORIGIN);
		if (!level.addFreshEntity(a) || !level.addFreshEntity(b)) {
			throw new AssertionError("vaisseaux refusés");
		}
		a.setCustomName(Component.literal("Navette"));
		b.setCustomName(Component.literal("Cargo"));
		name(a.blockEntityHost().get(NAVETTE_BATTERY), "Batterie navette");
		name(a.blockEntityHost().get(new BlockPos(2, 0, 0)), "Lampe navette");
		name(b.blockEntityHost().get(new BlockPos(1, 0, 0)), "Batterie cargo");
		name(b.blockEntityHost().get(BlockPos.ZERO), "Lampe cargo");
		return new int[] {a.getId(), b.getId()};
	}

	private static BlockState connector(Direction facing) {
		return ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	private static void name(Object blockEntity, String name) {
		if (!(blockEntity instanceof SEBlockEntity se)) {
			throw new AssertionError("bloc à nommer absent : " + name);
		}
		se.setCustomName(name);
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static void lock(MinecraftServer server, int[] ids, boolean navette, boolean cargo) {
		DockingService docking = DockingService.get(server.overworld());
		if (navette && docking.lockForTests(null, PORT_A, ship(server, ids[0]), NAVETTE_CONNECTOR) != DockingService.LockResult.LOCKED) {
			throw new AssertionError("Navette non verrouillée");
		}
		if (cargo && docking.lockForTests(null, PORT_B, ship(server, ids[1]), CARGO_CONNECTOR) != DockingService.LockResult.LOCKED) {
			throw new AssertionError("Cargo non verrouillé");
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Emplacement de couleur de la grille de ce libellé dans l'en-tête reçu (−1 : absente). */
	private static int slotOf(TerminalHeader header, String label) {
		int member = header.members().indexOf(label);
		return member < 0 ? -1 : header.slot(member);
	}

	private static TerminalHeader header(ClientGameTestContext context, int containerId) {
		return context.computeOnClient(minecraft -> ClientTerminal.view(containerId).header());
	}

	private static TerminalScreen screen(Minecraft minecraft) {
		if (!(minecraft.gui.screen() instanceof TerminalScreen screen)) {
			throw new AssertionError("terminal fermé : " + minecraft.gui.screen());
		}
		return screen;
	}

	/** Clic gauche au point d'interface ({@code guiX}, {@code guiY}) (même calcul que {@code LogicClientGameTest}). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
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

	private static void clickLegend(ClientGameTestContext context, int slot) {
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).legendChipCenter(slot));
		if (center == null) {
			throw new AssertionError("pastille de légende absente pour l'emplacement " + slot);
		}
		click(context, center[0], center[1]);
	}

	/** Terminal ouvert par K sur la batterie de la base : couleurs, légende, filtre, déconnexion et reconnexion en direct. */
	private static void fromBase(ClientGameTestContext context, TestServerContext server, int[] ids) {
		context.getInput().lookAt(BATTERY);
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().members().size() == 3 && ClientTerminal.view(containerId).size() >= 10,
			100);
		TerminalHeader header = header(context, containerId);
		int navette = slotOf(header, "S:Navette");
		int cargo = slotOf(header, "S:Cargo");
		SpaceCraft.LOGGER.info("[TerminalGridsTest] depuis la base : {} emplacements {}", header.members(), header.slots());
		if (header.slot(0) != GridSlots.ROOT || !header.members().getFirst().matches("W#[0-9a-f]{4}")) {
			throw new AssertionError("base : blanche et sans nom attendue : " + header.members() + " " + header.slots());
		}
		if (navette < 1 || cargo < 1 || navette == cargo || Math.max(navette, cargo) != 2) {
			throw new AssertionError("vaisseaux : deux couleurs distinctes après le blanc attendues : " + header.slots());
		}
		// Chaque bloc nommé porte la grille où il est.
		String misplaced = context.computeOnClient(minecraft -> {
			StringBuilder wrong = new StringBuilder();
			TerminalHeader received = ClientTerminal.view(containerId).header();
			for (TerminalEntry entry : ClientTerminal.view(containerId).entries()) {
				String expected = entry.name().endsWith("navette") ? "S:Navette" : entry.name().endsWith("cargo") ? "S:Cargo"
					: entry.name().endsWith("base") ? received.members().getFirst() : null;
				if (expected != null && !received.members().get(entry.member()).equals(expected)) {
					wrong.append(entry.name()).append(' ');
				}
			}
			return wrong.toString();
		});
		if (!misplaced.isEmpty()) {
			throw new AssertionError("blocs rattachés à la mauvaise grille : " + misplaced);
		}
		List<Map.Entry<String, Integer>> legend = context.computeOnClient(minecraft -> screen(minecraft).legendGrids());
		if (legend.size() != 3 || legend.getFirst().getValue() != GridSlots.ROOT || legend.get(1).getValue() != 1 || legend.get(2).getValue() != 2) {
			throw new AssertionError("légende : la base puis les vaisseaux par couleur attendus : " + legend);
		}
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_01_base");

		// Filtre par la légende : seule Navette, puis toutes.
		clickLegend(context, navette);
		int filtered = context.computeOnClient(minecraft -> screen(minecraft).gridFilter());
		if (filtered != navette) {
			throw new AssertionError("clic sur la légende : filtre " + filtered + " (attendu " + navette + ")");
		}
		hover(context, 0, 0);
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_02_filtre");
		// Infobulle de la légende (nom, blocs listés, effet du clic).
		int[] chip = context.computeOnClient(minecraft -> screen(minecraft).legendChipCenter(cargo));
		hover(context, chip[0], chip[1]);
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_02b_infobulle");
		clickLegend(context, navette);
		if (context.computeOnClient(minecraft -> screen(minecraft).gridFilter()) != -1) {
			throw new AssertionError("second clic : le filtre devrait être levé");
		}

		// En direct : Cargo se déverrouille (clic sur son connecteur), puis se reverrouille.
		server.runOnServer(s -> DockingService.get(s.overworld()).requestToggle(ship(s, ids[1]).gridContext(), CARGO_CONNECTOR, player(s)));
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().members().size() == 2, 100);
		TerminalHeader alone = header(context, containerId);
		if (slotOf(alone, "S:Navette") != navette || slotOf(alone, "S:Cargo") != -1) {
			throw new AssertionError("Cargo parti : Navette devrait garder sa couleur : " + alone.members() + " " + alone.slots());
		}
		server.runOnServer(s -> lock(s, ids, false, true));
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().members().size() == 3, 100);
		TerminalHeader back = header(context, containerId);
		if (slotOf(back, "S:Navette") != navette || slotOf(back, "S:Cargo") != cargo) {
			throw new AssertionError("Cargo revenu : couleurs d'avant attendues : " + back.members() + " " + back.slots());
		}
		// Deuxième ligne (tri par nom : « Batterie cargo ») choisie : nom ombré sur le fond ambre, grille en couleur au détail.
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 400) / 2, (minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		click(context, origin[0] + 40, origin[1] + 49 + 11 + 5);
		hover(context, 0, 0);
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_03_reconnecte");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Terminal ouvert sur la batterie de Navette (même chemin que la touche K visant un bloc du vaisseau). */
	private static void fromShip(ClientGameTestContext context, TestServerContext server, int[] ids) {
		server.runCommand("tp @a 3.5 -60 -1.0 180 30");
		context.waitTicks(5);
		boolean opened = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			RateLimits.forget(player);
			return TerminalService.open(player, new ToolTarget.Ship(ids[0], 0.0, NAVETTE_BATTERY, Direction.UP, new Vec3(0.5, 1.0, 0.5)));
		});
		if (!opened) {
			throw new AssertionError("terminal de Navette non ouvert");
		}
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().members().size() == 3 && ClientTerminal.view(containerId).size() >= 10,
			100);
		TerminalHeader header = header(context, containerId);
		SpaceCraft.LOGGER.info("[TerminalGridsTest] depuis Navette : {} emplacements {}", header.members(), header.slots());
		if (!header.members().getFirst().equals("S:Navette") || header.slot(0) != GridSlots.ROOT) {
			throw new AssertionError("Navette blanche attendue : " + header.members() + " " + header.slots());
		}
		int base = -1;
		for (int member = 0; member < header.members().size(); member++) {
			if (header.members().get(member).startsWith("W#")) {
				base = header.slot(member);
			}
		}
		if (base != 1 || slotOf(header, "S:Cargo") != 2) {
			throw new AssertionError("base orange puis Cargo bleu attendus : " + header.members() + " " + header.slots());
		}
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_04_vaisseau");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	/** Blocs d'autrui (2.B6) : la lampe de la base posée par un étranger est signalée au terminal ouvert sur la batterie du joueur. */
	private static void foreignBlocks(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(s -> {
			ShipSettings.shipProtection = ShipSettings.Protection.ON;
			if (!(s.overworld().getBlockEntity(LIGHT) instanceof SEBlockEntity lamp)) {
				throw new AssertionError("lampe de la base absente");
			}
			lamp.setPlacer(INTRUDER, "Intrus");
			if (!(s.overworld().getBlockEntity(BATTERY) instanceof SEBlockEntity battery)) {
				throw new AssertionError("batterie de la base absente");
			}
			battery.setPlacer(player(s).getUUID(), player(s).getScoreboardName());
			RateLimits.forget(player(s));
		});
		server.runCommand("tp @a 0.5 -60 0.5 180 20");
		context.waitTicks(5);
		context.getInput().lookAt(BATTERY);
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).header().foreign() == 1, 100);
		TerminalHeader header = header(context, containerId);
		SpaceCraft.LOGGER.info("[TerminalGridsTest] blocs d'autrui : {} {}", header.foreign(), header.foreignBlocks());
		if (header.foreignBlocks().size() != 1 || !header.foreignBlocks().getFirst().pos().equals(LIGHT)
			|| !header.foreignBlocks().getFirst().owner().equals("Intrus")) {
			throw new AssertionError("lampe d'Intrus attendue au détail : " + header.foreignBlocks());
		}
		hover(context, 0, 0);
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_05_autrui");
		int[] center = context.computeOnClient(minecraft -> screen(minecraft).foreignCenter());
		if (center == null) {
			throw new AssertionError("signalement des blocs d'autrui absent de l'écran");
		}
		hover(context, center[0], center[1]);
		context.waitTicks(3);
		Shots.take(context, "terminal_grilles_05b_autrui_infobulle");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}
}
