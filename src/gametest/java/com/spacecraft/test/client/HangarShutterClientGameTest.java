package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionRotation;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterGroups;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.staticgrid.StaticGridManager;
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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Porte de hangar à caisson côté client (HANGAR_SHUTTER_DESIGN, étape 11), avec captures (build/run/clientGameTest/screenshots,
 * {@code hangar_shutter_01} à {@code hangar_shutter_16}), aussi sous Sodium et Iris :
 * <ol>
 *   <li>galerie figée ({@code /tick freeze}) des 12 orientations fermées sur 2 blocs, de face et de biais ;</li>
 *   <li>rideau à mi-course (une case et demie), de face et de côté ;</li>
 *   <li>deux portes dans un mur, réglées sur 4 et sur 2 blocs : fermées, puis ouvertes ;</li>
 *   <li>porte large de 3 caissons : en cours de fermeture, fermée ;</li>
 *   <li>paliers (complet, endommagé, partiel, squelette) d'une porte fermée ;</li>
 *   <li>porte à bord d'un vaisseau tourné de 20° : fermée, ouverte ;</li>
 *   <li>aperçu fantôme de l'outil de construction avec sa course, puis après deux quarts de tour (la pose suit) ;</li>
 *   <li>objet en main et dans l'inventaire ; ancienne porte de hangar à côté d'une porte à caisson.</li>
 * </ol>
 */
