package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.machine.RefineryBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.Vec3;

/**
 * Galerie des six blocs refaits et installés (REFONTE_BLOCS_PLAN, lots M1 à M5 et M7 : kit de survie, batterie, batterie avancée,
 * petit et gros réacteur, raffinerie ; captures {@code galerie_<bloc>_NN_*} et {@code galerie_NN_*} dans
 * build/run/clientGameTest/screenshots, planches de build/planches/installation/). D'abord les modèles cuits : tous les états de
 * chaque bloc (deux orientations, debout et basculée) ont leurs quads et aucune texture manquante. Puis, bloc par bloc, chacun dans
 * son couloir : vue de 3/4 avec un mannequin (un joueur à l'échelle), ses états visibles côte à côte (charge 0 à 3, repos et marche :
 * réacteurs chargés d'uranium, raffinerie vraiment en raffinage, minerai et batterie chargée), les quatre paliers, l'orientation au
 * plafond (posé tête en bas sous une dalle d'armure). Enfin l'ensemble : les six blocs côte à côte en marche, la même rangée dans une
 * pièce sombre éclairée par une seule torche (les lueurs restent vives, le reste dans l'ombre), chaque objet en main et les six
 * vignettes dans l'inventaire de survie. Avec {@code -PwithCompatMods=sodium,iris}, la même série sous Sodium et Iris.
 */
