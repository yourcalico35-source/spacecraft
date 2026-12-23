package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.AutopilotStop;
import com.spacecraft.remote.autopilot.Waypoint;
import com.spacecraft.remote.camera.CameraScan;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.remote.camera.ScanResult;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.script.ScriptError;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * GS de la commande à distance et de la caméra (REMOTE_CONTROL_DESIGN, lot 8 ; critère 8 du plan) : propriétés et actions déclarées ;
 * {@code goto} qui engage le pilote automatique ; points tapés aux trois formats ; {@code take_control} et {@code view} refusées aux
 * programmes ; balayage lu au lancement suivant ; verrouillage puis attaque ; un programme ne voit que sa construction, et dans elle
 * que ce que son propriétaire peut commander ({@code TargetRights}) ; actions qui engagent refusées pendant qu'un joueur commande, au
 * plafond par propriétaire, contre une cible alliée sans tir ami. Jamais le nom d'un vaisseau d'autrui.
 *
 * <p>Lot {@code remote_script} : tir ami coupé, gravité des vaisseaux coupée. Les drones sont posés au-dessus du plafond de la zone et
 * ne volent qu'à la verticale (colonne de chunks forcés du test) ; un drone qui sortirait de la colonne est arrêté et le test échoue.
 * Vaisseaux et joueurs sont rendus par un nettoyage qui s'exécute toujours ({@link TestCleanups#always}).
 */
public class RemoteScriptGameTests {
	static final String SCRIPT = "spacecraft-test:remote_script";
	static final String CAP = AutopilotGameTests.CAP;
	static final BlockPos ORIGIN = AutopilotGameTests.ORIGIN;
	/** Bloc programmable de la croix de vol (au-dessus du propulseur ouest). */
	static final BlockPos CROSS_PROGRAM = new BlockPos(0, 2, 1);
	/** Chercheur « debout » : commande au centre (avant vers le haut), caméra tournée vers le haut, bloc programmable. */
	static final BlockPos S_CENTER = new BlockPos(1, 1, 1);
	static final BlockPos S_CAMERA = S_CENTER.south();
	static final BlockPos S_BATTERY = S_CENTER.north();
	static final BlockPos S_ANTENNA = S_CENTER.west();
	static final BlockPos S_PROGRAM = new BlockPos(2, 1, 0);
	/** Cible : boîte de 3 m à {@value #TARGET_RISE} m au-dessus du chercheur, à l'aplomb de sa caméra. */
	static final int TARGET_RISE = 20;
	static final BlockPos TARGET = ORIGIN.offset(0, TARGET_RISE, 1);
	/** Plafond de l'attaque (m/s) : un choc modéré, dans la colonne du test. */
	static final double ATTACK_SPEED = 20.0;
	static final String SECRET = AutopilotTargetGameTests.SECRET;

	/** Propriétés et actions du lot 8 (critère 8). */
	static final List<String> REMOTE_PROPERTIES = List.of("autopilot", "mode", "speed_limit", "waypoints", "waypoint", "waypoint_distance",
		"arrived", "has_target", "target_distance", "target_speed", "target_x", "target_y", "target_z", "controlled", "x", "y", "z");
	static final List<String> REMOTE_ACTIONS = List.of("autopilot_on", "autopilot_off", "autopilot_toggle", "mode_one_way", "mode_round_trip",
		"mode_patrol", "speed_limit", "waypoint_add", "waypoints_clear", "goto", "attack", "target_clear", "take_control");
	static final List<String> CAMERA_PROPERTIES = List.of("scan_range", "scan_hit", "scan_kind", "scan_distance", "scan_x", "scan_y", "scan_z",
		"scan_vx", "scan_vy", "scan_vz", "scan_relation", "scan_tick", "locked");
	static final List<String> CAMERA_ACTIONS = List.of("scan", "lock", "view");

	// --- Aides -----------------------------------------------------------------------------------------

	/** Drone programmable : le drone et la position locale de son bloc programmable. */
	record Scripted(Drone drone, BlockPos program, @Nullable BlockPos camera) {
		ShipEntity ship() {
			return drone.ship();
		}

		ProgrammableBlockEntity program(GameTestHelper helper) {
			return TopologyTests.hosted(helper, drone.ship(), program, ProgrammableBlockEntity.class);
		}

		CameraBlockEntity camera(GameTestHelper helper) {
			if (camera == null) {
				throw helper.assertionException("drone sans caméra");
			}
			return TopologyTests.hosted(helper, drone.ship(), camera, CameraBlockEntity.class);
		}

		RemoteControlBlockEntity remote(GameTestHelper helper) {
			return drone.remote(helper);
		}

		/** Commande alimentée, antenne active, bloc programmable alimenté, caméra alimentée s'il y en a une. */
		boolean ready(GameTestHelper helper) {
			return drone.ready(helper) && program(helper).isPowered() && (camera == null || camera(helper).isPowered());
		}
	}

	/** Croix de vol de {@link RemoteControlGameTests#cross} avec un bloc programmable ; commande nommée « RC ». */
	static Scripted cross(GameTestHelper helper, BlockPos origin, @Nullable Probe owner) {
		ShipBlockStorage storage = RemoteControlGameTests.cross(true);
		storage.setBlockState(CROSS_PROGRAM, program());
		BlockPos center = new BlockPos(1, 1, 1);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		if (owner != null) {
			ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		}
		RemoteControlGameTests.charge(helper, ship, center.above().south());
		Scripted scripted = new Scripted(new Drone(ship, center, center.below().south()), CROSS_PROGRAM, null);
		scripted.remote(helper).setCustomName("RC");
		return scripted;
	}

	/**
	 * Chercheur : commande à distance au centre (avant vers le haut, {@link ShapeOrientation#UP_NORTH}), propulseur atmosphérique
	 * dessous, caméra tournée vers le haut, gyroscope, batterie chargée, antenne, bloc programmable. Commande « RC », caméra « Cam ».
	 */
	static Scripted seeker(GameTestHelper helper, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, S_CENTER, ShapeOrientation.UP_NORTH);
		AtmoThrusters.put(storage, S_CENTER.below(), Direction.DOWN);
		Footprints.put(storage, ModBlocks.CAMERA, S_CAMERA, ShapeOrientation.UP_NORTH);
		storage.setBlockState(S_CENTER.east(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(S_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(S_ANTENNA, ModBlocks.ANTENNA.defaultBlockState());
		storage.setBlockState(S_PROGRAM, program());
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, S_BATTERY);
		Scripted scripted = new Scripted(new Drone(ship, S_CENTER, S_ANTENNA), S_PROGRAM, S_CAMERA);
		scripted.remote(helper).setCustomName("RC");
		scripted.camera(helper).setCustomName("Cam");
		return scripted;
	}

	static net.minecraft.world.level.block.state.BlockState program() {
		return ModBlocks.PROGRAMMABLE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH);
	}

	/** Source compilée sans erreur. */
	static void source(GameTestHelper helper, ProgrammableBlockEntity program, String source) {
		ScriptError error = program.setSource(source);
		helper.assertTrue(error == null, "programme refusé : " + (error == null ? "" : error.getMessage()));
	}

