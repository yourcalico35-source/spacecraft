package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Porte coulissante de 2 blocs côté client (P7_DESIGN §9.6), avec captures (build/run/clientGameTest/screenshots) :
 * <ol>
 *   <li>galerie figée ({@code /tick freeze}) : fermée, phases 1 et 2, ouverte, squelette, partielle, endommagée — panneau et
 *       montants d'un seul tenant sur deux blocs ;</li>
 *   <li>porte fermée, clic sur la moitié haute, en cours d'ouverture, ouverte, traversée à pied ;</li>
 *   <li>porte double (deux portes côte à côte) fermée puis ouverte d'un clic ;</li>
 *   <li>porte à bord d'un vaisseau tourné de 20° : fermée, en mouvement, ouverte ;</li>
 *   <li>aperçu fantôme de l'outil de construction sur deux blocs : bleu (posable), rouge (case du haut occupée) ;</li>
 *   <li>objet en main et dans l'inventaire (icône de la porte entière).</li>
 * </ol>
 */
public class TallDoorClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Mur de la galerie, en z = 10, x de 0 à 14. */
	private static final int GALLERY_X = 0;
	/** Mur de la porte traversée, en z = 10 ; porte en x = 22. */
	private static final BlockPos WALK_DOOR = new BlockPos(22, FLOOR_Y, 10);
	/** Mur de la porte double, en z = 10 ; portes en x = 32 et 33. */
	private static final BlockPos DOUBLE_LEFT = new BlockPos(32, FLOOR_Y, 10);
	/** Coquille du vaisseau (50, −59, 10)–(56, −55, 16), porte dans sa paroi nord. */
	private static final BlockPos SHIP_DOOR = new BlockPos(53, -58, 10);
	/** Sol de l'aperçu fantôme. */
	private static final BlockPos GHOST = new BlockPos(70, FLOOR_Y, 10);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		boolean gravity = ShipSettings.gravityEnabled;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");

			// Vues de porte sans interface (ni HUD de combinaison, ni contour du bloc visé) ; l'aperçu et l'objet la remettent.
			hideGui(context, true);
			gallery(context, world, server);
			walkThrough(context, world, server);
			doubleDoor(context, world, server);
			onBoard(context, world, server);
			hideGui(context, false);
			ghost(context, world, server);
			item(context, server);
		} finally {
			hideGui(context, false);
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static void hideGui(ClientGameTestContext context, boolean hide) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, hide));
	}

	// --- Scènes ------------------------------------------------------------------------------------

	/** Sept portes figées côte à côte dans un mur d'armure : fermée, phases 1 et 2, ouverte, squelette, partielle, endommagée. */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + GALLERY_X + " " + FLOOR_Y + " 10 " + (GALLERY_X + 14) + " " + (FLOOR_Y + 3) + " 10 spacecraft:light_armor_block");
		server.runCommand("tick freeze");
		String[][] doors = {
			{"0", "false", "complete"}, {"1", "true", "complete"}, {"2", "true", "complete"}, {"3", "true", "complete"},
			{"0", "false", "frame"}, {"0", "false", "partial"}, {"0", "false", "damaged"}};
		for (int i = 0; i < doors.length; i++) {
			setDoor(server, new BlockPos(GALLERY_X + 1 + 2 * i, FLOOR_Y, 10), "north", doors[i][0], doors[i][1], doors[i][2]);
		}
		// Vue de face, x croissant vers la gauche : fermée, phases 1 et 2, ouverte, squelette, partielle, endommagée (de droite à gauche).
		server.runCommand("tp @a " + (GALLERY_X + 7.5) + " " + FLOOR_Y + " 3.0 0 8");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "tall_door_01_galerie_phases_paliers");
		String[] closeUps = {"02_fermee_et_phase_1", "03_phase_2_et_ouverte", "04_squelette_et_partielle", "05_endommagee"};
		double[] centres = {2.5, 6.5, 10.5, 13.5};
		for (int i = 0; i < closeUps.length; i++) {
			server.runCommand("tp @a " + (GALLERY_X + centres[i]) + " " + FLOOR_Y + " 6.5 0 10");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "tall_door_" + closeUps[i] + "_de_pres");
		}
		server.runCommand("tick unfreeze");
		context.waitTicks(5);
	}

	/** Porte fermée ; clic sur sa moitié haute ; en cours d'ouverture ; ouverte en 9 ticks ; le joueur la traverse en marchant. */
	private static void walkThrough(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + (WALK_DOOR.getX() - 2) + " " + FLOOR_Y + " 10 " + (WALK_DOOR.getX() + 2) + " " + (FLOOR_Y + 3)
			+ " 10 spacecraft:light_armor_block");
		setDoor(server, WALK_DOOR, "north", "0", "false", "complete");
		server.runCommand("tp @a " + (WALK_DOOR.getX() + 0.5) + " " + FLOOR_Y + " 7.0 0 8");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "tall_door_06_fermee");
		lookAt(context, Vec3.atCenterOf(WALK_DOOR.above()));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.runOnClient(minecraft -> minecraft.player.setXRot(8.0F));
		context.waitTicks(3);
		Shots.take(context, "tall_door_07_en_cours_d_ouverture");
		context.waitTicks(10);
		int lower = server.computeOnServer(s -> s.overworld().getBlockState(WALK_DOOR).getValue(SlidingDoorBlock.PHASE));
		int upper = server.computeOnServer(s -> s.overworld().getBlockState(WALK_DOOR.above()).getValue(SlidingDoorBlock.PHASE));
		if (lower != SlidingDoorBlock.OPEN_PHASE || upper != SlidingDoorBlock.OPEN_PHASE) {
			throw new AssertionError("Porte de 2 blocs non ouverte au clic sur le haut : phases " + lower + " / " + upper);
		}
		context.runOnClient(minecraft -> minecraft.player.setXRot(8.0F));
		context.waitTicks(2);
		Shots.take(context, "tall_door_08_ouverte");
		double before = context.computeOnClient(minecraft -> minecraft.player.getZ());
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(10.0F);
		});
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(30);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(5);
		double after = context.computeOnClient(minecraft -> minecraft.player.getZ());
		log(server, String.format(Locale.ROOT, "traversée de la porte de 2 blocs : z %.2f -> %.2f", before, after));
		if (after < 11.5) {
			throw new AssertionError("Le joueur n'a pas traversé la porte de 2 blocs ouverte : z " + before + " → " + after);
		}
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(180.0F);
			minecraft.player.setXRot(0.0F);
		});
		context.waitTicks(3);
		Shots.take(context, "tall_door_09_traversee_vue_de_l_autre_cote");
	}

	/** Deux portes de 2 blocs côte à côte : un clic sur l'une ouvre les deux (porte double). */
	private static void doubleDoor(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + (DOUBLE_LEFT.getX() - 2) + " " + FLOOR_Y + " 10 " + (DOUBLE_LEFT.getX() + 3) + " " + (FLOOR_Y + 3)
			+ " 10 spacecraft:light_armor_block");
		setDoor(server, DOUBLE_LEFT, "north", "0", "false", "complete");
		setDoor(server, DOUBLE_LEFT.east(), "north", "0", "false", "complete");
		server.runCommand("tp @a " + (DOUBLE_LEFT.getX() + 1.0) + " " + FLOOR_Y + " 7.0 0 8");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "tall_door_10_double_fermee");
		lookAt(context, Vec3.atCenterOf(DOUBLE_LEFT));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(14);
		for (BlockPos cell : new BlockPos[]{DOUBLE_LEFT, DOUBLE_LEFT.above(), DOUBLE_LEFT.east(), DOUBLE_LEFT.east().above()}) {
			int phase = server.computeOnServer(s -> s.overworld().getBlockState(cell).getValue(SlidingDoorBlock.PHASE));
			if (phase != SlidingDoorBlock.OPEN_PHASE) {
				throw new AssertionError("Porte double : " + cell.toShortString() + " en phase " + phase);
			}
		}
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(8.0F);
		});
		context.waitTicks(2);
		Shots.take(context, "tall_door_11_double_ouverte");
	}

	/** Porte de 2 blocs dans la paroi d'une coquille assemblée, vaisseau tourné : fermée, en mouvement, ouverte (clic sur le haut). */
	private static void onBoard(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill 50 -59 10 56 -55 16 spacecraft:light_armor_block hollow");
		setDoor(server, SHIP_DOOR, "north", "0", "false", "complete");
		context.waitTicks(3);
		// Gravité des vaisseaux coupée : la coquille levée d'un bloc reste en l'air (pas de choc, pas de fissures sur la capture).
		ShipSettings.gravityEnabled = false;
		server.runCommand("spacecraft ship assemble 50 -59 10");
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 1.0, 0.0), new Quaterniond().rotationY(Math.toRadians(-20.0)));
		});
		server.runCommand("tp @a 53.5 " + FLOOR_Y + " 4.5 0 -6");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "tall_door_12_vaisseau_fermee");
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			BlockPos upper = shipLower(ship).above();
			BlockState state = ship.getBlockState(upper);
			((SlidingDoorBlock) state.getBlock()).useInGrid(ship.gridContext(), state, upper, player(s),
				new BlockHitResult(Vec3.atCenterOf(upper), Direction.NORTH, upper, false));
		});
		context.waitTicks(5);
		Shots.take(context, "tall_door_13_vaisseau_en_mouvement");
		context.waitTicks(10);
		String phases = server.computeOnServer(s -> {
			ShipEntity ship = ship(s);
			BlockPos lower = shipLower(ship);
			return ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE) + "/" + ship.getBlockState(lower.above()).getValue(SlidingDoorBlock.PHASE);
		});
		if (!phases.equals(SlidingDoorBlock.OPEN_PHASE + "/" + SlidingDoorBlock.OPEN_PHASE)) {
			throw new AssertionError("Porte de 2 blocs de bord non ouverte : phases " + phases);
		}
		Shots.take(context, "tall_door_14_vaisseau_ouverte");
		server.runCommand("spacecraft ship delete nearest");
		context.waitTicks(5);
	}

	/** Outil de construction : fantôme de la porte entière, bleu sur un sol libre, rouge sous un bloc qui occupe la case du haut. */
	private static void ghost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		BlockPos blocked = GHOST.east(4);
		server.runCommand("setblock " + blocked.getX() + " " + (FLOOR_Y + 1) + " " + blocked.getZ() + " minecraft:stone");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:interior_plate 4");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.SLIDING_DOOR),
			ConstructionSelectPayload.AUTO));
		server.runCommand("tp @a " + (GHOST.getX() + 2.5) + " " + FLOOR_Y + " " + (GHOST.getZ() - 2.5) + " 0 20");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		lookAt(context, new Vec3(GHOST.getX() + 0.5, FLOOR_Y, GHOST.getZ() + 0.5));
		context.waitTicks(3);
		Shots.take(context, "tall_door_15_fantome_posable");
		lookAt(context, new Vec3(blocked.getX() + 0.5, FLOOR_Y, blocked.getZ() + 0.5));
		context.waitTicks(3);
		Shots.take(context, "tall_door_16_fantome_case_haute_occupee");
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState refused = server.computeOnServer(s -> s.overworld().getBlockState(blocked));
		if (!refused.isAir()) {
			throw new AssertionError("Porte posée sous un bloc : " + refused);
		}
		lookAt(context, new Vec3(GHOST.getX() + 0.5, FLOOR_Y, GHOST.getZ() + 0.5));
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState lower = server.computeOnServer(s -> s.overworld().getBlockState(GHOST));
		BlockState upper = server.computeOnServer(s -> s.overworld().getBlockState(GHOST.above()));
		if (!lower.is(ModBlocks.SLIDING_DOOR) || SlidingDoorBlock.half(lower) != DoorHalf.LOWER || SlidingDoorBlock.half(upper) != DoorHalf.UPPER) {
			throw new AssertionError("Squelette de porte de 2 blocs : " + lower + " / " + upper);
		}
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		context.waitTicks(3);
		Shots.take(context, "tall_door_17_squelette_pose");
	}

	/** Objet de la porte en main et dans l'inventaire : icône de la porte entière. */
	private static void item(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:sliding_door");
		context.runOnClient(minecraft -> {
			minecraft.player.getInventory().setSelectedSlot(0);
			minecraft.player.setXRot(10.0F);
		});
		context.waitTicks(10);
		Shots.take(context, "tall_door_18_objet_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.waitTicks(5);
		Shots.take(context, "tall_door_19_objet_inventaire");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(2);
	}

	// --- Outils -------------------------------------------------------------------------------------

	/** Porte de 2 blocs par commandes : moitié basse en {@code lower}, moitié haute au-dessus, mêmes phase, cible et palier. */
	private static void setDoor(TestServerContext server, BlockPos lower, String facing, String phase, String open, String stage) {
		String common = "facing=" + facing + ",phase=" + phase + ",open=" + open + ",build_stage=" + stage;
		server.runCommand("setblock " + lower.getX() + " " + lower.getY() + " " + lower.getZ() + " spacecraft:sliding_door[half=lower," + common + "]");
		server.runCommand("setblock " + lower.getX() + " " + (lower.getY() + 1) + " " + lower.getZ() + " spacecraft:sliding_door[half=upper," + common + "]");
	}

	/** Moitié basse de la porte de bord (position locale). */
	private static BlockPos shipLower(ShipEntity ship) {
		BlockPos[] found = new BlockPos[1];
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof SlidingDoorBlock && SlidingDoorBlock.half(state) == DoorHalf.LOWER) {
				found[0] = new BlockPos(x, y, z);
			}
		});
		if (found[0] == null) {
			throw new AssertionError("Aucune porte de 2 blocs à bord");
		}
		return found[0];
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			Vec3 direction = target.subtract(minecraft.player.getEyePosition());
			minecraft.player.setYRot(AttachFrames.yawOf(direction));
			minecraft.player.setXRot(AttachFrames.pitchOf(direction));
		});
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[TallDoorClientTest] {}", message));
	}
}
