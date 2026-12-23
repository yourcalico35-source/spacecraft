package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.ThrusterDamageSettings;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.thrust.ThrusterFlame;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Harnais règle vraie (THRUSTER_DAMAGE_DESIGN §3.10, §8.2 critère 16 ; relecture des lots B, important 5) : des tests existants de vol,
 * de poussée, d'atterrissage pilote assis et d'amarrage rejoués tels quels, avec leurs assertions d'origine, règle de jeu
 * {@code spacecraft:thruster_damage} vraie. Le harnais de {@code SpaceCraftTestMod} la met à faux partout ailleurs ; ici, chaque test
 * délégué doit passer avec des flammes qui brûlent vraiment.
 * <ul>
 *   <li>{@code thruster_damage_harness} : gravité laissée (décollage, vol stationnaire et atterrissage sur trains, pilote assis ;
 *       atmosphériques retournés du lot D, plus une variante à l'ionique) ;</li>
 *   <li>{@code thruster_damage_harness_zero_g} : gravité des vaisseaux coupée, comme {@code ship_gravity_off} (poussée des propulseurs
 *       ionique, gros ionique et hydrogène, groupes amarrés qui volent, connecteur partagé avec une station ; herbe et pierre, husks
 *       devant des bancs, témoins positifs).</li>
 * </ul>
 * Chaque délégué relève les évaluations de flamme des vaisseaux passés dans sa zone et s'ils portent un propulseur à bouche de flamme
 * ({@link #watch}) ; un témoin par lot attend que chacun de ceux-là ait eu au moins une évaluation, et qu'il y en ait au moins un
 * par lot : sans quoi le harnais ne prouverait rien. Les groupes amarrés volent sans propulseur (vitesse et gyroscopes) : rejoués,
 * ils ne sont pas exigés.
 *
 * <p>Ce qui est dans la zone d'une flamme brûle, sol sous un vaisseau qui décolle ou atterrit compris (« comme SE », voulu par le
 * joueur). Le témoin vérifie donc que rien n'est touché <b>hors</b> des zones de flamme : chaque coup du lot est journalisé par le
 * service ({@code TestHooks#recordFlameHits}, {@link ThrusterFlames#drainHits}) et doit toucher le volume borné d'une bouche de flamme
 * active ({@link #inside}), sans la géométrie de production : un cylindre sur l'axe de la bouche, de {@code s0} (face avant) à
 * {@code s0 +} {@value #REACH_BEYOND} blocs (zone dangereuse plafonnée à 4 blocs au-delà de la face, D19), de rayon
 * {@value #RADIAL} bloc (distance euclidienne à l'axe ; le rayon de zone le plus large, celui du gros hydrogène, est de 0,88 bloc).
 * Seuls comptent les propulseurs qui ont poussé depuis {@link #ACTIVE_WINDOW} ticks (rattrapage et coups remis compris), à la pose
 * du tick ou du tick précédent. Chaque coup est classé au tick même où il est porté, juste après le service des flammes
 * ({@link FlameHitWitness}, dès le montage du lot) : les tests d'un lot ne démarrent pas au même tick (chunks de leur structure
 * chargés), et un délégué peut brûler puis retirer son vaisseau avant le premier tick du témoin. Contrôle négatif
 * ({@link #selfTest}) : des coups fabriqués derrière la bouche, à côté de l'axe ou au-delà de la portée doivent être refusés, sur
 * une flamme synthétique puis sur la première flamme réelle du lot. Ce qui brûle est journalisé par test délégué
 * ({@code [ThrusterDamage] harnais}). Témoins
 * positifs du lot gravité coupée ({@link #CONTROLS}) : deux tests de dégâts rejoués tels quels (même réglage que leur lot
 * {@code thruster_damage} : règle vraie, gravité coupée), qui brûlent dans leur zone ; le témoin exige qu'ils aient des coups, tous
 * dans une zone de flamme, sans quoi la vérification des zones ne prouverait rien.
 */
public class ThrusterHarnessGameTests {
	static final String HARNESS = "spacecraft-test:thruster_damage_harness";
	static final String HARNESS_ZERO_G = "spacecraft-test:thruster_damage_harness_zero_g";
	/** Évaluations de flamme vues par test délégué (plus grand total des vaisseaux passés dans sa zone). */
	static final Map<String, Long> EVALUATIONS = new ConcurrentHashMap<>();
	/** Tests délégués dont un vaisseau porte un propulseur à bouche de flamme : leurs flammes doivent avoir été évaluées. */
	static final Set<String> FLAMES = ConcurrentHashMap.newKeySet();
	/** Zone de chaque délégué (coups attribués au délégué dont la zone élargie les contient). */
	static final Map<String, AABB> BOUNDS = new ConcurrentHashMap<>();
	/** Tests délégués de chaque lot. */
	static final List<String> GRAVITY_TESTS = List.of("pilotTakesOffHoversAndLandsOnLandingGear", "hoverAgainstGravity",
		"ionPilotTakesOffHoversAndLands");
	static final List<String> ZERO_G_TESTS = List.of("ionThrustPushesOppositeTheNozzle", "largeIonPushesOppositeTheNozzle", "hydrogenFlankPortThrust",
		"dockedPairFliesRigidly", "pilotInChildFliesCluster", "sharedConveyorFromStation", "tallGrassBurnsAndTheStoneBehindIsHit",
		"huskBurnsAtEightTimesHeatPerSecond");
	/** Délégués qui doivent brûler dans leur zone (blocs du monde, entités) : témoins positifs de la vérification des zones. */
	static final List<String> CONTROLS = List.of("tallGrassBurnsAndTheStoneBehindIsHit", "huskBurnsAtEightTimesHeatPerSecond");
	/** Dernier tick de jeu où chaque délégué tournait encore (son relevé s'arrête avec lui). */
	static final Map<String, Long> LAST_TICK = new ConcurrentHashMap<>();
	/** Ticks laissés aux délégués pour monter leurs vaisseaux avant que le témoin ne conclue. */
	static final int SETTLE_TICKS = 60;
	/** Portée bornée d'une flamme au-delà de sa face avant (blocs) : 4 (D19) et une marge. */
	static final double REACH_BEYOND = 4.25;
	/** Distance euclidienne bornée d'un coup à l'axe de sa bouche (blocs) : rayon de zone le plus large (0,88) et une marge. */
	static final double RADIAL = 1.0;
	/** Jeu en deçà de la face avant (blocs) : les rayons partent de {@code s0 + 1e-4}. */
	static final double START_SLACK = 1.0e-3;
	/**
	 * Un propulseur compte s'il a poussé depuis ce nombre de ticks : une évaluation rattrape au plus
	 * {@link ThrusterDamageSettings#maxCatchUpTicks} ticks de flamme, et un coup de grille remis est rejoué jusqu'à
	 * {@link ThrusterDamageSettings#forgetTicks} ticks plus tard.
	 */
	static final int ACTIVE_WINDOW = ThrusterDamageSettings.maxCatchUpTicks + ThrusterDamageSettings.forgetTicks + 1;
	/** Distance (blocs) sous laquelle un coup touche le volume. */
	static final double CONTACT = 1.0e-4;

	/** Volume borné d'une bouche de flamme, en coordonnées monde : origine de la bouche, axe unitaire, profondeur {@code s0}. */
	record Flame(Vec3 origin, Vec3 axis, double start) {
	}

	/**
	 * Avant de déléguer : règle de jeu vraie, puis relevé à chaque tick des évaluations de flamme des vaisseaux passés dans la zone du
	 * test (un peu élargie : un vaisseau qui décolle en sort).
	 */
	static void watch(GameTestHelper helper, String name) {
		ServerLevel level = helper.getLevel();
		helper.assertTrue(ThrusterFlames.enabled(level), "règle de jeu spacecraft:thruster_damage vraie dans le lot du harnais");
		Set<ShipEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		EVALUATIONS.putIfAbsent(name, 0L);
		BOUNDS.put(name, helper.getBounds());
		LAST_TICK.put(name, level.getGameTime());
		helper.onEachTick(() -> {
			LAST_TICK.put(name, level.getGameTime());
			seen.addAll(ShipManager.get(level).intersecting(helper.getBounds().inflate(4.0)));
			long total = 0L;
			for (ShipEntity ship : seen) {
				total += ThrusterFlames.shipEvaluations(ship);
				if (!ship.isRemoved() && !FLAMES.contains(name)) {
					for (ThrusterBlockEntity thruster : ship.control().thrusters()) {
						if (!thruster.flameMouths().isEmpty()) {
							FLAMES.add(name);
							break;
						}
					}
				}
			}
			EVALUATIONS.merge(name, total, Math::max);
		});
	}

	/** Boîte monde d'un coup : bloc du monde, bloc d'un vaisseau (boîte de ses huit coins tournés), entité. */
	static AABB box(ThrusterFlames.Hit hit) {
		if (hit.entity() != null) {
			return hit.entity().getBoundingBox();
		}
		BlockPos pos = hit.pos();
		if (pos == null) {
			throw new IllegalStateException("coup sans position ni entité : " + hit);
		}
		ShipEntity ship = hit.ship();
		if (ship == null) {
			return new AABB(pos);
		}
		ShipTransform pose = ship.getTransform();
		Vector3d corner = new Vector3d();
		double minX = Double.POSITIVE_INFINITY;
		double minY = Double.POSITIVE_INFINITY;
		double minZ = Double.POSITIVE_INFINITY;
		double maxX = Double.NEGATIVE_INFINITY;
		double maxY = Double.NEGATIVE_INFINITY;
		double maxZ = Double.NEGATIVE_INFINITY;
		for (int i = 0; i < 8; i++) {
			pose.localToWorld(pos.getX() + (i & 1), pos.getY() + (i >> 1 & 1), pos.getZ() + (i >> 2 & 1), corner);
			minX = Math.min(minX, corner.x);
			minY = Math.min(minY, corner.y);
			minZ = Math.min(minZ, corner.z);
			maxX = Math.max(maxX, corner.x);
			maxY = Math.max(maxY, corner.y);
			maxZ = Math.max(maxZ, corner.z);
		}
		return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
	}

	/**
	 * Bouches de flamme des propulseurs actifs du niveau, à leur pose de ce tick ; {@code lastActive} retient le dernier tick où chaque
	 * propulseur poussait (non muet, intensité de sa famille dans sa direction de poussée &gt; 0) : seuls comptent ceux qui ont poussé
	 * depuis {@link #ACTIVE_WINDOW} ticks.
	 */
	static List<Flame> activeFlames(ServerLevel level, Map<ThrusterBlockEntity, Long> lastActive, long now) {
		List<Flame> flames = new ArrayList<>();
		Vector3d origin = new Vector3d();
		Vector3d axis = new Vector3d();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.isRemoved()) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			ShipThrust thrust = ship.control().thrustAt(now);
			for (ThrusterBlockEntity thruster : ship.control().thrusters()) {
				if (thrust != null && !ShipController.flameMuted(thruster)
					&& ThrusterFlame.intensity(thrust, thruster.thrusterType(), thruster.nozzle().getOpposite()) > 0.0) {
					lastActive.put(thruster, now);
				}
				Long last = lastActive.get(thruster);
				if (last == null || now - last > ACTIVE_WINDOW) {
					continue;
				}
				for (ThrusterBlockEntity.FlameMouth flame : thruster.flameMouths()) {
					var mouth = flame.mouth();
					pose.localToWorld(mouth.x(), mouth.y(), mouth.z(), origin);
					pose.localDirToWorld(axis.set(mouth.axis().getStepX(), mouth.axis().getStepY(), mouth.axis().getStepZ()), axis);
					axis.normalize();
					flames.add(new Flame(new Vec3(origin.x, origin.y, origin.z), new Vec3(axis.x, axis.y, axis.z), flame.start()));
				}
			}
		}
		return flames;
	}

	/** Le coup touche-t-il le volume borné d'une de ces flammes ? */
	static boolean insideAFlame(List<Flame> flames, AABB box) {
		for (Flame flame : flames) {
			if (inside(flame, box)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * La boîte touche-t-elle le cylindre de la flamme : position sur l'axe {@code t} dans [{@code s0 −} {@value #START_SLACK} ;
	 * {@code s0 +} {@value #REACH_BEYOND}], distance euclidienne à l'axe au plus {@value #RADIAL} ? Projections alternées sur les deux
	 * convexes (boîte, cylindre fini) : elles se rejoignent si les volumes se coupent, et s'arrêtent à leur distance sinon.
	 */
	static boolean inside(Flame flame, AABB box) {
		double low = flame.start() - START_SLACK;
		double high = flame.start() + REACH_BEYOND;
		Vec3 x = box.getCenter();
		for (int i = 0; i < 256; i++) {
			Vec3 relative = x.subtract(flame.origin());
			double t = relative.dot(flame.axis());
			Vec3 radial = relative.subtract(flame.axis().scale(t));
			double r = radial.length();
			Vec3 y = flame.origin().add(flame.axis().scale(Math.clamp(t, low, high))).add(r > RADIAL ? radial.scale(RADIAL / r) : radial);
			Vec3 next = new Vec3(Math.clamp(y.x, box.minX, box.maxX), Math.clamp(y.y, box.minY, box.maxY), Math.clamp(y.z, box.minZ, box.maxZ));
			if (next.distanceTo(y) < CONTACT) {
				return true;
			}
			if (next.distanceTo(x) < 1.0e-9) {
				return false;
			}
			x = next;
		}
		return false;
	}

	/**
	 * Contrôle négatif du volume : sur {@code flame}, un bloc du monde fabriqué sur l'axe, un bloc après la face, doit être accepté ;
	 * derrière la bouche (flamme inversée), à 3 blocs de l'axe ou au-delà de la portée, refusé. Passe aussi par {@link #box} (coup
	 * du monde fabriqué).
	 */
	static void selfTest(GameTestHelper helper, ServerLevel level, Flame flame, String what) {
		record Probe(String name, double along, double aside, boolean expected) {
		}
		Vec3 aside = flame.axis().cross(Math.abs(flame.axis().y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0)).normalize();
		for (Probe probe : List.of(new Probe("sur l'axe, après la face", flame.start() + 1.0, 0.0, true),
			new Probe("derrière la bouche (flamme inversée)", -2.0, 0.0, false), new Probe("à côté de l'axe", flame.start() + 1.0, 3.0, false),
			new Probe("au-delà de la portée", flame.start() + REACH_BEYOND + 2.0, 0.0, false))) {
			Vec3 at = flame.origin().add(flame.axis().scale(probe.along())).add(aside.scale(probe.aside()));
			ThrusterFlames.Hit hit = new ThrusterFlames.Hit(level, null, BlockPos.containing(at), null, "minecraft:stone", level.getGameTime());
			helper.assertTrue(inside(flame, box(hit)) == probe.expected(), "contrôle du volume (" + what + ") : coup fabriqué " + probe.name() + " "
				+ (probe.expected() ? "refusé" : "accepté") + " à " + at);
		}
	}

	/** Délégué dont la zone est la plus proche du point (à moins de 8 blocs), ou « ? ». */
	static String delegateAt(List<String> tests, Vec3 at) {
		String nearest = "?";
		double best = 8.0 * 8.0;
		for (String name : tests) {
			AABB bounds = BOUNDS.get(name);
			if (bounds == null) {
				continue;
			}
			double dx = Math.max(0.0, Math.max(bounds.minX - at.x, at.x - bounds.maxX));
			double dy = Math.max(0.0, Math.max(bounds.minY - at.y, at.y - bounds.maxY));
			double dz = Math.max(0.0, Math.max(bounds.minZ - at.z, at.z - bounds.maxZ));
			double distance = dx * dx + dy * dy + dz * dz;
			if (distance < best) {
				best = distance;
				nearest = name;
			}
		}
		return nearest;
	}

	/**
	 * Témoin : laisse les délégués monter leurs vaisseaux, attend que chaque délégué à bouche de flamme ait eu des flammes évaluées (au
	 * moins un par lot) et que tous les délégués soient finis ; à chaque tick, relève les coups de flamme classés au tick où ils ont été
	 * portés ({@link FlameHitWitness} : dans une zone de flamme active, {@link #insideAFlame}, pose du tick ou du précédent), refuse ceux
	 * qui tombent hors des zones et les attribue à leur délégué ; contrôle le volume sur des coups fabriqués ({@link #selfTest}) ; exige
	 * des coups des témoins positifs du lot ({@link #CONTROLS}) ; puis journalise ce qui a brûlé.
	 */
	private static void witness(GameTestHelper helper, String batch, List<String> tests) {
		ServerLevel level = helper.getLevel();
		List<String> outside = new ArrayList<>();
		Map<String, Map<String, Integer>> burned = new TreeMap<>();
		// Contrôle négatif sur deux flammes synthétiques (axe aligné, axe en diagonale), avant tout coup.
		Vec3 base = helper.absoluteVec(new Vec3(0.5, 2.5, 0.5));
		selfTest(helper, level, new Flame(base, new Vec3(0.0, 0.0, 1.0), 0.5), "synthétique, axe aligné");
		selfTest(helper, level, new Flame(base, new Vec3(1.0, 1.0, 1.0).normalize(), 0.25), "synthétique, axe en diagonale");
		// Coups classés au tick même où ils sont portés (FlameHitWitness), depuis le montage du lot : ceux d'avant le premier tick du
		// témoin compris.
		Runnable collect = () -> {
			for (FlameHitWitness.Classified classified : FlameHitWitness.drain()) {
				ThrusterFlames.Hit hit = classified.hit();
				if (hit.level() != level) {
					continue;
				}
				AABB box = classified.box();
				String owner = delegateAt(tests, box.getCenter());
				burned.computeIfAbsent(owner, key -> new TreeMap<>()).merge(hit.what() + (hit.entity() != null ? " (entité)" : hit.ship() != null
					? " (à bord)" : ""), 1, Integer::sum);
				if (!classified.inside() && outside.size() < 20) {
					outside.add(String.format(Locale.ROOT, "%s à (%.2f, %.2f, %.2f) au tick %d, test %s", hit.what(), box.getCenter().x, box.getCenter().y,
						box.getCenter().z, hit.tick(), owner));
				}
			}
		};
		helper.onEachTick(collect);
		helper.startSequence()
			.thenIdle(SETTLE_TICKS)
			.thenWaitUntil(() -> {
				int live = 0;
				for (String name : tests) {
					helper.assertTrue(EVALUATIONS.containsKey(name), "délégué " + name + " pas encore lancé");
					if (FLAMES.contains(name)) {
						live++;
						helper.assertTrue(EVALUATIONS.get(name) > 0L, "aucune évaluation de flamme pour " + name + " (règle vraie) : " + EVALUATIONS);
					}
				}
				helper.assertTrue(live > 0, "aucun délégué à bouche de flamme dans le lot " + batch);
				helper.assertTrue(FlameHitWitness.firstRealFlame() != null, "aucune flamme active vue pour le contrôle du volume dans le lot " + batch);
				long now = level.getGameTime();
				for (String name : tests) {
					helper.assertTrue(now - LAST_TICK.get(name) > 2L, "délégué " + name + " pas encore fini");
				}
			})
			.thenExecute(() -> {
				collect.run();
				selfTest(helper, level, FlameHitWitness.firstRealFlame(), "première flamme réelle du lot");
				List<String> inert = tests.stream().filter(name -> !FLAMES.contains(name)).toList();
				Map<String, Long> evaluations = new TreeMap<>();
				for (String name : tests) {
					evaluations.put(name, EVALUATIONS.get(name));
				}
				SpaceCraft.LOGGER.info("[ThrusterDamage] harnais {} : évaluations de flamme par test {} ; sans propulseur à bouche de flamme : {} ; "
					+ "coups des flammes par test {} ; hors des zones de flamme : {}", batch, evaluations, inert, burned, outside);
				helper.assertTrue(outside.isEmpty(), "coups hors des zones de flamme pendant le lot " + batch + " : " + outside);
				for (String control : CONTROLS) {
					if (tests.contains(control)) {
						helper.assertTrue(burned.containsKey(control), "témoin positif " + control + " sans coup de flamme : " + burned);
					}
				}
			})
			.thenSucceed();
	}

	// --- Gravité laissée -------------------------------------------------------------------------------------------------------

	@GameTest(environment = HARNESS, maxTicks = 460)
	public void harnessFlightsAreEvaluated(GameTestHelper helper) {
		witness(helper, "gravité", GRAVITY_TESTS);
	}

	/** {@link ShipPilotGameTests#pilotTakesOffHoversAndLandsOnLandingGear} : décollage, vol stationnaire, atterrissage, pilote assis. */
	@GameTest(environment = HARNESS, skyAccess = true, maxTicks = 400)
	public void pilotTakesOffHoversAndLandsOnLandingGear(GameTestHelper helper) {
		watch(helper, "pilotTakesOffHoversAndLandsOnLandingGear");
		new ShipPilotGameTests().pilotTakesOffHoversAndLandsOnLandingGear(helper);
	}

	/** {@link ShipPilotGameTests#hoverAgainstGravity}. */
	@GameTest(environment = HARNESS, maxTicks = 100)
	public void hoverAgainstGravity(GameTestHelper helper) {
		watch(helper, "hoverAgainstGravity");
		new ShipPilotGameTests().hoverAgainstGravity(helper);
	}

	/**
	 * Atterrissage pilote assis, flammes vivantes : {@link ShipPilotGameTests#pilotTakesOffHoversAndLandsOnLandingGear} avec un petit
	 * ionique à la place de l'atmosphérique (même montage, même suite : garé, pilote assis, décollage, vol stationnaire, chute sans
	 * amortisseurs, regaré). Attendu en plus : flammes évaluées, pilote assis intact (transporté, jamais brûlé), les 4 trains à bord. La
	 * dalle sous la tuyère n'est pas exigée intacte : brûler le sol dans la zone est le jeu voulu ; le témoin ne refuse que les coups hors
	 * des zones. En fait, au niveau de la mer, l'ionique pousse à 30 % et sa zone dangereuse (0,92 bloc au-delà de la face) s'arrête
	 * avant la dalle, à un bloc sous la tuyère garée : rien ne brûle.
	 */
	@SuppressWarnings("removal")
	@GameTest(environment = HARNESS, skyAccess = true, maxTicks = 400)
	public void ionPilotTakesOffHoversAndLands(GameTestHelper helper) {
		watch(helper, "ionPilotTakesOffHoversAndLands");
		helper.assertTrue(ShipSettings.gravityEnabled, "précondition : gravité des vaisseaux activée");
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (int[] corner : new int[][] {{2, 2}, {4, 2}, {2, 4}, {4, 4}}) {
			helper.setBlock(new BlockPos(corner[0], 1, corner[1]), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		}
		// Petit ionique debout à côté du poste, tuyère vers le bas : sa face dans la dalle du vaisseau (2, 2, 3), dos au niveau du poste.
		BlockPos hover = new BlockPos(2, 2, 3);
		for (BlockPos pos : BlockPos.betweenClosed(2, 2, 2, 4, 2, 4)) {
			if (!pos.equals(hover)) {
				helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		BlockPos main = FootprintThrusters.mainAgainst(ModBlocks.ION_THRUSTER, hover.above(FootprintThrusters.length(ModBlocks.ION_THRUSTER) - 1),
			Direction.DOWN);
		helper.setBlock(main, FootprintThrusters.state(ModBlocks.ION_THRUSTER, Direction.DOWN));
		helper.assertTrue(FootprintThrusters.cells(ModBlocks.ION_THRUSTER, main, Direction.DOWN).contains(hover), "ionique jusqu'à la dalle du vaisseau : "
			+ FootprintThrusters.cells(ModBlocks.ION_THRUSTER, main, Direction.DOWN));
		BlockPos cockpit = new BlockPos(3, 3, 3);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		helper.setBlock(cockpit.east(), ModBlocks.BATTERY);
		helper.getBlockEntity(cockpit.east(), BatteryBlockEntity.class).setStored(1.0);
		// Gyroscope sur le toit de la verrière (derrière le siège, c'est la masse arrière du poste de 6 cases).
		helper.setBlock(cockpit.above(2), ModBlocks.GYROSCOPE);
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		BlockPos cockpitLocal = cockpit.subtract(new BlockPos(2, 1, 2));
		helper.assertTrue(ship.seats().isCockpit(cockpitLocal), "poste de pilotage reconnu à bord");
		helper.assertTrue(ship.getCollisionBody().hull().gearCount() == 4, "4 trains d'atterrissage attendus à bord");
		ServerPlayer pilot = helper.makeMockServerPlayerInLevel();
		PilotInput[] input = {null};
		double[] heights = new double[2];
		helper.onEachTick(() -> {
			if (input[0] != null && !ship.isRemoved()) {
				ship.applyPilotInput(input[0], false);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.isParked(), "posé sur ses trains, il doit se garer (état " + ship.getMotionState() + ")");
				heights[0] = ship.getTransform().position().y();
			})
			.thenExecute(() -> {
				helper.assertTrue(ship.trySeat(pilot, cockpitLocal) == InteractionResult.SUCCESS, "le pilote doit pouvoir s'asseoir");
				// Plein « monter » : l'ionique ne donne que 30 % au niveau de la mer.
				input[0] = new PilotInput(0, 1.0F, 0, 0, 0, 0);
			})
			.thenWaitUntil(() -> helper.assertTrue(!ship.isParked() && ship.getTransform().position().y() > heights[0] + 1.0, String.format(Locale.ROOT,
				"le vaisseau doit décoller : %.3f (garé à %.3f), %.0f kg, poussée %s", ship.getTransform().position().y(), heights[0], ship.getMass(),
				ship.control().thrustAt(helper.getLevel().getGameTime()))))
			.thenExecute(() -> input[0] = PilotInput.ZERO)
			.thenWaitUntil(() -> {
				helper.assertTrue(ship.getVelocity().length() < 0.01, "entrée nulle : les amortisseurs arrêtent le vaisseau, v = " + ship.getVelocity());
				heights[1] = ship.getTransform().position().y();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(Math.abs(ship.getTransform().position().y() - heights[1]) < 0.05, "vol stationnaire stable");
				helper.assertTrue(ship.control().lastThrottle() > 0.01, "l'ionique porte le poids");
				// Coupure des amortisseurs (bascule), entrée toujours nulle.
				ship.applyPilotInput(PilotInput.ZERO, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(ship.isParked(), "reposé sur ses trains, il doit se regarer (état " + ship.getMotionState() + ")"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(EVALUATIONS.getOrDefault("ionPilotTakesOffHoversAndLands", 0L) > 0L, "flammes de l'ionique évaluées");
					helper.assertTrue(pilot.getVehicle() == ship, "le pilote est resté assis");
					helper.assertTrue(pilot.getHealth() >= pilot.getMaxHealth(), "pilote assis intact : " + pilot.getHealth());
					helper.assertTrue(ship.getCollisionBody().hull().gearCount() == 4, "4 trains d'atterrissage toujours à bord");
				} finally {
					input[0] = null;
					helper.getLevel().getServer().getPlayerList().remove(pilot);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Gravité coupée --------------------------------------------------------------------------------------------------------

	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 320)
	public void harnessZeroGravityFlightsAreEvaluated(GameTestHelper helper) {
		witness(helper, "gravité coupée", ZERO_G_TESTS);
	}

	/** {@link IonThrusterGameTests#thrustPushesOppositeTheNozzleWithoutTorque}. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 60)
	public void ionThrustPushesOppositeTheNozzle(GameTestHelper helper) {
		watch(helper, "ionThrustPushesOppositeTheNozzle");
		new IonThrusterGameTests().thrustPushesOppositeTheNozzleWithoutTorque(helper);
	}

	/** {@link LargeThrusterGameTests#largeIonPushesOppositeTheNozzle}. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 40)
	public void largeIonPushesOppositeTheNozzle(GameTestHelper helper) {
		watch(helper, "largeIonPushesOppositeTheNozzle");
		new LargeThrusterGameTests().largeIonPushesOppositeTheNozzle(helper);
	}

	/** {@link HydrogenThrusterGameTests#thrustFromAFlankPortPushesOppositeTheNozzleWithoutTorque}. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 60)
	public void hydrogenFlankPortThrust(GameTestHelper helper) {
		watch(helper, "hydrogenFlankPortThrust");
		new HydrogenThrusterGameTests().thrustFromAFlankPortPushesOppositeTheNozzleWithoutTorque(helper);
	}

	/** {@link DockingClusterGameTests#dockedPairFliesRigidly} : paire amarrée qui vole d'un bloc. */
	@GameTest(environment = HARNESS_ZERO_G, skyAccess = true, maxTicks = 260)
	public void dockedPairFliesRigidly(GameTestHelper helper) {
		watch(helper, "dockedPairFliesRigidly");
		new DockingClusterGameTests().dockedPairFliesRigidly(helper);
	}

	/** {@link DockingClusterGameTests#pilotInChildFliesCluster} : pilote assis dans le vaisseau amarré, le groupe vole. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 260)
	public void pilotInChildFliesCluster(GameTestHelper helper) {
		watch(helper, "pilotInChildFliesCluster");
		new DockingClusterGameTests().pilotInChildFliesCluster(helper);
	}

	/** {@link DockingGameTests#sharedConveyorFromStation} : amarrage à une station (sans vol). */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 120)
	public void sharedConveyorFromStation(GameTestHelper helper) {
		watch(helper, "sharedConveyorFromStation");
		new DockingGameTests().sharedConveyorFromStation(helper);
	}

	/** Témoin positif (blocs du monde) : {@link ThrusterDamageGameTests#tallGrassBurnsAndTheStoneBehindIsHit}. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 80)
	public void tallGrassBurnsAndTheStoneBehindIsHit(GameTestHelper helper) {
		watch(helper, "tallGrassBurnsAndTheStoneBehindIsHit");
		new ThrusterDamageGameTests().tallGrassBurnsAndTheStoneBehindIsHit(helper);
	}

	/** Témoin positif (entités) : {@link ThrusterEntityDamageGameTests#huskBurnsAtEightTimesHeatPerSecond}. */
	@GameTest(environment = HARNESS_ZERO_G, maxTicks = 140)
	public void huskBurnsAtEightTimesHeatPerSecond(GameTestHelper helper) {
		watch(helper, "huskBurnsAtEightTimesHeatPerSecond");
		new ThrusterEntityDamageGameTests().huskBurnsAtEightTimesHeatPerSecond(helper);
	}
}
