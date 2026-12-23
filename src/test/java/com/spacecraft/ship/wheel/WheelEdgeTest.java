package com.spacecraft.ship.wheel;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.CollisionWorld;
import com.spacecraft.ship.collision.ShipImpact;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Roue 1×1 au bord d'un bloc (revue des roues, bug « la roue rentre dans le bloc sur lequel elle roule »). Avec une seule ligne de
 * rayons, au milieu de la bande de roulement, la roue ne sentait pas un bloc que seul un bord de sa bande recouvrait : elle y
 * descendait, jusqu'à ce que la coque touche. Le rover ({@link WheelRig}) est posé en travers d'une arête parallèle à sa marche ;
 * l'enfoncement est mesuré sur le cylindre de la roue, sans passer par ses rayons.
 */
class WheelEdgeTest {
	private static final int FLOOR = 64;
	/** Arête le long de Z : blocs « hauts » du côté x ≥ EDGE. */
	private static final int EDGE = 10;
	/** Milieu de la bande de la roue gauche du rover (repère du véhicule) : ½ − (½ + 0,375 + ¼). */
	private static final double LEFT_WHEEL = 0.5 - WheelLayout.axleOffset(WheelSize.SMALL);
	/** Milieu de la bande au-delà de l'arête (blocs) : 0,20 bloc de bande sur 0,50 reste au-dessus du bloc. */
	private static final double BEYOND = 0.05;
	/** Enfoncement toléré (blocs) : bord de bande non couvert par la ligne de rayons la plus proche, et ressorts en mouvement. */
	private static final double TOLERANCE = 0.03;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Sol de dessus {@code FLOOR} du côté x ≥ EDGE, blocs {@code raised} posés dessus ; de dessus {@code low} du côté x < EDGE. */
	private static WheelTestWorld ledge(int low, BlockBoxes raised) {
		return new WheelTestWorld((x, y, z) -> {
			if (x < EDGE) {
				return y < low ? BlockBoxes.FULL : BlockBoxes.EMPTY;
			}
			return y < FLOOR ? BlockBoxes.FULL : y == FLOOR ? raised : BlockBoxes.EMPTY;
		});
	}

	/** Rover dont le milieu de la bande des roues gauches est à {@code BEYOND} au-delà de l'arête, roues au contact du niveau {@code groundY}. */
	private static WheelRig roverAcross(WheelTestWorld world, double groundY) {
		return WheelRig.rover(world).placeOnGround(EDGE - BEYOND - LEFT_WHEEL, groundY, 10.0);
	}

