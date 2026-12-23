package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Galerie commune des propulseurs à empreinte (fiches 07 à 09, petits de 1×1×2 ; captures {@code <préfixe>_NN_*} dans
 * build/run/clientGameTest/screenshots). D'abord les modèles cuits (24 orientations × L cases × 4 paliers : quads présents, aucune
 * texture manquante, seules les textures du bloc et les communes, quads émissifs attendus par case aux paliers complet et
 * endommagé, aucun au palier partiel), puis le budget, puis les scènes : face (bouche), biais, flanc est, dos, dessus, à 20 blocs,
 * quatre paliers, trois orientations, deux propulseurs sur un mur, pièce sombre éclairée par une torche, vaisseau tourné de 20°,
 * objet en main et dans l'inventaire ; scène propre au bloc en plus ({@link Config#extra}).
 */
final class ThrusterGallery {
	private static final int GROUND = -60;
	/** Propulseur seul, tuyère au nord : dos (case principale) en z = 40, bouche en z = 40 − (L − 1). */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 6, 8, 10, 12), tuyère au nord. */
	static final BlockPos STAGES = new BlockPos(6, GROUND, 40);
	/** Orientations : tuyère en haut (x = 18), à l'est (x = 20), en bas sous un bloc d'appui (x = 25). */
	static final BlockPos ORIENT = new BlockPos(18, GROUND, 40);
	/** Pièce sombre (coque d'armure lourde 5 × 4 × 5), propulseur couché le long du fond, tuyère au sud. */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 50);
	/** Mur d'armure légère 3 × 2 ; deux propulseurs montés sur sa face nord, tuyère au nord. */
	static final BlockPos WALL = new BlockPos(12, GROUND, 54);
	/** Vaisseau : pont 3 × 3 en l'air, poste dessus, un propulseur à l'arrière et un dessous. */
	static final BlockPos SHIP_DECK = new BlockPos(30, GROUND + 5, 40);
	/** Scène propre au bloc. */
	static final BlockPos EXTRA = new BlockPos(24, GROUND + 1, 50);

	/**
	 * Bloc montré : {@code emissive[part]} quads émissifs attendus par case (paliers complet et endommagé) ; {@code extra} : scène en
	 * plus, posée en {@link #EXTRA} et prise par la galerie (peut être null).
	 */
	record Config(Block block, String label, String prefix, int[] emissive, Extra extra) {
		String id() {
			return BuiltInRegistries.BLOCK.getKey(block).getPath();
		}

		int length() {
			return ((FootprintBlock) block).spec().footprint().parts();
		}
	}

	/** Scène propre au bloc : pose, puis prise de vue. */
	interface Extra {
		void build(TestServerContext server);

		void shoot(ClientGameTestContext context, TestSingleplayerContext world);
	}

	private ThrusterGallery() {
	}

	static void run(ClientGameTestContext context, Config config, String... tracked) {
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(minecraft -> modelsAreComplete(minecraft, config));
			MultiCellBudget.measure(context, config.label(), tracked);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			freezeTime(server);
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			build(server, config);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			gallery(context, world, config);
			ship(context, world, server, config);
			item(context, world, server, config);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	/**
	 * Heure figée : règle {@code advance_time} posée par l'API typée côté serveur, puis relue ; échec si elle n'a pas pris. La commande
	 * « gamerule doDaylightCycle false » est refusée en 26.1 (règle renommée), sans exception : l'heure avançait et changeait le ciel
	 * et la lumière selon le nombre de ticks avant chaque capture (comparaison avant/après de docs/MULTICELL_L2_DESIGN.md §12.1).
	 */
	static void freezeTime(TestServerContext server) {
		server.runOnServer(s -> s.getGameRules().set(GameRules.ADVANCE_TIME, false, s));
		boolean advancing = server.computeOnServer(s -> s.getGameRules().get(GameRules.ADVANCE_TIME));
		if (advancing) {
			throw new AssertionError("règle advance_time encore vraie après sa pose : l'heure avance pendant les captures");
		}
	}

	static void modelsAreComplete(Minecraft minecraft, Config config) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		FootprintBlock block = (FootprintBlock) config.block();
		Footprint footprint = block.spec().footprint();
		String own = "block/" + config.id() + "_";
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockState main = config.block().defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation);
			for (BuildStage stage : BuildStage.values()) {
				for (int part = 0; part < footprint.parts(); part++) {
					BlockState state = block.cellState(main, part).setValue(BuildStage.PROPERTY, stage);
					List<BakedQuad> quads = quads(models.get(state));
					String what = config.id() + " " + orientation.getSerializedName() + " " + stage.getSerializedName() + " case " + part;
					if (footprint.interior(part)) {
						// Case intérieure (aucune face sur l'enveloppe, GUIDE_STYLE §4.1) : modèle vide voulu (gros hydrogène 4×3×4).
						check(quads.isEmpty(), what + " : case intérieure non vide");
						continue;
					}
					check(!quads.isEmpty(), what + " : modèle vide");
					Set<String> sprites = new HashSet<>();
					for (BakedQuad quad : quads) {
						sprites.add(quad.materialInfo().sprite().contents().name().getPath());
					}
					check(sprites.stream().noneMatch(name -> name.contains("missingno")), what + " : texture manquante " + sprites);
					if (stage == BuildStage.FRAME) {
						continue;
					}
					check(sprites.stream().allMatch(name -> name.startsWith(own) || name.startsWith("block/machine_")), what + " : textures " + sprites);
					long emissive = quads.stream().filter(quad -> quad.materialInfo().lightEmission() > 0).count();
					long expected = stage == BuildStage.PARTIAL ? 0 : config.emissive()[part];
					check(config.emissive()[part] < 0 || emissive == expected, what + " : " + emissive + " quads émissifs, attendu " + expected);
				}
			}
		}
		SpaceCraft.LOGGER.info("[Propulseur] {} : modèles cuits complets (24 orientations, {} cases, 4 paliers), émissifs conformes", config.id(),
			footprint.parts());
	}

	private static List<BakedQuad> quads(BlockStateModel model) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		List<BakedQuad> quads = new ArrayList<>();
		for (BlockStateModelPart part : parts) {
			quads.addAll(part.getQuads(null));
			for (Direction side : Direction.values()) {
				quads.addAll(part.getQuads(side));
			}
		}
		return quads;
	}

	static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	/** Pose un propulseur par sa case principale, le dos ({@code onPlace} pose les autres cases) ; échec si une case manque. */
	static void place(TestServerContext server, Config config, BlockPos main, String orientation, String stage) {
		server.runCommand("setblock " + pos(main) + " spacecraft:" + config.id() + "[orientation=" + orientation + ",build_stage=" + stage + "]");
		server.runOnServer(s -> {
			BlockState state = s.overworld().getBlockState(main);
			if (!(state.getBlock() instanceof FootprintBlock block) || !block.isMain(state)) {
				throw new AssertionError("pas de case principale en " + main.toShortString() + " : " + state);
			}
			Footprint footprint = block.spec().footprint();
			for (int part = 0; part < footprint.parts(); part++) {
				BlockPos cell = footprint.cell(main, FootprintBlock.orientation(state), part);
				if (!s.overworld().getBlockState(cell).is(config.block())) {
					throw new AssertionError("case " + part + " absente en " + cell.toShortString());
				}
			}
		});
	}

	static void build(TestServerContext server, Config config) {
		int length = config.length();
		place(server, config, SOLO, "north_up", "complete");
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			place(server, config, STAGES.east(2 * i), "north_up", stages[i]);
		}
		place(server, config, ORIENT, "up_north", "complete");
		place(server, config, ORIENT.east(2), "east_up", "complete");
		server.runCommand("setblock " + pos(ORIENT.offset(7, length + 1, 0)) + " spacecraft:light_armor_block");
		place(server, config, ORIENT.offset(7, length, 0), "down_north", "complete");
		BlockPos far = ROOM.offset(4, 3, 4);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		place(server, config, ROOM.offset(2, 0, 1), "south_up", "complete");
		server.runCommand("setblock " + pos(ROOM.offset(3, 0, 3)) + " minecraft:torch");
		server.runCommand("fill " + pos(WALL.offset(-1, 0, 0)) + " " + pos(WALL.offset(1, 1, 0)) + " spacecraft:light_armor_block");
		place(server, config, WALL.offset(-1, 0, -1), "north_up", "complete");
		place(server, config, WALL.offset(1, 1, -1), "north_up", "complete");
		if (config.extra() != null) {
			config.extra().build(server);
		}
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, Config config) {
		int length = config.length();
		double s = (length + 2) / 5.0;
		String p = config.prefix() + "_";
		Vec3 c = Vec3.atCenterOf(SOLO).add(0.0, 0.0, -(length - 1) / 2.0);
		Vec3 mouth = Vec3.atCenterOf(SOLO.north(length - 1));
		look(world.getServer(), mouth.add(0.0, 0.25, -1.7), mouth);
		shot(context, world, p + "01_face");
		look(world.getServer(), c.add(2.4 * s, 1.4 * s, -2.6 * s), c);
		shot(context, world, p + "02_biais");
		look(world.getServer(), c.add(3.2 * s, 0.3, 0.0), c);
		shot(context, world, p + "03_flanc_est");
		Vec3 plate = Vec3.atCenterOf(SOLO);
		look(world.getServer(), plate.add(-1.0, 0.8, 1.9), plate);
		shot(context, world, p + "04_dos");
		look(world.getServer(), c.add(0.0, 3.3 * s, 0.1), c);
		shot(context, world, p + "05_dessus");
		look(world.getServer(), c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, p + "06_20_blocs");
		Vec3 stages = Vec3.atCenterOf(STAGES.east(3)).add(0.0, 0.0, -(length - 1) / 2.0);
		look(world.getServer(), stages.add(-1.4, 2.6, -5.4), stages);
		shot(context, world, p + "07_paliers");
		Vec3 orient = Vec3.atCenterOf(ORIENT.offset(3, 1, 0));
		look(world.getServer(), orient.add(-1.5, 1.6, -6.2), orient);
		shot(context, world, p + "08_orientations");
		Vec3 wall = Vec3.atCenterOf(WALL.offset(0, 0, -1)).add(0.0, 0.5, -(length - 1) / 2.0);
		look(world.getServer(), wall.add(-2.8 * s, 1.8 * s, -3.0 * s), wall);
		shot(context, world, p + "09_mur");
		Vec3 room = Vec3.atCenterOf(ROOM.offset(2, 0, 2));
		look(world.getServer(), new Vec3(ROOM.getX() + 1.3, GROUND + 2.3, ROOM.getZ() + 3.8), room);
		shot(context, world, p + "10_piece_sombre");
		if (config.extra() != null) {
			config.extra().shoot(context, world);
		}
	}

	/** Vaisseau tourné de 20° : un propulseur à l'arrière (tuyère au sud) et un dessous (tuyère en bas), maillage du mod. */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Config config) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP_DECK.offset(1, 1, 0)) + " spacecraft:cockpit[orientation=north_up]");
		place(server, config, SHIP_DECK.offset(1, 0, 3), "south_up", "complete");
		place(server, config, SHIP_DECK.offset(1, -1, 1), "down_north", "complete");
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(15);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(1.0, -0.5, 2.0);
		look(server, center.add(5.2, 1.6, 4.4), center);
		shot(context, world, config.prefix() + "_11_vaisseau_20deg");
	}

	/** L'objet : en main (première personne) et dans l'inventaire (icône composite ; avec les autres propulseurs et le réacteur). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Config config) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(config.block().asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.ATMOSPHERIC_THRUSTER.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.ION_THRUSTER.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.HYDROGEN_THRUSTER.asItem()));
			player.getInventory().setItem(4, new ItemStack(ModBlocks.SMALL_REACTOR.asItem()));
			// Grand atmosphérique : icône au 1/2, tournée comme le petit (retournement du lot C, vues compensées).
			player.getInventory().setItem(5, new ItemStack(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 8.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, config.prefix() + "_12_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, config.prefix() + "_13_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
