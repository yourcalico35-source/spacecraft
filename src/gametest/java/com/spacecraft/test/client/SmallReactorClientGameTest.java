package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.block.power.ReactorBlock;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Petit réacteur côté client (fiche 06, REFONTE_BLOCS_PLAN D3 : bloc à empreinte de 2×2×2 ; captures {@code rea_NN_*} dans
 * build/run/clientGameTest/screenshots). D'abord l'état visible lu sur les modèles cuits : petit réacteur refait (refonte M4,
 * {@link VisibleStateModels} : en marche, deux quads émissifs par case, la vitre de sa fente de lueur sur {@code small_reactor_uranium} ;
 * au repos et au palier partiel, aucun), grand réacteur refait (refonte M5 : l'anneau de lueur de la frette sur les huit cases de la
 * ceinture du milieu, deux quads par case, plus le voyant vert du pupitre dans la case (1,1,0), sur {@code large_reactor_uranium}) ;
 * puis le budget. Ensuite la galerie : face, biais, flanc est, dos, dessus, à 20 blocs, quatre paliers, marche et arrêt côte à côte,
 * un tube sur chacun des deux ports et sur trois faces sans port, pièce sombre éclairée par le seul cœur allumé (et une torche hors
 * champ), pris dans un mur d'armure, vaisseau tourné de 20°, objet en main et dans l'inventaire. Avec
 * {@code -PwithCompatMods=sodium,iris}, la même série.
 */
