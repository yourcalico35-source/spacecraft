package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.screen.TransmitterScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.registry.ModBlocks;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/**
 * Écran des émetteurs GPS piloté comme un joueur (retour de jeu : nom, portée, marche/arrêt et « Appliquer » sans effet) :
 * balise puis antenne posées dans le monde, écran ouvert par un vrai clic droit, puis clics de souris sur la saisie du nom,
 * « + », « Arrêter » et « Appliquer » ; chaque réglage est relu côté serveur.
 */
public class TransmitterClientGameTest implements FabricClientGameTest {
	/** Géométrie de {@code TransmitterScreen} (repère du panneau). */
	private static final int WIDTH = 176;
	private static final int HEIGHT = 112;

	private BlockPos feet;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			context.waitTicks(20);
			feet = server.computeOnServer(minecraftServer -> player(minecraftServer).blockPosition());
			check(context, server, ModBlocks.BEACON, feet.offset(0, 0, 3), "Phare Nord");
			check(context, server, ModBlocks.ANTENNA, feet.offset(3, 0, 0), "Relais Est");
		}
	}

	private void check(ClientGameTestContext context, TestServerContext server, Block block, BlockPos pos, String newName) {
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
			level.setBlockAndUpdate(pos, block.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			BlockPos battery = pos.offset(0, 0, pos.getZ() == feet.getZ() ? 1 : -1).offset(pos.getX() == feet.getX() ? 1 : 0, 0, 0);
			level.setBlockAndUpdate(battery, ModBlocks.ADVANCED_BATTERY.defaultBlockState());
			BatteryBlockEntity cell = TestBatteries.at(level, battery);
			cell.setStored(cell.capacity());
		});
		context.waitTicks(10);
		// Vrai clic droit sur le bloc (chemin du joueur), pas d'ouverture forcée côté serveur.
		context.getInput().lookAt(pos);
		context.waitTicks(2);
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
		context.waitForScreen(TransmitterScreen.class);
		context.waitTicks(5);
		String before = state(server, pos);
		int range = server.computeOnServer(minecraftServer -> transmitter(minecraftServer, pos).range());
		// Portée attendue après « + » : + 50 m, bornée au type (l'antenne est bridée à 2 km, sa portée par défaut).
		int expectedPlus = server.computeOnServer(minecraftServer -> transmitter(minecraftServer, pos).kind().clampRange(range + 50));

		// « + » : portée + 50 m.
		click(context, 154 + 7, 60 + 6);
		context.waitTicks(10);
		int afterPlus = server.computeOnServer(minecraftServer -> transmitter(minecraftServer, pos).range());
		// « Arrêter » : marche/arrêt.
		click(context, 8 + 39, 90 + 7);
		context.waitTicks(10);
		boolean enabledAfterToggle = server.computeOnServer(minecraftServer -> transmitter(minecraftServer, pos).isEnabled());
		// Nom : clic dans la saisie, tout effacer, taper, puis « Appliquer » à la souris.
		click(context, 60, 41 + 6);
		context.getInput().holdControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_A);
		context.getInput().releaseControl();
		context.getInput().pressKey(GLFW.GLFW_KEY_BACKSPACE);
		context.getInput().typeChars(newName);
		context.waitTicks(2);
		click(context, WIDTH - 8 - 39, 90 + 7);
		context.waitTicks(10);
		Shots.take(context, "transmitter_click_" + block.getDescriptionId().replace("block.spacecraft.", ""));
		String after = state(server, pos);
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Émetteur] %s : avant %s ; portée %d → %d ; marche après bascule %b ; après %s",
			block.getDescriptionId(), before, range, afterPlus, enabledAfterToggle, after));
		StringBuilder errors = new StringBuilder();
		if (afterPlus != expectedPlus) {
			errors.append("« + » sans effet (").append(range).append(" → ").append(afterPlus).append(") ; ");
		}
		if (enabledAfterToggle) {
			errors.append("« Arrêter » sans effet ; ");
		}
		String name = server.computeOnServer(minecraftServer -> transmitter(minecraftServer, pos).name());
		if (!name.equals(newName)) {
			errors.append("nom non appliqué (« ").append(name).append(" ») ; ");
		}
		if (!errors.isEmpty()) {
			throw new AssertionError(block.getDescriptionId() + " : " + errors);
		}
	}

	private static String state(TestServerContext server, BlockPos pos) {
		return server.computeOnServer(minecraftServer -> {
			TransmitterBlockEntity transmitter = transmitter(minecraftServer, pos);
			return "nom « " + transmitter.name() + " », portée " + transmitter.range() + ", marche " + transmitter.isEnabled() + ", actif "
				+ transmitter.isActive();
		});
	}

	private static TransmitterBlockEntity transmitter(MinecraftServer server, BlockPos pos) {
		return (TransmitterBlockEntity) server.overworld().getBlockEntity(pos);
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	/** Clic gauche au point (x, y) du panneau de l'écran (centré, comme {@code AbstractContainerScreen}). */
	private static void click(ClientGameTestContext context, double panelX, double panelY) {
		double[] window = context.computeOnClient(minecraft -> {
			double left = (minecraft.getWindow().getGuiScaledWidth() - WIDTH) / 2;
			double top = (minecraft.getWindow().getGuiScaledHeight() - HEIGHT) / 2;
			return new double[] {(left + panelX) * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
				(top + panelY) * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()};
		});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}
}
