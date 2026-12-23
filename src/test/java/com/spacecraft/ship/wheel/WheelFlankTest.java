package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ShipImpact;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.SplittableRandom;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Mur contre une roue, de côté ou de face (revue des roues). Une roue n'avait que des rayons verticaux : un mur plus haut que son
 * centre n'était senti qu'une fois entré jusqu'à une ligne de rayons, et passait alors pour un appui, qui soulevait le véhicule jusqu'à
 * le retourner. Il doit l'arrêter sans le soulever. Véhicules V1, V2 et V3 du banc {@link WheelGripTest}, dont les roues dépassent du
 * châssis ; mur du côté droit, de face {@code x = SIDE}, avant du véhicule vers −Z. L'enfoncement est mesuré sur le cylindre de la roue,
 * sans passer par ses rayons : distance à la face la plus proche du mur.
 */
class WheelFlankTest {
	private static final int FLOOR = 64;
	private static final int SIDE = 40;
	private static final int FAR = 1000;
	/** Enfoncement toléré (blocs) : tolérance du solveur (0,01), et un sous-pas de roulis. */
	private static final double DEPTH_TOLERANCE = 0.04;
	/**
	 * Enfoncement passager toléré (blocs), par taille, quand la roue braque à fond collée au mur : elle pivote de force, plus vite que le
	 * contact n'écarte le véhicule. Son coin avancerait de 0,22 / 0,39 / 0,48 si rien ne l'écartait ; à la fin, elle doit en être sortie.
	 */
	private static final double[] STEER_TOLERANCE = {0.12, 0.28, 0.37};
	/** Coin de la roue, hors des rayons de mur (lignes réparties devant, 0,95 rayon sur les flancs), quand elle aborde le mur de biais. */
	private static final double CORNER_TOLERANCE = 0.12;
	/** Soulèvement toléré (blocs) : roulis du véhicule arrêté net de côté, mesuré au centre de masse. */
	private static final double LIFT_TOLERANCE = 0.05;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/**
	 * Mur de face x = {@code face}, de {@code halves} demi-blocs de haut, pour z ∈ [minZ, maxZ[, plus les murs {@code others} ; un seul
	 * interrupteur, {@code built}.
	 */
	private record Wall(double face, int halves, double minZ, double maxZ, boolean[] built, List<Wall> others) {
		Wall(int halves) {
			this(halves, -FAR, FAR);
		}

		Wall(int halves, double minZ, double maxZ) {
			this(SIDE, halves, minZ, maxZ, new boolean[] {true}, List.of());
		}

		/** Le même mur, avec un autre de même hauteur. */
		Wall with(double otherFace, double otherMinZ, double otherMaxZ) {
			return new Wall(face, halves, minZ, maxZ, built, List.of(new Wall(otherFace, halves, otherMinZ, otherMaxZ, built, List.of())));
		}

		private BlockBoxes boxes(int x, int y, int z) {
			double x0 = Math.max(x, face);
			double z0 = Math.max(z, minZ);
			double z1 = Math.min(z + 1, maxZ);
			double y1 = Math.min(y + 1, top());
			if (!built[0] || x0 >= x + 1 || z0 >= z1 || y1 <= y) {
				return BlockBoxes.EMPTY;
			}
			return x0 == x && z0 == z && z1 == z + 1 && y1 == y + 1 ? BlockBoxes.FULL : BlockBoxes.ofBoxes(x0 - x, 0.0, z0 - z, 1.0, y1 - y, z1 - z);
		}

		WheelTestWorld world() {
			return new WheelTestWorld((x, y, z) -> {
				if (y < FLOOR) {
					return BlockBoxes.FULL;
				}
				BlockBoxes boxes = boxes(x, y, z);
				for (Wall other : others) {
					boxes = boxes.isEmpty() ? other.boxes(x, y, z) : boxes;
				}
				return boxes;
			});
		}

		double top() {
			return FLOOR + halves / 2.0;
		}
	}

	private static final Wall NO_WALL = new Wall(SIDE, 0, 0.0, 0.0, new boolean[] {false}, List.of());

	/** Pires valeurs d'un essai. */
	private static final class Run {
		double lift;
		double depth;
		double tilt;
		double shock;
		/** Enfoncement et vitesse latérale à la fin. */
		double endDepth;
		double endSpeed;
		double travelled;
		/** Trajet dans le mur au-delà de sa face de devant, pour ce qui a passé sa face de côté de plus que {@link #CORNER_TOLERANCE}. */
		double through;

		@Override
		public String toString() {
			return String.format(Locale.ROOT, "soulevé %.3f, roue dans le mur de %.3f au pire et %.3f à la fin, incliné %.1f°, choc %.1f m/s, vitesse finale vers le mur %.2f, avancé de %.1f, devant %.3f",
				lift, depth, endDepth, tilt, shock, endSpeed, travelled, through);
		}
	}

	private static WheelRig vehicle(WheelSize size, CollisionWorld world, double height) {
		List<Function<CollisionWorld, WheelRig>> vehicles = List.of(WheelGripTest::rover, WheelGripTest::truck, WheelGripTest::carrier);
		WheelRig rig = vehicles.get(size.ordinal()).apply(world);
		if (height != 0.0) {
			rig.specs.replaceAll(spec -> WheelSet.Spec.builder(size).at(spec.x(), spec.y(), spec.z()).axis(spec.axisX(), spec.axisY(), spec.axisZ())
				.height(height).build());
			rig.build();
		}
		return rig;
	}