public class SmallReactorClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final Footprint FOOTPRINT = MultiCellSpecs.SMALL_REACTOR.footprint();
	/** Réacteur seul en marche, façade au nord (boîte de 2×2×2 à partir d'ici, comme toutes les positions ci-dessous). */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (boîtes à partir de x = 6, 9, 12, 15), tous avec de l'uranium. */
	static final BlockPos STAGES = new BlockPos(6, GROUND, 40);
	/** Arrêt (sans uranium) et marche côte à côte, lus de gauche à droite face aux réacteurs (boîtes à partir de x = 22 puis 19). */
	static final BlockPos PAIR = new BlockPos(22, GROUND, 40);
	/** Réacteur à cinq tubes (ses deux ports, puis flanc ouest, dessus et dessous sans port), un bloc au-dessus du sol. */
	static final BlockPos TUBES = new BlockPos(34, GROUND + 1, 40);
	/** Pièce sombre (coque d'armure lourde 6 × 4 × 6), réacteur en marche façade au sud. */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 50);
	/** Mur d'armure qui enserre un réacteur en marche (façade au nord, affleurante). */
	static final BlockPos WALL = new BlockPos(12, GROUND, 50);
	/** Vaisseau : pont 3 × 3 en l'air, réacteur dessus. */
	static final BlockPos SHIP_DECK = new BlockPos(30, GROUND + 5, 40);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(SmallReactorClientGameTest::modelsFollowTheCore);
			MultiCellBudget.measure(context, "petit réacteur", "small_reactor", "large_reactor", "battery", "survival_kit");
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			build(server);
			server.runCommand("gamemode spectator @a");
			awaitCores(context, server);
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

	/**
	 * État visible sur les modèles cuits (toutes les cases, debout et basculées). Petit réacteur : en marche aux paliers complet et
	 * endommagé, {@link #SMALL_GLOW_QUADS} quads émissifs par case (la vitre de sa fente de lueur : les quatre fentes, à cheval sur les
	 * joints, couvrent les huit cases), tous sur {@code small_reactor_uranium} ; au repos, aucun ; au palier partiel, le modèle du repos
	 * quelle que soit la marche. Grand réacteur : en marche, {@link #LARGE_RING_QUADS} quads émissifs sur chaque case visuelle (la
	 * ceinture du milieu, deux pans de l'anneau de lueur), plus {@link #LARGE_LAMP_QUADS} pour le voyant vert de la case (1,1,0) ; rien
	 * ailleurs (berceau, calotte, case principale), tous sur {@code large_reactor_uranium}.
	 */
	static void modelsFollowTheCore(Minecraft minecraft) {
		VisibleStateModels.check(minecraft, ModBlocks.SMALL_REACTOR, ReactorBlock.ACTIVE, List.of(false, true),
			List.of("block/small_reactor_uranium"), (spec, part, rank) -> rank == 0 ? 0 : SMALL_GLOW_QUADS);
		Footprint large = MultiCellSpecs.LARGE_REACTOR.footprint();
		int lamp = large.part(1, 1, 0);
		VisibleStateModels.check(minecraft, ModBlocks.LARGE_REACTOR, ReactorBlock.ACTIVE, List.of(false, true),
			List.of("block/large_reactor_uranium"),
			(spec, part, rank) -> rank == 0 || !spec.visualCell(part) ? 0 : LARGE_RING_QUADS + (part == lamp ? LARGE_LAMP_QUADS : 0));
		SpaceCraft.LOGGER.info("[PetitRéacteur] modèles cuits : fentes de lueur du petit réacteur allumées en marche sur ses huit cases, anneau et"
			+ " voyant du grand réacteur sur sa ceinture, repos au palier partiel");
	}

	/** Quads émissifs d'une case de la ceinture du grand réacteur en marche : deux pans de l'anneau de lueur (seize pour la ceinture). */
	private static final int LARGE_RING_QUADS = 2;
	/** Quads émissifs du voyant vert du pupitre du grand réacteur (case (1,1,0)), allumé en marche. */
	private static final int LARGE_LAMP_QUADS = 5;

	/** Quads émissifs d'une case du petit réacteur en marche : la vitre de sa fente de lueur (une fente par face, sur deux cases). */
	private static final int SMALL_GLOW_QUADS = 2;

	static String reactor(String orientation, String stage) {
		return "spacecraft:small_reactor[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	/** Case principale d'un réacteur d'orientation donnée dont la boîte (2×2×2) commence en {@code min}. */
	static BlockPos mainFor(BlockPos min, ShapeOrientation orientation) {
		int[] box = FOOTPRINT.bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	/** Case (du monde) de la case {@code (x, y, z)} du modèle d'un réacteur dont la boîte commence en {@code min}. */
	static BlockPos cell(BlockPos min, ShapeOrientation orientation, int x, int y, int z) {
		return FOOTPRINT.cell(mainFor(min, orientation), orientation, FOOTPRINT.part(x, y, z));
	}

	/** Cases dont le cœur doit être allumé, ou éteint, après la pose (toutes les cases du petit réacteur sont visuelles). */
	private static final List<BlockPos> LIT = new ArrayList<>();
	private static final List<BlockPos> DARK = new ArrayList<>();

	/**
	 * Pose un réacteur dont la boîte commence en {@code min} (boîte dégagée, case principale posée : {@code onPlace} pose les sept
	 * autres) ; {@code ingots} lingots d'uranium (0 : à l'arrêt). Ses huit cases sont attendues allumées si {@code lit}, éteintes
	 * sinon. Échec si la block entity manque.
	 */
	static void place(TestServerContext server, BlockPos min, ShapeOrientation orientation, String stage, int ingots, boolean lit) {
		BlockPos main = mainFor(min, orientation);
		server.runCommand("fill " + pos(min) + " " + pos(min.offset(1, 1, 1)) + " minecraft:air");
		server.runCommand("setblock " + pos(main) + " " + reactor(orientation.getSerializedName(), stage));
		server.runOnServer(s -> {
			if (!(s.overworld().getBlockEntity(main) instanceof ReactorBlockEntity reactor)) {
				throw new AssertionError("pas de réacteur en " + main.toShortString() + " : " + s.overworld().getBlockState(main));
			}
			if (ingots > 0) {
				reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), ingots));
			}
		});
		for (int part = 0; part < FOOTPRINT.parts(); part++) {
			(lit ? LIT : DARK).add(FOOTPRINT.cell(main, orientation, part));
		}
	}

	static void build(TestServerContext server) {
		LIT.clear();
		DARK.clear();
		place(server, SOLO, ShapeOrientation.NORTH_UP, "complete", 4, true);
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			// Allumés avec de l'uranium, sauf au palier partiel et en squelette (hors service).
			place(server, STAGES.east(3 * i), ShapeOrientation.NORTH_UP, stages[i], 4, i % 2 == 0);
		}
		place(server, PAIR, ShapeOrientation.NORTH_UP, "complete", 0, false);
		place(server, PAIR.west(3), ShapeOrientation.NORTH_UP, "complete", 4, true);
		// Un tube sur chaque port (dos de la case (0,0,1), flanc est de la case (1,0,0) : bras attendus) et sur trois faces sans port
		// (flanc ouest, dessus, dessous) : aucun bras de ce côté.
		place(server, TUBES, ShapeOrientation.NORTH_UP, "complete", 4, true);
		ShapeOrientation up = ShapeOrientation.NORTH_UP;
		for (BlockPos tube : new BlockPos[] {cell(TUBES, up, 0, 0, 1).south(), cell(TUBES, up, 1, 0, 0).east(), cell(TUBES, up, 0, 0, 0).west(),
			cell(TUBES, up, 1, 1, 1).above(), cell(TUBES, up, 0, 0, 0).below()}) {
			server.runCommand("setblock " + pos(tube) + " spacecraft:conveyor_tube");
		}
		BlockPos far = ROOM.offset(5, 3, 5);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		place(server, ROOM.offset(1, 0, 1), ShapeOrientation.SOUTH_UP, "complete", 4, true);
		server.runCommand("setblock " + pos(ROOM.offset(4, 0, 4)) + " minecraft:torch");
		server.runCommand("fill " + pos(WALL.offset(-1, 0, 0)) + " " + pos(WALL.offset(2, 2, 2)) + " spacecraft:light_armor_block");
		place(server, WALL, ShapeOrientation.NORTH_UP, "complete", 4, true);
	}

	/**
	 * Attend (au plus 100 ticks) que les cœurs suivent la définition de la marche côté serveur, sur toutes les cases (là où tiquent
	 * les block entities ; le client n'a pas encore les chunks des scènes lointaines), au lieu d'une attente fixe ; échec détaillé sinon.
	 */
	static void awaitCores(ClientGameTestContext context, TestServerContext server) {
		for (int tick = 0; tick < 100; tick++) {
			boolean ok = server.computeOnServer(s -> LIT.stream().allMatch(pos -> lit(s.overworld().getBlockState(pos)))
				&& DARK.stream().noneMatch(pos -> lit(s.overworld().getBlockState(pos))));
			if (ok) {
				return;
			}
			context.waitTick();
		}
		String detail = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			StringBuilder out = new StringBuilder();
			for (List<BlockPos> cells : List.of(LIT, DARK)) {
				for (BlockPos pos : cells) {
					BlockState state = level.getBlockState(pos);
					if (lit(state) == (cells == LIT)) {
						continue;
					}
					out.append(pos.toShortString()).append(' ').append(state);
					if (state.getBlock() instanceof FootprintBlock footprint
						&& level.getBlockEntity(footprint.mainCell(state, pos)) instanceof ReactorBlockEntity reactor) {
						out.append(" (prêt ").append(reactor.ready()).append(')');
					}
					out.append(" ; ");
				}
			}
			return out.toString();
		});
		throw new AssertionError("cœurs non conformes à la définition de la marche après 100 ticks : " + detail);
	}

	private static boolean lit(BlockState state) {
		return state.hasProperty(ReactorBlock.ACTIVE) && state.getValue(ReactorBlock.ACTIVE);
	}

	/** Centre de la boîte d'un réacteur qui commence en {@code min}. */
	private static Vec3 center(BlockPos min) {
		return Vec3.atLowerCornerOf(min).add(1.0, 1.0, 1.0);
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = center(SOLO);
		look(server, c.add(0.0, 0.3, -3.0), c);
		shot(context, world, "rea_01_face");
		look(server, c.add(2.2, 1.8, -2.6), c);
		shot(context, world, "rea_02_biais");
		look(server, c.add(3.0, 0.3, 0.0), c);
		shot(context, world, "rea_03_flanc_est");
		look(server, c.add(-2.0, 1.6, 2.8), c);
		shot(context, world, "rea_04_dos");
		look(server, c.add(0.0, 3.2, 0.1), c);
		shot(context, world, "rea_05_dessus");
		look(server, c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, "rea_06_20_blocs");
		Vec3 stages = new Vec3(STAGES.getX() + 5.5, STAGES.getY() + 1.0, STAGES.getZ() + 1.0);
		look(server, stages.add(-0.8, 2.6, -7.0), stages);
		shot(context, world, "rea_07_paliers");
		Vec3 pair = new Vec3(PAIR.getX() - 0.5, PAIR.getY() + 1.0, PAIR.getZ() + 1.0);
		look(server, pair.add(-0.4, 0.8, -4.4), pair);
		shot(context, world, "rea_08_arret_marche");
		Vec3 tubes = center(TUBES);
		look(server, tubes.add(-2.8, 2.4, 3.4), tubes);
		shot(context, world, "rea_09_tubes_dos_dessus");
		look(server, tubes.add(3.4, -1.6, -2.8), tubes.add(0.0, -0.6, 0.0));
		shot(context, world, "rea_10_tubes_dessous_flanc");
		Vec3 room = center(ROOM.offset(1, 0, 1));
		look(server, room.add(0.9, 0.4, 1.9), room);
		shot(context, world, "rea_11_piece_sombre");
		Vec3 wall = new Vec3(WALL.getX() + 1.0, WALL.getY() + 1.0, WALL.getZ());
		look(server, wall.add(2.0, 1.4, -3.0), wall);
		shot(context, world, "rea_12_mur");
		look(server, wall.add(0.0, 0.3, -2.4), wall);
		shot(context, world, "rea_13_mur_face");
	}

	/** Vaisseau tourné de 20° portant un réacteur en marche (maillage du mod). */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		place(server, SHIP_DECK.offset(1, 1, 1), ShapeOrientation.NORTH_UP, "complete", 4, true);
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(15);
		Vec3 center = Vec3.atLowerCornerOf(SHIP_DECK).add(2.0, 2.0, 2.0);
		look(server, center.add(-3.0, 2.2, -4.0), center);
		shot(context, world, "rea_14_vaisseau_20deg");
		SpaceCraft.LOGGER.info("[PetitRéacteur] vaisseau tourné de 20°");
	}

	/** L'objet : en main (première personne) et dans l'inventaire (icône). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.SMALL_REACTOR.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.LARGE_REACTOR.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.BATTERY.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.SURVIVAL_KIT.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 8.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "rea_15_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "rea_16_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