	/** Lancement demandé (argument {@code arg}) ; il tourne à la fin du tick. */
	static void run(GameTestHelper helper, ProgrammableBlockEntity program, String arg) {
		helper.assertTrue(program.requestRun(arg), "lancement « " + arg + " » demandé");
	}

	static void waitRuns(GameTestHelper helper, ProgrammableBlockEntity program, int runs) {
		helper.assertTrue(program.runs() >= runs, "lancement " + runs + " pas encore exécuté (" + program.runs() + ")");
		helper.assertTrue(program.error() == null, "erreur du programme : " + program.error());
	}

	/** Point tapé « x y z » (coordonnées du monde, deux décimales). */
	static String typed(Vec3 at) {
		return AutopilotGameTests.typed(at);
	}

	/** Le nom d'autrui n'apparaît ni dans la sortie du programme ni dans les messages du joueur. */
	static void assertNoForeignName(GameTestHelper helper, ProgrammableBlockEntity program, Probe player, String what) {
		for (String line : program.output()) {
			helper.assertTrue(!line.contains(SECRET), what + " : nom d'autrui dans la sortie « " + line + " »");
		}
		AutopilotTargetGameTests.assertNoForeignName(helper, player, what);
	}

	/** Nombres d'une ligne de sortie (séparés par des espaces). */
	static double[] numbers(GameTestHelper helper, String line, int count) {
		String[] parts = line.trim().split(" ");
		helper.assertValueEqual(parts.length, count, "nombres de la ligne « " + line + " »");
		double[] values = new double[count];
		for (int i = 0; i < count; i++) {
			try {
				values[i] = Double.parseDouble(parts[i]);
			} catch (NumberFormatException e) {
				throw helper.assertionException("nombre attendu dans « " + line + " » : " + parts[i]);
			}
		}
		return values;
	}

	/** Lignes GS qui ajoutent {@value AutopilotData#MAX_POINTS} fois le point tapé {@code typed} à la commande {@code rc}. */
	static String fill(String typed) {
		StringBuilder lines = new StringBuilder();
		for (int i = 0; i < AutopilotData.MAX_POINTS; i++) {
			lines.append("  act(rc, \"waypoint_add\", \"").append(typed).append("\")\n");
		}
		return lines.toString().stripTrailing();
	}

	static void assertNear(GameTestHelper helper, double actual, double expected, double tolerance, String what) {
		helper.assertTrue(Math.abs(actual - expected) <= tolerance, String.format(Locale.ROOT, "%s : %.4f au lieu de %.4f (± %.4f)", what, actual,
			expected, tolerance));
	}

	/**
	 * Nombre écrit par {@code echo} égal à {@code expected} au chiffre près : le GS écrit au plus 10 chiffres significatifs
	 * ({@code ScriptValue#formatNumber}), soit trois décimales pour une coordonnée de sept chiffres (zone de test loin de l'origine).
	 */
	static void assertPrinted(GameTestHelper helper, double actual, double expected, String what) {
		double magnitude = Math.abs(expected) < 1.0 ? 0.0 : Math.floor(Math.log10(Math.abs(expected)));
		assertNear(helper, actual, expected, 0.5 * Math.pow(10.0, magnitude - 9.0) + 1.0e-9, what);
	}

	/** Retire joueurs et vaisseaux au démontage du test, réussi ou non. */
	static void cleanupAlways(GameTestHelper helper, List<? extends Probe> players, ShipEntity... ships) {
		TestCleanups.always(helper, () -> CameraLinkGameTests.cleanup(helper, players, ships));
	}

	// --- Catalogue -------------------------------------------------------------------------------------

