package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.pos;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Footprints;
import com.spacecraft.test.TestPlayers;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Galerie des 18 modèles redessinés des anciens blocs (cabine passager comprise, qui partage celui du cockpit), captures
 * {@code refait_<bloc>_NN_*} dans build/run/clientGameTest/screenshots. D'abord les modèles cuits : des quads à tous les états (une case
 * peut être vide, pas le bloc), aucune texture manquante. Puis chaque bloc seul, cadré au plus près (champ de 30°) : de face, de dos, en
 * construction, de nuit, allumé, à bord sur un pont peint ; les propulseurs en pleine poussée ; les quatre places occupées à bord ; enfin
 * l'objet en main et dans l'inventaire.
 */
public class RedesignedBlockGalleryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final int FOV = 30;
	private static final List<Block> BLOCKS = List.of(ModBlocks.COCKPIT, ModBlocks.PASSENGER_CABIN, ModBlocks.PILOT_SEAT, ModBlocks.PASSENGER_SEAT,
		ModBlocks.REMOTE_CONTROL, ModBlocks.CAMERA, ModBlocks.CONVEYOR_SORTER, ModBlocks.BATTERY, ModBlocks.ADVANCED_BATTERY, ModBlocks.REFINERY,
		ModBlocks.SMALL_REACTOR, ModBlocks.LARGE_REACTOR, ModBlocks.SURVIVAL_KIT, ModBlocks.ATMOSPHERIC_THRUSTER,
		ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER, ModBlocks.LARGE_ION_THRUSTER, ModBlocks.HYDROGEN_THRUSTER,
		ModBlocks.LARGE_HYDROGEN_THRUSTER);
	/** Coin de la scène, vidée entre deux prises : tout tient dans {@link #REACH} cases autour. */
	private static final BlockPos STAGE = new BlockPos(0, GROUND, 24);
	private static final int REACH = 16;
	private static final BlockPos THRUST = new BlockPos(0, GROUND + 4, 80);
	private static final BlockPos CREW = new BlockPos(40, GROUND + 4, 24);
	private static final List<BuildStage> BUILDING = List.of(BuildStage.FRAME, BuildStage.PARTIAL, BuildStage.DAMAGED);
	private static final int BLUE = 0x2F6FD0;
	private static final String ALICE = "Alice";
	private static final PilotInput FULL = new PilotInput(0, 0, 1, 0, 0, 0);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		ThrusterEffectsClientGameTest.registerDriver();
		int fov = context.computeOnClient(minecraft -> minecraft.options.fov().get());
		double effects = context.computeOnClient(minecraft -> minecraft.options.fovEffectScale().get());
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(RedesignedBlockGalleryClientGameTest::modelsAreComplete);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				minecraft.options.fov().set(FOV);
				minecraft.options.fovEffectScale().set(0.0);
			});
			Scene scene = new Scene(context, world, server);
			scene.look(Vec3.atCenterOf(STAGE).add(0.0, 5.0, -9.0), Vec3.atCenterOf(STAGE));
			context.waitTicks(40);
			for (Block block : BLOCKS) {
				server.runCommand("tick freeze");
				scene.alone(block);
				server.runCommand("tick unfreeze");
				scene.aboard(block);
			}
			scene.thrust(ModBlocks.ATMOSPHERIC_THRUSTER, ThrusterEffectsClientGameTest.Kind.ATMOSPHERIC, new BlockPos(1, 0, 2));
			scene.thrust(ModBlocks.ION_THRUSTER, ThrusterEffectsClientGameTest.Kind.ION, new BlockPos(0, 0, 2));
			scene.thrust(ModBlocks.HYDROGEN_THRUSTER, ThrusterEffectsClientGameTest.Kind.HYDROGEN, new BlockPos(0, 0, 2));
			for (Block block : List.of(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ModBlocks.LARGE_ION_THRUSTER, ModBlocks.LARGE_HYDROGEN_THRUSTER)) {
				scene.thrust(block, null, ThrusterEffectsClientGameTest.largeMain(block));
			}
			scene.crew();
			context.runOnClient(minecraft -> minecraft.options.fov().set(fov));
			scene.items();
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			context.runOnClient(minecraft -> {
				minecraft.options.fov().set(fov);
				minecraft.options.fovEffectScale().set(effects);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private static void modelsAreComplete(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		int states = 0;
		for (Block block : BLOCKS) {
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				List<BakedQuad> quads = ProvisionalModels.quads(models.get(state));
				ThrusterGallery.check(!quads.isEmpty() || MultiCellBlock.isSecondary(state), state + " : modèle vide");
				for (BakedQuad quad : quads) {
					ThrusterGallery.check(!quad.materialInfo().sprite().contents().name().getPath().contains("missingno"), state + " : texture manquante");
				}
				states++;
			}
		}
		SpaceCraft.LOGGER.info("[Refaits] modèles cuits : {} états de {} blocs, aucune texture manquante", states, BLOCKS.size());
	}

	private static String id(Block block) {
		return BuiltInRegistries.BLOCK.getKey(block).getPath();
	}

	/** Bloc entier, avant au nord. */
	private static BlockState north(Block block) {
		return block instanceof FootprintEntityBlock footprint ? footprint.mainState(ShapeOrientation.NORTH_UP)
			: block.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH);
	}

	/** Le même en marche ou chargé ; null si le bloc n'a pas d'état visible. */
	private static BlockState lit(Block block) {
		BlockState state = north(block);
		if (state.hasProperty(BatteryBlock.CHARGE)) {
			return state.setValue(BatteryBlock.CHARGE, BatteryBlock.MAX_CHARGE_LEVEL);
		}
		if (state.hasProperty(ReactorBlock.ACTIVE)) {
			return state.setValue(ReactorBlock.ACTIVE, true);
		}
		return state.hasProperty(RefineryBlock.ACTIVE) ? state.setValue(RefineryBlock.ACTIVE, true) : null;
	}

	/** Taille (est, haut, sud), avant au nord. */
	private static Vec3 size(Block block) {
		if (!(block instanceof FootprintEntityBlock footprint)) {
			return new Vec3(1.0, 1.0, 1.0);
		}
		int[] box = footprint.spec().footprint().bounds(ShapeOrientation.NORTH_UP);
		return new Vec3(box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1);
	}

	/** Case principale du bloc dont le coin bas nord-ouest est en {@code corner}. */
	private static BlockPos main(Block block, BlockPos corner) {
		if (!(block instanceof FootprintEntityBlock footprint)) {
			return corner;
		}
		int[] box = footprint.spec().footprint().bounds(ShapeOrientation.NORTH_UP);
		return corner.offset(-box[0], -box[1], -box[2]);
	}

	private record Scene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		/** Le joueur réel seul est déplacé : les occupants fictifs restent à leur place. */
		private void look(Vec3 eye, Vec3 target) {
			Vec3 d = target.subtract(eye);
			double yaw = Math.toDegrees(Math.atan2(-d.x, d.z));
			double pitch = -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
			server.runCommand(String.format(Locale.ROOT, "tp @a[name=!%s,name=!%s] %.3f %.3f %.3f %.2f %.2f", ALICE, CockpitGalleryClientGameTest.PILOT,
				eye.x, eye.y - 1.62, eye.z, yaw, pitch));
		}

		/**
		 * Prise d'une scène entièrement redessinée ({@code waitForChunksRender} n'attend que la file des sections, pas celles qu'un fil est
		 * en train de refaire), vue depuis {@code from}, au recul où une sphère de rayon {@code radius} remplit la hauteur de l'image.
		 */
		private void take(Vec3 center, double radius, Vec3 from, int width, int height, String name) {
			look(center.add(from.normalize().scale(radius / Math.sin(Math.toRadians(FOV / 2.0)))), center);
			for (int round = 0; round < 2; round++) {
				context.waitTicks(4);
				world.getConnection().waitForChunksRender();
				try {
					Thread.sleep(250L);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
			}
			ShipMeshes.awaitSettled(context, 20);
			context.takeScreenshot(TestScreenshotOptions.of("refait_" + name).withSize(width, height));
		}

		private void put(Block block, BlockPos corner, BlockState state) {
			BlockPos main = main(block, corner);
			server.runOnServer(s -> s.overworld().setBlock(main, state, Block.UPDATE_ALL));
		}

		private void clear(BlockPos corner) {
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(corner.offset(-REACH, 0, -REACH), corner.offset(REACH, 12, REACH))) {
					if (!s.overworld().getBlockState(pos).isAir()) {
						s.overworld().setBlock(pos.immutable(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS);
					}
				}
			});
		}

		/** Bloc seul au sol, monde figé : son état visible reste celui qu'on pose. */
		void alone(Block block) {
			String name = id(block) + "_";
			Vec3 size = size(block);
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add(size.scale(0.5));
			double radius = size.length() * 0.43;
			Vec3 front = new Vec3(0.75, 0.5, -1.0);
			Vec3 back = new Vec3(-0.75, 0.5, 1.0);
			put(block, STAGE, north(block));
			take(center, radius, front, 900, 900, name + "01_face");
			take(center, radius, back, 900, 900, name + "02_dos");
			server.runCommand("time set midnight");
			context.waitTicks(10);
			take(center, radius, front, 900, 900, name + "05_nuit");
			BlockState lit = lit(block);
			if (lit != null) {
				clear(STAGE);
				put(block, STAGE, lit);
				take(center, radius, front, 900, 900, name + "07_allume_nuit");
				server.runCommand("time set noon");
				context.waitTicks(10);
				take(center, radius, front, 900, 900, name + "06_allume");
			}
			server.runCommand("time set noon");
			clear(STAGE);

			int step = (int) size.x + 1;
			for (int i = 0; i < BUILDING.size(); i++) {
				// La caméra regarde le sud : le squelette, à l'est, est à gauche de l'image.
				put(block, STAGE.offset((BUILDING.size() - 1 - i) * step, 0, 0), north(block).setValue(BuildStage.PROPERTY, BUILDING.get(i)));
			}
			double width = 3.0 * step - 1.0;
			Vec3 row = Vec3.atLowerCornerOf(STAGE).add(width / 2.0, size.y / 2.0, size.z / 2.0);
			double high = size.y + 0.5 * size.z;
			double aspect = Math.min(3.2, (width + 0.3 * size.z) / high);
			double rowRadius = Math.max(high, (width + 0.3 * size.z) / aspect) * 0.56 + 0.13 * size.z;
			take(row, rowRadius, new Vec3(0.2, 0.45, -1.0), (int) (700.0 * aspect), 700, name + "03_chantier");
			clear(STAGE);
		}

		/** À bord : le bloc sur un pont peint en bleu (l'armure seule se peint) assemblé en vaisseau, dessiné par le maillage du mod. */
		void aboard(Block block) {
			Vec3 size = size(block);
			BlockPos far = STAGE.offset((int) size.x + 1, 0, (int) size.z + 1);
			server.runCommand("fill " + pos(STAGE) + " " + pos(far) + " spacecraft:light_armor_block");
			int blue = Paint.of(BLUE, PaintFinish.STANDARD);
			server.runOnServer(s -> {
				List<BlockPos> deck = new ArrayList<>();
				BlockPos.betweenClosed(STAGE, far).forEach(cell -> deck.add(cell.immutable()));
				WorldPaintStore.setAll(s.overworld(), deck, cell -> blue);
			});
			put(block, STAGE.offset(1, 1, 1), north(block));
			context.waitTicks(4);
			ShipEntity ship = server.computeOnServer(s -> {
				ShipOperationResult result = ShipAssembler.assemble(s.overworld(), STAGE);
				ThrusterGallery.check(result.success(), "assemblage refusé : " + result.message().getString());
				return result.ship();
			});
			context.waitTicks(20);
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add(1.0 + size.x / 2.0, 0.8 + size.y / 2.0, 1.0 + size.z / 2.0);
			take(center, (size.length() + 0.6) * 0.45, new Vec3(0.75, 0.5, -1.0), 900, 900, id(block) + "_09_a_bord");
			server.runOnServer(s -> ship.discard());
			context.waitTicks(4);
			clear(STAGE);
		}

		/** Propulseur contre un mur, tuyère au sud, à l'arrêt puis à pleine poussée : trois quarts, puis droit dans la bouche. */
		void thrust(Block block, ThrusterEffectsClientGameTest.Kind small, BlockPos main) {
			look(Vec3.atCenterOf(THRUST).add(0.0, 4.0, 12.0), Vec3.atCenterOf(THRUST));
			context.waitTicks(20);
			int ship = small != null ? ThrusterEffectsClientGameTest.walledShip(server, Level.OVERWORLD, small, 1, THRUST, spawned -> {
			}) : ThrusterEffectsClientGameTest.walledLargeShip(server, Level.OVERWORLD, block, THRUST);
			Vec3 size = size(block);
			Vec3 mouth = ThrusterEffectsClientGameTest.mouth(THRUST, block, main);
			double radius = Math.max(size.x, size.y) * 0.5;
			Vec3 side = new Vec3(1.0, 0.45, 1.0);
			Vec3 axis = new Vec3(0.16, 0.12, 1.0);
			context.waitTicks(20);
			take(mouth, radius * 1.1, axis, 900, 900, id(block) + "_10_bouche_arret");
			ThrusterEffectsClientGameTest.drive(ship, FULL);
			context.waitTicks(60);
			take(mouth, radius * 1.1, axis, 900, 900, id(block) + "_11_bouche_poussee");
			take(mouth.add(0.0, 0.0, 0.2 * size.z), radius * 2.3, side, 900, 900, id(block) + "_12_poussee");
			server.runCommand("time set midnight");
			context.waitTicks(10);
			take(mouth.add(0.0, 0.0, 0.2 * size.z), radius * 2.3, side, 900, 900, id(block) + "_13_poussee_nuit");
			server.runCommand("time set noon");
			ThrusterEffectsClientGameTest.drive(ship, null);
			server.runOnServer(s -> s.overworld().getEntity(ship).discard());
			context.waitTicks(4);
			clear(THRUST.below(1));
		}

		/** Cockpit, cabine, siège de pilotage et siège passager sur un même pont : chaque paire occupée par un pilote et une passagère. */
		void crew() {
			look(Vec3.atCenterOf(CREW).add(4.0, 5.0, -12.0), Vec3.atCenterOf(CREW).add(4.0, 0.0, 0.0));
			context.waitTicks(20);
			BlockPos cockpit = new BlockPos(1, 1, 2);
			BlockPos cabin = new BlockPos(3, 1, 2);
			BlockPos pilotSeat = new BlockPos(6, 1, 2);
			BlockPos passengerSeat = new BlockPos(8, 1, 2);
			ShipEntity ship = server.computeOnServer(s -> {
				ServerLevel level = s.overworld();
				ShipBlockStorage storage = new ShipBlockStorage();
				for (int x = 0; x <= 9; x++) {
					for (int z = 0; z <= 4; z++) {
						storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					}
				}
				Footprints.put(storage, ModBlocks.COCKPIT, cockpit, ShapeOrientation.NORTH_UP);
				Footprints.put(storage, ModBlocks.PASSENGER_CABIN, cabin, ShapeOrientation.NORTH_UP);
				storage.setBlockState(pilotSeat, north(ModBlocks.PILOT_SEAT));
				storage.setBlockState(passengerSeat, north(ModBlocks.PASSENGER_SEAT));
				ShipEntity spawned = ShipEntity.create(level, storage, CREW);
				ThrusterGallery.check(level.addFreshEntity(spawned), "vaisseau refusé");
				Vec3 deck = Vec3.atCenterOf(CREW).add(4.0, 1.0, 1.0);
				CockpitGalleryClientGameTest.fakePilot(s).snapTo(deck.x, deck.y, deck.z, 180.0F, 0.0F);
				TestPlayers.online(s, level, deck, new GameProfile(new UUID(0L, 6L), ALICE), GameType.CREATIVE);
				return spawned;
			});
			context.waitTicks(30);
			Vec3 origin = Vec3.atLowerCornerOf(CREW);
			sit(ship, cockpit, cabin);
			Vec3 pair = origin.add(2.5, 1.9, 2.4);
			take(pair, 2.0, new Vec3(0.7, 0.4, -1.0), 1200, 900, "bord_01_cockpit_et_cabine");
			take(pair, 2.0, new Vec3(-1.0, 0.35, 0.05), 1200, 900, "bord_02_cockpit_flanc");
			sit(ship, pilotSeat, passengerSeat);
			pair = origin.add(7.5, 1.9, 2.5);
			take(pair, 1.9, new Vec3(0.6, 0.35, -1.0), 1200, 900, "bord_03_sieges");
			take(pair, 1.9, new Vec3(1.0, 0.3, 0.15), 1200, 900, "bord_04_sieges_flanc");
			server.runOnServer(s -> {
				ServerPlayer alice = named(s.getPlayerList().getPlayers(), ALICE);
				alice.stopRiding();
				s.getPlayerList().remove(alice);
				CockpitGalleryClientGameTest.removeFakePilot(s);
				ship.discard();
			});
			context.waitTicks(5);
		}

		private void sit(ShipEntity ship, BlockPos pilotAt, BlockPos passengerAt) {
			server.runOnServer(s -> s.getPlayerList().getPlayers().forEach(ServerPlayer::stopRiding));
			context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
			server.runOnServer(s -> {
				List<ServerPlayer> players = s.getPlayerList().getPlayers();
				InteractionResult pilot = ship.trySeat(named(players, CockpitGalleryClientGameTest.PILOT), pilotAt);
				InteractionResult passenger = ship.trySeat(named(players, ALICE), passengerAt);
				ThrusterGallery.check(pilot == InteractionResult.SUCCESS && passenger == InteractionResult.SUCCESS, "assise refusée : " + pilot + ", " + passenger);
			});
			context.waitTicks(20);
		}

		private static ServerPlayer named(List<ServerPlayer> players, String name) {
			return players.stream().filter(player -> player.getGameProfile().name().equals(name)).findFirst()
				.orElseThrow(() -> new AssertionError("joueur absent : " + name));
		}

		/** Objets en main (première personne), puis toutes les vignettes dans l'inventaire de survie. */
		void items() {
			server.runCommand("gamemode survival @a");
			Vec3 eye = Vec3.atLowerCornerOf(new BlockPos(3, GROUND, 0)).add(0.5, 1.62, 0.5);
			look(eye, eye.add(0.0, -1.0, 4.0));
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			context.waitTicks(40);
			for (Block block : BLOCKS) {
				server.runOnServer(s -> {
					ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
					player.getInventory().clearContent();
					player.getInventory().setSelectedSlot(0);
					player.getInventory().setItem(0, new ItemStack(block));
				});
				context.runOnClient(minecraft -> {
					minecraft.player.getInventory().setSelectedSlot(0);
					minecraft.gui.hud.getChat().clearMessages(false);
					minecraft.gui.toastManager().clear();
				});
				context.waitTicks(16);
				context.takeScreenshot(TestScreenshotOptions.of("refait_" + id(block) + "_08_en_main").withSize(1280, 720));
			}
			server.runOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				for (int i = 0; i < BLOCKS.size(); i++) {
					player.getInventory().setItem(9 + i, new ItemStack(BLOCKS.get(i)));
				}
			});
			context.waitTicks(10);
			context.runOnClient(minecraft -> {
				minecraft.gui.toastManager().clear();
				minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
			});
			context.getInput().setCursorPos(0.0, 0.0);
			context.waitTicks(6);
			Shots.take(context, "refait_inventaire");
			context.runOnClient(minecraft -> {
				minecraft.gui.setScreen(null);
				HudVisibility.hide(minecraft, true);
			});
		}
	}
}
