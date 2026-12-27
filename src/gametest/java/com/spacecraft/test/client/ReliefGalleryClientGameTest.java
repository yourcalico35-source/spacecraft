package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.ProjectorBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.content.block.logic.EventControllerBlock;
import com.spacecraft.content.block.logic.InteriorLightBlock;
import com.spacecraft.content.block.logic.ProgrammableBlock;
import com.spacecraft.content.block.logic.SensorBlock;
import com.spacecraft.content.block.logic.TimerBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.Vec3;

/**
 * Galerie des 24 blocs d'une case en relief qui gardent leurs propriétés d'orientation, et de l'assembleur (captures
 * {@code relief_NN_*} dans build/run/clientGameTest/screenshots). D'abord les modèles cuits : tous les états ont des quads et aucune
 * texture manquante. Puis, monde figé ({@code /tick freeze} : aucun bloc ne change d'état) : les blocs de face et de dos, les états
 * visibles côte à côte, les paliers, les poses au sol, au mur (roulis 0 et 1) et au plafond, les tubes contre leurs faces, les états
 * allumés de nuit, les objets en main et dans l'inventaire.
 */
public class ReliefGalleryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Rangées, le long de z (les blocs regardent le nord, la caméra le sud). */
	private static final int ROW_STEP = 16;
	private static final List<Block> BLOCKS = List.of(ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.CONVEYOR_JUNCTION, ModBlocks.CONNECTOR,
		ModBlocks.MERGE_BLOCK, ModBlocks.AIR_VENT, ModBlocks.GYROSCOPE, ModBlocks.GRAVITY_GENERATOR, ModBlocks.INTERIOR_LIGHT,
		ModBlocks.GATLING_GUN, ModBlocks.MAGNETIC_PLATE, ModBlocks.ROTOR, ModBlocks.ROTOR_HEAD, ModBlocks.HINGE, ModBlocks.HINGE_HEAD,
		ModBlocks.PISTON_HEAD, ModBlocks.WHEEL_SUSPENSION_1X1, ModBlocks.WHEEL_SUSPENSION_2X2, ModBlocks.WHEEL_SUSPENSION_3X3,
		ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.TIMER_BLOCK, ModBlocks.SENSOR, ModBlocks.EVENT_CONTROLLER, ModBlocks.BUTTON_PANEL,
		ModBlocks.PROJECTOR);
	/** Blocs montrés au sol, au mur et au plafond : un avant et un haut bien visibles. */
	private static final List<Block> MOUNTED = List.of(ModBlocks.CONNECTOR, ModBlocks.GRAVITY_GENERATOR, ModBlocks.BUTTON_PANEL,
		ModBlocks.PROGRAMMABLE_BLOCK, ModBlocks.PROJECTOR, ModBlocks.MAGNETIC_PLATE, ModBlocks.HINGE, ModBlocks.GATLING_GUN);
	private static final List<Block> IN_HAND = List.of(ModBlocks.CONNECTOR, ModBlocks.GRAVITY_GENERATOR, ModBlocks.WHEEL_SUSPENSION_3X3,
		ModBlocks.CONVEYOR_TUBE, ModBlocks.SLIDING_DOOR, ModBlocks.HANGAR_SHUTTER);

	/** Exemplaire posé et l'état qu'il doit montrer. */
	private record Shown(BlockPos pos, BlockState state) {
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(ReliefGalleryClientGameTest::modelsAreComplete);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("tick freeze");
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			for (int i = 0; i < BLOCKS.size(); i += 6) {
				family(context, world, server, BLOCKS.subList(i, i + 6), i / 6, new BlockPos(0, GROUND, ROW_STEP * (i / 6 + 1)));
			}
			List<Shown> lit = states(context, world, server, new BlockPos(40, GROUND, ROW_STEP));
			mounted(context, world, server, new BlockPos(-40, GROUND, ROW_STEP));
			tubes(context, world, server, new BlockPos(-40, GROUND, 3 * ROW_STEP));
			night(context, world, server, lit);
			items(context, world, server);
		} finally {
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Tous les états des 24 blocs et de l'assembleur : des quads, aucune texture manquante. */
	private static void modelsAreComplete(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		List<Block> blocks = new ArrayList<>(BLOCKS);
		blocks.add(ModBlocks.ASSEMBLER);
		int states = 0;
		for (Block block : blocks) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				List<BakedQuad> quads = ProvisionalModels.quads(models.get(state));
				ThrusterGallery.check(!quads.isEmpty(), state + " : modèle vide");
				for (BakedQuad quad : quads) {
					ThrusterGallery.check(!quad.materialInfo().sprite().contents().name().getPath().contains("missingno"), state + " : texture manquante");
				}
				states++;
			}
		}
		SpaceCraft.LOGGER.info("[Relief] modèles cuits : {} états de {} blocs, aucune texture manquante", states, blocks.size());
	}

	/** Bloc à l'avant et au roulis donnés, s'il porte ces propriétés. */
	static BlockState facing(Block block, Direction front, int roll) {
		BlockState state = block.defaultBlockState();
		if (state.hasProperty(SEBlock.FACING)) {
			state = state.setValue(SEBlock.FACING, front);
		}
		return state.hasProperty(SEBlock.ROLL) ? state.setValue(SEBlock.ROLL, roll) : state;
	}

	private static void place(TestServerContext server, BlockPos pos, BlockState state) {
		server.runOnServer(s -> s.overworld().setBlock(pos, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE));
	}

	/** Approche le joueur d'une scène : ses chunks sont chargés avant la pose. */
	private static void approach(ClientGameTestContext context, TestServerContext server, BlockPos origin) {
		look(server, Vec3.atCenterOf(origin).add(5.0, 6.0, -8.0), Vec3.atCenterOf(origin).add(5.0, 0.0, 0.0));
		context.waitTicks(20);
	}

	/** Six blocs de face (trois par image) et de dos, puis leurs paliers partiel, endommagé et squelette, de haut en bas. */
	private static void family(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, List<Block> blocks, int index,
		BlockPos origin) {
		approach(context, server, origin);
		BuildStage[] stages = {BuildStage.FRAME, BuildStage.DAMAGED, BuildStage.PARTIAL};
		for (int i = 0; i < blocks.size(); i++) {
			// La caméra regarde le sud : le premier bloc, à l'est, est à gauche de l'image.
			BlockPos at = origin.offset(2 * (blocks.size() - 1 - i), 0, 0);
			BlockState state = facing(blocks.get(i), Direction.NORTH, 0);
			place(server, at, state);
			for (int stage = 0; stage < stages.length; stage++) {
				place(server, at.offset(14, 2 * stage, 0), state.setValue(BuildStage.PROPERTY, stages[stage]));
			}
		}
		String prefix = "relief_0" + (index + 1);
		Vec3 left = Vec3.atLowerCornerOf(origin).add(8.5, 0.5, 0.5);
		Vec3 right = Vec3.atLowerCornerOf(origin).add(2.5, 0.5, 0.5);
		look(server, left.add(1.4, 1.5, -3.1), left);
		shot(context, world, prefix + "a_face");
		look(server, right.add(1.4, 1.5, -3.1), right);
		shot(context, world, prefix + "b_face");
		look(server, left.add(-1.4, 1.5, 3.1), left);
		shot(context, world, prefix + "c_dos");
		look(server, right.add(-1.4, 1.5, 3.1), right);
		shot(context, world, prefix + "d_dos");
		Vec3 stagesCenter = Vec3.atLowerCornerOf(origin).add(19.5, 2.5, 0.5);
		look(server, stagesCenter.add(1.0, 0.8, -5.4), stagesCenter);
		shot(context, world, prefix + "e_paliers");
	}

	private static <T extends Comparable<T>> void values(List<BlockState> out, Block block, Property<T> property) {
		for (T value : property.getPossibleValues().stream().sorted(java.util.Comparator.comparing(value ->
			!value.equals(block.defaultBlockState().getValue(property)))).toList()) {
			out.add(facing(block, Direction.NORTH, 0).setValue(property, value));
		}
	}

	/**
	 * Capture d'états visibles : reposés côté client juste avant (le service des connecteurs, que {@code /tick freeze} n'arrête pas,
	 * remet le sien à « non relié » sur le serveur), puis relus après la capture.
	 */
	private static void statesShot(ClientGameTestContext context, TestSingleplayerContext world, List<Shown> shown, String name) {
		context.waitTicks(10);
		context.runOnClient(minecraft -> shown.forEach(entry -> minecraft.level.setBlock(entry.pos(), entry.state(),
			Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_IMMEDIATE)));
		shot(context, world, name);
		context.runOnClient(minecraft -> shown.forEach(entry -> ThrusterGallery.check(minecraft.level.getBlockState(entry.pos()) == entry.state(),
			name + " : " + minecraft.level.getBlockState(entry.pos()) + " montré au lieu de " + entry.state())));
	}

	/** États visibles côte à côte, le repos à gauche ; renvoie les exemplaires posés. */
	private static List<Shown> states(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos origin) {
		List<List<BlockState>> rows = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			rows.add(new ArrayList<>());
		}
		values(rows.get(0), ModBlocks.CONNECTOR, ConnectorBlock.LINK);
		values(rows.get(0), ModBlocks.MERGE_BLOCK, MergeBlock.MERGE);
		values(rows.get(1), ModBlocks.INTERIOR_LIGHT, InteriorLightBlock.LIT);
		values(rows.get(1), ModBlocks.PROGRAMMABLE_BLOCK, ProgrammableBlock.RUNNING);
		values(rows.get(2), ModBlocks.TIMER_BLOCK, TimerBlock.RUNNING);
		values(rows.get(2), ModBlocks.SENSOR, SensorBlock.ACTIVE);
		values(rows.get(3), ModBlocks.EVENT_CONTROLLER, EventControllerBlock.ACTIVE);
		values(rows.get(3), ModBlocks.PROJECTOR, ProjectorBlock.ACTIVE);
		BlockState panel = facing(ModBlocks.BUTTON_PANEL, Direction.NORTH, 0);
		rows.get(4).add(panel);
		for (int button : ButtonPanelBlock.BUTTON.getPossibleValues()) {
			rows.get(4).add(panel.setValue(ButtonPanelBlock.PRESSED, true).setValue(ButtonPanelBlock.BUTTON, button));
		}
		List<Shown> placed = new ArrayList<>();
		for (int row = 0; row < rows.size(); row++) {
			List<BlockState> states = rows.get(row);
			List<Shown> shown = new ArrayList<>();
			BlockPos start = origin.offset(0, 0, 10 * row);
			approach(context, server, start);
			for (int i = 0; i < states.size(); i++) {
				BlockPos at = start.offset(states.size() - 1 - i, 0, 0);
				place(server, at, states.get(i));
				shown.add(new Shown(at, states.get(i)));
			}
			placed.addAll(shown);
			Vec3 center = Vec3.atLowerCornerOf(start).add(states.size() / 2.0, 0.5, 0.5);
			look(server, center.add(0.5, 1.2, -2.9), center);
			statesShot(context, world, shown, "relief_05" + (char) ('a' + row) + "_etats");
		}
		return placed;
	}

	/**
	 * Chaque bloc posé sur le sol (avant vers le haut), au mur (avant vers le nord, roulis 0 puis roulis 1 au-dessus) et au plafond
	 * (avant vers le bas), dans une niche d'armure ; vu de haut puis de bas. À côté, l'assembleur de face et de dos.
	 */
	private static void mounted(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos origin) {
		approach(context, server, origin);
		int width = 2 * MOUNTED.size();
		server.runCommand("fill " + pos(origin.offset(-1, -1, -2)) + " " + pos(origin.offset(width, -1, 1)) + " spacecraft:light_armor_block");
		server.runCommand("fill " + pos(origin.offset(-1, 0, 1)) + " " + pos(origin.offset(width, 5, 1)) + " spacecraft:light_armor_block");
		server.runCommand("fill " + pos(origin.offset(-1, 5, -2)) + " " + pos(origin.offset(width, 5, 0)) + " spacecraft:light_armor_block");
		for (int i = 0; i < MOUNTED.size(); i++) {
			BlockPos column = origin.offset(width - 2 - 2 * i, 0, 0);
			place(server, column.offset(0, 0, -1), facing(MOUNTED.get(i), Direction.UP, 0));
			place(server, column.offset(0, 1, 0), facing(MOUNTED.get(i), Direction.NORTH, 0));
			place(server, column.offset(0, 3, 0), facing(MOUNTED.get(i), Direction.NORTH, 1));
			place(server, column.offset(0, 4, -1), facing(MOUNTED.get(i), Direction.DOWN, 0));
		}
		for (int half = 0; half < 2; half++) {
			Vec3 center = Vec3.atLowerCornerOf(origin).add(half == 0 ? width - 3.5 : 4.5, 2.5, 0.0);
			look(server, center.add(0.0, 1.6, -5.2), center.add(0.0, -0.9, 0.0));
			shot(context, world, "relief_06" + (half == 0 ? "a" : "c") + "_poses_haut");
			look(server, center.add(0.0, -1.6, -5.2), center.add(0.0, 0.9, 0.0));
			shot(context, world, "relief_06" + (half == 0 ? "b" : "d") + "_poses_bas");
		}
		BlockPos assembler = origin.offset(24, 0, 0);
		server.runOnServer(s -> s.overworld().setBlock(assembler, ((FootprintEntityBlock) ModBlocks.ASSEMBLER).mainState(ShapeOrientation.NORTH_UP),
			Block.UPDATE_ALL));
		Vec3 center = Vec3.atLowerCornerOf(assembler).add(0.5, 0.5, 0.5);
		look(server, center.add(1.8, 1.3, -2.2), center);
		shot(context, world, "relief_06e_assembleur");
		look(server, center.add(-1.8, 1.3, 2.2), center);
		shot(context, world, "relief_06f_assembleur");
	}

	/** Tubes de convoyeur contre les flancs, le dos et le dessus : les faces des voisins restent dessinées, les bras se raccordent. */
	private static void tubes(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos origin) {
		approach(context, server, origin);
		List<Block> blocks = List.of(ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.CONVEYOR_JUNCTION, ModBlocks.AIR_VENT, ModBlocks.CONNECTOR);
		for (int i = 0; i < blocks.size(); i++) {
			BlockPos at = origin.offset(2 * (blocks.size() - 1 - i), 0, 0);
			place(server, at, facing(blocks.get(i), Direction.NORTH, 0));
		}
		for (int x = -1; x <= 2 * blocks.size() - 1; x += 2) {
			server.runCommand("setblock " + pos(origin.offset(x, 0, 0)) + " spacecraft:conveyor_tube");
		}
		for (int i = 0; i < blocks.size(); i++) {
			server.runCommand("setblock " + pos(origin.offset(2 * i, 1, 0)) + " spacecraft:conveyor_tube");
			server.runCommand("setblock " + pos(origin.offset(2 * i, 0, 1)) + " spacecraft:conveyor_tube");
		}
		Vec3 center = Vec3.atLowerCornerOf(origin).add(3.5, 0.6, 0.5);
		look(server, center.add(1.6, 2.0, -3.8), center);
		shot(context, world, "relief_07a_tubes");
		look(server, center.add(-1.6, 2.0, 3.8), center);
		shot(context, world, "relief_07b_tubes");
	}

	/** Les états visibles, de nuit : ce qui est allumé reste vif. */
	private static void night(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, List<Shown> placed) {
		server.runCommand("time set midnight");
		context.waitTicks(10);
		int row = 0;
		for (int from = 0; from < placed.size(); row++) {
			int to = from;
			while (to < placed.size() && placed.get(to).pos().getZ() == placed.get(from).pos().getZ()) {
				to++;
			}
			Vec3 center = Vec3.atLowerCornerOf(placed.get(to - 1).pos()).add((to - from) / 2.0, 0.5, 0.5);
			look(server, center.add(0.5, 1.2, -2.9), center);
			context.waitTicks(10);
			statesShot(context, world, placed.subList(from, to), "relief_08" + (char) ('a' + row) + "_nuit");
			from = to;
		}
		server.runCommand("time set noon");
	}

	/** Objets en main (première personne), puis toutes les vignettes dans l'inventaire de survie. */
	private static void items(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			for (int i = 0; i < IN_HAND.size(); i++) {
				player.getInventory().setItem(i, new ItemStack(IN_HAND.get(i)));
			}
			int slot = 9;
			for (Block block : BLOCKS) {
				ItemStack stack = new ItemStack(block);
				if (!stack.isEmpty()) {
					player.getInventory().setItem(slot++, stack);
				}
			}
			player.getInventory().setItem(slot, new ItemStack(ModBlocks.ASSEMBLER));
		});
		Vec3 eye = Vec3.atLowerCornerOf(new BlockPos(0, GROUND, 0)).add(4.5, 1.62, -8.0);
		look(server, eye, eye.add(0.0, -0.6, 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(40);
		for (int i = 0; i < IN_HAND.size(); i++) {
			int slot = i;
			context.runOnClient(minecraft -> {
				minecraft.player.getInventory().setSelectedSlot(slot);
				minecraft.gui.hud.getChat().clearMessages(false);
				minecraft.gui.toastManager().clear();
			});
			context.waitTicks(12);
			shot(context, world, "relief_09" + (char) ('a' + i) + "_en_main");
		}
		context.runOnClient(minecraft -> {
			minecraft.gui.toastManager().clear();
			minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
		});
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "relief_10_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
	}
}
