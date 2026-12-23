package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.gps.personal.PersonalGps;
import com.spacecraft.gps.personal.PersonalGpsData;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.BlockConfigService.Outcome;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.remote.autopilot.AutopilotData;
import com.spacecraft.remote.autopilot.AutopilotMath;
import com.spacecraft.remote.autopilot.AutopilotMode;
import com.spacecraft.remote.autopilot.AutopilotStop;
import com.spacecraft.remote.autopilot.AutopilotTickets;
import com.spacecraft.remote.autopilot.Waypoint;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.RemoteControlGameTests.Drone;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Pilote automatique vers des points GPS (REMOTE_CONTROL_DESIGN, lot 5). Drones de test : la croix de vol de
 * {@link RemoteControlGameTests#cross} (commande à distance au centre, avant à l'est ; un propulseur atmosphérique par face,
 * gyroscope, batterie, antenne), posée au-dessus du plafond de la zone ; les vols montent au-dessus de leur zone (chunks forcés
 * par le harnais), à 3 m au plus de côté. Réglages par {@link BlockConfigService#apply}, comme l'écran de la commande (points
 * tapés en coordonnées du monde).
 */
public class AutopilotGameTests {
	/** Pilote automatique dans l'espace : gravité des vaisseaux coupée. */
	static final String SPACE = "spacecraft-test:autopilot";
	/** Pilote automatique en gravité (vol à plat). */
	static final String GRAVITY = "spacecraft-test:autopilot_gravity";
	/** Chunks du drone : vaisseau inoccupé qui rend ses chunks après {@link SettingEnvironment#REMOTE_UNOCCUPIED_TICKS} ticks. */
	static final String TICKETS = "spacecraft-test:autopilot_tickets";
	/** Plafond par propriétaire à {@link SettingEnvironment#AUTOPILOT_CAP} ; lot seul. */
	static final String CAP = "spacecraft-test:autopilot_cap";
	static final BlockPos ORIGIN = RemoteControlGameTests.CROSS;
	static final double SPEED = 10.0;
	/** Dépassement permis d'un point (m). */
	static final double OVERSHOOT = 2.0;

	// --- Aides -----------------------------------------------------------------------------------------

