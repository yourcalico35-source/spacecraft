package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.ship.GyroscopeBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.test.WheelVehicles.Impacts;
import com.spacecraft.test.WheelVehicles.Lane;
import com.spacecraft.test.WheelVehicles.Plan;
import com.spacecraft.test.WheelVehicles.RoverOptions;
import com.spacecraft.test.WheelVehicles.Vehicle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.joml.Vector3d;

/**
 * GameTests physiques des roues (WHEELS_DESIGN, lot R2, critères A1 à A11 ; A3 révisé), sur de vrais blocs et de vrais véhicules
 * ({@link WheelVehicles} : rover V1, camion V2, porteur V3), lot seul {@code wheels} (gravité active). Chaque test roule sur sa
 * propre piste, loin des structures de test (zone murée de 8 × 8 × 8), chunks forcés pendant le test. Les entrées du pilote sont
 * posées directement ({@code ShipEntity#applyPilotInput}), comme les tests de vol. Chaque test journalise ses mesures
 * ({@code [Wheels]}).
 */
public class WheelGameTests {
	private static final String WHEELS = "spacecraft-test:wheels";
	/** Gravité des tests (m/s²) : celle de l'Overworld au niveau des pistes. */
	private static final double G = 9.81;

	/** Déroulé d'un test sur sa piste : attente des chunks, sol posé, puis le corps une fois par tick jusqu'à {@link #succeed}. */
	static final class Script {
		final GameTestHelper helper;
		final Lane lane;
		final List<Runnable> cleanups = new ArrayList<>();
		private final Consumer<Script> body;
		/** Étape (−1 : chunks pas encore prêts) et ticks écoulés depuis son début. */
		int phase = -1;
		int tick;
		private boolean finished;

		Script(GameTestHelper helper, Lane lane, Consumer<Script> body) {
			this.helper = helper;
			this.lane = lane;
			this.body = body;
			lane.force(true);
			helper.onEachTick(this::step);
		}

		private void step() {
			if (finished) {
				return;
			}
			if (phase < 0) {
				if (!lane.ready()) {
					return;
				}
				lane.floor();
				phase = 0;
				tick = 0;
			}
			try {
				body.accept(this);
			} catch (RuntimeException failure) {
				release();
				finished = true;
				throw failure;
			}
			tick++;
		}

		/** Étape suivante : son premier tick est le prochain. */
		void next() {
			phase++;
			tick = -1;
		}

		void succeed() {
			release();
			finished = true;
			helper.succeed();
		}

		private void release() {
			cleanups.forEach(Runnable::run);
			cleanups.clear();
			lane.release();
		}

		void check(boolean condition, String message, Object... args) {
			if (!condition) {
				helper.fail(String.format(Locale.ROOT, message, args));
			}
		}
	}

	static PilotInput input(float right, float up, float forward) {
		return new PilotInput(right, up, forward, 0.0F, 0.0F, 0.0F);
	}

	static void hold(Vehicle vehicle, PilotInput input) {
		vehicle.ship().applyPilotInput(input, false);
	}

	/** Distance parcourue vers le nord depuis le départ de la piste (centre de masse). */
	static double along(Lane lane, Vehicle vehicle) {
		return lane.z0() - vehicle.ship().getTransform().position().z();
	}

	/** Abscisse de l'avant du châssis le long de la piste (véhicule non tourné). */
	private static double front(Lane lane, Vehicle vehicle) {
		return lane.z0() - vehicle.ship().getTransform().localToWorld(0.0, 0.0, 0.0, new Vector3d()).z;
	}

	/** Écart latéral du centre de masse par rapport à l'axe de la piste. */
	private static double lateral(Lane lane, Vehicle vehicle) {
		return vehicle.ship().getTransform().position().x() - (lane.x0() + 0.5);
	}

	/** Blocs du vaisseau portant une entrée de construction (abîmés), roues {@code wheels} et autres séparément. */
	private static int[] damaged(Vehicle vehicle) {
		int[] counts = new int[2];
		List<BlockPos> wheels = vehicle.plan().wheels();
		vehicle.ship().getStorage().forEachBlock((x, y, z, state) -> {
			BlockPos pos = new BlockPos(x, y, z);
			if (vehicle.ship().getConstructionState(pos) != null) {
				counts[wheels.contains(pos) ? 0 : 1]++;
			}
		});
		return counts;
	}

	/** Point le plus bas des quatre coins du dessous du châssis, au-dessus du sol de la piste (négatif : sous la surface). */
	private static double lowestCorner(Lane lane, Vehicle vehicle) {
		double length = vehicle.plan().storage().bounds().maxZ() + 1;
		double lowest = Double.POSITIVE_INFINITY;
		Vector3d corner = new Vector3d();
		for (int i = 0; i < 4; i++) {
			vehicle.ship().getTransform().localToWorld((i & 1) == 0 ? 0.0 : vehicle.plan().width(), 0.0, (i & 2) == 0 ? 0.0 : length, corner);
			lowest = Math.min(lowest, corner.y - lane.floorY());
		}
		return lowest;
	}

	private static void log(String format, Object... args) {
		SpaceCraft.LOGGER.info("[Wheels] " + String.format(Locale.ROOT, format, args));
	}

	/** Demi-largeur des obstacles du réglage 1×1 : le châssis de 3 et ses roues de part et d'autre, avec de la marge. */
	private static final int FULL_WIDTH = 4;

	/** Vitesse horizontale mesurée entre deux abscisses de l'avant du châssis : à l'entrée, au plus bas, à la sortie, énergie des roues. */
	private static final class Pass {
		final double from;
		final double to;
		double entrySpeed = Double.NaN;
		double minSpeed = Double.POSITIVE_INFINITY;
		double exitSpeed = Double.NaN;
		double wheelEnergyJ;
		int entryTick = -1;
		int exitTick = -1;

		Pass(double from, double to) {
			this.from = from;
			this.to = to;
		}

		/** Un échantillon par tick : abscisse de l'avant, vitesse horizontale, puissance des roues (W). */
		void sample(int tick, double front, double speed, double power) {
			if (exitTick >= 0 || front < from) {
				return;
			}
			if (entryTick < 0) {
				entryTick = tick;
				entrySpeed = speed;
			}
			minSpeed = Math.min(minSpeed, speed);
			wheelEnergyJ += power * 0.05;
			if (front >= to) {
				exitTick = tick;
				exitSpeed = speed;
			}
		}

		boolean done() {
			return exitTick >= 0;
		}

		double seconds() {
			return (exitTick - entryTick) * 0.05;
		}

		/** Vitesse moyenne de l'avant du châssis entre les deux abscisses (m/s). */
		double average() {
			return (to - from) / seconds();
		}
	}

	// --- A1 : repos à plat ----------------------------------------------------------------------------------------------

