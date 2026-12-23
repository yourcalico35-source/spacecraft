package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellOutlines;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.machine.RefineryBlock;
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
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Raffinerie 2×4×2 côté client (fiche 02, § 9 « validation » ; captures {@code raffinerie_NN_*} dans
 * build/run/clientGameTest/screenshots) : galerie (face, biais, flanc est, flanc ouest calme, dos, dessus, à 20 blocs), quatre paliers
 * et squelette, trois côte à côte, un tube sur chaque port, pièce sombre éclairée par une torche, prise dans un mur d'armure, aperçu
 * de l'outil bleu puis rouge, contour d'un seul tenant, vaisseau tourné de 20°, objet en main et dans l'inventaire (icône au 1/2) ;
 * état visible {@code active} sur les modèles cuits ({@link #modelsFollowTheFurnace}) ; rapport de budget. Avec {@code -PwithCompatMods=sodium,iris}, la même série sous Sodium et Iris.
 */
public class RefineryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final Footprint FOOTPRINT = MultiCellSpecs.REFINERY.footprint();
	/** Raffinerie seule (bouche au nord), boîte x 0–1, z 40–41. */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (boîtes en x = 8, 11, 14, 17). */
	static final BlockPos STAGES = new BlockPos(8, GROUND, 40);
	/** Trois raffineries côte à côte (boîtes en x = 24, 26, 28). */
	static final BlockPos THREE = new BlockPos(24, GROUND, 40);
	/** Raffinerie dont chaque port porte un tube, posée un bloc au-dessus du sol pour le tube du dessous. */
	static final BlockPos TUBES = new BlockPos(36, GROUND + 1, 40);
	/** Pièce sombre (coque d'armure lourde 8 × 6 × 8), raffinerie bouche au sud. */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 54);
	/** Mur d'armure qui enserre une raffinerie (bouche au nord, affleurant). */
	static final BlockPos WALL = new BlockPos(16, GROUND, 54);
	/** Vaisseau : pont 5 × 5 en l'air, raffinerie dessus. */
	static final BlockPos SHIP_DECK = new BlockPos(44, GROUND + 6, 40);
	/** Case cliquée de l'aperçu (sol). */
	static final BlockPos PREVIEW_CLICK = new BlockPos(30, GROUND - 1, 62);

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
			context.runOnClient(RefineryClientGameTest::modelsFollowTheFurnace);
			build(server);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			gallery(context, world, server);
			preview(context, world, server);
			server.runCommand("gamemode spectator @a");
			ship(context, world, server);
			item(context, world, server);
			MultiCellBudget.measure(context, "raffinerie", "refinery", "assembler", "test_footprint");
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	/**
	 * État visible {@code active} sur les modèles cuits (les 16 cases, debout et basculées ; paliers complet et endommagé) : au repos,
	 * aucun quad émissif ; en marche, {@link #MOUTH_GLOW_QUADS} sur la case (0,0,0) (voyant vert du pupitre, sur {@code refinery_console}),
	 * {@link #FURNACE_LOW_GLOW_QUADS} sur (0,1,0) et {@link #FURNACE_HIGH_GLOW_QUADS} sur (1,1,0) (fonte en fusion du four et fentes de
	 * lueur du flanc est, sur {@code refinery_hearth}), rien ailleurs ; au palier partiel, le modèle du repos quelle que soit la marche.
	 */
	static void modelsFollowTheFurnace(Minecraft minecraft) {
		int mouth = FOOTPRINT.part(0, 0, 0);
		int furnaceLow = FOOTPRINT.part(0, 1, 0);
		int furnaceHigh = FOOTPRINT.part(1, 1, 0);
		int checked = VisibleStateModels.check(minecraft, ModBlocks.REFINERY, RefineryBlock.ACTIVE, List.of(false, true),
			List.of("block/refinery_console", "block/refinery_hearth"), (spec, part, rank) -> rank == 0 ? 0
				: part == mouth ? MOUTH_GLOW_QUADS : part == furnaceLow ? FURNACE_LOW_GLOW_QUADS : part == furnaceHigh ? FURNACE_HIGH_GLOW_QUADS : 0);
		SpaceCraft.LOGGER.info("[Raffinerie] modèles cuits : bouche et four allumés en marche seulement ({} quads émissifs vérifiés), repos au"
			+ " palier partiel", checked);
	}

	/** Quads émissifs de la bouche (0,0,0) en marche : les cinq faces visibles du voyant vert du pupitre. */
	private static final int MOUTH_GLOW_QUADS = 5;
	/** Quads émissifs de la case (0,1,0) en marche : sa part de la fonte en fusion du four (face nord). */
	private static final int FURNACE_LOW_GLOW_QUADS = 1;
	/** Quads émissifs de la case (1,1,0) en marche : sa part de la fonte en fusion et les fentes de lueur du flanc est. */
	private static final int FURNACE_HIGH_GLOW_QUADS = 2;

	static String refinery(ShapeOrientation orientation, String stage) {
		return "spacecraft:refinery[part=" + FOOTPRINT.mainPart() + ",orientation=" + orientation.getSerializedName() + ",build_stage=" + stage + "]";
	}

	/** Case principale d'une raffinerie d'orientation donnée dont la boîte commence en {@code min}. */
	static BlockPos mainFor(BlockPos min, ShapeOrientation orientation) {
		int[] box = FOOTPRINT.bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	/** {@code /setblock} de la case principale : {@code onPlace} pose les 15 autres cases. */
	static void place(TestServerContext server, BlockPos min, ShapeOrientation orientation, String stage) {
		server.runCommand("setblock " + pos(mainFor(min, orientation)) + " " + refinery(orientation, stage));
	}

	/** Case (relative au monde) de la case {@code (x, y, z)} du modèle d'une raffinerie dont la boîte commence en {@code min}. */
	static BlockPos cell(BlockPos min, ShapeOrientation orientation, int x, int y, int z) {
		return FOOTPRINT.cell(mainFor(min, orientation), orientation, FOOTPRINT.part(x, y, z));
	}

	static void build(TestServerContext server) {
		place(server, SOLO, ShapeOrientation.NORTH_UP, "complete");
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			place(server, STAGES.east(3 * i), ShapeOrientation.NORTH_UP, stages[i]);
		}
		for (int i = 0; i < 3; i++) {
			place(server, THREE.east(2 * i), ShapeOrientation.NORTH_UP, "complete");
		}
		// Un tube sur chaque port : bas de la façade, dos, dessus de la trémie, dessous ; le tube du dessous repose sur le sol.
		place(server, TUBES, ShapeOrientation.NORTH_UP, "complete");
		server.runCommand("setblock " + pos(cell(TUBES, ShapeOrientation.NORTH_UP, 1, 0, 0).north()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(cell(TUBES, ShapeOrientation.NORTH_UP, 0, 0, 1).south()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(cell(TUBES, ShapeOrientation.NORTH_UP, 0, 3, 1).above()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(cell(TUBES, ShapeOrientation.NORTH_UP, 1, 0, 1).below()) + " spacecraft:conveyor_tube");
		// Pièce sombre : coque d'armure lourde, raffinerie au fond bouche au sud, une torche dans un coin.
		BlockPos far = ROOM.offset(7, 5, 7);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		place(server, ROOM.offset(3, 0, 1), ShapeOrientation.SOUTH_UP, "complete");
		server.runCommand("setblock " + pos(ROOM.offset(1, 0, 6)) + " minecraft:torch");
		// Mur d'armure : la raffinerie prise dans un massif d'armure légère, seule sa façade (nord) dégagée.
		server.runCommand("fill " + pos(WALL.offset(-2, 0, 0)) + " " + pos(WALL.offset(3, 4, 3)) + " spacecraft:light_armor_block");
		server.runCommand("fill " + pos(WALL) + " " + pos(WALL.offset(1, 3, 1)) + " minecraft:air");
		place(server, WALL, ShapeOrientation.NORTH_UP, "complete");
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = new Vec3(SOLO.getX() + 1.0, SOLO.getY() + 2.0, SOLO.getZ() + 1.0);
		look(server, c.add(0.0, 0.3, -6.2), c);
		shot(context, world, "raffinerie_01_face");
		look(server, c.add(4.6, 2.8, -4.8), c);
		shot(context, world, "raffinerie_02_biais");
		look(server, c.add(6.2, 0.4, 0.0), c);
		shot(context, world, "raffinerie_03_flanc_est");
		look(server, c.add(-6.2, 0.4, 0.0), c);
		shot(context, world, "raffinerie_04_flanc_ouest");
		look(server, c.add(-3.6, 2.6, 5.4), c);
		shot(context, world, "raffinerie_05_dos");
		look(server, c.add(0.0, 5.2, 0.1), c.add(0.0, 2.0, 0.0));
		shot(context, world, "raffinerie_06_dessus");
		Vec3 front = new Vec3(SOLO.getX() + 1.0, SOLO.getY() + 1.4, SOLO.getZ());
		look(server, front.add(-0.4, 0.2, -2.4), front);
		shot(context, world, "raffinerie_07_bouche");
		look(server, c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, "raffinerie_08_20_blocs");
		Vec3 stages = new Vec3(STAGES.getX() + 5.0, STAGES.getY() + 2.0, STAGES.getZ() + 1.0);
		look(server, stages.add(-1.5, 3.5, -10.5), stages);
		shot(context, world, "raffinerie_09_paliers");
		Vec3 frame = new Vec3(STAGES.getX() + 10.0, STAGES.getY() + 2.0, STAGES.getZ() + 1.0);
		look(server, frame.add(3.4, 2.2, -4.0), frame);
		shot(context, world, "raffinerie_10_squelette");
		Vec3 three = new Vec3(THREE.getX() + 3.0, THREE.getY() + 2.0, THREE.getZ() + 1.0);
		look(server, three.add(-4.5, 3.5, -8.0), three);
		shot(context, world, "raffinerie_11_trois");
		Vec3 tubes = new Vec3(TUBES.getX() + 1.0, TUBES.getY() + 2.0, TUBES.getZ() + 1.0);
		look(server, tubes.add(4.4, 2.4, -5.0), tubes);
		shot(context, world, "raffinerie_12_tubes");
		look(server, tubes.add(-4.0, 3.6, 5.0), tubes);
		shot(context, world, "raffinerie_13_tubes_dos");
		look(server, tubes.add(3.0, -2.4, -3.5), tubes.add(0.0, -1.5, 0.0));
		shot(context, world, "raffinerie_14_tubes_dessous");
		Vec3 room = new Vec3(ROOM.getX() + 3.0, ROOM.getY() + 2.0, ROOM.getZ() + 2.0);
		look(server, room.add(-1.8, 1.0, 4.4), room);
		shot(context, world, "raffinerie_15_piece_sombre");
		Vec3 wall = new Vec3(WALL.getX() + 1.0, WALL.getY() + 2.0, WALL.getZ());
		look(server, wall.add(3.0, 1.6, -5.0), wall);
		shot(context, world, "raffinerie_16_mur");
		look(server, wall.add(0.0, 0.2, -3.0), wall.add(0.0, -0.4, 0.5));
		shot(context, world, "raffinerie_17_mur_face");
	}

	/** Aperçu de l'outil, la raffinerie sélectionnée : bleu, puis rouge avec un bloc dans une case du sommet. */
	static void preview(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.REFINERY),
				ConstructionSelectPayload.AUTO);
		});
		Vec3 target = Vec3.atCenterOf(PREVIEW_CLICK).add(0.0, 0.5, 0.0);
		// Joueur au sud, regard vers le nord : bouche vers lui. La visée reste sur le sol (portée de 4,6 blocs) : champ de 110° pour
		// cadrer les quatre cases de l'aperçu, rendu au champ normal ensuite.
		Vec3 eye = new Vec3(target.x + 1.0, GROUND + 1.62, target.z + 4.2);
		look(server, eye, target);
		int fov = context.computeOnClient(minecraft -> minecraft.options.fov().get());
		context.runOnClient(minecraft -> {
			minecraft.options.fov().set(110);
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		// Le temps que le message de barre d'action (sélection) s'efface.
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "raffinerie_18_apercu_bleu");
		Direction facing = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getDirection());
		ShapeOrientation orientation = ShapeOrientation.fromBaseAndBack(Direction.DOWN, facing.getOpposite());
		FootprintPlacement.Result result = FootprintPlacement.solve(FOOTPRINT, orientation, PREVIEW_CLICK.above(), Direction.UP);
		BlockPos blocked = FOOTPRINT.cell(result.main(), orientation, FOOTPRINT.part(1, 3, 0));
		server.runCommand("setblock " + pos(blocked) + " minecraft:stone");
		context.waitTicks(6);
		shot(context, world, "raffinerie_19_apercu_rouge");
		server.runCommand("setblock " + pos(blocked) + " minecraft:air");
		// Contour d'un seul tenant, main vide, visée sur une case du flanc est de la raffinerie seule (à 4,4 blocs, champ de 110°).
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().clearContent());
		Vec3 aim = new Vec3(SOLO.getX() + 2.0, SOLO.getY() + 1.5, SOLO.getZ() + 1.0);
		look(server, aim.add(3.4, 1.0, -2.6), aim);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		context.waitTicks(4);
		int before = MultiCellOutlines.outlinesDrawn();
		shot(context, world, "raffinerie_20_contour");
		context.waitTicks(2);
		if (MultiCellOutlines.outlinesDrawn() <= before) {
			throw new AssertionError("contour de la raffinerie non dessiné");
		}
		context.runOnClient(minecraft -> {
			minecraft.options.fov().set(fov);
			HudVisibility.hide(minecraft, true);
		});
	}

	/** Vaisseau tourné de 20° portant une raffinerie (maillage du mod), puis contour à bord. */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(4, 0, 4)) + " spacecraft:light_armor_block");
		place(server, SHIP_DECK.offset(1, 1, 1), ShapeOrientation.NORTH_UP, "complete");
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(10);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(2.0, 2.0, 2.0);
		look(server, center.add(-5.5, 3.5, -7.5), center);
		shot(context, world, "raffinerie_21_vaisseau_20deg");
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().clearContent());
		look(server, center.add(3.2, 0.8, -3.0), center.add(0.0, -0.4, -0.6));
		int fov = context.computeOnClient(minecraft -> minecraft.options.fov().get());
		context.runOnClient(minecraft -> {
			minecraft.options.fov().set(110);
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(4);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "raffinerie_22_vaisseau_contour");
		context.runOnClient(minecraft -> {
			minecraft.options.fov().set(fov);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
		SpaceCraft.LOGGER.info("[Raffinerie] vaisseau tourné de 20°");
	}

	/** L'objet de la raffinerie : en main (première personne) et dans l'inventaire (icône au 1/2). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.REFINERY.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.ASSEMBLER.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.SURVIVAL_KIT.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.BATTERY.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 8.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "raffinerie_23_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "raffinerie_24_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