public class MachineGalleryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Premier couloir (un par bloc, tous les {@link #LANE_STEP} blocs le long de z ; les blocs font face au nord). */
	private static final int LANE_Z = 16;
	private static final int LANE_STEP = 16;
	/** Dans un couloir : bloc seul et mannequin, états, paliers, plafond (abscisses des boîtes). */
	private static final int SOLO_X = 0;
	private static final int STATES_X = 10;
	private static final int STAGES_X = 32;
	private static final int CEILING_X = 56;
	/** Hauteur de la dalle du plafond au-dessus du sol. */
	private static final int CEILING_Y = 6;
	/** Rangée des six blocs, à l'air libre puis dans la pièce sombre (coque d'armure lourde). */
	private static final BlockPos ROW = new BlockPos(0, GROUND, -16);
	private static final BlockPos ROOM = new BlockPos(0, GROUND, -44);
	/** Écart entre deux exemplaires d'une rangée (états, paliers). */
	private static final int GAP = 1;

	/** Un bloc de la galerie : préfixe des captures et état visible montré côte à côte (null : aucun). */
	private record Machine(Block block, String prefix, Visible visible) {
		String id() {
			return BuiltInRegistries.BLOCK.getKey(block).getPath();
		}

		Footprint footprint() {
			return ((FootprintEntityBlock) block).spec().footprint();
		}
	}

	/** État visible d'un bloc : ses valeurs (repos en premier), posées sur un exemplaire déjà là (case principale {@code main}). */
	private interface Visible {
		int values();

		void apply(TestServerContext server, BlockPos main, int rank);

		/** L'exemplaire de rang {@code rank} montre-t-il bien sa valeur (lu sur le serveur) ? */
		boolean shown(ServerLevel level, BlockPos main, int rank);
	}

	private static final Visible CHARGE = new Visible() {
		@Override
		public int values() {
			return 4;
		}

		@Override
		public void apply(TestServerContext server, BlockPos main, int rank) {
			TestBatteries.charge(server, main, rank);
		}

		@Override
		public boolean shown(ServerLevel level, BlockPos main, int rank) {
			return level.getBlockState(main).getValue(BatteryBlock.CHARGE) == rank;
		}
	};

	private static final Visible CORE = new Visible() {
		@Override
		public int values() {
			return 2;
		}

		@Override
		public void apply(TestServerContext server, BlockPos main, int rank) {
			if (rank > 0) {
				fuel(server, main);
			}
		}

		@Override
		public boolean shown(ServerLevel level, BlockPos main, int rank) {
			return visualCellsShow(level, main, ReactorBlock.ACTIVE, rank > 0);
		}
	};

	private static final Visible FURNACE = new Visible() {
		@Override
		public int values() {
			return 2;
		}

		@Override
		public void apply(TestServerContext server, BlockPos main, int rank) {
			if (rank > 0) {
				power(server, main);
				feed(server, main);
			}
		}

		@Override
		public boolean shown(ServerLevel level, BlockPos main, int rank) {
			return visualCellsShow(level, main, RefineryBlock.ACTIVE, rank > 0);
		}
	};

	/**
	 * Les cases visuelles du bloc de case principale {@code main} (celles qui portent l'état : toutes, sauf hors de la ceinture du gros
	 * réacteur) montrent-elles {@code value} ?
	 */
	private static boolean visualCellsShow(ServerLevel level, BlockPos main, BooleanProperty property, boolean value) {
		BlockState state = level.getBlockState(main);
		if (!(state.getBlock() instanceof FootprintEntityBlock block)) {
			return false;
		}
		Footprint footprint = block.spec().footprint();
		for (int part = 0; part < footprint.parts(); part++) {
			if (!block.spec().visualCell(part)) {
				continue;
			}
			BlockState cell = level.getBlockState(footprint.cell(main, FootprintBlock.orientation(state), part));
			if (!cell.hasProperty(property) || cell.getValue(property) != value) {
				return false;
			}
		}
		return true;
	}

	private static final List<Machine> MACHINES = List.of(
		new Machine(ModBlocks.SURVIVAL_KIT, "kit", null),
		new Machine(ModBlocks.BATTERY, "batterie", CHARGE),
		new Machine(ModBlocks.ADVANCED_BATTERY, "batterie_avancee", CHARGE),
		new Machine(ModBlocks.SMALL_REACTOR, "petit_reacteur", CORE),
		new Machine(ModBlocks.LARGE_REACTOR, "gros_reacteur", CORE),
		new Machine(ModBlocks.REFINERY, "raffinerie", FURNACE));

	/** Raffineries en marche de la galerie (cases principales) : réalimentées en minerai avant chaque capture qui les montre. */
	private static final List<BlockPos> RUNNING_REFINERIES = new ArrayList<>();

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		RUNNING_REFINERIES.clear();
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(MachineGalleryClientGameTest::modelsAreComplete);
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			for (int i = 0; i < MACHINES.size(); i++) {
				lane(context, world, server, MACHINES.get(i), new BlockPos(0, GROUND, LANE_Z + LANE_STEP * i));
			}
			row(context, world, server, ROW, false);
			row(context, world, server, ROOM.offset(2, 0, 12), true);
			items(context, world, server);
			SpaceCraft.LOGGER.info("[Galerie] six blocs installés : couloirs, ensemble, pièce sombre, objets ({} raffineries en marche)",
				RUNNING_REFINERIES.size());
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
	 * Modèles cuits de tous les états des six blocs (orientations debout et basculée, chaque case, chaque palier et chaque valeur de
	 * l'état visible) : des quads sur chaque case qui n'est pas intérieure, aucune texture manquante.
	 */
	static void modelsAreComplete(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		int states = 0;
		for (Machine machine : MACHINES) {
			Footprint footprint = machine.footprint();
			for (BlockState state : machine.block().getStateDefinition().getPossibleStates()) {
				ShapeOrientation orientation = FootprintBlock.orientation(state);
				if (orientation != ShapeOrientation.NORTH_UP && orientation != ShapeOrientation.UP_SOUTH) {
					continue;
				}
				int part = ((FootprintBlock) machine.block()).part(state);
				List<BakedQuad> quads = ProvisionalModels.quads(models.get(state));
				if (footprint.interior(part)) {
					continue;
				}
				ThrusterGallery.check(!quads.isEmpty(), state + " : modèle vide");
				for (BakedQuad quad : quads) {
					String sprite = quad.materialInfo().sprite().contents().name().getPath();
					ThrusterGallery.check(!sprite.contains("missingno"), state + " : texture manquante");
				}
				states++;
			}
		}
		SpaceCraft.LOGGER.info("[Galerie] modèles cuits : {} états des six blocs, aucune texture manquante", states);
	}

	// --- Pose ---------------------------------------------------------------------------------------

	/** Dimensions (x, y, z) de la boîte d'un bloc d'orientation donnée. */
	private static int[] size(Machine machine, ShapeOrientation orientation) {
		int[] box = machine.footprint().bounds(orientation);
		return new int[] {box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1};
	}

	/**
	 * Pose un bloc dont la boîte commence en {@code min} (boîte dégagée, puis case principale posée : {@code onPlace} pose les autres
	 * cases) ; renvoie sa case principale. Échec si une case manque.
	 */
	private static BlockPos place(TestServerContext server, Machine machine, BlockPos min, ShapeOrientation orientation, BuildStage stage) {
		FootprintEntityBlock block = (FootprintEntityBlock) machine.block();
		int[] box = machine.footprint().bounds(orientation);
		BlockPos main = min.offset(-box[0], -box[1], -box[2]);
		int[] size = size(machine, orientation);
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			for (BlockPos cell : BlockPos.betweenClosed(min, min.offset(size[0] - 1, size[1] - 1, size[2] - 1))) {
				level.setBlock(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			}
			level.setBlock(main, block.mainState(orientation).setValue(BuildStage.PROPERTY, stage), Block.UPDATE_ALL);
			BlockState placed = level.getBlockState(main);
			if (placed.getBlock() != block || !block.isMain(placed)) {
				throw new AssertionError(machine.id() + " : pas de case principale en " + main.toShortString() + " : " + placed);
			}
			for (int part = 0; part < machine.footprint().parts(); part++) {
				BlockPos cell = machine.footprint().cell(main, FootprintBlock.orientation(placed), part);
				if (!level.getBlockState(cell).is(block)) {
					throw new AssertionError(machine.id() + " : case " + part + " absente en " + cell.toShortString());
				}
			}
		});
		return main;
	}

	/** Uranium dans le réacteur de case principale {@code main} : il démarre. */
	private static void fuel(TestServerContext server, BlockPos main) {
		server.runOnServer(s -> {
			if (!(s.overworld().getBlockEntity(main) instanceof ReactorBlockEntity reactor)) {
				throw new AssertionError("pas de réacteur en " + main.toShortString());
			}
			reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), 8));
		});
	}

	/**
	 * Batterie pleine, en service, contre le flanc ouest de la raffinerie de case principale {@code main} (case voisine de la boîte) :
	 * elle l'alimente.
	 */
	private static void power(TestServerContext server, BlockPos main) {
		BlockPos battery = server.computeOnServer(s -> {
			BlockState state = s.overworld().getBlockState(main);
			int[] box = ((FootprintEntityBlock) ModBlocks.REFINERY).spec().footprint().bounds(FootprintBlock.orientation(state));
			return main.offset(box[0] - 1, box[1], box[2]);
		});
		server.runCommand("setblock " + pos(battery) + " spacecraft:battery");
		server.runOnServer(s -> {
			BatteryBlockEntity entity = TestBatteries.at(s.overworld(), battery);
			entity.setStored(entity.capacity());
		});
	}

	/** Une pile de cuivre brut à raffiner dans la raffinerie de case principale {@code main} (repart à 64 à chaque appel). */
	private static void feed(TestServerContext server, BlockPos main) {
		server.runOnServer(s -> {
			if (!(s.overworld().getBlockEntity(main) instanceof MachineBlockEntity refinery)) {
				throw new AssertionError("pas de raffinerie en " + main.toShortString());
			}
			refinery.setItem(MachineLayout.REFINERY.refineInput(), new ItemStack(Items.RAW_COPPER, 64));
		});
		if (!RUNNING_REFINERIES.contains(main)) {
			RUNNING_REFINERIES.add(main);
		}
	}

	/** Réalimente les raffineries en marche, puis attend que les exemplaires {@code expected} montrent leur valeur (au plus 200 ticks). */
	private static void await(ClientGameTestContext context, TestServerContext server, List<Shown> expected) {
		for (BlockPos main : RUNNING_REFINERIES) {
			feed(server, main);
		}
		for (int tick = 0; tick < 200; tick++) {
			boolean ok = server.computeOnServer(s -> expected.stream().allMatch(e -> e.visible().shown(s.overworld(), e.main(), e.rank())));
			if (ok) {
				return;
			}
			context.waitTick();
		}
		String detail = server.computeOnServer(s -> {
			StringBuilder out = new StringBuilder();
			for (Shown e : expected) {
				if (!e.visible().shown(s.overworld(), e.main(), e.rank())) {
					out.append(e.main().toShortString()).append(" rang ").append(e.rank()).append(" : ").append(s.overworld().getBlockState(e.main()))
						.append(" ; ");
				}
			}
			return out.toString();
		});
		throw new AssertionError("états visibles non montrés après 200 ticks : " + detail);
	}

	/** Exemplaire dont la valeur {@code rank} de l'état visible doit être montrée. */
	private record Shown(Visible visible, BlockPos main, int rank) {
	}

	/** Mannequin (un joueur à l'échelle, peau par défaut) debout en {@code at}, tourné de {@code yaw} degrés (0 : vers le sud). */
	private static void mannequin(TestServerContext server, Vec3 at, float yaw) {
		server.runCommand(String.format(Locale.ROOT, "summon minecraft:mannequin %.2f %.2f %.2f {Rotation:[%.1ff,0.0f],hide_description:1b}", at.x, at.y,
			at.z, yaw));
	}

	// --- Couloirs -----------------------------------------------------------------------------------

	/** Couloir d'un bloc : seul avec un mannequin, états côte à côte, quatre paliers, plafond. */
	private static void lane(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Machine machine,
		BlockPos origin) {
		ShapeOrientation up = ShapeOrientation.NORTH_UP;
		int[] size = size(machine, up);
		int reach = Math.max(size[0], Math.max(size[1], size[2]));
		// Le joueur s'approche d'abord : les chunks du couloir sont chargés avant la pose.
		look(server, Vec3.atCenterOf(origin).add(30.0, 12.0, -10.0), Vec3.atCenterOf(origin).add(30.0, 0.0, 0.0));
		context.waitTicks(10);
		List<Shown> expected = new ArrayList<>();
		BlockPos soloMin = origin.offset(SOLO_X, 0, 0);
		BlockPos solo = place(server, machine, soloMin, up, BuildStage.COMPLETE);
		Visible visible = machine.visible();
		if (visible != null) {
			visible.apply(server, solo, visible.values() - 1);
			expected.add(new Shown(visible, solo, visible.values() - 1));
		}
		mannequin(server, Vec3.atLowerCornerOf(soloMin).add(size[0] + 0.8, 0.0, size[2] / 2.0), 140.0F);
		int statesWidth = 0;
		if (visible != null) {
			for (int rank = 0; rank < visible.values(); rank++) {
				int slot = visible.values() - 1 - rank;     // la caméra regarde le sud : le repos, à l'est, est à gauche de l'image
				BlockPos main = place(server, machine, origin.offset(STATES_X + (size[0] + GAP) * slot, 0, 0), up, BuildStage.COMPLETE);
				visible.apply(server, main, rank);
				expected.add(new Shown(visible, main, rank));
			}
			statesWidth = visible.values() * (size[0] + GAP) - GAP;
		}
		BuildStage[] stages = {BuildStage.COMPLETE, BuildStage.PARTIAL, BuildStage.DAMAGED, BuildStage.FRAME};
		for (int i = 0; i < stages.length; i++) {
			int slot = stages.length - 1 - i;     // complet à gauche de l'image, squelette à droite
			BlockPos main = place(server, machine, origin.offset(STAGES_X + (size[0] + GAP) * slot, 0, 0), up, stages[i]);
			// En marche aux paliers complet et endommagé (le palier partiel et le squelette sont hors service, repos attendu).
			if (visible != null && stages[i] != BuildStage.FRAME && stages[i] != BuildStage.PARTIAL) {
				visible.apply(server, main, visible.values() - 1);
				expected.add(new Shown(visible, main, visible.values() - 1));
			}
		}
		ShapeOrientation ceiling = ShapeOrientation.NORTH_DOWN;
		int[] hung = size(machine, ceiling);
		BlockPos ceilingMin = origin.offset(CEILING_X, CEILING_Y - hung[1], 0);
		server.runCommand("fill " + pos(origin.offset(CEILING_X - 1, CEILING_Y, -1)) + " " + pos(origin.offset(CEILING_X + hung[0], CEILING_Y, hung[2]))
			+ " spacecraft:light_armor_block");
		BlockPos hungMain = place(server, machine, ceilingMin, ceiling, BuildStage.COMPLETE);
		if (visible != null) {
			visible.apply(server, hungMain, visible.values() - 1);
			expected.add(new Shown(visible, hungMain, visible.values() - 1));
		}
		mannequin(server, Vec3.atLowerCornerOf(origin.offset(CEILING_X, 0, 0)).add(hung[0] + 0.8, 0.0, hung[2] / 2.0), 140.0F);
		await(context, server, expected);
		context.waitTicks(5);

		String p = "galerie_" + machine.prefix() + "_";
		double r = reach + 1.0;
		Vec3 c = Vec3.atLowerCornerOf(soloMin).add(size[0] / 2.0, size[1] / 2.0, size[2] / 2.0);
		look(server, c.add(-1.3 * r, 0.7 * r, -1.9 * r), c.add(0.4, -0.15 * r, 0.0));
		shot(context, world, p + "01_trois_quarts");
		look(server, c.add(1.2 * r, 0.6 * r, 1.8 * r), c);
		shot(context, world, p + "02_dos");
		if (visible != null) {
			Vec3 states = Vec3.atLowerCornerOf(origin.offset(STATES_X, 0, 0)).add(statesWidth / 2.0, size[1] / 2.0, size[2] / 2.0);
			double span = statesWidth / 2.0 + 0.5 * size[0];
			look(server, states.add(0.15 * span, 0.5 * span + 0.6 * size[1], -1.05 * span - 1.6 * size[2]), states);
			shot(context, world, p + "03_etats");
		}
		int stagesWidth = stages.length * (size[0] + GAP) - GAP;
		Vec3 row = Vec3.atLowerCornerOf(origin.offset(STAGES_X, 0, 0)).add(stagesWidth / 2.0, size[1] / 2.0, size[2] / 2.0);
		double span = stagesWidth / 2.0 + 0.5 * size[0];
		look(server, row.add(0.15 * span, 0.5 * span + 0.6 * size[1], -1.05 * span - 1.6 * size[2]), row);
		shot(context, world, p + "04_paliers");
		Vec3 h = Vec3.atLowerCornerOf(ceilingMin).add(hung[0] / 2.0, hung[1] / 2.0, hung[2] / 2.0);
		Vec3 eye = h.add(-1.2 * r, -0.45 * r, -1.9 * r);
		look(server, new Vec3(eye.x, Math.max(eye.y, GROUND + 1.6), eye.z), h);
		shot(context, world, p + "05_plafond");
		SpaceCraft.LOGGER.info("[Galerie] {} : couloir pris ({} exemplaires dont l'état est vérifié)", machine.id(), expected.size());
	}

	// --- Ensemble -----------------------------------------------------------------------------------

	/**
	 * Les six blocs côte à côte en marche (batteries pleines, réacteurs chargés d'uranium, raffinerie en raffinage, sa batterie contre
	 * son flanc ouest), un mannequin au bout ; {@code dark} : dans une pièce sombre (coque d'armure lourde) éclairée par une torche.
	 */
	private static void row(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos origin, boolean dark) {
		look(server, Vec3.atCenterOf(origin).add(9.0, 10.0, -12.0), Vec3.atCenterOf(origin).add(9.0, 0.0, 0.0));
		context.waitTicks(10);
		if (dark) {
			server.runCommand("fill " + pos(ROOM.below()) + " " + pos(ROOM.offset(21, 6, 16)) + " spacecraft:heavy_armor_block hollow");
			server.runCommand("setblock " + pos(ROOM.offset(11, 0, 8)) + " minecraft:torch");
		}
		List<Shown> expected = new ArrayList<>();
		int x = 0;
		for (Machine machine : MACHINES) {
			int[] size = size(machine, ShapeOrientation.NORTH_UP);
			if (machine.block() == ModBlocks.REFINERY) {
				x++;    // place de sa batterie, contre le flanc ouest
			}
			BlockPos main = place(server, machine, origin.offset(x, 0, 0), ShapeOrientation.NORTH_UP, BuildStage.COMPLETE);
			Visible visible = machine.visible();
			if (visible != null) {
				visible.apply(server, main, visible.values() - 1);
				expected.add(new Shown(visible, main, visible.values() - 1));
			}
			x += size[0] + 1;
		}
		mannequin(server, Vec3.atLowerCornerOf(origin).add(x + 0.5, 0.0, 0.5), 160.0F);
		await(context, server, expected);
		context.waitTicks(5);
		Vec3 c = Vec3.atLowerCornerOf(origin).add(x / 2.0, 1.2, 1.0);
		if (dark) {
			look(server, new Vec3(c.x, GROUND + 2.6, ROOM.getZ() + 1.6), c);
			shot(context, world, "galerie_09_piece_sombre");
			look(server, new Vec3(ROOM.getX() + 2.0, GROUND + 3.2, ROOM.getZ() + 2.0), c.add(2.0, 0.0, 0.0));
			shot(context, world, "galerie_10_piece_sombre_biais");
		} else {
			look(server, c.add(0.05 * x, 0.25 * x + 1.0, -0.6 * x - 1.0), c);
			shot(context, world, "galerie_07_ensemble");
			look(server, c.add(0.25 * x, 0.2 * x + 1.0, -0.45 * x - 1.0), c.add(0.15 * x, 0.0, 0.0));
			shot(context, world, "galerie_08_ensemble_biais");
		}
	}

	/**
	 * Les six objets : chacun en main (première personne, mode survie, interface affichée), puis les six vignettes dans l'inventaire
	 * de survie (barre d'action et première rangée de l'inventaire).
	 */
	private static void items(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			for (int i = 0; i < MACHINES.size(); i++) {
				ItemStack stack = new ItemStack(MACHINES.get(i).block().asItem());
				player.getInventory().setItem(i, stack.copy());
				player.getInventory().setItem(9 + i, stack.copy());
			}
		});
		Vec3 eye = Vec3.atLowerCornerOf(ROW).add(4.5, 1.62, -8.0);
		look(server, eye, eye.add(0.0, -0.6, 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(40);
		for (int i = 0; i < MACHINES.size(); i++) {
			int slot = i;
			context.runOnClient(minecraft -> {
				minecraft.player.getInventory().setSelectedSlot(slot);
				minecraft.gui.hud.getChat().clearMessages(false);
				minecraft.gui.toastManager().clear();
			});
			context.waitTicks(12);
			shot(context, world, "galerie_" + MACHINES.get(i).prefix() + "_06_en_main");
		}
		context.runOnClient(minecraft -> {
			minecraft.gui.toastManager().clear();
			minecraft.gui.setScreen(new InventoryScreen(minecraft.player));
		});
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "galerie_11_inventaire_survie");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