	/** Véhicule tassé sur ses roues, flanc des roues droites à {@code gap} du plan du mur (négatif : dedans), avant vers −Z. */
	private static WheelRig alongside(WheelSize size, Wall wall, double height, double gap) {
		boolean built = wall.built[0];
		wall.built[0] = false;
		WheelRig rig = vehicle(size, wall.world(), height);
		rig.placeOnGround(SIDE - gap - rightFlank(rig), FLOOR, 0.0);
		rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
		rig.ticks(80);
		wall.built[0] = built;
		rig.impacts.clear();
		return rig;
	}

	/** Abscisse (repère du véhicule) du flanc extérieur des roues droites. */
	private static double rightFlank(WheelRig rig) {
		double flank = Double.NEGATIVE_INFINITY;
		double[] center = new double[3];
		for (WheelSet.Spec spec : rig.specs) {
			WheelGeometry.fullExtensionCenter(spec, center);
			flank = Math.max(flank, center[0] + spec.size().definition().width() / 2.0);
		}
		return flank;
	}

	/**
	 * Relève dans {@code run} l'enfoncement des roues dans les murs, braquées et comprimées comme elles le sont : distance à la face de
	 * côté ou de devant, la plus proche.
	 */
	private static void measureDepth(WheelRig rig, Wall wall, Run run) {
		run.endDepth = 0.0;
		addDepth(rig, wall, run);
		wall.others.forEach(other -> addDepth(rig, other, run));
		run.depth = Math.max(run.depth, run.endDepth);
	}

