package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.WeaponHolder;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Galerie des successeurs activés des anciens blocs d'une case (BLOCS_GRANDE_TAILLE_DESIGN), captures {@code agrandi_<bloc>_NN_*} dans
 * build/run/clientGameTest/screenshots. D'abord les modèles cuits : tous les états ont des quads (une case peut être vide, pas le bloc) et
 * aucune texture manquante. Puis, bloc par bloc : posé au sol à côté de l'ancien et d'une armure, de face et de dos, avec et sans éclairage
 * lissé, puis de nuit (parties lumineuses) ; au mur, au plafond ; aux quatre paliers ; raccordé à des tubes ; à bord d'un vaisseau. Enfin
 * l'objet en main et dans l'inventaire, et l'aperçu d'une sélection enregistrée avec l'ancien identifiant. Un bloc qu'on active rejoint
 * {@link #SIZED} : la mise en page suit son empreinte.
 */
public class SizedBlockClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final List<Block> SIZED = List.of(ModBlocks.OXYGEN_TANK_1X2X1, ModBlocks.HYDROGEN_TANK_1X2X1,
		ModBlocks.OXYGEN_HYDROGEN_GENERATOR_1X2X1, ModBlocks.HYDROGEN_ENGINE_1X1X2, ModBlocks.BEACON_1X2X1, ModBlocks.ANTENNA_1X6X2,
		ModBlocks.MEDICAL_ROOM_2X1X2, ModBlocks.SOLAR_PANEL_4X2X1, ModBlocks.ADVANCED_SOLAR_PANEL_4X2X1, ModBlocks.LARGE_CARGO_CONTAINER_3X3X3,
		ModBlocks.SHIP_DRILL_1X1X3, ModBlocks.SHIP_WELDER_1X1X2, ModBlocks.SHIP_GRINDER_1X1X2, ModBlocks.MISSILE_LAUNCHER_1X1X2,
		ModBlocks.LANDING_GEAR_1X3X2, ModBlocks.PISTON_1X1X2,
		ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3);
	/** Coin de la scène, vidée entre deux prises : tout tient dans {@link #REACH} cases autour. */
	private static final BlockPos STAGE = new BlockPos(0, GROUND, 24);
	private static final int REACH = 14;
	private static final List<BuildStage> STAGES = List.of(BuildStage.FRAME, BuildStage.PARTIAL, BuildStage.DAMAGED, BuildStage.COMPLETE);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(SizedBlockClientGameTest::modelsAreComplete);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("tick freeze");
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			look(server, Vec3.atCenterOf(STAGE).add(0.0, 5.0, -9.0), Vec3.atCenterOf(STAGE));
			context.waitTicks(40);
			for (Block block : SIZED) {
				Gallery gallery = new Gallery(context, world, server, block);
				gallery.onTheGround();
				gallery.mounted();
				gallery.stages();
				gallery.tubes();
				gallery.aboard();
			}
			items(context, world, server);
		} finally {
			Shots.steadyBlockLight = false;
			smoothLighting(context, true);
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	/** Tous les états des nouveaux blocs et des anciens : aucune texture manquante, et des quads dans chaque bloc. */
	private static void modelsAreComplete(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		int states = 0;
		int emptyCells = 0;
		for (Block sized : SIZED) {
			for (Block block : List.of(sized, BlockSuccessors.predecessor(sized))) {
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					List<BakedQuad> quads = ProvisionalModels.quads(models.get(state));
					ThrusterGallery.check(!quads.isEmpty() || MultiCellBlock.isSecondary(state), state + " : modèle vide");
					emptyCells += quads.isEmpty() ? 1 : 0;
					for (BakedQuad quad : quads) {
						ThrusterGallery.check(!quad.materialInfo().sprite().contents().name().getPath().contains("missingno"),
							state + " : texture manquante");
					}
					states++;
				}
			}
		}
		SpaceCraft.LOGGER.info("[Agrandis] modèles cuits : {} états, dont {} cases vides, aucune texture manquante", states, emptyCells);
	}

	/**
	 * Prise d'une scène entièrement redessinée. {@code waitForChunksRender} n'attend que la file des sections, pas celles qu'un fil est en
	 * train de refaire, et les ticks du banc s'enchaînent sans attendre : sur une machine chargée, la prise montrait la scène d'avant.
	 */
	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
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
		context.waitTicks(2);
		Shots.take(context, name);
	}

	/** Éclairage lissé ou non (les sections sont refaites, attendues par la prise suivante). */
	private static void smoothLighting(ClientGameTestContext context, boolean on) {
		context.runOnClient(minecraft -> minecraft.options.ambientOcclusion().set(on));
	}

	/** Prises d'un bloc : chaque scène est posée au coin {@link #STAGE}, cadrée d'après les dimensions du bloc, puis effacée. */
	private static final class Gallery {
		private final ClientGameTestContext context;
		private final TestSingleplayerContext world;
		private final TestServerContext server;
		private final FootprintEntityBlock block;
		private final Block legacy;
		private final String name;
		/** Bloc qui se pose dos à son support (panneaux) : à plat au sol, et non debout. */
		private final boolean faceOut;
		private final ShapeOrientation ground;

		Gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Block block) {
			this.context = context;
			this.world = world;
			this.server = server;
			this.block = (FootprintEntityBlock) block;
			this.legacy = BlockSuccessors.predecessor(block);
			this.name = "agrandi_" + BuiltInRegistries.BLOCK.getKey(legacy).getPath() + "_";
			this.faceOut = this.block.spec().autoOrientation() == AutoOrientation.FACE_OUT;
			this.ground = faceOut ? AutoOrientation.of(Direction.UP, Direction.SOUTH) : ShapeOrientation.NORTH_UP;
		}

		/** Taille (est, haut, sud) de l'empreinte dans une orientation. */
		private Vec3 size(ShapeOrientation orientation) {
			int[] box = block.spec().footprint().bounds(orientation);
			return new Vec3(box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1);
		}

		/** Pose le bloc entier, coin bas nord-ouest en {@code corner} ; renvoie sa case principale. */
		private BlockPos put(BlockPos corner, ShapeOrientation orientation, BuildStage stage) {
			int[] box = block.spec().footprint().bounds(orientation);
			BlockPos main = corner.offset(-box[0], -box[1], -box[2]);
			setBlock(main, block.mainState(orientation).setValue(BuildStage.PROPERTY, stage));
			return main;
		}

		private void setBlock(BlockPos pos, BlockState state) {
			server.runOnServer(s -> s.overworld().setBlock(pos, state, Block.UPDATE_ALL));
		}

		private void old(BlockPos pos) {
			setBlock(pos, legacy.defaultBlockState());
		}

		private void armor(BlockPos from, BlockPos to) {
			server.runCommand("fill " + pos(from) + " " + pos(to) + " spacecraft:light_armor_block");
		}

		private void clear() {
			server.runOnServer(s -> {
				for (BlockPos pos : BlockPos.betweenClosed(STAGE.offset(-REACH, 0, -REACH), STAGE.offset(REACH, 12, REACH))) {
					if (!s.overworld().getBlockState(pos).isAir()) {
						s.overworld().setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_SUPPRESS_DROPS);
					}
				}
			});
		}

		/**
		 * Prise vue depuis {@code from} (direction, du centre vers l'œil), au recul qu'il faut pour une scène de cette taille : champ
		 * vertical de 70°, écran 16:9, plus la moitié de sa profondeur.
		 */
		private void take(Vec3 center, Vec3 extent, Vec3 from, String suffix) {
			if (block instanceof WeaponHolder) {
				// Tête d'une tourelle : dessinée d'après l'état que le serveur envoie, toutes les 20 ticks au repos ; le temps est gelé ici.
				server.runCommand("tick step 25");
				context.waitTicks(30);
			}
			double distance = Math.max(extent.x / 2.2, extent.y / 1.2) + extent.z / 2.0;
			look(server, center.add(from.normalize().scale(distance)), center);
			shot(context, world, name + suffix);
		}

		/** Au sol, l'ancien à l'ouest et une armure à l'est : face, dos, sans lissage ; de nuit, de plus près. */
		void onTheGround() {
			Vec3 size = size(ground);
			put(STAGE, ground, BuildStage.COMPLETE);
			old(STAGE.west(2));
			armor(STAGE.offset((int) size.x + 1, 0, 0), STAGE.offset((int) size.x + 1, 0, 0));
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add(size.x / 2.0, size.y / 2.0, size.z / 2.0);
			Vec3 extent = size.add(4.0, 0.6, 0.0);
			Vec3 near = size.add(1.0, 0.4, 0.0);
			Vec3 front = new Vec3(0.35, faceOut ? 0.9 : 0.4, -1.0);
			Vec3 back = new Vec3(-0.35, 0.4, 1.0);
			take(center, extent, front, "01_face");
			take(center, extent, back, "02_dos");
			smoothLighting(context, false);
			context.waitTicks(10);
			take(center, extent, front, "03_face_sans_lissage");
			take(center, extent, back, "04_dos_sans_lissage");
			smoothLighting(context, true);
			server.runCommand("time set midnight");
			context.waitTicks(10);
			take(center, near, front, "05_nuit_face");
			take(center, near, back, "06_nuit_dos");
			server.runCommand("time set noon");
			clear();
		}

		/** Contre un mur au sud, puis sous un plafond. */
		void mounted() {
			ShapeOrientation wall = faceOut ? ShapeOrientation.NORTH_UP : ShapeOrientation.UP_NORTH;
			Vec3 size = size(wall);
			int depth = (int) size.z;
			armor(STAGE.offset(-1, 0, depth), STAGE.offset((int) size.x, (int) size.y + 1, depth));
			put(STAGE.above(), wall, BuildStage.COMPLETE);
			take(Vec3.atLowerCornerOf(STAGE).add(size.x / 2.0, 1.0 + size.y / 2.0, size.z / 2.0), size.add(1.5, 1.5, 0.0), new Vec3(0.7, 0.35, -1.0), "07_mur");
			clear();
			ShapeOrientation ceiling = faceOut ? AutoOrientation.of(Direction.DOWN, Direction.NORTH) : ShapeOrientation.NORTH_DOWN;
			size = size(ceiling);
			int roof = (int) size.y + 1;
			armor(STAGE.offset(-1, roof, -1), STAGE.offset((int) size.x, roof, (int) size.z));
			put(STAGE.above(), ceiling, BuildStage.COMPLETE);
			take(Vec3.atLowerCornerOf(STAGE).add(size.x / 2.0, 1.0 + size.y / 2.0, size.z / 2.0), size.add(1.5, 1.5, 0.0),
				new Vec3(0.5, faceOut ? -0.35 : -0.1, -1.0), "08_plafond");
			clear();
		}

		/** Les quatre paliers, du squelette (à gauche, vus de face) au bloc complet. */
		void stages() {
			Vec3 size = size(ground);
			int step = (int) size.x + 1;
			for (int stage = 0; stage < STAGES.size(); stage++) {
				put(STAGE.offset((STAGES.size() - 1 - stage) * step - step, 0, 0), ground, STAGES.get(stage));
			}
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add((4 * step - 1) / 2.0 - step, size.y / 2.0, size.z / 2.0);
			Vec3 extent = new Vec3(4.0 * step, size.y + 0.8, size.z);
			take(center, extent, new Vec3(0.15, 0.55, -1.0), "09_paliers");
			take(center, extent, new Vec3(-0.15, 0.45, 1.0), "10_paliers_dos");
			clear();
		}

		/** Un tube devant chaque port, et deux contre des faces sans port. */
		void tubes() {
			ShapeOrientation orientation = faceOut ? ShapeOrientation.NORTH_UP : ground;
			BlockPos main = put(STAGE.above(), orientation, BuildStage.COMPLETE);
			List<BlockPos> tubes = new ArrayList<>();
			var footprint = block.spec().footprint();
			for (int part = 0; part < footprint.parts(); part++) {
				for (Direction face : Direction.values()) {
					if (block.spec().hasPort(part, face)) {
						tubes.add(footprint.cell(main, orientation, part).relative(orientation.rotation().apply(face)));
					}
				}
			}
			Vec3 size = size(orientation);
			tubes.add(STAGE.offset((int) size.x, 1, 0));
			tubes.add(STAGE.offset(0, 1 + (int) size.y, (int) size.z - 1));
			for (BlockPos tube : tubes) {
				server.runCommand("setblock " + pos(tube) + " spacecraft:conveyor_tube");
			}
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add(size.x / 2.0, 1.0 + size.y / 2.0, size.z / 2.0);
			Vec3 extent = size.add(2.0, 2.0, 0.0);
			take(center, extent, new Vec3(0.6, 0.3, -1.0), "11_tubes_face");
			take(center, extent, new Vec3(-0.6, 0.2, 1.0), "12_tubes_dos");
			clear();
		}

		/** À bord : pont assemblé en vaisseau, l'ancien et le nouveau dessus. */
		void aboard() {
			Vec3 size = size(ground);
			armor(STAGE, STAGE.offset((int) size.x + 2, 0, (int) size.z));
			put(STAGE.offset(2, 1, 0), ground, BuildStage.COMPLETE);
			old(STAGE.above());
			context.waitTicks(4);
			server.runCommand("tick unfreeze");
			ShipEntity ship = server.computeOnServer(s -> {
				ShipOperationResult result = ShipAssembler.assemble(s.overworld(), STAGE);
				ThrusterGallery.check(result.success(), "assemblage refusé : " + result.message().getString());
				return result.ship();
			});
			context.waitTicks(20);
			Vec3 center = Vec3.atLowerCornerOf(STAGE).add((size.x + 3.0) / 2.0, 1.0 + size.y / 2.0, (size.z + 1.0) / 2.0);
			Vec3 extent = size.add(3.0, 1.4, 1.0);
			take(center, extent, new Vec3(0.35, faceOut ? 0.8 : 0.45, -1.0), "13_a_bord");
			server.runOnServer(s -> ship.discard());
			context.waitTicks(4);
			server.runCommand("tick freeze");
			clear();
		}
	}

	/** Objets en main, vignettes dans l'inventaire, puis aperçu de l'outil dont la sélection porte l'ancien identifiant. */
	private static void items(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tick unfreeze");
		server.runCommand("gamemode survival @a");
		Vec3 eye = Vec3.atLowerCornerOf(new BlockPos(3, GROUND, 0)).add(0.5, 1.62, 0.5);
		look(server, eye, eye.add(0.0, -1.5, 3.2));
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		for (int i = 0; i < SIZED.size(); i++) {
			Block legacy = BlockSuccessors.predecessor(SIZED.get(i));
			server.runOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				player.getInventory().setItem(0, new ItemStack(legacy));
				ItemStack tool = new ItemStack(ModItems.CONSTRUCTION_TOOL);
				tool.set(ModDataComponents.CONSTRUCTION_SELECTION, new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(legacy), Optional.of(Direction.UP)));
				player.getInventory().setItem(1, tool);
				player.getInventory().add(new ItemStack(ModItems.STEEL_PLATE, 32));
			});
			for (int slot = 0; slot < 2; slot++) {
				int selected = slot;
				context.runOnClient(minecraft -> {
					minecraft.player.getInventory().setSelectedSlot(selected);
					minecraft.gui.hud.getChat().clearMessages(false);
					minecraft.gui.toastManager().clear();
				});
				context.waitTicks(14);
				shot(context, world, "agrandi_" + BuiltInRegistries.BLOCK.getKey(legacy).getPath() + (slot == 0 ? "_14_en_main" : "_15_apercu"));
			}
		}
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			for (int i = 0; i < SIZED.size(); i++) {
				player.getInventory().setItem(i, new ItemStack(BlockSuccessors.predecessor(SIZED.get(i))));
				player.getInventory().setItem(9 + i, new ItemStack(BlockSuccessors.predecessor(SIZED.get(i)), 12));
			}
		});
		context.waitTicks(10);
		context.runOnClient(minecraft -> {
			minecraft.gui.toastManager().clear();
			minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
		});
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "agrandi_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
	}
}
