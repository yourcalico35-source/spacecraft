package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/**
 * Modèles de la commande à distance et de la caméra (fiches 11 et 12, REMOTE_CONTROL_DESIGN lot 1) côté client : captures
 * {@code remote_camera_NN_*} dans build/run/clientGameTest/screenshots. Commande à distance seule (avant, biais, dos, flanc, à 12
 * blocs) ; caméra fixée sur un mur d'armure (avant, biais, flanc est et télémètre, dessous) et au plafond ; paliers complet, partiel,
 * endommagé et squelette des deux blocs. Les deux blocs n'ont que {@code orientation} et {@code build_stage} : les témoins
 * {@code controlled} et {@code active} ont été retirés à la revue des lots 0-1 (I-2), leur capture avec eux.
 */
public class RemoteCameraModelsClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Commande à distance seule, avant au nord. */
	static final BlockPos REMOTE = new BlockPos(0, GROUND, 40);
	/** Caméra lentille au nord, platine contre un bloc d'armure au sud. */
	static final BlockPos CAMERA = new BlockPos(6, GROUND + 1, 40);
	/** Caméra au plafond, lentille vers le bas, sous une dalle d'armure. */
	static final BlockPos CEILING = new BlockPos(10, GROUND + 2, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 16, 18, 20, 22) : commande en z = 40, caméra en z = 43. */
	static final BlockPos STAGES = new BlockPos(16, GROUND, 40);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			build(server);
			check(server);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			gallery(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	static String remote(String orientation, String stage) {
		return "spacecraft:remote_control[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	static String camera(String orientation, String stage) {
		return "spacecraft:camera[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	static void build(TestServerContext server) {
		server.runCommand("setblock " + pos(REMOTE) + " " + remote("north_up", "complete"));
		// Caméra murale : la platine (sud du modèle) contre l'armure.
		server.runCommand("fill " + pos(CAMERA.south().west()) + " " + pos(CAMERA.south().east().above()) + " spacecraft:heavy_armor_block");
		server.runCommand("setblock " + pos(CAMERA) + " " + camera("north_up", "complete"));
		// Caméra au plafond : lentille (nord du modèle) vers le bas, haut de l'image au nord.
		server.runCommand("fill " + pos(CEILING.above().west()) + " " + pos(CEILING.above().east().south()) + " spacecraft:heavy_armor_block");
		server.runCommand("setblock " + pos(CEILING) + " " + camera("down_north", "complete"));
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + pos(STAGES.east(2 * i)) + " " + remote("north_up", stages[i]));
			server.runCommand("setblock " + pos(STAGES.east(2 * i).south(3)) + " " + camera("north_up", stages[i]));
		}
	}

	/**
	 * Les {@code /setblock} ont posé les bons blocs (un état inconnu ferait échouer la commande sans bruit), sans autre propriété
	 * qu'{@code orientation} et {@code build_stage}.
	 */
	static void check(TestServerContext server) {
		String missing = server.computeOnServer(s -> {
			StringBuilder out = new StringBuilder();
			expect(out, s.overworld().getBlockState(REMOTE).getBlock(), ModBlocks.REMOTE_CONTROL, REMOTE);
			expect(out, s.overworld().getBlockState(CAMERA).getBlock(), ModBlocks.CAMERA, CAMERA);
			expect(out, s.overworld().getBlockState(CEILING).getBlock(), ModBlocks.CAMERA, CEILING);
			for (int i = 0; i < 4; i++) {
				expect(out, s.overworld().getBlockState(STAGES.east(2 * i)).getBlock(), ModBlocks.REMOTE_CONTROL, STAGES.east(2 * i));
				expect(out, s.overworld().getBlockState(STAGES.east(2 * i).south(3)).getBlock(), ModBlocks.CAMERA, STAGES.east(2 * i).south(3));
			}
			for (BlockPos at : new BlockPos[] {REMOTE, CAMERA}) {
				int properties = s.overworld().getBlockState(at).getProperties().size();
				if (properties != 2) {
					out.append(' ').append(at.toShortString()).append(" : ").append(properties).append(" propriétés");
				}
			}
			return out.toString();
		});
		if (!missing.isEmpty()) {
			throw new AssertionError("Blocs non posés :" + missing);
		}
	}

	private static void expect(StringBuilder out, Block found, Block expected, BlockPos at) {
		if (found != expected) {
			out.append(' ').append(at.toShortString()).append(" = ").append(found);
		}
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 r = Vec3.atCenterOf(REMOTE);
		look(server, r.add(0.0, 0.4, -1.8), r);
		shot(context, world, "remote_camera_01_commande_avant");
		look(server, r.add(1.3, 1.0, -1.4), r);
		shot(context, world, "remote_camera_02_commande_biais");
		look(server, r.add(-1.1, 0.9, 1.5), r);
		shot(context, world, "remote_camera_03_commande_dos");
		look(server, r.add(1.8, 0.3, 0.0), r);
		shot(context, world, "remote_camera_04_commande_flanc_est");
		look(server, r.add(-7.0, 5.0, -8.0), r);
		shot(context, world, "remote_camera_05_commande_12_blocs");
		Vec3 c = Vec3.atCenterOf(CAMERA);
		look(server, c.add(0.0, 0.2, -1.6), c);
		shot(context, world, "remote_camera_06_camera_avant");
		look(server, c.add(1.2, 0.8, -1.3), c);
		shot(context, world, "remote_camera_07_camera_biais");
		look(server, c.add(1.7, 0.2, -0.3), c);
		shot(context, world, "remote_camera_08_camera_flanc_est");
		look(server, c.add(-0.6, -1.3, -1.2), c);
		shot(context, world, "remote_camera_09_camera_dessous");
		Vec3 ceiling = Vec3.atCenterOf(CEILING);
		look(server, ceiling.add(1.0, -1.6, -1.2), ceiling);
		shot(context, world, "remote_camera_10_camera_plafond");
		Vec3 stages = Vec3.atCenterOf(STAGES.east(4).south(1));
		look(server, stages.add(-1.0, 3.0, -6.0), stages);
		shot(context, world, "remote_camera_11_paliers");
	}
}