	private static void addDepth(WheelRig rig, Wall wall, Run run) {
		if (!wall.built[0]) {
			return;
		}
		double[] center = new double[3];
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelSet.Spec spec = rig.wheels.spec(i);
			WheelGeometry.center(spec, rig.wheels.compression(i), center);
			WheelState state = rig.wheels.states[i];
			double r = spec.size().definition().radius();
			for (int side = -1; side <= 1; side += 2) {
				double half = side * spec.size().definition().width() / 2.0;
				for (int degrees = 0; degrees < 360; degrees += 15) {
					for (double fraction : new double[] {0.0, 0.4, 0.8, 1.0}) {
						double along = fraction * r * Math.cos(Math.toRadians(degrees));
						double up = fraction * r * Math.sin(Math.toRadians(degrees));
						Vector3d point = new Vector3d(center[0] + state.axleX * half + state.fX * along, center[1] + state.axleY * half + state.fY * along + up,
							center[2] + state.axleZ * half + state.fZ * along);
						rig.state.rotation.transform(point.sub(rig.centerOfMass)).add(rig.state.position);
						if (point.y < wall.top() && point.z >= wall.minZ && point.z < wall.maxZ) {
							run.endDepth = Math.max(run.endDepth, Math.min(point.x - wall.face, wall.maxZ - point.z));
							if (wall.maxZ < FAR && point.x - wall.face > CORNER_TOLERANCE) {
								run.through = Math.max(run.through, wall.maxZ - point.z);
							}
						}
					}
				}
			}
		}
	}

	private static double tiltDegrees(WheelRig rig) {
		return Math.toDegrees(Math.acos(Math.clamp(rig.state.rotation.transform(new Vector3d(0.0, 1.0, 0.0)).y, -1.0, 1.0)));
	}

	private static Run follow(WheelRig rig, Wall wall, int ticks) {
		return follow(rig, wall, ticks, rig::tick);
	}

	private static Run follow(WheelRig rig, Wall wall, int ticks, Runnable step) {
		Run run = new Run();
		Vector3d start = new Vector3d(rig.state.position);
		for (int tick = 0; tick < ticks; tick++) {
			step.run();
			run.lift = Math.max(run.lift, rig.state.position.y - start.y);
			run.tilt = Math.max(run.tilt, tiltDegrees(rig));
			measureDepth(rig, wall, run);
		}
		run.shock = rig.impacts.stream().mapToDouble(ShipImpact::approachSpeed).max().orElse(0.0);
		run.endSpeed = rig.state.velocity.x;
		run.travelled = start.z - rig.state.position.z;
		return run;
	}

	/** Essais d'un test : chacun est mesuré et affiché, les ratés sont rapportés ensemble à la fin. */
	private static final class Report {
		private final WheelSize size;
		private final List<String> failures = new ArrayList<>();

		Report(WheelSize size) {
			this.size = size;
		}

		void check(String label, Run run, boolean ok) {
			String line = size.suffix() + " | " + label + " | " + run;
			System.out.println("[roues, flanc] " + (ok ? "ok | " : "RATÉ | ") + line);
			if (!ok) {
				failures.add(line);
			}
		}

		void end() {
			assertTrue(failures.isEmpty(), failures.size() + " essai(s) raté(s) :\n" + String.join("\n", failures));
		}
	}

	/** Soulèvement toléré après un choc de côté : un dixième de l'énergie du choc (rebond et frottement contre le mur). */
	private static double slamLift(double speed) {
		return LIFT_TOLERANCE + 0.1 * speed * speed / (2.0 * 9.81);
	}

	/** Le véhicule dérape de côté dans le mur : il s'y arrête, posé sur ses roues. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallStopsAWheelSlidingSideways(WheelSize size) {
		Report report = new Report(size);
		for (int halves : new int[] {12, new int[] {2, 3, 4}[size.ordinal()]}) {
			for (double height : new double[] {0.0, WheelParams.maxHeight(size.definition().maxTravel())}) {
				for (double speed : new double[] {0.5, 2.0, 6.0}) {
					Wall wall = new Wall(halves);
					WheelRig rig = alongside(size, wall, height, 0.05);
					rig.state.velocity.x = speed;
					Run run = follow(rig, wall, 60);
					String label = String.format(Locale.ROOT, "dérape à %.1f m/s dans un mur de %.1f, hauteur réglée %+.2f", speed, halves / 2.0, height);
					report.check(label, run, run.lift <= slamLift(speed) && run.depth <= DEPTH_TOLERANCE + 0.01 * speed
						&& run.endDepth <= 0.02 && run.endSpeed < 0.05);
				}
			}
		}
		report.end();
	}

	/** Mur apparu dans le flanc (véhicule assemblé, rechargé ou bloc posé) : il écarte le véhicule sans choc, sans le soulever. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallInsideTheFlankPushesTheVehicleAside(WheelSize size) {
		Report report = new Report(size);
		for (double overlap : new double[] {0.05, 0.20, 0.30}) {
			Wall wall = new Wall(12);
			WheelRig rig = alongside(size, wall, 0.0, -overlap);
			Run run = follow(rig, wall, 120);
			String label = String.format(Locale.ROOT, "mur entré de %.2f", overlap);
			report.check(label, run, run.lift <= LIFT_TOLERANCE && run.endDepth <= 0.02 && run.shock < 1.0);
		}
		report.end();
	}

	/** Suivi d'un essai conduit : gaz et braquage tenus (1 : vers le mur). */
	private static Run drive(WheelRig rig, Wall wall, double throttle, double steer, int ticks) {
		WheelGripTest.Driver driver = new WheelGripTest.Driver(rig);
		return follow(rig, wall, ticks, () -> driver.tick(throttle, steer, false, true));
	}

	/** Conduite contre un mur, braquage tenu vers lui, à l'arrêt ou lancé : la roue y frotte et le longe, sans jamais y grimper. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void vehicleSteeredIntoAWallScrapesAlongIt(WheelSize size) {
		Report report = new Report(size);
		for (double gap : new double[] {0.0, 0.15, 0.30}) {
			for (double speed : new double[] {0.0, 3.0, 8.0}) {
				Wall wall = new Wall(12);
				WheelRig rig = alongside(size, wall, 0.0, gap);
				rig.state.velocity.z = -speed;
				Run run = drive(rig, wall, speed > 0.0 ? 0.5 : 0.0, 1.0, 100);
				report.check(String.format(Locale.ROOT, "braqué à fond vers le mur à %.0f m/s, à %.2f du mur", speed, gap), run,
					run.lift <= LIFT_TOLERANCE && run.tilt < 4.0 && run.depth <= STEER_TOLERANCE[size.ordinal()] && run.endDepth <= CORNER_TOLERANCE);
			}
		}
		report.end();
	}

	/**
	 * Arrivée de biais, roues droites, sur un mur long : le véhicule s'y arrête ou le longe, sans y grimper. Au-delà de 60°, le châssis du
	 * 2×2 et du 3×3 dépasse devant les roues et touche le premier.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallTakenAtAnAngleDoesNotLiftTheVehicle(WheelSize size) {
		Report report = new Report(size);
		for (double degrees : new double[] {10.0, 20.0, 40.0, 60.0, 80.0, 90.0}) {
			for (double speed : new double[] {3.0, 8.0}) {
				Wall wall = new Wall(12);
				wall.built[0] = false;
				WheelRig rig = vehicle(size, wall.world(), 0.0);
				Quaterniond yaw = new Quaterniond().rotateY(-Math.toRadians(degrees));
				// Assez loin pour que rien ne touche avant l'élan, assez près pour que la vitesse tienne.
				rig.placeOnGround(SIDE - 14.0, FLOOR, 0.0);
				rig.state.rotation.set(yaw);
				rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
				rig.ticks(80);
				double reach = Double.NEGATIVE_INFINITY;
				int width = new int[] {3, 5, 7}[size.ordinal()];
				int length = new int[] {5, 9, 13}[size.ordinal()];
				for (int corner = 0; corner < 4; corner++) {
					reach = Math.max(reach, rig.toWorld(corner % 2 * width, 0.5, corner / 2 * length).x);
				}
				for (WheelSet.Spec spec : rig.specs) {
					double[] center = new double[3];
					WheelGeometry.fullExtensionCenter(spec, center);
					double half = spec.size().definition().width() / 2.0;
					for (double dx : new double[] {-half, half}) {
						for (double dz : new double[] {-spec.radius(), spec.radius()}) {
							reach = Math.max(reach, rig.toWorld(center[0] + dx, center[1], center[2] + dz).x);
						}
					}
				}
				rig.state.position.x += SIDE - 0.5 - reach;
				wall.built[0] = true;
				rig.impacts.clear();
				rig.state.velocity.set(yaw.transform(new Vector3d(0.0, 0.0, -speed)));
				Run run = drive(rig, wall, 0.5, 0.0, 80);
				// Un choc n'est relevé qu'au-delà d'une vitesse de contact (ContactSolver.IMPACT_SPEED) : pas d'exigence près d'elle.
				double toward = speed * Math.sin(Math.toRadians(degrees));
				report.check(String.format(Locale.ROOT, "mur pris à %.0f° à %.0f m/s", degrees, speed), run,
					(toward < 2.5 || run.shock > 0.7 * toward) && run.lift <= slamLift(speed) && run.tilt < 6.0 && run.depth <= CORNER_TOLERANCE + 0.01 * speed);
			}
		}
		report.end();
	}

	/**
	 * Coin rentrant : mur longé et mur en face, gaz tenus et braquage vers le coin. La roue reste hors des deux. Le mur de face ne couvre que
	 * la voie des roues : le châssis, qui dépasse devant elles, ne l'arrête pas à leur place.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void insideCornerHoldsTheWheel(WheelSize size) {
		Report report = new Report(size);
		for (double steer : new double[] {0.0, 1.0}) {
			Wall corner = new Wall(12).with(SIDE - 0.02 - size.definition().width(), -FAR, -6.0);
			WheelRig rig = alongside(size, corner, 0.0, 0.02);
			rig.state.velocity.z = -4.0;
			Run run = drive(rig, corner, 0.7, steer, 100);
			report.check(String.format(Locale.ROOT, "coin rentrant, braquage %.0f", steer), run, run.lift <= slamLift(5.0) && run.tilt < 6.0
				&& run.depth <= STEER_TOLERANCE[size.ordinal()] && run.endDepth <= CORNER_TOLERANCE && (steer > 0.0 || run.shock > 3.0));
		}
		report.end();
	}

	/**
	 * Mur de face, avec un ressaut (pilastre, porte ouverte, trappe) le long du flanc, plus court que le rayon de la roue : ce ne sont pas
	 * les deux faces d'un même coin, le mur de face arrête toujours la roue.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallBesideAPilasterStillStopsTheWheel(WheelSize size) {
		Report report = new Report(size);
		double width = size.definition().width();
		for (double depth : new double[] {0.1875, 0.5, 1.0}) {
			for (double gap : new double[] {0.015, 0.10}) {
				for (double speed : new double[] {3.0, 8.0}) {
					Run worst = null;
					for (int phase = 0; phase < 4; phase++) {
						Wall wall = new Wall(12, -FAR, -2.0).with(SIDE + width + gap, -2.0, -2.0 + depth);
						WheelRig rig = alongside(size, wall, 0.0, -width);
						rig.state.position.z += phase * 0.1;
						rig.state.velocity.z = -speed;
						worst = worst(worst, drive(rig, wall, 0.5, 0.0, 60));
					}
					String label = String.format(Locale.ROOT, "mur de face et ressaut de %.2f à %.3f du flanc, à %.0f m/s", depth, gap, speed);
					report.check(label, worst, worst.lift <= slamLift(speed) && worst.tilt < 6.0 && worst.through <= CORNER_TOLERANCE + 0.01 * speed
						&& worst.shock > 0.9 * speed);
				}
			}
		}
		report.end();
	}

	/** Pire des deux suivis ; pour le choc, le plus faible : la roue doit être arrêtée à chaque fois. */
	private static Run worst(Run a, Run b) {
		if (a == null) {
			return b;
		}
		a.lift = Math.max(a.lift, b.lift);
		a.depth = Math.max(a.depth, b.depth);
		a.through = Math.max(a.through, b.through);
		a.endDepth = Math.max(a.endDepth, b.endDepth);
		a.tilt = Math.max(a.tilt, b.tilt);
		a.shock = Math.min(a.shock, b.shock);
		a.travelled = Math.max(a.travelled, b.travelled);
		return a;
	}

	/** Véhicule en dévers (roues gauches sur un trottoir), mur du côté bas : le mur ne le soulève pas. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void leaningVehicleIsNotLiftedByTheWall(WheelSize size) {
		Report report = new Report(size);
		double curb = new double[] {0.5, 1.0, 1.0}[size.ordinal()];
		Wall wall = new Wall(12);
		wall.built[0] = false;
		int curbEnd = SIDE - new int[] {4, 6, 9}[size.ordinal()];
		BlockBoxes top = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, curb, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || wall.built[0] && x >= SIDE && y < FLOOR + 6 ? BlockBoxes.FULL
			: y == FLOOR && x < curbEnd ? top : BlockBoxes.EMPTY);
		WheelRig rig = vehicle(size, world, 0.0);
		rig.placeOnGround(SIDE - 0.6 - rightFlank(rig), FLOOR + curb, 0.0);
		rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
		rig.ticks(120);
		double lean = tiltDegrees(rig);
		wall.built[0] = true;
		rig.impacts.clear();
		rig.state.velocity.set(0.5, 0.0, -4.0);
		Run run = drive(rig, wall, 0.5, 0.3, 80);
		report.check(String.format(Locale.ROOT, "dévers de %.1f°, braqué vers le mur", lean), run, run.lift <= 0.10 && run.tilt < lean + 4.0);
		report.end();
	}

	/** Couloir plus étroit que le véhicule de 4 cm de chaque côté : coincé ou non, il n'est jamais soulevé. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void corridorTooNarrowNeverLiftsTheVehicle(WheelSize size) {
		WheelRig probe = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0);
		double right = rightFlank(probe);
		int span = new int[] {3, 5, 7}[size.ordinal()];
		double width = 2.0 * right - span;
		double near = SIDE - (width - 0.08);
		int nearBlock = (int) Math.floor(near);
		double nearFraction = near - nearBlock;
		boolean[] built = {false};
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> {
			if (y < FLOOR) {
				return BlockBoxes.FULL;
			}
			if (!built[0] || y >= FLOOR + 6) {
				return BlockBoxes.EMPTY;
			}
			if (x >= SIDE || x < nearBlock) {
				return BlockBoxes.FULL;
			}
			return x == nearBlock && nearFraction > 0.0 ? BlockBoxes.ofBoxes(0.0, 0.0, 0.0, nearFraction, 1.0, 1.0) : BlockBoxes.EMPTY;
		});
		WheelRig rig = vehicle(size, world, 0.0);
		rig.placeOnGround(SIDE + 0.04 - right, FLOOR, 0.0);
		rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
		rig.ticks(80);
		built[0] = true;
		rig.impacts.clear();
		rig.controls = WheelRig.controls(0.0, 0.0, -0.5, 0.0, false, true, false);
		Run run = follow(rig, new Wall(12), 100);
		Report report = new Report(size);
		report.check("couloir trop étroit de 8 cm", run, run.lift <= LIFT_TOLERANCE && run.tilt < 3.0 && run.shock < 1.0);
		report.end();
	}

	/**
	 * Mur pris de face, dont le bord tombe dans la largeur de la roue, au-delà d'une ligne de rayons : il arrête la roue, quelle que soit
	 * la vitesse et la phase du sous-pas où elle l'atteint ; il ne passe pas pour un flanc qu'elle traverserait.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallTakenHeadOnStopsTheWheel(WheelSize size) {
		Report report = new Report(size);
		double width = size.definition().width();
		double line = width / 2.0 - WheelGeometry.lineOffset(size, size.rayLines() - 1);
		for (double bite : new double[] {line + 0.02, (line + width) / 2.0, width}) {
			for (double speed : new double[] {3.0, 8.0, 12.0}) {
				Run worst = null;
				for (int phase = 0; phase < 8; phase++) {
					Wall wall = new Wall(12, -FAR, -2.0);
					WheelRig rig = alongside(size, wall, 0.0, -bite);
					rig.state.position.z += phase * 0.1;
					rig.state.velocity.z = -speed;
					rig.controls = WheelRig.controls(0.0, 0.0, -0.5, 0.0, false, true, false);
					worst = worst(worst, follow(rig, wall, 40));
				}
				report.check(String.format(Locale.ROOT, "mur de face sur %.2f de bande à %.0f m/s, pire de 8 phases", bite, speed), worst,
					worst.lift <= slamLift(speed) && worst.through <= CORNER_TOLERANCE + 0.01 * speed && worst.shock > 0.9 * speed);
			}
		}
		report.end();
	}

	/** Un mur apparu contre la roue, ou dedans, ne change pas la compression que le rendu relance : la roue reste dessinée sur le sol. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallDoesNotCompressTheSuspension(WheelSize size) {
		for (double overlap : new double[] {-0.01, 0.05, 0.30}) {
			Wall wall = new Wall(12);
			WheelRig rig = alongside(size, wall, 0.0, -overlap);
			double[] seen = new double[rig.wheels.size()];
			WheelCast.compressions(rig.body, rig.world, seen, new boolean[seen.length]);
			for (int i = 0; i < seen.length; i++) {
				assertEquals(rig.wheels.compression(i), seen[i], 0.01, size.suffix() + ", mur entré de " + overlap + ", roue " + i);
			}
		}
	}

	/**
	 * Ce que la roue franchit n'est jamais un mur pour elle : dalle, bloc ou bloc et demi, pris de face ou par un bout de sa bande ; et le
	 * véhicule le franchit quand toute la bande y monte.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void climbableStepIsNotAWall(WheelSize size) {
		int halves = size.ordinal() + 1;
		double width = size.definition().width();
		for (double bite : new double[] {0.05, 0.20, width}) {
			Wall step = new Wall(halves, -FAR, -2.0);
			WheelRig rig = alongside(size, step, 0.0, -bite);
			double start = rig.state.position.z;
			rig.state.velocity.z = -3.0;
			rig.controls = WheelRig.controls(0.0, 0.0, -0.6, 0.0, false, true, false);
			String label = size.suffix() + ", marche de " + halves / 2.0 + " prise sur " + bite + " de bande";
			for (int tick = 0; tick < 100; tick++) {
				rig.tick();
				assertNoWall(rig, label + ", tick " + tick);
			}
			assertTrue(bite < width || start - rig.state.position.z > 5.0, label + " : avancé de " + (start - rig.state.position.z));
		}
	}

	/** Aucune roue ne sent de mur, à la portée du solveur lancé à pleine vitesse. */
	private static void assertNoWall(WheelRig rig, String label) {
		rig.body.refreshPose();
		WheelCast cast = rig.wheels.cast;
		for (int i = 0; i < rig.wheels.size(); i++) {
			cast.frame(rig.body, rig.wheels.states[i]);
			cast.profile(rig.world, rig.wheels.spec(i), 0.45);
			for (int wall : cast.wallRays) {
				assertEquals(-1, wall, label + ", roue " + i);
			}
		}
	}

	/**
	 * Le rover descend une marche d'un bloc, puis franchit la dalle qui suit, nez encore vers le bas (jusqu'à 30°). Suspension au plus haut :
	 * à la hauteur normale, c'est son châssis qui bute.
	 */
	@Test
	void slabTakenNoseDownIsStillClimbed() {
		Report report = new Report(WheelSize.SMALL);
		for (int distance : new int[] {3, 4}) {
			for (double speed : new double[] {2.0, 3.0, 4.0}) {
				for (int phase = 0; phase < 4; phase++) {
					BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
					WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || y == FLOOR && z >= 0 ? BlockBoxes.FULL
						: y == FLOOR && z < -distance ? slab : BlockBoxes.EMPTY);
					WheelRig rig = vehicle(WheelSize.SMALL, world, WheelParams.maxHeight(WheelSize.SMALL.definition().maxTravel()));
					rig.placeOnGround(SIDE, FLOOR + 1.0, 2.0 + phase * 0.25);
					rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
					rig.ticks(80);
					rig.state.velocity.z = -speed;
					Run run = drive(rig, NO_WALL, 0.5, 0.0, 160);
					report.check(String.format(Locale.ROOT, "descend un bloc puis dalle à %d blocs, à %.0f m/s, phase %d", distance, speed, phase), run,
						run.travelled > distance + 6.0);
				}
			}
		}
		report.end();
	}

	/** Roue {@code size} sur le sol, à {@code gap} de sa butée, tournée de {@code pose} ; centre au-dessus de {@code (x, z)}. */
	private static WheelCast posed(WheelSize size, double x, double z, Quaterniond pose, double gap) {
		Vector3d u = pose.transform(new Vector3d(0.0, -1.0, 0.0));
		Vector3d f = pose.transform(new Vector3d(0.0, 0.0, -1.0));
		Vector3d axle = pose.transform(new Vector3d(1.0, 0.0, 0.0));
		WheelCast cast = new WheelCast();
		cast.topX = x - u.x * gap;
		cast.topY = FLOOR + size.definition().radius() - u.y * gap;
		cast.topZ = z - u.z * gap;
		cast.uX = u.x;
		cast.uY = u.y;
		cast.uZ = u.z;
		cast.fX = f.x;
		cast.fY = f.y;
		cast.fZ = f.z;
		cast.axleX = axle.x;
		cast.axleY = axle.y;
		cast.axleZ = axle.z;
		return cast;
	}

	/** Tangage (nez vers le bas : positif), en degrés. */
	private static Quaterniond pitched(double degrees) {
		return new Quaterniond().rotateX(-Math.toRadians(degrees));
	}

	/** Mur ou marche selon la hauteur au-dessus du sol sous la roue, que le véhicule pique du nez ou se cabre. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void pitchDoesNotTurnAStepIntoAWall(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		double r = size.definition().radius();
		int climbable = size.ordinal() + 1;
		for (int pitch = -30; pitch <= 30; pitch += 5) {
			for (double gap : new double[] {0.05, spec.travel() / 2.0}) {
				for (int halves : new int[] {climbable, climbable + 1}) {
					WheelTestWorld world = new Wall(-FAR, halves, -FAR, -2.0, new boolean[] {true}, List.of()).world();
					WheelCast cast = posed(size, SIDE + 0.5, -2.0 + r + 0.01, pitched(pitch), gap);
					cast.profile(world, spec, 0.2);
					String label = size.suffix() + ", obstacle de " + halves / 2.0 + ", tangage de " + pitch + "°, écart " + gap;
					assertEquals(halves > climbable, cast.wallRays[2] >= 0, label);
				}
			}
		}
	}

	/** Une ligne de rayons au-dessus du vide ne fait pas prendre une marche pour un mur, même quand la charge écrase la suspension. */
	@ParameterizedTest
	@EnumSource(value = WheelSize.class, names = {"MEDIUM", "LARGE"})
	void stepBesideAHoleIsNotAWall(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		double step = (size.ordinal() + 1) / 2.0;
		BlockBoxes top = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, step % 1.0, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> {
			if (x >= SIDE || y < FLOOR - 8) {
				return BlockBoxes.EMPTY;
			}
			return y < FLOOR || z < -2 && y + 1 <= FLOOR + step ? BlockBoxes.FULL : z < -2 && y < FLOOR + step ? top : BlockBoxes.EMPTY;
		});
		for (double gap : new double[] {-0.03, 0.0, 0.1, spec.travel() / 2.0}) {
			// Milieu de la roue juste avant l'arête du trou : une ligne au moins de chaque côté.
			WheelCast cast = posed(size, SIDE - 0.05, -2.0 + size.definition().radius() + 0.01, pitched(0.0), gap);
			cast.profile(world, spec, 0.2);
			assertEquals(-1, cast.wallRays[2], size.suffix() + ", marche de " + step + " au bord d'un trou, écart " + gap);
		}
	}

	/** Sol plat sans mur : le sol n'est jamais pris pour un mur, aussi fort que le véhicule pique ou se cabre. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void steepPitchKeepsTheGround(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		for (int pitch = -62; pitch <= 62; pitch += 2) {
			for (int roll = -20; roll <= 20; roll += 10) {
				for (double gap : new double[] {0.02, spec.travel() / 2.0}) {
					Quaterniond pose = pitched(pitch).rotateZ(Math.toRadians(roll));
					WheelCast cast = posed(size, SIDE + 0.5, 0.5, pose, gap);
					String label = size.suffix() + ", tangage de " + pitch + "°, roulis de " + roll + "°, écart " + gap;
					assertTrue(cast.profile(WheelTestWorld.floor(FLOOR), spec, 0.2), label + " : la roue touche le sol");
					assertArrayEquals(new int[] {-1, -1, -1, -1}, cast.wallRays, label);
				}
			}
		}
	}

	/**
	 * Mur tout près de la roue, touché ou non : il ne passe pas pour un appui, même quand le véhicule penche vers lui et que ses rayons
	 * verticaux, partis de la butée haute, sont déjà dedans.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallNearATiltedWheelIsNotASupport(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		double r = size.definition().radius();
		double half = size.definition().width() / 2.0;
		WheelTestWorld floor = WheelTestWorld.floor(FLOOR);
		List<String> failures = new ArrayList<>();
		for (boolean ahead : new boolean[] {true, false}) {
			WheelTestWorld world = (ahead ? new Wall(-FAR, 12, -FAR, -2.0, new boolean[] {true}, List.of()) : new Wall(12)).world();
			for (int tilt = -30; tilt <= 30; tilt += 2) {
				for (double gap : new double[] {0.05, spec.travel() / 2.0, spec.travel()}) {
					// Roulis vers le mur : la roue penchée avance son flanc d'autant.
					double lean = Math.toRadians(Math.abs(tilt));
					double reach = ahead ? r : half * Math.cos(lean) + r * Math.sin(lean);
					for (double distance = -0.02; distance < 0.3; distance += 0.01) {
						Quaterniond pose = ahead ? pitched(tilt) : new Quaterniond().rotateZ(-Math.toRadians(tilt));
						double x = ahead ? SIDE + 0.5 : SIDE - reach - distance;
						double z = ahead ? -2.0 + reach + distance : 0.5;
						WheelCast free = posed(size, x, z, pose, gap);
						free.profile(floor, spec);
						WheelCast cast = posed(size, x, z, pose, gap);
						cast.profile(world, spec);
						// Côté mur, la ligne de bord qui portait peut s'effacer devant une ligne répartie : l'écart entre elles, jamais plus.
						double slack = ahead ? 1.0e-9 : 2.0 * half * Math.tan(lean) + 1.0e-9;
						if (cast.gap < Math.min(free.gap, spec.travel()) - 1.0e-9 || cast.gap > free.gap + slack) {
							failures.add(String.format(Locale.ROOT, "%s, mur %s à %.2f, incliné de %d°, écart %.3f au lieu de %.3f", size.suffix(),
								ahead ? "devant" : "de côté", distance, tilt, cast.gap, free.gap));
						}
					}
				}
			}
		}
		assertTrue(failures.isEmpty(), failures.size() + " faux appuis :\n" + String.join("\n", failures.subList(0, Math.min(20, failures.size()))));
	}

	/** Fossé large comme la roue, rive d'en face plus haute d'une marche franchissable : la roue, pendue au-dessus du vide, y monte encore. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void higherBankBeyondATrenchIsStillClimbed(WheelSize size) {
		Report report = new Report(size);
		int width = size.ordinal() + 1;
		double step = width / 2.0;
		BlockBoxes top = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> {
			if (y < FLOOR - 4) {
				return BlockBoxes.FULL;
			}
			double height = z >= 0 ? FLOOR : z >= -width ? FLOOR - 4 : FLOOR + step;
			return y + 1 <= height ? BlockBoxes.FULL : y < height ? top : BlockBoxes.EMPTY;
		});
		for (double speed : new double[] {3.0, 5.0, 7.0}) {
			for (int phase = 0; phase < 3; phase++) {
				WheelRig rig = vehicle(size, world, WheelParams.maxHeight(size.definition().maxTravel()));
				rig.placeOnGround(SIDE, FLOOR, 3.0 + phase / 3.0);
				rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
				rig.ticks(80);
				rig.state.velocity.z = -speed;
				Run run = drive(rig, NO_WALL, 0.5, 0.0, 160);
				report.check(String.format(Locale.ROOT, "fossé puis rive de %+.1f à %.0f m/s, phase %d", step, speed, phase), run, run.travelled > 8.0);
			}
		}
		report.end();
	}

	/**
	 * Mur juste en haut d'un escalier : les roues avant, en l'air et nez levé quand elles l'atteignent, s'arrêtent contre lui. Le véhicule
	 * garde la pente de l'escalier (26,6°) au lieu de grimper au mur.
	 */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallAtTheTopOfAStaircaseIsNotClimbed(WheelSize size) {
		Report report = new Report(size);
		int run = size == WheelSize.LARGE ? 2 : 1;
		int steps = size == WheelSize.MEDIUM ? 5 : 3;
		BlockBoxes half = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> {
			int step = z >= 0 ? 0 : (-1 - z) / run + 1;
			double height = step > steps ? FLOOR + 20.0 : FLOOR + step * run / 2.0;
			return y + 1 <= height ? BlockBoxes.FULL : y < height ? half : BlockBoxes.EMPTY;
		});
		for (double speed : new double[] {3.0, 5.0, 6.5, 8.0}) {
			for (int phase = 0; phase < 4; phase++) {
				WheelRig rig = vehicle(size, world, 0.0);
				rig.placeOnGround(SIDE, FLOOR, 3.0 + 2.0 * size.definition().radius() + phase / 4.0);
				rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
				rig.ticks(80);
				rig.state.velocity.z = -speed;
				Run result = drive(rig, NO_WALL, 1.0, 0.0, 120);
				report.check(String.format(Locale.ROOT, "escalier puis mur à %.1f m/s, phase %d", speed, phase), result, result.tilt < 33.0);
			}
		}
		report.end();
	}

	/** Roue pendue dans le vide, contre un mur ou un peu dedans : le mur ne la porte pas, que le véhicule pique, se cabre ou penche. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallNeverCarriesAHangingWheel(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		double r = size.definition().radius();
		double half = size.definition().width() / 2.0;
		WheelTestWorld front = new WheelTestWorld((x, y, z) -> z < -2 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		WheelTestWorld side = new WheelTestWorld((x, y, z) -> x >= SIDE ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		List<String> failures = new ArrayList<>();
		for (boolean ahead : new boolean[] {true, false}) {
			for (int tilt = -40; tilt <= 40; tilt += 2) {
				double lean = Math.toRadians(Math.abs(tilt));
				double reach = ahead ? r : half * Math.cos(lean) + r * Math.sin(lean);
				for (double distance = -0.09; distance < 0.4; distance += 0.01) {
					Quaterniond pose = ahead ? pitched(tilt) : new Quaterniond().rotateZ(-Math.toRadians(tilt));
					WheelCast cast = posed(size, ahead ? SIDE + 0.5 : SIDE - reach - distance, ahead ? -2.0 + reach + distance : 0.5, pose, spec.travel());
					if (cast.profile(ahead ? front : side, spec, 0.2)) {
						failures.add(String.format(Locale.ROOT, "%s, mur %s à %.2f, incliné de %d° : écart %.3f pour %.3f de course", size.suffix(),
							ahead ? "devant" : "de côté", distance, tilt, cast.gap, spec.travel()));
					}
				}
			}
		}
		assertTrue(failures.isEmpty(), failures.size() + " faux appuis :\n" + String.join("\n", failures.subList(0, Math.min(20, failures.size()))));
	}

	/** Le véhicule bascule d'une falaise et retombe sur ses roues : en piquant à plus de 45°, elles sentent toujours le sol. */
	@ParameterizedTest
	@EnumSource(value = WheelSize.class, names = {"MEDIUM", "LARGE"})
	void vehicleDrivenOffACliffLandsOnItsWheels(WheelSize size) {
		Report report = new Report(size);
		int drop = new int[] {2, 4, 9}[size.ordinal()];
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR - drop || y < FLOOR && z >= 0 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		for (double speed : new double[] {3.0, 6.0}) {
			WheelRig rig = vehicle(size, world, 0.0);
			rig.placeOnGround(SIDE, FLOOR, 3.0);
			rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, true, false);
			rig.ticks(80);
			rig.state.velocity.z = -speed;
			Run run = drive(rig, NO_WALL, 0.5, 0.0, 200);
			report.check(String.format(Locale.ROOT, "falaise de %d à %.0f m/s, incliné de %.1f° à la fin", drop, speed, tiltDegrees(rig)), run,
				tiltDegrees(rig) < 20.0);
		}
		report.end();
	}

	/** La portée des rayons de mur (rendu : courte, solveur : trajet du sous-pas) ne change jamais les appuis ni la compression. */
	@ParameterizedTest
	@EnumSource(WheelSize.class)
	void wallReachNeverChangesTheSupport(WheelSize size) {
		WheelSet.Spec spec = vehicle(size, WheelTestWorld.floor(FLOOR), 0.0).specs.getFirst();
		double r = size.definition().radius();
		SplittableRandom random = new SplittableRandom(20261222L);
		int walls = 0;
		for (int i = 0; i < 40_000; i++) {
			double yaw = random.nextInt(3) == 0 ? 0.0 : random.nextDouble(-0.8, 0.8);
			Wall wall = new Wall(SIDE, 12, -FAR, -2.0, new boolean[] {true}, List.of())
				.with(SIDE + random.nextDouble(0.0, 1.2), -2.0, -2.0 + random.nextDouble(0.1, 2.5));
			WheelTestWorld world = wall.world();
			Quaterniond q = new Quaterniond().rotateY(yaw).rotateX(random.nextDouble(-0.7, 0.7)).rotateZ(random.nextDouble(-0.4, 0.4));
			WheelCast[] casts = new WheelCast[2];
			double x = SIDE + random.nextDouble(-0.6, 0.8);
			double z = -2.0 + r + random.nextDouble(-0.4, 0.4);
			double gap = random.nextDouble(0.0, spec.travel());
			for (int k = 0; k < 2; k++) {
				WheelCast cast = posed(size, x, z, q, gap);
				cast.profile(world, spec, k == 0 ? WheelCast.RIM_MARGIN : 0.45);
				casts[k] = cast;
			}
			walls += Arrays.stream(casts[0].wallRays).anyMatch(ray -> ray >= 0) ? 1 : 0;
			assertEquals(casts[1].gap, casts[0].gap, size.suffix() + ", tirage " + i);
			assertArrayEquals(Arrays.copyOf(casts[1].gaps, casts[1].rays), Arrays.copyOf(casts[0].gaps, casts[0].rays), size.suffix() + ", tirage " + i);
		}
		assertTrue(walls > 10_000, "assez de poses contre un mur : " + walls);
	}
}
