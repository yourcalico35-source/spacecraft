package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.logic.ButtonPanelBlockEntity;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Face et roulis à l'écran (FACING_ROLL_DESIGN) ; captures dans build/run/clientGameTest/screenshots, préfixe {@code roll_} :
 * <ul>
 *   <li>capteur, panneau de boutons, petit conteneur, tourelle Gatling et charnière, face vers le haut (vus de dessus, le nord en
 *       haut de l'image : colonnes de gauche à droite, roulis 0 à 3 ; rangées du haut vers le bas dans cet ordre) puis face au nord
 *       (vus de face depuis le nord : l'est est à gauche, colonnes de gauche à droite, roulis 3 à 0 ; rangées du bas vers le haut) ;
 *       l'état lu par le client porte bien le roulis posé ;</li>
 *   <li>panneau mural au roulis 1 : clic droit réel sur ses 4 boutons, visés d'après le modèle cuit que le jeu affiche
 *       ({@link ButtonPanelClientGameTest#press}) : chaque bouton ne lance que sa liste.</li>
 * </ul>
 */
public class FacingRollClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Blocs montrés, une rangée chacun (du nord au sud de l'image vue de dessus, de bas en haut du mur). */
	private static final List<String> BLOCKS = List.of("sensor", "button_panel", "small_cargo_container", "gatling_turret", "hinge");
	/** Face vers le haut : rangées vers le sud depuis {@code z = -11}, colonnes {@code x = 0, 2, 4, 6} (roulis 0 à 3). */
	private static final int UP_X = 0;
	private static final int UP_Z = -11;
	/** Face au nord : mur en {@code z = 8}, colonnes {@code x = 20, 22, 24, 26}, rangées vers le haut. */
	private static final int NORTH_X = 20;
	private static final int NORTH_Z = 8;
	/** Panneau mural au roulis 1 (face au sud, au-dessus de sa batterie) et ses quatre lampes. */
	private static final BlockPos BATTERY = new BlockPos(-12, FLOOR_Y, -3);
	private static final BlockPos PANEL = BATTERY.above();
	private static final List<BlockPos> LAMPS = List.of(BATTERY.west(), BATTERY.east(), BATTERY.north(), BATTERY.north().west());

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

			List<BlockPos> placed = new ArrayList<>();
			for (int row = 0; row < BLOCKS.size(); row++) {
				for (int roll = 0; roll < 4; roll++) {
					BlockPos up = new BlockPos(UP_X + 2 * roll, FLOOR_Y, UP_Z + 2 * row);
					BlockPos north = new BlockPos(NORTH_X + 2 * roll, FLOOR_Y + 1 + 2 * row, NORTH_Z);
					server.runCommand("setblock " + ButtonPanelClientGameTest.pos(up) + " spacecraft:" + BLOCKS.get(row) + "[facing=up,roll=" + roll + "]");
					server.runCommand("setblock " + ButtonPanelClientGameTest.pos(north) + " spacecraft:" + BLOCKS.get(row) + "[facing=north,roll=" + roll
						+ "]");
					placed.add(up);
					placed.add(north);
				}
			}
			context.waitTicks(5);
			checkClientStates(context, placed);

			// Interface masquée (F1) pour les vues d'ensemble.
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			// Face vers le haut, vue de dessus (regard vertical, tourné vers le nord : le nord en haut de l'image).
			view(context, server, world, UP_X + 3.5, FLOOR_Y + 8, UP_Z + 4.5, 180, 90, "roll_01_face_haut");
			// Plus près : capteur et panneau (rangées 0 et 1).
			view(context, server, world, UP_X + 3.5, FLOOR_Y + 4, UP_Z + 1.5, 180, 90, "roll_02_face_haut_capteur_panneau");
			// Face au nord, vue de face (le joueur au nord du mur, regard vers le sud).
			view(context, server, world, NORTH_X + 3.5, FLOOR_Y + 4, NORTH_Z - 10.5, 0, 0, "roll_03_face_nord");
			view(context, server, world, NORTH_X + 3.5, FLOOR_Y + 1, NORTH_Z - 5.5, 0, 0, "roll_04_face_nord_capteur_panneau");

			// Interface affichée pour les appuis (« Bouton N » sous le réticule).
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			pressRolledPanel(context, server, world);
		}
	}

	/** Joueur en vol (pieds en {@code (x, y, z)}), regard {@code (yaw, pitch)}, puis capture {@code shot}. */
	private static void view(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, double x, int y, double z,
		int yaw, int pitch, String shot) {
		server.runOnServer(minecraftServer -> minecraftServer.getPlayerList().getPlayers().forEach(player -> {
			player.getAbilities().flying = true;
			player.onUpdateAbilities();
		}));
		server.runCommand(String.format(Locale.ROOT, "tp @a %.1f %d %.1f %d %d", x, y, z, yaw, pitch));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		Shots.take(context, shot);
	}

	/** L'état de chaque bloc posé, vu du client : face et roulis de la commande. */
	private static void checkClientStates(ClientGameTestContext context, List<BlockPos> placed) {
		String problems = context.computeOnClient(minecraft -> {
			StringBuilder out = new StringBuilder();
			for (int index = 0; index < placed.size(); index++) {
				BlockPos pos = placed.get(index);
				BlockState state = minecraft.level.getBlockState(pos);
				Direction facing = index % 2 == 0 ? Direction.UP : Direction.NORTH;
				int roll = (index / 2) % 4;
				if (!(state.getBlock() instanceof FacingRollBlock) || state.getValue(SEBlock.FACING) != facing || state.getValue(SEBlock.ROLL) != roll) {
					out.append(pos.toShortString()).append(" : ").append(state).append(" ; ");
				}
			}
			return out.toString();
		});
		if (!problems.isEmpty()) {
			throw new AssertionError("états vus du client : " + problems);
		}
	}

	/** Panneau mural face au sud au roulis 1 : ses 4 boutons, visés d'après le modèle affiché, un par un. */
	private static void pressRolledPanel(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world) {
		server.runCommand("setblock " + ButtonPanelClientGameTest.pos(BATTERY) + " spacecraft:battery");
		for (BlockPos lamp : LAMPS) {
			server.runCommand("setblock " + ButtonPanelClientGameTest.pos(lamp) + " spacecraft:interior_light");
		}
		server.runCommand("setblock " + ButtonPanelClientGameTest.pos(PANEL) + " spacecraft:button_panel[facing=south,roll=1]");
		server.runCommand(String.format(Locale.ROOT, "tp @a %.1f %d %.1f 180 20", BATTERY.getX() + 0.5, FLOOR_Y, BATTERY.getZ() + 2.5));
		context.waitTicks(5);
		List<String> labels = List.of("Un", "", "", "Quatre");
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			BatteryBlockEntity battery = (BatteryBlockEntity) level.getBlockEntity(BATTERY);
			battery.setStored(battery.capacity());
			ButtonPanelClientGameTest.configure((ButtonPanelBlockEntity) level.getBlockEntity(PANEL), ButtonPanelClientGameTest.lampsOf(level, LAMPS),
				labels);
		});
		// Grille statique refaite (délai de reconstruction) et alimentée avant les appuis.
		context.waitTicks(15);
		world.getConnection().waitForChunksRender();
		ButtonPanelClientGameTest.Target panel = new ButtonPanelClientGameTest.Target(-1, PANEL, LAMPS, labels);
		String[] shots = {"roll_05_panneau_roulis1_bouton1", null, null, "roll_06_panneau_roulis1_bouton4"};
		for (int button = 0; button < ButtonPanelBlockEntity.BUTTONS; button++) {
			ButtonPanelClientGameTest.press(context, server, world, panel, button, shots[button]);
		}
		SpaceCraft.LOGGER.info("[FacingRollTest] panneau au roulis 1 : 4 boutons appuyés, chacun sa liste");
	}
}
