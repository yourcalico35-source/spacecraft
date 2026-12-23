package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.client.render.multicell.MultiCellOutlines;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Scènes de l'assembleur pour {@link MultiCellClientGameTest} (fiche 01, § 8 « validation » ; captures {@code multicell_1N_*}) :
 * galerie (face, biais, flanc, dos, dessus, à 20 blocs), quatre paliers, pièce sombre à la torche, trois côte à côte (ports face à
 * face), pris dans un mur d'armure, un tube sur chaque port, aperçu de l'outil bleu puis rouge, contour, vaisseau tourné de 20°,
 * objet en main et dans l'inventaire (icône composite).
 */
final class AssemblerScenes {
	private static final int GROUND = -60;
	/** Assembleur seul (avant au nord : z = 40, cellule en z = 41). */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 8, 10, 12, 14). */
	static final BlockPos STAGES = new BlockPos(8, GROUND, 40);
	/** Trois assembleurs côte à côte (x = 20, 21, 22). */
	static final BlockPos THREE = new BlockPos(20, GROUND, 40);
	/** Assembleur dont chaque port porte un tube. */
	static final BlockPos TUBES = new BlockPos(30, GROUND, 40);
	/** Pièce sombre (coque d'armure lourde 7 × 5 × 7). */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 52);
	/** Mur d'armure qui enserre un assembleur (avant au nord, affleurant). */
	static final BlockPos WALL = new BlockPos(14, GROUND, 52);
	/** Vaisseau : pont 5 × 5 en l'air, assembleur dessus. */
	static final BlockPos SHIP_DECK = new BlockPos(40, GROUND + 6, 40);
	/** Case cliquée de l'aperçu (sol). */
	static final BlockPos PREVIEW_CLICK = new BlockPos(30, GROUND - 1, 60);

	private AssemblerScenes() {
	}

	static String assembler(String orientation, String stage) {
		return "spacecraft:assembler[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	static void build(TestServerContext server) {
		server.runCommand("setblock " + pos(SOLO) + " " + assembler("north_up", "complete"));
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + pos(STAGES.east(2 * i)) + " " + assembler("north_up", stages[i]));
		}
		for (int i = 0; i < 3; i++) {
			server.runCommand("setblock " + pos(THREE.east(i)) + " " + assembler("north_up", "complete"));
		}
		// Un tube sur chaque port : flancs et dessous de la tête, dos de la cellule.
		server.runCommand("setblock " + pos(TUBES) + " " + assembler("north_up", "complete"));
		server.runCommand("setblock " + pos(TUBES.east()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.west()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.below()) + " spacecraft:conveyor_tube");
		server.runCommand("setblock " + pos(TUBES.south(2)) + " spacecraft:conveyor_tube");
		// Pièce sombre : coque d'armure lourde, assembleur au milieu, une torche dans un coin.
		BlockPos far = ROOM.offset(6, 4, 6);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		server.runCommand("setblock " + pos(ROOM.offset(3, 0, 2)) + " " + assembler("south_up", "complete"));
		server.runCommand("setblock " + pos(ROOM.offset(1, 0, 5)) + " minecraft:torch");
		// Mur d'armure : l'assembleur pris dans un massif d'armure légère, seule sa face avant (nord) dégagée.
		server.runCommand("fill " + pos(WALL.offset(-2, 0, 0)) + " " + pos(WALL.offset(2, 2, 3)) + " spacecraft:light_armor_block");
		server.runCommand("fill " + pos(WALL) + " " + pos(WALL.south()) + " minecraft:air");
		server.runCommand("setblock " + pos(WALL) + " " + assembler("north_up", "complete"));
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = new Vec3(SOLO.getX() + 0.5, SOLO.getY() + 0.5, SOLO.getZ() + 1.0);
		look(server, c.add(0.0, 0.6, -2.6), c.add(0.0, 0.0, -1.0));
		shot(context, world, "multicell_10_assembleur_face");
		look(server, c.add(2.3, 1.6, -2.4), c);
		shot(context, world, "multicell_11_assembleur_biais");
		look(server, c.add(3.0, 0.4, 0.0), c);
		shot(context, world, "multicell_12_assembleur_flanc_est");
		look(server, c.add(-1.8, 1.5, 2.6), c);
		shot(context, world, "multicell_13_assembleur_dos");
		look(server, c.add(0.0, 3.2, 0.1), c);
		shot(context, world, "multicell_14_assembleur_dessus");
		look(server, c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, "multicell_15_assembleur_20_blocs");
		Vec3 stages = new Vec3(STAGES.getX() + 3.5, STAGES.getY() + 0.5, STAGES.getZ() + 1.0);
		look(server, stages.add(-1.5, 2.8, -4.8), stages);
		shot(context, world, "multicell_16_assembleur_paliers");
		Vec3 frame = Vec3.atCenterOf(STAGES.east(6)).add(0.0, 0.0, 0.5);
		look(server, frame.add(1.8, 1.2, -2.0), frame);
		shot(context, world, "multicell_17_assembleur_squelette");
		Vec3 three = new Vec3(THREE.getX() + 1.5, THREE.getY() + 0.5, THREE.getZ() + 1.0);
		look(server, three.add(-2.2, 2.2, -3.8), three);
		shot(context, world, "multicell_18_assembleur_trois");
		Vec3 tubes = new Vec3(TUBES.getX() + 0.5, TUBES.getY() + 0.5, TUBES.getZ() + 1.0);
		look(server, tubes.add(2.6, 1.8, -2.6), tubes);
		shot(context, world, "multicell_19_assembleur_tubes");
		look(server, tubes.add(-2.4, 1.2, 2.8), tubes);
		shot(context, world, "multicell_20_assembleur_tubes_dos");
		Vec3 room = new Vec3(ROOM.getX() + 3.5, ROOM.getY() + 0.5, ROOM.getZ() + 2.0);
		look(server, room.add(-1.6, 1.6, 2.8), room);
		shot(context, world, "multicell_21_assembleur_piece_sombre");
		Vec3 wall = new Vec3(WALL.getX() + 0.5, WALL.getY() + 0.5, WALL.getZ());
		look(server, wall.add(1.8, 1.4, -2.6), wall);
		shot(context, world, "multicell_22_assembleur_mur");
		look(server, wall.add(0.0, 0.6, -1.6), wall.add(0.0, 0.0, 0.5));
		shot(context, world, "multicell_23_assembleur_mur_face");
	}

	/** Aperçu de l'outil, l'assembleur sélectionné : bleu, puis rouge avec un bloc dans la case de la cellule. */
	static void preview(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(ModBlocks.ASSEMBLER),
				ConstructionSelectPayload.AUTO);
		});
		Vec3 target = Vec3.atCenterOf(PREVIEW_CLICK).add(0.0, 0.5, 0.0);
		// Joueur au sud, regard vers le nord : tête de l'assembleur vers lui, cellule au nord de la case visée.
		Vec3 eye = new Vec3(target.x + 1.2, GROUND + 1.62, target.z + 3.2);
		look(server, eye, target);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(10);
		shot(context, world, "multicell_24_assembleur_apercu_bleu");
		BlockPos cell = PREVIEW_CLICK.above().north();
		server.runCommand("setblock " + pos(cell.above()) + " minecraft:stone");
		server.runCommand("setblock " + pos(cell) + " minecraft:stone");
		context.waitTicks(6);
		shot(context, world, "multicell_25_assembleur_apercu_rouge");
		server.runCommand("fill " + pos(cell) + " " + pos(cell.above()) + " minecraft:air");
		// Contour d'un seul tenant, main vide, visée sur la cellule de l'assembleur seul (flanc est).
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().clearContent());
		Vec3 aim = new Vec3(SOLO.getX() + 1.0, SOLO.getY() + 0.5, SOLO.getZ() + 1.5);
		look(server, aim.add(2.4, 1.0, -1.2), aim);
		context.waitTicks(4);
		int before = MultiCellOutlines.outlinesDrawn();
		shot(context, world, "multicell_26_assembleur_contour");
		context.waitTicks(2);
		if (MultiCellOutlines.outlinesDrawn() <= before) {
			throw new AssertionError("contour de l'assembleur non dessiné");
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
	}

	/** Vaisseau tourné de 20° portant un assembleur (maillage du mod), puis contour à bord. */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(4, 0, 4)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP_DECK.offset(2, 1, 1)) + " " + assembler("north_up", "complete"));
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(10);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(2.0, 1.0, 2.0);
		look(server, center.add(-3.5, 2.5, -4.5), center);
		shot(context, world, "multicell_27_assembleur_vaisseau_20deg");
		// Contour à bord : joueur en créatif (un spectateur n'a pas de contour), main vide, visée sur la cellule.
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().getInventory().clearContent());
		look(server, center.add(2.2, 1.0, -1.6), center.add(0.0, 0.0, 0.5));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(4);
		shot(context, world, "multicell_28_assembleur_vaisseau_contour");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
	}

	/** L'objet de l'assembleur : en main (première personne) et dans l'inventaire (icône composite). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.ASSEMBLER.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.TEST_FOOTPRINT.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.REFINERY.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 6.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 2.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(6);
		shot(context, world, "multicell_29_assembleur_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "multicell_30_assembleur_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