	static Probe owner(GameTestHelper helper, String prefix) {
		return RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, prefix, false);
	}

	static Drone cross(GameTestHelper helper, BlockPos origin, @Nullable ServerPlayer owner) {
		return RemoteControlGameTests.spawnCross(helper, origin, true, owner);
	}

	/** Centre de la commande à distance du drone (repère monde) : point de référence du pilote automatique. */
	static Vec3 reference(Drone drone) {
		return drone.ship().getTransform().toWorld(Vec3.atCenterOf(drone.control()));
	}

	static String typed(Vec3 at) {
		return String.format(Locale.ROOT, "%.2f %.2f %.2f", at.x, at.y, at.z);
	}

	static Outcome set(ServerPlayer player, RemoteControlBlockEntity remote, int field, ConfigValue value) {
		return BlockConfigService.apply(player, remote, field, value);
	}

	/** Point tapé ajouté à la fin du parcours. */
	static void add(GameTestHelper helper, ServerPlayer player, Drone drone, Vec3 at) {
		helper.assertValueEqual(set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(typed(at))),
			Outcome.CHANGED, "point ajouté " + typed(at));
	}

	static void speed(GameTestHelper helper, ServerPlayer player, Drone drone, double speed) {
		Outcome outcome = set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(speed));
		helper.assertTrue(outcome == Outcome.CHANGED || outcome == Outcome.UNCHANGED, "vitesse " + speed + " : " + outcome);
	}

	static void mode(GameTestHelper helper, ServerPlayer player, Drone drone, AutopilotMode mode) {
		helper.assertValueEqual(set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_MODE,
			new ConfigValue.Num(AutopilotMode.SELECTABLE.indexOf(mode))), Outcome.CHANGED, "mode " + mode);
	}

	static void engage(GameTestHelper helper, ServerPlayer player, Drone drone) {
		helper.assertValueEqual(set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(true)),
			Outcome.CHANGED, "pilote automatique engagé");
		helper.assertTrue(drone.ship().control().autopilotEngaged(), "le vaisseau a son pilote automatique");
	}

	static void waitPowered(GameTestHelper helper, Drone drone) {
		helper.assertTrue(drone.remote(helper).isPowered(), "commande pas encore alimentée");
	}

	static AutopilotData data(GameTestHelper helper, Drone drone) {
		return drone.remote(helper).autopilot();
	}

	/** Avant et haut de la commande (repère monde). */
	static Vector3d forward(Drone drone) {
		return drone.ship().getTransform().rotation().transform(new Vector3d(1, 0, 0));
	}

	static Vector3d up(Drone drone) {
		return drone.ship().getTransform().rotation().transform(new Vector3d(0, 1, 0));
	}

	static String where(Drone drone, Vec3 goal) {
		return String.format(Locale.ROOT, "d = %.2f m, v = %.2f m/s, %s", reference(drone).distanceTo(goal), drone.ship().getVelocity().length(),
			drone.ship().control().autopilotEngaged() ? "engagé" : "coupé");
	}

	/** Le pilote automatique est coupé pour la raison {@code reason}, le vaisseau ne l'a plus. */
	static void assertStopped(GameTestHelper helper, Drone drone, AutopilotStop reason) {
		AutopilotData data = data(helper, drone);
		helper.assertTrue(!data.engaged(), "pilote automatique coupé");
		helper.assertValueEqual(data.stop().orElse(null), reason, "raison de la coupure");
		helper.assertTrue(!drone.ship().control().autopilotEngaged() && drone.ship().control().autopilotPos() == null,
			"le vaisseau n'a plus de pilote automatique");
	}

	// --- Vol -----------------------------------------------------------------------------------------------

	/**
	 * Dans l'espace, un point à 30 m au-dessus : le drone y va à la vitesse réglée et s'y arrête (2 m au plus, sous 0,5 m/s), sans
	 * le dépasser de plus de {@value #OVERSHOOT} m ; à l'arrivée : coupure annoncée, amortisseurs allumés, vaisseau libéré.
	 */
	@GameTest(environment = SPACE, maxTicks = 400)
	public void reachesWaypointInSpace(GameTestHelper helper) {
		Probe player = owner(helper, "auto");
		Drone drone = cross(helper, ORIGIN, player);
		Vec3[] goal = new Vec3[1];
		Vector3d direction = new Vector3d(0, 1, 0);
		double[] overshoot = {Double.NEGATIVE_INFINITY};
		double[] fastest = {0.0};
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				goal[0] = reference(drone).add(0.0, 30.0, 0.0);
				speed(helper, player, drone, SPEED);
				add(helper, player, drone, goal[0]);
				engage(helper, player, drone);
				helper.onEachTick(() -> {
					Vec3 at = reference(drone);
					overshoot[0] = Math.max(overshoot[0], at.subtract(goal[0]).dot(new Vec3(direction.x, direction.y, direction.z)));
					fastest[0] = Math.max(fastest[0], drone.ship().getVelocity().length());
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, drone).engaged(), "en route : " + where(drone, goal[0])))
			.thenExecute(() -> {
				try {
					assertStopped(helper, drone, AutopilotStop.ARRIVED);
					double distance = reference(drone).distanceTo(goal[0]);
					helper.assertTrue(distance <= AutopilotMath.ARRIVAL_RADIUS, "arrivé à " + distance + " m");
					helper.assertTrue(drone.ship().getVelocity().length() <= AutopilotMath.ARRIVAL_SPEED, "arrêté : " + drone.ship().getVelocity());
					helper.assertTrue(overshoot[0] <= OVERSHOOT, String.format(Locale.ROOT, "dépassement %.2f m", overshoot[0]));
					helper.assertTrue(fastest[0] > SPEED * 0.9 && fastest[0] <= SPEED + 0.05,
						String.format(Locale.ROOT, "vitesse de croisière %.2f m/s", fastest[0]));
					helper.assertTrue(drone.ship().control().dampeners(), "amortisseurs allumés à l'arrivée");
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.ARRIVED.messageKey(), "arrivée annoncée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * En gravité, un point à la verticale (15 m au-dessus) : le drone monte à plat (haut de la commande à 10° au plus de la verticale),
	 * garde son cap (but à moins de 5° de sa verticale), arrive et reste en vol stationnaire, amortisseurs allumés.
	 */
	@GameTest(environment = GRAVITY, maxTicks = 400)
	public void hoversAndArrivesInGravity(GameTestHelper helper) {
		Probe player = owner(helper, "hover");
		Drone drone = cross(helper, ORIGIN, player);
		Vec3[] goal = new Vec3[1];
		double[] tilt = {0.0};
		double[] heading = {0.0};
		double[] hover = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				helper.assertTrue(ShipSettings.gravityEnabled, "gravité active");
				goal[0] = reference(drone).add(0.0, 15.0, 0.0);
				speed(helper, player, drone, SPEED);
				add(helper, player, drone, goal[0]);
				engage(helper, player, drone);
				helper.onEachTick(() -> {
					if (drone.ship().control().autopilotEngaged()) {
						tilt[0] = Math.max(tilt[0], Math.toDegrees(up(drone).angle(new Vector3d(0, 1, 0))));
						heading[0] = Math.max(heading[0], Math.toDegrees(forward(drone).angle(new Vector3d(1, 0, 0))));
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, drone).engaged(), "en route : " + where(drone, goal[0])))
			.thenExecute(() -> {
				assertStopped(helper, drone, AutopilotStop.ARRIVED);
				helper.assertTrue(tilt[0] <= 10.0, String.format(Locale.ROOT, "vol à plat : inclinaison %.1f°", tilt[0]));
				helper.assertTrue(heading[0] <= 10.0, String.format(Locale.ROOT, "cap gardé : écart %.1f°", heading[0]));
				helper.assertTrue(drone.ship().control().dampeners(), "amortisseurs allumés");
				hover[0] = reference(drone).y;
			})
			.thenExecuteAfter(20, () -> {
				try {
					double drift = reference(drone).y - hover[0];
					helper.assertTrue(Math.abs(drift) < 0.5, String.format(Locale.ROOT, "vol stationnaire : dérive %.3f m", drift));
					helper.assertTrue(drone.ship().getVelocity().length() < 0.3, "vol stationnaire : " + drone.ship().getVelocity());
					helper.assertTrue(reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS + 0.5, "au point : " + where(drone, goal[0]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Drone atmosphérique en gravité, point en biais (25 m plus haut, 4 m au sud, 6 m/s) : il se tourne vers la direction horizontale
	 * du but (avant à 15° au plus du sud en route, à 1 rad/s au plus), reste à plat et arrive.
	 */
	@GameTest(environment = GRAVITY, maxTicks = 400)
	public void atmosphericDroneArrives(GameTestHelper helper) {
		Probe player = owner(helper, "atmo");
		Drone drone = cross(helper, ORIGIN, player);
		Vec3[] goal = new Vec3[1];
		double[] tilt = {0.0};
		double[] facing = {180.0};
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				helper.assertTrue(com.spacecraft.ship.physics.AtmosphereModel.density(helper.getLevel(), reference(drone).y) > 0.5,
					"atmosphère dense");
				goal[0] = reference(drone).add(0.0, 25.0, 4.0);
				speed(helper, player, drone, 6.0);
				add(helper, player, drone, goal[0]);
				engage(helper, player, drone);
				helper.onEachTick(() -> {
					if (drone.ship().control().autopilotEngaged()) {
						tilt[0] = Math.max(tilt[0], Math.toDegrees(up(drone).angle(new Vector3d(0, 1, 0))));
						if (reference(drone).distanceTo(goal[0]) > AutopilotMath.HOLD_DISTANCE + 1.0) {
							facing[0] = Math.min(facing[0], Math.toDegrees(forward(drone).angle(new Vector3d(0, 0, 1))));
						}
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, drone).engaged(), "en route : " + where(drone, goal[0])))
			.thenExecute(() -> {
				try {
					assertStopped(helper, drone, AutopilotStop.ARRIVED);
					helper.assertTrue(reference(drone).distanceTo(goal[0]) <= AutopilotMath.ARRIVAL_RADIUS, "arrivé : " + where(drone, goal[0]));
					helper.assertTrue(facing[0] <= 15.0, String.format(Locale.ROOT, "tourné vers le but : %.1f° du sud au mieux", facing[0]));
					helper.assertTrue(tilt[0] <= 12.0, String.format(Locale.ROOT, "vol à plat : inclinaison %.1f°", tilt[0]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Points visités : chaque changement de point courant (rang, sens) noté. */
	private static void trackVisits(GameTestHelper helper, Drone drone, List<int[]> visits) {
		helper.onEachTick(() -> {
			AutopilotData data = data(helper, drone);
			int[] last = visits.isEmpty() ? null : visits.getLast();
			if (last == null || last[0] != data.index() || last[1] != data.direction()) {
				visits.add(new int[] {data.index(), data.direction()});
			}
		});
	}

	private static String visits(List<int[]> visits) {
		StringBuilder text = new StringBuilder();
		for (int[] visit : visits) {
			text.append(text.isEmpty() ? "" : " → ").append(visit[0]).append(visit[1] < 0 ? "↩" : "");
		}
		return text.toString();
	}

	/** Aller-retour A (8 m), B (16 m) : A, B, puis retour à A par le même chemin, et arrêt (arrivée) au premier point. */
	@GameTest(environment = SPACE, maxTicks = 600)
	public void roundTripReturnsAndStops(GameTestHelper helper) {
		Probe player = owner(helper, "trip");
		Drone drone = cross(helper, ORIGIN, player);
		Vec3[] points = new Vec3[2];
		List<int[]> visits = new ArrayList<>();
		double[] highest = {Double.NEGATIVE_INFINITY};
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				Vec3 start = reference(drone);
				points[0] = start.add(0.0, 8.0, 0.0);
				points[1] = start.add(0.0, 16.0, 0.0);
				speed(helper, player, drone, SPEED);
				add(helper, player, drone, points[0]);
				add(helper, player, drone, points[1]);
				mode(helper, player, drone, AutopilotMode.ROUND_TRIP);
				engage(helper, player, drone);
				trackVisits(helper, drone, visits);
				helper.onEachTick(() -> highest[0] = Math.max(highest[0], reference(drone).y));
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, drone).engaged(), "en route : " + visits(visits) + ", " + where(drone, points[0])))
			.thenExecute(() -> {
				try {
					assertStopped(helper, drone, AutopilotStop.ARRIVED);
					helper.assertValueEqual(visits(visits), "0 → 1 → 0↩", "points visités");
					helper.assertTrue(highest[0] >= points[1].y - AutopilotMath.ARRIVAL_RADIUS, "B atteint : " + highest[0]);
					helper.assertTrue(reference(drone).distanceTo(points[0]) <= AutopilotMath.ARRIVAL_RADIUS, "revenu à A : " + where(drone, points[0]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Patrouille A (6 m), B (14 m) : A, B, A, B… sans fin, toujours engagé. */
	@GameTest(environment = SPACE, maxTicks = 800)
	public void patrolCycles(GameTestHelper helper) {
		Probe player = owner(helper, "patrol");
		Drone drone = cross(helper, ORIGIN, player);
		List<int[]> visits = new ArrayList<>();
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				Vec3 start = reference(drone);
				speed(helper, player, drone, SPEED);
				add(helper, player, drone, start.add(0.0, 6.0, 0.0));
				add(helper, player, drone, start.add(0.0, 14.0, 0.0));
				mode(helper, player, drone, AutopilotMode.PATROL);
				engage(helper, player, drone);
				trackVisits(helper, drone, visits);
			})
			.thenWaitUntil(() -> helper.assertTrue(visits.size() >= 5, "patrouille : " + visits(visits)))
			.thenExecute(() -> {
				try {
					helper.assertValueEqual(visits(visits).substring(0, "0 → 1 → 0 → 1 → 0".length()), "0 → 1 → 0 → 1 → 0", "boucle");
					helper.assertTrue(data(helper, drone).engaged() && drone.ship().control().autopilotEngaged(), "toujours engagé");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/** Vitesse maximale 6 m/s, but lointain : la vitesse l'atteint sans la dépasser ; coupé à l'écran : aucune annonce. */
	@GameTest(environment = SPACE, maxTicks = 300)
	public void respectsSpeedLimit(GameTestHelper helper) {
		Probe player = owner(helper, "speed");
		Drone drone = cross(helper, ORIGIN, player);
		double[] fastest = {0.0};
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				speed(helper, player, drone, 6.0);
				helper.assertTrue(data(helper, drone).speed() == 6.0, "vitesse réglée : " + data(helper, drone).speed());
				helper.assertValueEqual(set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_SPEED, new ConfigValue.Num(1000.0)),
					Outcome.REFUSED, "vitesse au-delà de la vitesse maximale des vaisseaux refusée");
				add(helper, player, drone, reference(drone).add(0.0, 200.0, 0.0));
				engage(helper, player, drone);
				helper.onEachTick(() -> fastest[0] = Math.max(fastest[0], drone.ship().getVelocity().length()));
			})
			.thenExecuteAfter(80, () -> {
				try {
					helper.assertTrue(fastest[0] >= 5.5 && fastest[0] <= 6.05, String.format(Locale.ROOT, "vitesse au plus 6 m/s : %.3f", fastest[0]));
					player.clearMessages();
					helper.assertValueEqual(set(player, drone.remote(helper), RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(false)),
						Outcome.CHANGED, "coupé à l'écran");
					assertStopped(helper, drone, AutopilotStop.MANUAL);
					helper.assertTrue(!player.told(AutopilotStop.MANUAL.messageKey()), "coupure à l'écran : pas d'annonce");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Une entrée reçue avant l'engagement ne le coupe pas ; une entrée de mouvement du commandant après, oui (amortisseurs inchangés) ;
	 * de nouveau engagé, basculer les amortisseurs le coupe aussi. Chaque coupure est annoncée.
	 */
	@GameTest(environment = SPACE, maxTicks = 300)
	public void disengagesOnPilotInput(GameTestHelper helper) {
		Probe player = owner(helper, "input");
		Drone drone = cross(helper, ORIGIN, player);
		ShipEntity ship = drone.ship();
		PilotInput forward = new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F);
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				speed(helper, player, drone, 4.0);
				add(helper, player, drone, reference(drone).add(0.0, 100.0, 0.0));
				ship.applyPilotInput(forward, false);
			})
			.thenExecuteAfter(1, () -> engage(helper, player, drone))
			.thenExecuteAfter(12, () -> {
				helper.assertTrue(data(helper, drone).engaged(), "une entrée d'avant l'engagement ne le coupe pas");
				ship.applyPilotInput(forward, false);
			})
			.thenExecuteAfter(1, () -> {
				assertStopped(helper, drone, AutopilotStop.PILOT_INPUT);
				helper.assertTrue(ship.control().dampeners(), "amortisseurs inchangés");
				RemoteControlGameTests.assertTold(helper, player, AutopilotStop.PILOT_INPUT.messageKey(), "coupure annoncée");
				ship.applyPilotInput(PilotInput.ZERO, false);
			})
			.thenExecuteAfter(12, () -> engage(helper, player, drone))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(data(helper, drone).engaged(), "de nouveau engagé");
				ship.applyPilotInput(PilotInput.ZERO, true);
			})
			.thenExecuteAfter(1, () -> {
				try {
					assertStopped(helper, drone, AutopilotStop.DAMPENERS);
					helper.assertTrue(!ship.control().dampeners(), "amortisseurs basculés par le pilote");
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.DAMPENERS.messageKey(), "coupure annoncée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	/**
	 * En gravité, propulseur du dessous (celui qui pousse vers le haut) éteint : la poussée ne porte pas le drone ; après
	 * {@value AutopilotMath#STARVED_TICKS} ticks, coupure « poussée insuffisante », annoncée, amortisseurs gardés allumés.
	 */
	@GameTest(environment = GRAVITY, maxTicks = 200)
	public void insufficientThrustStops(GameTestHelper helper) {
		Probe player = owner(helper, "thrust");
		Drone drone = cross(helper, ORIGIN, player);
		ShipEntity ship = drone.ship();
		long[] engagedAt = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				ThrusterBlockEntity lift = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 1), ThrusterBlockEntity.class);
				helper.assertTrue(lift.nozzle() == net.minecraft.core.Direction.DOWN, "propulseur du dessous : tuyère en bas");
				lift.setEnabled(false);
				add(helper, player, drone, reference(drone).add(0.0, 10.0, 0.0));
				engage(helper, player, drone);
				engagedAt[0] = helper.getLevel().getGameTime();
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, drone).engaged(), "toujours engagé : " + ship.control().autopilotStarvedTicks()
				+ " ticks sans poussée"))
			.thenExecute(() -> {
				try {
					assertStopped(helper, drone, AutopilotStop.INSUFFICIENT_THRUST);
					long elapsed = helper.getLevel().getGameTime() - engagedAt[0];
					helper.assertTrue(elapsed >= AutopilotMath.STARVED_TICKS, "coupure après " + elapsed + " ticks");
					helper.assertTrue(ship.control().dampeners(), "amortisseurs gardés");
					RemoteControlGameTests.assertTold(helper, player, AutopilotStop.INSUFFICIENT_THRUST.messageKey(), "coupure annoncée");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	/** Un second pilote automatique engagé sur le même vaisseau coupe le premier ({@link AutopilotStop#REPLACED}). */
	@GameTest(environment = SPACE, maxTicks = 200)
	public void secondControlReplacesTheFirst(GameTestHelper helper) {
		Probe player = owner(helper, "second");
		BlockPos second = new BlockPos(1, 0, 0);
		ShipBlockStorage storage = RemoteControlGameTests.cross(true);
		Footprints.put(storage, ModBlocks.REMOTE_CONTROL, second, ShapeOrientation.EAST_UP);
		ShipEntity ship = TopologyTests.spawn(helper, storage, ORIGIN);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		RemoteControlGameTests.charge(helper, ship, new BlockPos(1, 2, 2));
		Drone first = new Drone(ship, new BlockPos(1, 1, 1), new BlockPos(1, 0, 2));
		Drone other = new Drone(ship, second, new BlockPos(1, 0, 2));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(first.remote(helper).isPowered() && other.remote(helper).isPowered(), "commandes alimentées"))
			.thenExecute(() -> {
				speed(helper, player, first, 2.0);
				add(helper, player, first, reference(first).add(0.0, 50.0, 0.0));
				add(helper, player, other, reference(other).add(0.0, 50.0, 0.0));
				speed(helper, player, other, 2.0);
				engage(helper, player, first);
				helper.assertValueEqual(ship.control().autopilotPos(), first.control(), "première commande engagée");
				engage(helper, player, other);
				helper.assertValueEqual(ship.control().autopilotPos(), other.control(), "seconde commande engagée");
			})
			.thenExecuteAfter(2, () -> {
				try {
					AutopilotData replaced = data(helper, first);
					helper.assertTrue(!replaced.engaged() && replaced.stop().orElse(null) == AutopilotStop.REPLACED, "première coupée : " + replaced);
					helper.assertTrue(data(helper, other).engaged(), "seconde toujours engagée");
					helper.assertValueEqual(ship.control().autopilotPos(), other.control(), "un seul pilote automatique : la seconde");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), ship);
				}
			})
			.thenSucceed();
	}

	// --- Chunks ----------------------------------------------------------------------------------------

	/** Le joueur, dans le niveau du drone, à {@code distance} m à l'horizontale. */
	private static void moveAway(Probe player, Drone drone, double distance) {
		Vec3 at = reference(drone);
		player.teleportTo(at.x + distance, at.y, at.z);
	}

	/**
	 * Équipage loin (2 100 m, au-delà de {@code remote.autopilot_keep_range}) : le drone sous pilote automatique rend ses chunks après
	 * le délai d'un vaisseau inoccupé ; un drone sans propriétaire ne les garde pas non plus, joueur tout près (multijoueur).
	 */
	@GameTest(environment = TICKETS, maxTicks = 300)
	public void releasesTicketWithoutCrewNearby(GameTestHelper helper) {
		Probe player = owner(helper, "far");
		Drone drone = cross(helper, ORIGIN, player);
		Drone ownerless = cross(helper, ORIGIN.offset(0, 8, 0), null);
		helper.startSequence()
			.thenWaitUntil(() -> {
				waitPowered(helper, drone);
				waitPowered(helper, ownerless);
			})
			.thenExecute(() -> {
				for (Drone each : List.of(drone, ownerless)) {
					speed(helper, player, each, 1.0);
					add(helper, player, each, reference(each).add(0.0, 100.0, 0.0));
					engage(helper, player, each);
				}
				helper.assertTrue(com.spacecraft.logic.GridAgent.ownerRequired(helper.getLevel().getServer()), "serveur multijoueur");
				moveAway(player, drone, 2100.0);
			})
			.thenExecuteAfter(SettingEnvironment.REMOTE_UNOCCUPIED_TICKS + 2 * AutopilotTickets.INTERVAL_TICKS + 10, () -> {
				try {
					helper.assertTrue(data(helper, drone).engaged() && data(helper, ownerless).engaged(), "toujours engagés");
					helper.assertTrue(!AutopilotTickets.retains(drone.ship(), helper.getLevel().getGameTime()), "équipage trop loin");
					helper.assertTrue(drone.ship().ticketChunk() == null, "chunks rendus sans équipage à portée");
					helper.assertTrue(!AutopilotTickets.retains(ownerless.ship(), helper.getLevel().getGameTime()), "drone sans propriétaire");
					helper.assertTrue(ownerless.ship().ticketChunk() == null, "drone sans propriétaire : chunks rendus");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship(), ownerless.ship());
				}
			})
			.thenSucceed();
	}

	/** Équipage à 1 900 m (dans les 2 000 m) : le drone sous pilote automatique garde ses chunks ; à 2 100 m, il les rend. */
	@GameTest(environment = TICKETS, maxTicks = 400)
	public void keepsTicketWithCrewWithin2km(GameTestHelper helper) {
		Probe player = owner(helper, "near");
		Drone drone = cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				speed(helper, player, drone, 1.0);
				add(helper, player, drone, reference(drone).add(0.0, 100.0, 0.0));
				engage(helper, player, drone);
				moveAway(player, drone, 1900.0);
			})
			.thenExecuteAfter(SettingEnvironment.REMOTE_UNOCCUPIED_TICKS + 2 * AutopilotTickets.INTERVAL_TICKS + 10, () -> {
				helper.assertTrue(AutopilotTickets.retains(drone.ship(), helper.getLevel().getGameTime()), "équipage à portée");
				helper.assertTrue(drone.ship().ticketChunk() != null, "chunks gardés pour l'équipage à 1 900 m");
				moveAway(player, drone, 2100.0);
			})
			.thenExecuteAfter(SettingEnvironment.REMOTE_UNOCCUPIED_TICKS + 2 * AutopilotTickets.INTERVAL_TICKS + 10, () -> {
				try {
					helper.assertTrue(drone.ship().ticketChunk() == null, "chunks rendus à 2 100 m");
					helper.assertTrue(data(helper, drone).engaged(), "toujours engagé");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	// --- Persistance -------------------------------------------------------------------------------------

	/**
	 * Aller simple A (6 m), B (14 m) : A atteint, le drone est déchargé puis relu de son NBT ; le pilote automatique est toujours
	 * engagé (mode, vitesse, points avec leur dimension, point courant) et le drone relu va jusqu'à B.
	 */
	@GameTest(environment = SPACE, maxTicks = 600)
	public void survivesReload(GameTestHelper helper) {
		Probe player = owner(helper, "reload");
		Drone drone = cross(helper, ORIGIN, player);
		Vec3[] points = new Vec3[2];
		Drone[] reloaded = new Drone[1];
		AutopilotData[] before = new AutopilotData[1];
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				Vec3 start = reference(drone);
				points[0] = start.add(0.0, 6.0, 0.0);
				points[1] = start.add(0.0, 14.0, 0.0);
				speed(helper, player, drone, 7.0);
				add(helper, player, drone, points[0]);
				add(helper, player, drone, points[1]);
				engage(helper, player, drone);
			})
			.thenWaitUntil(() -> helper.assertTrue(data(helper, drone).index() == 1, "vers A : " + where(drone, points[0])))
			.thenExecute(() -> {
				before[0] = data(helper, drone);
				CompoundTag saved = DockingGameTests.save(helper, drone.ship());
				drone.ship().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				ShipEntity ship = DockingGameTests.reload(helper, saved);
				reloaded[0] = new Drone(ship, drone.control(), drone.antenna());
				AutopilotData after = data(helper, reloaded[0]);
				helper.assertValueEqual(after, before[0], "pilote automatique relu à l'identique");
				helper.assertTrue(after.engaged() && after.mode() == AutopilotMode.ONE_WAY && after.speed() == 7.0 && after.index() == 1,
					"engagé, mode, vitesse, point courant : " + after);
				Waypoint second = after.points().get(1);
				helper.assertValueEqual(second.dimension(), helper.getLevel().dimension(), "dimension du point");
				helper.assertTrue(second.position().distanceTo(points[1]) < 0.01, "position du point");
			})
			.thenWaitUntil(() -> helper.assertTrue(!data(helper, reloaded[0]).engaged(), "drone relu en route : " + where(reloaded[0], points[1])))
			.thenExecute(() -> {
				try {
					assertStopped(helper, reloaded[0], AutopilotStop.ARRIVED);
					helper.assertTrue(reference(reloaded[0]).distanceTo(points[1]) <= AutopilotMath.ARRIVAL_RADIUS, "arrivé à B : "
						+ where(reloaded[0], points[1]));
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), reloaded[0].ship());
				}
			})
			.thenSucceed();
	}

	// --- Plafond ---------------------------------------------------------------------------------------

	/**
	 * Plafond de {@value SettingEnvironment#AUTOPILOT_CAP} pilote automatique par propriétaire : un second drone du même propriétaire
	 * est refusé (annoncé) ; un drone sans propriétaire engagé par ce joueur compte pour lui (refusé) ; celui d'un autre propriétaire
	 * passe. Couper le premier libère la place.
	 */
	@GameTest(environment = CAP, maxTicks = 200)
	public void ownerCapRefused(GameTestHelper helper) {
		Probe player = owner(helper, "cap");
		Probe other = owner(helper, "other");
		Drone first = cross(helper, ORIGIN, player);
		Drone second = cross(helper, ORIGIN.offset(0, 8, 0), player);
		Drone ownerless = cross(helper, ORIGIN.offset(0, 16, 0), null);
		Drone foreign = cross(helper, ORIGIN.offset(0, 24, 0), other);
		List<Drone> drones = List.of(first, second, ownerless, foreign);
		helper.startSequence()
			.thenWaitUntil(() -> drones.forEach(drone -> waitPowered(helper, drone)))
			.thenExecute(() -> {
				try {
					for (Drone drone : drones) {
						speed(helper, player, drone, 1.0);
						add(helper, player, drone, reference(drone).add(0.0, 100.0, 0.0));
					}
					engage(helper, player, first);
					player.clearMessages();
					for (Drone refused : List.of(second, ownerless)) {
						helper.assertValueEqual(set(player, refused.remote(helper), RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(true)),
							Outcome.UNCHANGED, "engagement refusé au-delà du plafond");
						helper.assertTrue(!data(helper, refused).engaged() && !refused.ship().control().autopilotEngaged(), "pas engagé");
						RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.autopilot.refused.cap", "plafond annoncé");
					}
					engage(helper, player, foreign);
					helper.assertValueEqual(set(player, first.remote(helper), RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(false)),
						Outcome.CHANGED, "premier coupé");
					engage(helper, player, second);
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player, other), first.ship(), second.ship(), ownerless.ship(), foreign.ship());
				}
			})
			.thenSucceed();
	}

	// --- Liste des points (écran) ------------------------------------------------------------------------

	/**
	 * Points de l'écran : coordonnées tapées aux trois formats (refus annoncés : illisible, hors du niveau) ; point GPS personnel
	 * relu dans le carnet du joueur par son identifiant (autre dimension, inconnu, celui d'un autre joueur ou des coordonnées à la place
	 * de l'identifiant : refusés) ; monter, descendre, retirer, vider ; 32 points au plus ; engagement refusé sans point.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void waypointListEditing(GameTestHelper helper) {
		Probe player = owner(helper, "list");
		Probe stranger = owner(helper, "stranger");
		Drone drone = cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				try {
					RemoteControlBlockEntity remote = drone.remote(helper);
					helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ENGAGED, new ConfigValue.Bool(true)), Outcome.UNCHANGED,
						"sans point : refusé");
					RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.autopilot.refused.no_waypoints", "refus annoncé");
					for (String text : List.of("10 70 -20", "11,71,-21", "GPS:Base:12:72:-22:")) {
						helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(text)), Outcome.CHANGED,
							"format " + text);
					}
					List<Waypoint> points = remote.autopilot().points();
					helper.assertValueEqual(points.size(), 3, "trois points");
					helper.assertTrue(points.get(0).position().equals(new Vec3(10, 70, -20)) && points.get(2).name().equals("Base"), "points lus : "
						+ points);
					// Revue finale, M-4 : le message dit lequel des deux, illisible ou hors du niveau.
					for (String bad : List.of("10 70", "nope")) {
						helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(bad)), Outcome.UNCHANGED,
							"refusé : " + bad);
						RemoteControlGameTests.assertTold(helper, player, RemoteControlBlockEntity.POINT_UNREADABLE, "illisible annoncé : " + bad);
					}
					for (String bad : List.of("0 100000 0", "40000000 70 0")) {
						helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(bad)), Outcome.UNCHANGED,
							"refusé : " + bad);
						RemoteControlGameTests.assertTold(helper, player, RemoteControlBlockEntity.POINT_OUT_OF_LEVEL, "hors du niveau annoncé : " + bad);
					}

					PersonalGpsData book = PersonalGpsData.get(helper.getLevel().getServer());
					PersonalGps mine = gps("Mine", helper.getLevel().dimension(), new Vec3(5.5, 80.0, 6.5));
					PersonalGps nether = gps("Nether", Level.NETHER, new Vec3(1, 70, 1));
					PersonalGps theirs = gps("Theirs", helper.getLevel().dimension(), new Vec3(7, 70, 7));
					helper.assertTrue(book.add(player.getUUID(), mine) && book.add(player.getUUID(), nether) && book.add(stranger.getUUID(), theirs),
						"points des carnets");
					helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_GPS, new ConfigValue.Text(mine.id().toString())),
						Outcome.CHANGED, "point GPS du joueur");
					Waypoint added = remote.autopilot().points().getLast();
					helper.assertTrue(added.name().equals("Mine") && added.position().equals(mine.position()), "relu du carnet : " + added);
					record Refusal(String text, String key) {
					}
					for (Refusal refusal : List.of(new Refusal(nether.id().toString(), "message.spacecraft.autopilot.point.other_dimension"),
						new Refusal(theirs.id().toString(), "message.spacecraft.autopilot.point.unknown"),
						new Refusal(UUID.randomUUID().toString(), "message.spacecraft.autopilot.point.unknown"),
						new Refusal("GPS:Fake:1:2:3:", "message.spacecraft.autopilot.point.unknown"))) {
						helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_GPS, new ConfigValue.Text(refusal.text())),
							Outcome.UNCHANGED, "refusé : " + refusal.text());
						RemoteControlGameTests.assertTold(helper, player, refusal.key(), "refus annoncé : " + refusal.text());
					}
					helper.assertValueEqual(remote.autopilot().points().size(), 4, "quatre points");

					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_UP, 3), Outcome.CHANGED, "monter");
					helper.assertValueEqual(remote.autopilot().points().get(2).name(), "Mine", "monté");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_DOWN, 0), Outcome.CHANGED, "descendre");
					helper.assertTrue(remote.autopilot().points().get(1).position().equals(new Vec3(10, 70, -20)), "descendu");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_UP, 0), Outcome.UNCHANGED, "le premier ne monte pas");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_DOWN, 3), Outcome.UNCHANGED, "le dernier ne descend pas");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_REMOVE, 1), Outcome.CHANGED, "retirer");
					helper.assertValueEqual(remote.autopilot().points().size(), 3, "trois points");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_REMOVE, 7), Outcome.UNCHANGED, "rang inconnu");
					helper.assertValueEqual(op(player, remote, RemoteControlBlockEntity.OP_CLEAR, 0), Outcome.CHANGED, "vider");
					helper.assertTrue(remote.autopilot().points().isEmpty(), "liste vide");
					for (int i = 0; i < AutopilotData.MAX_POINTS; i++) {
						set(player, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text(i + " 70 0"));
					}
					player.clearMessages();
					helper.assertValueEqual(set(player, remote, RemoteControlBlockEntity.FIELD_ADD_TYPED, new ConfigValue.Text("99 70 0")),
						Outcome.UNCHANGED, "au-delà de 32 points");
					RemoteControlGameTests.assertTold(helper, player, "message.spacecraft.autopilot.point.full", "liste pleine annoncée");
					CompoundTag state = remote.screenState();
					helper.assertValueEqual(state.getListOrEmpty(RemoteControlBlockEntity.POINTS_KEY).size(), AutopilotData.MAX_POINTS,
						"points de l'état d'écran");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player, stranger), drone.ship());
				}
			})
			.thenSucceed();
	}

	/**
	 * Revue finale, M-4 : un point tapé refusé dans une action de la barre d'outils ({@code goto}, {@code waypoint_add}, pilote distant)
	 * est dit au joueur dans le chat, précisément (« illisible » ou « hors du niveau »), au lieu de l'avertissement générique de la barre
	 * d'action ; un seul message par refus. Rien n'est ajouté ni engagé.
	 */
	@GameTest(environment = SPACE, maxTicks = 100)
	public void toolbarPointRefusalToldPrecisely(GameTestHelper helper) {
		Probe player = owner(helper, "barPoint");
		Drone drone = cross(helper, ORIGIN, player);
		helper.startSequence()
			.thenWaitUntil(() -> waitPowered(helper, drone))
			.thenExecute(() -> {
				try {
					RemoteControlBlockEntity remote = drone.remote(helper);
					com.spacecraft.logic.ActionTarget.BlockRef self = new com.spacecraft.logic.ActionTarget.BlockRef(remote.blockId());
					record Slot(String action, String text, String key) {
					}
					List<Slot> slots = List.of(new Slot("goto", "nope", RemoteControlBlockEntity.POINT_UNREADABLE),
						new Slot("goto", "0 100000 0", RemoteControlBlockEntity.POINT_OUT_OF_LEVEL),
						new Slot("waypoint_add", "10 70", RemoteControlBlockEntity.POINT_UNREADABLE),
						new Slot("waypoint_add", "40000000 70 0", RemoteControlBlockEntity.POINT_OUT_OF_LEVEL));
					com.spacecraft.logic.ActionList toolbar = com.spacecraft.logic.ActionList.EMPTY;
					for (int i = 0; i < slots.size(); i++) {
						toolbar = toolbar.with(i, Optional.of(new com.spacecraft.logic.ActionSlot(self, slots.get(i).action(),
							new com.spacecraft.logic.ActionArg.Text(slots.get(i).text()))));
					}
					remote.setToolbar(toolbar);
					helper.assertTrue(RemoteControlGameTests.take(player, drone), "prise en main du drone");
					for (int i = 0; i < slots.size(); i++) {
						Slot slot = slots.get(i);
						player.clearMessages();
						com.spacecraft.logic.RateLimits.forget(player);
						com.spacecraft.logic.ToolbarService.Trigger trigger = com.spacecraft.logic.ToolbarService.onTrigger(player,
							new com.spacecraft.network.payload.ToolbarTriggerPayload(drone.ship().getId(), drone.control(), i));
						helper.assertTrue(trigger.outcome() == com.spacecraft.logic.ToolbarService.Outcome.PERFORMED
							&& trigger.result() == ActionService.Result.REFUSED, slot + " : refusé (" + trigger + ")");
						helper.assertTrue(!player.shown("message.spacecraft.toolbar.refused"), slot + " : pas d'avertissement générique ("
							+ player.overlays + ")");
						helper.assertValueEqual(player.messages.size(), 1, slot + " : un seul message (" + player.messages + ")");
						RemoteControlGameTests.assertTold(helper, player, slot.key(), slot.toString());
					}
					helper.assertTrue(remote.autopilot().points().isEmpty() && !remote.autopilot().engaged(), "rien d'ajouté ni d'engagé : "
						+ remote.autopilot());
					helper.assertTrue(RemoteControlGameTests.release(player), "main rendue");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}

	private static PersonalGps gps(String name, net.minecraft.resources.ResourceKey<Level> dimension, Vec3 position) {
		return new PersonalGps(UUID.randomUUID(), name, "", dimension, position, 0x75C9F1, true, 0L, Optional.empty(), Optional.empty());
	}

	private static Outcome op(ServerPlayer player, RemoteControlBlockEntity remote, int op, int index) {
		return set(player, remote, RemoteControlBlockEntity.FIELD_POINTS, new ConfigValue.Ints(new int[] {op, index}));
	}

	// --- Actions de la commande (amendement du lot 5) -----------------------------------------------------

	/**
	 * La commande à distance n'est un panneau actionné par un joueur (action directe) que pendant une session prise depuis elle ;
	 * sans pilote distant (pilote automatique, drone seul), elle agit comme un bloc automatique. Un poste reste direct.
	 */
	@GameTest(environment = RemoteControlGameTests.REMOTE, maxTicks = 100)
	public void remoteControlActsDirectlyOnlyInSession(GameTestHelper helper) {
		Probe player = RemoteControlGameTests.pilot(helper, GameType.SURVIVAL, "direct", false);
		Drone drone = RemoteControlGameTests.slab(helper, player);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(drone.ready(helper), "drone pas prêt"))
			.thenExecute(() -> {
				try {
					Agent.BlockAgent control = new Agent.BlockAgent(drone.remote(helper));
					CockpitBlockEntity seat = TopologyTests.hosted(helper, drone.ship(), RemoteControlGameTests.SEAT, CockpitBlockEntity.class);
					helper.assertTrue(ActionService.isDirect(new Agent.BlockAgent(seat)), "un poste reste direct");
					helper.assertTrue(!ActionService.isDirect(control), "commande sans session : bloc automatique");
					helper.assertTrue(RemoteControlGameTests.take(player, drone), "prise en main");
					helper.assertTrue(ActionService.isDirect(control), "commande en session : actionnée par le joueur");
					helper.assertTrue(RemoteControlGameTests.release(player), "main rendue");
					helper.assertTrue(!ActionService.isDirect(control), "main rendue : bloc automatique");
				} finally {
					RemoteControlGameTests.cleanup(helper, List.of(player), drone.ship());
				}
			})
			.thenSucceed();
	}
}
