package com.spacecraft.test.client;

import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.registry.ModBlocks;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;

/**
 * Outils tenus en main et infobulles de la palette, avec captures (build/run/clientGameTest/screenshots) :
 * <ol>
 *   <li>chaque outil dans les deux mains, en première personne, de dos et de face : les pistolets pointent devant, les appareils
 *       montrent leur écran au joueur (sens vérifié par {@code HeldToolPoseTest} ; ici, pour l'œil) ;</li>
 *   <li>palette (touche G) : poids du bloc entier, et puissance maximale des blocs qui fournissent de l'électricité seulement.</li>
 * </ol>
 */
public class HeldToolsClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final List<String> TOOLS = List.of("welder", "grinder", "hand_drill", "construction_tool", "grid_converter");

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode creative @a");
			server.runCommand("tp @a 0.5 " + FLOOR_Y + " 0.5 0 5");
			context.waitTicks(10);
			for (String tool : TOOLS) {
				server.runCommand("item replace entity @a weapon.mainhand with spacecraft:" + tool);
				server.runCommand("item replace entity @a weapon.offhand with spacecraft:" + tool);
				// L'objet change au bout de l'animation de la main.
				context.waitTicks(20);
				capture(context, CameraType.FIRST_PERSON, "outil_" + tool + "_1_premiere_personne");
				capture(context, CameraType.THIRD_PERSON_BACK, "outil_" + tool + "_2_de_dos");
				capture(context, CameraType.THIRD_PERSON_FRONT, "outil_" + tool + "_3_de_face");
			}
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				minecraft.options.guiScale().set(1);
				minecraft.resizeGui();
			});
			server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
			context.waitTicks(5);
			palette(context);
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				minecraft.options.guiScale().set(scale);
				minecraft.resizeGui();
			});
		}
	}

	private static void capture(ClientGameTestContext context, CameraType camera, String name) {
		context.runOnClient(minecraft -> minecraft.options.setCameraType(camera));
		context.waitTicks(3);
		Shots.take(context, name);
	}

	private static void palette(ClientGameTestContext context) {
		context.getInput().pressKey(options -> ModKeyMappings.CONSTRUCTION_PALETTE);
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		expect(context, ModBlocks.LIGHT_ARMOR_BLOCK, "Weight: 500 kg", null);
		// L'ancien panneau d'une case n'est plus dans la palette : son successeur, mêmes poids et puissance.
		expect(context, BlockSuccessors.current(ModBlocks.SOLAR_PANEL), "Weight: 1 t", "Max power output: 20.0 kW");
		expect(context, ModBlocks.LARGE_REACTOR, "Weight: 9 t", "Max power output: 5.00 MW");
		expect(context, ModBlocks.BATTERY, "Weight: 1 t", "Max discharge: 1.00 MW");
		expect(context, ModBlocks.REFINERY, "Weight: 16 t", null);
		for (Block block : List.of(ModBlocks.LARGE_REACTOR, ModBlocks.BATTERY, ModBlocks.REFINERY)) {
			double[] center = context.computeOnClient(minecraft -> ((ConstructionPaletteScreen) minecraft.gui.screen()).cellCenter(block));
			ConstructionShortcutClientGameTest.moveTo(context, center);
			context.waitTicks(2);
			Shots.take(context, "palette_" + block.getDescriptionId().replace("block.spacecraft.", ""));
		}
		context.setScreen(() -> null);
	}

	/** L'infobulle de {@code block} porte la ligne de poids {@code weight}, et {@code power} (ou aucune ligne de puissance si null). */
	private static void expect(ClientGameTestContext context, Block block, String weight, String power) {
		List<String> lines = context.computeOnClient(minecraft -> {
			List<Component> tooltip = ((ConstructionPaletteScreen) minecraft.gui.screen()).tooltipOf(block);
			return tooltip == null ? List.<String>of() : tooltip.stream().map(Component::getString).toList();
		});
		boolean powered = lines.stream().anyMatch(line -> line.startsWith("Max power output: ") || line.startsWith("Max discharge: "));
		boolean expected = power == null ? !powered : lines.stream().anyMatch(line -> line.startsWith(power));
		if (!lines.contains(weight) || !expected) {
			throw new AssertionError(block + " : « " + weight + " » et « " + power + " » attendus, " + lines);
		}
	}
}
