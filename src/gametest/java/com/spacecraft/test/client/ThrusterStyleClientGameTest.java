package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipSettings;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Validation du style des propulseurs refaits d'après les images d'inspiration du joueur (captures {@code style_*}) : les six
 * propulseurs (petit et grand atmosphériques, petit et gros ioniques, petit et gros à hydrogène), posés côte à côte sur le sol, avant
 * au nord ; pour chacun, vue de 3/4 avant (angle des images), face (bouche entière), flanc est, 3/4 arrière et dessus ; puis une vue
 * d'ensemble des six, une pièce sombre, les deux ioniques côte à côte (3/4 avant et face) et l'inventaire. Modèles cuits contrôlés (aucune texture manquante, textures 32 × 32 dans
 * l'atlas). Avec {@code -PwithCompatMods=sodium,iris}, la même série.
 */
public class ThrusterStyleClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;

	/**
	 * Bloc montré, case principale (au fond, en bas), centre de l'empreinte posée en {@code north_up}, prefixe des captures et échelle
	 * des vues.
	 */
	private record Shown(Block block, BlockPos main, Vec3 center, String prefix, double size) {
	}

	// Gros hydrogène : case principale (1, 0, 3) en (62, G, 47), empreinte x 61..64, y G..G+2, z 44..47 (north_up = identité),
	// centre x 63, y G + 1,5, z 46.
	private static final List<Shown> SHOWN = List.of(
		new Shown(ModBlocks.ATMOSPHERIC_THRUSTER, new BlockPos(0, GROUND, 40), new Vec3(0.5, GROUND + 0.5, 40.0), "atmo", 1.0),
		new Shown(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, new BlockPos(12, GROUND, 44), new Vec3(13.0, GROUND + 1.0, 43.0), "grand_atmo", 2.2),
		new Shown(ModBlocks.ION_THRUSTER, new BlockPos(24, GROUND, 40), new Vec3(24.5, GROUND + 0.5, 40.0), "ion", 1.0),
		new Shown(ModBlocks.LARGE_ION_THRUSTER, new BlockPos(36, GROUND, 44), new Vec3(36.5, GROUND + 1.0, 43.0), "gros_ion", 2.6),
		new Shown(ModBlocks.HYDROGEN_THRUSTER, new BlockPos(48, GROUND, 40), new Vec3(48.5, GROUND + 0.5, 40.0), "h2", 1.0),
		new Shown(ModBlocks.LARGE_HYDROGEN_THRUSTER, new BlockPos(62, GROUND, 47), new Vec3(63.0, GROUND + 1.5, 46.0), "gros_h2", 3.2));

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			for (Shown shown : SHOWN) {
				context.runOnClient(minecraft -> ThrusterGallery.modelsAreComplete(minecraft, new ThrusterGallery.Config(shown.block(), shown.prefix(),
					shown.prefix(), emissive(shown.block()), null)));
			}
			MultiCellBudget.measure(context, "propulseurs refaits", "atmospheric_thruster", "large_atmospheric_thruster", "ion_thruster", "large_ion_thruster",
				"hydrogen_thruster", "large_hydrogen_thruster");
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			for (Shown shown : SHOWN) {
				ThrusterGallery.place(server, config(shown), shown.main(), "north_up", "complete");
			}
			BlockPos room = new BlockPos(0, GROUND, 56);
			server.runCommand("fill " + pos(room.below()) + " " + pos(room.offset(8, 4, 8)) + " spacecraft:heavy_armor_block hollow");
			ThrusterGallery.place(server, config(SHOWN.get(1)), room.offset(4, 0, 6), "north_up", "complete");
			ThrusterGallery.place(server, config(SHOWN.get(2)), room.offset(2, 0, 2), "west_up", "complete");
			server.runCommand("setblock " + pos(room.offset(7, 0, 1)) + " minecraft:torch");
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			for (Shown shown : SHOWN) {
				Vec3 c = shown.center();
				double s = shown.size();
				String p = "style_" + shown.prefix() + "_";
				look(server, c.add(-2.4 * s, 1.9 * s, -2.2 * s), c);
				shot(context, world, p + "1_trois_quarts_avant");
				// Face : visée au centre du plan de la bouche (avant au nord), centre de l'empreinte moins sa demi-profondeur (z = 39
				// pour 2 cases posées avec la case principale en z = 40 ; inchangé pour les grands, 4 cases).
				Vec3 front = c.add(0.0, 0.0, -depth(shown.block()) / 2.0);
				look(server, front.add(0.0, 0.3 * s, -1.9 * s), front);
				shot(context, world, p + "2_face");
				look(server, c.add(3.4 * s, 0.4 * s, 0.0), c);
				shot(context, world, p + "3_flanc_est");
				look(server, c.add(2.4 * s, 1.8 * s, 2.6 * s), c);
				shot(context, world, p + "4_trois_quarts_arriere");
				look(server, c.add(0.0, 3.6 * s, 0.2), c);
				shot(context, world, p + "5_dessus");
			}
			// Ensemble des six (x de 0 à 65, z de 39 à 48) : visée au milieu de la rangée, décalée de 2 vers l'ouest pour compenser la
			// perspective du léger 3/4 (bout ouest plus proche) ; tous dans le cadre à un champ vertical de 70°.
			Vec3 all = new Vec3(30.5, GROUND + 1.5, 43.5);
			look(server, all.add(-8.0, 18.0, -34.0), all);
			shot(context, world, "style_ensemble");
			look(server, new Vec3(room.getX() + 1.5, GROUND + 3.3, room.getZ() + 1.5), Vec3.atCenterOf(room.offset(4, 0, 5)));
			shot(context, world, "style_piece_sombre");
			// Les deux ioniques côte à côte (cohérence de famille), posés après les autres vues pour ne pas entrer dans leur cadre : un
			// petit ionique de plus à l'ouest du gros (x 35..37, z 41..44), une case d'écart, bouches dans le même plan z = 41.
			ThrusterGallery.place(server, config(SHOWN.get(2)), new BlockPos(33, GROUND, 42), "north_up", "complete");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			Vec3 pair = new Vec3(35.5, GROUND + 0.9, 42.5);
			look(server, pair.add(-4.2, 3.2, -3.9), pair);
			shot(context, world, "style_ioniques_cote_a_cote");
			Vec3 mouths = new Vec3(35.5, GROUND + 1.0, 41.0);
			look(server, mouths.add(-0.6, 0.8, -4.4), mouths);
			shot(context, world, "style_ioniques_cote_a_cote_face");
			server.runCommand("gamemode creative @a");
			server.runOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				for (int i = 0; i < SHOWN.size(); i++) {
					player.getInventory().setItem(i, new ItemStack(SHOWN.get(i).block().asItem()));
				}
			});
			look(server, new Vec3(-6.0, GROUND + 1.62, 30.0), new Vec3(-6.0, GROUND + 1.0, 34.0));
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.gui.hud.getChat().clearMessages(false);
			});
			context.waitTicks(60);
			context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
			context.getInput().setCursorPos(0.0, 0.0);
			context.waitTicks(6);
			Shots.take(context, "style_inventaire");
			context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
			SpaceCraft.LOGGER.info("[Propulseurs] style : {} blocs montrés", SHOWN.size());
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private static ThrusterGallery.Config config(Shown shown) {
		return new ThrusterGallery.Config(shown.block(), shown.prefix(), shown.prefix(), emissive(shown.block()), null);
	}

	/** Profondeur de l'empreinte, de la bouche au fond (cases). */
	private static int depth(Block block) {
		return ((FootprintBlock) block).spec().footprint().sizeZ();
	}

	/** Quads émissifs attendus par case (paliers complet et endommagé), lus sur les gabarits : -1 = non contrôlé. */
	private static int[] emissive(Block block) {
		int parts = ((FootprintBlock) block).spec().footprint().parts();
		int[] counts = new int[parts];
		java.util.Arrays.fill(counts, -1);
		return counts;
	}

	static String id(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}
}
