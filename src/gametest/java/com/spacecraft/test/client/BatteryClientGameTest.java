package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.InactivityFpsLimit;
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
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Batterie et batterie avancée côté client (fiches 04 et 05 ; la batterie avancée est un bloc à empreinte de 2×2×2, REFONTE_BLOCS_PLAN
 * D2 ; captures {@code bat_NN_*} dans build/run/clientGameTest/screenshots). D'abord la convention des états visibles, lue sur les
 * modèles cuits. Batterie : paliers complet et endommagé, quatre modèles distincts (un par niveau de charge) dont les quads émissifs sont
 * la part allumée du compteur, plus haute à chaque niveau ; palier partiel, un seul modèle (le repos, sans émission). Batterie avancée :
 * la charge sur ses quatre cases du bas ({@link VisibleStateModels}). Puis le budget. Ensuite la
 * galerie : face, biais, flanc est, dos, dessus, à 20 blocs, la batterie avancée de face et de biais, quatre paliers, les quatre
 * niveaux côte à côte (batteries en bas, avancées au-dessus), pièce sombre éclairée par une torche, prises dans un mur d'armure,
 * vaisseau tourné de 20°, objets en main et dans l'inventaire. Avec {@code -PwithCompatMods=sodium,iris}, la même série sous Sodium
 * et Iris.
 */
