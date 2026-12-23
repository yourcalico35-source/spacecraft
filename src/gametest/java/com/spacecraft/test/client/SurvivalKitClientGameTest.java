package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Kit de survie côté client (refonte M1 ; captures {@code kit_NN_*} dans build/run/clientGameTest/screenshots) : galerie (face,
 * biais, flanc est, dos, dessus, à 20 blocs), quatre paliers, trois côte à côte, un tube sur chaque port (flancs est et ouest, aux
 * moyeux des dévidoirs, REFONTE_BLOCS_PLAN D5) et un tube au dos (sans port : aucun bras), pièce sombre éclairée par une torche, pris
 * dans un mur d'armure, vaisseau tourné de 20°, objet en main et dans l'inventaire. Avec {@code -PwithCompatMods=sodium,iris}, la
 * même série sous Sodium et Iris.
 */
public class SurvivalKitClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Kit seul, façade au nord. */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 6, 8, 10, 12). */
	static final BlockPos STAGES = new BlockPos(6, GROUND, 40);
	/** Trois kits côte à côte (x = 16, 17, 18). */
	static final BlockPos THREE = new BlockPos(16, GROUND, 40);
	/** Kit dont les deux ports (flancs est et ouest) portent un tube, plus un tube au dos (sans port). */
	static final BlockPos TUBES = new BlockPos(24, GROUND, 40);
	/** Pièce sombre (coque d'armure lourde 5 × 4 × 5), kit façade au sud. */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 50);
	/** Mur d'armure qui enserre un kit (façade au nord, affleurante). */
	static final BlockPos WALL = new BlockPos(12, GROUND, 50);
	/** Vaisseau : pont 3 × 3 en l'air, kit dessus. */
	static final BlockPos SHIP_DECK = new BlockPos(30, GROUND + 5, 40);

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
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			gallery(context, world, server);
			ship(context, world, server);
			item(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	static String kit(String orientation, String stage) {
		return "spacecraft:survival_kit[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	static void build(TestServerContext server) {
		server.runCommand("setblock " + pos(SOLO) + " " + kit("north_up", "complete"));
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + pos(STAGES.east(2 * i)) + " " + kit("north_up", stages[i]));
		}
		for (int i = 0; i < 3; i++) {
			server.runCommand("setblock " + pos(THREE.east(i)) + " " + kit("north_up", "complete"));
		}
		server.runCommand("setblock " + pos(TUBES) + " " + kit("north_up", "complete"));
		server.runCommand("setblock " + pos(TUBES.east()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.west()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.south()) + " spacecraft:conveyor_tube");
		BlockPos far = ROOM.offset(4, 3, 4);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		server.runCommand("setblock " + pos(ROOM.offset(2, 0, 1)) + " " + kit("south_up", "complete"));
		server.runCommand("setblock " + pos(ROOM.offset(1, 0, 3)) + " minecraft:torch");
		server.runCommand("fill " + pos(WALL.offset(-1, 0, 0)) + " " + pos(WALL.offset(1, 1, 1)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(WALL) + " " + kit("north_up", "complete"));
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = Vec3.atCenterOf(SOLO);
		look(server, c.add(0.0, 0.4, -1.8), c);
		shot(context, world, "kit_01_face");
		look(server, c.add(1.3, 1.0, -1.4), c);
		shot(context, world, "kit_02_biais");
		look(server, c.add(1.8, 0.3, 0.0), c);
		shot(context, world, "kit_03_flanc_est");
		look(server, c.add(-1.1, 0.9, 1.5), c);
		shot(context, world, "kit_04_dos");
		look(server, c.add(0.0, 2.0, 0.1), c);
		shot(context, world, "kit_05_dessus");
		look(server, c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, "kit_06_20_blocs");
		Vec3 stages = Vec3.atCenterOf(STAGES.east(3));
		look(server, stages.add(-0.8, 2.2, -4.4), stages);
		shot(context, world, "kit_07_paliers");
		Vec3 three = Vec3.atCenterOf(THREE.east(1));
		look(server, three.add(-1.2, 1.4, -2.6), three);
		shot(context, world, "kit_08_trois");
		Vec3 tubes = Vec3.atCenterOf(TUBES);
		look(server, tubes.add(2.2, 1.2, -1.6), tubes);
		shot(context, world, "kit_09_tubes_flanc_est");
		look(server, tubes.add(-2.0, 1.3, 1.8), tubes);
		shot(context, world, "kit_10_tubes_flanc_ouest_dos");
		Vec3 room = Vec3.atCenterOf(ROOM.offset(2, 0, 1));
		look(server, room.add(-0.9, 1.0, 2.1), room);
		shot(context, world, "kit_11_piece_sombre");
		Vec3 wall = Vec3.atCenterOf(WALL);
		look(server, wall.add(1.6, 1.2, -2.4), wall);
		shot(context, world, "kit_12_mur");
		look(server, wall.add(0.0, 0.3, -1.6), wall);
		shot(context, world, "kit_13_mur_face");
	}

	/** Vaisseau tourné de 20° portant un kit (maillage du mod). */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP_DECK.offset(1, 1, 1)) + " " + kit("north_up", "complete"));
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(10);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(1.0, 1.0, 1.0);
		look(server, center.add(-2.6, 2.0, -3.4), center);
		shot(context, world, "kit_14_vaisseau_20deg");
		SpaceCraft.LOGGER.info("[KitDeSurvie] vaisseau tourné de 20°");
	}

	/** L'objet du kit : en main (première personne) et dans l'inventaire (icône). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.SURVIVAL_KIT.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.ASSEMBLER.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.REFINERY.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.BATTERY.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 8.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "kit_15_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "kit_16_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