	/**
	 * Plus grand enfoncement (blocs) de la bande de roulement des roues dans les blocs du côté x ≥ EDGE, de dessus {@code top} :
	 * points du cylindre de chaque roue, à sa compression courante.
	 */
	private static double sink(WheelRig rig, double top) {
		double sink = 0.0;
		double[] center = new double[3];
		double r = WheelSize.SMALL.definition().radius();
		double half = WheelSize.SMALL.definition().width() / 2.0;
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelGeometry.center(rig.wheels.spec(i), rig.wheels.compression(i), center);
			for (int across = -10; across <= 10; across++) {
				for (int degrees = -85; degrees <= 85; degrees += 5) {
					double angle = Math.toRadians(degrees);
					Vector3d point = new Vector3d(center[0] + half * across / 10.0, center[1] - r * Math.cos(angle), center[2] + r * Math.sin(angle));
					rig.state.rotation.transform(point.sub(rig.centerOfMass)).add(rig.state.position);
					if (point.x >= EDGE) {
						sink = Math.max(sink, top - point.y);
					}
				}
			}
		}
		return sink;
	}

	private static double tiltDegrees(WheelRig rig) {
		Vector3d up = rig.state.rotation.transform(new Vector3d(0.0, 1.0, 0.0));
		return Math.toDegrees(Math.acos(Math.clamp(up.y, -1.0, 1.0)));
	}

	private static void log(String format, Object... args) {
		System.out.println("[roues, bord] " + String.format(Locale.ROOT, format, args));
	}

	@Test
	void smallWheelIsCarriedByTheEdgeOfItsBlock() {
		// Le vide est à gauche de l'arête : les roues gauches n'ont plus que 0,20 bloc de bande sur le bloc.
		WheelRig rig = roverAcross(ledge(FLOOR - 8, BlockBoxes.EMPTY), FLOOR);
		rig.ticks(80);
		double rest = sink(rig, FLOOR);
		double tilt = tiltDegrees(rig);
		log("au repos sur le bord : roue enfoncée de %.4f bloc, rover incliné de %.2f°", rest, tilt);
		rig.controls = new WheelDrive.Controls(0.0, 0.0, -0.5, 0.0, false, true, false, 1.0, 0.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0);
		double z = rig.state.position.z;
		double rolling = 0.0;
		for (int tick = 0; tick < 60; tick++) {
			rig.tick();
			rolling = Math.max(rolling, sink(rig, FLOOR));
		}
		log("en roulant le long du bord sur %.1f blocs : roue enfoncée de %.4f bloc au plus, incliné de %.2f°", z - rig.state.position.z, rolling,
			tiltDegrees(rig));
		assertTrue(rest <= TOLERANCE, "au repos, la roue rentre de " + rest + " bloc dans le bloc qui la porte");
		assertTrue(tilt < 0.5, "le rover reste à plat : " + tilt + "°");
		assertTrue(z - rig.state.position.z > 3.0, "le rover a roulé");
		assertTrue(rolling <= TOLERANCE, "en roulant, la roue rentre de " + rolling + " bloc dans le bloc qui la porte");
	}

	@Test
	void smallWheelStandsOnASlabUnderItsEdge() {
		// Dalle le long de la roue, sous 0,20 bloc de sa bande : elle porte la roue au lieu d'être traversée.
		WheelRig rig = roverAcross(ledge(FLOOR, BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)), FLOOR + 0.5);
		rig.ticks(80);
		double rest = sink(rig, FLOOR + 0.5);
		log("dalle sous le bord de la bande : roue enfoncée de %.4f bloc", rest);
		assertTrue(rest <= TOLERANCE, "la roue rentre de " + rest + " bloc dans la dalle");
	}

	/** Dalle abordée de face par le seul bord de la bande (5 cm) : la roue y monte, comme si elle la prenait par le milieu. */
	@Test
	void smallWheelClimbsASlabTakenByItsEdge() {
		int slabZ = 4;
		BlockBoxes slab = BlockBoxes.ofBoxes(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR ? BlockBoxes.FULL : y == FLOOR && x >= EDGE && z < slabZ ? slab : BlockBoxes.EMPTY);
		WheelRig rig = WheelRig.rover(world);
		rig.placeOnGround(EDGE + 0.05 - rightFlank(rig), FLOOR, 10.0).ticks(60);
		rig.state.velocity.set(0.0, 0.0, -2.0);
		rig.controls = WheelRig.controls(0.0, 0.0, -0.5, 0.0, false, true, false);
		double[] worst = follow(rig, 60);
		double travelled = 10.0 - rig.state.position.z;
		rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, true, true, false);
		rig.ticks(80);
		double rest = sink(rig, FLOOR + 0.5);
		log("dalle abordée par 5 cm de bande à 2 m/s : montée de %.2f bloc, choc de %.1f m/s, puis roue enfoncée de %.4f bloc à l'arrêt", worst[0], worst[3], rest);
		assertTrue(travelled > 12.0, "le rover est passé sur la dalle : " + travelled + " blocs");
		assertTrue(rest <= TOLERANCE, "la roue rentre de " + rest + " bloc dans la dalle");
	}

	/** Suivi d'un essai : montée au-dessus de la hauteur de départ, inclinaison, écart de côté (blocs, degrés) et choc (m/s) les plus grands. */
	private static double[] follow(WheelRig rig, int ticks) {
		Vector3d start = new Vector3d(rig.state.position);
		rig.impacts.clear();
		double[] worst = new double[4];
		for (int tick = 0; tick < ticks; tick++) {
			rig.tick();
			worst[0] = Math.max(worst[0], rig.state.position.y - start.y);
			worst[1] = Math.max(worst[1], tiltDegrees(rig));
			worst[2] = Math.max(worst[2], Math.abs(rig.state.position.x - start.x));
		}
		worst[3] = rig.impacts.stream().mapToDouble(ShipImpact::approachSpeed).max().orElse(0.0);
		return worst;
	}

	/** Abscisse (repère du véhicule) du flanc extérieur des roues droites. */
	private static double rightFlank(WheelRig rig) {
		double flank = Double.NEGATIVE_INFINITY;
		double[] center = new double[3];
		for (int i = 0; i < rig.wheels.size(); i++) {
			WheelGeometry.fullExtensionCenter(rig.wheels.spec(i), center);
			flank = Math.max(flank, center[0] + rig.wheels.spec(i).size().definition().width() / 2.0);
		}
		return flank;
	}

	@Test
	void wallAlongsideTheWheelDoesNotLiftTheVehicle() {
		// Mur de trois blocs le long de la roue, recouvert de 0,20 bloc par le bord de sa bande : un flanc, pas un appui. Le rover, tassé avant
		// que le mur n'apparaisse, est écarté du mur sans choc et sans être soulevé (le mur s'arrête avant le châssis, colonne x = EDGE).
		boolean[] built = {false};
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || built[0] && x == EDGE && y < FLOOR + 3 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		// Roues droites du rover (milieu de bande en 3 − LEFT_WHEEL) contre la face x = EDGE du mur.
		WheelRig rig = WheelRig.rover(world).placeOnGround(EDGE - BEYOND - (3.0 - LEFT_WHEEL), FLOOR, 10.0);
		rig.ticks(80);
		built[0] = true;
		double[] worst = follow(rig, 80);
		log("mur le long de la roue : soulevé de %.4f bloc, incliné de %.3f°, écarté de %.4f bloc, choc de %.2f m/s", worst[0], worst[1], worst[2], worst[3]);
		assertTrue(worst[0] < 1.0e-2 && worst[1] < 2.5, "le mur ne soulève pas le véhicule : " + worst[0] + " bloc, " + worst[1] + "°");
		assertTrue(worst[2] > 0.17 && worst[2] < 0.23, "le mur écarte le véhicule de ce dont il était entré : " + worst[2] + " bloc");
		assertTrue(worst[3] < 1.0, "aucun choc : " + worst[3] + " m/s");
	}

	/**
	 * Passage le long d'un montant de porte (6 blocs de haut) que le bord de la bande recouvre de 5 cm, gaz et vitesses variés : le
	 * véhicule tangue, des rayons de bord partent devant le montant et y entrent par sa face verticale. Ce n'est pas un appui.
	 */
	@Test
	void doorJambUnderTheEdgeDoesNotThrowTheVehicle() {
		int side = 40;
		int jambZ = -6;
		WheelTestWorld world = new WheelTestWorld((x, y, z) -> y < FLOOR || x >= side && z < jambZ && y < FLOOR + 6 ? BlockBoxes.FULL : BlockBoxes.EMPTY);
		List<Function<CollisionWorld, WheelRig>> vehicles = List.of(WheelGripTest::rover, WheelGripTest::truck, WheelGripTest::carrier);
		String[] names = {"rover 1×1", "camion 2×2", "porteur 3×3"};
		StringBuilder failures = new StringBuilder();
		for (int v = 0; v < names.length; v++) {
			int runs = 0;
			int lifted = 0;
			double[] worst = new double[4];
			for (double speed : new double[] {1.0, 3.0, 5.0, 8.0, 12.0}) {
				for (double phase = 0.0; phase < 1.0; phase += 0.25) {
					for (double throttle : new double[] {0.0, 0.5, 1.0}) {
						WheelRig rig = vehicles.get(v).apply(world);
						rig.placeOnGround(side + 0.05 - rightFlank(rig), FLOOR, phase);
						rig.controls = WheelRig.controls(0.0, 0.0, 0.0, 0.0, false, false, false);
						rig.ticks(60);
						rig.state.velocity.set(0.0, 0.0, -speed);
						rig.controls = WheelRig.controls(0.0, 0.0, -throttle, 0.0, false, true, false);
						double[] run = follow(rig, 60);
						runs++;
						lifted += run[0] > 0.1 || run[1] > 3.0 ? 1 : 0;
						for (int i = 0; i < worst.length; i++) {
							worst[i] = Math.max(worst[i], run[i]);
						}
					}
				}
			}
			log("%s, montant de porte sous 5 cm de bande : %d passages sur %d soulevés, au pire %.2f bloc, %.1f°, choc de %.1f m/s", names[v], lifted, runs,
				worst[0], worst[1], worst[3]);
			if (lifted > 0) {
				failures.append(names[v]).append(" soulevé dans ").append(lifted).append(" passages sur ").append(runs).append(" ; ");
			}
		}
		assertTrue(failures.isEmpty(), failures.toString());
	}
}
