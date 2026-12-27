package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipSettings;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Faces inclinées ou en retrait des blocs d'une case en relief, en plein jour (captures {@code relief_lumiere_*}) : éclairage lissé
 * coupé puis activé, dans le monde puis à bord. Une telle face est éclairée par la case du bloc lui-même : elle doit rester aussi claire
 * que ses voisines, comme celles du kit de survie, posé à gauche comme témoin. Les trois derniers blocs (petit conteneur, jonction, tête
 * de piston) n'ont que des faces en retrait. À relancer avec Sodium ({@code -PwithCompatMods=sodium}).
 */
public class ReliefLightClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos ORIGIN = new BlockPos(0, GROUND + 2, 16);
	private static final List<Block> BLOCKS = List.of(ModBlocks.GRAVITY_GENERATOR, ModBlocks.GYROSCOPE, ModBlocks.CONNECTOR, ModBlocks.GATLING_GUN,
		ModBlocks.TIMER_BLOCK, ModBlocks.SENSOR, ModBlocks.PROJECTOR, ModBlocks.SMALL_CARGO_CONTAINER, ModBlocks.CONVEYOR_JUNCTION,
		ModBlocks.PISTON_HEAD);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		boolean smooth = context.computeOnClient(minecraft -> minecraft.options.ambientOcclusion().get());
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			look(server, Vec3.atCenterOf(ORIGIN).add(5.0, 6.0, -8.0), Vec3.atCenterOf(ORIGIN).add(5.0, 0.0, 0.0));
			context.waitTicks(20);
			int width = 2 * BLOCKS.size();
			server.runCommand("fill " + pos(ORIGIN.offset(-1, -1, 0)) + " " + pos(ORIGIN.offset(width + 1, -1, 0)) + " spacecraft:light_armor_block");
			for (int i = 0; i < BLOCKS.size(); i++) {
				BlockState state = ReliefGalleryClientGameTest.facing(BLOCKS.get(i), Direction.NORTH, 0);
				BlockPos at = ORIGIN.offset(width - 2 - 2 * i, 0, 0);
				server.runOnServer(s -> s.overworld().setBlock(at, state, Block.UPDATE_ALL));
			}
			BlockPos witness = ORIGIN.offset(width, 0, 0);
			server.runOnServer(s -> s.overworld().setBlock(witness, ((FootprintEntityBlock) ModBlocks.SURVIVAL_KIT).mainState(ShapeOrientation.NORTH_UP),
				Block.UPDATE_ALL));
			context.waitTicks(20);
			for (int x = 0; x <= width; x += 2) {
				BlockPos at = ORIGIN.offset(x, 0, 0);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ReliefLight] %s : ciel %d dans la case, %d au-dessus",
					context.computeOnClient(minecraft -> minecraft.level.getBlockState(at).getBlock().getName().getString()),
					context.computeOnClient(minecraft -> minecraft.level.getBrightness(LightLayer.SKY, at)),
					context.computeOnClient(minecraft -> minecraft.level.getBrightness(LightLayer.SKY, at.above()))));
			}
			series(context, world, server, "monde");
			server.runCommand("spacecraft ship assemble " + pos(ORIGIN.below()));
			context.waitTicks(20);
			series(context, world, server, "bord");
		} finally {
			Shots.steadyBlockLight = false;
			ShipSettings.gravityEnabled = gravity;
			smoothLighting(context, smooth);
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void smoothLighting(ClientGameTestContext context, boolean smooth) {
		// Le réglage relance lui-même le maillage de tout le monde.
		context.runOnClient(minecraft -> minecraft.options.ambientOcclusion().set(smooth));
		context.waitTicks(20);
	}

	/** La rangée en trois images, de gauche à droite, éclairage lissé coupé puis activé. */
	private static void series(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, String place) {
		for (boolean smooth : new boolean[] {false, true}) {
			smoothLighting(context, smooth);
			for (int third = 0; third < 3; third++) {
				Vec3 center = Vec3.atLowerCornerOf(ORIGIN).add(2 * BLOCKS.size() - 2.5 - 7.5 * third, 0.5, 0.5);
				look(server, center.add(0.8, 1.7, -3.4), center);
				shot(context, world, "relief_lumiere_" + place + (smooth ? "_lisse_" : "_plat_") + (char) ('a' + third));
			}
		}
	}
}
