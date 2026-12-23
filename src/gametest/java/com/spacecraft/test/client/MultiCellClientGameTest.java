package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellOutlines;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintPlacement;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Blocs de plusieurs cases, côté client (MULTICELL_DESIGN, plan de tests « client » ; captures {@code multicell_NN_*} dans
 * build/run/clientGameTest/screenshots) : galerie du bloc de test dans six orientations (gabarits de débogage numérotés), aperçu de
 * l'outil bleu puis rouge (une case gênée), contour d'un seul tenant dans le monde et à bord d'un vaisseau tourné de 20° ; rapport de
 * budget (états, quads distincts, temps de rechargement).
 */
public class MultiCellClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Rangée de la galerie du bloc de test (six orientations, tous les 6 blocs le long de x). */
	private static final BlockPos GALLERY = new BlockPos(0, GROUND, 0);
	/** Case cliquée de l'aperçu de l'outil (sol), et position du joueur. */
	private static final BlockPos PREVIEW_CLICK = new BlockPos(4, GROUND - 1, 24);
	/** Vaisseau : pont de 6 × 6, bloc de test dessus. */
	private static final BlockPos SHIP_DECK = new BlockPos(30, GROUND + 6, 0);
	private static final ShapeOrientation[] GALLERY_ORIENTATIONS = {ShapeOrientation.NORTH_UP, ShapeOrientation.EAST_UP, ShapeOrientation.SOUTH_UP,
		ShapeOrientation.WEST_UP, ShapeOrientation.UP_NORTH, ShapeOrientation.NORTH_DOWN};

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
			buildGallery(server);
			AssemblerScenes.build(server);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			AssemblerScenes.gallery(context, world, server);
			AssemblerScenes.preview(context, world, server);
			server.runCommand("gamemode spectator @a");
			AssemblerScenes.ship(context, world, server);
			AssemblerScenes.item(context, world, server);
			gallery(context, world, server);
			preview(context, world, server);
			outlines(context, world, server);
			ship(context, world, server);
			MultiCellBudget.measure(context, "blocs à empreinte", "assembler", "test_footprint", "survival_kit");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name);
	}

	/** {@code /setblock} de la case principale du bloc de test : {@code onPlace} pose les 23 autres cases. */
	static String testBlock(ShapeOrientation orientation) {
		return "spacecraft:test_footprint[part=" + MultiCellSpecs.TEST_FOOTPRINT.footprint().mainPart() + ",orientation=" + orientation.getSerializedName()
			+ "]";
	}

	/** Case principale d'un bloc de test d'orientation donnée dont la boîte commence en {@code min}. */
	static BlockPos mainFor(BlockPos min, ShapeOrientation orientation) {
		int[] box = MultiCellSpecs.TEST_FOOTPRINT.footprint().bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	// --- Bloc de test --------------------------------------------------------------------------------------

	private static void buildGallery(TestServerContext server) {
		for (int i = 0; i < GALLERY_ORIENTATIONS.length; i++) {
			ShapeOrientation orientation = GALLERY_ORIENTATIONS[i];
			BlockPos main = mainFor(GALLERY.east(6 * i), orientation);
			server.runCommand("setblock " + pos(main) + " " + testBlock(orientation));
		}
	}

	/** Galerie : six orientations vues de biais (numéros des cases, avant ambre, dessus marqué d'une flèche vers l'avant). */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 center = new Vec3(GALLERY.getX() + 16.0, GALLERY.getY() + 1.5, GALLERY.getZ() + 2.0);
		look(server, center.add(-6.0, 9.0, -14.0), center);
		shot(context, world, "multicell_01_test_galerie");
		look(server, center.add(6.0, 7.0, 15.0), center);
		shot(context, world, "multicell_02_test_galerie_dos");
	}

	/**
	 * Aperçu de l'outil (joueur en créatif, bloc de test sélectionné, regard vers le sol) : toute l'empreinte en bleu, contour d'un
	 * seul tenant ; puis un bloc de pierre dans une case : cette case passe au rouge, les autres restent bleues.
	 */
	private static void preview(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.TEST_FOOTPRINT),
				ConstructionSelectPayload.AUTO);
		});
		// Joueur debout sur le sol (créatif sans vol : il ne tomberait pas d'ailleurs), à 3,6 blocs de la case visée.
		Vec3 target = Vec3.atCenterOf(PREVIEW_CLICK).add(0.0, 0.5, 0.0);
		Vec3 eye = new Vec3(target.x - 2.0, GROUND + 1.62, target.z - 3.0);
		look(server, eye, target);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(10);
		shot(context, world, "multicell_03_apercu_bleu");
		// Case (1,2,3) de la pose prévue : regard vers le sud (joueur au nord-ouest de la cible), avant vers le nord.
		Direction facing = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getDirection());
		ShapeOrientation orientation = ShapeOrientation.fromBaseAndBack(Direction.DOWN, facing.getOpposite());
		Footprint footprint = MultiCellSpecs.TEST_FOOTPRINT.footprint();
		FootprintPlacement.Result result = FootprintPlacement.solve(footprint, orientation, PREVIEW_CLICK.above(), Direction.UP);
		BlockPos blocked = footprint.cell(result.main(), orientation, footprint.part(1, 2, 3));
		server.runCommand("setblock " + pos(blocked) + " minecraft:stone");
		context.waitTicks(6);
		shot(context, world, "multicell_04_apercu_rouge");
		server.runCommand("setblock " + pos(blocked) + " minecraft:air");
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().clearContent());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
	}

	/** Contour d'un seul tenant d'un bloc de la galerie visé (case secondaire visée), main vide. */
	private static void outlines(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		// Bloc de la galerie tourné vers l'est : boîte x 6..9, y sol..sol+2, z 0..1 ; visée au milieu de sa face nord (z = 0).
		Vec3 aim = new Vec3(GALLERY.getX() + 7.5, GALLERY.getY() + 1.5, GALLERY.getZ());
		look(server, aim.add(-1.0, 0.8, -3.0), aim);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitTicks(4);
		int before = MultiCellOutlines.outlinesDrawn();
		shot(context, world, "multicell_05_contour_monde");
		context.waitTicks(2);
		String hit = context.computeOnClient(minecraft -> minecraft.hitResult + " " + (minecraft.hitResult instanceof net.minecraft.world.phys.BlockHitResult block
			? block.getBlockPos() + " " + minecraft.level.getBlockState(block.getBlockPos()) + " " + block.getType() : "") + " joueur " + minecraft.player.position()
			+ " hideGui " + minecraft.gui.hud.isHidden());
		if (MultiCellOutlines.outlinesDrawn() <= before) {
			throw new AssertionError("contour d'un seul tenant non dessiné dans le monde ; visée : " + hit);
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
	}

	/** Vaisseau tourné de 20° portant un bloc de test : rendu du maillage, puis contour d'un seul tenant à bord. */
	private static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(5, 0, 5)) + " spacecraft:light_armor_block");
		BlockPos main = mainFor(SHIP_DECK.offset(2, 1, 1), ShapeOrientation.NORTH_UP);
		server.runCommand("setblock " + pos(main) + " " + testBlock(ShapeOrientation.NORTH_UP));
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(10);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(2.5, 2.0, 2.5);
		look(server, center.add(-7.0, 5.0, -9.0), center);
		shot(context, world, "multicell_06_vaisseau_tourne");
		look(server, center.add(-1.8, 1.2, -4.2), center.add(0.0, 0.5, -1.0));
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		context.waitTicks(4);
		shot(context, world, "multicell_07_contour_vaisseau");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		SpaceCraft.LOGGER.info("[MultiCell] vaisseau du bloc de test tourné de 20°");
	}
}
