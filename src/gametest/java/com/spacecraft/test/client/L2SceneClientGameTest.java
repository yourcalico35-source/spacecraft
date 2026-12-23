package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.mojang.math.OctahedralGroup;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.multicell.MultiCellPartGeometry;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.BatteryBlock;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.OreType;
import com.spacecraft.network.payload.ShipBreakProgressPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Scène du levier L2 (docs/MULTICELL_L2_DESIGN.md §6.3 ; captures {@code l2_NN_*} dans build/run/clientGameTest/screenshots) : budget
 * après rechargement ({@link MultiCellBudget#measure}), puis au sol les 6 propulseurs dans 4 orientations, les batteries aux charges 0 à
 * 3 (la batterie avancée en 2×2×2), deux petits réacteurs 2×2×2 et deux gros 3×3×3 (avec et sans uranium, deux orientations pour
 * le gros), kit de survie, assembleur et raffinerie dans 2 orientations, un chantier aux paliers
 * partiel, endommagé et squelette ; un vaisseau (coque, poste, propulseurs sur 6 faces, deux gros propulseurs, batteries, réacteur,
 * kit) assemblé puis tourné de 20°, et des fissures sur les cases du pont (contour à bord, {@link #cracks}). Propulseurs éteints
 * (captures déterministes). Les états des blocs à empreinte sont relevés côté serveur (vaisseau avant l'assemblage, sol après la pose) ;
 * côté client, chaque couple (géométrie, groupe) L2 qu'ils désignent doit être matérialisé par le rendu (au plus 600 ticks, sinon échec
 * avec la liste), puis {@link MultiCellBudget#sceneCheck} borne les quads cuits et matérialisés. Sans L2 (bascule à {@code false}), même scène sans l'attente : base « avant » des captures. Avec
 * {@code -Dspacecraft.l2.trace=true}, journal des appels par chemin et famille de fil et du coût des matérialisations.
 */
public class L2SceneClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Propulseurs : grille de cellules de 6 × 6, orientation en x (4), propulseur en z (6). */
	private static final BlockPos THRUSTERS = new BlockPos(0, GROUND, 0);
	/** Machines : batteries, réacteurs, kit, assembleur, raffinerie. */
	private static final BlockPos MACHINES = new BlockPos(30, GROUND, 0);
	/** Chantier : paliers en x (3), blocs en z (3). */
	private static final BlockPos SITE = new BlockPos(30, GROUND, 22);
	/** Coque du vaisseau : 9 × 2 × 9 d'armure légère. */
	private static final BlockPos HULL = new BlockPos(46, GROUND + 10, 0);
	private static final BlockPos COCKPIT = HULL.offset(4, 2, 2);
	private static final String[] GROUND_ORIENTATIONS = {"north_up", "east_up", "south_up", "west_up"};
	private static final String[] SITE_STAGES = {"partial", "damaged", "frame"};
	/** Blocs détaillés par la mesure : les 7 blocs de la refonte (B4) et un propulseur. */
	private static final String[] TRACKED = {"survival_kit", "battery", "advanced_battery", "small_reactor", "large_reactor", "assembler",
		"refinery", "atmospheric_thruster"};
	/** Blocs à empreinte du pont du vaisseau, fissurés par {@link #cracks}. */
	private static final Set<Block> DECK = Set.of(ModBlocks.BATTERY, ModBlocks.ADVANCED_BATTERY, ModBlocks.SMALL_REACTOR, ModBlocks.SURVIVAL_KIT);
	/** Casseurs fictifs des fissures : identifiants négatifs (jamais ceux d'une entité), un par case. */
	private static final int CRACK_BREAKER = -7000;
	private static final int CRACK_STAGE = 7;

	/** États du vaisseau relevés avant l'assemblage (ils quittent alors le monde). */
	private final Set<BlockState> shipStates = new HashSet<>();

	/** Couple matérialisable : géométrie partagée (par identité) et groupe de la variante. */
	private record Lazy(MultiCellPartGeometry geometry, OctahedralGroup group) {
		@Override
		public String toString() {
			return geometry.model() + " / " + group.getSerializedName();
		}
	}

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		Shots.steadyBlockLight = true;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
			MultiCellPartModel.resetTrace();
			MultiCellBudget.measure(context, "L2 scène (rechargement)", TRACKED);
			Map<BlockPos, Integer> charges = new LinkedHashMap<>();
			buildGround(server, charges);
			Vec3 cockpitLocal = buildShip(context, server, charges);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			Set<BlockState> states = groundStates(server);
			states.addAll(shipStates);
			Set<Lazy> expected = context.computeOnClient(minecraft -> expected(minecraft, states));
			// Repli silencieux : des états de bloc qui déclarent L2 sans couple L2 chargé sauteraient l'attente de matérialisation.
			Set<String> declared = context.computeOnClient(minecraft -> new TreeSet<>(MultiCellBudget.declaredLazyBlocks(minecraft).stream()
				.map(Object::toString).toList()));
			if (declared.isEmpty() != expected.isEmpty()) {
				throw new AssertionError("[L2] scène : " + expected.size() + " couples L2 chargés, états de bloc déclarant L2 : " + declared
					+ " (type d'état non enregistré à l'exécution ?)");
			}
			shots(context, world, server, cockpitLocal);
			if (!expected.isEmpty()) {
				awaitMaterialized(context, expected);
			}
			SpaceCraft.LOGGER.info("[L2] scène : {} états de blocs à empreinte, {} couples L2 attendus, tous matérialisés", states.size(),
				expected.size());
			MultiCellBudget.sceneCheck(context, "L2 scène", TRACKED);
			trace();
		} finally {
			ShipSettings.gravityEnabled = gravity;
			Shots.steadyBlockLight = false;
			shipStates.clear();
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	// --- Pose ----------------------------------------------------------------------------------------------------------------

	private static ThrusterGallery.Config config(Block block) {
		return new ThrusterGallery.Config(block, BuiltInRegistries.BLOCK.getKey(block).getPath(), "l2", new int[0], null);
	}

	/** Pose un bloc à empreinte dont la boîte des cases commence en {@code min} ; rend la case principale. */
	private static BlockPos placeAt(TestServerContext server, Block block, BlockPos min, String orientation, String stage) {
		int[] box = ((FootprintBlock) block).spec().footprint().bounds(ShapeOrientation.valueOf(orientation.toUpperCase(Locale.ROOT)));
		BlockPos main = min.offset(-box[0], -box[1], -box[2]);
		ThrusterGallery.place(server, config(block), main, orientation, stage);
		return main;
	}

	/** Taille (x, y, z) de la boîte des cases d'un bloc à empreinte dans une orientation. */
	private static int[] size(Block block, String orientation) {
		int[] box = ((FootprintBlock) block).spec().footprint().bounds(ShapeOrientation.valueOf(orientation.toUpperCase(Locale.ROOT)));
		return new int[] {box[3] - box[0] + 1, box[4] - box[1] + 1, box[5] - box[2] + 1};
	}

	/** Batterie dont la boîte commence en {@code min}, chargée au niveau {@code level} (sur la case principale, porteuse de l'énergie). */
	private static void battery(TestServerContext server, Block block, BlockPos min, String orientation, int level, Map<BlockPos, Integer> charges) {
		BlockPos main = placeAt(server, block, min, orientation, "complete");
		TestBatteries.charge(server, main, level);
		charges.put(main.immutable(), level);
	}

	/** Réacteur (petit ou gros) dont la boîte commence en {@code min}, avec {@code ingots} lingots d'uranium (0 : à l'arrêt). */
	private static void reactor(TestServerContext server, Block block, BlockPos min, String orientation, int ingots) {
		BlockPos main = placeAt(server, block, min, orientation, "complete");
		server.runOnServer(s -> {
			if (!(s.overworld().getBlockEntity(main) instanceof ReactorBlockEntity reactor)) {
				throw new AssertionError("[L2] pas de réacteur en " + main.toShortString() + " : " + s.overworld().getBlockState(main));
			}
			if (ingots > 0) {
				reactor.setItem(0, new ItemStack(ModItems.refined(OreType.URANIUM), ingots));
			}
		});
	}

	private static void buildGround(TestServerContext server, Map<BlockPos, Integer> charges) {
		Block[] thrusters = {ModBlocks.ATMOSPHERIC_THRUSTER, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, ModBlocks.ION_THRUSTER, ModBlocks.LARGE_ION_THRUSTER,
			ModBlocks.HYDROGEN_THRUSTER, ModBlocks.LARGE_HYDROGEN_THRUSTER};
		for (int i = 0; i < thrusters.length; i++) {
			for (int j = 0; j < GROUND_ORIENTATIONS.length; j++) {
				placeAt(server, thrusters[i], THRUSTERS.offset(6 * j, 0, 6 * i), GROUND_ORIENTATIONS[j], "complete");
			}
		}
		for (int level = 0; level < 4; level++) {
			battery(server, ModBlocks.BATTERY, MACHINES.offset(2 * level, 0, 0), "north_up", level, charges);
			battery(server, ModBlocks.ADVANCED_BATTERY, MACHINES.offset(2 * level, 0, 2), "north_up", level, charges);
		}
		reactor(server, ModBlocks.SMALL_REACTOR, MACHINES.offset(0, 0, 4), "north_up", 4);
		reactor(server, ModBlocks.SMALL_REACTOR, MACHINES.offset(2, 0, 4), "north_up", 0);
		reactor(server, ModBlocks.LARGE_REACTOR, MACHINES.offset(5, 0, 4), "north_up", 4);
		reactor(server, ModBlocks.LARGE_REACTOR, MACHINES.offset(9, 0, 4), "east_up", 0);
		placeAt(server, ModBlocks.SURVIVAL_KIT, MACHINES.offset(0, 0, 7), "north_up", "complete");
		placeAt(server, ModBlocks.SURVIVAL_KIT, MACHINES.offset(2, 0, 7), "east_up", "complete");
		placeAt(server, ModBlocks.ASSEMBLER, MACHINES.offset(0, 0, 10), "north_up", "complete");
		placeAt(server, ModBlocks.ASSEMBLER, MACHINES.offset(3, 0, 10), "east_up", "complete");
		placeAt(server, ModBlocks.REFINERY, MACHINES.offset(0, 0, 14), "north_up", "complete");
		placeAt(server, ModBlocks.REFINERY, MACHINES.offset(4, 0, 14), "east_up", "complete");
		Block[] site = {ModBlocks.ASSEMBLER, ModBlocks.BATTERY, ModBlocks.ION_THRUSTER};
		for (int s = 0; s < SITE_STAGES.length; s++) {
			for (int b = 0; b < site.length; b++) {
				placeAt(server, site[b], SITE.offset(4 * s, 0, 4 * b), "north_up", SITE_STAGES[s]);
			}
		}
	}

	/**
	 * Vaisseau : coque 9 × 2 × 9, poste au-dessus ; petits propulseurs ioniques sur les 6 faces (tuyère vers l'extérieur), gros ionique à
	 * l'arrière et gros atmosphérique dessous ; batteries, réacteur et kit sur le pont. États relevés, puis assemblage et rotation de 20°.
	 * Rend la position locale (repère du vaisseau) de l'œil à bord, au-dessus et en arrière du poste.
	 */
	private Vec3 buildShip(ClientGameTestContext context, TestServerContext server, Map<BlockPos, Integer> charges) {
		server.runCommand("fill " + pos(HULL) + " " + pos(HULL.offset(8, 1, 8)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(COCKPIT) + " spacecraft:cockpit[orientation=north_up]");
		Block ion = ModBlocks.ION_THRUSTER;
		placeAt(server, ion, HULL.offset(4, 0, -2), "north_up", "complete");
		placeAt(server, ion, HULL.offset(4, 0, 9), "south_up", "complete");
		placeAt(server, ion, HULL.offset(9, 0, 4), "east_up", "complete");
		placeAt(server, ion, HULL.offset(-2, 0, 4), "west_up", "complete");
		placeAt(server, ion, HULL.offset(2, 2, 6), "up_north", "complete");
		placeAt(server, ion, HULL.offset(6, -2, 6), "down_north", "complete");
		placeAt(server, ModBlocks.LARGE_ION_THRUSTER, HULL.offset(0, 0, 9), "south_up", "complete");
		int[] large = size(ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, "down_north");
		placeAt(server, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, HULL.offset(1, -large[1], 1), "down_north", "complete");
		battery(server, ModBlocks.BATTERY, HULL.offset(6, 2, 2), "north_up", 3, charges);
		battery(server, ModBlocks.ADVANCED_BATTERY, HULL.offset(6, 2, 4), "west_up", 1, charges);
		reactor(server, ModBlocks.SMALL_REACTOR, HULL.offset(0, 2, 3), "north_up", 4);
		placeAt(server, ModBlocks.SURVIVAL_KIT, HULL.offset(7, 2, 6), "south_up", "complete");
		awaitCharges(context, server, charges);
		BlockPos min = HULL.offset(-4, -6, -4);
		BlockPos max = HULL.offset(12, 4, 14);
		shipStates.addAll(server.computeOnServer(s -> footprintStates(s.overworld(), min, max)));
		server.runCommand("spacecraft ship assemble " + pos(HULL));
		context.waitTicks(5);
		Vec3 local = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(HULL), 12.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			Vec3 eye = ship.getTransform().toLocal(Vec3.atBottomCenterOf(COCKPIT).add(0.0, 1.9, 0.8));
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.toRadians(20.0)));
			return eye;
		});
		context.waitTicks(15);
		return local;
	}

	/** Attend (au plus 100 ticks) que les jauges des batteries montrent les niveaux fixés côté serveur. */
	private static void awaitCharges(ClientGameTestContext context, TestServerContext server, Map<BlockPos, Integer> charges) {
		for (int tick = 0; tick < 100; tick++) {
			boolean ok = server.computeOnServer(s -> charges.entrySet().stream().allMatch(entry -> shows(s.overworld().getBlockState(entry.getKey()),
				entry.getValue())));
			if (ok) {
				return;
			}
			context.waitTick();
		}
		String detail = server.computeOnServer(s -> charges.entrySet().stream()
			.filter(entry -> !shows(s.overworld().getBlockState(entry.getKey()), entry.getValue()))
			.map(entry -> entry.getKey().toShortString() + " : " + s.overworld().getBlockState(entry.getKey()) + " au lieu de " + entry.getValue())
			.toList().toString());
		throw new AssertionError("[L2] jauges non conformes après 100 ticks : " + detail);
	}

	private static boolean shows(BlockState state, int level) {
		return state.hasProperty(BatteryBlock.CHARGE) && state.getValue(BatteryBlock.CHARGE) == level;
	}

	private static Set<BlockState> groundStates(TestServerContext server) {
		BlockPos min = new BlockPos(-2, GROUND, -4);
		BlockPos max = new BlockPos(44, GROUND + 6, 40);
		return server.computeOnServer(s -> footprintStates(s.overworld(), min, max));
	}

	private static Set<BlockState> footprintStates(ServerLevel level, BlockPos min, BlockPos max) {
		Set<BlockState> states = new HashSet<>();
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			BlockState state = level.getBlockState(pos);
			if (state.getBlock() instanceof FootprintBlock) {
				states.add(state);
			}
		}
		return states;
	}

	// --- Rendu et matérialisation ------------------------------------------------------------------------------------------

	private static Set<Lazy> expected(Minecraft minecraft, Set<BlockState> states) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		Set<Lazy> expected = new HashSet<>();
		for (BlockState state : states) {
			if (models.get(state) instanceof MultiCellPartModel model) {
				expected.add(new Lazy(model.geometry(), model.group()));
			}
		}
		return expected;
	}

	private static void shots(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, Vec3 cockpitLocal) {
		look(server, new Vec3(26.0, GROUND + 42.0, -26.0), new Vec3(26.0, GROUND + 2.0, 16.0));
		shot(context, world, "l2_01_sol_ensemble");
		Vec3 thrusters = Vec3.atCenterOf(THRUSTERS.offset(11, 0, 17));
		look(server, thrusters.add(-14.0, 16.0, -24.0), thrusters);
		shot(context, world, "l2_02_sol_propulseurs");
		Vec3 machines = Vec3.atCenterOf(MACHINES.offset(3, 1, 8));
		look(server, machines.add(-9.0, 8.0, -12.0), machines);
		shot(context, world, "l2_03_sol_machines");
		Vec3 site = Vec3.atCenterOf(SITE.offset(4, 0, 4));
		look(server, site.add(-7.0, 7.0, -10.0), site);
		shot(context, world, "l2_04_chantier");
		Vec3 ship = Vec3.atCenterOf(HULL.offset(4, 0, 4));
		look(server, ship.add(12.0, 7.0, 14.0), ship);
		shot(context, world, "l2_05_vaisseau_20deg");
		look(server, ship.add(9.0, -8.0, -9.0), ship);
		shot(context, world, "l2_06_vaisseau_dessous");
		Vec3[] eye = new Vec3[2];
		server.runOnServer(s -> {
			ShipEntity entity = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(HULL), 16.0)
				.orElseThrow(() -> new AssertionError("Vaisseau perdu"));
			eye[0] = entity.getTransform().toWorld(cockpitLocal);
			eye[1] = entity.getTransform().toWorld(cockpitLocal.add(0.0, -2.2, -6.0));
		});
		look(server, eye[0], eye[1]);
		shot(context, world, "l2_07_a_bord");
		cracks(context, world, server);
	}

	/**
	 * Contour à bord ({@code ShipOutlineRenderer.submitCrack}, puis {@code submitBreakingBlockModel} : {@code emitQuads} au fil de rendu
	 * sous Fabric, docs/MULTICELL_L2_DESIGN.md §5) : fissure à l'étape {@value #CRACK_STAGE} sur chaque case des blocs à empreinte du pont,
	 * reçue comme celle d'un autre joueur ({@link ShipBreakProgressPayload}, un casseur fictif par case). Chaque case fissurée doit
	 * désigner un modèle L2 quand la bascule est active ; capture témoin {@code l2_08a_temoin_sans_fissures} de la même vue, capture
	 * {@code l2_08_fissures_a_bord}, puis fissures retirées. Sous trace, seuls les appels {@code emitQuads} du fil de rendu comptent
	 * ({@code collectParts} y sert aussi au fantôme), et ceux de la capture témoin sont retranchés : il doit en rester au moins un.
	 */
	private static void cracks(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3[] view = new Vec3[2];
		int[] shipId = new int[1];
		List<BlockPos> cells = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(HULL), 16.0)
				.orElseThrow(() -> new AssertionError("Vaisseau perdu"));
			List<BlockPos> found = new ArrayList<>();
			ship.getStorage().forEachBlock((x, y, z, state) -> {
				if (DECK.contains(state.getBlock())) {
					found.add(new BlockPos(x, y, z));
				}
			});
			if (found.isEmpty()) {
				throw new AssertionError("[L2] fissures : aucun bloc à empreinte sur le pont du vaisseau");
			}
			Vec3 center = Vec3.ZERO;
			for (BlockPos cell : found) {
				center = center.add(Vec3.atCenterOf(cell));
			}
			center = center.scale(1.0 / found.size());
			view[0] = ship.getTransform().toWorld(center.add(3.0, 4.0, 5.0));
			view[1] = ship.getTransform().toWorld(center);
			shipId[0] = ship.getId();
			return found;
		});
		// Témoin : même vue sans fissures ; les appels emit du fil de rendu qu'il compte (autres rendus) sont retranchés.
		look(server, view[0], view[1]);
		long witnessStart = renderThreadEmits();
		shot(context, world, "l2_08a_temoin_sans_fissures");
		long witness = renderThreadEmits() - witnessStart;
		server.runOnServer(s -> sendCracks(s.getPlayerList().getPlayers(), shipId[0], cells, CRACK_STAGE));
		context.waitFor(minecraft -> ShipBreakController.cracks().stream().filter(crack -> crack.shipId() == shipId[0]).count() == cells.size(), 100);
		boolean[] lazy = new boolean[1];
		String notLazy = context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) minecraft.level.getEntity(shipId[0]);
			BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
			boolean isLazy = ModBlocks.BATTERY.getStateDefinition().getPossibleStates().stream()
				.anyMatch(state -> models.get(state) instanceof MultiCellPartModel);
			lazy[0] = isLazy;
			if (!isLazy) {
				return null;
			}
			List<String> plain = cells.stream().filter(cell -> !(models.get(ship.getStorage().getBlockState(cell)) instanceof MultiCellPartModel))
				.map(cell -> ship.getStorage().getBlockState(cell).toString()).toList();
			return plain.isEmpty() ? null : plain.toString();
		});
		if (notLazy != null) {
			throw new AssertionError("[L2] fissures : cases du pont hors L2 sous la bascule : " + notLazy);
		}
		long before = renderThreadEmits();
		shot(context, world, "l2_08_fissures_a_bord");
		long calls = renderThreadEmits() - before - witness;
		server.runOnServer(s -> sendCracks(s.getPlayerList().getPlayers(), shipId[0], cells, -1));
		context.waitFor(minecraft -> ShipBreakController.cracks().stream().noneMatch(crack -> crack.shipId() == shipId[0]), 100);
		if (MultiCellPartModel.tracing() && lazy[0] && calls <= 0) {
			throw new AssertionError("[L2] fissures : aucun appel emitQuads des modèles L2 au fil de rendu dû aux fissures (" + calls
				+ ", témoin sans fissures " + witness + ")");
		}
		SpaceCraft.LOGGER.info("[L2] fissures à bord : {} cases fissurées (étape {}){}", cells.size(), CRACK_STAGE,
			MultiCellPartModel.tracing() ? ", " + calls + " appels emit@Render thread dus aux fissures (témoin sans fissures : " + witness + ")" : "");
	}

	private static void sendCracks(List<ServerPlayer> players, int shipId, List<BlockPos> cells, int stage) {
		for (int i = 0; i < cells.size(); i++) {
			ShipBreakProgressPayload payload = new ShipBreakProgressPayload(shipId, CRACK_BREAKER - i, cells.get(i), stage);
			for (ServerPlayer player : players) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/**
	 * Appels {@code emitQuads} tracés au fil de rendu (0 sans trace). Sous Fabric, la casse passe par {@code emitQuads}
	 * ({@code BlockFeatureRendererMixin} remplace {@code renderBreakingBlockModelSubmits}) ; {@code collectParts} n'est pas compté.
	 */
	private static long renderThreadEmits() {
		return MultiCellPartModel.traceCalls().getOrDefault("emit@Render thread", 0L);
	}

	/** Attend (au plus 600 ticks) que chaque couple attendu soit publié dans son cache ; échec avec la liste des manquants. */
	private static void awaitMaterialized(ClientGameTestContext context, Set<Lazy> expected) {
		List<Lazy> missing = List.of();
		for (int tick = 0; tick <= 600; tick++) {
			missing = expected.stream().filter(couple -> couple.geometry().cached(couple.group()) == null).toList();
			if (missing.isEmpty()) {
				return;
			}
			context.waitTick();
		}
		List<String> names = missing.stream().map(Lazy::toString).sorted().toList();
		throw new AssertionError("[L2] scène : " + missing.size() + " couples sur " + expected.size() + " non matérialisés après 600 ticks : "
			+ names.subList(0, Math.min(40, names.size())));
	}

	private static void trace() {
		if (!MultiCellPartModel.tracing()) {
			return;
		}
		long bakes = MultiCellPartGeometry.lazyBakes();
		long nanos = MultiCellPartGeometry.lazyBakeNanos();
		List<String> calls = new ArrayList<>();
		MultiCellPartModel.traceCalls().forEach((path, count) -> calls.add(path + " " + count));
		List<String> threads = new ArrayList<>();
		MultiCellPartGeometry.lazyBakesByThread().forEach((thread, stats) -> threads.add(String.format(Locale.ROOT,
			"%s %d (%.1f ms, %.3f ms en moyenne, plus longue %.2f ms)", thread, stats[0], stats[1] / 1.0e6, stats[1] / 1.0e6 / stats[0],
			stats[2] / 1.0e6)));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[L2] trace : %d cuissons paresseuses, %.1f ms au total, %.3f ms en moyenne ; par fil %s ; "
			+ "appels %s", bakes, nanos / 1.0e6, bakes == 0 ? 0.0 : nanos / 1.0e6 / bakes, threads, calls));
	}
}