public class HangarShutterClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Galerie : grille de 4 × 3 caissons dans le plan z = 10, espacés de 5 (rangées à y = −57, −51, −45). */
	private static final int GALLERY_X = 0;
	private static final int GALLERY_Z = 10;
	/** Rideau à mi-course. */
	private static final BlockPos MID = new BlockPos(30, FLOOR_Y + 4, 10);
	/** Mur des portes sur 4 et sur 2 (x de 40 à 46, z = 10). */
	private static final int WALL_X = 40;
	/** Porte large de 3 (mur de x = 55 à 61, z = 10). */
	private static final int WIDE_X = 55;
	/** Paliers : quatre portes fermées sur 2 (x de 70 à 80, z = 10). */
	private static final int STAGES_X = 70;
	/** Coquille du vaisseau (90, −59, 10)–(96, −54, 16), porte dans sa paroi nord. */
	private static final BlockPos SHIP_CAISSON = new BlockPos(93, -54, 10);
	/** Bloc visé par l'aperçu fantôme (face est : rideau qui sort vers l'est, en travers de la vue). */
	private static final BlockPos GHOST = new BlockPos(110, FLOOR_Y + 1, 10);
	/** Ancienne porte (3 × 3) et porte à caisson à côté. */
	private static final int LEGACY_X = 125;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			hideGui(context, true);
			gallery(context, world, server);
			midCourse(context, world, server);
			fourAndTwo(context, world, server);
			wide(context, world, server);
			stages(context, world, server);
			onBoard(context, world, server);
			legacy(context, world, server);
			hideGui(context, false);
			ghost(context, world, server);
			item(context, server);
		} finally {
			hideGui(context, false);
			context.runOnClient(minecraft -> {
				ConstructionRotation.freezeAnimationForTests(null);
				ModHud.setHidden(false);
			});
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private static void hideGui(ClientGameTestContext context, boolean hide) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, hide));
	}

	// --- Scènes ------------------------------------------------------------------------------------

	/** Les 12 orientations, fermées sur 2 blocs, figées : vue de face puis de biais. */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tick freeze");
		ShutterOrientation[] all = ShutterOrientation.values();
		for (int i = 0; i < all.length; i++) {
			BlockPos caisson = new BlockPos(GALLERY_X + 2 + 5 * (i % 4), FLOOR_Y + 3 + 6 * (i / 4), GALLERY_Z);
			setClosed(server, caisson, all[i], 2, 4, "complete");
		}
		server.runCommand("tp @a " + (GALLERY_X + 9.5) + " " + (FLOOR_Y + 7.4) + " " + (GALLERY_Z - 20.0) + " 0 0");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_01_galerie_12_orientations_face");
		server.runCommand("tp @a " + (GALLERY_X - 4.0) + " " + (FLOOR_Y + 14.0) + " " + (GALLERY_Z - 12.0) + " -35 20");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_02_galerie_12_orientations_biais");
		server.runCommand("fill " + GALLERY_X + " " + (FLOOR_Y + 1) + " " + (GALLERY_Z - 3) + " " + (GALLERY_X + 20) + " " + (FLOOR_Y + 18) + " "
			+ (GALLERY_Z + 3) + " minecraft:air");
	}

	/** Rideau figé à mi-course : première case entière, deuxième à moitié ; de face puis de côté. */
	private static void midCourse(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		setClosed(server, MID, ShutterOrientation.DOWN_Z, 1, 4, "complete");
		setCurtain(server, MID.below(2), ShutterOrientation.DOWN_Z, 2, 2, "complete");
		server.runCommand("tp @a " + (MID.getX() + 0.5) + " " + (FLOOR_Y + 0.5) + " " + (MID.getZ() - 4.5) + " 0 -12");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_03_mi_course_face");
		server.runCommand("tp @a " + (MID.getX() + 3.5) + " " + (FLOOR_Y + 0.5) + " " + (MID.getZ() - 2.0) + " 50 -14");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_04_mi_course_cote");
		server.runCommand("fill " + MID.getX() + " " + FLOOR_Y + " " + MID.getZ() + " " + MID.getX() + " " + MID.getY() + " " + MID.getZ() + " minecraft:air");
		server.runCommand("tick unfreeze");
		context.waitTicks(3);
	}

	/** Mur percé de deux ouvertures (4 et 2 blocs de haut) fermées par deux portes réglées sur 4 et sur 2 : fermées, puis ouvertes. */
	private static void fourAndTwo(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + WALL_X + " " + FLOOR_Y + " 10 " + (WALL_X + 6) + " " + (FLOOR_Y + 4) + " 10 spacecraft:light_armor_block");
		BlockPos four = new BlockPos(WALL_X + 2, FLOOR_Y + 4, 10);
		BlockPos two = new BlockPos(WALL_X + 4, FLOOR_Y + 2, 10);
		server.runCommand("fill " + four.getX() + " " + FLOOR_Y + " 10 " + four.getX() + " " + (FLOOR_Y + 3) + " 10 minecraft:air");
		server.runCommand("fill " + two.getX() + " " + FLOOR_Y + " 10 " + two.getX() + " " + (FLOOR_Y + 1) + " 10 minecraft:air");
		setShutter(server, four, ShutterOrientation.DOWN_Z);
		setShutter(server, two, ShutterOrientation.DOWN_Z);
		context.waitTicks(3);
		server.runOnServer(s -> {
			shutter(s, two).applyLength(2);
			command(s, four, false);
			command(s, two, false);
		});
		context.waitTicks(4 * 4 * 2 + 6);
		assertProgress(server, four, 16, "porte sur 4");
		assertProgress(server, two, 8, "porte sur 2");
		server.runCommand("tp @a " + (WALL_X + 3.5) + " " + FLOOR_Y + " 4.0 0 -8");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_05_fermees_sur_4_et_sur_2");
		server.runOnServer(s -> {
			command(s, four, true);
			command(s, two, true);
		});
		context.waitTicks(4 * 4 * 2 + 6);
		assertProgress(server, four, 0, "porte sur 4 ouverte");
		assertProgress(server, two, 0, "porte sur 2 ouverte");
		Shots.take(context, "hangar_shutter_06_ouvertes");
	}

	/** Trois caissons côte à côte ferment une ouverture de 3 × 4 d'un seul clic : en cours, puis fermée. */
	private static void wide(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + WIDE_X + " " + FLOOR_Y + " 10 " + (WIDE_X + 6) + " " + (FLOOR_Y + 4) + " 10 spacecraft:light_armor_block");
		server.runCommand("fill " + (WIDE_X + 2) + " " + FLOOR_Y + " 10 " + (WIDE_X + 4) + " " + (FLOOR_Y + 3) + " 10 minecraft:air");
		for (int x = WIDE_X + 2; x <= WIDE_X + 4; x++) {
			setShutter(server, new BlockPos(x, FLOOR_Y + 4, 10), ShutterOrientation.DOWN_Z);
		}
		server.runCommand("tp @a " + (WIDE_X + 3.5) + " " + FLOOR_Y + " 4.0 0 -8");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		server.runOnServer(s -> command(s, new BlockPos(WIDE_X + 3, FLOOR_Y + 4, 10), false));
		context.waitTicks(13);
		Shots.take(context, "hangar_shutter_07_large_de_3_en_cours");
		context.waitTicks(24);
		for (int x = WIDE_X + 2; x <= WIDE_X + 4; x++) {
			assertProgress(server, new BlockPos(x, FLOOR_Y + 4, 10), 16, "porte large, caisson " + x);
		}
		Shots.take(context, "hangar_shutter_08_large_de_3_fermee");
	}

	/** Paliers d'une porte fermée sur 2 : complet, endommagé, partiel, squelette (rideau au palier du caisson). */
	private static void stages(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tick freeze");
		String[] stages = {"complete", "damaged", "partial", "frame"};
		for (int i = 0; i < stages.length; i++) {
			setClosed(server, new BlockPos(STAGES_X + 1 + 3 * i, FLOOR_Y + 2, 10), ShutterOrientation.DOWN_Z, 2, 4, stages[i]);
		}
		server.runCommand("tp @a " + (STAGES_X + 5.5) + " " + FLOOR_Y + " 4.5 0 -6");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_09_paliers_complet_endommage_partiel_squelette");
		server.runCommand("fill " + STAGES_X + " " + FLOOR_Y + " 10 " + (STAGES_X + 12) + " " + (FLOOR_Y + 2) + " 10 minecraft:air");
		server.runCommand("tick unfreeze");
		context.waitTicks(3);
	}

	/** Porte dans la paroi d'une coquille assemblée, vaisseau tourné de 20° : fermée, puis ouverte à bord. */
	private static void onBoard(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill 90 -59 10 96 -54 16 spacecraft:light_armor_block hollow");
		server.runCommand("fill 93 -58 10 93 -55 10 minecraft:air");
		setShutter(server, SHIP_CAISSON, ShutterOrientation.DOWN_Z);
		context.waitTicks(3);
		server.runOnServer(s -> command(s, SHIP_CAISSON, false));
		context.waitTicks(4 * 4 * 2 + 6);
		assertProgress(server, SHIP_CAISSON, 16, "porte du vaisseau avant l'assemblage");
		ShipSettings.gravityEnabled = false;
		server.runCommand("spacecraft ship assemble 90 -59 10");
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 1.0, 0.0), new Quaterniond().rotationY(Math.toRadians(-20.0)));
		});
		server.runCommand("tp @a 93.5 " + FLOOR_Y + " 3.5 0 -10");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_10_vaisseau_fermee");
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			BlockPos local = shipCaisson(ship);
			HangarShutterBlock.command(ship.gridContext(), local, true, player(s));
		});
		context.waitTicks(4 * 4 * 2 + 6);
		int progress = server.computeOnServer(s -> {
			ShipEntity ship = ship(s);
			BlockPos local = shipCaisson(ship);
			return HangarShutterBlock.progress(ship.getBlockState(local), local, ship::getBlockState);
		});
		if (progress != 0) {
			throw new AssertionError("Porte de bord non ouverte : avancement " + progress);
		}
		Shots.take(context, "hangar_shutter_11_vaisseau_ouverte");
		server.runCommand("spacecraft ship delete nearest");
		context.waitTicks(5);
	}

	/** Ancienne porte de hangar (grille de 3 × 3, fermée) à côté d'une porte à caisson de même ouverture, fermée. */
	private static void legacy(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + LEGACY_X + " " + FLOOR_Y + " 10 " + (LEGACY_X + 8) + " " + (FLOOR_Y + 3) + " 10 spacecraft:light_armor_block");
		for (int x = LEGACY_X + 1; x <= LEGACY_X + 3; x++) {
			for (int y = FLOOR_Y; y <= FLOOR_Y + 2; y++) {
				server.runCommand("setblock " + x + " " + y + " 10 spacecraft:hangar_door[facing=north,housing=" + (y == FLOOR_Y + 2) + "]");
			}
		}
		server.runCommand("fill " + (LEGACY_X + 5) + " " + FLOOR_Y + " 10 " + (LEGACY_X + 7) + " " + (FLOOR_Y + 2) + " 10 minecraft:air");
		for (int x = LEGACY_X + 5; x <= LEGACY_X + 7; x++) {
			setShutter(server, new BlockPos(x, FLOOR_Y + 3, 10), ShutterOrientation.DOWN_Z);
		}
		context.waitTicks(3);
		BlockPos middle = new BlockPos(LEGACY_X + 6, FLOOR_Y + 3, 10);
		server.runOnServer(s -> {
			GridContext grid = StaticGridManager.get(s.overworld()).contextAt(middle);
			HangarShutterGroups.setLength(grid, HangarShutterGroups.collect(grid, middle), 3, null);
			command(s, middle, false);
		});
		context.waitTicks(3 * 4 * 2 + 6);
		assertProgress(server, middle, 12, "porte à caisson à côté de l'ancienne");
		server.runCommand("tp @a " + (LEGACY_X + 4.5) + " " + FLOOR_Y + " 3.5 0 -6");
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "hangar_shutter_16_ancienne_porte_a_cote");
	}

	/**
	 * Outil de construction visant la face est d'un bloc : caisson bleu et sa course (plus transparente) ; deux quarts de tour
	 * (touches de rotation) : l'aperçu suit, et la pose donne bien la porte dans l'orientation affichée, ouverte.
	 */
	private static void ghost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("setblock " + GHOST.getX() + " " + GHOST.getY() + " " + GHOST.getZ() + " minecraft:stone");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		server.runCommand("give @a spacecraft:steel_plate 4");
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND,
			BuiltInRegistries.BLOCK.getKey(ModBlocks.HANGAR_SHUTTER), ConstructionSelectPayload.AUTO));
		server.runCommand("tp @a " + (GHOST.getX() + 3.0) + " " + FLOOR_Y + " " + (GHOST.getZ() - 2.6) + " 0 0");
		// Panneaux du mod masqués (combinaison, outil) : la course de l'aperçu passe derrière eux ; l'aperçu, lui, reste.
		context.runOnClient(minecraft -> ModHud.setHidden(true));
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		lookAt(context, new Vec3(GHOST.getX() + 1.02, GHOST.getY() + 0.5, GHOST.getZ() + 0.5));
		context.waitTicks(3);
		Shots.take(context, "hangar_shutter_12_apercu_avec_la_course");
		context.runOnClient(minecraft -> ConstructionRotation.freezeAnimationForTests(1.0F));
		context.getInput().pressKey(ModKeyMappings.ROTATE_PITCH_PLUS);
		context.waitTicks(3);
		context.getInput().pressKey(ModKeyMappings.ROTATE_YAW_PLUS);
		context.waitTicks(6);
		lookAt(context, new Vec3(GHOST.getX() + 1.02, GHOST.getY() + 0.5, GHOST.getZ() + 0.5));
		context.waitTicks(2);
		Shots.take(context, "hangar_shutter_13_apercu_apres_deux_quarts_de_tour");
		ConstructionSelection selection = server.computeOnServer(s -> ConstructionToolItem.selection(player(s).getMainHandItem()));
		if (selection == null || selection.orientation().isEmpty()) {
			throw new AssertionError("Orientation imposée absente après deux quarts de tour : " + selection);
		}
		ShutterOrientation expected = ShutterOrientation.of(selection.orientation().get());
		if (expected.exit() == Direction.EAST) {
			throw new AssertionError("Deux quarts de tour sans effet sur la sortie : " + expected);
		}
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		BlockState placed = server.computeOnServer(s -> s.overworld().getBlockState(GHOST.east()));
		if (!placed.is(ModBlocks.HANGAR_SHUTTER) || HangarShutterBlock.orientation(placed) != expected || !placed.getValue(HangarShutterBlock.OPEN)) {
			throw new AssertionError("Caisson posé : " + placed + " (attendu " + expected + ", ouvert)");
		}
		log(server, String.format(Locale.ROOT, "aperçu : après deux quarts de tour, caisson posé en %s", expected.getSerializedName()));
		context.runOnClient(minecraft -> {
			ConstructionRotation.freezeAnimationForTests(null);
			ModHud.setHidden(false);
		});
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		context.waitTicks(2);
	}

	/** Objet de la porte en main et dans l'inventaire. */
	private static void item(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:hangar_shutter");
		context.runOnClient(minecraft -> {
			minecraft.player.getInventory().setSelectedSlot(0);
			minecraft.player.setXRot(10.0F);
		});
		context.waitTicks(10);
		Shots.take(context, "hangar_shutter_14_objet_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.waitTicks(5);
		Shots.take(context, "hangar_shutter_15_objet_inventaire");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(2);
	}

	// --- Outils -------------------------------------------------------------------------------------

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static void setShutter(TestServerContext server, BlockPos caisson, ShutterOrientation orientation) {
		server.runCommand("setblock " + pos(caisson) + " spacecraft:hangar_shutter[orientation=" + orientation.getSerializedName() + "]");
	}

	private static void setCurtain(TestServerContext server, BlockPos cell, ShutterOrientation orientation, int index, int extent, String stage) {
		server.runCommand("setblock " + pos(cell) + " spacecraft:hangar_shutter_curtain[orientation=" + orientation.getSerializedName() + ",index=" + index
			+ ",extent=" + extent + ",build_stage=" + stage + "]");
	}

	/** Porte figée par commandes : caisson fermé au palier {@code stage}, {@code cells} cases de rideau (la dernière à {@code extent}). */
	private static void setClosed(TestServerContext server, BlockPos caisson, ShutterOrientation orientation, int cells, int extent, String stage) {
		server.runCommand("setblock " + pos(caisson) + " spacecraft:hangar_shutter[orientation=" + orientation.getSerializedName()
			+ ",open=false,build_stage=" + stage + "]");
		for (int k = 1; k <= cells; k++) {
			setCurtain(server, caisson.relative(orientation.exit(), k), orientation, k, k == cells ? extent : 4, stage);
		}
	}

	private static HangarShutterBlockEntity shutter(MinecraftServer server, BlockPos caisson) {
		if (!(server.overworld().getBlockEntity(caisson) instanceof HangarShutterBlockEntity shutter)) {
			throw new AssertionError("Pas de caisson en " + caisson.toShortString());
		}
		return shutter;
	}

	private static void command(MinecraftServer server, BlockPos caisson, boolean open) {
		ServerLevel level = server.overworld();
		if (!HangarShutterBlock.command(StaticGridManager.get(level).contextAt(caisson), caisson, open, player(server))) {
			throw new AssertionError("Commande refusée pour le caisson " + caisson.toShortString());
		}
	}

	private static void assertProgress(TestServerContext server, BlockPos caisson, int expected, String what) {
		int progress = server.computeOnServer(s -> {
			BlockState state = s.overworld().getBlockState(caisson);
			return HangarShutterBlock.progress(state, caisson, s.overworld()::getBlockState);
		});
		if (progress != expected) {
			throw new AssertionError(what + " : avancement " + progress + " (attendu " + expected + ")");
		}
	}

	private static BlockPos shipCaisson(ShipEntity ship) {
		BlockPos[] found = new BlockPos[1];
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof HangarShutterBlock) {
				found[0] = new BlockPos(x, y, z);
			}
		});
		if (found[0] == null) {
			throw new AssertionError("Aucun caisson à bord");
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
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[HangarShutterClientTest] {}", message));
	}
}
