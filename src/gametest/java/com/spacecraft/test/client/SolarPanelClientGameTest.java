package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.power.SolarPanelBlock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Panneaux solaires orientables à l'écran (FACING_ROLL_DESIGN, annexe « Panneaux solaires ») ; captures dans
 * build/run/clientGameTest/screenshots, préfixe {@code solar_} :
 * <ul>
 *   <li>{@code solar_01}, vue de dessus depuis le sud : panneau posé sans propriété (l'état d'un ancien panneau) à gauche,
 *       {@code [orientation=north_up]} à droite ; panneau de base devant, avancé derrière : les deux colonnes doivent être
 *       identiques ;</li>
 *   <li>{@code solar_02} et {@code solar_03} : galerie, un panneau par face active (colonnes d'ouest en est : dessus, est, sud,
 *       bas, ouest, nord ; panneau de base au nord, avancé au sud), vue de dessus depuis le sud-est (cellules visibles : dessus, est,
 *       sud), puis de dessous depuis le nord-ouest (bas, ouest, nord) ;</li>
 *   <li>{@code solar_04} : panneau avancé face vers le haut aux quatre roulis (d'ouest en est : {@code north_up}, {@code east_up},
 *       {@code south_up}, {@code west_up}), vu de dessus, le nord en haut de l'image : les collecteurs dorés tournent d'un quart de
 *       tour à chaque fois.</li>
 * </ul>
 * L'état de chaque panneau, lu par le client, porte l'orientation posée.
 */
