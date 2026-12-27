package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.BlockConfigService.Outcome;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.autopilot.AutopilotController;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.AutopilotPlan;
import com.spacecraft.remote.autopilot.AutopilotStop;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Mode cible du pilote automatique et chaîne du missile (REMOTE_CONTROL_DESIGN, lot 7). Lot {@code autopilot_target} : règles des
 * volatils vraies, tir ami coupé, gravité des vaisseaux coupée. Chaque vol reste dans les chunks forcés de son test (revue du lot 6,
 * I-3) : dans la zone de 48 × 24 × 8 de {@link AutopilotSafetyGameTests#EAST_RUN}, qui contient toute la course vers l'est, dans
 * celle de 32 × 10 × 32 de {@link #CROSSING_RUN} pour l'interception (garde : un drone qui en sortirait est arrêté et le test
 * échoue), ou à la verticale de la zone (colonne de chunks du test). Les
 * vaisseaux, les murs et les réglages sont rendus par un nettoyage qui s'exécute toujours ({@link TestCleanups#always}).
 */
public class AutopilotTargetGameTests {
	static final String TARGET = "spacecraft-test:autopilot_target";
	/** Comme {@link #TARGET}, pour le seul test qui coupe les armes du serveur en cours de route. */
	static final String TARGET_UNARMED = "spacecraft-test:autopilot_target_unarmed";
	static final String EAST_RUN = AutopilotSafetyGameTests.EAST_RUN;
	static final BlockPos ORIGIN = AutopilotGameTests.ORIGIN;
	/**
	 * Zone de 32 × 10 × 32 ({@code data/spacecraft-test/gametest/structure/empty_32x10x32.snbt}) de l'interception : la cible y
	 * traverse à l'horizontale, sous le plafond de barrières (une cible qui monterait dans la zone de {@link #EAST_RUN}, haute de 24
	 * blocs, s'y cognerait en une demi-seconde).
	 */
	static final String CROSSING_RUN = "spacecraft-test:empty_32x10x32";
	static final int CROSSING_SIZE = 32;
	/** Drone et cible de l'interception (relatifs) : face à face sur l'axe est-ouest, au bord nord de la zone. */
	static final BlockPos CROSSING_DRONE = new BlockPos(2, 3, 2);
	static final BlockPos CROSSING_TARGET = new BlockPos(27, 3, 2);
	/** Vitesse de la cible mobile, en travers de la ligne de visée (m/s). */
	static final double CROSSING_SPEED = 20.0;
	/** Plafond de vitesse du drone qui intercepte (m/s) et délai maximal de l'impact (ticks : 15 s). */
	static final double INTERCEPT_CAP = 100.0;
	static final int INTERCEPT_TICKS = 15 * 20;
	/** Écart de vitesse de la cible (m/s) qui signe un choc. */
	static final double HIT_DELTA_V = 1.0;
	/** Tick après l'engagement où l'anticipation est mesurée (revue du lot 7, I-e). */
	static final int LEAD_TICK = 6;
	/** Avance minimale de la direction du drone sur la ligne de visée, dans le sens de la cible (écart des cosinus). */
	static final double LEAD_MARGIN = 0.1;
	/**
	 * Écart toléré entre le centre de la cible à l'impact et le point d'interception prédit au premier vol (m). Mesuré : 2,92 m, à
	 * chaque lancement (vol déterministe), pour 18 m parcourus par la cible entre l'engagement et l'impact.
	 */
	static final double PREDICTION_TOLERANCE = 3.0;
	/** Écart toléré entre le réservoir, au tick de sa destruction, et le centre de l'explosion (m), comme au lot 0. */
	static final double NOSE_TOLERANCE = DroneMissileGameTests.NOSE_TOLERANCE;
	/** Nom d'un vaisseau d'un autre équipage, qui ne doit apparaître dans aucun message ni à l'écran. */
	static final String SECRET = "Hangar-Secret";

	// --- Aides -----------------------------------------------------------------------------------------

	/** Vaisseau d'armure légère de {@code size}³ blocs en {@code origin} (relatif), à un autre propriétaire (inconnu de l'équipage). */
	static ShipEntity box(GameTestHelper helper, BlockPos origin, int size, @Nullable UUID owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ship.setOwner(owner != null ? owner : UUID.randomUUID(), owner != null ? null : "drone-target");
		ship.setCustomName(Component.literal(SECRET));
		return ship;
	}

	static TargetLock shipLock(GameTestHelper helper, ShipEntity ship) {
		return TargetLock.ship(ship.getUUID(), ship.getWorldBounds().getCenter(), helper.getLevel().dimension(), helper.getLevel().getGameTime());
	}

	static Outcome attack(Probe player, RemoteControlBlockEntity remote, boolean attack) {
		return AutopilotGameTests.set(player, remote, RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(attack));
	}

	/** Distance entre deux boîtes (m ; 0 si elles se touchent ou se recouvrent) : le plus grand écart des trois axes. */
	static double gap(AABB a, AABB b) {
		double x = Math.max(a.minX - b.maxX, b.minX - a.maxX);
		double y = Math.max(a.minY - b.maxY, b.minY - a.maxY);
		double z = Math.max(a.minZ - b.maxZ, b.minZ - a.maxZ);
		return Math.max(0.0, Math.max(x, Math.max(y, z)));
	}

	/** Le drone sort-il de l'emprise horizontale de la zone {@code width} × {@code depth} (marge d'un demi-bloc) ? */
	static boolean outside(GameTestHelper helper, ShipEntity ship, int width, int depth) {
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		AABB bounds = ship.getWorldBounds();
		return bounds.minX < corner.getX() + 0.5 || bounds.maxX > corner.getX() + width - 0.5 || bounds.minZ < corner.getZ() + 0.5
			|| bounds.maxZ > corner.getZ() + depth - 0.5;
	}

	/**
	 * Le drone sort-il de la zone {@code width} × {@code height} × {@code depth} (marge d'un demi-bloc ; revue du lot 7 : garde
	 * verticale de {@link #ramsFixedPoint}) ?
	 */
	static boolean outside(GameTestHelper helper, ShipEntity ship, int width, int height, int depth) {
		BlockPos corner = helper.absolutePos(BlockPos.ZERO);
		AABB bounds = ship.getWorldBounds();
		return outside(helper, ship, width, depth) || bounds.minY < corner.getY() + 0.5 || bounds.maxY > corner.getY() + height - 0.5;
	}

	/**
	 * Arrête un drone (vitesse nulle, pilote automatique coupé) ; vrai s'il volait encore. Garde des vols : le test qui l'appelle parce
	 * que le drone sort de sa zone note la sortie et échoue ensuite explicitement (« sorti de la colonne », revue du lot 7).
	 */
	static boolean halt(GameTestHelper helper, Drone drone) {
		boolean flying = AutopilotGameTests.data(helper, drone).engaged();
		drone.remote(helper).stopAutopilot(AutopilotStop.MANUAL);
		drone.ship().stopMotion();
		return flying;
	}

	/** Retire les vaisseaux au démontage du test, réussi ou non (tickets des vaisseaux rendus avec eux). */
	static void discardAlways(GameTestHelper helper, ShipEntity... ships) {
		TestCleanups.always(helper, () -> {
			for (ShipEntity ship : ships) {
				if (!ship.isRemoved()) {
					ship.discard();
				}
			}
		});
	}

	/** Le nom d'autrui n'apparaît dans aucun message reçu par le joueur (arguments des messages traduits compris). */
	static void assertNoForeignName(GameTestHelper helper, Probe player, String what) {
		for (Component message : player.messages) {
			helper.assertTrue(!mentions(message, SECRET), what + " : nom d'un vaisseau d'autrui montré dans « " + message + " »");
		}
	}

	private static boolean mentions(Object part, String name) {
		if (part instanceof Component component) {
			if (component.getContents() instanceof TranslatableContents contents) {
				for (Object arg : contents.getArgs()) {
					if (mentions(arg, name)) {
						return true;
					}
				}
			} else if (component.getContents().toString().contains(name)) {
				return true;
			}
			for (Component sibling : component.getSiblings()) {
				if (mentions(sibling, name)) {
					return true;
				}
			}
			return false;
		}
		return part != null && part.toString().contains(name);
	}

	// --- Interception -------------------------------------------------------------------------------------

	/**
	 * Cible mobile : un vaisseau de 3 × 3 × 3 à 22 m à l'est du drone file à {@value #CROSSING_SPEED} m/s vers le sud, en travers de la
	 * ligne de visée (vitesse remise à chaque tick : cible pilotée, que la traînée de l'air ne ralentit pas). Drone (croix de
	 * {@link RemoteControlGameTests#cross}) plafonné à {@value #INTERCEPT_CAP} m/s, attaque engagée à l'écran : il vise le point
	 * d'interception et percute la cible en {@value #INTERCEPT_TICKS} ticks au plus, sans dépasser son plafond, sans freiner, sans jamais
	 * « arriver ». Zone de {@link #CROSSING_RUN} : la cible la traverse avant le mur sud (arrêtée à 3 m de lui), le drone y reste.
	 * Anticipation prouvée (revue du lot 7, I-e) : au départ ({@value #LEAD_TICK} ticks après l'engagement), la vitesse du drone a une
	 * composante dans le sens de la cible plus forte que la ligne de visée (il vise devant elle, pas sur elle) ; et l'impact a lieu à
	 * moins de {@value #PREDICTION_TOLERANCE} m du point d'interception prédit au premier vol (chemin de la cible jusqu'à l'impact au
	 * journal).
	 */
	@GameTest(environment = TARGET, structure = CROSSING_RUN, maxTicks = 500)
	public void interceptsMovingTarget(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "intercept");
		Drone drone = AutopilotGameTests.cross(helper, CROSSING_DRONE, player);
		ShipEntity target = box(helper, CROSSING_TARGET, 3, null);
		discardAlways(helper, drone.ship(), target);
		Vec3 crossing = new Vec3(0.0, 0.0, CROSSING_SPEED);
		double southStop = helper.absolutePos(BlockPos.ZERO).getZ() + CROSSING_SIZE - 3.0;
		boolean[] crossed = {false};
		long[] engagedAt = {-1L};
		int[] hitTick = {-1};
		double[] fastest = {0.0};
		double[] lastSpeed = {0.0};
		double[] hitSpeed = {0.0};
		double[] closest = {Double.POSITIVE_INFINITY};
		boolean[] escaped = {false};
		boolean[] arrived = {false};
		boolean[] engagedAtHit = {false};
		String[] released = {null};
		boolean[] crossedAtHit = {false};
		Vector3d[] predicted = {null};
		double[] lead = {Double.NaN};
		Vec3[] impact = {null};
		Vec3[] start = {null};
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				AutopilotGameTests.speed(helper, player, drone, INTERCEPT_CAP);
				helper.assertTrue(AutopilotGameTests.data(helper, drone).speed() == INTERCEPT_CAP, "plafond de " + INTERCEPT_CAP + " m/s");
				remote.setTargetLock(shipLock(helper, target));
				target.setVelocity(new Vector3d(crossing.x, crossing.y, crossing.z));
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "attaque engagée à l'écran");
				helper.assertTrue(remote.attacking() && AutopilotGameTests.data(helper, drone).mode() == AutopilotMode.TARGET, "mode cible engagé");
				engagedAt[0] = helper.getLevel().getGameTime();
				start[0] = target.getWorldBounds().getCenter();
				helper.onEachTick(() -> {
					if (hitTick[0] >= 0 || drone.ship().isRemoved()) {
						return;
					}
					AutopilotData data = AutopilotGameTests.data(helper, drone);
					arrived[0] |= data.stop().orElse(null) == AutopilotStop.ARRIVED;
					if (!data.engaged() && released[0] == null) {
						released[0] = "coupé au tick " + (helper.getLevel().getGameTime() - engagedAt[0]) + " : " + data.stop().orElse(null)
							+ String.format(Locale.ROOT, ", %.1f m/s", drone.ship().getVelocity().length());
					}
					var control = drone.ship().control();
					if (predicted[0] == null && control.autopilotAimTick() >= engagedAt[0]) {
						// Point d'interception prédit au premier vol, drone encore immobile.
						predicted[0] = new Vector3d(control.autopilotAim());
					}
					long sinceEngaged = helper.getLevel().getGameTime() - engagedAt[0];
					if (sinceEngaged == LEAD_TICK) {
						Vector3d velocity = new Vector3d(drone.ship().getVelocity());
						Vec3 sight = target.getWorldBounds().getCenter().subtract(AutopilotGameTests.reference(drone));
						lead[0] = velocity.lengthSquared() > 1.0e-6 ? velocity.normalize().dot(0.0, 0.0, 1.0) - sight.normalize().z : Double.NaN;
					}
					double gap = gap(drone.ship().getWorldBounds(), target.getWorldBounds());
					closest[0] = Math.min(closest[0], gap);
					Vector3d velocity = new Vector3d(target.getVelocity());
					// Choc : contact des boîtes, ou vitesse de la cible changée par le drone tout contre elle (la traînée de l'air, elle, ne la
					// change que de quelques centièmes par tick : la cible est remise à sa vitesse à chaque tick, plus bas).
					boolean struck = target.isRemoved() || drone.ship().getWorldBounds().inflate(0.25).intersects(target.getWorldBounds())
						|| gap < 1.0 && velocity.distance(crossing.x, crossing.y, crossing.z) > HIT_DELTA_V;
					if (struck) {
						// Vitesse du tick d'avant : le choc a pu la changer à ce tick.
						hitTick[0] = (int) (helper.getLevel().getGameTime() - engagedAt[0]);
						hitSpeed[0] = lastSpeed[0];
						impact[0] = target.isRemoved() ? null : target.getWorldBounds().getCenter();
						engagedAtHit[0] = data.engaged();
						crossedAtHit[0] = crossed[0];
						return;
					}
					lastSpeed[0] = drone.ship().getVelocity().length();
					fastest[0] = Math.max(fastest[0], lastSpeed[0]);
					if (outside(helper, drone.ship(), CROSSING_SIZE, CROSSING_SIZE)) {
						escaped[0] = true;
						halt(helper, drone);
					}
					if (crossed[0] || target.getWorldBounds().maxZ > southStop) {
						// Au bout de la zone : la cible s'arrête avant le mur (le test vérifie ensuite que l'impact a eu lieu en route).
						if (!crossed[0]) {
							target.stopMotion();
						}
						crossed[0] = true;
					} else {
						// Cible pilotée : elle garde sa vitesse en travers (la traînée de l'air la ralentirait).
						target.setVelocity(new Vector3d(crossing.x, crossing.y, crossing.z));
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(hitTick[0] >= 0 || escaped[0] || helper.getLevel().getGameTime() - engagedAt[0]
				> INTERCEPT_TICKS, String.format(Locale.ROOT, "en route : écart %.2f m, v = %.1f m/s", closest[0], drone.ship().getVelocity().length())))
			.thenExecute(() -> {
				try {
					double miss = predicted[0] == null || impact[0] == null ? Double.NaN : predicted[0].distance(impact[0].x, impact[0].y, impact[0].z);
					double travel = impact[0] == null ? Double.NaN : impact[0].distanceTo(start[0]);
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Autopilot] interception : impact au tick %d (%.2f s), %.1f m/s à l'impact, "
						+ "%.1f m/s au plus, écart minimal %.2f m ; avance sur la ligne de visée %.3f au tick %d, impact à %.2f m du point prédit "
						+ "pour %.2f m parcourus par la cible (%.3f)", hitTick[0], hitTick[0] / 20.0, hitSpeed[0], fastest[0], closest[0], lead[0],
						LEAD_TICK, miss, travel, miss / travel));
					helper.assertTrue(!escaped[0], "le drone est sorti de la zone du test sans toucher la cible");
					helper.assertTrue(hitTick[0] < 0 || !crossedAtHit[0], "impact sur la cible en mouvement, pas une fois arrêtée au bout de la zone");
					helper.assertTrue(hitTick[0] >= 0 && hitTick[0] <= INTERCEPT_TICKS, "impact en " + INTERCEPT_TICKS + " ticks au plus : " + hitTick[0]
						+ String.format(Locale.ROOT, " (écart minimal %.2f m)", closest[0]));
					helper.assertTrue(engagedAtHit[0], "toujours en mode cible à l'impact (" + released[0] + ")");
					helper.assertTrue(!arrived[0], "jamais « arrivé » en mode cible");
					helper.assertTrue(lead[0] > LEAD_MARGIN, String.format(Locale.ROOT, "anticipation : la vitesse du drone devance la ligne de visée "
						+ "dans le sens de la cible (%.3f, au moins %.2f)", lead[0], LEAD_MARGIN));
					helper.assertTrue(miss <= PREDICTION_TOLERANCE, String.format(Locale.ROOT, "impact à %.2f m du point d'interception prédit au "
						+ "premier vol (au plus %.1f m) : prédit %s, cible à l'impact %s", miss, PREDICTION_TOLERANCE, predicted[0], impact[0]));
					helper.assertTrue(fastest[0] <= INTERCEPT_CAP + 0.5, String.format(Locale.ROOT, "plafond tenu : %.2f m/s", fastest[0]));
					helper.assertTrue(hitSpeed[0] >= 0.9 * fastest[0] && hitSpeed[0] > CROSSING_SPEED, String.format(Locale.ROOT,
						"éperon : aucun freinage avant le choc (%.2f m/s à l'impact, %.2f m/s au plus)", hitSpeed[0], fastest[0]));
					if (!drone.ship().isRemoved()) {
						halt(helper, drone);
					}
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), target);
				}
			})
			.thenSucceed();
	}

	/**
	 * Point fixe : le point visé sur la face d'un mur de station (armure lourde du monde), à 38 m à l'est. Attaque engagée par un bloc
	 * automatique ({@link Agent.BlockAgent} : la commande elle-même, pour le propriétaire de sa grille) ; le drone fonce à sa vitesse
	 * maximale (20 m/s) sans freiner et percute le mur, toujours engagé après le choc (aucune arrivée en mode cible).
	 */
	@GameTest(environment = TARGET, structure = EAST_RUN, maxTicks = 400)
	public void ramsFixedPoint(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "ram");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ServerLevel level = helper.getLevel();
		int wallX = 42;
		List<BlockPos> wall = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(wallX, 9, 0), new BlockPos(wallX + 1, 19, 7))) {
			helper.setBlock(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK);
			wall.add(helper.absolutePos(pos.immutable()));
		}
		discardAlways(helper, drone.ship());
		TestCleanups.always(helper, () -> wall.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS)));
		double speed = 20.0;
		double face = helper.absolutePos(new BlockPos(wallX, 0, 0)).getX();
		long[] engagedAt = {-1L};
		int[] contactTick = {-1};
		double[] beforeContact = {0.0};
		boolean[] escaped = {false};
		boolean[] arrived = {false};
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				AutopilotGameTests.speed(helper, player, drone, speed);
				Vec3 reference = AutopilotGameTests.reference(drone);
				Vec3 point = new Vec3(face, reference.y, reference.z);
				remote.setTargetLock(TargetLock.point(point, level.dimension(), level.getGameTime()));
				player.clearMessages();
				helper.assertTrue(remote.attack(new Agent.BlockAgent(remote)), "attaque engagée par un bloc automatique");
				AutopilotData data = AutopilotGameTests.data(helper, drone);
				helper.assertTrue(data.engaged() && data.mode() == AutopilotMode.TARGET, "mode cible engagé : " + data);
				helper.assertValueEqual(data.engagedBy().orElse(null), player.getUUID(), "engagé pour le propriétaire de la grille");
				engagedAt[0] = level.getGameTime();
				helper.onEachTick(() -> {
					if (escaped[0] || drone.ship().isRemoved()) {
						return;
					}
					// Garde (revue du lot 7) : toute la zone de 48 × 24 × 8, hauteur comprise, jusqu'à la fin du test (après le choc aussi).
					if (outside(helper, drone.ship(), 48, 24, 8)) {
						escaped[0] = true;
						halt(helper, drone);
						return;
					}
					if (contactTick[0] >= 0) {
						return;
					}
					arrived[0] |= AutopilotGameTests.data(helper, drone).stop().orElse(null) == AutopilotStop.ARRIVED;
					if (drone.ship().getWorldBounds().maxX >= face - 0.3) {
						contactTick[0] = (int) (level.getGameTime() - engagedAt[0]);
						return;
					}
					beforeContact[0] = drone.ship().getVelocity().x();
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(contactTick[0] >= 0 || escaped[0], "en route : " + AutopilotGameTests.where(drone,
				new Vec3(face, 0, 0))))
			.thenExecuteAfter(10, () -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Autopilot] point fixe : contact au tick %d, %.2f m/s juste avant", contactTick[0],
						beforeContact[0]));
					helper.assertTrue(!escaped[0], "le drone est sorti de la colonne du test (zone de 48 × 24 × 8)");
					helper.assertTrue(beforeContact[0] >= 0.9 * speed, String.format(Locale.ROOT, "pas de freinage avant le choc : %.2f m/s",
						beforeContact[0]));
					helper.assertTrue(!arrived[0], "jamais « arrivé » en mode cible");
					helper.assertTrue(drone.ship().isRemoved() || drone.remote(helper).attacking(), "toujours en mode cible après le choc");
					helper.assertTrue(player.overlays.isEmpty(), "rien dans la barre d'action : " + player.overlays);
				} finally {
					if (!drone.ship().isRemoved()) {
						halt(helper, drone);
					}
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Cible perdue -----------------------------------------------------------------------------------------

	/**
	 * Cible perdue : un vaisseau à 39 m au-dessus du drone (vol à la verticale, dans la colonne du test), amortisseurs éteints avant
	 * chaque attaque. Verrou qui expire 10 ticks après l'attaque : coupure « verrou expiré ». Nouveau verrou, puis la cible disparaît :
	 * coupure « vaisseau disparu ». Chaque fois : amortisseurs allumés, vaisseau libéré, raison à l'écran et dans le chat.
	 */
	@GameTest(environment = TARGET, maxTicks = 300)
	public void targetLostStops(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "lost");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		discardAlways(helper, drone.ship(), target);
		ServerLevel level = helper.getLevel();
		long[] engagedAt = {-1L};
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				AutopilotGameTests.speed(helper, player, drone, 3.0);
				long now = level.getGameTime();
				// Verrou pris il y a 59,5 s : il expire dans 10 ticks.
				remote.setTargetLock(new TargetLock(TargetLock.Kind.SHIP, Optional.of(target.getUUID()), target.getWorldBounds().getCenter(),
					level.dimension(), now - TargetLock.DURATION_TICKS + 10, now + 10));
				drone.ship().control().setDampeners(false);
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "attaque engagée");
				engagedAt[0] = now;
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "verrou pas encore expiré"))
			.thenExecute(() -> {
				AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.TARGET_EXPIRED);
				long elapsed = level.getGameTime() - engagedAt[0];
				helper.assertTrue(elapsed >= 10 && elapsed <= 12, "coupure à l'expiration : " + elapsed + " ticks");
				helper.assertTrue(drone.ship().control().dampeners(), "amortisseurs allumés");
				helper.assertValueEqual(drone.remote(helper).screenState().getStringOr(RemoteControlBlockEntity.STOP_KEY, ""),
					AutopilotStop.TARGET_EXPIRED.statusKey(), "raison à l'écran");
				RemoteControlGameTests.assertTold(helper, player, AutopilotStop.TARGET_EXPIRED.messageKey(), "coupure annoncée");

				RemoteControlBlockEntity remote = drone.remote(helper);
				remote.setTargetLock(shipLock(helper, target));
				drone.ship().control().setDampeners(false);
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "nouvelle attaque engagée");
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(drone.remote(helper).attacking(), "toujours en mode cible");
				target.discard();
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "cible disparue pas encore vue"))
			.thenExecute(() -> {
				try {
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.TARGET_LOST);
					helper.assertTrue(drone.ship().control().dampeners(), "amortisseurs allumés");
					helper.assertValueEqual(drone.remote(helper).screenState().getStringOr(RemoteControlBlockEntity.STOP_KEY, ""),
						AutopilotStop.TARGET_LOST.statusKey(), "raison à l'écran");
					helper.assertTrue(drone.remote(helper).rawTargetLock() == null, "verrou oublié");
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.TARGET_LOST.messageKey(), "coupure annoncée");
					assertNoForeignName(helper, player, "coupures");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), target);
				}
			})
			.thenSucceed();
	}

	// --- Refus --------------------------------------------------------------------------------------------------

	/**
	 * Refus de l'attaque, annoncés dans le chat (jamais dans la barre d'action), sans le nom d'autrui : aucun verrou ; verrou expiré (et
	 * encore après que la commande l'a oublié) ; vaisseau et station du même équipage sans tir ami ; le drone lui-même. Un vaisseau d'un
	 * autre équipage est accepté ; avec le tir ami, le vaisseau allié aussi. Un bloc automatique sans cible : refus tu. Rien n'est engagé
	 * à chaque refus.
	 */
	@GameTest(environment = TARGET, maxTicks = 100)
	public void attackRefusals(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "refuse");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity allied = box(helper, ORIGIN.offset(1, 30, 1), 1, player.getUUID());
		allied.setOwner(player.getUUID(), player.getScoreboardName());
		ShipEntity foreign = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		ServerLevel level = helper.getLevel();
		BlockPos stationBlock = new BlockPos(6, 2, 6);
		BlockPos stationAbs = helper.absolutePos(stationBlock);
		helper.setBlock(stationBlock, ModBlocks.BATTERY);
		discardAlways(helper, drone.ship(), allied, foreign);
		boolean friendlyFire = WeaponSettings.friendlyFire;
		TestCleanups.always(helper, () -> {
			WeaponSettings.friendlyFire = friendlyFire;
			level.setBlock(stationAbs, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				AutopilotGameTests.waitPowered(helper, drone);
				helper.assertTrue(StaticGridManager.get(level).gridAt(stationAbs) != null, "station pas encore formée");
			})
			.thenExecute(() -> {
				try {
					helper.assertTrue(!WeaponSettings.friendlyFire, "tir ami coupé dans ce lot");
					RemoteControlBlockEntity remote = drone.remote(helper);
					AutopilotGameTests.speed(helper, player, drone, 1.0);
					long now = level.getGameTime();
					record Refused(String what, @Nullable TargetLock lock, String key) {
					}
					if (level.getBlockEntity(stationAbs) instanceof SEBlockEntity battery) {
						battery.setPlacer(player.getUUID(), player.getScoreboardName());
					} else {
						throw new AssertionError("batterie de la station introuvable");
					}
					Vec3 stationFace = Vec3.atCenterOf(stationAbs).add(0.0, 0.5, 0.0);
					List<Refused> refusals = List.of(
						new Refused("aucun verrou", null, "message.spacecraft.autopilot.refused.no_target"),
						new Refused("verrou expiré", new TargetLock(TargetLock.Kind.SHIP, Optional.of(foreign.getUUID()), foreign.getWorldBounds()
							.getCenter(), level.dimension(), now - TargetLock.DURATION_TICKS, now), "message.spacecraft.autopilot.refused.target_expired"),
						new Refused("vaisseau allié", shipLock(helper, allied), "message.spacecraft.autopilot.refused.target_friendly"),
						new Refused("station alliée", TargetLock.point(stationFace, stationAbs, level.dimension(), now),
							"message.spacecraft.autopilot.refused.target_friendly"),
						new Refused("le drone lui-même", shipLock(helper, drone.ship()), "message.spacecraft.autopilot.refused.target_self"));
					player.clearMessages();
					for (Refused refused : refusals) {
						remote.setTargetLock(refused.lock());
						helper.assertValueEqual(attack(player, remote, true), Outcome.UNCHANGED, refused.what() + " : attaque refusée");
						helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged() && !drone.ship().control().autopilotEngaged(),
							refused.what() + " : rien d'engagé");
						RemoteControlGameTests.assertTold(helper, player, refused.key(), refused.what() + " : refus annoncé");
						if (refused.what().equals("verrou expiré")) {
							helper.assertTrue(remote.rawTargetLock() == null, "verrou expiré oublié par la commande");
							helper.assertValueEqual(attack(player, remote, true), Outcome.UNCHANGED, "verrou expiré oublié : toujours refusé");
							RemoteControlGameTests.assertTold(helper, player, refused.key(), "verrou oublié : le refus dit encore qu'il a expiré");
						}
					}

					// Autre équipage : accepté ; coupé à l'écran.
					remote.setTargetLock(shipLock(helper, foreign));
					helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "vaisseau d'un autre équipage : attaque engagée");
					helper.assertTrue(remote.attacking() && drone.ship().control().autopilotEngaged(), "mode cible engagé");
					CompoundTag state = remote.screenState();
					helper.assertTrue(state.getBooleanOr(RemoteControlBlockEntity.TARGET_MODE_KEY, false)
						&& state.getStringOr(RemoteControlBlockEntity.TARGET_KIND_KEY, "").equals("ship"), "écran : mode cible, vaisseau");
					helper.assertTrue(!state.toString().contains(SECRET), "écran : jamais le nom d'autrui");
					helper.assertValueEqual(attack(player, remote, false), Outcome.CHANGED, "attaque coupée à l'écran");
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.MANUAL);

					// Tir ami activé : le vaisseau allié est accepté.
					WeaponSettings.friendlyFire = true;
					remote.setTargetLock(shipLock(helper, allied));
					helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "tir ami : vaisseau allié accepté");
					helper.assertValueEqual(attack(player, remote, false), Outcome.CHANGED, "coupée");
					WeaponSettings.friendlyFire = false;

					// Bloc automatique : sans cible, refus tu ; avec une cible, engagé pour le propriétaire de la grille.
					remote.setTargetLock(null);
					player.clearMessages();
					helper.assertTrue(!remote.attack(new Agent.BlockAgent(remote)), "bloc automatique sans cible : refusé");
					helper.assertTrue(player.messages.isEmpty() && player.overlays.isEmpty(), "refus d'un bloc automatique : aucun message");
					remote.setTargetLock(shipLock(helper, foreign));
					helper.assertTrue(remote.attack(new Agent.BlockAgent(remote)), "bloc automatique : attaque engagée");
					helper.assertTrue(!remote.attack(new Agent.BlockAgent(remote)), "déjà en mode cible : sans effet");
					helper.assertValueEqual(attack(player, remote, false), Outcome.CHANGED, "coupée");
					assertNoForeignName(helper, player, "refus");
				} finally {
					WeaponSettings.friendlyFire = friendlyFire;
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), allied, foreign);
				}
			})
			.thenSucceed();
	}

	// --- Armes coupées (audit de sécurité de la 0.3.0, fiche 80) ------------------------------------------------------

	/**
	 * Armes coupées sur le serveur : une attaque en cours s'arrête au tick suivant, annoncée ; « Attaquer » est refusé au joueur, avec sa
	 * raison, et à un bloc automatique, sans message. Le vol vers un point, lui, s'engage, se poursuit et s'arrête comme avant. Armes
	 * rétablies : l'attaque repart.
	 */
	@GameTest(environment = TARGET_UNARMED, maxTicks = 200)
	public void disabledWeaponsForbidRamming(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "unarmed");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		discardAlways(helper, drone.ship(), target);
		String refused = "message.spacecraft.autopilot.refused.weapons_off";
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				AutopilotGameTests.speed(helper, player, drone, 1.0);
				drone.remote(helper).setTargetLock(shipLock(helper, target));
				helper.assertValueEqual(attack(player, drone.remote(helper), true), Outcome.CHANGED, "armes actives : attaque engagée");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(drone.remote(helper).attacking() && drone.ship().control().autopilotEngaged(), "toujours en mode cible");
				player.clearMessages();
				WeaponSettings.mode = WeaponSettings.Mode.OFF;
			})
			.thenExecuteAfter(2, () -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.WEAPONS_OFF);
				RemoteControlGameTests.assertTold(helper, player, AutopilotStop.WEAPONS_OFF.messageKey(), "coupure annoncée");
				player.clearMessages();
				remote.setTargetLock(shipLock(helper, target));
				helper.assertValueEqual(attack(player, remote, true), Outcome.UNCHANGED, "armes coupées : attaque refusée");
				RemoteControlGameTests.assertTold(helper, player, refused, "raison du refus");
				player.clearMessages();
				helper.assertFalse(remote.attack(new Agent.BlockAgent(remote)), "armes coupées : bloc automatique refusé");
				helper.assertTrue(player.messages.isEmpty(), "refus d'un bloc automatique : aucun message");
				helper.assertFalse(remote.attacking() || drone.ship().control().autopilotEngaged(), "rien d'engagé");
				// En solo, armes coupées, les chocs gardent leurs dégâts : « Attaquer » reste permis (même tick, aucun autre test entre-temps).
				TestHooks.setSimulatedSingleplayer(true);
				try {
					helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "solo, armes coupées : attaque engagée");
				} finally {
					TestHooks.setSimulatedSingleplayer(false);
				}
				halt(helper, drone);
				// Voler vers un point n'est pas attaquer.
				AutopilotGameTests.add(helper, player, drone, AutopilotGameTests.reference(drone).add(0.0, 30.0, 0.0));
				AutopilotGameTests.engage(helper, player, drone);
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(AutopilotGameTests.data(helper, drone).engaged(), "vol vers un point coupé : "
					+ AutopilotGameTests.data(helper, drone).stop().orElse(null));
				halt(helper, drone);
				WeaponSettings.mode = WeaponSettings.Mode.ON;
				drone.remote(helper).setTargetLock(shipLock(helper, target));
				helper.assertValueEqual(attack(player, drone.remote(helper), true), Outcome.CHANGED, "armes rétablies : attaque engagée");
				halt(helper, drone);
				RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), target);
			})
			.thenSucceed();
	}

	// --- Droits du paquet de l'écran (revue du lot 7) --------------------------------------------------------------

	/**
	 * Revue du lot 7 : « Attaquer » par le paquet de l'écran ({@link BlockConfigService#onConfig}), pas par {@code apply} directement.
	 * Un intrus dont l'écran est resté ouvert (ouvert pendant qu'il avait le drone, puis le drone rendu à son propriétaire) : refusé
	 * avant tout réglage ({@link Outcome#NO_MENU} : l'écran revoit l'accès à chaque paquet, {@code BlockConfigMenu#stillValid},
	 * {@code AccessRules#mayAccess}, avant même les droits de réglage), rien d'engagé. Le propriétaire : attaque engagée, puis coupée, par
	 * le même chemin.
	 */
	@GameTest(environment = TARGET, maxTicks = 100)
	public void attackThroughScreenChecksRights(GameTestHelper helper) {
		Probe owner = AutopilotGameTests.owner(helper, "atkOwn");
		Probe intruder = AutopilotGameTests.owner(helper, "atkInt");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, owner);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		discardAlways(helper, drone.ship(), target);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				try {
					RemoteControlBlockEntity remote = drone.remote(helper);
					remote.setTargetLock(shipLock(helper, target));
					Vec3 at = AutopilotGameTests.reference(drone);
					for (Probe player : List.of(owner, intruder)) {
						player.teleportTo(at.x, at.y + 2.0, at.z);
					}
					drone.ship().setOwner(intruder.getUUID(), intruder.getScoreboardName());
					helper.assertTrue(BlockConfigService.open(intruder, drone.ship().blockEntityHost().context(), drone.control()),
						"écran ouvert par l'intrus, propriétaire du moment");
					drone.ship().setOwner(owner.getUUID(), owner.getScoreboardName());
					BlockConfigService.resetRate(intruder);
					helper.assertValueEqual(BlockConfigService.onConfig(intruder, new BlockConfigPayload(intruder.containerMenu.containerId,
						RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(true))), Outcome.NO_MENU, "intrus : « Attaquer » refusé, écran plus valable");
					helper.assertTrue(!remote.attacking() && !drone.ship().control().autopilotEngaged(), "intrus : rien d'engagé");

					helper.assertTrue(BlockConfigService.open(owner, drone.ship().blockEntityHost().context(), drone.control()), "écran du propriétaire");
					BlockConfigService.resetRate(owner);
					helper.assertValueEqual(BlockConfigService.onConfig(owner, new BlockConfigPayload(owner.containerMenu.containerId,
						RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(true))), Outcome.CHANGED, "propriétaire : attaque engagée");
					helper.assertTrue(remote.attacking(), "mode cible engagé par l'écran");
					BlockConfigService.resetRate(owner);
					helper.assertValueEqual(BlockConfigService.onConfig(owner, new BlockConfigPayload(owner.containerMenu.containerId,
						RemoteControlBlockEntity.FIELD_ATTACK, new ConfigValue.Bool(false))), Outcome.CHANGED, "propriétaire : attaque coupée");
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.MANUAL);
				} finally {
					owner.closeContainer();
					intruder.closeContainer();
					RemoteControlGameTests.cleanup(helper, List.of(owner, intruder), drone.ship(), target);
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 8 : « Attaquer » par le paquet de l'écran quand l'écran tient encore mais que le droit de régler manque
	 * ({@code LogicPermissions#mayConfigure} ; ici un mod de protection refuse l'usage à la position d'une commande posée dans le monde,
	 * après l'ouverture de l'écran) : {@link Outcome#DENIED}, rien d'engagé ; la zone libérée, le même paquet passe le contrôle des droits
	 * (et l'attaque est refusée sur le fond : une commande du monde n'a pas de vaisseau).
	 */
	@GameTest(environment = TARGET, maxTicks = 100)
	public void attackThroughScreenDeniedWithoutConfigureRight(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "atkDeny");
		BlockPos control = new BlockPos(2, 1, 2);
		Footprints.place(helper, ModBlocks.REMOTE_CONTROL, control, ShapeOrientation.EAST_UP);
		CameraLinkGameTests.own(helper, player, control);
		BlockPos absolute = helper.absolutePos(control);
		TestCleanups.always(helper, () -> {
			CameraLinkGameTests.DENIED_USE.remove(absolute);
			player.closeContainer();
			RemoteControlGameTests.cleanup(helper, List.of(player));
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(control, RemoteControlBlockEntity.class).gridContext() != null,
				"commande pas encore dans sa grille"))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = helper.getBlockEntity(control, RemoteControlBlockEntity.class);
				Vec3 at = Vec3.atBottomCenterOf(absolute.south(2));
				player.teleportTo(at.x, at.y, at.z);
				helper.assertTrue(BlockConfigService.open(player, remote.gridContext(), remote.gridPos()), "écran ouvert");
				int container = player.containerMenu.containerId;
				CameraLinkGameTests.DENIED_USE.add(absolute);
				helper.assertTrue(player.containerMenu.stillValid(player), "l'écran tient encore (accès au bloc)");
				BlockConfigService.resetRate(player);
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(container, RemoteControlBlockEntity.FIELD_ATTACK,
					new ConfigValue.Bool(true))), Outcome.DENIED, "sans droit de régler : refusé avant tout réglage");
				helper.assertTrue(!remote.attacking() && !remote.autopilot().engaged(), "rien d'engagé");
				CameraLinkGameTests.DENIED_USE.remove(absolute);
				BlockConfigService.resetRate(player);
				helper.assertValueEqual(BlockConfigService.onConfig(player, new BlockConfigPayload(container, RemoteControlBlockEntity.FIELD_ATTACK,
					new ConfigValue.Bool(true))), Outcome.UNCHANGED, "droit rendu : jugé sur le fond (pas de vaisseau)");
				helper.assertTrue(!remote.attacking(), "toujours rien d'engagé");
			})
			.thenSucceed();
	}

	// --- Cible qui change pendant l'attaque (revue du lot 8) ------------------------------------------------------------

	/**
	 * Revue du lot 8 : la cible devient alliée pendant l'attaque (son propriétaire passe à l'équipage du drone, tir ami coupé) : coupure
	 * « cible alliée » au jugement suivant, {@value RemoteControlBlockEntity#TARGET_CHECK_TICKS} ticks au plus après, annoncée dans le
	 * chat ; amortisseurs allumés.
	 */
	@GameTest(environment = TARGET, maxTicks = 200)
	public void targetTurnedFriendlyStopsAttack(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "turned");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		discardAlways(helper, drone.ship(), target);
		long[] turnedAt = {-1L};
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				AutopilotGameTests.speed(helper, player, drone, 3.0);
				remote.setTargetLock(shipLock(helper, target));
				drone.ship().control().setDampeners(false);
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "attaque engagée contre un autre équipage");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(drone.remote(helper).attacking(), "toujours en mode cible");
				helper.assertTrue(!WeaponSettings.friendlyFire, "tir ami coupé dans ce lot");
				target.setOwner(player.getUUID(), player.getScoreboardName());
				turnedAt[0] = helper.getLevel().getGameTime();
				player.clearMessages();
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "cible alliée pas encore vue"))
			.thenExecute(() -> {
				try {
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.TARGET_FRIENDLY);
					long elapsed = helper.getLevel().getGameTime() - turnedAt[0];
					helper.assertTrue(elapsed <= RemoteControlBlockEntity.TARGET_CHECK_TICKS, "rejugée à temps : " + elapsed + " ticks");
					helper.assertTrue(drone.ship().control().dampeners(), "amortisseurs allumés");
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.TARGET_FRIENDLY.messageKey(), "coupure annoncée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), target);
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue du lot 8 : un verrou pris dans un autre niveau est refusé (« autre niveau ») ; la cible passe dans le Nether pendant
	 * l'attaque ({@code ShipTransfer}, même UUID) : coupure « autre niveau », annoncée, verrou oublié ; l'attaque suivante est refusée
	 * pour la même raison, sans le nom d'autrui.
	 */
	@GameTest(environment = TARGET, maxTicks = 600)
	public void targetInOtherLevelStopsAttack(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		Probe player = AutopilotGameTests.owner(helper, "otherLvl");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		Vec3 destination = new Vec3(target.getX(), 200.0, target.getZ());
		ShipEntity[] moved = {null};
		OrbitGameTests.forceNether(nether, destination, true);
		TestCleanups.always(helper, () -> {
			for (ShipEntity ship : new ShipEntity[] {drone.ship(), target, moved[0]}) {
				if (ship != null && !ship.isRemoved()) {
					ship.discard();
				}
			}
			OrbitGameTests.forceNether(nether, destination, false);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				long now = helper.getLevel().getGameTime();
				remote.setTargetLock(TargetLock.ship(target.getUUID(), target.getWorldBounds().getCenter(), Level.NETHER, now));
				player.clearMessages();
				helper.assertValueEqual(attack(player, remote, true), Outcome.UNCHANGED, "verrou pris dans un autre niveau : refusé");
				RemoteControlGameTests.assertTold(helper, player, AutopilotController.Refusal.TARGET_OTHER_LEVEL.messageKey(), "refus annoncé");
				helper.assertTrue(!remote.autopilot().engaged() && !drone.ship().control().autopilotEngaged(), "rien d'engagé");
				AutopilotGameTests.speed(helper, player, drone, 3.0);
				remote.setTargetLock(shipLock(helper, target));
				drone.ship().control().setDampeners(false);
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "attaque engagée");
			})
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(drone.remote(helper).attacking(), "toujours en mode cible");
				moved[0] = ShipTransfer.transfer(target, nether, destination, null);
				helper.assertTrue(moved[0] != null && moved[0].level() == nether, "cible passée dans le Nether");
				player.clearMessages();
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "cible partie pas encore vue"))
			.thenExecute(() -> {
				try {
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.TARGET_OTHER_LEVEL);
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.TARGET_OTHER_LEVEL.messageKey(), "coupure annoncée");
					helper.assertTrue(drone.remote(helper).rawTargetLock() == null, "verrou oublié");
					player.clearMessages();
					helper.assertValueEqual(attack(player, drone.remote(helper), true), Outcome.UNCHANGED, "verrou oublié : refusé");
					RemoteControlGameTests.assertTold(helper, player, AutopilotController.Refusal.TARGET_OTHER_LEVEL.messageKey(),
						"le refus dit encore « autre niveau »");
					assertNoForeignName(helper, player, "autre niveau");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Parcours repris après une attaque (revue du lot 7, I-a) ------------------------------------------------------

	/**
	 * Revue du lot 7, I-a : une attaque interrompt un parcours sans l'oublier. Aller-retour de trois points à la verticale (colonne du
	 * test), engagé puis avancé au deuxième point ; attaque à l'écran : mode cible, point courant gardé, mode de parcours montré à
	 * l'écran ; changé en patrouille pendant l'attaque (elle continue) ; sauvegardé pendant l'attaque : mode cible et patrouille dans le
	 * NBT. Coupée à l'écran : patrouille, deuxième point ; « Engager » reprend ce parcours, jamais le mode cible. Attaque de nouveau, puis
	 * la cible disparaît : même reprise.
	 */
	@GameTest(environment = TARGET, maxTicks = 200)
	public void attackKeepsRoute(GameTestHelper helper) {
		Probe player = AutopilotGameTests.owner(helper, "route");
		Drone drone = AutopilotGameTests.cross(helper, ORIGIN, player);
		ShipEntity target = box(helper, ORIGIN.offset(1, 40, 1), 1, null);
		discardAlways(helper, drone.ship(), target);
		ServerLevel level = helper.getLevel();
		int patrol = AutopilotMode.SELECTABLE.indexOf(AutopilotMode.PATROL);
		helper.startSequence()
			.thenWaitUntil(() -> AutopilotGameTests.waitPowered(helper, drone))
			.thenExecute(() -> {
				RemoteControlBlockEntity remote = drone.remote(helper);
				Vec3 at = AutopilotGameTests.reference(drone);
				for (int i = 1; i <= 3; i++) {
					AutopilotGameTests.add(helper, player, drone, at.add(0.0, 10.0 * i, 0.0));
				}
				AutopilotGameTests.speed(helper, player, drone, 1.0);
				AutopilotGameTests.mode(helper, player, drone, AutopilotMode.ROUND_TRIP);
				AutopilotGameTests.engage(helper, player, drone);
				remote.advanceAutopilot(new AutopilotPlan(AutopilotMode.ROUND_TRIP, 3, 1, 1));

				remote.setTargetLock(shipLock(helper, target));
				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "attaque engagée pendant le parcours");
				AutopilotData attacking = remote.autopilot();
				helper.assertTrue(attacking.mode() == AutopilotMode.TARGET && attacking.routeMode() == AutopilotMode.ROUND_TRIP
					&& attacking.index() == 1, "mode cible, parcours gardé au deuxième point : " + attacking);
				helper.assertValueEqual(remote.screenState().getIntOr(RemoteControlBlockEntity.MODE_KEY, -1),
					AutopilotMode.SELECTABLE.indexOf(AutopilotMode.ROUND_TRIP), "écran : le mode de parcours, pas le mode cible");
				AutopilotGameTests.mode(helper, player, drone, AutopilotMode.PATROL);
				helper.assertTrue(remote.attacking() && remote.autopilot().routeMode() == AutopilotMode.PATROL,
					"mode de parcours changé pendant l'attaque, qui continue : " + remote.autopilot());
				helper.assertValueEqual(remote.screenState().getIntOr(RemoteControlBlockEntity.MODE_KEY, -1), patrol, "écran : patrouille");
				CompoundTag tag = remote.saveCustomOnly(level.registryAccess());
				AutopilotData saved = tag.read(RemoteControlBlockEntity.AUTOPILOT_KEY, AutopilotData.CODEC).orElse(null);
				helper.assertTrue(saved != null && saved.mode() == AutopilotMode.TARGET && saved.routeMode() == AutopilotMode.PATROL
					&& saved.index() == 1, "NBT pendant l'attaque : " + saved);

				helper.assertValueEqual(attack(player, remote, false), Outcome.CHANGED, "attaque coupée à l'écran");
				AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.MANUAL);
				AutopilotData cut = remote.autopilot();
				helper.assertTrue(cut.mode() == AutopilotMode.PATROL && cut.index() == 1, "coupée : patrouille, deuxième point : " + cut);
				AutopilotGameTests.engage(helper, player, drone);
				AutopilotData resumed = remote.autopilot();
				helper.assertTrue(!remote.attacking() && resumed.mode() == AutopilotMode.PATROL && resumed.index() == 1,
					"« Engager » reprend les points : " + resumed);

				helper.assertValueEqual(attack(player, remote, true), Outcome.CHANGED, "nouvelle attaque pendant le parcours");
				target.discard();
			})
			.thenWaitUntil(() -> helper.assertTrue(!AutopilotGameTests.data(helper, drone).engaged(), "cible disparue pas encore vue"))
			.thenExecute(() -> {
				try {
					AutopilotGameTests.assertStopped(helper, drone, AutopilotStop.TARGET_LOST);
					RemoteControlBlockEntity remote = drone.remote(helper);
					AutopilotData lost = remote.autopilot();
					helper.assertTrue(lost.mode() == AutopilotMode.PATROL && lost.index() == 1, "cible perdue : patrouille, deuxième point : " + lost);
					helper.assertValueEqual(remote.screenState().getIntOr(RemoteControlBlockEntity.MODE_KEY, -1), patrol, "écran : patrouille");
					AutopilotGameTests.engage(helper, player, drone);
					AutopilotData resumed = remote.autopilot();
					helper.assertTrue(!remote.attacking() && resumed.mode() == AutopilotMode.PATROL && resumed.index() == 1,
						"« Engager » reprend les points après la cible perdue : " + resumed);
					remote.stopAutopilot(AutopilotStop.MANUAL);
					drone.ship().stopMotion();
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), target);
				}
			})
			.thenSucceed();
	}

	// --- Chaîne du missile -----------------------------------------------------------------------------------------

	/** Drone-missile « debout » : avant vers le haut, réservoir d'hydrogène au nez. Positions locales. */
	static final BlockPos M_CENTER = new BlockPos(1, 1, 1);
	static final BlockPos M_TANK = M_CENTER.above();
	static final BlockPos M_CAMERA = M_CENTER.south();
	static final BlockPos M_BATTERY = M_CENTER.north();
	static final BlockPos M_ANTENNA = M_CENTER.west();
	/** Montée du drone jusqu'à sa cible, à la verticale de la zone (m). */
	static final int RISE = 110;
	/** Plafond du missile (m/s). */
	static final double MISSILE_SPEED = 100.0;
	/** Cible : dalle d'armure lourde de 5 × 2 × 5, à {@link #RISE} m au-dessus du nez du drone. */
	static final BlockPos SLAB = ORIGIN.offset(-1, RISE, -1);

	/**
	 * Drone-missile : commande à distance au centre (avant vers le haut, {@link ShapeOrientation#UP_NORTH}), propulseur atmosphérique
	 * dessous (tuyère en bas), réservoir d'hydrogène au nez, caméra tournée vers le haut, gyroscope, batterie chargée, antenne. Aucun
	 * propulseur latéral ni de freinage : un missile ne freine pas.
	 */
	static Drone missile(GameTestHelper helper, Probe owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, M_CENTER, ShapeOrientation.UP_NORTH);
		AtmoThrusters.put(storage, M_CENTER.below(), Direction.DOWN);
		storage.setBlockState(M_TANK, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		Footprints.put(storage, ModBlocks.CAMERA, M_CAMERA, ShapeOrientation.UP_NORTH);
		storage.setBlockState(M_CENTER.east(), ModBlocks.GYROSCOPE.defaultBlockState());
		storage.setBlockState(M_BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(M_ANTENNA, ModBlocks.ANTENNA.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, M_BATTERY);
		return new Drone(ship, M_CENTER, M_ANTENNA);
	}

	/**
	 * Chaîne complète contre un vaisseau : dalle d'armure lourde (5 × 2 × 5, autre équipage, nom caché) à 110 m au-dessus d'un
	 * drone-missile au réservoir d'hydrogène plein au nez.
	 */
	@GameTest(environment = TARGET, maxTicks = 600)
	public void droneMissileFullChainAgainstShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 1, 4), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipEntity target = TopologyTests.spawn(helper, storage, SLAB);
		target.setOwner(UUID.randomUUID(), "drone-target");
		target.setCustomName(Component.literal(SECRET));
		fullChain(helper, "chainShip", target, List.of());
	}

	/** Chaîne complète contre une station : dalle d'armure lourde du monde (5 × 2 × 5) à 110 m au-dessus du drone-missile. */
	@GameTest(environment = TARGET, maxTicks = 600)
	public void droneMissileFullChainAgainstStation(GameTestHelper helper) {
		List<BlockPos> slab = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(SLAB, SLAB.offset(4, 1, 4))) {
			helper.setBlock(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK);
			slab.add(helper.absolutePos(pos.immutable()));
		}
		fullChain(helper, "chainStation", null, slab);
	}

	/**
	 * Chaîne du missile (lot 7, critère 6) :
	 * <ol>
	 *   <li>prise en main du drone à distance, vue de sa caméra, verrouillage par la caméra (demande LOCK, comme le client) ;</li>
	 *   <li>la cible est copiée dans la commande à distance ;</li>
	 *   <li>attaque par l'action « attack » de la barre d'outils de la session, plafond 100 m/s, puis la main est rendue : le drone vole
	 *       seul ;</li>
	 *   <li>impact à pleine vitesse ;</li>
	 *   <li>le réservoir d'hydrogène plein du nez explose au point d'impact (explosion d'hydrogène à 2,5 m au plus du réservoir) et la
	 *       cible est abîmée.</li>
	 * </ol>
	 * Le nom de la cible d'un autre équipage n'apparaît dans aucun message. Vol vertical, dans la colonne du test.
	 */
	private static void fullChain(GameTestHelper helper, String prefix, @Nullable ShipEntity targetShip, List<BlockPos> slab) {
		ServerLevel level = helper.getLevel();
		Probe player = AutopilotGameTests.owner(helper, prefix);
		Drone drone = missile(helper, player);
		ShipEntity ship = drone.ship();
		discardAlways(helper, targetShip == null ? new ShipEntity[] {ship} : new ShipEntity[] {ship, targetShip});
		TestCleanups.always(helper, () -> slab.forEach(pos -> level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS)));
		Vec3 tankCenter = Vec3.atCenterOf(M_TANK);
		Vec3[] lastTank = {null};
		Vec3[] gone = {null};
		double[] lastSpeed = {0.0};
		long[] launched = {-1L};
		int[] goneTick = {-1};
		boolean[] escaped = {false};
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(drone.ready(helper), "drone pas prêt");
				CameraGameTests.waitPowered(helper, TopologyTests.hosted(helper, ship, M_CAMERA, CameraBlockEntity.class));
			})
			.thenExecute(() -> {
				GasTankBlockEntity tank = TopologyTests.hosted(helper, ship, M_TANK, GasTankBlockEntity.class);
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				CameraBlockEntity camera = TopologyTests.hosted(helper, ship, M_CAMERA, CameraBlockEntity.class);
				camera.setScanCharge(2000.0);
				RemoteControlBlockEntity remote = drone.remote(helper);
				// 1. Prise en main, vue de la caméra du drone, verrouillage.
				helper.assertTrue(RemoteControlGameTests.take(player, drone), "prise en main du drone");
				helper.assertTrue(CameraGameTests.enter(player, new CameraRef.Ship(ship.getUUID(), M_CAMERA)), "vue de la caméra du drone");
				player.clearMessages();
				helper.assertTrue(CameraGameTests.request(player, CameraViewRequestPayload.Op.LOCK), "verrouillage par la caméra");
				// 2. Cible copiée dans la commande à distance.
				TargetLock lock = remote.rawTargetLock();
				if (targetShip != null) {
					helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.SHIP && lock.ship().equals(Optional.of(targetShip.getUUID())),
						"vaisseau verrouillé, copié dans la commande : " + lock);
				} else {
					helper.assertTrue(lock != null && lock.kind() == TargetLock.Kind.POINT, "station verrouillée (point fixe), copiée : " + lock);
				}
				RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.camera.lock.locked", "verrou annoncé");
				helper.assertTrue(CameraGameTests.request(player, CameraViewRequestPayload.Op.EXIT), "vue fermée");
				// 3. Attaque par la barre d'outils de la session, puis la main est rendue.
				AutopilotGameTests.speed(helper, player, drone, MISSILE_SPEED);
				remote.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(remote.blockId()), "attack"))));
				RateLimits.forget(player);
				ToolbarService.Trigger trigger = ToolbarService.onTrigger(player, new ToolbarTriggerPayload(ship.getId(), M_CENTER, 0));
				helper.assertTrue(trigger.accepted(), "action « attack » de la barre : " + trigger.outcome());
				helper.assertTrue(remote.attacking(), "mode cible engagé par la barre d'outils");
				helper.assertTrue(RemoteControlGameTests.release(player), "main rendue");
				helper.assertTrue(remote.attacking(), "le drone vole seul après la main rendue");
				launched[0] = level.getGameTime();
				helper.onEachTick(() -> {
					if (gone[0] != null || escaped[0]) {
						return;
					}
					Vec3 center = ship.getTransform().toWorld(tankCenter);
					if (ship.isRemoved() || !ship.getBlockState(M_TANK).is(ModBlocks.HYDROGEN_TANK)) {
						gone[0] = center;
						goneTick[0] = (int) (level.getGameTime() - launched[0]);
					} else {
						lastTank[0] = center;
						lastSpeed[0] = ship.getVelocity().length();
						if (outside(helper, ship, 8, 8)) {
							// Garde : le missile ne quitte pas la colonne du test ; arrêté, le test échoue explicitement (revue du lot 7).
							escaped[0] = true;
							halt(helper, drone);
						}
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(gone[0] != null || escaped[0], String.format(Locale.ROOT, "en vol : %.1f m/s",
				ship.getVelocity().length())))
			.thenWaitUntil(() -> helper.assertTrue(ReactorExplosionGameTests.settled(level), "explosions en cours"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(!escaped[0], "le missile est sorti de la colonne du test");
					// Explosion de ce missile : à la tolérance du nez au plus (l'autre chaîne du lot explose à une quinzaine de mètres, dans sa
					// colonne) ; sinon, la plus récente à portée, pour le message.
					CrashBlasts.Blast own = CrashBlasts.recentNear(gone[0], NOSE_TOLERANCE);
					CrashBlasts.Blast blast = own != null ? own : CrashBlasts.recentNear(gone[0], DroneMissileGameTests.LOOKUP);
					double offset = blast == null ? Double.NaN : blast.center().distanceTo(gone[0]);
					int damaged = targetShip != null ? damage(targetShip) : stationDamage(level, slab);
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Autopilot] missile contre %s : %.1f m/s au dernier tick du réservoir, disparu au "
							+ "tick %d, explosion %s (rayon %.2f) à %.2f m du réservoir, cible : %d blocs perdus ou abîmés", targetShip != null ? "vaisseau"
							: "station", lastSpeed[0], goneTick[0], blast == null ? null : blast.kind(), blast == null ? 0.0F : blast.radius(), offset,
						damaged));
					helper.assertTrue(lastSpeed[0] >= 0.9 * MISSILE_SPEED, String.format(Locale.ROOT, "impact à pleine vitesse : %.1f m/s", lastSpeed[0]));
					helper.assertTrue(blast != null && blast.kind() == CrashBlasts.Kind.HYDROGEN && offset <= NOSE_TOLERANCE,
						"explosion d'hydrogène au nez : " + (blast == null ? "aucune" : blast.kind() + String.format(Locale.ROOT, " à %.2f m", offset)));
					helper.assertTrue(damaged > 0, "cible intacte");
					assertNoForeignName(helper, player, "chaîne du missile");
				} finally {
					List<ShipEntity> ships = new ArrayList<>(List.of(ship));
					if (targetShip != null) {
						ships.add(targetShip);
					}
					RemoteControlGameTests.cleanup(helper, List.of(player), ships.toArray(ShipEntity[]::new));
				}
			})
			.thenSucceed();
	}

	/** Blocs perdus ou abîmés d'une dalle de vaisseau de 5 × 2 × 5 (tous si elle a disparu). */
	private static int damage(ShipEntity target) {
		int total = 5 * 2 * 5;
		if (target.isRemoved()) {
			return total;
		}
		int[] damaged = {0};
		target.getStorage().forEachBlock((x, y, z, state) -> {
			if (target.getConstructionState(new BlockPos(x, y, z)) != null) {
				damaged[0]++;
			}
		});
		return total - target.getStorage().blockCount() + damaged[0];
	}

	/** Blocs perdus ou abîmés d'une dalle de station (positions monde). */
	private static int stationDamage(ServerLevel level, List<BlockPos> slab) {
		int count = 0;
		for (BlockPos pos : slab) {
			if (!level.getBlockState(pos).is(ModBlocks.HEAVY_ARMOR_BLOCK)) {
				count++;
				continue;
			}
			ConstructionState entry = ConstructionService.read(StaticGridManager.get(level).contextAt(pos), pos);
			ConstructionDefinition def = ConstructionDefinitions.get(level.getBlockState(pos));
			if (entry != null && def != null && entry.integrity() < def.maxIntegrity() - 1.0e-3F) {
				count++;
			}
		}
		return count;
	}
}