	/**
	 * Critère 8 : toutes les propriétés et actions du lot existent ; {@code take_control} et {@code view} sont réservées aux joueurs,
	 * les autres permises aux programmes.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 20)
	public void gsCatalogDeclared(GameTestHelper helper) {
		for (String id : REMOTE_PROPERTIES) {
			helper.assertTrue(PropertyRegistry.find(ModBlockEntities.REMOTE_CONTROL, id) != null, "propriété de la commande : " + id);
		}
		for (String id : CAMERA_PROPERTIES) {
			helper.assertTrue(PropertyRegistry.find(ModBlockEntities.CAMERA, id) != null, "propriété de la caméra : " + id);
		}
		for (String id : REMOTE_ACTIONS) {
			helper.assertTrue(BlockActions.find(ModBlockEntities.REMOTE_CONTROL, id) != null, "action de la commande : " + id);
			helper.assertValueEqual(BlockActions.isPlayerOnly(ModBlockEntities.REMOTE_CONTROL, id), id.equals("take_control"),
				"réservée aux joueurs : " + id);
		}
		for (String id : CAMERA_ACTIONS) {
			helper.assertTrue(BlockActions.find(ModBlockEntities.CAMERA, id) != null, "action de la caméra : " + id);
			helper.assertValueEqual(BlockActions.isPlayerOnly(ModBlockEntities.CAMERA, id), id.equals("view"), "réservée aux joueurs : " + id);
		}
		helper.succeed();
	}

	// --- Pilote automatique ----------------------------------------------------------------------------

	/**
	 * {@code goto} : la liste (deux points tapés à l'écran) devient le seul point donné, en aller simple, et le pilote automatique
	 * s'engage pour le propriétaire du programme. Les propriétés lues dans le lancement qui agit sont encore les anciennes (les actions
	 * partent à la fin du lancement) ; le lancement suivant lit le vol (point 1 sur 1, distance, vitesse maximale) ; à l'arrivée,
	 * {@code arrived} et la position de la commande ({@code x}, {@code y}, {@code z}). Vol vertical de 12 m.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 400)
	public void gsGotoStartsAutopilot(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsGoto");
		Scripted drone = cross(helper, ORIGIN, owner);
		cleanupAlways(helper, List.of(owner), drone.ship());
		Vec3[] goal = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				Vec3 start = AutopilotGameTests.reference(drone.drone());
				goal[0] = start.add(0.0, 12.0, 0.0);
				AutopilotGameTests.add(helper, owner, drone.drone(), start.add(0.0, 30.0, 0.0));
				AutopilotGameTests.add(helper, owner, drone.drone(), start.add(0.0, 40.0, 0.0));
				source(helper, drone.program(helper), """
					var rc = block("RC")
					if arg() == "go" then
					  echo(get(rc, "autopilot"), get(rc, "waypoints"), get(rc, "waypoint"))
					  echo(act(rc, "speed_limit", 5), act(rc, "goto", "%s"))
					  echo(get(rc, "autopilot"))
					elif arg() == "vol" then
					  echo(get(rc, "autopilot"), get(rc, "mode"), get(rc, "waypoints"), get(rc, "waypoint"), get(rc, "speed_limit"))
					  echo(get(rc, "waypoint_distance") > 0, get(rc, "arrived"), get(rc, "controlled"))
					else
					  echo(get(rc, "autopilot"), get(rc, "arrived"), get(rc, "waypoint_distance"))
					  echo(get(rc, "x"), get(rc, "y"), get(rc, "z"))
					end
					""".formatted(typed(goal[0])));
				run(helper, drone.program(helper), "go");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("false 2 1", "true true", "false"),
					"premier lancement : anciennes valeurs, actions acceptées");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(data.engaged() && data.mode() == AutopilotMode.ONE_WAY && data.points().size() == 1 && data.index() == 0,
					"aller simple engagé vers le seul point : " + data);
				helper.assertTrue(data.points().getFirst().position().distanceTo(goal[0]) < 0.01, "point de goto : " + data.points().getFirst());
				helper.assertTrue(drone.ship().control().autopilotEngaged(), "le vaisseau a son pilote automatique");
				helper.assertValueEqual(data.speed(), 5.0, "vitesse maximale");
				run(helper, drone.program(helper), "vol");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> helper.assertValueEqual(drone.program(helper).output(), List.of("true 0 1 1 5", "true false false"),
				"lancement suivant : le vol"))
			.thenWaitUntil(() -> {
				helper.assertTrue(!AutopilotTargetGameTests.outside(helper, drone.ship(), 8, 8), "sorti de la colonne du test");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(!data.engaged() && data.stop().orElse(null) == AutopilotStop.ARRIVED, "en vol : "
					+ AutopilotGameTests.where(drone.drone(), goal[0]));
			})
			// Arrivé, le drone peut encore glisser de quelques millimètres par tick : immobilisé, sa position lue par le programme est
			// celle que le test relit (gravité coupée dans ce lot).
			.thenExecute(() -> drone.ship().stopMotion())
			.thenExecuteAfter(1, () -> run(helper, drone.program(helper), "fin"))
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 3))
			.thenExecute(() -> {
				helper.assertTrue(drone.ship().getVelocity().lengthSquared() < 1.0e-12, "drone immobile : " + drone.ship().getVelocity());
				List<String> output = drone.program(helper).output();
				helper.assertValueEqual(output.size(), 2, "sortie de l'arrivée : " + output);
				String[] state = output.getFirst().split(" ");
				helper.assertTrue(state.length == 3 && state[0].equals("false") && state[1].equals("true"), "arrivé : " + output);
				double left = Double.parseDouble(state[2]);
				helper.assertTrue(left >= 0.0 && left <= AutopilotGameTests.OVERSHOOT, "distance au point à l'arrivée : " + output);
				double[] at = numbers(helper, output.get(1), 3);
				Vec3 reference = AutopilotGameTests.reference(drone.drone());
				assertPrinted(helper, at[0], reference.x, "x de la commande");
				assertPrinted(helper, at[1], reference.y, "y de la commande");
				assertPrinted(helper, at[2], reference.z, "z de la commande");
			})
			.thenSucceed();
	}

	/**
	 * {@code waypoint_add} aux trois formats (« x y z », « x,y,z », « GPS:nom:x:y:z: ») ; un point illisible et un point hors du
	 * niveau rendent {@code act} faux tout de suite (revue du lot 8, I-4), sans rien mettre de côté. Modes de parcours et vitesse ;
	 * {@code waypoints_clear}. Liste remplie à {@value AutopilotData#MAX_POINTS} points : un point de plus rend vrai (revue finale,
	 * IMP-2 : la liste pleine ne se juge qu'à l'exécution, un {@code waypoints_clear} du même lancement l'aurait vidée) mais n'est pas
	 * ajouté ; {@code goto} vers un point illisible ou hors du niveau rend faux tout de suite, sans rien engager. Une vitesse hors de 1
	 * à 100 est une erreur d'argument du programme.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsWaypointParsing(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsPoints");
		Scripted drone = cross(helper, ORIGIN, owner);
		cleanupAlways(helper, List.of(owner), drone.ship());
		Vec3[] points = new Vec3[3];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				Vec3 start = AutopilotGameTests.reference(drone.drone());
				for (int i = 0; i < points.length; i++) {
					points[i] = start.add(0.0, 10.0 * (i + 1), 0.0);
				}
				String comma = String.format(Locale.ROOT, "%.2f,%.2f,%.2f", points[1].x, points[1].y, points[1].z);
				String gps = String.format(Locale.ROOT, "GPS:Balise:%.2f:%.2f:%.2f:", points[2].x, points[2].y, points[2].z);
				source(helper, drone.program(helper), """
					var rc = block("RC")
					if arg() == "ajout" then
					  echo(act(rc, "waypoint_add", "%s"), act(rc, "waypoint_add", "%s"), act(rc, "waypoint_add", "%s"))
					  echo(act(rc, "waypoint_add", "illisible"), act(rc, "waypoint_add", "0 100000 0"))
					  echo(act(rc, "mode_patrol"), act(rc, "speed_limit", 7))
					elif arg() == "lecture" then
					  echo(get(rc, "waypoints"), get(rc, "waypoint"), get(rc, "mode"), get(rc, "speed_limit"), get(rc, "autopilot"))
					  echo(act(rc, "mode_round_trip"), act(rc, "waypoints_clear"))
					elif arg() == "vide" then
					  echo(get(rc, "waypoints"), get(rc, "waypoint"), get(rc, "waypoint_distance"), get(rc, "mode"))
					elif arg() == "remplir" then
					%s
					elif arg() == "plein" then
					  echo(act(rc, "waypoint_add", "%s"), act(rc, "goto", "illisible"), act(rc, "goto", "0 100000 0"), get(rc, "waypoints"))
					else
					  act(rc, "speed_limit", 150)
					end
					""".formatted(typed(points[0]), comma, gps, fill(typed(points[0])), typed(points[1])));
				run(helper, drone.program(helper), "ajout");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("true true true", "false false", "true true"),
					"points lisibles acceptés ; illisible et hors du niveau : faux tout de suite");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertValueEqual(data.points().size(), 3, "trois points lus, rien des deux refusés : " + data.points());
				for (int i = 0; i < points.length; i++) {
					Waypoint point = data.points().get(i);
					helper.assertTrue(point.position().distanceTo(points[i]) < 0.01 && point.dimension().equals(helper.getLevel().dimension()),
						"point " + (i + 1) + " : " + point);
				}
				helper.assertValueEqual(data.points().get(2).name(), "Balise", "nom du point GPS");
				helper.assertTrue(data.routeMode() == AutopilotMode.PATROL && !data.engaged(), "patrouille, pas engagé : " + data);
				helper.assertValueEqual(data.speed(), 7.0, "vitesse maximale");
				run(helper, drone.program(helper), "lecture");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("3 1 2 7 false", "true true"), "points relus");
				helper.assertTrue(drone.remote(helper).autopilot().points().isEmpty(), "liste vidée");
				run(helper, drone.program(helper), "vide");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 3))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("0 0 -1 1"), "sans point : waypoint 0, distance -1, aller-retour");
				run(helper, drone.program(helper), "remplir");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 4))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.remote(helper).autopilot().points().size(), AutopilotData.MAX_POINTS, "liste remplie");
				run(helper, drone.program(helper), "plein");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 5))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("true false false " + AutopilotData.MAX_POINTS),
					"liste pleine : vrai (jugée à l'exécution) ; goto illisible ou hors du niveau : faux tout de suite");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(data.points().size() == AutopilotData.MAX_POINTS && !data.engaged() && !drone.ship().control().autopilotEngaged(),
					"point de trop pas ajouté à l'exécution, rien d'engagé : " + data);
				run(helper, drone.program(helper), "trop");
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.program(helper).runs() >= 6, "sixième lancement"))
			.thenExecute(() -> {
				ScriptError error = drone.program(helper).error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.BAD_ACTION_ARG), "vitesse de 150 : erreur d'argument (" + error + ")");
				helper.assertValueEqual(drone.remote(helper).autopilot().speed(), 7.0, "vitesse inchangée");
			})
			.thenSucceed();
	}

	/**
	 * Un programme ne prend jamais la main d'un drone ni n'ouvre de vue : {@code take_control} et {@code view} lèvent « action réservée
	 * aux joueurs » (programme arrêté), sans session, sans préparation, sans vue, même avec le propriétaire connecté à portée.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 100)
	public void gsCannotTakeControl(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsTake");
		Scripted drone = seeker(helper, owner);
		cleanupAlways(helper, List.of(owner), drone.ship());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				source(helper, drone.program(helper), "act(block(\"RC\"), \"take_control\")");
				run(helper, drone.program(helper), "");
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.program(helper).runs() >= 1, "lancé"))
			.thenExecute(() -> {
				ProgrammableBlockEntity program = drone.program(helper);
				ScriptError error = program.error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.PLAYER_ONLY_ACTION), "take_control refusée : " + error);
				helper.assertValueEqual(program.state(), ProgrammableBlockEntity.State.ERROR, "programme arrêté");
				helper.assertTrue(!RemoteSessions.hasSession(owner) && !RemoteSessions.isControlled(drone.ship()), "aucune session");
				helper.assertTrue(!RemotePreload.isPending(owner), "aucune préparation");
				helper.assertTrue(drone.ship().seats().remoteId() == -1 && !drone.ship().seats().hasCommander(), "personne aux commandes");
				source(helper, program, "act(block(\"Cam\"), \"view\")");
				run(helper, program, "");
			})
			.thenWaitUntil(() -> helper.assertTrue(drone.program(helper).runs() >= 2, "relancé"))
			.thenExecute(() -> {
				ScriptError error = drone.program(helper).error();
				helper.assertTrue(error != null && error.key().equals(ScriptError.PLAYER_ONLY_ACTION), "view refusée : " + error);
				helper.assertTrue(!CameraViews.isViewing(owner), "aucune vue ouverte");
				helper.assertTrue(!RemoteSessions.hasSession(owner), "toujours aucune session");
			})
			.thenSucceed();
	}

	/**
	 * Pendant qu'un joueur commande le drone (session distante), {@code autopilot_on}, {@code goto}, {@code attack} et
	 * {@code autopilot_toggle} n'engagent rien : refusées à l'exécution, en fin de lancement ({@code act} rend vrai : revue finale,
	 * IMP-2, le refus du moment ne juge plus un état que le lancement modifie) ; régler le mode ou ajouter un point reste permis. La
	 * main rendue, {@code autopilot_on} engage.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsActionsRefusedWhenCommanded(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsCmd");
		Scripted drone = cross(helper, ORIGIN, owner);
		cleanupAlways(helper, List.of(owner), drone.ship());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				Vec3 point = AutopilotGameTests.reference(drone.drone()).add(0.0, 30.0, 0.0);
				AutopilotGameTests.speed(helper, owner, drone.drone(), 1.0);
				source(helper, drone.program(helper), """
					var rc = block("RC")
					if arg() == "pris" then
					  echo(get(rc, "controlled"))
					  echo(act(rc, "autopilot_on"), act(rc, "goto", "%s"), act(rc, "attack"), act(rc, "autopilot_toggle"))
					  echo(act(rc, "mode_patrol"), act(rc, "waypoint_add", "%s"))
					else
					  echo(get(rc, "controlled"), act(rc, "autopilot_on"))
					end
					""".formatted(typed(point), typed(point)));
				helper.assertTrue(RemoteControlGameTests.take(owner, drone.drone()), "prise en main");
				RemoteControlGameTests.assertControls(helper, owner, drone.drone());
				run(helper, drone.program(helper), "pris");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("true", "true true true true", "true true"),
					"actions qui engagent : acceptées au moment d'act, jugées à l'exécution");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(!data.engaged() && !drone.ship().control().autopilotEngaged(), "rien d'engagé : " + data);
				helper.assertTrue(data.routeMode() == AutopilotMode.PATROL && data.points().size() == 1, "mode et point réglés : " + data);
				helper.assertTrue(RemoteControlGameTests.release(owner), "main rendue");
				run(helper, drone.program(helper), "libre");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("false true"), "main rendue : engagé");
				helper.assertTrue(drone.remote(helper).autopilot().engaged(), "pilote automatique engagé par le programme");
				drone.remote(helper).autopilotOff();
			})
			.thenSucceed();
	}

	/**
	 * Plafond de {@value SettingEnvironment#AUTOPILOT_CAP} pilote automatique par propriétaire : le programme d'un second drone du même
	 * propriétaire voit {@code goto}, {@code autopilot_on} et {@code autopilot_toggle} refusées à l'exécution tant que le premier vole
	 * ({@code act} rend vrai : le plafond se juge en fin de lancement, revue finale, IMP-2) ; le premier coupé par son programme, le
	 * second engage.
	 */
	@GameTest(environment = CAP, maxTicks = 200)
	public void gsOwnerCapRefused(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsCap");
		Scripted first = cross(helper, ORIGIN, owner);
		Scripted second = cross(helper, ORIGIN.offset(0, 8, 0), owner);
		cleanupAlways(helper, List.of(owner), first.ship(), second.ship());
		String script = """
			var rc = block("RC")
			if arg() == "go" then
			  echo(act(rc, "speed_limit", 1), act(rc, "goto", "%s"))
			elif arg() == "essai" then
			  echo(act(rc, "speed_limit", 1), act(rc, "goto", "%s"), act(rc, "autopilot_on"), act(rc, "autopilot_toggle"))
			else
			  echo(act(rc, "autopilot_off"))
			end
			""";
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.ready(helper) && second.ready(helper), "drones prêts"))
			.thenExecute(() -> {
				for (Scripted drone : List.of(first, second)) {
					String point = typed(AutopilotGameTests.reference(drone.drone()).add(0.0, 100.0, 0.0));
					source(helper, drone.program(helper), script.formatted(point, point));
				}
				run(helper, first.program(helper), "go");
			})
			.thenWaitUntil(() -> waitRuns(helper, first.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(first.program(helper).output(), List.of("true true"), "premier drone : goto accepté");
				helper.assertTrue(first.remote(helper).autopilot().engaged(), "premier drone engagé");
				run(helper, second.program(helper), "essai");
			})
			.thenWaitUntil(() -> waitRuns(helper, second.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(second.program(helper).output(), List.of("true true true true"),
					"plafond atteint : acceptées au moment d'act, refusées à l'exécution");
				helper.assertTrue(!second.remote(helper).autopilot().engaged() && !second.ship().control().autopilotEngaged(), "second pas engagé");
				run(helper, first.program(helper), "stop");
			})
			.thenWaitUntil(() -> waitRuns(helper, first.program(helper), 2))
			.thenExecute(() -> {
				helper.assertTrue(!first.remote(helper).autopilot().engaged(), "premier coupé par son programme");
				run(helper, second.program(helper), "go");
			})
			.thenWaitUntil(() -> waitRuns(helper, second.program(helper), 2))
			.thenExecute(() -> {
				helper.assertTrue(second.remote(helper).autopilot().engaged(), "place libérée : second engagé ("
					+ second.program(helper).output() + ")");
				second.remote(helper).autopilotOff();
			})
			.thenSucceed();
	}

	// --- Caméra ----------------------------------------------------------------------------------------

	/**
	 * {@code scan} : le lancement qui balaie lit encore l'ancien résultat (rien : {@code scan_tick} −1, aucune position) ; le suivant
	 * lit le vaisseau touché (genre 2, autre équipage : relation 2, jamais un nom), le point, la distance, la vitesse de la cible et le
	 * tick, égaux au résultat noté sur la caméra. Refus du moment ({@code ActionGate}) : sans charge, ou plafond du serveur atteint.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsScanThenReadNextRun(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsScan");
		Scripted drone = seeker(helper, owner);
		ShipEntity target = AutopilotTargetGameTests.box(helper, TARGET, 3, null);
		cleanupAlways(helper, List.of(owner), drone.ship(), target);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				CameraBlockEntity camera = drone.camera(helper);
				Agent agent = new Agent.BlockAgent(drone.program(helper));
				camera.setScanCharge(0.0);
				helper.assertTrue(camera.refuses("scan", agent) && camera.refuses("lock", agent), "sans charge : refusées");
				camera.setScanCharge(2000.0);
				helper.assertTrue(!camera.refuses("scan", agent)
					|| CameraScan.automatedSlotsLeft(helper.getLevel().getServer(), drone.ship().owner()) <= 0, "chargée : acceptée");
				target.setVelocity(new Vector3d(0.0, 0.0, 0.5));
				source(helper, drone.program(helper), """
					var cam = block("Cam")
					if arg() == "balaie" then
					  echo(get(cam, "scan_tick"), get(cam, "scan_hit"), get(cam, "scan_kind"), get(cam, "scan_distance"), get(cam, "scan_x") == nil)
					  echo(act(cam, "scan", 100), get(cam, "scan_tick"))
					else
					  echo(get(cam, "scan_hit"), get(cam, "scan_kind"), get(cam, "scan_relation"), get(cam, "locked"), get(cam, "scan_range") >= 0)
					  echo(get(cam, "scan_distance"), get(cam, "scan_x"), get(cam, "scan_y"), get(cam, "scan_z"), get(cam, "scan_tick"))
					  echo(get(cam, "scan_vx"), get(cam, "scan_vy"), get(cam, "scan_vz"))
					end
					""");
				run(helper, drone.program(helper), "balaie");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("-1 false 0 -1 true", "true -1"),
					"lancement du balayage : ancien résultat");
				ScanResult result = drone.camera(helper).lastScan();
				helper.assertTrue(result.kind() == ScanResult.Kind.SHIP && result.target().equals(Optional.of(target.getUUID())),
					"vaisseau touché : " + CameraGameTests.describe(result));
				run(helper, drone.program(helper), "lecture");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				List<String> output = drone.program(helper).output();
				helper.assertValueEqual(output.size(), 3, "sortie de la lecture : " + output);
				helper.assertValueEqual(output.getFirst(), "true 2 2 false true", "touché, vaisseau, autre équipage, pas de verrou");
				ScanResult result = drone.camera(helper).lastScan();
				double[] hit = numbers(helper, output.get(1), 5);
				assertPrinted(helper, hit[0], result.distance(), "scan_distance");
				assertPrinted(helper, hit[1], result.point().x, "scan_x");
				assertPrinted(helper, hit[2], result.point().y, "scan_y");
				assertPrinted(helper, hit[3], result.point().z, "scan_z");
				assertNear(helper, hit[4], result.tick(), 0.0, "scan_tick");
				double[] velocity = numbers(helper, output.get(2), 3);
				assertPrinted(helper, velocity[2], result.velocity().z, "scan_vz");
				helper.assertTrue(velocity[2] > 0.25, "vitesse de la cible lue : " + output.get(2));
				Vec3 eye = drone.camera(helper).eyeWorld();
				helper.assertTrue(eye != null, "œil de la caméra");
				assertNear(helper, hit[0], target.getWorldBounds().minY - eye.y, 0.05, "distance au dessous de la cible");
				assertNoForeignName(helper, drone.program(helper), owner, "balayage");
			})
			.thenSucceed();
	}

	/**
	 * Verrouillage puis attaque, en GS : {@code attack} sans cible n'engage rien ({@code act} rend vrai : la cible ne se juge qu'en fin
	 * de lancement, revue finale, IMP-2) ; {@code lock} verrouille le vaisseau vu (autre
	 * équipage) et le copie dans la commande ; le lancement suivant lit la cible ({@code has_target}, distance, position,
	 * {@code locked}), règle la vitesse et attaque ; le drone monte et percute la cible. Jamais le nom de la cible.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 400)
	public void gsLockThenAttack(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsAttack");
		Scripted drone = seeker(helper, owner);
		ShipEntity target = AutopilotTargetGameTests.box(helper, TARGET, 3, null);
		cleanupAlways(helper, List.of(owner), drone.ship(), target);
		boolean[] escaped = {false};
		boolean[] hit = {false};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				drone.camera(helper).setScanCharge(2000.0);
				source(helper, drone.program(helper), LOCK_THEN_ATTACK);
				run(helper, drone.program(helper), "attaque");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("cible false", "attaque true"),
					"sans cible : act rend vrai, la cible se juge à l'exécution");
				helper.assertTrue(!drone.remote(helper).attacking() && !drone.remote(helper).autopilot().engaged(), "sans cible : rien d'engagé");
				run(helper, drone.program(helper), "verrou");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("verrou true"), "verrouillage accepté");
				TargetLock camera = drone.camera(helper).rawLock();
				TargetLock copied = drone.remote(helper).rawTargetLock();
				helper.assertTrue(camera != null && camera.kind() == TargetLock.Kind.SHIP && camera.ship().equals(Optional.of(target.getUUID())),
					"vaisseau verrouillé par la caméra : " + camera);
				helper.assertTrue(copied != null && copied.sameTarget(camera), "verrou copié dans la commande : " + copied);
				run(helper, drone.program(helper), "attaque");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 3))
			.thenExecute(() -> {
				List<String> output = drone.program(helper).output();
				helper.assertValueEqual(output.size(), 3, "sortie de l'attaque : " + output);
				helper.assertValueEqual(output.getFirst(), "cible true", "cible lue");
				double[] seen = numbers(helper, output.get(1), 5);
				Vec3 center = target.getWorldBounds().getCenter();
				Vec3 control = drone.remote(helper).worldCenter();
				helper.assertTrue(control != null, "commande dans le monde");
				assertNear(helper, seen[0], center.distanceTo(control), 0.5, "target_distance");
				assertNear(helper, seen[1], center.x, 0.5, "target_x");
				assertNear(helper, seen[2], center.y, 0.5, "target_y");
				assertNear(helper, seen[3], center.z, 0.5, "target_z");
				assertNear(helper, seen[4], 1.0, 0.0, "locked (1)");
				helper.assertValueEqual(output.get(2), "attaque true", "attaque acceptée");
				RemoteControlBlockEntity remote = drone.remote(helper);
				helper.assertTrue(remote.attacking() && remote.autopilot().speed() == ATTACK_SPEED, "mode cible engagé à "
					+ ATTACK_SPEED + " m/s : " + remote.autopilot());
				helper.onEachTick(() -> {
					if (hit[0] || escaped[0]) {
						return;
					}
					if (AutopilotTargetGameTests.gap(drone.ship().getWorldBounds(), target.getWorldBounds()) <= 0.3
						|| target.getVelocity().length() > 0.5 + AutopilotTargetGameTests.HIT_DELTA_V) {
						hit[0] = true;
					} else if (AutopilotTargetGameTests.outside(helper, drone.ship(), 8, 8)) {
						escaped[0] = true;
						AutopilotTargetGameTests.halt(helper, drone.drone());
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(hit[0] || escaped[0], String.format(Locale.ROOT, "en vol : %.1f m/s, écart %.2f m",
				drone.ship().getVelocity().length(), AutopilotTargetGameTests.gap(drone.ship().getWorldBounds(), target.getWorldBounds()))))
			.thenExecute(() -> {
				helper.assertTrue(!escaped[0], "le drone est sorti de la colonne du test");
				assertNoForeignName(helper, drone.program(helper), owner, "verrouillage et attaque");
			})
			.thenSucceed();
	}

	/** Programme du rapport : verrouille par la caméra « Cam », puis attaque par la commande « RC » (vitesse 20 m/s). */
	static final String LOCK_THEN_ATTACK = """
		var cam = block("Cam")
		var rc = block("RC")
		if arg() == "verrou" then
		  echo("verrou", act(cam, "lock", 100))
		else
		  echo("cible", get(rc, "has_target"))
		  if get(rc, "has_target") then
		    var verrou = 0
		    if get(cam, "locked") then verrou = 1 end
		    echo(get(rc, "target_distance"), get(rc, "target_x"), get(rc, "target_y"), get(rc, "target_z"), verrou)
		    act(rc, "speed_limit", 20)
		  end
		  echo("attaque", act(rc, "attack"))
		end
		""";

	/**
	 * Tir ami coupé : la cible verrouillée est un vaisseau du même équipage. Le verrou est pris et copié ({@code has_target}, relation
	 * 1 : votre équipage), mais rien n'est engagé ({@code act} rend vrai : la cible se juge en fin de lancement, revue finale, IMP-2).
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsAlliedAttackRefused(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsAlly");
		Scripted drone = seeker(helper, owner);
		ShipEntity target = AutopilotTargetGameTests.box(helper, TARGET, 3, owner.getUUID());
		cleanupAlways(helper, List.of(owner), drone.ship(), target);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				drone.camera(helper).setScanCharge(2000.0);
				source(helper, drone.program(helper), LOCK_THEN_ATTACK);
				run(helper, drone.program(helper), "verrou");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("verrou true"), "verrou d'un allié pris");
				helper.assertValueEqual(drone.camera(helper).lastScan().relation(), 1, "relation : votre équipage");
				helper.assertTrue(drone.remote(helper).rawTargetLock() != null, "verrou copié dans la commande");
				run(helper, drone.program(helper), "attaque");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				List<String> output = drone.program(helper).output();
				helper.assertTrue(output.size() == 3 && output.getFirst().equals("cible true") && output.get(2).equals("attaque true"),
					"attaque d'un allié : jugée à l'exécution : " + output);
				helper.assertTrue(!drone.remote(helper).attacking() && !drone.remote(helper).autopilot().engaged(), "rien d'engagé");
			})
			.thenSucceed();
	}

	// --- Construction ----------------------------------------------------------------------------------

	/**
	 * Un programme ne voit que sa construction, et dans elle ce que son propriétaire peut commander ({@code TargetRights}). Drone sans
	 * antenne amarré à la station d'un autre joueur (batterie, connecteur et caméra « CamTiers » posés par lui) : la caméra du tiers
	 * reste invisible. Une station du propriétaire, liée par son antenne (sa caméra est listée pour le joueur), et un autre drone du
	 * propriétaire, non amarré : invisibles aussi. Seules la caméra et la commande du drone se trouvent par nom et par type.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 300)
	public void gsSeesOnlyOwnConstruction(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsOwn");
		Probe stranger = AutopilotGameTests.owner(helper, "gsTiers");
		// Station du tiers : batterie, connecteur d'amarrage, caméra.
		BlockPos strangerBattery = new BlockPos(2, 1, 3);
		BlockPos strangerCamera = new BlockPos(2, 2, 3);
		BlockPos port = new BlockPos(3, 1, 3);
		helper.setBlock(strangerBattery, ModBlocks.BATTERY);
		helper.getBlockEntity(strangerBattery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		Footprints.place(helper, ModBlocks.CAMERA, strangerCamera, ShapeOrientation.EAST_UP);
		CameraLinkGameTests.own(helper, stranger, strangerBattery, port, strangerCamera);
		helper.getBlockEntity(strangerCamera, CameraBlockEntity.class).setCustomName("CamTiers");
		// Station du propriétaire, liée par antenne.
		CameraLinkGameTests.Station own = CameraLinkGameTests.station(helper, new BlockPos(6, 1, 6), owner, true);
		CameraLinkGameTests.tune(helper, own, "Station", 2000);
		own.camera(helper).setCustomName("CamStation");
		// Drone amarré : connecteur, commande, batterie, bloc programmable, caméra.
		BlockPos connector = BlockPos.ZERO;
		BlockPos control = new BlockPos(1, 0, 0);
		BlockPos battery = new BlockPos(2, 0, 0);
		BlockPos programPos = new BlockPos(1, 1, 0);
		BlockPos cameraPos = new BlockPos(2, 1, 0);
		ShipBlockStorage blocks = DockingTests.blocks(connector, DockingTests.connector(Direction.WEST), battery, ModBlocks.BATTERY.defaultBlockState(),
			programPos, program());
		Footprints.put(blocks, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		Footprints.put(blocks, ModBlocks.CAMERA, cameraPos, ShapeOrientation.EAST_UP);
		ShipEntity ship = DockingTests.spawn(helper, blocks, port.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, 0.0), ship.getTransform().rotation());
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, battery);
		Scripted drone = new Scripted(new Drone(ship, control, control), programPos, cameraPos);
		drone.remote(helper).setCustomName("RC");
		drone.camera(helper).setCustomName("Cam");
		// Autre drone du propriétaire, au-dessus de la zone.
		Scripted other = cross(helper, ORIGIN, owner);
		other.remote(helper).setCustomName("RC2");
		cleanupAlways(helper, List.of(owner, stranger), ship, other.ship());
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.remote(helper).isPowered() && drone.program(helper).isPowered()
				&& drone.camera(helper).isPowered() && own.ready(helper), "drone et stations prêts"))
			.thenExecute(() -> helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(port), ship, connector),
				DockingService.LockResult.LOCKED, "amarrage à la station du tiers"))
			.thenExecute(() -> {
				helper.assertTrue(CameraLinkGameTests.listed(owner, own.ref(helper)) != null, "caméra de la station liée par antenne");
				source(helper, drone.program(helper), """
					echo(block("CamTiers") == nil, block("CamStation") == nil, block("RC2") == nil)
					echo(len(blocks("camera")), len(blocks("remote_control")), name(block("Cam")), name(block("RC")))
					""");
				run(helper, drone.program(helper), "");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> helper.assertValueEqual(drone.program(helper).output(), List.of("true true true", "1 1 Cam RC"),
				"seuls les blocs de la construction que le propriétaire commande"))
			.thenSucceed();
	}

	/**
	 * Revue du lot 8, sens inverse de {@link #gsSeesOnlyOwnConstruction} : un programme posé par le tiers sur sa station, à laquelle le
	 * drone du propriétaire est amarré, ne voit que ce que le tiers peut commander. Ni la commande ni la caméra du drone ne se trouvent
	 * (par nom ou par type) ; la caméra du tiers, oui.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 300)
	public void gsStationOfStrangerSeesNothingOfDockedDrone(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsOwnB");
		Probe stranger = AutopilotGameTests.owner(helper, "gsTiersB");
		// Station du tiers : batterie, connecteur d'amarrage, caméra, bloc programmable.
		BlockPos strangerBattery = new BlockPos(2, 1, 3);
		BlockPos strangerCamera = new BlockPos(2, 2, 3);
		BlockPos strangerProgram = new BlockPos(1, 1, 3);
		BlockPos port = new BlockPos(3, 1, 3);
		helper.setBlock(strangerBattery, ModBlocks.BATTERY);
		helper.getBlockEntity(strangerBattery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(port, DockingTests.connector(Direction.EAST));
		Footprints.place(helper, ModBlocks.CAMERA, strangerCamera, ShapeOrientation.EAST_UP);
		helper.setBlock(strangerProgram, program());
		CameraLinkGameTests.own(helper, stranger, strangerBattery, port, strangerCamera, strangerProgram);
		helper.getBlockEntity(strangerCamera, CameraBlockEntity.class).setCustomName("CamTiers");
		// Drone du propriétaire amarré : connecteur, commande, batterie, caméra.
		BlockPos connector = BlockPos.ZERO;
		BlockPos control = new BlockPos(1, 0, 0);
		BlockPos battery = new BlockPos(2, 0, 0);
		BlockPos cameraPos = new BlockPos(2, 1, 0);
		ShipBlockStorage blocks = DockingTests.blocks(connector, DockingTests.connector(Direction.WEST), battery, ModBlocks.BATTERY.defaultBlockState());
		Footprints.put(blocks, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		Footprints.put(blocks, ModBlocks.CAMERA, cameraPos, ShapeOrientation.EAST_UP);
		ShipEntity ship = DockingTests.spawn(helper, blocks, port.east());
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.25, 0.0, 0.0), ship.getTransform().rotation());
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, battery);
		RemoteControlBlockEntity remote = TopologyTests.hosted(helper, ship, control, RemoteControlBlockEntity.class);
		remote.setCustomName("RC");
		TopologyTests.hosted(helper, ship, cameraPos, CameraBlockEntity.class).setCustomName("Cam");
		cleanupAlways(helper, List.of(owner, stranger), ship);
		DockingService docking = DockingTests.docking(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(remote.isPowered() && helper.getBlockEntity(strangerProgram, ProgrammableBlockEntity.class).isPowered(),
				"drone et station prêts"))
			.thenExecute(() -> helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(port), ship, connector),
				DockingService.LockResult.LOCKED, "amarrage à la station du tiers"))
			.thenExecute(() -> {
				ProgrammableBlockEntity program = helper.getBlockEntity(strangerProgram, ProgrammableBlockEntity.class);
				source(helper, program, """
					echo(block("RC") == nil, block("Cam") == nil, name(block("CamTiers")))
					echo(len(blocks("camera")), len(blocks("remote_control")))
					""");
				run(helper, program, "");
			})
			.thenWaitUntil(() -> waitRuns(helper, helper.getBlockEntity(strangerProgram, ProgrammableBlockEntity.class), 1))
			.thenExecute(() -> helper.assertValueEqual(helper.getBlockEntity(strangerProgram, ProgrammableBlockEntity.class).output(),
				List.of("true true CamTiers", "1 0"), "le tiers ne voit rien du drone amarré"))
			.thenSucceed();
	}

	// --- Exemples du document du langage ---------------------------------------------------------------------

	/** Exemple « patrouille » du document joueur du langage GS (§9), recopié tel quel. */
	static final String PATROL_EXAMPLE = """
					# Patrouille sur trois points : run "patrouille", run "etat", run "stop"
					var rc = block("RC")
					if rc == nil then
					  echo("Aucun bloc nommé RC")
					  return
					end
					if arg() == "stop" then
					  act(rc, "autopilot_off")
					elif arg() == "etat" then
					  echo("Engagé :", get(rc, "autopilot"), "; point", get(rc, "waypoint"), "sur", get(rc, "waypoints"))
					  echo("Distance :", round(get(rc, "waypoint_distance")), "m")
					else
					  act(rc, "waypoints_clear")
					  var ok = act(rc, "waypoint_add", "GPS:Mine:1200:70:-300:")
					  ok = act(rc, "waypoint_add", "1500 90 -150") and ok
					  ok = act(rc, "waypoint_add", "0, 120, 0") and ok
					  if not ok then
					    echo("Point refusé : illisible ou hors du niveau")
					    return
					  end
					  act(rc, "mode_patrol")
					  act(rc, "speed_limit", 30)
					  if act(rc, "autopilot_on") then
					    echo("Patrouille engagée")
					  else
					    echo("Refusé : voir §6.10")
					  end
					end
					""";

	/**
	 * Revue du lot 8 : l'exemple « patrouille » du document du langage GS (§9) tourne tel quel. Drone sans propulseur (commande, batterie,
	 * gyroscope, antenne, bloc programmable : il ne bouge pas, même engagé vers des points lointains). {@code patrouille} : « Patrouille
	 * engagée », trois points (le premier nommé « Mine »), patrouille, 30 m/s, pilote engagé ; {@code etat} : engagé, point 1 sur 3, distance
	 * arrondie au premier point ; {@code stop} : pilote coupé.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsPatrolExampleRunsAsWritten(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsPatrol");
		Scripted drone = patrolDrone(helper, owner);
		ShipEntity ship = drone.ship();
		cleanupAlways(helper, List.of(owner), ship);
		Vec3 mine = new Vec3(1200.0, 70.0, -300.0);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				source(helper, drone.program(helper), PATROL_EXAMPLE);
				run(helper, drone.program(helper), "patrouille");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("Patrouille engagée"), "lancement « patrouille »");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(data.engaged() && data.routeMode() == AutopilotMode.PATROL, "patrouille engagée : " + data);
				helper.assertValueEqual(data.points().size(), 3, "trois points : " + data.points());
				helper.assertValueEqual(data.points().getFirst().name(), "Mine", "premier point nommé");
				List<Vec3> expected = List.of(mine, new Vec3(1500.0, 90.0, -150.0), new Vec3(0.0, 120.0, 0.0));
				for (int i = 0; i < expected.size(); i++) {
					helper.assertTrue(data.points().get(i).position().distanceTo(expected.get(i)) < 0.01, "point " + (i + 1) + " : "
						+ data.points().get(i));
				}
				helper.assertValueEqual(data.speed(), Math.min(30.0, com.spacecraft.ship.ShipSettings.maxLinearSpeed), "30 m/s (ou le plafond du serveur)");
				run(helper, drone.program(helper), "etat");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 2))
			.thenExecute(() -> {
				List<String> output = drone.program(helper).output();
				long distance = Math.round(AutopilotGameTests.reference(drone.drone()).distanceTo(mine));
				helper.assertValueEqual(output.size(), 2, "lancement « etat » : " + output);
				helper.assertValueEqual(output.getFirst(), "Engagé : true ; point 1 sur 3", "état");
				String line = output.get(1);
				helper.assertTrue(line.startsWith("Distance : ") && line.endsWith(" m"), "distance : " + line);
				double printed = Double.parseDouble(line.substring("Distance : ".length(), line.length() - " m".length()));
				helper.assertTrue(Math.abs(printed - distance) <= 1.0, "distance arrondie au premier point : " + line + " (attendu " + distance + ")");
				run(helper, drone.program(helper), "stop");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 3))
			.thenExecute(() -> {
				helper.assertTrue(!drone.remote(helper).autopilot().engaged() && !drone.ship().control().autopilotEngaged(), "pilote coupé");
				helper.assertValueEqual(drone.remote(helper).autopilot().stop().orElse(null), AutopilotStop.MANUAL, "coupé à la main");
			})
			.thenSucceed();
	}

	/** Drone de l'exemple « patrouille » : sans propulseur (commande « RC », batterie, gyroscope, antenne, bloc programmable). */
	static Scripted patrolDrone(GameTestHelper helper, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, S_CENTER, ShapeOrientation.UP_NORTH);
		storage.setBlockState(S_CENTER.east(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(S_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(S_ANTENNA, ModBlocks.ANTENNA.defaultBlockState());
		storage.setBlockState(S_PROGRAM, program());
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, S_BATTERY);
		Scripted drone = new Scripted(new Drone(ship, S_CENTER, S_ANTENNA), S_PROGRAM, null);
		drone.remote(helper).setCustomName("RC");
		return drone;
	}

	/**
	 * Revue finale, IMP-2 : l'exemple « patrouille » tourne aussi quand la commande a déjà {@value AutopilotData#MAX_POINTS} points.
	 * Son {@code waypoints_clear} vide la liste avant ses trois {@code waypoint_add}, dans le même lancement : la liste pleine ne se juge
	 * qu'à l'exécution, et l'exemple ne dit plus « Point refusé » à tort. Trois points, patrouille engagée.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsPatrolExampleRunsWithFullList(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsPatrolFull");
		Scripted drone = patrolDrone(helper, owner);
		cleanupAlways(helper, List.of(owner), drone.ship());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				Agent agent = new Agent.BlockAgent(drone.program(helper));
				for (int i = 0; i < AutopilotData.MAX_POINTS; i++) {
					helper.assertTrue(remote.addWaypoint(agent, i + " 70 0"), "point " + (i + 1));
				}
				helper.assertValueEqual(remote.autopilot().points().size(), AutopilotData.MAX_POINTS, "liste pleine avant l'exemple");
				source(helper, drone.program(helper), PATROL_EXAMPLE);
				run(helper, drone.program(helper), "patrouille");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("Patrouille engagée"), "liste pleine au départ : lancement « patrouille »");
				AutopilotData data = drone.remote(helper).autopilot();
				helper.assertTrue(data.engaged() && data.routeMode() == AutopilotMode.PATROL, "patrouille engagée : " + data);
				helper.assertValueEqual(data.points().size(), 3, "liste vidée puis trois points : " + data.points());
				helper.assertValueEqual(data.points().getFirst().name(), "Mine", "premier point nommé");
				drone.remote(helper).autopilotOff();
			})
			.thenSucceed();
	}

	/**
	 * Revue finale, IMP-2 : changement de cible en un seul lancement. Le drone attaque déjà un point fixe ; le programme lance
	 * {@code target_clear}, puis {@code lock} (la caméra verrouille le vaisseau vu et le copie dans la commande), puis {@code attack} :
	 * les trois rendent vrai, et à la fin du lancement le drone attaque le vaisseau. Avant, {@code attack} était refusée au moment
	 * d'{@code act} (« le drone attaque déjà »), alors que {@code target_clear} allait couper l'attaque dans le même lancement.
	 */
	@GameTest(environment = SCRIPT, maxTicks = 200)
	public void gsRetargetInOneRun(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "gsRetarget");
		Scripted drone = seeker(helper, owner);
		ShipEntity target = AutopilotTargetGameTests.box(helper, TARGET, 3, null);
		cleanupAlways(helper, List.of(owner), drone.ship(), target);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone prêt"))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				drone.camera(helper).setScanCharge(2000.0);
				AutopilotGameTests.speed(helper, owner, drone.drone(), 1.0);
				// Première cible : un point fixe à côté du drone, hors du champ de la caméra (tournée vers le haut).
				Vec3 first = AutopilotGameTests.reference(drone.drone()).add(6.0, 0.0, 0.0);
				remote.setTargetLock(TargetLock.point(first, helper.getLevel().dimension(), helper.getLevel().getGameTime()));
				helper.assertTrue(remote.attack(new Agent.BlockAgent(drone.program(helper))), "attaque du point fixe");
				TargetLock held = remote.rawTargetLock();
				helper.assertTrue(remote.attacking() && held != null && held.kind() == TargetLock.Kind.POINT, "attaque le point : " + held);
				source(helper, drone.program(helper), """
					var cam = block("Cam")
					var rc = block("RC")
					echo(act(rc, "target_clear"), act(cam, "lock", 100), act(rc, "attack"))
					""");
				run(helper, drone.program(helper), "");
			})
			.thenWaitUntil(() -> waitRuns(helper, drone.program(helper), 1))
			.thenExecute(() -> {
				helper.assertValueEqual(drone.program(helper).output(), List.of("true true true"), "trois actions acceptées");
				RemoteControlBlockEntity remote = drone.remote(helper);
				TargetLock lock = remote.rawTargetLock();
				helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.SHIP && lock.ship().equals(Optional.of(target.getUUID())),
					"nouvelle cible : le vaisseau vu par la caméra (" + lock + ")");
				helper.assertTrue(remote.attacking() && drone.ship().control().autopilotEngaged(), "attaque engagée sur la nouvelle cible : "
					+ remote.autopilot());
				remote.stopAutopilot(AutopilotStop.MANUAL);
				AutopilotTargetGameTests.halt(helper, drone.drone());
			})
			.thenSucceed();
	}
}