public class SolarPanelClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Paires ancien / {@code north_up} : colonnes {@code x = PAIR_X} et {@code PAIR_X + 2}, rangées {@code z = PAIR_Z} (avancé) et {@code + 2}. */
	private static final int PAIR_X = -14;
	private static final int PAIR_Z = -12;
	/** Galerie en l'air : colonnes {@code x = GALLERY_X + 2i}, rangées {@code z = GALLERY_Z} (base) et {@code + 2} (avancé). */
	private static final int GALLERY_X = 0;
	private static final int GALLERY_Y = FLOOR_Y + 9;
	private static final int GALLERY_Z = -14;
	private static final List<Direction> FACES = List.of(Direction.UP, Direction.EAST, Direction.SOUTH, Direction.DOWN, Direction.WEST, Direction.NORTH);
	/** Orientation représentative de chaque face active (comme {@code SolarOrientationGameTests#BY_FACE}). */
	private static final Map<Direction, ShapeOrientation> BY_FACE = Map.of(
		Direction.UP, ShapeOrientation.NORTH_UP,
		Direction.DOWN, ShapeOrientation.NORTH_DOWN,
		Direction.NORTH, ShapeOrientation.DOWN_NORTH,
		Direction.SOUTH, ShapeOrientation.UP_SOUTH,
		Direction.EAST, ShapeOrientation.DOWN_EAST,
		Direction.WEST, ShapeOrientation.DOWN_WEST);
	/** Roulis face vers le haut de l'avancé : colonnes {@code x = ROLL_X + 2k}, rangée {@code z = ROLL_Z}. */
	private static final int ROLL_X = 0;
	private static final int ROLL_Z = 6;
	private static final List<ShapeOrientation> ROLLS = List.of(ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.SOUTH_UP,
		ShapeOrientation.WEST_UP);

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

			// Position → identifiant et orientation attendus ; null : posé sans propriété (ancien état), attendu à l'état par défaut.
			Map<BlockPos, Expected> placed = new LinkedHashMap<>();
			List<String> panels = List.of("advanced_solar_panel", "solar_panel");
			for (int row = 0; row < panels.size(); row++) {
				String panel = panels.get(row);
				BlockPos old = new BlockPos(PAIR_X, FLOOR_Y, PAIR_Z + 2 * row);
				BlockPos current = old.east(2);
				server.runCommand("setblock " + ButtonPanelClientGameTest.pos(old) + " spacecraft:" + panel);
				server.runCommand("setblock " + ButtonPanelClientGameTest.pos(current) + " spacecraft:" + panel + "[orientation=north_up]");
				placed.put(old, new Expected(panel, null));
				placed.put(current, new Expected(panel, ShapeOrientation.NORTH_UP));
			}
			List<String> galleryRows = List.of("solar_panel", "advanced_solar_panel");
			for (int row = 0; row < galleryRows.size(); row++) {
				for (int column = 0; column < FACES.size(); column++) {
					BlockPos pos = new BlockPos(GALLERY_X + 2 * column, GALLERY_Y, GALLERY_Z + 2 * row);
					ShapeOrientation orientation = BY_FACE.get(FACES.get(column));
					server.runCommand("setblock " + ButtonPanelClientGameTest.pos(pos) + " spacecraft:" + galleryRows.get(row) + "[orientation="
						+ orientation.getSerializedName() + "]");
					placed.put(pos, new Expected(galleryRows.get(row), orientation));
				}
			}
			for (int k = 0; k < ROLLS.size(); k++) {
				BlockPos pos = new BlockPos(ROLL_X + 2 * k, FLOOR_Y, ROLL_Z);
				server.runCommand("setblock " + ButtonPanelClientGameTest.pos(pos) + " spacecraft:advanced_solar_panel[orientation="
					+ ROLLS.get(k).getSerializedName() + "]");
				placed.put(pos, new Expected("advanced_solar_panel", ROLLS.get(k)));
			}
			context.waitTicks(5);
			checkClientStates(context, placed);

			// Interface masquée (F1) pour les vues d'ensemble.
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			// Paires, vues de dessus depuis le sud (l'ouest à gauche de l'image).
			view(context, server, world, new double[] {PAIR_X + 1.5, FLOOR_Y + 0.5, PAIR_Z + 1.5}, new double[] {0.0, 4.5, 5.5}, "solar_01_ancien_et_north_up");
			double[] gallery = {GALLERY_X + 5.5, GALLERY_Y + 0.5, GALLERY_Z + 1.5};
			view(context, server, world, gallery, new double[] {7.0, 5.5, 7.0}, "solar_02_galerie_dessus_sud_est");
			view(context, server, world, gallery, new double[] {-7.0, -5.5, -7.0}, "solar_03_galerie_dessous_nord_ouest");
			// Roulis, vus de dessus (regard vertical, tourné vers le nord : le nord en haut de l'image).
			tp(context, server, world, ROLL_X + 3.5, FLOOR_Y + 3.5, ROLL_Z + 0.5, 180.0F, 90.0F, "solar_04_roulis_avance_dessus");
			SpaceCraft.LOGGER.info("[SolarPanelTest] {} panneaux vérifiés côté client, 4 captures", placed.size());
		}
	}

	/** Panneau attendu : identifiant, orientation posée (null : sans propriété, l'état par défaut). */
	private record Expected(String id, ShapeOrientation orientation) {
	}

	/**
	 * Œil placé en {@code target + offset}, regard vers {@code target} ; joueur en vol (pieds 1,62 sous l'œil), puis capture
	 * {@code shot}.
	 */
	private static void view(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, double[] target, double[] offset,
		String shot) {
		double length = Math.sqrt(offset[0] * offset[0] + offset[1] * offset[1] + offset[2] * offset[2]);
		// Regard = −offset : lacet atan2(−x, z), tangage asin(−y) (Minecraft : lacet 0 vers le sud, tangage positif vers le bas).
		float yaw = (float) Math.toDegrees(Math.atan2(offset[0], -offset[2]));
		float pitch = (float) Math.toDegrees(Math.asin(offset[1] / length));
		tp(context, server, world, target[0] + offset[0], target[1] + offset[1] - 1.62, target[2] + offset[2], yaw, pitch, shot);
	}

	private static void tp(ClientGameTestContext context, TestServerContext server, TestSingleplayerContext world, double x, double y, double z, float yaw,
		float pitch, String shot) {
		server.runOnServer(minecraftServer -> minecraftServer.getPlayerList().getPlayers().forEach(player -> {
			player.getAbilities().flying = true;
			player.onUpdateAbilities();
		}));
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		Shots.take(context, shot);
	}

	/** L'état de chaque panneau, vu du client : bloc et orientation de la commande ; un panneau posé sans propriété à l'état par défaut. */
	private static void checkClientStates(ClientGameTestContext context, Map<BlockPos, Expected> placed) {
		String problems = context.computeOnClient(minecraft -> {
			StringBuilder out = new StringBuilder();
			placed.forEach((pos, expected) -> {
				BlockState state = minecraft.level.getBlockState(pos);
				boolean ok = state.getBlock() instanceof SolarPanelBlock
					&& SpaceCraft.id(expected.id()).equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()))
					&& (expected.orientation() == null ? state == state.getBlock().defaultBlockState()
						&& SolarPanelBlock.orientation(state) == ShapeOrientation.NORTH_UP : SolarPanelBlock.orientation(state) == expected.orientation());
				if (!ok) {
					out.append(pos.toShortString()).append(" : ").append(state).append(" (attendu ").append(expected).append(") ; ");
				}
			});
			return out.toString();
		});
		if (!problems.isEmpty()) {
			throw new AssertionError("états vus du client : " + problems);
		}
	}
}
