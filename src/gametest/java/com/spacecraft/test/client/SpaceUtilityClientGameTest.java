package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.screen.GravityGeneratorScreen;
import com.spacecraft.client.screen.ReactorScreen;
import com.spacecraft.client.screen.TransmitterScreen;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.space.SpaceDimensions;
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
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import org.lwjgl.glfw.GLFW;

/**
 * Nouveaux blocs de P6b dans l'espace, sur l'astéroïde de départ (captures dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>générateur de gravité alimenté : le joueur, en apesanteur, retombe et saute à ≈ 1,25 bloc (gravité vanilla) ;
 *       écran ouvert avec l'aperçu du champ ({@code gravity_01}) ;</li>
 *   <li>petit réacteur à l'uranium qui recharge une batterie : écran ({@code reactor_01}) ;</li>
 *   <li>balise renommée par son écran ({@code transmitter_01}), puis visible au HUD devant ({@code gps_01}) et collée au
 *       bord quand on lui tourne le dos ({@code gps_02}) ;</li>
 *   <li>panneaux solaires : à plat au soleil fixe, 0,766 de la crête ; sous une dalle, 0.</li>
 * </ul>
 */
public class SpaceUtilityClientGameTest implements FabricClientGameTest {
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
			server.runCommand("spacecraft space @a");
			context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE && minecraft.gui.screen() == null, 600);
			context.waitTicks(40);
			feet = server.computeOnServer(minecraftServer -> player(minecraftServer).blockPosition());
			build(server);
			context.waitTicks(10);

			gravity(context, server);
			reactor(context, server);
			transmitter(context, server);
			solar(server);
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ServerLevel space(MinecraftServer server) {
		return server.getLevel(SpaceDimensions.SPACE);
	}

	private void build(TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			ServerLevel space = space(minecraftServer);
			space.setBlockAndUpdate(feet.offset(2, 0, 0), ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			space.setBlockAndUpdate(feet.offset(3, 0, 0), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
			// Petit réacteur 2×2×2 face à l'est, case principale (−2, 0, 0) : cases x −3..−2, z 0..1 ; la batterie contre son dos (à l'ouest).
			space.setBlockAndUpdate(feet.offset(-2, 0, 0), ModBlocks.SMALL_REACTOR.defaultBlockState().setValue(FootprintBlock.ORIENTATION, ShapeOrientation.EAST_UP));
			space.setBlockAndUpdate(feet.offset(-4, 0, 0), ModBlocks.BATTERY.defaultBlockState());
			space.setBlockAndUpdate(feet.offset(0, 0, 3), ModBlocks.BEACON.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
			space.setBlockAndUpdate(feet.offset(1, 0, 3), ModBlocks.ADVANCED_BATTERY.defaultBlockState());
			space.setBlockAndUpdate(feet.offset(-3, 2, 3), ModBlocks.SOLAR_PANEL.defaultBlockState());
			space.setBlockAndUpdate(feet.offset(-3, 2, -3), ModBlocks.SOLAR_PANEL.defaultBlockState());
			space.setBlockAndUpdate(feet.offset(-3, 4, -3), Blocks.STONE.defaultBlockState());
			for (BlockPos pos : new BlockPos[] {feet.offset(3, 0, 0), feet.offset(1, 0, 3)}) {
				BatteryBlockEntity battery = TestBatteries.at(space, pos);
				battery.setStored(battery.capacity());
			}
			if (space.getBlockEntity(feet.offset(-2, 0, 0)) instanceof ReactorBlockEntity reactor) {
				reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 3));
			}
		});
	}

	/** Gravité : le générateur alimenté rend la gravité vanilla au joueur dans son champ ; saut d'environ 1,25 bloc. */
	private void gravity(ClientGameTestContext context, TestServerContext server) {
		for (int tick = 0; tick < 200; tick++) {
			boolean active = server.computeOnServer(minecraftServer ->
				space(minecraftServer).getBlockEntity(feet.offset(2, 0, 0)) instanceof GravityGeneratorBlockEntity generator && generator.isActive());
			if (active) {
				break;
			}
			context.waitTick();
		}
		context.waitTicks(30);
		double gravity = context.computeOnClient(minecraft -> minecraft.player.getGravity());
		if (Math.abs(gravity - 0.08) > 1.0e-6) {
			throw new AssertionError("Gravité du joueur dans le champ (client) : " + gravity);
		}
		context.waitFor(minecraft -> minecraft.player.onGround(), 100);
		double start = context.computeOnClient(minecraft -> minecraft.player.getY());
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keyJump);
		double apex = start;
		for (int tick = 0; tick < 25; tick++) {
			apex = Math.max(apex, context.computeOnClient(minecraft -> minecraft.player.getY()));
			context.waitTick();
		}
		double height = apex - start;
		SpaceCraft.LOGGER.info("[SpaceUtilityTest] sommet du saut dans le champ : {} bloc", String.format(Locale.ROOT, "%.3f", height));
		if (height < 1.15 || height > 1.35) {
			throw new AssertionError("Sommet du saut dans le champ de gravité : " + height);
		}
		context.waitTicks(20);
		server.runOnServer(minecraftServer -> {
			if (space(minecraftServer).getBlockEntity(feet.offset(2, 0, 0)) instanceof GravityGeneratorBlockEntity generator) {
				player(minecraftServer).openMenu(generator);
			}
		});
		context.waitForScreen(GravityGeneratorScreen.class);
		context.getInput().lookAt(feet.offset(2, 1, 0));
		context.waitTicks(5);
		Shots.take(context, "gravity_01_apercu");
		closeScreen(context);
	}

	private void reactor(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			if (space(minecraftServer).getBlockEntity(feet.offset(-2, 0, 0)) instanceof ReactorBlockEntity reactor) {
				player(minecraftServer).openMenu(reactor);
			}
		});
		context.waitForScreen(ReactorScreen.class);
		context.waitTicks(30);
		Shots.take(context, "reactor_01_ecran");
		String state = server.computeOnServer(minecraftServer -> {
			ReactorBlockEntity reactor = (ReactorBlockEntity) space(minecraftServer).getBlockEntity(feet.offset(-2, 0, 0));
			return String.format(Locale.ROOT, "%.3f %d %.6f", reactor.output(), reactor.ingots(), reactor.fuelMWh());
		});
		SpaceCraft.LOGGER.info("[SpaceUtilityTest] réacteur : sortie (MW), lingots, lingot entamé (MWh) = {}", state);
		if (Double.parseDouble(state.split(" ")[0]) <= 0.0) {
			throw new AssertionError("Le réacteur ne produit pas : " + state);
		}
		closeScreen(context);
	}

	private void transmitter(ClientGameTestContext context, TestServerContext server) {
		server.runOnServer(minecraftServer -> {
			if (space(minecraftServer).getBlockEntity(feet.offset(0, 0, 3)) instanceof TransmitterBlockEntity beacon) {
				player(minecraftServer).openMenu(beacon);
			}
		});
		context.waitForScreen(TransmitterScreen.class);
		context.waitTicks(3);
		context.getInput().typeChars("Base Beta");
		context.getInput().pressKey(GLFW.GLFW_KEY_ENTER);
		context.waitTicks(10);
		Shots.take(context, "transmitter_01_ecran");
		String name = server.computeOnServer(minecraftServer ->
			((TransmitterBlockEntity) space(minecraftServer).getBlockEntity(feet.offset(0, 0, 3))).name());
		if (!name.equals("Base Beta")) {
			throw new AssertionError("Balise non renommée par son écran : « " + name + " »");
		}
		closeScreen(context);
		// Le HUD montre la balise renommée devant le joueur, puis collée au bord quand il lui tourne le dos.
		context.getInput().lookAt(feet.offset(0, 0, 3));
		context.waitFor(minecraft -> ClientGps.markers().stream().anyMatch(marker -> marker.label().equals("Base Beta")), 100);
		context.waitTicks(5);
		Shots.take(context, "gps_01_devant");
		context.getInput().lookAt(feet.offset(0, 0, -20));
		context.waitTicks(5);
		Shots.take(context, "gps_02_derriere_bord");
	}

	/** Solaire spatial : panneau à plat au soleil fixe (50° au-dessus de l'horizon) à 0,766 ; sous une dalle de pierre, 0. */
	private void solar(TestServerContext server) {
		String exposures = server.computeOnServer(minecraftServer -> {
			ServerLevel space = space(minecraftServer);
			SolarPanelBlockEntity lit = (SolarPanelBlockEntity) space.getBlockEntity(feet.offset(-3, 2, 3));
			SolarPanelBlockEntity covered = (SolarPanelBlockEntity) space.getBlockEntity(feet.offset(-3, 2, -3));
			return String.format(Locale.ROOT, "%.4f %.4f", lit.exposure(), covered.exposure());
		});
		SpaceCraft.LOGGER.info("[SpaceUtilityTest] panneaux dans l'espace : à découvert / sous la dalle = {}", exposures);
		String[] parts = exposures.split(" ");
		if (Math.abs(Double.parseDouble(parts[0]) - 0.766) > 0.002 || Double.parseDouble(parts[1]) != 0.0) {
			throw new AssertionError("Éclairement spatial inattendu : " + exposures);
		}
	}

	private static void closeScreen(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}
}