public class BatteryClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final Footprint ADVANCED_FOOTPRINT = MultiCellSpecs.ADVANCED_BATTERY.footprint();
	/**
	 * Batterie seule (charge 2), façade au nord ; batterie avancée seule (charge 2) trois blocs à l'est (boîte de 2×2×2 à partir d'ici,
	 * comme pour toutes les positions de batterie avancée ci-dessous).
	 */
	static final BlockPos SOLO = new BlockPos(0, GROUND, 40);
	static final BlockPos ADVANCED = new BlockPos(3, GROUND, 40);
	/** Paliers complet, partiel, endommagé, squelette (x = 8, 10, 12, 14), charge 3. */
	static final BlockPos STAGES = new BlockPos(8, GROUND, 40);
	/**
	 * Niveaux 0 à 3 côte à côte, lus de gauche à droite face aux batteries (x = 24 à 18, un bloc sur deux) : batteries au sol, avancées
	 * au-dessus.
	 */
	static final BlockPos CHARGES = new BlockPos(24, GROUND, 40);
	/** Pièce sombre (coque d'armure lourde 5 × 4 × 5), batteries façade au sud. */
	static final BlockPos ROOM = new BlockPos(0, GROUND, 50);
	/** Mur d'armure qui enserre une batterie et une batterie avancée (façades au nord, affleurantes). */
	static final BlockPos WALL = new BlockPos(12, GROUND, 50);
	/** Vaisseau : pont 3 × 3 en l'air, deux batteries dessus. */
	static final BlockPos SHIP_DECK = new BlockPos(30, GROUND + 5, 40);
	/** Banc de batteries (GUIDE §8, repère) : 5 de large (x), 4 de haut, 5 de profondeur (z), façades au nord, loin des autres scènes. */
	static final BlockPos BENCH = new BlockPos(0, GROUND, 120);
	static final int BENCH_X = 5;
	static final int BENCH_Y = 4;
	static final int BENCH_Z = 5;
	/** Images mesurées par configuration du banc (après 20 ticks de mise en place). */
	private static final int BENCH_TICKS = 120;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			context.runOnClient(BatteryClientGameTest::modelsFollowTheCharge);
			MultiCellBudget.measure(context, "batteries", "battery", "advanced_battery", "survival_kit");
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			build(server);
			server.runCommand("gamemode spectator @a");
			awaitCharges(context, server);
			world.getConnection().waitForChunksRender();
			gallery(context, world, server);
			ship(context, world, server);
			bench(context, world, server);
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
	 * Convention des états visibles, sur les modèles que le jeu a cuits. Batterie, deux orientations (debout, basculée) : paliers
	 * complet et endommagé, quatre modèles distincts, avec {@link #METER_QUADS} quads émissifs dès la première charge, tous sur la texture
	 * {@code battery_meter}, qui montrent un voyant allumé par niveau et par flanc ({@link LitSegments}) ; palier partiel, le même modèle quelle que soit la charge, sans quad émissif (repos). Batterie avancée : quads
	 * émissifs des cases du bas par niveau ({@link #ADVANCED_LOWER}), aucun en haut, sur {@code advanced_battery_meter} ; un voyant par niveau et par flanc de même.
	 */
	static void modelsFollowTheCharge(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		Block block = ModBlocks.BATTERY;
		String meter = "block/" + BuiltInRegistries.BLOCK.getKey(block).getPath() + "_meter";
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.UP_SOUTH}) {
			BlockState base = block.defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation);
			for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
				Set<List<String>> distinct = new HashSet<>();
				for (int charge = 0; charge <= BatteryBlock.MAX_CHARGE_LEVEL; charge++) {
					BlockStateModel model = models.get(base.setValue(BuildStage.PROPERTY, stage).setValue(BatteryBlock.CHARGE, charge));
					List<BakedQuad> quads = quads(model);
					distinct.add(signature(quads));
					List<BakedQuad> emissive = quads.stream().filter(quad -> quad.materialInfo().lightEmission() > 0).toList();
					int expected = charge == 0 ? 0 : METER_QUADS;
					check(emissive.size() == expected, block + " " + orientation + " " + stage + " charge " + charge + " : "
						+ emissive.size() + " quads émissifs, attendu " + expected);
					check(emissive.stream().allMatch(quad -> quad.materialInfo().sprite().contents().name().getPath().startsWith(meter)),
						block + " charge " + charge + " : quad émissif hors de la texture " + meter);
					checkSegments(minecraft, emissive, true, charge, block + " " + orientation + " " + stage);
					check(quads.stream().anyMatch(quad -> quad.materialInfo().sprite().contents().name().getPath().startsWith(meter)),
						block + " : texture " + meter + " absente");
				}
				check(distinct.size() == BatteryBlock.MAX_CHARGE_LEVEL + 1, block + " " + stage + " : " + distinct.size() + " modèles distincts");
			}
			BlockState partial = base.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL);
			List<BakedQuad> rest = quads(models.get(partial.setValue(BatteryBlock.CHARGE, 0)));
			for (int charge = 1; charge <= BatteryBlock.MAX_CHARGE_LEVEL; charge++) {
				check(signature(quads(models.get(partial.setValue(BatteryBlock.CHARGE, charge)))).equals(signature(rest)),
					block + " partiel : modèle du repos attendu (charge " + charge + ")");
			}
			check(rest.stream().noneMatch(quad -> quad.materialInfo().lightEmission() > 0), block + " partiel : quad émissif");
		}
		VisibleStateModels.check(minecraft, ModBlocks.ADVANCED_BATTERY, BatteryBlock.CHARGE, List.copyOf(BatteryBlock.CHARGE.getPossibleValues()),
			List.of("block/advanced_battery_meter"), (spec, part, rank) -> spec.footprint().y(part) == 0 ? ADVANCED_LOWER[rank] : 0);
		FootprintEntityBlock advanced = (FootprintEntityBlock) ModBlocks.ADVANCED_BATTERY;
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.UP_SOUTH}) {
			for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
				for (int charge = 0; charge <= BatteryBlock.MAX_CHARGE_LEVEL; charge++) {
					List<BakedQuad> emissive = new ArrayList<>();
					for (int part = 0; part < ADVANCED_FOOTPRINT.parts(); part++) {
						BlockState cell = advanced.cellState(advanced.mainState(orientation), part).setValue(BuildStage.PROPERTY, stage).setValue(BatteryBlock.CHARGE, charge);
						quads(models.get(cell)).stream().filter(quad -> quad.materialInfo().lightEmission() > 0).forEach(emissive::add);
					}
					checkSegments(minecraft, emissive, false, charge, ModBlocks.ADVANCED_BATTERY + " " + orientation + " " + stage);
				}
			}
		}
		SpaceCraft.LOGGER.info("[Batterie] modèles cuits : un par niveau de charge (complet, endommagé), autant de voyants allumés par flanc, repos au"
			+ " palier partiel ; batterie avancée : la charge sur ses quatre cases du bas");
	}

	/** Charge {@code charge} : autant de voyants allumés, sur chacun des quatre flancs. */
	private static void checkSegments(Minecraft minecraft, List<BakedQuad> emissive, boolean vertical, int charge, String where) {
		Map<Direction, Integer> lit = LitSegments.perSide(minecraft, emissive, vertical);
		check(lit.size() == (charge == 0 ? 0 : 4) && lit.values().stream().allMatch(count -> count == charge),
			where + " charge " + charge + " : voyants allumés par flanc " + lit);
	}

	/** Quads émissifs de la batterie chargée, quel que soit le niveau : la part allumée du compteur grandit, son nombre de faces non. */
	private static final int METER_QUADS = 20;
	/** Batterie avancée : quads émissifs d'une case de la couche du bas (indice : charge 0 à 3). */
	private static final int[] ADVANCED_LOWER = {0, 5, 8, 8};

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

	/** Contenu des quads (texture, sommets, uv, émission), dans l'ordre : deux modèles cuits identiques ont la même signature. */
	static List<String> signature(List<BakedQuad> quads) {
		List<String> out = new ArrayList<>(quads.size());
		for (BakedQuad quad : quads) {
			StringBuilder line = new StringBuilder(quad.materialInfo().sprite().contents().name().toString());
			for (int i = 0; i < 4; i++) {
				line.append(' ').append(quad.position(i)).append(' ').append(quad.packedUV(i));
			}
			out.add(line.append(' ').append(quad.materialInfo().lightEmission()).toString());
		}
		return out;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	static String battery(String id, String orientation, String stage) {
		return "spacecraft:" + id + "[orientation=" + orientation + ",build_stage=" + stage + "]";
	}

	/** Niveau attendu de chaque batterie posée par {@link #place} (scènes du monde, avant l'assemblage du vaisseau). */
	private static final java.util.Map<BlockPos, Integer> EXPECTED = new java.util.LinkedHashMap<>();

	/** Pose une batterie et fixe son énergie au niveau {@code level} (0 à 3), coupée pour que rien ne la fasse varier. */
	static void place(TestServerContext server, BlockPos pos, String id, String orientation, String stage, int level) {
		server.runCommand("setblock " + pos(pos) + " " + battery(id, orientation, stage));
		TestBatteries.charge(server, pos, level);
		EXPECTED.put(pos.immutable(), level);
	}

	/** Case principale d'une batterie avancée d'orientation donnée dont la boîte (2×2×2) commence en {@code min}. */
	static BlockPos advancedMain(BlockPos min, ShapeOrientation orientation) {
		int[] box = ADVANCED_FOOTPRINT.bounds(orientation);
		return min.offset(-box[0], -box[1], -box[2]);
	}

	/**
	 * Batterie avancée dont la boîte (2×2×2) commence en {@code min} : boîte dégagée, case principale posée ({@code onPlace} pose les
	 * sept autres), énergie au niveau {@code level} ; ses huit cases (toutes visuelles) sont attendues à ce niveau.
	 */
	static void placeAdvanced(TestServerContext server, BlockPos min, ShapeOrientation orientation, String stage, int level) {
		server.runCommand("fill " + pos(min) + " " + pos(min.offset(1, 1, 1)) + " minecraft:air");
		BlockPos main = advancedMain(min, orientation);
		place(server, main, "advanced_battery", orientation.getSerializedName(), stage, level);
		for (int part = 0; part < ADVANCED_FOOTPRINT.parts(); part++) {
			EXPECTED.put(ADVANCED_FOOTPRINT.cell(main, orientation, part), level);
		}
	}

	/**
	 * Attend (au plus 100 ticks) que les jauges montrent les niveaux fixés côté serveur (là où tiquent les block entities ; le client
	 * n'a pas encore les chunks des scènes lointaines), au lieu d'une attente fixe.
	 */
	static void awaitCharges(ClientGameTestContext context, TestServerContext server) {
		for (int tick = 0; tick < 100; tick++) {
			boolean ok = server.computeOnServer(s -> EXPECTED.entrySet().stream().allMatch(entry -> shows(s.overworld().getBlockState(entry.getKey()),
				entry.getValue())));
			if (ok) {
				return;
			}
			context.waitTick();
		}
		String detail = server.computeOnServer(s -> EXPECTED.entrySet().stream()
			.filter(entry -> !shows(s.overworld().getBlockState(entry.getKey()), entry.getValue()))
			.map(entry -> entry.getKey().toShortString() + " : " + s.overworld().getBlockState(entry.getKey()) + " au lieu de " + entry.getValue())
			.toList().toString());
		throw new AssertionError("jauges non conformes après 100 ticks : " + detail);
	}

	private static boolean shows(BlockState state, int level) {
		return state.hasProperty(BatteryBlock.CHARGE) && state.getValue(BatteryBlock.CHARGE) == level;
	}

	static void build(TestServerContext server) {
		EXPECTED.clear();
		place(server, SOLO, "battery", "north_up", "complete", 2);
		placeAdvanced(server, ADVANCED, ShapeOrientation.NORTH_UP, "complete", 2);
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			place(server, STAGES.east(2 * i), "battery", "north_up", stages[i], 3);
		}
		for (int level = 0; level <= BatteryBlock.MAX_CHARGE_LEVEL; level++) {
			place(server, CHARGES.west(2 * level), "battery", "north_up", "complete", level);
			placeAdvanced(server, CHARGES.west(2 * level).above(), ShapeOrientation.NORTH_UP, "complete", level);
		}
		BlockPos far = ROOM.offset(4, 3, 4);
		server.runCommand("fill " + pos(ROOM.below()) + " " + pos(far) + " spacecraft:heavy_armor_block hollow");
		place(server, ROOM.offset(1, 0, 1), "battery", "south_up", "complete", 1);
		placeAdvanced(server, ROOM.offset(2, 0, 1), ShapeOrientation.SOUTH_UP, "complete", 3);
		server.runCommand("setblock " + pos(ROOM.offset(1, 0, 3)) + " minecraft:torch");
		// Mur d'armure : la batterie et la batterie avancée (dégagée de sa boîte par placeAdvanced), façades au nord affleurantes.
		server.runCommand("fill " + pos(WALL.offset(-1, 0, 0)) + " " + pos(WALL.offset(3, 2, 1)) + " spacecraft:light_armor_block");
		place(server, WALL, "battery", "north_up", "complete", 2);
		placeAdvanced(server, WALL.east(), ShapeOrientation.NORTH_UP, "complete", 2);
	}

	static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 c = Vec3.atCenterOf(SOLO);
		look(server, c.add(0.0, 0.3, -1.8), c);
		shot(context, world, "bat_01_face");
		look(server, c.add(1.3, 1.0, -1.4), c);
		shot(context, world, "bat_02_biais");
		look(server, c.add(1.8, 0.3, 0.0), c);
		shot(context, world, "bat_03_flanc_est");
		look(server, c.add(-1.1, 0.9, 1.5), c);
		shot(context, world, "bat_04_dos");
		look(server, c.add(0.0, 2.0, 0.1), c);
		shot(context, world, "bat_05_dessus");
		look(server, c.add(-12.0, 9.0, -14.0), c);
		shot(context, world, "bat_06_20_blocs");
		Vec3 advanced = Vec3.atLowerCornerOf(ADVANCED).add(1.0, 1.0, 1.0);
		look(server, advanced.add(0.0, 0.3, -3.0), advanced);
		shot(context, world, "bat_07_avancee_face");
		look(server, advanced.add(2.2, 1.8, -2.6), advanced);
		shot(context, world, "bat_08_avancee_biais");
		Vec3 stages = Vec3.atCenterOf(STAGES.east(3));
		look(server, stages.add(-0.8, 2.2, -4.4), stages);
		shot(context, world, "bat_09_paliers");
		Vec3 charges = new Vec3(CHARGES.getX() - 2.0, CHARGES.getY() + 1.5, CHARGES.getZ() + 0.5);
		look(server, charges.add(-0.6, 0.6, -5.5), charges);
		shot(context, world, "bat_10_niveaux_0_a_3");
		look(server, charges.add(-11.0, 8.0, -15.0), charges);
		shot(context, world, "bat_11_niveaux_20_blocs");
		Vec3 room = new Vec3(ROOM.getX() + 2.2, ROOM.getY() + 0.8, ROOM.getZ() + 2.0);
		look(server, room.add(-0.6, 0.6, 1.7), room);
		shot(context, world, "bat_12_piece_sombre");
		Vec3 wall = new Vec3(WALL.getX() + 1.5, WALL.getY() + 1.0, WALL.getZ());
		look(server, wall.add(1.6, 1.2, -3.0), wall);
		shot(context, world, "bat_13_mur");
		look(server, wall.add(0.0, 0.3, -2.6), wall);
		shot(context, world, "bat_14_mur_face");
	}

	/** Vaisseau tourné de 20° portant les deux batteries (maillage du mod). */
	static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill " + pos(SHIP_DECK) + " " + pos(SHIP_DECK.offset(2, 0, 2)) + " spacecraft:light_armor_block");
		place(server, SHIP_DECK.offset(0, 1, 1), "battery", "north_up", "complete", 3);
		placeAdvanced(server, SHIP_DECK.offset(1, 1, 1), ShapeOrientation.WEST_UP, "complete", 1);
		server.runCommand("spacecraft ship assemble " + pos(SHIP_DECK));
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_DECK), 8.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
		});
		context.waitTicks(15);
		Vec3 center = Vec3.atCenterOf(SHIP_DECK).add(1.0, 1.0, 1.0);
		look(server, center.add(-2.2, 2.0, -3.6), center);
		shot(context, world, "bat_15_vaisseau_20deg");
		SpaceCraft.LOGGER.info("[Batterie] vaisseau tourné de 20°");
	}

	/**
	 * Banc de batteries (GUIDE §8, repère) : 5 × 4 × 5 = 100 batteries, niveaux mêlés. Mesures journalisées {@code [Batterie] banc} :
	 * quads tracés (modèles cuits du banc, faces à cullface retirées contre un voisin qui les cache, règle du moteur) et temps net par
	 * image ({@link FrameProbe}, harnais retiré : médiane et 99e centile), face au banc puis au même endroit sans lui.
	 */
	static void bench(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		FrameProbe.install();
		// Comme StutterClientGameTest : ni plafond d'images, ni synchronisation verticale, ni limite « inactif » (30 i/s au bout d'une
		// minute sans entrée), sans quoi l'image est bornée à 33 ms et la mesure ne dit rien.
		int savedLimit = context.computeOnClient(minecraft -> minecraft.options.framerateLimit().get());
		boolean savedVsync = context.computeOnClient(minecraft -> minecraft.options.enableVsync().get());
		InactivityFpsLimit savedInactivity = context.computeOnClient(minecraft -> minecraft.options.inactivityFpsLimit().get());
		context.runOnClient(minecraft -> {
			minecraft.options.framerateLimit().set(260);
			minecraft.options.enableVsync().set(false);
			minecraft.options.inactivityFpsLimit().set(InactivityFpsLimit.MINIMIZED);
		});
		try {
			benchScene(context, world, server);
		} finally {
			context.runOnClient(minecraft -> {
				minecraft.options.framerateLimit().set(savedLimit);
				minecraft.options.enableVsync().set(savedVsync);
				minecraft.options.inactivityFpsLimit().set(savedInactivity);
			});
		}
	}

	private static void benchScene(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 center = Vec3.atLowerCornerOf(BENCH).add(BENCH_X / 2.0, BENCH_Y / 2.0, BENCH_Z / 2.0);
		look(server, center.add(-3.0, 1.5, -BENCH_Z / 2.0 - 5.5), center);
		FrameProbe.Report empty = measureFrames(context, world, "sans banc");
		server.runOnServer(s -> {
			for (BlockPos pos : BlockPos.betweenClosed(BENCH, BENCH.offset(BENCH_X - 1, BENCH_Y - 1, BENCH_Z - 1))) {
				s.overworld().setBlockAndUpdate(pos, ModBlocks.BATTERY.defaultBlockState().setValue(FootprintBlock.ORIENTATION, ShapeOrientation.NORTH_UP));
				TestBatteries.charged(s.overworld(), pos.immutable(), Math.floorMod(pos.getX() + pos.getY() + pos.getZ(), 4));
			}
		});
		context.waitTicks(15);
		FrameProbe.Report bank = measureFrames(context, world, "banc de batteries");
		shot(context, world, "bat_18_banc");
		int[] drawn = context.computeOnClient(BatteryClientGameTest::benchQuads);
		String line = String.format(java.util.Locale.ROOT, "[Batterie] banc %d × %d × %d : %d batteries, %d quads tracés (%.1f par batterie) ; image nette"
				+ " p50 %.2f ms (%.0f i/s), p99 %.2f ms ; sans le banc : p50 %.2f ms (%.0f i/s), p99 %.2f ms", BENCH_X, BENCH_Y, BENCH_Z, drawn[1],
			drawn[0], drawn[0] / (double) drawn[1], bank.p50, 1000.0 / bank.p50, bank.p99, empty.p50, 1000.0 / empty.p50, empty.p99);
		SpaceCraft.LOGGER.info(line);
	}

	private static FrameProbe.Report measureFrames(ClientGameTestContext context, TestSingleplayerContext world, String scenario) {
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> FrameProbe.arm());
		context.waitTicks(BENCH_TICKS);
		return context.computeOnClient(minecraft -> FrameProbe.disarm("batterie : " + scenario));
	}

	/** {quads tracés, batteries} du banc, côté client : quads sans cullface, plus ceux dont la face n'est pas cachée par le voisin. */
	private static int[] benchQuads(Minecraft minecraft) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		int quads = 0;
		int batteries = 0;
		List<BlockStateModelPart> parts = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(BENCH, BENCH.offset(BENCH_X - 1, BENCH_Y - 1, BENCH_Z - 1))) {
			BlockState state = minecraft.level.getBlockState(pos);
			check(state.is(ModBlocks.BATTERY), "banc incomplet en " + pos.toShortString() + " : " + state);
			batteries++;
			parts.clear();
			models.get(state).collectParts(RandomSource.create(42L), parts);
			for (BlockStateModelPart part : parts) {
				quads += part.getQuads(null).size();
				for (Direction side : Direction.values()) {
					if (Block.shouldRenderFace(state, minecraft.level.getBlockState(pos.relative(side)), side)) {
						quads += part.getQuads(side).size();
					}
				}
			}
		}
		return new int[] {quads, batteries};
	}

	/** Les objets : batterie en main (première personne), les deux dans l'inventaire (icônes, pleines). */
	static void item(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.BATTERY.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.ADVANCED_BATTERY.asItem()));
			player.getInventory().setItem(2, new ItemStack(ModBlocks.SURVIVAL_KIT.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.SOLAR_PANEL.asItem()));
		});
		look(server, new Vec3(SOLO.getX() - 4.5, GROUND + 1.62, SOLO.getZ() - 8.0), new Vec3(SOLO.getX() - 4.5, GROUND + 1.0, SOLO.getZ() - 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(70);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		shot(context, world, "bat_16_en_main");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "bat_17_inventaire");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			HudVisibility.hide(minecraft, true);
		});
		server.runCommand("gamemode spectator @a");
	}
}
