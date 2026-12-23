package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Blocs de minerai brut à côté des blocs de fer et d'or bruts de Minecraft (captures {@code minerais_bruts_*} dans
 * build/run/clientGameTest/screenshots) : modèles complets, rangée de blocs posés, murs de 3 × 3 (raccord et répétition de la
 * texture), minerais et blocs dans l'inventaire. De gauche à droite : fer brut, les sept matériaux du mod, or brut.
 */
public class RawOreBlockClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final BlockPos ROW = new BlockPos(0, GROUND, 8);
	private static final BlockPos WALLS = new BlockPos(0, GROUND, 40);

	/** Blocs montrés, de gauche à droite de l'image. */
	private static List<Block> blocks() {
		List<Block> blocks = new ArrayList<>();
		blocks.add(Blocks.RAW_IRON_BLOCK);
		for (OreType ore : OreType.values()) {
			blocks.add(ModBlocks.rawBlock(ore));
		}
		blocks.add(Blocks.RAW_GOLD_BLOCK);
		return blocks;
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		List<Block> blocks = blocks();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(minecraft -> modelsAreComplete(minecraft, blocks));
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			// La caméra regarde le sud : l'est est à gauche de l'image.
			for (int i = 0; i < blocks.size(); i++) {
				int slot = blocks.size() - 1 - i;
				String id = BuiltInRegistries.BLOCK.getKey(blocks.get(i)).toString();
				server.runCommand("setblock " + pos(ROW.offset(2 * slot, 0, 0)) + " " + id);
				BlockPos wall = WALLS.offset(4 * slot, 0, 0);
				server.runCommand("fill " + pos(wall) + " " + pos(wall.offset(2, 2, 0)) + " " + id);
			}
			context.waitTicks(5);

			Vec3 row = Vec3.atCenterOf(ROW).add(blocks.size() - 1.0, 0.0, 0.0);
			look(server, row.add(0.0, 3.2, -8.5), row);
			shot(context, world, "minerais_bruts_01_rangee");
			Vec3 left = Vec3.atCenterOf(ROW).add(2.0 * (blocks.size() - 1) - 3.0, 0.0, 0.0);
			look(server, left.add(0.5, 1.8, -4.0), left);
			shot(context, world, "minerais_bruts_02_pres_gauche");
			Vec3 right = Vec3.atCenterOf(ROW).add(3.0, 0.0, 0.0);
			look(server, right.add(-0.5, 1.8, -4.0), right);
			shot(context, world, "minerais_bruts_03_pres_droite");
			Vec3 walls = Vec3.atLowerCornerOf(WALLS).add((4.0 * blocks.size() - 1.0) / 2.0, 1.5, 0.0);
			look(server, walls.add(0.0, 1.0, -17.0), walls);
			shot(context, world, "minerais_bruts_04_murs");
			inventory(context, server);
		} finally {
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Chaque bloc a un modèle non vide, sans texture manquante. */
	private static void modelsAreComplete(Minecraft minecraft, List<Block> blocks) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		for (Block block : blocks) {
			List<BakedQuad> quads = ProvisionalModels.quads(models.get(block.defaultBlockState()));
			ThrusterGallery.check(quads.size() == 6, block + " : " + quads.size() + " faces");
			for (BakedQuad quad : quads) {
				String sprite = quad.materialInfo().sprite().contents().name().getPath();
				ThrusterGallery.check(!sprite.contains("missingno"), block + " : texture manquante");
			}
		}
	}

	/** Inventaire de survie : minerais bruts sur la première ligne, leurs blocs dessous, dans le même ordre que la rangée. */
	private static void inventory(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			List<Item> raws = new ArrayList<>();
			raws.add(Items.RAW_IRON);
			for (OreType ore : OreType.values()) {
				raws.add(ModItems.raw(ore));
			}
			raws.add(Items.RAW_GOLD);
			List<Block> blocks = blocks();
			for (int i = 0; i < raws.size(); i++) {
				player.getInventory().setItem(9 + i, new ItemStack(raws.get(i), 9));
				player.getInventory().setItem(18 + i, new ItemStack(blocks.get(i)));
			}
		});
		context.waitTicks(20);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.toastManager().clear();
			minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
		});
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "minerais_bruts_05_inventaire");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
	}
}