	/**
	 * A1 : rover posé roues détendues sur un sol plat : hauteur stable à ±0,005 bloc après 2 s, endormi en 3 s au plus, 0 kW ; puis
	 * 6 000 ticks sans aucun choc, sans dégât, avec au plus un réveil.
	 */
	@GameTest(environment = WHEELS, maxTicks = 6400)
	public void roverRestsStillAndSleeps(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 0, 8, 24);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		double[] reference = new double[3];
		int[] sleepTick = {-1};
		int[] wakes = {0};
		boolean[] asleepBefore = {true};
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					impacts[0] = new Impacts(rover[0].ship());
					s.cleanups.add(impacts[0]::close);
					s.next();
				}
				case 1 -> {
					Vehicle r = rover[0];
					if (sleepTick[0] < 0 && r.ship().isAsleep()) {
						sleepTick[0] = s.tick;
					}
					if (s.tick == 40) {
						reference[0] = r.chassisBottom();
					} else if (s.tick > 40) {
						reference[1] = Math.max(reference[1], Math.abs(r.chassisBottom() - reference[0]));
					}
					if (s.tick == 60) {
						s.check(sleepTick[0] >= 0 && sleepTick[0] <= 60, "endormi en 3 s au plus (endormi au tick %d)", sleepTick[0]);
						s.check(reference[1] <= 0.005, "hauteur stable à ±0,005 après 2 s : %.5f", reference[1]);
						s.check(r.wheels() != null && r.wheels().size() == 4, "quatre roues physiques");
						s.check(r.wheels().touchingCount() == 4, "quatre roues au sol : %d", r.wheels().touchingCount());
						s.check(r.wheelPowerKW() == 0.0, "0 kW au repos : %.3f", r.wheelPowerKW());
						for (int i = 0; i < 4; i++) {
							s.check(r.wheel(i).demand() == 0.0, "demande d'énergie nulle au repos (roue %d)", i);
							s.check(r.wheel(i).state() == WheelSuspensionBlockEntity.WheelState.GROUNDED, "roue %d au sol : %s", i, r.wheel(i).state());
						}
						reference[2] = r.chassisBottom() - lane.floorY();
						s.next();
					}
				}
				case 2 -> {
					Vehicle r = rover[0];
					boolean asleep = r.ship().isAsleep();
					if (!asleep && asleepBefore[0]) {
						wakes[0]++;
					}
					asleepBefore[0] = asleep;
					if (s.tick == 6000) {
						int[] damage = damaged(r);
						double drift = Math.abs(r.chassisBottom() - reference[0]);
						s.check(wakes[0] <= 1, "au plus un réveil en 6 000 ticks : %d", wakes[0]);
						s.check(impacts[0].all.isEmpty(), "aucun choc au repos : %d (max %.2f m/s)", impacts[0].all.size(), impacts[0].maxSpeed());
						s.check(damage[0] == 0 && damage[1] == 0, "intégrité inchangée : %d roue(s), %d autre(s) abîmé(s)", damage[0], damage[1]);
						s.check(drift <= 0.005, "hauteur après 6 000 ticks : écart %.5f", drift);
						log("A1 repos : endormi au tick %d, écart de hauteur %.6f (2–3 s) puis %.6f (6 000 ticks), garde au sol %.4f, %d réveil(s), "
							+ "%d choc(s)", sleepTick[0], reference[1], drift, reference[2], wakes[0], impacts[0].all.size());
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A2 : pas de rebond -------------------------------------------------------------------------------------------------

	/**
	 * A2 : chute de 0,5 bloc (roues détendues à 0,5 au-dessus du sol) : rebond au-dessus de la hauteur de repos finale au plus 0,03,
	 * stabilisé (±0,005) en moins de 1,5 s, aucun choc ; puis chute de 2 blocs : aucun dégât.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void roverDropsWithoutBouncing(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 1, 8, 24);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		List<Double> heights = new ArrayList<>();
		double[] values = new double[2];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance() + 0.5);
					impacts[0] = new Impacts(rover[0].ship());
					s.cleanups.add(impacts[0]::close);
					s.next();
				}
				case 1 -> {
					heights.add(rover[0].chassisBottom() - lane.floorY());
					if (s.tick == 80) {
						double rest = heights.getLast();
						int lowest = 0;
						for (int i = 1; i < heights.size(); i++) {
							if (heights.get(i) < heights.get(lowest)) {
								lowest = i;
							}
						}
						double rebound = Double.NEGATIVE_INFINITY;
						for (int i = lowest; i < heights.size(); i++) {
							rebound = Math.max(rebound, heights.get(i) - rest);
						}
						int settled = 0;
						for (int i = 0; i < heights.size(); i++) {
							if (Math.abs(heights.get(i) - rest) > 0.005) {
								settled = i + 1;
							}
						}
						double dip = rest - heights.get(lowest);
						s.check(rebound <= 0.03, "rebond au-dessus du repos final : %.4f", rebound);
						s.check(settled < 30, "stabilisé à ±0,005 en moins de 1,5 s : %d ticks", settled);
						s.check(impacts[0].all.isEmpty(), "aucun choc : %d (max %.2f m/s)", impacts[0].all.size(), impacts[0].maxSpeed());
						log("A2 chute de 0,5 : rebond %.4f, creux %.4f sous le repos final, stabilisé en %d ticks (chute libre comprise), %d choc(s)",
							rebound, dip, settled, impacts[0].all.size());
						values[0] = rest;
						ShipEntity ship = rover[0].ship();
						Vector3d lifted = new Vector3d(ship.getTransform().position()).add(0.0, plan.restClearance() + 2.0 - rest, 0.0);
						ship.setPose(lifted, ship.getTransform().rotation());
						s.next();
					}
				}
				case 2 -> {
					if (s.tick == 100) {
						int[] damage = damaged(rover[0]);
						s.check(damage[0] == 0 && damage[1] == 0, "chute de 2 blocs : aucun dégât (%d roue(s), %d autre(s))", damage[0], damage[1]);
						double rest = rover[0].chassisBottom() - lane.floorY();
						s.check(Math.abs(rest - values[0]) <= 0.01, "revenu à la hauteur de repos : %.4f au lieu de %.4f", rest, values[0]);
						log("A2 chute de 2 : choc le plus fort %.2f m/s (seuil des dégâts 5), aucun dégât", impacts[0].maxSpeed());
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A3 et A9 : ligne droite, énergie ------------------------------------------------------------------------------------

	/**
	 * A3 (révisé) et A9 : rover plein gaz depuis l'arrêt : 14 à 15,5 m/s en 8 s au plus, écart latéral au plus 0,3 bloc, lacet au plus
	 * 2° ; au-delà de 2,5 m/s, 4 × 50 kW (±10 %) ; batterie qui se vide ; croisière à 15 m/s ≈ C_rr·m·g·v (±25 %) ; W relâché, les
	 * amortisseurs l'arrêtent et la consommation retombe à 0.
	 */
	@GameTest(environment = WHEELS, maxTicks = 900)
	public void roverStraightLineAndEnergy(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 2, 6, 190);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		// 0 : départ v, 1 : x de départ, 2 : lacet de départ, 3 : écart max, 4 : lacet max, 5 : tick à 14 m/s, 6 : batterie au départ,
		// 7 : énergie des roues (J), 8 : puissance min, 9 : puissance max (phase de puissance), 10 : vitesse à 8 s, 11 : croisière (somme kW),
		// 12 : ticks de croisière, 13 : vitesse de croisière (somme).
		double[] m = new double[16];
		m[5] = -1;
		m[8] = Double.POSITIVE_INFINITY;
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick == 30) {
						m[0] = along(lane, r);
						m[1] = lateral(lane, r);
						m[2] = r.yaw();
						m[6] = r.storedMWh();
						s.next();
					}
				}
				case 2 -> {
					hold(r, input(0.0F, 0.0F, 1.0F));
					double speed = r.horizontalSpeed();
					double power = r.wheelPowerKW();
					m[3] = Math.max(m[3], Math.abs(lateral(lane, r) - m[1]));
					m[4] = Math.max(m[4], Math.abs(r.yaw() - m[2]));
					m[7] += power * 1000.0 * 0.05;
					if (m[5] < 0 && speed >= 14.0) {
						m[5] = s.tick;
					}
					// Puissance du tick précédent : mesurée entre 3 et 13 m/s (au-delà du coude, sous la vitesse visée).
					if (s.tick > 2 && speed > 3.0 && speed < 13.0) {
						m[8] = Math.min(m[8], power);
						m[9] = Math.max(m[9], power);
					}
					if (s.tick == 160) {
						m[10] = speed;
					}
					if (s.tick > 160 && speed > 14.95) {
						m[11] += power;
						m[12]++;
						m[13] += speed;
					}
					if (s.tick >= 160 && m[12] >= 20) {
						double distance = along(lane, r) - m[0];
						double cruise = m[11] / m[12];
						double cruiseSpeed = m[13] / m[12];
						double expected = 0.015 * r.ship().getMass() * G * cruiseSpeed / 1000.0;
						double drained = (m[6] - r.storedMWh()) * 3.6e9;
						s.check(m[5] >= 0 && m[5] <= 160, "14 m/s en 8 s au plus : tick %.0f", m[5]);
						s.check(m[10] >= 14.0 && m[10] <= 15.5, "vitesse à 8 s dans [14 ; 15,5] : %.3f", m[10]);
						s.check(m[3] <= 0.3, "écart latéral au plus 0,3 bloc : %.4f sur %.1f blocs", m[3], distance);
						s.check(Math.toDegrees(m[4]) <= 2.0, "lacet au plus 2° : %.4f°", Math.toDegrees(m[4]));
						s.check(m[8] >= 180.0 && m[9] <= 220.0, "plein gaz : 4 × 50 kW ±10 %% (%.1f à %.1f kW)", m[8], m[9]);
						s.check(Math.abs(cruise - expected) <= 0.25 * expected, "croisière ≈ C_rr·m·g·v : %.2f kW pour %.2f", cruise, expected);
						s.check(drained >= 0.5 * m[7], "batterie qui se vide : %.0f J tirés pour %.0f J des roues", drained, m[7]);
						log("A3 ligne droite : 14 m/s au tick %.0f, %.3f m/s à 8 s, écart latéral %.4f bloc, lacet %.4f° sur %.1f blocs", m[5], m[10], m[3],
							Math.toDegrees(m[4]), distance);
						log("A9 énergie : plein gaz %.1f à %.1f kW (3–13 m/s), croisière %.2f kW à %.3f m/s (C_rr·m·g·v = %.2f), batterie %.0f J pour "
							+ "%.0f J des roues", m[8], m[9], cruise, cruiseSpeed, expected, drained, m[7]);
						s.next();
					}
				}
				case 3 -> {
					// W relâché : les amortisseurs freinent jusqu'à l'arrêt, sans consommer.
					hold(r, PilotInput.ZERO);
					if (s.tick > 2) {
						s.check(r.wheelPowerKW() == 0.0, "W relâché : 0 kW (%.3f)", r.wheelPowerKW());
					}
					if (r.horizontalSpeed() < 0.05 && s.tick > 5) {
						log("A9 frein des amortisseurs : arrêt en %d ticks", s.tick);
						s.succeed();
					} else {
						s.check(s.tick < 200, "W relâché : arrêt par les amortisseurs attendu (vitesse %.3f)", r.horizontalSpeed());
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A4 : virage -----------------------------------------------------------------------------------------------------------

	/**
	 * Virage mesuré : rayon {@code v / ω} moyen (blocs), vitesse moyenne (m/s), accélération latérale {@code v²/R} (m/s²), roulis maximal,
	 * roues arrière braquées à l'opposé des avant.
	 */
	private record Turn(double radius, double speed, double lateral, double maxTilt, boolean opposite) {
	}

	/**
	 * Virage à droite d'un véhicule lancé à 8 m/s (W tenu) : D et W tenus, mesure pendant 2 s après 0,75 s de mise en braquage.
	 * {@code done} reçoit le résultat ; {@code state} porte l'avancement.
	 */
	private static boolean turn(Script s, Vehicle vehicle, double[] state, Consumer<Turn> done) {
		int tick = (int) state[0]++;
		if (state[1] == 0) {
			hold(vehicle, input(0.0F, 0.0F, 1.0F));
			if (vehicle.horizontalSpeed() >= 8.0 || tick > 120) {
				state[1] = 1;
				state[0] = 0;
			}
			return false;
		}
		hold(vehicle, input(1.0F, 0.0F, 1.0F));
		state[5] = Math.max(state[5], vehicle.tilt());
		if (tick == 10) {
			WheelSet wheels = vehicle.wheels();
			double front = 0.0;
			double rear = 0.0;
			double center = vehicle.ship().getCenterOfMass().z();
			for (int i = 0; i < wheels.size(); i++) {
				if (wheels.spec(i).z() < center) {
					front += wheels.steerAngle(i);
				} else {
					rear += wheels.steerAngle(i);
				}
			}
			state[6] = front * rear < 0.0 ? 1 : 0;
		}
		if (tick >= 15) {
			double omega = Math.abs(vehicle.ship().getAngularVelocity().y());
			state[2] += omega > 1.0e-6 ? vehicle.horizontalSpeed() / omega : 1.0e6;
			state[3]++;
			state[4] += vehicle.horizontalSpeed();
		}
		if (tick == 55) {
			double radius = state[2] / state[3];
			double speed = state[4] / state[3];
			done.accept(new Turn(radius, speed, speed * speed / radius, state[5], state[6] > 0));
			return true;
		}
		return false;
	}

	/** A4 : rover à 8 m/s, D tenu : rayon de 8 à 20 blocs, pas de retournement, roues arrière braquées à l'opposé des avant. */
	@GameTest(environment = WHEELS, maxTicks = 500)
	public void roverTurns(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 3, 30, 70);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		double[] state = new double[8];
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				rover[0] = lane.spawn(plan, -14.0, 2.0, plan.restClearance());
				s.next();
			} else if (s.phase == 1 && s.tick >= 20) {
				turn(s, rover[0], state, result -> {
					log("A4 virage : rayon %.2f blocs à %.2f m/s (accélération latérale %.2f m/s²), roulis max %.2f°, arrière à l'opposé : %b",
						result.radius(), result.speed(), result.lateral(), Math.toDegrees(result.maxTilt()), result.opposite());
					s.check(result.radius() >= 8.0 && result.radius() <= 20.0, "rayon de virage de 8 à 20 blocs : %.2f", result.radius());
					s.check(Math.toDegrees(result.maxTilt()) < 20.0, "pas de retournement : roulis max %.2f°", Math.toDegrees(result.maxTilt()));
					s.check(result.opposite(), "roues arrière braquées à l'opposé des avant");
					s.succeed();
				});
			}
		});
	}

	// --- A5 : freinage -------------------------------------------------------------------------------------------------------

	/** A5 : Espace à 15 m/s : arrêt en 20 blocs au plus, lacet au plus 5°. */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void roverBrakes(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 4, 6, 170);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		double[] start = new double[3];
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick > 20) {
						hold(r, input(0.0F, 0.0F, 1.0F));
					}
					if (r.horizontalSpeed() >= 14.9 || s.tick > 260) {
						s.check(r.horizontalSpeed() >= 14.5, "lancé à 15 m/s : %.3f", r.horizontalSpeed());
						start[0] = along(lane, r);
						start[1] = r.yaw();
						start[2] = r.horizontalSpeed();
						s.next();
					}
				}
				case 2 -> {
					hold(r, input(0.0F, 1.0F, 0.0F));
					if (r.horizontalSpeed() < 0.05 && s.tick > 2) {
						double distance = along(lane, r) - start[0];
						double yaw = Math.toDegrees(Math.abs(r.yaw() - start[1]));
						s.check(distance <= 20.0, "arrêt en 20 blocs au plus : %.2f", distance);
						s.check(yaw <= 5.0, "lacet au plus 5° : %.3f°", yaw);
						log("A5 freinage depuis %.2f m/s : arrêt en %.2f blocs (%d ticks), lacet %.4f°", start[2], distance, s.tick, yaw);
						s.succeed();
					} else {
						s.check(s.tick < 200, "freinage trop long (vitesse %.3f)", r.horizontalSpeed());
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A10 : glace -----------------------------------------------------------------------------------------------------------

	/**
	 * A10 : deux rovers côte à côte lancés à 6 m/s freinent au même endroit, l'un sur la pierre, l'autre sur la glace : distance de
	 * freinage au moins 5 fois plus longue sur la glace.
	 */
	@GameTest(environment = WHEELS, maxTicks = 900)
	public void iceBrakingIsLonger(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 5, 14, 150);
		Plan stonePlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Plan icePlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rovers = new Vehicle[2];
		double[] start = new double[2];
		double[] distance = {-1.0, -1.0};
		boolean[] braking = new boolean[2];
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				// Glace sous la voie de droite à partir de 40 blocs ; la voie de gauche reste en pierre.
				lane.fill(1, 14, 40, 150, 0, Blocks.ICE);
				rovers[0] = lane.spawn(stonePlan, -7.0, 2.0, stonePlan.restClearance());
				rovers[1] = lane.spawn(icePlan, 7.0, 2.0, icePlan.restClearance());
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			for (int i = 0; i < 2; i++) {
				Vehicle r = rovers[i];
				if (!braking[i]) {
					hold(r, input(0.0F, 0.0F, 0.4F));
					// Roues arrière sur la glace (avant à 46 blocs) : freinage.
					if (front(lane, r) >= 46.0) {
						braking[i] = true;
						start[i] = along(lane, r);
						s.check(r.horizontalSpeed() > 5.5, "lancé à 6 m/s : %.3f", r.horizontalSpeed());
					}
				} else if (distance[i] < 0) {
					hold(r, input(0.0F, 1.0F, 0.0F));
					if (r.horizontalSpeed() < 0.05) {
						distance[i] = along(lane, r) - start[i];
					}
				}
			}
			if (distance[0] >= 0 && distance[1] >= 0) {
				s.check(distance[1] >= 5.0 * distance[0], "glace : au moins 5 fois la distance sur pierre (%.2f contre %.2f)", distance[1], distance[0]);
				log("A10 glace : freinage depuis 6 m/s en %.2f blocs sur la pierre, %.2f sur la glace (×%.1f)", distance[0], distance[1],
					distance[1] / distance[0]);
				s.succeed();
			}
			s.check(s.tick < 800, "freinages trop longs : %.2f / %.2f", distance[0], distance[1]);
		});
	}

	/**
	 * Surfaces (WHEELS_DESIGN, « Gravité et environnements ») : deux rovers lancés à 5 m/s en roue libre (amortisseurs coupés), l'un sur
	 * la pierre, l'autre sur du sable des âmes ; en 1 s, le sable des âmes ralentit au moins 5 fois plus ({@code C_rr} + 0,25 × (1 − 0,4)).
	 */
	@GameTest(environment = WHEELS, maxTicks = 300)
	public void soulSandResistsRolling(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 14, 12, 40);
		Plan stonePlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Plan sandPlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rovers = new Vehicle[2];
		double[] start = new double[2];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					lane.fill(1, 12, -16, 40, 0, Blocks.SOUL_SAND);
					rovers[0] = lane.spawn(stonePlan, -6.0, 4.0, stonePlan.restClearance());
					// Le sable des âmes est moins haut qu'un bloc (14/16).
					rovers[1] = lane.spawn(sandPlan, 6.0, 4.0, sandPlan.restClearance() - 0.125);
					s.next();
				}
				case 1 -> {
					if (s.tick == 40) {
						for (int i = 0; i < 2; i++) {
							rovers[i].ship().control().setDampeners(false);
							rovers[i].ship().setVelocity(new Vector3d(0.0, 0.0, -5.0));
						}
						s.next();
					}
				}
				case 2 -> {
					if (s.tick == 1) {
						start[0] = rovers[0].horizontalSpeed();
						start[1] = rovers[1].horizontalSpeed();
					}
					if (s.tick == 21) {
						double stone = start[0] - rovers[0].horizontalSpeed();
						double sand = start[1] - rovers[1].horizontalSpeed();
						log("Surfaces : roue libre depuis 5 m/s, %.4f m/s perdus en 1 s sur la pierre (C_rr·g = %.4f), %.4f sur le sable des âmes "
							+ "(%.4f attendu)", stone, 0.015 * G, sand, (0.015 + 0.25 * 0.6) * G);
						s.check(sand >= 5.0 * stone, "sable des âmes : au moins 5 fois le ralentissement sur la pierre (%.4f contre %.4f)", sand, stone);
						s.check(Math.abs(stone - 0.015 * G) <= 0.25 * 0.015 * G, "roue libre sur la pierre ≈ C_rr·g : %.4f", stone);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A6 : franchissement -----------------------------------------------------------------------------------------------------

	/** Marche de hauteur {@code height} (multiple de 0,5) sur la piste, de {@code u0..u1} en travers, à l'abscisse {@code v}. */
	private static void step(Lane lane, int u0, int u1, int v, double height) {
		lane.raise(u0, u1, v, height);
	}

	/**
	 * A6 (rover) : rampe de dalles sous les traces de roues seulement (marches de 0,5, pente 1:2, vide sous le châssis : la variante de
	 * R2, gardée ; la pleine largeur est dans {@link #roverClimbsSlabRampAtFullWidth}) gravie, toutes roues sur la pente, à 0,75 m/s de
	 * moyenne au moins (le plan visait 2 m/s : hors d'atteinte, voir « Réglage 1×1 » de WHEELS_DESIGN : 0,96 m/s avec 4 × 30 kN pour
	 * 12 t) ; un autre rover, lancé à 3,75 m/s contre une marche d'un bloc, est arrêté sans choc de plus de 5 m/s.
	 */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void roverClimbsSlabsButNotABlock(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 6, 14, 50);
		Plan rampPlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Plan stepPlan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rovers = new Vehicle[2];
		Impacts[] impacts = new Impacts[1];
		// 0 : vitesse min sur la pente, 1 : avant du rover bloqué (max), 2 : tick d'entrée (avant à 15), 3 : énergie des roues sur la
		// pente (J), 4 : dénivelé à l'entrée.
		double[] m = {Double.POSITIVE_INFINITY, 0.0, -1.0, 0.0, 0.0};
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				// Voie de gauche : rampe de dalles sous les deux traces de roues seulement (14 marches de 0,5, pente 1:2, de 10 à 23).
				for (int track : new int[] {-10, -9, -5, -4}) {
					for (int i = 0; i < 14; i++) {
						step(lane, track, track, 10 + i, 0.5 * (i + 1));
					}
				}
				// Voie de droite : marche d'un bloc de 6 à 12.
				for (int v = 6; v <= 12; v++) {
					step(lane, 2, 13, v, 1.0);
				}
				rovers[0] = lane.spawn(rampPlan, -7.0, 2.0, rampPlan.restClearance());
				rovers[1] = lane.spawn(stepPlan, 7.0, 0.0, stepPlan.restClearance());
				impacts[0] = new Impacts(rovers[1].ship());
				s.cleanups.add(impacts[0]::close);
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			Vehicle ramp = rovers[0];
			Vehicle blocked = rovers[1];
			hold(ramp, input(0.0F, 0.0F, 1.0F));
			hold(blocked, input(0.0F, 0.0F, 0.25F));
			double rampFront = front(lane, ramp);
			m[1] = Math.max(m[1], front(lane, blocked));
			// Toutes roues sur la pente : l'avant entre 15 et 21 (roues arrière au-delà de la première marche).
			if (rampFront >= 15.0 && m[2] < 0) {
				m[2] = s.tick;
				m[4] = ramp.chassisBottom();
			}
			if (m[2] >= 0 && rampFront < 21.0) {
				m[0] = Math.min(m[0], ramp.horizontalSpeed());
				m[3] += ramp.wheelPowerKW() * 1000.0 * 0.05;
			}
			if (rampFront >= 21.0 && s.tick >= 120) {
				double seconds = (s.tick - m[2]) * 0.05;
				double average = 6.0 / seconds;
				double rise = ramp.chassisBottom() - m[4];
				double potential = ramp.ship().getMass() * G * rise;
				int[] damage = damaged(blocked);
				log("A6 rover : rampe de dalles 1:2 gravie, 6 blocs toutes roues sur la pente en %.2f s (%.3f m/s de moyenne, %.3f au plus bas), "
					+ "%.0f kJ des roues pour %.0f kJ de potentiel ; marche d'un bloc : arrêté à %.2f, choc max %.2f m/s, %d bloc(s) abîmé(s)",
					seconds, average, m[0], m[3] / 1000.0, potential / 1000.0, m[1], impacts[0].maxSpeed(), damage[0] + damage[1]);
				s.check(average >= 0.75, "rampe de dalles gravie à 0,75 m/s de moyenne au moins : %.3f", average);
				s.check(rise >= 2.5, "dénivelé gravi : %.2f", rise);
				s.check(m[3] >= potential, "gravir coûte au moins l'énergie potentielle : %.0f J pour %.0f J", m[3], potential);
				s.check(m[1] <= 6.3, "marche d'un bloc infranchissable pour la 1×1 : avant à %.2f", m[1]);
				s.check(impacts[0].maxSpeed() <= 5.0, "contre la marche, aucun choc de plus de 5 m/s : %.2f", impacts[0].maxSpeed());
				s.succeed();
			}
			s.check(s.tick < 600, "rampe de dalles non gravie : avant à %.2f", rampFront);
		});
	}

	// --- Réglage 1×1 : franchissement à châssis plat, réglages par défaut ----------------------------------------------------------

	/**
	 * Réglage 1×1 (a) : rover V1 à châssis plat et réglages par défaut, lancé à 5 m/s sur une seule dalle posée au sol sur toute la
	 * largeur du châssis (pas seulement sous les roues) : sa garde au sol par défaut (0,58) est au-dessus de la dalle (0,5), il la
	 * franchit sans s'arrêter, sans choc de plus de 5 m/s et sans aucun dégât.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void roverCrossesASingleSlab(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 16, 8, 40);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		double[] clearance = new double[1];
		// Dalle au bloc 12 ; mesure de l'avant à 11 (1 bloc avant la dalle) jusqu'à 18 (roues arrière à 0,5 au-delà de la dalle).
		Pass pass = new Pass(11.0, 18.0);
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			switch (s.phase) {
				case 0 -> {
					lane.raise(-FULL_WIDTH, FULL_WIDTH, 12, 0.5);
					rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
					impacts[0] = new Impacts(rover[0].ship());
					s.cleanups.add(impacts[0]::close);
					s.next();
				}
				case 1 -> {
					if (s.tick == 20) {
						clearance[0] = r.chassisBottom() - lane.floorY();
						r.ship().setVelocity(new Vector3d(0.0, 0.0, -5.0));
						s.next();
					}
				}
				case 2 -> {
					hold(r, input(0.0F, 0.0F, 1.0F / 3.0F));
					pass.sample(s.tick, front(lane, r), r.horizontalSpeed(), r.wheelPowerKW() * 1000.0);
					if (pass.done()) {
						int[] damage = damaged(r);
						log("Réglage 1×1 (a) : une dalle franchie depuis 5 m/s, garde au sol %.3f ; vitesse %.2f à l'entrée, %.2f au plus bas, %.2f à la "
							+ "sortie ; %.2f s pour 7 blocs ; choc max %.2f m/s (%d choc(s)), %d bloc(s) abîmé(s)", clearance[0], pass.entrySpeed, pass.minSpeed,
							pass.exitSpeed, pass.seconds(), impacts[0].maxSpeed(), impacts[0].all.size(), damage[0] + damage[1]);
						s.check(clearance[0] > 0.5, "garde au sol par défaut au-dessus d'une dalle : %.3f", clearance[0]);
						s.check(pass.minSpeed >= 0.4, "la dalle est franchie sans s'arrêter : %.2f m/s au plus bas", pass.minSpeed);
						s.check(pass.exitSpeed >= 3.0, "vitesse reprise après la dalle : %.2f m/s", pass.exitSpeed);
						s.check(impacts[0].maxSpeed() <= 5.0, "aucun choc de plus de 5 m/s : %.2f", impacts[0].maxSpeed());
						s.check(damage[0] + damage[1] == 0, "aucun dégât : %d roue(s), %d autre(s)", damage[0], damage[1]);
						s.succeed();
					}
					s.check(s.tick < 300, "dalle non franchie : avant à %.2f, %.2f m/s", front(lane, r), r.horizontalSpeed());
				}
				default -> {
				}
			}
		});
	}

	/**
	 * Réglage 1×1 (b) : rover V1 à châssis plat et réglages par défaut sur une rampe de dalles 1:2 pleine largeur (marches de 0,5 sur
	 * toute la largeur du châssis, nez de marche sous le châssis compris) : gravie jusqu'au plateau, toutes roues sur la pente à
	 * 0,75 m/s de moyenne au moins, au prix d'une énergie des roues supérieure au gain d'énergie potentielle.
	 */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void roverClimbsSlabRampAtFullWidth(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 17, 8, 50);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		double[] rise = new double[2];
		// Rampe de 14 marches de 0,5 de 10 à 23, plateau à 7 ; mesure toutes roues sur la pente (l'avant de 15 à 21, comme A6).
		Pass pass = new Pass(15.0, 21.0);
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			if (s.phase == 0) {
				lane.slabRamp(-FULL_WIDTH, FULL_WIDTH, 10, 14, 40);
				rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			hold(r, input(0.0F, 0.0F, 1.0F));
			double front = front(lane, r);
			if (front >= pass.from && !pass.done()) {
				if (pass.entryTick < 0) {
					rise[0] = r.chassisBottom();
				}
				rise[1] = r.chassisBottom();
			}
			pass.sample(s.tick, front, r.horizontalSpeed(), r.wheelPowerKW() * 1000.0);
			if (pass.done() && front >= 30.0 && r.chassisBottom() - lane.floorY() >= 6.4) {
				double gained = rise[1] - rise[0];
				double potential = r.ship().getMass() * G * gained;
				log("Réglage 1×1 (b) : rampe de dalles 1:2 pleine largeur gravie, 6 blocs toutes roues sur la pente en %.2f s (%.3f m/s de moyenne, "
					+ "%.3f au plus bas), %.0f kJ des roues pour %.0f kJ de potentiel ; sur le plateau à %.2f", pass.seconds(), pass.average(),
					pass.minSpeed, pass.wheelEnergyJ / 1000.0, potential / 1000.0, r.chassisBottom() - lane.floorY());
				s.check(pass.average() >= 0.75, "rampe de dalles gravie à 0,75 m/s de moyenne au moins : %.3f", pass.average());
				s.check(gained >= 2.5, "dénivelé gravi : %.2f", gained);
				s.check(pass.wheelEnergyJ >= potential, "gravir coûte au moins l'énergie potentielle : %.0f J pour %.0f J", pass.wheelEnergyJ, potential);
				s.succeed();
			}
			s.check(s.tick < 600, "rampe de dalles non gravie : avant à %.2f, bas du châssis à %.2f", front, r.chassisBottom() - lane.floorY());
		});
	}

	/**
	 * Réglage 1×1 (c), limite connue : le même rover, réglages par défaut, sur un escalier de blocs d'escalier vanilla (marches de 0,5
	 * sur 0,5, pente de 45°) pleine largeur ne le gravit pas. Il monte les premières marches, puis cale environ trois blocs après le
	 * pied (roues arrière au pied de l'escalier, marche de la hauteur du rayon) sans choc de plus de 5 m/s ni dégât, et y reste tant que
	 * le pilote pousse. Pourquoi, en chiffres : voir « Réglage 1×1 » de WHEELS_DESIGN (adhérence μ = 0,8 contre tan 45° = 1 : il faudrait
	 * μ·m·g·cos 45° = 67 kN pour m·g·sin 45° = 84 kN ; et même avec une adhérence suffisante, force et garde au sol manquent). Le test fige
	 * la limite : à inverser le jour où la 1×1 franchira les escaliers.
	 */
	@GameTest(environment = WHEELS, maxTicks = 500)
	public void roverStallsOnVanillaStairs(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 18, 8, 50);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		// 0 : avant le plus loin, 1 : puissance max (kW), 2 : tick où l'avant dépasse 11,5 (début de montée).
		double[] m = {0.0, 0.0, -1.0};
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			if (s.phase == 0) {
				// Six blocs d'escalier (pied au bloc 10, marches de 0,5 sur 0,5), puis plateau à 6 blocs.
				lane.stairs(Blocks.OAK_STAIRS, -FULL_WIDTH, FULL_WIDTH, 10, 6, 40);
				rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
				impacts[0] = new Impacts(rover[0].ship());
				s.cleanups.add(impacts[0]::close);
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			if (s.tick == 20) {
				// Même vitesse d'abordage que la dalle (a) : 5 m/s, puis plein gaz dès que l'avant est à un bloc du pied.
				r.ship().setVelocity(new Vector3d(0.0, 0.0, -5.0));
			}
			double front = front(lane, r);
			hold(r, input(0.0F, 0.0F, front >= 9.0 ? 1.0F : 1.0F / 3.0F));
			m[0] = Math.max(m[0], front);
			m[1] = Math.max(m[1], r.wheelPowerKW());
			if (m[2] < 0 && front >= 11.5) {
				m[2] = s.tick;
			}
			if (s.tick == 300) {
				double weight = r.ship().getMass() * G;
				int[] damage = damaged(r);
				log("Réglage 1×1 (c) : escalier vanilla 45° : le rover cale à %.2f (pied à 10, plateau à 16), %.2f m/s, %d ticks après le début de la montée, "
					+ "%.0f kW au plus ; m·g·sin 45° = %.0f kN à fournir, adhérence μ·m·g·cos 45° = %.0f kN (μ = 0,8), force motrice 4 × 30 = 120 kN ; "
					+ "choc max %.2f m/s, %d bloc(s) abîmé(s)", m[0], r.horizontalSpeed(), s.tick - (int) m[2], m[1], weight * Math.sin(Math.PI / 4.0) / 1000.0,
					0.8 * weight * Math.cos(Math.PI / 4.0) / 1000.0, impacts[0].maxSpeed(), damage[0] + damage[1]);
				s.check(m[0] >= 11.5, "il monte au moins les premières marches : avant à %.2f", m[0]);
				s.check(m[0] <= 14.5, "limite connue : l'escalier de 45° n'est pas gravi (avant à %.2f, plateau à 16)", m[0]);
				s.check(r.horizontalSpeed() <= 0.5, "calé sur l'escalier : %.2f m/s", r.horizontalSpeed());
				s.check(m[1] <= 200.0, "puissance bornée à 4 × 50 kW : %.1f kW", m[1]);
				s.check(impacts[0].maxSpeed() <= 5.0, "aucun choc de plus de 5 m/s : %.2f", impacts[0].maxSpeed());
				s.check(damage[0] + damage[1] == 0, "aucun dégât : %d roue(s), %d autre(s)", damage[0], damage[1]);
				s.succeed();
			}
		});
	}

	/**
	 * Réglage 1×1 (d) : le même rover, sur toute la largeur, contre une marche d'un bloc plein (au-delà de ce que la 1×1 franchit :
	 * 0,59) : toujours arrêté, sans choc de plus de 5 m/s ni dégât, et il y reste tant que le pilote pousse.
	 */
	@GameTest(environment = WHEELS, maxTicks = 500)
	public void roverIsStoppedByAFullBlock(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 19, 8, 40);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		double[] m = new double[3];
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			if (s.phase == 0) {
				for (int v = 8; v <= 14; v++) {
					lane.raise(-FULL_WIDTH, FULL_WIDTH, v, 1.0);
				}
				rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
				impacts[0] = new Impacts(rover[0].ship());
				s.cleanups.add(impacts[0]::close);
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			hold(r, input(0.0F, 0.0F, 0.25F));
			double front = front(lane, r);
			m[0] = Math.max(m[0], front);
			m[1] = Math.max(m[1], r.horizontalSpeed());
			if (s.tick == 200) {
				int[] damage = damaged(r);
				log("Réglage 1×1 (d) : marche d'un bloc plein : arrêté à %.2f (marche à 8), vitesse max %.2f m/s, choc max %.2f m/s (%d choc(s)), "
					+ "%d bloc(s) abîmé(s), vitesse finale %.3f", m[0], m[1], impacts[0].maxSpeed(), impacts[0].all.size(), damage[0] + damage[1],
					r.horizontalSpeed());
				s.check(m[0] <= 8.3, "marche d'un bloc infranchissable pour la 1×1 : avant à %.2f", m[0]);
				s.check(front >= 7.5 && r.horizontalSpeed() <= 0.3, "arrêté contre la marche : avant à %.2f, %.3f m/s", front, r.horizontalSpeed());
				s.check(impacts[0].maxSpeed() <= 5.0, "aucun choc de plus de 5 m/s : %.2f", impacts[0].maxSpeed());
				s.check(damage[0] + damage[1] == 0, "aucun dégât : %d roue(s), %d autre(s)", damage[0], damage[1]);
				s.succeed();
			}
		});
	}

	/** A6 (camion) et A9 : le camion monte un escalier de marches d'un bloc (pente 1:2) ; plein gaz, 4 × 150 kW (±10 %). */
	@GameTest(environment = WHEELS, maxTicks = 700)
	public void truckClimbsBlockStairs(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 7, 10, 80);
		Plan plan = WheelVehicles.truck();
		Vehicle[] truck = new Vehicle[1];
		double[] power = {0.0};
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				for (int k = 1; k <= 3; k++) {
					for (int v = 18 + 2 * (k - 1); v < 18 + 2 * k; v++) {
						step(lane, -10, 10, v, k);
					}
				}
				for (int v = 24; v <= 80; v++) {
					step(lane, -10, 10, v, 3.0);
				}
				truck[0] = lane.spawn(plan, 0.0, 6.0, plan.restClearance());
				s.next();
				return;
			}
			if (s.tick < 30) {
				return;
			}
			Vehicle t = truck[0];
			hold(t, input(0.0F, 0.0F, 1.0F));
			if (front(lane, t) < 16.0) {
				power[0] = Math.max(power[0], t.wheelPowerKW());
			}
			double climbed = t.chassisBottom() - lane.floorY();
			if (front(lane, t) >= 40.0 && climbed >= 3.5) {
				s.check(power[0] >= 540.0 && power[0] <= 660.0, "camion plein gaz : 4 × 150 kW ±10 %% (%.1f kW)", power[0]);
				log("A6 camion : escalier de marches d'un bloc monté en %d ticks (bas du châssis à %.2f) ; A9 : %.1f kW plein gaz", s.tick, climbed,
					power[0]);
				s.succeed();
			}
			s.check(s.tick < 600, "escalier non monté : avant à %.2f, bas du châssis à %.2f", front(lane, t), climbed);
		});
	}

	/**
	 * A6 (porteur) et A9 : le porteur franchit une marche de 1,5 bloc ; plein gaz, plus de puissance que le camion, mais pas plus que son
	 * petit réacteur (1,5 MW pour 6 × 450 kW demandés : la propulsion ne crée pas d'énergie). Puis, endormi sur le plateau, il se
	 * réveille quand on retire le bloc sous une roue, à plus d'un bloc sous son châssis (bornes avec les roues).
	 */
	@GameTest(environment = WHEELS, maxTicks = 1000)
	public void carrierClimbsStepAndAHalf(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 8, 14, 90);
		Plan plan = WheelVehicles.carrier();
		Vehicle[] carrier = new Vehicle[1];
		// 0 : puissance des roues au plus, 1 : puissance au plus sur le plat lancé (au-delà du coude), 2 : facteur d'énergie au plus bas.
		double[] power = {0.0, 0.0, 1.0};
		new Script(helper, lane, s -> {
			Vehicle c = carrier[0];
			switch (s.phase) {
				case 0 -> {
					for (int v = 26; v <= 90; v++) {
						step(lane, -14, 14, v, 1.5);
					}
					carrier[0] = lane.spawn(plan, 0.0, 12.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick < 30) {
						return;
					}
					hold(c, input(0.0F, 0.0F, 1.0F));
					power[0] = Math.max(power[0], c.wheelPowerKW());
					if (front(lane, c) < 24.0 && c.horizontalSpeed() > 3.0 && s.tick > 40) {
						power[1] = Math.max(power[1], c.wheelPowerKW());
						power[2] = Math.min(power[2], c.wheels().energy());
					}
					double climbed = c.chassisBottom() - lane.floorY();
					if (front(lane, c) >= 48.0 && climbed >= 1.5 + 1.6) {
						log("A6 porteur : marche de 1,5 bloc franchie en %d ticks (bas du châssis à %.2f) ; A9 : %.1f kW au plus, %.1f kW sur le plat "
							+ "lancé (réacteur 1 500 kW, facteur d'énergie %.3f)", s.tick, climbed, power[0], power[1], power[2]);
						s.check(power[0] > 660.0, "porteur plein gaz : plus que le camion (%.1f kW)", power[0]);
						s.check(power[1] <= 1500.0 * 1.1, "la propulsion ne dépasse pas ce que fournit le réacteur : %.1f kW", power[1]);
						s.next();
					} else {
						s.check(s.tick < 700, "marche de 1,5 non franchie : avant à %.2f, bas du châssis à %.2f", front(lane, c), climbed);
					}
				}
				case 2 -> {
					hold(c, PilotInput.ZERO);
					if (c.ship().isAsleep()) {
						// Dalle sous la roue avant gauche (à plus d'un bloc sous le châssis) : retirée, le porteur doit se réveiller.
						Vector3d wheel = c.ship().getTransform().localToWorld(-0.875, -2.0, 2.5, new Vector3d());
						BlockPos below = BlockPos.containing(wheel.x, lane.floorY() + 1.25, wheel.z);
						s.check(c.ship().getWorldBounds().minY < lane.floorY() + 1.6, "bornes monde avec les roues : bas à %.2f",
							c.ship().getWorldBounds().minY - lane.floorY());
						helper.getLevel().setBlock(below, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
						s.next();
					} else {
						s.check(s.tick < 300, "porteur arrêté et endormi attendu");
					}
				}
				case 3 -> {
					if (s.tick == 2) {
						s.check(!c.ship().isAsleep(), "réveillé quand on creuse sous une roue");
						log("A6 porteur : réveillé en creusant sous une roue (bornes monde avec les roues)");
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A7 : maintien en pente ----------------------------------------------------------------------------------------------------

	/**
	 * A7 : sur une rampe 1:2, pilote parti (aucune entrée), amortisseurs actifs : le rover s'arrête, glisse de 0,05 bloc au plus puis
	 * s'endort ; frein à main : garé en 1 s au plus, immobile à 0,01 bloc en 30 s, 0 kW ; frein à main relâché : il repart et tient
	 * encore (amortisseurs) ; amortisseurs coupés : il descend.
	 */
	@GameTest(environment = WHEELS, maxTicks = 1600)
	public void roverHoldsSlope(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 9, 8, 40);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Vector3d[] mark = {new Vector3d()};
		double[] m = new double[4];
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			switch (s.phase) {
				case 0 -> {
					for (int i = 0; i < 14; i++) {
						step(lane, -8, 8, 10 + i, 0.5 * (i + 1));
					}
					for (int v = 24; v <= 40; v++) {
						step(lane, -8, 8, v, 7.0);
					}
					rover[0] = lane.spawn(plan, 0.0, 2.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick < 20) {
						return;
					}
					// Monte jusqu'au milieu de la rampe (roues arrière dessus), puis le pilote lâche tout.
					hold(r, input(0.0F, 0.0F, 1.0F));
					if (front(lane, r) >= 18.0) {
						s.next();
					}
					s.check(s.tick < 300, "rampe non atteinte : avant à %.2f", front(lane, r));
				}
				case 2 -> {
					hold(r, PilotInput.ZERO);
					if (m[0] == 0.0 && r.horizontalSpeed() < 0.05 && s.tick > 5) {
						m[0] = 1.0;
						mark[0].set(r.ship().getTransform().position());
					}
					if (m[0] > 0.0 && r.ship().isAsleep()) {
						double drift = new Vector3d(r.ship().getTransform().position()).distance(mark[0]);
						s.check(drift <= 0.05, "pilote parti, amortisseurs : glissement de 0,05 au plus avant le sommeil (%.4f)", drift);
						log("A7 amortisseurs, pilote parti : arrêté puis endormi en %d ticks, glissement %.5f bloc, pente %.1f°", s.tick, drift,
							Math.toDegrees(r.tilt()));
						WheelService.toggleHandbrake(r.ship());
						s.check(r.ship().control().handbrake(), "frein à main serré");
						mark[0].set(r.ship().getTransform().position());
						s.next();
					}
					s.check(s.tick < 200, "rover arrêté et endormi attendu sur la rampe (vitesse %.3f)", r.horizontalSpeed());
				}
				case 3 -> {
					if (m[1] == 0.0) {
						if (r.ship().isParked()) {
							m[1] = s.tick;
							s.check(s.tick <= 20, "garé en 1 s au plus : %d ticks", s.tick);
						} else {
							s.check(s.tick < 20, "frein à main sur la rampe : garé en 1 s au plus attendu");
						}
						return;
					}
					double drift = new Vector3d(r.ship().getTransform().position()).distance(mark[0]);
					m[2] = Math.max(m[2], drift);
					s.check(r.ship().getMotionState() == ShipEntity.MotionState.PARKED, "reste garé au frein à main");
					for (int i = 0; i < 4; i++) {
						s.check(r.wheel(i).demand() == 0.0, "garé : 0 kW (roue %d)", i);
					}
					if (s.tick == m[1] + 600) {
						s.check(m[2] <= 0.01, "frein à main : 0,01 bloc au plus en 30 s (%.6f)", m[2]);
						log("A7 frein à main : garé en %.0f ticks, déplacement %.7f bloc en 30 s, 0 kW", m[1], m[2]);
						// Revérification de ce qui le tient (comme au chargement, WheelCast#contact) : ses roues touchent, il reste garé.
						r.ship().wakeUp();
					}
					if (s.tick >= m[1] + 603) {
						WheelService.toggleHandbrake(r.ship());
						mark[0].set(r.ship().getTransform().position());
						s.next();
					}
				}
				case 4 -> {
					if (s.tick == 2) {
						s.check(!r.ship().isParked(), "frein à main relâché : le rover n'est plus garé");
					}
					if (s.tick > 2 && r.ship().isAsleep()) {
						double drift = new Vector3d(r.ship().getTransform().position()).distance(mark[0]);
						s.check(drift <= 0.05, "relâché, amortisseurs : 0,05 au plus puis endormi (%.4f)", drift);
						log("A7 frein à main relâché : tient par les amortisseurs, glissement %.5f, endormi en %d ticks", drift, s.tick);
						r.ship().control().setDampeners(false);
						r.ship().wakeUp();
						mark[0].set(r.ship().getTransform().position());
						s.next();
					}
					s.check(s.tick < 200, "relâché : rover endormi attendu");
				}
				case 5 -> {
					if (s.tick == 60) {
						// Descendre la rampe, c'est reculer vers le sud (l'avant regarde le haut de la pente).
						double backwards = (lane.z0() - mark[0].z()) - along(lane, r);
						s.check(backwards > 0.5, "amortisseurs coupés : il descend la pente (%.3f bloc)", backwards);
						log("A7 amortisseurs coupés : descend de %.2f blocs en 3 s", backwards);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A8 : pas de traversée ---------------------------------------------------------------------------------------------------

	/**
	 * A8 : chute de 10 blocs (≈ 14 m/s) : aucun coin du châssis à plus de 0,05 sous la surface ; les chocs portent sur les blocs de
	 * suspension (l'armure reste intacte) ; le rover finit sur ses roues.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void roverDropsTenBlocksWithoutTunneling(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 10, 8, 24);
		Plan plan = WheelVehicles.rover(RoverOptions.PLAIN);
		Vehicle[] rover = new Vehicle[1];
		Impacts[] impacts = new Impacts[1];
		double[] m = {Double.POSITIVE_INFINITY, 0.0};
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance() + 10.0);
				impacts[0] = new Impacts(rover[0].ship());
				s.cleanups.add(impacts[0]::close);
				s.next();
				return;
			}
			Vehicle r = rover[0];
			m[0] = Math.min(m[0], lowestCorner(lane, r));
			m[1] = Math.max(m[1], -r.ship().getVelocity().y());
			if (s.tick == 120) {
				double onWheels = r.chassisBottom() - lane.floorY();
				double total = 0.0;
				double onWheelBlocks = 0.0;
				for (ShipImpact impact : impacts[0].all) {
					total += impact.impulse();
					BlockPos local = BlockPos.containing(impact.localPoint());
					if (plan.wheels().contains(local)) {
						onWheelBlocks += impact.impulse();
					}
				}
				int[] damage = damaged(r);
				s.check(m[0] >= -0.05, "aucun point de coque à plus de 0,05 sous la surface : %.4f", m[0]);
				s.check(damage[1] == 0, "armure intacte : %d bloc(s) abîmé(s) hors suspensions", damage[1]);
				s.check(total <= 0.0 || onWheelBlocks >= 0.99 * total, "chocs sur les suspensions : %.0f N·s sur %.0f", onWheelBlocks, total);
				s.check(onWheels > 0.15, "le rover finit sur ses roues : bas du châssis à %.3f", onWheels);
				log("A8 chute de 10 blocs à %.2f m/s : coin le plus bas %.4f au-dessus du sol, %.1f %% de l'impulsion des chocs sur les suspensions "
					+ "(%d choc(s), max %.2f m/s), %d suspension(s) abîmée(s), armure intacte, bas du châssis au repos %.3f", m[1], m[0],
					total > 0.0 ? 100.0 * onWheelBlocks / total : 100.0, impacts[0].all.size(), impacts[0].maxSpeed(), damage[0], onWheels);
				s.succeed();
			}
		});
	}

	// --- A9 : sans énergie --------------------------------------------------------------------------------------------------------

	/** A9 : rover sans batterie : W ne le fait pas avancer, hauteur à ±0,02, état « sans énergie » ; lancé à 4 m/s, Espace l'arrête. */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void roverWithoutPowerOnlyBrakes(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 11, 6, 40);
		Plan plan = WheelVehicles.rover(new RoverOptions(false, false, false));
		Vehicle[] rover = new Vehicle[1];
		double[] m = new double[4];
		new Script(helper, lane, s -> {
			Vehicle r = rover[0];
			switch (s.phase) {
				case 0 -> {
					rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick == 40) {
						m[0] = r.chassisBottom();
						m[1] = along(lane, r);
						s.next();
					}
				}
				case 2 -> {
					hold(r, input(0.0F, 0.0F, 1.0F));
					m[2] = Math.max(m[2], Math.abs(r.chassisBottom() - m[0]));
					if (s.tick == 40) {
						double moved = Math.abs(along(lane, r) - m[1]);
						s.check(moved < 0.05, "sans énergie, W : pas de propulsion (%.4f bloc)", moved);
						s.check(m[2] <= 0.02, "sans énergie : hauteur à ±0,02 (%.4f)", m[2]);
						s.check(r.wheelPowerKW() == 0.0, "sans énergie : 0 kW");
						s.check(r.wheel(0).state() == WheelSuspensionBlockEntity.WheelState.NO_POWER, "état « sans énergie » : %s", r.wheel(0).state());
						log("A9 sans énergie : déplacement %.5f bloc sous W, hauteur ±%.5f, état %s", moved, m[2], r.wheel(0).state());
						r.ship().setVelocity(new Vector3d(0.0, 0.0, -4.0));
						m[3] = along(lane, r);
						s.next();
					}
				}
				case 3 -> {
					hold(r, input(0.0F, 1.0F, 0.0F));
					if (s.tick > 2 && r.horizontalSpeed() < 0.05) {
						double distance = along(lane, r) - m[3];
						s.check(distance < 3.0, "sans énergie, les freins tiennent : arrêt en %.2f blocs", distance);
						log("A9 sans énergie : lancé à 4 m/s, freiné en %.2f blocs (%d ticks)", distance, s.tick);
						s.succeed();
					}
					s.check(s.tick < 80, "sans énergie : freinage attendu (vitesse %.3f)", r.horizontalSpeed());
				}
				default -> {
				}
			}
		});
	}

	// --- Groupes ------------------------------------------------------------------------------------------------------------------

	/**
	 * Groupe (WHEELS_DESIGN, décision sur les groupes) : un rover tracteur attelé par connecteur à une remorque à quatre roues. Le corps
	 * du groupe porte les huit roues ; seules celles du membre de commande (le tracteur, qui a le poste) propulsent : W fait avancer le
	 * groupe, les roues de la remorque roulent libres et ne demandent rien.
	 */
	@GameTest(environment = WHEELS, maxTicks = 400)
	public void trailerWheelsCarryButOnlyTractorDrives(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 15, 6, 60);
		Plan tractorPlan = WheelVehicles.tractor();
		Plan trailerPlan = WheelVehicles.trailer();
		Vehicle[] train = new Vehicle[2];
		double[] start = new double[1];
		new Script(helper, lane, s -> {
			switch (s.phase) {
				case 0 -> {
					train[0] = lane.spawn(tractorPlan, 0.0, 12.0, tractorPlan.restClearance());
					train[1] = lane.spawn(trailerPlan, 0.0, 7.0, trailerPlan.restClearance());
					s.next();
				}
				case 1 -> {
					if (s.tick == 3) {
						s.check(DockingTests.docking(helper).lockForTests(train[0].ship(), WheelVehicles.HITCH_ROVER, train[1].ship(),
							WheelVehicles.HITCH_TRAILER) == com.spacecraft.ship.dock.DockingService.LockResult.LOCKED, "attelage verrouillé");
					}
					if (s.tick > 3 && train[0].ship().dock().cluster() != null && s.tick >= 30) {
						start[0] = along(lane, train[0]);
						s.next();
					}
					s.check(s.tick < 100, "groupe attendu après le verrouillage");
				}
				case 2 -> {
					hold(train[0], input(0.0F, 0.0F, 1.0F));
					if (s.tick == 40) {
						ShipEntity frame = train[0].ship().dock().frame(train[0].ship());
						WheelSet wheels = frame.getCollisionBody().wheels();
						s.check(wheels != null && wheels.size() == 8, "le corps du groupe porte les huit roues : %s", wheels == null ? "aucune" : wheels.size());
						int driven = 0;
						int touching = 0;
						for (int i = 0; i < wheels.size(); i++) {
							ShipEntity owner = frame.getCollisionBody().parts().get(wheels.spec(i).part()).owner();
							boolean tractor = owner == train[0].ship();
							s.check(wheels.spec(i).propulsion() == tractor, "seules les roues du tracteur propulsent (roue %d)", i);
							s.check(tractor ? wheels.mode(i) == com.spacecraft.ship.wheel.WheelDrive.Mode.MOTOR
								: wheels.mode(i) == com.spacecraft.ship.wheel.WheelDrive.Mode.FREE, "mode de la roue %d : %s", i, wheels.mode(i));
							driven += tractor ? 1 : 0;
							touching += wheels.touching(i) ? 1 : 0;
						}
						for (int i = 0; i < 4; i++) {
							s.check(train[1].wheel(i).demand() == 0.0, "roue de remorque sans demande d'énergie (%d)", i);
							s.check(train[0].wheel(i).demand() > 0.0, "roue du tracteur qui consomme (%d)", i);
						}
						double moved = along(lane, train[0]) - start[0];
						double gap = along(lane, train[0]) - along(lane, train[1]);
						s.check(touching == 8, "les huit roues portent : %d", touching);
						s.check(moved > 3.0, "le groupe avance : %.2f blocs", moved);
						log("Groupe tracteur + remorque : %d roues sur le corps, %d motrices, %d au sol, %.2f blocs en 2 s, écart des centres %.3f, "
							+ "%.1f kW", wheels.size(), driven, touching, moved, gap, wheels.totalPower() / 1000.0);
						s.succeed();
					}
				}
				default -> {
				}
			}
		});
	}

	// --- A11 : coexistence ----------------------------------------------------------------------------------------------------------

	/**
	 * A11 : rover à propulseurs de sustentation posé sur ses roues : les amortisseurs ne compensent pas la gravité (les roues portent le
	 * poids), propulseurs à 0 kW au repos, et il s'endort.
	 */
	@GameTest(environment = WHEELS, maxTicks = 300)
	public void liftThrustersIdleOnWheels(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 12, 6, 24);
		Plan plan = WheelVehicles.rover(new RoverOptions(true, false, true));
		Vehicle[] rover = new Vehicle[1];
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				rover[0] = lane.spawn(plan, 0.0, 4.0, plan.restClearance());
				s.next();
				return;
			}
			Vehicle r = rover[0];
			if (s.tick == 80) {
				double thrusterDemand = 0.0;
				for (SEBlockEntity blockEntity : r.ship().blockEntityHost().blockEntities()) {
					if (blockEntity instanceof ThrusterBlockEntity thruster) {
						thrusterDemand += thruster.demand();
					}
				}
				double clearance = r.chassisBottom() - lane.floorY();
				s.check(r.ship().isAsleep(), "posé sur ses roues, le rover s'endort");
				s.check(thrusterDemand == 0.0, "propulseurs à 0 kW au repos : %.4f MW", thrusterDemand);
				s.check(clearance < plan.restClearance() - 0.05, "les roues portent le poids (suspension comprimée) : bas du châssis à %.3f", clearance);
				log("A11 propulseurs de sustentation au repos sur roues : %.4f MW, bas du châssis %.4f (détendu %.2f), endormi", thrusterDemand,
					clearance, plan.restClearance());
				s.succeed();
			}
		});
	}

	/** A11 : même virage à 8 m/s avec un gyroscope allumé et avec le même gyroscope éteint : rayons à ±20 %. */
	@GameTest(environment = WHEELS, maxTicks = 500)
	public void gyroscopeDoesNotStopTurning(GameTestHelper helper) {
		Lane lane = Lane.of(helper, 13, 44, 70);
		Plan withPlan = WheelVehicles.rover(new RoverOptions(true, true, false));
		Plan withoutPlan = WheelVehicles.rover(new RoverOptions(true, true, false));
		Vehicle[] rovers = new Vehicle[2];
		double[][] states = new double[2][8];
		Turn[] results = new Turn[2];
		new Script(helper, lane, s -> {
			if (s.phase == 0) {
				rovers[0] = lane.spawn(withPlan, -30.0, 2.0, withPlan.restClearance());
				rovers[1] = lane.spawn(withoutPlan, 8.0, 2.0, withoutPlan.restClearance());
				for (SEBlockEntity blockEntity : rovers[1].ship().blockEntityHost().blockEntities()) {
					if (blockEntity instanceof GyroscopeBlockEntity gyroscope) {
						gyroscope.setEnabled(false);
					}
				}
				s.next();
				return;
			}
			if (s.tick < 20) {
				return;
			}
			for (int i = 0; i < 2; i++) {
				int index = i;
				if (results[i] == null) {
					turn(s, rovers[i], states[i], result -> results[index] = result);
				}
			}
			if (results[0] != null && results[1] != null) {
				double ratio = results[0].radius() / results[1].radius();
				s.check(Math.abs(ratio - 1.0) <= 0.2, "rayon avec gyroscope à ±20 %% du rayon sans : %.2f contre %.2f", results[0].radius(),
					results[1].radius());
				log("A11 virage à 8 m/s : rayon %.2f avec gyroscope, %.2f sans (rapport %.3f), roulis max %.2f° / %.2f°", results[0].radius(),
					results[1].radius(), ratio, Math.toDegrees(results[0].maxTilt()), Math.toDegrees(results[1].maxTilt()));
				s.succeed();
			}
		});
	}

	// --- Adhérence en virage (WHEELS_DESIGN, « Adhérence en virage (2026-10-29) ») ---------------------------------------------

	/** Mesures d'adhérence en virage sur une fenêtre : dérive de la caisse, glissement latéral des roues, rayons. */
	private static final class GripWindow {
		int n;
		double speed, beta, worstBeta, radius, geometric, slip, worstSlip, worstTilt;

		void add(Vehicle vehicle) {
			ShipEntity ship = vehicle.ship();
			Vector3d forward = ship.getTransform().rotation().transform(new Vector3d(0.0, 0.0, -1.0), new Vector3d());
			Vector3d right = ship.getTransform().rotation().transform(new Vector3d(1.0, 0.0, 0.0), new Vector3d());
			Vector3d velocity = new Vector3d(ship.getVelocity());
			Vector3d omega = new Vector3d(ship.getAngularVelocity());
			double b = Math.toDegrees(Math.atan2(velocity.dot(right), Math.abs(velocity.dot(forward))));
			double v = vehicle.horizontalSpeed();
			WheelSet wheels = vehicle.wheels();
			Vector3d centre = new Vector3d(ship.getCenterOfMass());
			double maxSlip = 0.0;
			double geo = 0.0;
			int steered = 0;
			double[] e = new double[3];
			double[] f = new double[3];
			for (int i = 0; i < wheels.size(); i++) {
				if (!wheels.touching(i)) {
					continue;
				}
				WheelSet.Spec spec = wheels.spec(i);
				// Point d'appui (sol plat) : centre de roue à la compression courante, un rayon plus bas ; axe de roue braqué = haut × f.
				com.spacecraft.ship.wheel.WheelGeometry.fullExtensionCenter(spec, e);
				double drop = spec.radius() - wheels.compression(i);
				Vector3d contact = ship.getTransform().localToWorld(e[0] - spec.upX() * drop, e[1] - spec.upY() * drop, e[2] - spec.upZ() * drop,
					new Vector3d());
				wheels.rollingDirection(i, f);
				Vector3d axle = ship.getTransform().rotation().transform(new Vector3d(spec.upY() * f[2] - spec.upZ() * f[1],
					spec.upZ() * f[0] - spec.upX() * f[2], spec.upX() * f[1] - spec.upY() * f[0]), new Vector3d());
				Vector3d point = new Vector3d(omega).cross(new Vector3d(contact).sub(ship.getTransform().position())).add(velocity);
				maxSlip = Math.max(maxSlip, Math.abs(point.dot(axle)));
				double angle = wheels.steerAngle(i);
				if (Math.abs(angle) > 1.0e-6) {
					double along = centre.z() - spec.z();
					double across = e[0] - centre.x();
					geo += Math.abs(across + along / Math.tan(angle));
					steered++;
				}
			}
			n++;
			speed += v;
			beta += b;
			worstBeta = Math.max(worstBeta, Math.abs(b));
			radius += Math.abs(omega.y) > 1.0e-6 ? v / Math.abs(omega.y) : 1.0e6;
			geometric += steered > 0 ? geo / steered : 1.0e6;
			slip += maxSlip;
			worstSlip = Math.max(worstSlip, maxSlip);
			worstTilt = Math.max(worstTilt, Math.toDegrees(vehicle.tilt()));
		}

		double meanBeta() {
			return beta / n;
		}

		double meanRadius() {
			return radius / n;
		}

		double meanSlip() {
			return slip / n;
		}

		String describe() {
			return String.format(Locale.ROOT, "v %.2f m/s, β %.2f° (au pire %.2f°), R %.2f (géométrique %.2f), glissement latéral de la roue qui "
				+ "glisse le plus %.3f m/s (au pire %.3f), inclinaison max %.1f° [%d ticks]", speed / n, meanBeta(), worstBeta, meanRadius(),
				geometric / n, meanSlip(), worstSlip, worstTilt, n);
		}
	}

	/**
	 * Déroulé des scénarios d'adhérence d'un véhicule sur une seule piste : chaque scénario part de l'arrêt au centre de la piste, cap
	 * au nord (pose rétablie, véhicule reposé 25 ticks). (a) départ arrêté W + A, braquage plein (après 0,75 s, v ≤ 6 m/s) ; (c) lancé à
	 * 4 m/s, W relâché, A tenu, amortisseurs coupés ; (b) lancé à 8 m/s, W + A pendant 3 s (mesure de 1 à 3 s) ; (d) lancé à 8 m/s,
	 * 1,5 s de virage W + A, puis Espace avec A tenu jusqu'à l'arrêt ; enfin freinage en ligne droite depuis la même vitesse.
	 */
	private static void holdsItsLine(GameTestHelper helper, int slot, String name, Plan plan) {
		Lane lane = Lane.of(helper, slot, 50, 100);
		Vehicle[] vehicle = new Vehicle[1];
		GripWindow a = new GripWindow();
		GripWindow b = new GripWindow();
		GripWindow c = new GripWindow();
		// 0 : vitesse de départ du freinage en virage, 1 : distance en virage, 2 : β au pire en virage, 3 : distance en ligne droite,
		// 4 : vitesse de départ en ligne droite, 5 : trajet en cours, 6 : abscisse précédente x, 7 : z, 8 : ticks de la phase lancée.
		double[] d = new double[9];
		new Script(helper, lane, s -> {
			Vehicle r = vehicle[0];
			switch (s.phase) {
				case 0 -> {
					vehicle[0] = lane.spawn(plan, 0.0, 30.0, plan.restClearance());
					s.next();
				}
				case 1, 3, 5, 7, 9 -> {
					// Repos au centre de la piste, cap au nord.
					hold(r, PilotInput.ZERO);
					r.ship().control().setDampeners(true);
					if (s.tick == 0) {
						Vector3d at = new Vector3d(lane.x0() - plan.width() / 2.0 + 0.5, lane.floorY() + plan.restClearance(), lane.z0() - 30.0)
							.add(r.ship().getCenterOfMass());
						r.ship().setPose(at, new org.joml.Quaterniond());
						r.ship().setVelocity(new Vector3d());
						r.ship().setAngularVelocity(new Vector3d());
					}
					if (s.tick >= 25 && Math.abs(r.ship().control().steer()) < 1.0e-9) {
						d[8] = 0;
						s.next();
					}
				}
				case 2 -> {
					// (a) départ arrêté, W + A.
					hold(r, input(1.0F, 0.0F, 1.0F));
					if (s.tick > 15 && r.horizontalSpeed() <= 6.0) {
						a.add(r);
					}
					if (r.horizontalSpeed() > 6.5 || s.tick > 200) {
						s.next();
					}
				}
				case 4 -> {
					// (c) lancé à 4 m/s, W relâché, A tenu, roue libre.
					if (d[8] == 0) {
						hold(r, input(0.0F, 0.0F, 1.0F));
						if (r.horizontalSpeed() >= 4.0) {
							d[8] = s.tick;
							r.ship().control().setDampeners(false);
						}
					} else {
						hold(r, input(1.0F, 0.0F, 0.0F));
						if (s.tick - d[8] > 10 && r.horizontalSpeed() > 0.5) {
							c.add(r);
						}
						if (s.tick - d[8] > 80) {
							s.next();
						}
					}
				}
				case 6 -> {
					// (b) lancé à 8 m/s, W + A pendant 3 s.
					if (d[8] == 0) {
						hold(r, input(0.0F, 0.0F, 1.0F));
						if (r.horizontalSpeed() >= 8.0) {
							d[8] = s.tick;
						}
					} else {
						hold(r, input(1.0F, 0.0F, 1.0F));
						if (s.tick - d[8] > 20) {
							b.add(r);
						}
						if (s.tick - d[8] >= 60) {
							s.next();
						}
					}
				}
				case 8 -> {
					// (d) lancé à 8 m/s, 1,5 s de virage W + A, puis Espace (A tenu) jusqu'à l'arrêt.
					Vector3d p = new Vector3d(r.ship().getTransform().position());
					if (d[8] == 0) {
						hold(r, input(0.0F, 0.0F, 1.0F));
						if (r.horizontalSpeed() >= 8.0) {
							d[8] = s.tick;
						}
					} else if (s.tick - d[8] < 30) {
						hold(r, input(1.0F, 0.0F, 1.0F));
						d[0] = r.horizontalSpeed();
						d[5] = 0.0;
						d[6] = p.x;
						d[7] = p.z;
					} else {
						hold(r, input(1.0F, 1.0F, 0.0F));
						d[5] += Math.hypot(p.x - d[6], p.z - d[7]);
						d[6] = p.x;
						d[7] = p.z;
						if (r.horizontalSpeed() > 0.5) {
							GripWindow one = new GripWindow();
							one.add(r);
							d[2] = Math.max(d[2], one.worstBeta);
						}
						if (r.horizontalSpeed() < 0.05) {
							d[1] = d[5];
							s.next();
						}
					}
				}
				case 10 -> {
					// Freinage en ligne droite depuis la même vitesse.
					Vector3d p = new Vector3d(r.ship().getTransform().position());
					if (d[8] == 0) {
						hold(r, input(0.0F, 0.0F, 1.0F));
						d[5] = 0.0;
						d[6] = p.x;
						d[7] = p.z;
						if (r.horizontalSpeed() >= d[0]) {
							d[8] = s.tick;
							d[4] = r.horizontalSpeed();
						}
					} else {
						hold(r, input(0.0F, 1.0F, 0.0F));
						d[5] += Math.hypot(p.x - d[6], p.z - d[7]);
						d[6] = p.x;
						d[7] = p.z;
						if (r.horizontalSpeed() < 0.05) {
							d[3] = d[5];
							double ratioA = a.meanRadius() / c.meanRadius();
							double ratioD = d[1] / d[3];
							log("Adhérence %s (a) départ arrêté, W + A, braquage plein : %s ; rayon / rayon de (c) %.2f", name, a.describe(), ratioA);
							log("Adhérence %s (b) 8 m/s, W + A : %s", name, b.describe());
							log("Adhérence %s (c) A, roue libre : %s", name, c.describe());
							log("Adhérence %s (d) freinage en virage depuis %.2f m/s : %.2f blocs, β au pire %.2f° ; en ligne droite depuis %.2f m/s : %.2f "
								+ "blocs ; rapport %.2f", name, d[0], d[1], d[2], d[4], d[3], ratioD);
							s.check(a.n >= 5, "%s (a) : fenêtre de braquage plein trop courte (%d ticks)", name, a.n);
							s.check(a.meanSlip() <= 0.3, "%s (a) : glissement latéral ≤ 0,3 m/s : %.3f", name, a.meanSlip());
							s.check(Math.abs(a.meanBeta()) <= 3.0, "%s (a) : β ≤ 3° : %.2f", name, a.meanBeta());
							s.check(ratioA <= 1.3, "%s (a) : rayon ≤ 1,3 × celui de (c) : %.2f", name, ratioA);
							s.check(b.worstBeta <= 4.0, "%s (b) : β ≤ 4° : %.2f", name, b.worstBeta);
							s.check(b.worstTilt < 20.0, "%s (b) : pas de tonneau : %.1f°", name, b.worstTilt);
							s.check(ratioD <= 1.3, "%s (d) : freinage en virage ≤ 1,3 × la ligne droite : %.2f", name, ratioD);
							s.check(d[2] <= 8.0, "%s (d) : trajectoire gardée, pas de tête-à-queue : β %.2f°", name, d[2]);
							s.succeed();
						}
					}
				}
				default -> {
				}
			}
			s.check(s.tick < 600, "%s : phase %d trop longue", name, s.phase);
		});
	}

	/** Adhérence en virage du rover : (a) à (d), réglages d'usine, sur la pierre. */
	@GameTest(environment = WHEELS, maxTicks = 2400)
	public void roverHoldsItsLineInTurns(GameTestHelper helper) {
		holdsItsLine(helper, 29, "rover", WheelVehicles.rover(RoverOptions.PLAIN));
	}

	/** Adhérence en virage du camion. */
	@GameTest(environment = WHEELS, maxTicks = 2400)
	public void truckHoldsItsLineInTurns(GameTestHelper helper) {
		holdsItsLine(helper, 30, "camion", WheelVehicles.truck());
	}

	/** Adhérence en virage du porteur. */
	@GameTest(environment = WHEELS, maxTicks = 2400)
	public void carrierHoldsItsLineInTurns(GameTestHelper helper) {
		holdsItsLine(helper, 31, "porteur", WheelVehicles.carrier());
	}
}
